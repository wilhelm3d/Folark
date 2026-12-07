package org.arkikeskus.launcher.device

import android.graphics.RectF
import android.view.DisplayCutout
import android.view.Surface
import androidx.compose.runtime.Immutable
import org.arkikeskus.launcher.model.ScreenType
import org.arkikeskus.launcher.model.catching
import kotlin.math.abs
import kotlin.math.min

/**
 * A rectangle in window pixels. Folark's own type instead of [RectF] so the geometry below is plain
 * Kotlin and its unit tests run on the JVM without Android's graphics classes.
 */
@Immutable
data class HoleRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f
    val isEmpty: Boolean get() = width <= 0f || height <= 0f

    /** The same rectangle as Android's [RectF], for drawing and for Android APIs. */
    fun toRectF(): RectF = RectF(left, top, right, bottom)
}

/** Which display edge the camera hole sits on in the current rotation. */
enum class CutoutEdge { TOP, LEFT, RIGHT, BOTTOM }

/**
 * The camera hole as Folark uses it: the tight bounds of the visible hole, the edge it sits on, its
 * centre and radius. The status bar flows around it, the live pill starts below it, and the island
 * (WP7) is placed around it.
 */
@Immutable
data class CameraHole(val rect: HoleRect, val edge: CutoutEdge) {
    val centerX: Float get() = rect.centerX
    val centerY: Float get() = rect.centerY

    /** Half the hole's shorter side: the punch-hole's radius. */
    val radius: Float get() = min(rect.width, rect.height) / 2f
}

/** Android's four per-edge cutout rectangles, as reported for the current rotation (null = none). */
@Immutable
data class CutoutBands(
    val top: HoleRect? = null,
    val left: HoleRect? = null,
    val right: HoleRect? = null,
    val bottom: HoleRect? = null,
)

/** Whether the measured hole is where the razr fold's profile says it should be. */
sealed interface HoleCheck {
    /** The hole is where expected. */
    data object Matches : HoleCheck

    /** The screen reports no camera hole. */
    data object NoHole : HoleCheck

    /** The hole is somewhere else; [reason] says where, for the log and Support. */
    data class Mismatch(val reason: String) : HoleCheck
}

/**
 * Finds the camera hole from what Android reports and checks it against the razr fold's two
 * screens. Until WP1 this logic lived twice (the status bar and the live pill's clearance); both
 * now ask here.
 *
 * Android's `boundingRect` for an edge can be looser than the visible hole: on the razr's inner
 * screen it reaches the right edge (2080–2232 px) while the hole is 2098–2174 px. So the tight
 * bounds of the cutout path win whenever they lie inside that edge's band.
 *
 * Fold and unfold swap displays without recreating the activity, so callers read it again whenever
 * the cutout insets change and never cache it per view.
 */
object CutoutGeometry {

    /** How far the cover's hole centre may sit off the middle, as a share of the screen width. */
    private const val COVER_CENTRE_TOLERANCE = 0.05f

    /** The inner hole's centre lies right of this share of the screen width. */
    private const val INNER_RIGHT_SHARE = 0.8f

    /** Either hole lies within this share of the screen height from its top edge. */
    private const val TOP_BAND_SHARE = 0.2f

    /** Reads the hole from [cutout] (a window's insets); null when the screen has none. */
    fun read(cutout: DisplayCutout?): CameraHole? {
        if (cutout == null) return null
        val bands = CutoutBands(
            top = cutout.boundingRectTop.toHoleRect(),
            left = cutout.boundingRectLeft.toHoleRect(),
            right = cutout.boundingRectRight.toHoleRect(),
            bottom = cutout.boundingRectBottom.toHoleRect(),
        )
        val path = catching {
            cutout.cutoutPath?.let { p -> RectF().also { p.computeBounds(it, true) } }
        }.getOrNull()?.let { HoleRect(it.left, it.top, it.right, it.bottom) }
        return pick(bands, path)
    }

