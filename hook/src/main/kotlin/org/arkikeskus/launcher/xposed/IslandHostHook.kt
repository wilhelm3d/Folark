package org.arkikeskus.launcher.xposed

import android.content.Context
import android.database.ContentObserver
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.view.Display
import android.view.Gravity
import android.view.SurfaceControlViewHost
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import java.util.concurrent.TimeUnit
import org.arkikeskus.launcher.model.catching
import org.arkikeskus.launcher.system.IslandHost

/**
 * The island's place in System UI: one window per display, in System UI's own window stack, that
 * holds the surface Folark draws the island into (Folark's `SystemUiIsland`). Only a window from
 * System UI's process sits above the lock screen, the shade and System UI's chips on purpose (WP0
 * spike: type 2015 showed there, Folark's own overlay stayed under the keyguard).
 *
 * The module draws nothing itself: it adds the window when Folark asks, passes Folark the window's
 * host token (so touches on the island reach Folark), shows Folark's surface in it, moves and
 * removes it. It hooks no System UI class, so no System UI update can break it. Folark's watch on
 * System UI's privacy list travels over the same binder and is passed on to [PrivacyTap].
 *
 * Cost in System UI: idle, one binder object and one content observer. While a window is up, a
 * display listener hides it as soon as its display leaves the "on" state (always-on display,
 * screen off), where the spike showed the window would otherwise stay visible.
 */
internal object IslandHostHook {
    /** WindowManager.LayoutParams.TYPE_SECURE_SYSTEM_OVERLAY (hidden; System UI may add it). */
    private const val TYPE = 2015
    private const val RETRY_MS = 5_000L

    /** Two minutes of tries after a boot, while Folark's storage is still locked. */
    private const val MAX_TRIES = 24

    private var log: (String) -> Unit = {}
    private val main by lazy { Generation.mainHandler() }
    @Volatile private var folarkUid = -1
    @Volatile private var watchingAsks = false
    @Volatile private var linkedOnce = false

    /** The windows up now, by display. Main thread only. */
    private val windows = HashMap<Int, IslandWindow>()
    private var displays: DisplayManager.DisplayListener? = null

    /** One island window: what it holds, where it is, and who drives it. */
    private class IslandWindow(
        val displayId: Int,
        val wm: WindowManager,
        val root: FrameLayout,
        val surface: SurfaceView,
        val params: WindowManager.LayoutParams,
    ) {
        var callback: IBinder? = null
        var death: IBinder.DeathRecipient? = null
    }

    /** Offers the host to Folark; called once per copy of the module, after System UI's hooks. */
    fun install(log: (String) -> Unit) {
        this.log = log
        // A hot reload: this copy's windows go; Folark puts the island up again in the next copy.
        Generation.onStop { Handler(Looper.getMainLooper()).post { catching { removeAll() } } }
        offer(0)
    }

