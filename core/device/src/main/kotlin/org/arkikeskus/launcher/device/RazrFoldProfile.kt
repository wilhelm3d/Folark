package org.arkikeskus.launcher.device

import android.app.Activity
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.onEach
import org.arkikeskus.launcher.model.ScreenType
import org.arkikeskus.launcher.model.catching

/**
 * What Folark knows about the screen it is on right now: which of the razr fold's two screens, its
 * window size, density and rotation, and the camera hole with its check against the profile.
 */
@Immutable
data class DisplaySnapshot(
    val screen: ScreenType,
    val widthPx: Int,
    val heightPx: Int,
    val densityDpi: Int,
    val rotation: Int,
    val hole: CameraHole?,
    val holeCheck: HoleCheck,
)

/**
 * The razr fold as Folark sees it: one display id whose panel changes when the phone folds or
 * unfolds (the cover is 1080 × 2520 px, the inner screen 2232 × 2484 px), without the activity
 * being recreated. So nothing here is cached per view: [snapshot] reads the window as it is now and
 * [watch] reads it again whenever the display changes.
 *
 * Posture (closed, half open, laptop, tent) stays with `FoldStateMonitor` in `:core:launcher`; this
 * only answers "which screen, how big, where is the hole", and sits below `:core:launcher` so every
 * module can use it.
 */
object RazrFoldProfile {
    private const val TAG = "FolarkDevice"

    /** The inner screen is at least this wide on its short side; the cover is about 411 dp. */
    private const val INNER_MIN_SHORT_SIDE_DP = 600

    /** Which screen [context] is on now, from its configuration (updated on fold and unfold). */
    fun screenOf(context: Context): ScreenType =
        if (context.resources.configuration.smallestScreenWidthDp >= INNER_MIN_SHORT_SIDE_DP) ScreenType.INNER else ScreenType.OUTER

    /** The screen [activity] is on, read now from its window. */
    fun snapshot(activity: Activity): DisplaySnapshot {
        val bounds = activity.windowManager.currentWindowMetrics.bounds
        val rotation = catching { activity.display?.rotation }.getOrNull() ?: Surface.ROTATION_0
        val screen = screenOf(activity)
        val hole = CutoutGeometry.read(activity.window?.decorView?.rootWindowInsets?.displayCutout)
        return DisplaySnapshot(
            screen = screen,
            widthPx = bounds.width(),
            heightPx = bounds.height(),
            densityDpi = activity.resources.configuration.densityDpi,
            rotation = rotation,
            hole = hole,
            holeCheck = CutoutGeometry.check(hole, screen, bounds.width(), bounds.height(), rotation),
        )
    }

    /**
     * [activity]'s screen, read again whenever its display changes (fold, unfold, rotation, size).
     * A camera hole that disagrees with the profile is logged once per change, so a new build or
     * a different phone shows up in the log and in Settings ▸ Support.
     */
    fun watch(activity: Activity): Flow<DisplaySnapshot> = callbackFlow {
        val displays = activity.getSystemService(DisplayManager::class.java)
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) {
                if (displayId == activity.display?.displayId) trySend(snapshot(activity))
            }
        }
        trySend(snapshot(activity))
        displays?.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
        awaitClose { displays?.unregisterDisplayListener(listener) }
    }.distinctUntilChanged().onEach { s ->
        val check = s.holeCheck
        if (check is HoleCheck.Mismatch) Log.w(TAG, "camera hole on ${s.screen}: ${check.reason}")
    }
}
