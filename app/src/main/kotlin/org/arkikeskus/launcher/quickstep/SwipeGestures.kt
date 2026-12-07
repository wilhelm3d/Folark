package org.arkikeskus.launcher.quickstep

import org.arkikeskus.launcher.system.SystemUiFlags
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.InputChannel
import android.view.InputEvent
import android.view.InputEventReceiver
import android.view.MotionEvent
import android.view.WindowManager
import org.arkikeskus.launcher.model.catching

/**
 * The bottom-edge gestures while Folark is Android's Recents: Android's gesture monitor (the
 * same one the system launcher uses, allowed to Folark as the Recents app) shows every touch on
 * the screen, [SwipeClassifier] tells home and Recents apart, and [actions] carries them out.
 *
 * Runs on a thread of its own, so a busy Folark screen never delays a gesture.
 */
internal class SwipeGestures(
    private val context: Context,
    private val actions: Actions,
    /** Android's system-UI state flags (lock screen, shade ...), as System UI last sent them. */
    private val systemUiState: () -> Long,
    /** WM Shell's recent-tasks interface (from System UI), for the live window move; null = plain. */
    private val recentTasks: () -> android.os.IBinder?,
) {
    interface Actions {
        fun home()
        fun recents()
    }

    private val thread = HandlerThread("folark-swipe").apply { start() }
    private val handler = Handler(thread.looper)
    private val density = context.resources.displayMetrics.density
    private val classifier = SwipeClassifier(
        SwipeClassifier.Config(
            bottomZonePx = bottomZone(),
            pilferPx = 16 * density,
            homePx = 56 * density,
            flingPxPerSec = 500 * density,
            holdPx = 96 * density,
            holdMs = 180,
            holdStillPx = 6 * density,
        ),
    )

    private var monitor: Any? = null
    private var receiver: InputEventReceiver? = null

    /** Set by [stop]: the handler thread is quitting, so nothing may be posted to it again. */
    private var stopped = false
    private val holdCheck = Runnable { deliver(classifier.checkHold(SystemClock.uptimeMillis())) }

    /** The live window move of the gesture in progress (Phase 2), if WM Shell is reachable. */
    private var transition: RecentsTransition? = null
    private var gestureScreenHeight = 0f
    private val fallback = object : RecentsTransition.Fallback {
        override fun home() = actions.home()
        override fun recents() = actions.recents()
    }

    fun start() {
        if (stopped) return
        handler.post { open() }
    }

    fun stop() {
        if (stopped) return
        stopped = true
        handler.post {
            close()
            thread.quitSafely()
        }
    }

    private fun open() {
        if (monitor != null) return
        catching {
            val global = Class.forName("android.hardware.input.InputManagerGlobal").getMethod("getInstance").invoke(null)
            val m = global.javaClass.getMethod("monitorGestureInput", String::class.java, Int::class.javaPrimitiveType)
                .invoke(global, MONITOR_NAME, Display.DEFAULT_DISPLAY)!!
            val channel = m.javaClass.getMethod("getInputChannel").invoke(m) as InputChannel
            monitor = m
            receiver = Receiver(channel, thread.looper)
            Log.i(TAG, "gesture monitor open (bottom zone ${bottomZone()}px)")
        }.onFailure { Log.w(TAG, "can't open the gesture monitor", it) }
    }

    private fun close() {
        handler.removeCallbacks(holdCheck)
        catching { receiver?.dispose() }
        catching { monitor?.let { it.javaClass.getMethod("dispose").invoke(it) } }
        receiver = null
        monitor = null
    }

    /** Takes the touch from the app. False when Android refused: the gesture must be dropped then. */
    private fun pilfer(): Boolean = catching {
        monitor?.let { it.javaClass.getMethod("pilferPointers").invoke(it) }
        true
    }.onFailure { Log.w(TAG, "can't take the touch from the app", it) }
        .getOrDefault(false)

    private fun onMotion(event: MotionEvent) {
        val t = event.eventTime
        val result = when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                gestureScreenHeight = screenHeight()
                classifier.down(event.rawX, event.rawY, t, gestureScreenHeight, allowed())
            }
            MotionEvent.ACTION_MOVE -> classifier.move(event.rawX, event.rawY, t)
            MotionEvent.ACTION_UP -> classifier.up(event.rawX, event.rawY, t)
            // A second finger or a cancel ends the gesture: the app comes back.
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> classifier.cancel()
            else -> SwipeClassifier.Result.NONE
        }
        deliver(result)
        // The app's window follows the finger while the gesture is the system's.
        if (event.actionMasked == MotionEvent.ACTION_MOVE && classifier.isPilfered) {
            val up = classifier.distanceUp
            transition?.drag(up / (gestureScreenHeight * DRAG_RANGE), classifier.distanceSideways, up)
        }
        // The finger may hold still without sending moves: check again when the hold would be done.
        handler.removeCallbacks(holdCheck)
        if (classifier.isTracking) {
            handler.postAtTime(holdCheck, classifier.holdDeadline + 1)
        }
    }

    private fun deliver(result: SwipeClassifier.Result) {
        when (result) {
            SwipeClassifier.Result.PILFER -> {
                // If the pilfer failed the app keeps receiving the stream: acting on the lift too
                // would both scroll the app and open home, so the gesture is dropped instead.
                if (pilfer()) startTransition() else deliver(classifier.cancel())
            }
            SwipeClassifier.Result.HOME -> endWith(RecentsTransition.End.HOME) { actions.home() }
            SwipeClassifier.Result.RECENTS -> endWith(RecentsTransition.End.RECENTS) { actions.recents() }
            SwipeClassifier.Result.CANCEL -> endWith(RecentsTransition.End.BACK_TO_APP) { }
            SwipeClassifier.Result.NONE -> Unit
        }
    }

    private fun startTransition() {
        // Off for this process after the shell refused the interface once (see RecentsTransition).
        if (!RecentsTransition.liveMode) return
        val shell = recentTasks() ?: return
        transition = catching { RecentsTransition(context, shell, handler, fallback).also { it.start() } }
            .onFailure { Log.w(TAG, "live move unavailable", it) }
            .getOrNull()
    }

    /** Ends the live move toward [end], or (without one) does [plain] straight away. */
    private inline fun endWith(end: RecentsTransition.End, plain: () -> Unit) {
        val live = transition
        transition = null
        catching { if (live != null) live.end(end) else plain() }
            .onFailure { Log.w(TAG, "$end failed", it) }
    }

    /** False while System UI has the gestures off or something of its own on screen. */
    private fun allowed(): Boolean = isAllowed(systemUiState())

    private fun screenHeight(): Float = catching {
        val wm = context.getSystemService(WindowManager::class.java)
        wm?.maximumWindowMetrics?.bounds?.height()?.toFloat()
            ?: wm?.currentWindowMetrics?.bounds?.height()?.toFloat()
            ?: defaultScreenHeight()
    }.getOrDefault(context.resources.displayMetrics.heightPixels.toFloat())

    @Suppress("DEPRECATION")
    private fun defaultScreenHeight(): Float {
        val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
        val size = android.graphics.Point()
        display?.getRealSize(size)
        return if (size.y > 0) size.y.toFloat() else context.resources.displayMetrics.heightPixels.toFloat()
    }

    /** Android's own height for the gesture strip at the bottom (at least 32 dp). */
    private fun bottomZone(): Float {
        val res = context.resources
        val id = res.getIdentifier("navigation_bar_gesture_height", "dimen", "android")
        val system = if (id != 0) catching { res.getDimension(id) }.getOrDefault(0f) else 0f
        return maxOf(system, 32 * res.displayMetrics.density)
    }

    private inner class Receiver(channel: InputChannel, looper: Looper) : InputEventReceiver(channel, looper) {
        override fun onInputEvent(event: InputEvent) {
            try {
                if (event is MotionEvent) onMotion(event)
            } finally {
                finishInputEvent(event, false)
            }
        }
    }

    internal companion object {
        const val TAG = "FolarkQS"
        const val MONITOR_NAME = "folark-swipe-up"
        /** The window is smallest once the finger is this share of the screen height up. */
        const val DRAG_RANGE = 0.5f

        // System UI's state flags: one copy, in :core:system (SystemUiFlags), named here for the gesture code.
        const val SCREEN_PINNING = SystemUiFlags.SCREEN_PINNING
        const val NAV_BAR_HIDDEN = SystemUiFlags.NAV_BAR_HIDDEN
        const val NOTIFICATION_PANEL_EXPANDED = SystemUiFlags.NOTIFICATION_PANEL_EXPANDED
        const val BOUNCER_SHOWING = SystemUiFlags.BOUNCER_SHOWING
        const val KEYGUARD_SHOWING = SystemUiFlags.KEYGUARD_SHOWING
        const val HOME_DISABLED = SystemUiFlags.HOME_DISABLED
        const val KEYGUARD_OCCLUDED = SystemUiFlags.KEYGUARD_OCCLUDED
        const val QUICK_SETTINGS_EXPANDED = SystemUiFlags.QUICK_SETTINGS_EXPANDED
        const val ALLOW_IGNORING_BAR_VISIBILITY = SystemUiFlags.ALLOW_IGNORING_BAR_VISIBILITY
        const val DEVICE_DOZING = SystemUiFlags.DEVICE_DOZING
        const val NAVIGATION_BAR_DISABLED = SystemUiFlags.NAVIGATION_BAR_DISABLED
        const val BLOCKING = SCREEN_PINNING or NOTIFICATION_PANEL_EXPANDED or BOUNCER_SHOWING or
            HOME_DISABLED or QUICK_SETTINGS_EXPANDED or DEVICE_DOZING or NAVIGATION_BAR_DISABLED

        /** False while System UI has the gestures off or something of its own on screen. */
        fun isAllowed(s: Long): Boolean {
            if (s and BLOCKING != 0L) return false
            // The lock screen handles its own swipe up (unless an app shows over it).
            if (s and KEYGUARD_SHOWING != 0L && s and KEYGUARD_OCCLUDED == 0L) return false
            // In fullscreen/immersive apps (NAV_BAR_HIDDEN), gestures are allowed so swiping up from the edge goes home or opens recents.
            return true
        }
    }
}
