package org.arkikeskus.launcher.quickstep

import org.arkikeskus.launcher.model.GestureBackAnim
import org.arkikeskus.launcher.model.GestureHomeAnim
import org.arkikeskus.launcher.model.GestureRecentsAnim
import org.arkikeskus.launcher.model.LauncherSettings

/**
 * The gesture animations chosen in Settings ▸ Recents ▸ Animations, as plain values for the
 * gesture thread (which must never wait for DataStore). LauncherApplication keeps it current.
 */
internal data class GestureLook(
    val home: GestureHomeAnim = GestureHomeAnim.SHRINK,
    val recents: GestureRecentsAnim = GestureRecentsAnim.CARD,
    val back: GestureBackAnim = GestureBackAnim.SMOOTH,
    val speed: Float = 1f,
) {
    companion object {
        @Volatile private var chosen = GestureLook()

        /** The test override below works only in debuggable builds (set once by LauncherApplication). */
        @Volatile var overrideAllowed = false

        /**
         * The chosen look, unless overridden for testing from a computer:
         * `adb shell setprop debug.folark.gesture_look home=full_wipe,recents=tilt,back=spring`
         * (any of the three; an empty value turns the override off).
         */
        val current: GestureLook
            get() = if (overrideAllowed) withOverride(chosen, systemProperty(OVERRIDE_PROP)) else chosen

        fun update(s: LauncherSettings) {
            chosen = GestureLook(s.recents.gestureHome, s.recents.gestureRecents, s.recents.gestureBack, s.recents.animationSpeed)
        }

        private const val OVERRIDE_PROP = "debug.folark.gesture_look"

        internal fun withOverride(base: GestureLook, spec: String?): GestureLook {
            if (spec.isNullOrBlank()) return base
            var look = base
            for (part in spec.split(',')) {
                val (key, value) = part.split('=', limit = 2).takeIf { it.size == 2 } ?: continue
                look = when (key.trim()) {
                    "home" -> GestureHomeAnim.entries.firstOrNull { it.stored == value.trim() }?.let { look.copy(home = it) }
                    "recents" -> GestureRecentsAnim.entries.firstOrNull { it.stored == value.trim() }?.let { look.copy(recents = it) }
                    "back" -> GestureBackAnim.entries.firstOrNull { it.stored == value.trim() }?.let { look.copy(back = it) }
                    else -> null
                } ?: look
            }
            return look
        }

        private fun systemProperty(name: String): String? = try {
            Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, name) as? String
        } catch (_: Throwable) {
            null
        }
    }
}
