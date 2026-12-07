package org.arkikeskus.launcher.feature.home.taskbar

import org.arkikeskus.launcher.feature.taskbar.R
import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import org.arkikeskus.launcher.system.AccessibilityBackend
import org.arkikeskus.launcher.system.OverlayWindows
import org.arkikeskus.launcher.system.SystemBridge
import org.arkikeskus.launcher.model.catching

/**
 * Double-tap-to-lock, a few system actions, and the fallback host of the taskbar.
 *
 * Locking: `performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)` when the home screen detects a
 * double-tap on empty space — locking the screen simply isn't possible for a normal app any other
 * way (short of a device-admin policy that breaks fingerprint unlock). Also Android's Recents,
 * quick switch, split-screen toggle and the divider drag (a dispatched gesture).
 *
 * Taskbar: normally drawn in Folark's own overlay windows ("Display over other apps"). Only without
 * that permission does [OverlayWindows] host it in this service's accessibility overlay windows.
 *
 * What it reads: no screen content, ever (res/xml/lock_accessibility_service.xml: no window
 * content). By default it also receives no events. Only while taskbar per-app rules exist, or
 * while Settings ▸ Recents ▸ Replace Android's Recents is on, does it subscribe to
 * TYPE_WINDOW_STATE_CHANGED ([watchApps]), and from those it reads only the package and class name
 * of the window that came to the front.
 */
