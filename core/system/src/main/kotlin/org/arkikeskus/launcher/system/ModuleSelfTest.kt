package org.arkikeskus.launcher.system

import android.content.Context
import android.os.Bundle
import androidx.compose.runtime.Immutable
import org.arkikeskus.launcher.data.ModulePrefs
import org.arkikeskus.launcher.model.catching

/**
 * One feature of Folark's Vector module in System UI, as the module's self-test found it when
 * System UI started: how many System UI methods it [hooked] and which classes or methods it looked
 * for and did not find ([missing]). A missing target turns that one feature off; it never crashes
 * System UI. Shown in Settings ▸ Support ▸ System access, so a System UI update that renamed
 * something is visible at once instead of as "the divider stopped snapping".
 */
@Immutable
data class HookCheck(val feature: HookFeature, val hooked: Int, val missing: List<String>) {
    /** The feature found everything it looks for and hooked at least one method. */
    val ok: Boolean get() = missing.isEmpty() && hooked > 0
}

/**
 * The features of the module in System UI, with a stable [key] for the report (the enum's name
 * may change; a stored report must still read). The entries' order is the order Settings lists them.
 */
enum class HookFeature(val key: String) {
    /** Unlock-to-home in step with the lock screen's exit (UnlockHook). */
    UNLOCK_SYNC("unlock_sync"),

    /** Three-app split and the split commands (SplitThreeHook). */
    SPLIT_THREE("split_three"),

    /** Status-bar end padding around the camera hole (StatusBarPaddingHook). */
    STATUS_BAR_PADDING("status_bar_padding"),

    /** Divider stops, free divider and marks (DividerStopsHook). */
    DIVIDER_STOPS("divider_stops"),

    /** Pop-ups on the other side (HeadsUpSideHook). */
    HEADS_UP_SIDE("heads_up_side"),

    /** Shade buttons beside the dock (ShadeDockHook). */
    SHADE_DOCK("shade_dock"),

    /** What uses the camera, mic, location or screen, for the island (PrivacyTap). */
    PRIVACY("privacy"),
    ;

    companion object {
        /** The feature stored under [key], or null for one this Folark no longer knows. */
        fun of(key: String): HookFeature? = entries.firstOrNull { it.key == key }
    }
}

/**
 * The whole self-test report: which Android [sdk] System UI ran on, when the test ran ([atMs],
 * epoch ms) and one [HookCheck] per feature that reported. Sent by the module once per System UI
 * start ([METHOD]), stored in [ModulePrefs.FILE], read by [SystemAccess].
 */
@Immutable
data class ModuleSelfTest(val sdk: Int, val atMs: Long, val checks: List<HookCheck>) {
    /** The features that are off because something they need is missing. */
    val broken: List<HookCheck> get() = checks.filterNot { it.ok }

    /** The report as provider-call extras (the module side). */
    fun toBundle(): Bundle = Bundle().apply {
        putInt(EXTRA_SDK, sdk)
        putLong(EXTRA_AT, atMs)
        putString(EXTRA_CHECKS, encode(checks))
    }

    /** Stores the report where [read] finds it (Folark's side, from the provider call). */
    fun save(context: Context) {
        context.getSharedPreferences(ModulePrefs.FILE, 0).edit()
            .putInt(PREF_SDK, sdk)
            .putLong(PREF_AT, atMs)
            .putString(PREF_CHECKS, encode(checks))
            .apply()
    }

    companion object {
        /** Provider method the module calls with [toBundle]; Folark answers [EXTRA_STORED] = true. */
        const val METHOD = "module_self_test"

        /** Folark's answer: the report is stored, the module stops retrying. */
        const val EXTRA_STORED = "stored"

        private const val EXTRA_SDK = "sdk"
        private const val EXTRA_AT = "at"
        private const val EXTRA_CHECKS = "checks"
        private const val PREF_SDK = "self_test_sdk"
        private const val PREF_AT = "self_test_at"
        private const val PREF_CHECKS = "self_test_checks"

        /** Between features in the encoded list. */
        private const val ROW = '\n'

        /** Between a feature's fields. */
        private const val FIELD = '|'

        /** Between missing names. */
        private const val ITEM = ';'

        /** The report from provider-call [extras]; null when they don't hold one. */
        fun fromBundle(extras: Bundle?): ModuleSelfTest? {
            val checks = extras?.getString(EXTRA_CHECKS) ?: return null
            return ModuleSelfTest(extras.getInt(EXTRA_SDK), extras.getLong(EXTRA_AT), decode(checks))
        }

        /** The last stored report; null before the module ever sent one. */
        fun read(context: Context): ModuleSelfTest? = catching {
            val prefs = context.getSharedPreferences(ModulePrefs.FILE, 0)
            val checks = prefs.getString(PREF_CHECKS, null) ?: return@catching null
            ModuleSelfTest(prefs.getInt(PREF_SDK, 0), prefs.getLong(PREF_AT, 0L), decode(checks))
        }.getOrNull()

        /**
         * One line per check: `key|hooked|missing;missing`. Plain text, not JSON, because the
         * module runs in System UI and should not pull a JSON library into it. Class and method
         * names never contain the separators.
         */
        internal fun encode(checks: List<HookCheck>): String = checks.joinToString(ROW.toString()) { check ->
            "${check.feature.key}$FIELD${check.hooked}$FIELD${check.missing.joinToString(ITEM.toString())}"
        }

        /** Reads [encode]'s text back; rows of features this Folark doesn't know are skipped. */
        internal fun decode(text: String): List<HookCheck> = text.split(ROW).mapNotNull { row ->
            val parts = row.split(FIELD)
            if (parts.size != 3) return@mapNotNull null
            val feature = HookFeature.of(parts[0]) ?: return@mapNotNull null
            val missing = parts[2].split(ITEM).filter { it.isNotEmpty() }
            HookCheck(feature, parts[1].toIntOrNull() ?: 0, missing)
        }
    }
}
