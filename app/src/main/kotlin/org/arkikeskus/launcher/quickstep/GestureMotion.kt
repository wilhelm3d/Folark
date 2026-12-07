package org.arkikeskus.launcher.quickstep

import org.arkikeskus.launcher.model.GestureBackAnim
import org.arkikeskus.launcher.model.GestureHomeAnim
import org.arkikeskus.launcher.model.GestureRecentsAnim
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/**
 * Where the app's window is during a system gesture: scaled and turned around its middle, moved
 * by ([tx], [ty]) from where it normally sits, faded, and with [cropTop] / [cropBottom] (shares of
 * its height) cut away. [RecentsTransition] puts it on the window's surface.
 */
internal data class Pose(
    val scaleX: Float = 1f,
    val scaleY: Float = 1f,
    val tx: Float = 0f,
    val ty: Float = 0f,
    /** Degrees, clockwise. */
    val rotation: Float = 0f,
    val alpha: Float = 1f,
    val cropTop: Float = 0f,
    val cropBottom: Float = 0f,
) {
    fun lerp(to: Pose, t: Float) = Pose(
        lerp(scaleX, to.scaleX, t),
        lerp(scaleY, to.scaleY, t),
        lerp(tx, to.tx, t),
        lerp(ty, to.ty, t),
        lerp(rotation, to.rotation, t),
        lerp(alpha, to.alpha, t),
        lerp(cropTop, to.cropTop, t),
        lerp(cropBottom, to.cropBottom, t),
    )

    /** Safe to hand to the surface: no negative size, alpha and crop within 0..1. */
    fun clamped() = copy(
        scaleX = scaleX.coerceAtLeast(0.01f),
        scaleY = scaleY.coerceAtLeast(0.01f),
        alpha = alpha.coerceIn(0f, 1f),
        cropTop = cropTop.coerceIn(0f, 1f),
        cropBottom = cropBottom.coerceIn(0f, 1f - cropTop.coerceIn(0f, 1f)),
    )

    companion object {
        val FULL = Pose()
    }
}

/**
 * The gesture animations (Settings ▸ Recents ▸ Animations ▸ Gestures), as plain maths so they are
 * unit-tested: the window under the finger ([drag]) and the way to the end ([home], [recents],
 * [back]) for a time `t` 0..1 over [durationMs].
 */
internal object GestureMotion {

    /** The window shrinks to this at the top of the drag (window styles). */
    const val MIN_DRAG_SCALE = 0.45f
    private const val SIDEWAYS_FOLLOW = 0.6f

    /**
     * The window while the finger moves: [progress] 0 (at the edge) .. 1 (half the screen up),
     * [dx] sideways and [dy] up from where it started; the window is [h] tall.
     */
    fun drag(style: GestureHomeAnim, progress: Float, dx: Float, dy: Float, h: Float): Pose {
        val p = progress.coerceIn(0f, 1f)
        return when (style) {
            GestureHomeAnim.FULL_SLIDE -> Pose(ty = 0f - dy.coerceAtLeast(0f))
            GestureHomeAnim.FULL_FADE -> Pose(scaleX = 1f - 0.04f * p, scaleY = 1f - 0.04f * p, alpha = 1f - 0.7f * p)
            GestureHomeAnim.FULL_WIPE -> Pose(cropBottom = (dy / h).coerceIn(0f, 1f))
            else -> {
                val s = 1f - (1f - MIN_DRAG_SCALE) * p
                // Shrinks around its middle with its bottom edge under the finger.
                Pose(scaleX = s, scaleY = s, tx = dx * SIDEWAYS_FOLLOW, ty = h * (1f - s) / 2f - dy)
            }
        }
    }

    /** How long each end takes at normal speed (ms); [speed] > 1 is faster. */
    fun durationMs(style: GestureHomeAnim, speed: Float) = scaled(
        when (style) {
            GestureHomeAnim.TOSS -> 360
            GestureHomeAnim.SPIRAL -> 420
            GestureHomeAnim.FULL_SLIDE, GestureHomeAnim.FULL_FADE, GestureHomeAnim.FULL_WIPE -> 320
            else -> 300
        },
        speed,
    )

    fun durationMs(style: GestureRecentsAnim, speed: Float) = scaled(
        when (style) {
            GestureRecentsAnim.SWING, GestureRecentsAnim.PULSE -> 380
            else -> 340
        },
        speed,
    )

    fun durationMs(style: GestureBackAnim, speed: Float) = scaled(
        when (style) {
            GestureBackAnim.INSTANT -> 0
            GestureBackAnim.SPRING -> 450
            GestureBackAnim.BOUNCE -> 500
            GestureBackAnim.OVERSHOOT, GestureBackAnim.POP -> 360
            else -> 280
        },
        speed,
    )

    /** Going home from [from]; [side] is which way the finger went sideways (sign only). */
    fun home(style: GestureHomeAnim, from: Pose, t: Float, w: Float, h: Float, side: Float): Pose {
        val e = easeOut(t)
        val dir = if (side < 0f) -1f else 1f
        return when (style) {
            GestureHomeAnim.SHRINK -> from.lerp(Pose(0.2f, 0.2f, 0f, -0.08f * h, alpha = 0f), e)
            GestureHomeAnim.FLY_UP -> from.lerp(Pose(0.5f, 0.5f, from.tx, -h, alpha = 0.3f), easeInOut(t))
            GestureHomeAnim.DISSOLVE -> from.lerp(Pose(1.1f, 1.1f, 0f, 0f, alpha = 0f), e)
            GestureHomeAnim.TOSS -> from.lerp(Pose(0.45f, 0.45f, dir * w * 0.8f, -0.7f * h, rotation = dir * 35f, alpha = 0f), easeInOut(t))
            GestureHomeAnim.CURTAIN -> from.lerp(from.copy(cropTop = 0.5f, cropBottom = 0.5f, alpha = 0.2f), easeInOut(t))
            GestureHomeAnim.SLIDE -> from.lerp(from.copy(tx = dir * w * 1.1f), e)
            GestureHomeAnim.SPIRAL -> from.lerp(Pose(0.02f, 0.02f, 0f, -0.1f * h, rotation = dir * 540f, alpha = 0f), easeInOut(t))
            GestureHomeAnim.FULL_SLIDE -> from.lerp(Pose(ty = -h), e)
            GestureHomeAnim.FULL_FADE -> from.lerp(Pose(alpha = 0f), e)
            GestureHomeAnim.FULL_WIPE -> from.lerp(Pose(cropBottom = 1f), e)
        }.clamped()
    }