    /**
     * Folark's calls. Only Folark may drive the host (any other app with this binder could put a
     * window above the lock screen), and a retired copy takes nothing more.
     */
    private val host = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code !in IslandHost.PREPARE..IslandHost.UNWATCH_PRIVACY) return super.onTransact(code, data, reply, flags)
            catching {
                data.enforceInterface(IslandHost.HOST_DESCRIPTOR)
                if (Generation.retired || !fromFolark(Binder.getCallingUid())) return@catching
                // What uses the camera, mic, location or screen: System UI's list, read by PrivacyTap.
                if (code == IslandHost.WATCH_PRIVACY || code == IslandHost.UNWATCH_PRIVACY) {
                    val callback = data.readStrongBinder() ?: return@catching
                    main.post {
                        catching { if (code == IslandHost.WATCH_PRIVACY) PrivacyTap.watch(callback) else PrivacyTap.unwatch(callback) }
                    }
                    return@catching
                }
                val displayId = data.readInt()
                when (code) {
                    IslandHost.PREPARE -> {
                        val bounds = IslandHost.readRect(data) ?: return@catching
                        val callback = data.readStrongBinder() ?: return@catching
                        main.post { catching { prepare(displayId, bounds, callback) }.onFailure { log("island host: can't add ($it)") } }
                    }
                    IslandHost.ATTACH -> {
                        val surface = SurfaceControlViewHost.SurfacePackage.CREATOR.createFromParcel(data)
                        main.post { catching { attach(displayId, surface) } }
                    }
                    IslandHost.MOVE -> {
                        val bounds = IslandHost.readRect(data) ?: return@catching
                        main.post { catching { windows[displayId]?.let { place(it, bounds) } } }
                    }
                    IslandHost.REMOVE -> main.post { catching { windows.remove(displayId)?.let { remove(it) } } }
                }
            }
            return true
        }
    }

    private fun fromFolark(uid: Int): Boolean {
        if (uid == folarkUid) return true
        val context = appContext() ?: return false
        return IslandHost.isUid(context, uid, RecentsHook.FOLARK).also { if (it) folarkUid = uid }
    }

    // ------------------------------------------------------------------ the link to Folark

    /**
     * Hands Folark the host binder through its provider, off System UI's threads ([ToFolark]).
     * Retried for two minutes (Folark's storage may still be locked after a boot); after that,
     * Folark asks itself when it needs the host ([IslandHost.ASK_URI]).
     */
    private fun offer(tries: Int, retry: Boolean = true) {
        ToFolark.outbox.schedule({
            val context = appContext()
            if (context != null) watchAsks(context)
            val linked = context != null && catching {
                context.contentResolver.call(
                    Uri.parse("content://${RecentsHook.STATE_AUTHORITY}"), IslandHost.METHOD_LINK, null,
                    Bundle().apply {
                        putBinder(IslandHost.EXTRA_HOST, host)
                        putInt(IslandHost.EXTRA_VERSION, IslandHost.VERSION)
                    },
                )?.getBoolean(IslandHost.EXTRA_LINKED) == true
            }.getOrDefault(false)
            if (linked && !linkedOnce) {
                linkedOnce = true
                log("island host: ready, linked to Folark")
            }
            if (!linked && retry && tries < MAX_TRIES) offer(tries + 1)
        }, if (tries == 0) 0L else RETRY_MS, TimeUnit.MILLISECONDS)
    }

    /** Folark changes [IslandHost.ASK_URI] when it started without the host: offer again. */
    private fun watchAsks(context: Context) {
        if (watchingAsks) return
        watchingAsks = true
        catching {
            Generation.observe(context, IslandHost.ASK_URI, object : ContentObserver(main) {
                override fun onChange(selfChange: Boolean) = offer(0, retry = false)
            })
        }.onFailure { log("island host: can't watch Folark ($it)") }
    }

    // ------------------------------------------------------------------ the windows

    /**
     * Folark wants the island on [displayId] at [bounds]: the window is added (or moved there),
     * and Folark gets its host token once it is attached, to make its surface for it.
     */
    private fun prepare(displayId: Int, bounds: Rect, callback: IBinder) {
        val window = windows[displayId]?.also { place(it, bounds) } ?: add(displayId, bounds)?.also { windows[displayId] = it } ?: return
        if (window.callback !== callback) {
            window.death?.let { d -> window.callback?.let { catching { it.unlinkToDeath(d, 0) } } }
            // Folark died: its island can't be drawn any more, so its window goes too.
            val death = IBinder.DeathRecipient { main.post { catching { if (windows[displayId] === window) windows.remove(displayId)?.let { remove(it) } } } }
            catching { callback.linkToDeath(death, 0) }
            window.callback = callback
            window.death = death
        }
        if (window.surface.isAttachedToWindow) ready(window)
        showIfOn(window)
        watchDisplays()
    }

    private fun add(displayId: Int, bounds: Rect): IslandWindow? {
        val app = appContext() ?: return null
        val display = app.getSystemService(DisplayManager::class.java)?.getDisplay(displayId) ?: return null
        val displayContext = app.createDisplayContext(display)
        val context = catching { displayContext.createWindowContext(TYPE, null) }.getOrDefault(displayContext)
        val wm = context.getSystemService(WindowManager::class.java) ?: return null
        val surface = SurfaceView(context).apply {
            // Above the window's own (empty) surface, with see-through corners around the pill.
            setZOrderOnTop(true)
            holder.setFormat(PixelFormat.TRANSLUCENT)
        }
        val root = FrameLayout(context).apply {
            addView(surface, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        val params = WindowManager.LayoutParams(
            bounds.width(), bounds.height(), TYPE,
            // Never takes focus; touches outside the island go to whatever is below.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = bounds.left
            y = bounds.top
            // Over the camera hole and the status bar: the island is placed around the hole.
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
            title = "FolarkIsland"
        }
        val window = IslandWindow(displayId, wm, root, surface, params)
        surface.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                catching { ready(window) }
            }

            override fun onViewDetachedFromWindow(v: View) = Unit
        })
        wm.addView(root, params)
        return window
    }

    /** Tells Folark the window on its display is up, with the token its surface needs for touches. */
    private fun ready(window: IslandWindow) {
        val callback = window.callback ?: return
        // The window's input token: with it, Folark's surface takes the touches on the island.
        val token = window.surface.rootSurfaceControl?.inputTransferToken ?: return
        val data = Parcel.obtain()
        try {
            data.writeInterfaceToken(IslandHost.CALLBACK_DESCRIPTOR)
            data.writeInt(window.displayId)
            data.writeTypedObject(token, 0)
            catching { callback.transact(IslandHost.HOST_READY, data, null, IBinder.FLAG_ONEWAY) }
        } finally {
            data.recycle()
        }
    }

    private fun attach(displayId: Int, surface: SurfaceControlViewHost.SurfacePackage) {
        val window = windows[displayId]
        if (window == null) {
            surface.release()
            return
        }
        window.surface.setChildSurfacePackage(surface)
    }

    private fun place(window: IslandWindow, bounds: Rect) {
        val p = window.params
        if (p.x == bounds.left && p.y == bounds.top && p.width == bounds.width() && p.height == bounds.height()) return
        p.x = bounds.left
        p.y = bounds.top
        p.width = bounds.width()
        p.height = bounds.height()
        window.wm.updateViewLayout(window.root, p)
    }

    private fun remove(window: IslandWindow) {
        window.death?.let { d -> window.callback?.let { catching { it.unlinkToDeath(d, 0) } } }
        window.callback = null
        catching { window.surface.clearChildSurfacePackage() }
        catching { window.wm.removeViewImmediate(window.root) }
        if (windows.isEmpty()) stopWatchingDisplays()
    }

    private fun removeAll() {
        val all = windows.values.toList()
        windows.clear()
        all.forEach { remove(it) }
        stopWatchingDisplays()
    }

    // ------------------------------------------------------------------ screen on / dozing

    /** Shown only while its display is on: not on the always-on display, not with the screen off. */
    private fun showIfOn(window: IslandWindow) {
        val state = appContext()?.getSystemService(DisplayManager::class.java)?.getDisplay(window.displayId)?.state
        val visibility = if (state == Display.STATE_ON) View.VISIBLE else View.GONE
        if (window.root.visibility != visibility) window.root.visibility = visibility
    }

    /** Watches the displays' power state, only while a window is up. */
    private fun watchDisplays() {
        if (displays != null) return
        val dm = appContext()?.getSystemService(DisplayManager::class.java) ?: return
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayChanged(displayId: Int) {
                windows[displayId]?.let { catching { showIfOn(it) } }
            }

            override fun onDisplayAdded(displayId: Int) = Unit

            override fun onDisplayRemoved(displayId: Int) {
                windows.remove(displayId)?.let { catching { remove(it) } }
            }
        }
        dm.registerDisplayListener(listener, main)
        displays = listener
    }

    private fun stopWatchingDisplays() {
        val listener = displays ?: return
        displays = null
        catching { appContext()?.getSystemService(DisplayManager::class.java)?.unregisterDisplayListener(listener) }
    }

    /** System UI's application, once it exists (it doesn't yet while the hooks install). */
    private fun appContext(): Context? = catching {
        Class.forName("android.app.ActivityThread").getMethod("currentApplication").invoke(null) as? Context
    }.getOrNull()
}
