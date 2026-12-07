package org.arkikeskus.launcher.quickstep

import org.arkikeskus.launcher.system.SystemUiStates
import android.app.Service
import android.content.ComponentName
import android.content.Intent
import android.graphics.Region
import android.os.Build
import org.arkikeskus.launcher.device.Platform
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import org.arkikeskus.launcher.model.catching

/**
 * Folark as Android's Recents app (the "folark-recents" Magisk module makes Folark a system app
 * and names it Android's Recents). System UI then binds this service instead of the system
 * launcher's, and Folark owns the gestures and keys:
 *
 * - swipe up from the bottom: home (Folark);
 * - swipe up and hold: Folark Recents;
 * - the Recents key, the taskbar's Recents button, Alt+Tab: Folark Recents.
 *
 * Back stays System UI's own, so it works whatever happens here. Without the module nobody binds
 * this (System UI only looks at system apps), so an ordinary install never runs it.
 */
class QuickstepService : Service(), LauncherProxyBinder.Listener, SwipeGestures.Actions {

    private val main = Handler(Looper.getMainLooper())
    private lateinit var binder: LauncherProxyBinder
    private var gestures: SwipeGestures? = null

    @Volatile private var systemUiState = 0L

    /** WM Shell's recent-tasks interface, handed over by System UI at [onInitialize]. */
    @Volatile private var recentTasks: IBinder? = null

    override fun onCreate() {
        super.onCreate()
        binder = LauncherProxyBinder(this)
        // The transaction numbers in RecentsTransition were read from this phone's launcher. A Play
        // system update can change them, so a broken gesture is identifiable from a bug report.
        Log.i(TAG, "recents on ${Build.FINGERPRINT} (${Platform.buildIncremental})")
    }

    override fun onBind(intent: Intent?): IBinder {
        Log.i(TAG, "System UI connected (${intent?.action})")
        if (gestures == null) {
            gestures = SwipeGestures(this, this, { systemUiState }, { recentTasks }).also { it.start() }
        }
        return binder
    }

    override fun onUnbind(intent: Intent?): Boolean {
        Log.i(TAG, "System UI disconnected")
        gestures?.stop()
        gestures = null
        SystemUiStates.onQuickstepGone()
        return false
    }

    override fun onDestroy() {
        gestures?.stop()
        gestures = null
        SystemUiStates.onQuickstepGone()
        super.onDestroy()
    }

    // --- System UI's calls (binder threads) ---

    override fun onInitialize(extras: Bundle?) {
        Log.i(TAG, "initialized by System UI: ${extras?.keySet()?.sorted()}")
        recentTasks = extras?.getBinder(RECENT_TASKS_KEY)
    }

    override fun onOverviewToggle() {
        main.post { openRecents(toggle = true) }
    }

    override fun onOverviewShown(fromAltTab: Boolean) {
        main.post { openRecents(toggle = false) }
    }

    override fun onOverviewHidden(fromAltTab: Boolean, fromHomeKey: Boolean) = Unit

    override fun onNavBarRegion(region: Region?) {
        Log.i(TAG, "nav bar region ${region?.bounds}")
    }

    override fun onSystemUiState(flags: Long, displayId: Int) {
        // Only the display the gesture monitor watches: another display's flags would switch the
        // gestures off (or on) for no reason on a foldable.
        if (displayId == android.view.Display.DEFAULT_DISPLAY) {
            systemUiState = flags
            // The same flags, for the taskbar and the island (SystemUiState).
            SystemUiStates.onQuickstepFlags(flags)
        }
    }

    // --- Gestures (the gesture thread) ---

    override fun home() {
        startActivity(
            Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_HOME)
                .setPackage(packageName)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED),
        )
    }

    override fun recents() {
        main.post { openRecents(toggle = false) }
    }

    private fun openRecents(toggle: Boolean) {
        catching {
            startActivity(
                Intent()
                    .setComponent(ComponentName(packageName, "$packageName.recents.RecentsActivity"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra(EXTRA_TOGGLE, toggle),
            )
        }.onFailure { Log.w(TAG, "can't open Folark Recents", it) }
    }

    private companion object {
        const val TAG = "FolarkQS"
        /** The same extra the Vector module sends (RecentsHook.EXTRA_TOGGLE). */
        const val EXTRA_TOGGLE = "org.arkikeskus.launcher.extra.TOGGLE"
        /** The key System UI hands WM Shell's recent-tasks interface under (onInitialize). */
        const val RECENT_TASKS_KEY = "com.android.wm.shell.recents.IRecentTasks"
    }
}
