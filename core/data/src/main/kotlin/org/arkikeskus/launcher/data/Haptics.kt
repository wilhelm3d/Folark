package org.arkikeskus.launcher.data

import org.arkikeskus.launcher.model.MotionSettings
import android.content.Context
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.View
import org.arkikeskus.launcher.model.HapticsStrength
import org.arkikeskus.launcher.model.catching

/**
 * Folark's haptic feedback, one place for every action so each kind of moment always feels the
 * same (Settings ▸ Appearance ▸ Haptics). Each [Event] is a small composition of the phone's own
 * haptic primitives where the vibration motor supports them: a crisp click to open, a rising
 * double tap as two apps meet in split screen, a soft thud as an app is closed, a gentle swell as
 * Recents opens, light ticks while dragging. Without primitive support it falls back to Android's
 * standard haptic constants. It follows the phone's touch-feedback setting (Android 13+), and
 * plays nothing for an event that is switched off.
 */
object Haptics {

    enum class Event {
        /** An app opens (from home, the drawer, the taskbar, Recents). */
        LAUNCH,
        /** Two (or three) apps come together in split screen. */
        SPLIT,
        /** One app is closed (a Recents card swiped away, a close button). */
        CLOSE,
        /** Every app is closed at once. */
        CLOSE_ALL,
        /** Recents opens. */
        RECENTS,
        /** An icon or card is picked up to drag. */
        PICK_UP,
        /** A drag crosses into a drop zone (or the next slot). */
        ZONE,
        /** A drag is dropped on its target. */
        DROP,
        /** Something snaps into place: a widget size, a home page, a stack's next widget, a slider step. */
        TICK,
        /** Something opens or switches: a folder opens or closes, edit mode starts or ends, the notifications are pulled down. */
        CONFIRM,
    }

    /** The current settings, kept up to date by the app (LauncherApplication). Process-wide on
     *  purpose: haptics play from views, overlay windows and services that have no object graph. */
    @Volatile
    var settings: MotionSettings = MotionSettings()

    /** Whether [event] plays with the current settings. */
    fun enabled(event: Event): Boolean {
        val s = settings
        if (!s.hapticsEnabled) return false
        return when (event) {
            Event.LAUNCH -> s.hapticsLaunch
            Event.SPLIT -> s.hapticsSplit
            Event.CLOSE, Event.CLOSE_ALL -> s.hapticsClose
            Event.RECENTS -> s.hapticsRecents
            Event.PICK_UP, Event.ZONE, Event.DROP -> s.hapticsDrag
            Event.TICK -> s.hapticsSnap
            Event.CONFIRM -> s.hapticsConfirm
        }
    }

    /** Plays [event] (if switched on). Safe from any thread. */
    fun play(context: Context, event: Event) {
        if (!enabled(event)) return
        if (event == Event.TICK) {
            // Fast steps (a slider, a quick page fling) stay separate ticks instead of a buzz.
            val now = android.os.SystemClock.uptimeMillis()
            if (now - lastTick < TICK_GAP_MS) return
            lastTick = now
        }
        val vibrator = vibrator(context) ?: return
        if (!vibrator.hasVibrator()) return
        val scale = when (settings.hapticsStrength) {
            HapticsStrength.LIGHT -> 0.45f
            HapticsStrength.STRONG -> 1f
            else -> 0.72f
        }
        val effect = composition(vibrator, event, scale) ?: fallback(event)
        catching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                // As touch feedback: the phone's own touch-feedback switch and strength apply.
                vibrator.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH))
            } else {
                vibrator.vibrate(effect)
            }
        }
    }

    /** Plays [event] through [view] (its window's haptic settings), falling back to [play]. */
    fun play(view: View, event: Event) = play(view.context, event)

    /** A sample of [event] at the chosen strength, for the settings page (ignores the per-event switches). */
    fun preview(context: Context, event: Event, strength: HapticsStrength) {
        val before = settings
        settings = before.copy(hapticsEnabled = true, hapticsLaunch = true, hapticsSplit = true, hapticsClose = true, hapticsRecents = true, hapticsDrag = true, hapticsSnap = true, hapticsConfirm = true, hapticsStrength = strength)
        try {
            play(context, event)
        } finally {
            settings = before
        }
    }

    private fun composition(vibrator: Vibrator, event: Event, scale: Float): VibrationEffect? {
        fun supported(vararg ids: Int) = ids.all { id ->
            // Asked once per primitive: the answer can't change while the app runs.
            primitiveSupport.getOrPut(id) { catching { vibrator.areAllPrimitivesSupported(id) }.getOrDefault(false) }
        }
        val parts: List<Triple<Int, Float, Int>> = when (event) {
            Event.LAUNCH -> listOf(Triple(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.8f, 0))
            Event.SPLIT -> listOf(Triple(VibrationEffect.Composition.PRIMITIVE_QUICK_RISE, 0.55f, 0), Triple(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.85f, 40))
            Event.CLOSE -> listOf(Triple(VibrationEffect.Composition.PRIMITIVE_THUD, 0.55f, 0))
            Event.CLOSE_ALL -> listOf(Triple(VibrationEffect.Composition.PRIMITIVE_THUD, 0.7f, 0), Triple(VibrationEffect.Composition.PRIMITIVE_THUD, 0.9f, 70))
            Event.RECENTS -> listOf(Triple(VibrationEffect.Composition.PRIMITIVE_SLOW_RISE, 0.35f, 0), Triple(VibrationEffect.Composition.PRIMITIVE_TICK, 0.5f, 0))
            Event.PICK_UP -> listOf(Triple(VibrationEffect.Composition.PRIMITIVE_TICK, 0.9f, 0))
            Event.ZONE -> listOf(Triple(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.8f, 0))
            Event.DROP -> listOf(Triple(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.6f, 0))
            Event.TICK -> listOf(Triple(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.7f, 0))
            Event.CONFIRM -> listOf(Triple(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.5f, 0))
        }
        if (!supported(*parts.map { it.first }.toIntArray())) return null
        return catching {
            val composition = VibrationEffect.startComposition()
            parts.forEach { (id, strength, delay) -> composition.addPrimitive(id, (strength * scale).coerceIn(0f, 1f), delay) }
            composition.compose()
        }.getOrNull()
    }

    /** Android's predefined effects, for motors without the primitives. */
    private fun fallback(event: Event): VibrationEffect = VibrationEffect.createPredefined(
        when (event) {
            Event.LAUNCH, Event.DROP, Event.CONFIRM -> VibrationEffect.EFFECT_CLICK
            Event.SPLIT, Event.CLOSE_ALL -> VibrationEffect.EFFECT_DOUBLE_CLICK
            Event.CLOSE -> VibrationEffect.EFFECT_HEAVY_CLICK
            Event.RECENTS, Event.PICK_UP, Event.ZONE, Event.TICK -> VibrationEffect.EFFECT_TICK
        },
    )

    @Volatile private var lastTick = 0L

    /** Shortest time between two ticks. */
    private const val TICK_GAP_MS = 40L

    /** Which haptic primitives the motor plays, asked once each. */
    private val primitiveSupport = java.util.concurrent.ConcurrentHashMap<Int, Boolean>()

    @Volatile private var cachedVibrator: Vibrator? = null

    private fun vibrator(context: Context): Vibrator? = cachedVibrator ?: lookUpVibrator(context.applicationContext ?: context).also { cachedVibrator = it }

    private fun lookUpVibrator(context: Context): Vibrator? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Vibrator::class.java)
        }
}