    /** Becoming Recents: settles as a card for most of the time, then makes way for the screen. */
    fun recents(style: GestureRecentsAnim, from: Pose, t: Float, w: Float, h: Float): Pose {
        val settle = (t / SETTLE).coerceIn(0f, 1f)
        val leave = easeIn(((t - SETTLE) / (1f - SETTLE)).coerceIn(0f, 1f))
        val e = easeOut(settle)
        fun card(to: Pose, ease: Float = e) = from.lerp(to, ease).let { it.copy(alpha = it.alpha * (1f - leave)) }
        return when (style) {
            GestureRecentsAnim.CARD -> card(Pose(0.5f, 0.5f, 0f, -0.05f * h))
            GestureRecentsAnim.TILT -> card(Pose(0.5f, 0.5f, 0f, -0.05f * h, rotation = -8f))
            GestureRecentsAnim.SWING -> card(Pose(0.5f, 0.5f, -0.1f * w, -0.05f * h, rotation = 15f), backOut(settle))
            GestureRecentsAnim.GLIDE -> card(Pose(0.45f, 0.45f, -0.28f * w, -0.05f * h))
            GestureRecentsAnim.PULSE -> {
                val beat = 1f + 0.08f * sin(PI.toFloat() * settle)
                card(Pose(0.5f, 0.5f, 0f, -0.05f * h)).let { it.copy(scaleX = it.scaleX * beat, scaleY = it.scaleY * beat) }
            }
            GestureRecentsAnim.SQUEEZE -> card(Pose(0.62f, 0.34f, 0f, -0.05f * h))
            GestureRecentsAnim.SINK -> card(Pose(0.5f, 0.5f, 0f, 0.3f * h))
            GestureRecentsAnim.FULL_SLIDE -> from.lerp(Pose(ty = -h), easeOut(t))
            GestureRecentsAnim.FULL_FADE -> from.lerp(Pose(alpha = 0f), easeOut(t))
            GestureRecentsAnim.FULL_WIPE -> from.lerp(Pose(cropBottom = 1f), easeOut(t))
        }.clamped()
    }

    /** Back into the app from [from]. */
    fun back(style: GestureBackAnim, from: Pose, t: Float, h: Float): Pose {
        val e = easeOut(t)
        return when (style) {
            GestureBackAnim.SPRING -> from.lerp(Pose.FULL, spring(t))
            GestureBackAnim.SMOOTH -> from.lerp(Pose.FULL, e)
            GestureBackAnim.OVERSHOOT -> from.lerp(Pose.FULL, backOut(t))
            GestureBackAnim.BOUNCE -> from.lerp(Pose.FULL, bounceOut(t))
            GestureBackAnim.FADE -> Pose(alpha = lerp(0.15f, 1f, e))
            GestureBackAnim.POP -> {
                val bump = 1f + 0.06f * sin(PI.toFloat() * t)
                from.lerp(Pose.FULL, e).let { it.copy(scaleX = it.scaleX * bump, scaleY = it.scaleY * bump) }
            }
            GestureBackAnim.INSTANT -> Pose.FULL
            GestureBackAnim.FULL_SLIDE -> Pose(ty = -(1f - e) * 0.4f * h)
            GestureBackAnim.FULL_FADE -> Pose(alpha = e)
            GestureBackAnim.FULL_WIPE -> Pose(cropBottom = 1f - e)
        }.let { if (t >= 1f) Pose.FULL else it }.clamped()
    }

    // --- Easing ---

    private const val SETTLE = 0.7f

    fun easeOut(t: Float): Float = 1f - (1f - t) * (1f - t) * (1f - t)
    fun easeIn(t: Float): Float = t * t * t
    fun easeInOut(t: Float): Float = if (t < 0.5f) 4f * t * t * t else 1f - (-2f * t + 2f).let { it * it * it } / 2f

    /** Past the end a little, then back (about 10 %). */
    fun backOut(t: Float): Float {
        val c1 = 1.70158f
        val c3 = c1 + 1f
        val u = t - 1f
        return 1f + c3 * u * u * u + c1 * u * u
    }

    /** A damped spring: a couple of wobbles that die away by t = 1. */
    fun spring(t: Float): Float = if (t >= 1f) 1f else 1f - exp(-5f * t) * cos(4.5f * PI.toFloat() * t)

    fun bounceOut(t: Float): Float {
        val n = 7.5625f
        val d = 2.75f
        return when {
            t < 1f / d -> n * t * t
            t < 2f / d -> (t - 1.5f / d).let { n * it * it + 0.75f }
            t < 2.5f / d -> (t - 2.25f / d).let { n * it * it + 0.9375f }
            else -> (t - 2.625f / d).let { n * it * it + 0.984375f }
        }
    }

    private fun scaled(ms: Int, speed: Float): Long = (ms / speed.coerceAtLeast(0.1f)).toLong()
}

private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
