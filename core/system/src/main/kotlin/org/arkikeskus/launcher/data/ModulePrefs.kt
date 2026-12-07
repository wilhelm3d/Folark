package org.arkikeskus.launcher.data

import android.content.Context
import org.arkikeskus.launcher.model.catching

/**
 * The small SharedPreferences file where Folark notes what its Vector module (in the system
 * launcher and System UI) last told it. Written by the module's provider calls ([SEEN_AT],
 * [COMPAT], [UNLOCK_SEEN_AT], [SYSTEMUI_BUILD]) and by [SplitThree] (its split3_* entries); read by
 * Settings to show "module active" / "limited" / "outdated". One name for every reader and writer,
 * so none of them can drift.
 */
object ModulePrefs {
    const val FILE = "folark_recents_hook"

    /** When the module in the system launcher last asked for Folark's Recents state (epoch ms). */
    const val SEEN_AT = "seen_at"

    /** Which launcher internals the module could hook, as the bit set it reported. */
    const val COMPAT = "compat"

    /** When the module last answered an unlock (epoch ms). */
    const val UNLOCK_SEEN_AT = "unlock_seen_at"

    /**
     * Folark's install time (lastUpdateTime) as System UI saw it when it loaded the module: the
     * module code System UI runs until it restarts. Sent by the split hook ([METHOD_BUILD]).
     */
    const val SYSTEMUI_BUILD = "systemui_build"

    /** Provider method System UI calls with [EXTRA_BUILD] once it can reach Folark (retried after a boot). */
    const val METHOD_BUILD = "module_build"

    /** The extra carrying [SYSTEMUI_BUILD]; Folark answers it with true once stored. */
    const val EXTRA_BUILD = "folark_build"

    /**
     * True when System UI still runs the module code of an older Folark install: Vector loads a
     * module only when the app in its scope starts, so after a Folark update System UI keeps the
     * old hooks until it restarts. False when unknown (never reported).
     */
    fun systemUiOutdated(context: Context): Boolean {
        val loaded = context.getSharedPreferences(FILE, 0).getLong(SYSTEMUI_BUILD, 0L)
        if (loaded <= 0L) return false
        val installed = catching { context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime }.getOrDefault(0L)
        return installed > 0L && installed != loaded
    }
}