class LockAccessibilityService : AccessibilityService(), AccessibilityBackend {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        // The system bridge does global actions and gestures through this service while it is connected.
        SystemBridge.accessibility = this
        // The taskbar may have asked for the app in front before the service was connected.
        watchApps(watchWanted)
        // It can host the taskbar's windows when Folark may not display over other apps.
        OverlayWindows.onAccessibilityConnected(this)
        TaskbarHost.refresh(this)
        TaskbarHost.onAccessibilityChanged(this)
    }

    /** Folding or unfolding: the taskbar only belongs on the large display. */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        OverlayWindows.onAccessibilityConfigurationChanged()
    }

    /**
     * Only while per-app taskbar rules exist or Replace Android's Recents is on (see [watchApps]):
     * which app came to the front, by package and class name. Nothing else is read from the event.
     */
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        if (replaceSystemRecents && isSystemRecents(pkg, event.className?.toString())) {
            handOverRecents()
            return
        }
        // System UI (shade, Recents) and the keyboard aren't apps in front.
        if (pkg == "com.android.systemui" || pkg == keyboardPackage()) return
        // Whichever host runs the bar (the overlay one too: this is more exact than usage events).
        TaskbarHost.onForegroundApp(pkg)
    }

    /** Android's Recents screen: the system's Recents app (Motorola's launcher here) showing its Recents activity. */
    private fun isSystemRecents(pkg: String, cls: String?): Boolean {
        if (pkg == packageName || cls == null) return false
        val recents = systemRecents
        return if (recents != null) pkg == recents.packageName && cls == recents.className
        else cls.endsWith(".RecentsActivity")
    }

    /** "package/class" of Android's Recents, from the system's own configuration. */
    private val systemRecents: ComponentName? by lazy {
        catching {
            val res = android.content.res.Resources.getSystem()
            val id = res.getIdentifier("config_recentsComponentName", "string", "android")
            if (id == 0) null else ComponentName.unflattenFromString(res.getString(id))
        }.getOrNull()
    }

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    @Volatile private var handing = false

    /**
     * Android's Recents opened: after a moment, if it is still the activity in front (a swipe
     * home passes through it too, and must not be taken), go home and open Folark Recents.
     */
    private fun handOverRecents() {
        if (handing) return
        handing = true
        handler.postDelayed({
            Thread {
                val top = SystemBridge.topActivity(this)
                val stillRecents = top != null && top.substringBefore('/') != packageName &&
                    (systemRecents?.let { top == it.flattenToString() } ?: top.endsWith(".RecentsActivity"))
                handler.post {
                    if (stillRecents && performGlobalAction(GLOBAL_ACTION_HOME)) {
                        handler.postDelayed({
                            org.arkikeskus.launcher.data.FolarkRecents.open(this)
                            handing = false
                        }, HOME_SETTLE_MS)
                    } else {
                        handing = false
                    }
                }
            }.apply { name = "folark-recents-handover"; isDaemon = true }.start()
        }, RECENTS_SETTLE_MS)
    }

    private fun keyboardPackage(): String? = catching {
        Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            ?.let { ComponentName.unflattenFromString(it)?.packageName }
    }.getOrNull()

    override fun onInterrupt() = Unit

    /** [AccessibilityBackend]: Android's global actions (Home, Recents, lock, split) for [SystemBridge]. */
    override fun globalAction(action: Int): Boolean = catching { performGlobalAction(action) }.getOrDefault(false)

    /**
     * [AccessibilityBackend]: a touch from (x0, y0) to (x1, y1) over [durationMs], as a finger would
     * do it (Recents' attached view moves the split divider with it). A zero-length path makes
     * StrokeDescription throw, so the end is nudged a pixel when the two points coincide; the whole
     * build and dispatch is guarded so a bad gesture can never escape as an uncaught exception.
     */
    override fun swipe(x0: Float, y0: Float, x1: Float, y1: Float, durationMs: Long): Boolean = catching {
        val ex = if (x1 == x0 && y1 == y0) x1 + 1f else x1
        val path = android.graphics.Path().apply {
            moveTo(x0, y0)
            lineTo(ex, y1)
        }
        val gesture = android.accessibilityservice.GestureDescription.Builder()
            .addStroke(android.accessibilityservice.GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        dispatchGesture(gesture, null, null)
    }.getOrDefault(false)

    override fun onDestroy() {
        if (instance === this) instance = null
        if (SystemBridge.accessibility === this) SystemBridge.accessibility = null
        OverlayWindows.onAccessibilityGone(this)
        TaskbarHost.onAccessibilityChanged(this)
        super.onDestroy()
    }

    companion object {
        private var instance: LockAccessibilityService? = null

        /** What [watchApps] was last asked, applied again when the service connects. */
        @Volatile private var watchWanted = false

        /** Whether the service is enabled and connected now. */
        val isRunning: Boolean get() = instance != null

        /** Connected AND subscribed to TYPE_WINDOW_STATE_CHANGED, so it hears every app switch. */
        val reportsForeground: Boolean get() = instance != null && watchWanted

        /** Settings ▸ Recents ▸ Replace Android's Recents (kept up to date by the taskbar's settings). */
        @Volatile var replaceSystemRecents: Boolean = false

        /** How long Android's Recents must stay in front before it is taken over, and the pause after going home. */
        private const val RECENTS_SETTLE_MS = 280L
        private const val HOME_SETTLE_MS = 90L

        /** Tells the taskbar whether Folark's home screen is in front (it hides there). */
        fun setHomeVisible(visible: Boolean) {
            if (AppTaskbar.homeVisible == visible) return
            AppTaskbar.homeVisible = visible
            TaskbarHost.current?.onHomeVisibilityChanged()
        }

        /** Hears which app comes to the front ([on]), or nothing at all (the default). */
        fun watchApps(on: Boolean) {
            watchWanted = on
            val service = instance ?: return
            catching {
                val info = service.serviceInfo ?: return
                val types = if (on) AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED else 0
                if (info.eventTypes == types) return
                info.eventTypes = types
                info.feedbackType = android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_GENERIC
                service.serviceInfo = info
            }
        }

        /** Whether the user has allowed the service in the system accessibility settings. */
        fun isEnabled(context: Context): Boolean {
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ) ?: return false
            val target = ComponentName(context, LockAccessibilityService::class.java)
            return enabled.split(':').any { ComponentName.unflattenFromString(it) == target }
        }
    }
}
