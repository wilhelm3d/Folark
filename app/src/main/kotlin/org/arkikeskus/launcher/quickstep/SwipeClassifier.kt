package org.arkikeskus.launcher.quickstep

import kotlin.math.abs

/**
 * Tells the system gestures apart for one finger that starts at the bottom edge, from plain
 * positions and times (no Android types, so it is unit-tested): swipe up = home, swipe up and hold
 * = Recents. Folark's [SwipeGestures] feeds it the touches Android's gesture monitor sees.
 *
 * - [Result.PILFER]: the finger has clearly gone up; the gesture is the system's, so the app under
 *   it stops getting the touch.
 * - [Result.RECENTS]: the finger went up far enough and has stayed still for a moment.
 * - [Result.HOME]: lifted after going up far enough, or flicked up fast.
 * - [Result.CANCEL]: the touch was taken, but the finger came back down or the gesture was
 *   cancelled: the app comes back.
 *
 * Mostly sideways along the bottom (quick switch) is left alone for now: nothing is pilfered.
 */
internal class SwipeClassifier(private val config: Config) {

    /** All distances in pixels, speeds in pixels per second. */
    data class Config(
        /** How high the strip at the bottom is where a gesture may start. */
        val bottomZonePx: Float,
        /** How far up before the touch is taken from the app. */
        val pilferPx: Float,
        /** How far up a lift has to be to go home (a fast flick goes home anyway). */
        val homePx: Float,
        /** An upward flick at least this fast goes home. */
        val flingPxPerSec: Float,
        /** How far up the finger has to be before holding still opens Recents. */
        val holdPx: Float,
        /** How long the finger has to stay still for Recents. */
        val holdMs: Long,
        /** Moving less than this still counts as holding still. */
        val holdStillPx: Float,
    )

    enum class Result { NONE, PILFER, HOME, RECENTS, CANCEL }

    private var tracking = false
    private var pilfered = false
    private var done = false
    private var startX = 0f
    private var startY = 0f
    private var stillY = 0f
    private var stillSince = 0L
    private var lastX = 0f
    private var lastY = 0f
    private var lastT = 0L

    /** The last few positions, for the speed at the lift (y, time). */
    private val recentY = FloatArray(SAMPLES)
    private val recentT = LongArray(SAMPLES)
    private var samples = 0

    /** True while a gesture from the bottom edge is being followed. */
    val isTracking: Boolean get() = tracking && !done

    /** When [checkHold] should next be asked (the finger may hold still without any move events). */
    val holdDeadline: Long get() = stillSince + config.holdMs

    /** True once the touch has been taken from the app (and not yet ended). */
    val isPilfered: Boolean get() = tracking && pilfered && !done

    /** How far up the finger is from where it started (pixels; negative below the start). */
    val distanceUp: Float get() = startY - lastY

    /** How far sideways the finger is from where it started (pixels). */
    val distanceSideways: Float get() = lastX - startX

    /**
     * A finger went down at ([x], [y]) on a screen [screenHeight] high. [allowed] is false while
     * the system has gestures off (lock screen, notification shade, pinned app ...).
     */
    fun down(x: Float, y: Float, t: Long, screenHeight: Float, allowed: Boolean): Result {
        reset()
        if (!allowed || y < screenHeight - config.bottomZonePx) return Result.NONE
        tracking = true
        startX = x
        startY = y
        lastX = x
        stillY = y
        stillSince = t
        add(y, t)
        return Result.NONE
    }

    fun move(x: Float, y: Float, t: Long): Result {
        if (!tracking || done) return Result.NONE
        lastX = x
        add(y, t)
        val up = startY - y
        val sideways = abs(x - startX)
        if (!pilfered) {
            // Mostly sideways along the bottom: quick switch, not handled yet. Let the app have it.
            if (sideways > config.pilferPx * 2 && up < config.pilferPx) {
                tracking = false
                return Result.NONE
            }
        }
        if (abs(y - stillY) > config.holdStillPx) {
            stillY = y
            stillSince = t
        }
        if (!pilfered && up > config.pilferPx && up > sideways) {
            pilfered = true
            return Result.PILFER
        }
        return checkHold(t)
    }

    /** Recents once the finger, high enough, has stayed still for [Config.holdMs]. */
    fun checkHold(t: Long): Result {
        if (!tracking || done || !pilfered) return Result.NONE
        if (startY - lastY >= config.holdPx && t - stillSince >= config.holdMs) {
            done = true
            return Result.RECENTS
        }
        return Result.NONE
    }

    fun up(x: Float, y: Float, t: Long): Result {
        if (!tracking || done) {
            reset()
            return Result.NONE
        }
        lastX = x
        add(y, t)
        val up = startY - y
        val speed = upwardSpeed()
        val home = pilfered && (up >= config.homePx || (up > config.pilferPx && speed >= config.flingPxPerSec))
        val wasPilfered = pilfered
        reset()
        return when {
            home -> Result.HOME
            wasPilfered -> Result.CANCEL
            else -> Result.NONE
        }
    }

    /** A second finger or a cancelled touch: [Result.CANCEL] if the touch had been taken. */
    fun cancel(): Result {
        val wasPilfered = tracking && pilfered && !done
        reset()
        return if (wasPilfered) Result.CANCEL else Result.NONE
    }

    private fun reset() {
        tracking = false
        pilfered = false
        done = false
        samples = 0
    }

    private fun add(y: Float, t: Long) {
        val i = samples % SAMPLES
        recentY[i] = y
        recentT[i] = t
        samples++
        lastY = y
        lastT = t
    }

    /** Upward speed over the last [SPEED_WINDOW_MS] (pixels per second; negative when going down). */
    private fun upwardSpeed(): Float {
        val count = minOf(samples, SAMPLES)
        if (count < 2) return 0f
        var oldest = (samples - 1) % SAMPLES
        for (k in 1 until count) {
            val i = (samples - 1 - k) % SAMPLES
            if (lastT - recentT[i] > SPEED_WINDOW_MS) break
            oldest = i
        }
        val dt = lastT - recentT[oldest]
        if (dt <= 0) return 0f
        return (recentY[oldest] - lastY) * 1000f / dt
    }

    private companion object {
        const val SAMPLES = 16
        const val SPEED_WINDOW_MS = 80L
    }
}