    /**
     * The hole from the edge [bands] and the cutout [path]'s bounds: the first non-empty band (a
     * phone has one hole per screen), refined to the path's tight bounds when the path's centre lies
     * inside that band across the edge (its y for top/bottom, its x for left/right).
     */
    fun pick(bands: CutoutBands, path: HoleRect?): CameraHole? {
        val (edge, band) = listOf(
            CutoutEdge.TOP to bands.top,
            CutoutEdge.LEFT to bands.left,
            CutoutEdge.RIGHT to bands.right,
            CutoutEdge.BOTTOM to bands.bottom,
        ).firstOrNull { (_, r) -> r != null && !r.isEmpty } ?: return null
        band!!
        val tight = path?.takeIf { p ->
            !p.isEmpty && when (edge) {
                CutoutEdge.TOP, CutoutEdge.BOTTOM -> p.centerY in band.top..band.bottom
                CutoutEdge.LEFT, CutoutEdge.RIGHT -> p.centerX in band.left..band.right
            }
        }
        return CameraHole(tight ?: band, edge)
    }

    /**
     * Checks [hole] against where the razr fold's [screen] has its camera, in the screen's natural
     * (portrait) orientation: the cover's hole is centred at the top, the inner screen's is in the
     * top-right corner. [width] and [height] are the window's size in the current [rotation]
     * (a `Surface.ROTATION_*` value). A mismatch means the profile is wrong for this phone or
     * build: callers then fall back to placing things below the status bar and report it.
     */
    fun check(hole: CameraHole?, screen: ScreenType, width: Int, height: Int, rotation: Int): HoleCheck {
        if (hole == null) return HoleCheck.NoHole
        if (width <= 0 || height <= 0) return HoleCheck.Mismatch("window has no size yet")
        val quarter = rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270
        val naturalW = if (quarter) height else width
        val naturalH = if (quarter) width else height
        val (x, y) = toNatural(hole.centerX, hole.centerY, rotation, naturalW, naturalH)
        if (y > naturalH * TOP_BAND_SHARE) {
            return HoleCheck.Mismatch("hole centre at y=${y.toInt()} px is not near the top (height $naturalH px)")
        }
        return when (screen) {
            ScreenType.OUTER -> if (abs(x - naturalW / 2f) <= naturalW * COVER_CENTRE_TOLERANCE) {
                HoleCheck.Matches
            } else {
                HoleCheck.Mismatch("cover hole centre at x=${x.toInt()} px, expected the middle of $naturalW px")
            }
            ScreenType.INNER -> if (x > naturalW * INNER_RIGHT_SHARE) {
                HoleCheck.Matches
            } else {
                HoleCheck.Mismatch("inner hole centre at x=${x.toInt()} px, expected the right fifth of $naturalW px")
            }
        }
    }

    /**
     * A point in the current rotation's window coordinates, turned back into the screen's natural
     * orientation ([naturalW] × [naturalH]). At ROTATION_90 the natural top edge is on the left,
     * at ROTATION_270 on the right.
     */
    internal fun toNatural(x: Float, y: Float, rotation: Int, naturalW: Int, naturalH: Int): Pair<Float, Float> =
        when (rotation) {
            Surface.ROTATION_90 -> (naturalW - y) to x
            Surface.ROTATION_180 -> (naturalW - x) to (naturalH - y)
            Surface.ROTATION_270 -> y to (naturalH - x)
            else -> x to y
        }

    /** The inverse of [toNatural]: a natural-orientation point in the given [rotation]'s coordinates. */
    internal fun fromNatural(x: Float, y: Float, rotation: Int, naturalW: Int, naturalH: Int): Pair<Float, Float> =
        when (rotation) {
            Surface.ROTATION_90 -> y to (naturalW - x)
            Surface.ROTATION_180 -> (naturalW - x) to (naturalH - y)
            Surface.ROTATION_270 -> (naturalH - y) to x
            else -> x to y
        }

    private fun android.graphics.Rect?.toHoleRect(): HoleRect? =
        this?.takeIf { it.width() > 0 && it.height() > 0 }?.let {
            HoleRect(it.left.toFloat(), it.top.toFloat(), it.right.toFloat(), it.bottom.toFloat())
        }
}
