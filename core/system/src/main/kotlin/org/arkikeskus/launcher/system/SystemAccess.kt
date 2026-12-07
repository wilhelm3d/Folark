package org.arkikeskus.launcher.system

import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import androidx.compose.runtime.Immutable
import org.arkikeskus.launcher.data.ShellSplit
import org.arkikeskus.launcher.data.SplitThree
import org.arkikeskus.launcher.data.root.RootShell
import org.arkikeskus.launcher.model.catching

/** How one back-end stands, as Settings ▸ Support ▸ System access shows it. */
enum class BackendState {
    /** There and usable. */
    READY,

    /** There but held back: the module paused by the crash guard, root switched off in Settings ▸ Root. */
    HELD,

    /**
     * Partly there: DUMP without usage access, the accessibility service allowed but not connected,
     * the module running with some features off because its self-test missed what they hook.
     */
    PARTLY,

    /** Not there (not installed, not granted, not allowed). */
    MISSING,
}

/**
 * One back-end's row: its [state] and, where it says something, since when ([sinceMs], the module's
 * last start in System UI).
 */
@Immutable
data class BackendStatus(val backend: Backend, val state: BackendState, val sinceMs: Long? = null)

/**
 * What the phone gives Folark now, one row per [Backend] in [SystemBridge]'s order, and the
 * module's [selfTest] from System UI's last start (null before it ever reported). Read on demand
 * (opening the page, pressing Check again), never polled.
 */
@Immutable
data class SystemAccess(val rows: List<BackendStatus>, val selfTest: ModuleSelfTest? = null) {
    /** The row of [backend]. */
    operator fun get(backend: Backend): BackendStatus = rows.first { it.backend == backend }

    /**
     * True when at least one back-end beyond the accessibility service is ready (split screen
     * works). The module counts while only features other than split are off.
     */
    val canSplit: Boolean get() = rows.any { row ->
        row.backend != Backend.ACCESSIBILITY && (
            row.state == BackendState.READY ||
                (row.backend == Backend.HOOK && row.state == BackendState.PARTLY && selfTest?.broken?.none { it.feature == HookFeature.SPLIT_THREE } == true)
            )
    }

    companion object {
        /** Reads every back-end. Blocking (it may ask `su` once): off the main thread. */
        fun read(context: Context): SystemAccess {
            val selfTest = ModuleSelfTest.read(context)
            return SystemAccess(listOf(hook(context, selfTest), root(), dump(context), accessibility(context)), selfTest)
        }

        /** The module row; ready but with features its self-test found broken counts as partly there. */
        private fun hook(context: Context, selfTest: ModuleSelfTest?): BackendStatus {
            val since = SplitThree.readyAt(context).takeIf { it > 0L }
            val state = when {
                !SplitThree.running(context) -> BackendState.MISSING
                SplitThree.paused(context) -> BackendState.HELD
                selfTest?.broken?.isNotEmpty() == true -> BackendState.PARTLY
                else -> BackendState.READY
            }
            return BackendStatus(Backend.HOOK, state, since)
        }

        private fun root(): BackendStatus = BackendStatus(
            Backend.ROOT,
            when {
                !RootShell.enabled -> BackendState.HELD
                RootShell.available(recheck = true) -> BackendState.READY
                else -> BackendState.MISSING
            },
        )

        private fun dump(context: Context): BackendStatus = BackendStatus(
            Backend.DUMP,
            when {
                ShellSplit.available(context) -> BackendState.READY
                ShellSplit.hasDump(context) -> BackendState.PARTLY
                else -> BackendState.MISSING
            },
        )

        private fun accessibility(context: Context): BackendStatus = BackendStatus(
            Backend.ACCESSIBILITY,
            when {
                SystemBridge.accessibilityRunning -> BackendState.READY
                accessibilityAllowed(context) -> BackendState.PARTLY
                else -> BackendState.MISSING
            },
        )

        /** One of Folark's accessibility services is switched on in Android's settings. */
        private fun accessibilityAllowed(context: Context): Boolean = catching {
            val enabled = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
                ?: return@catching false
            enabled.split(':').any { ComponentName.unflattenFromString(it)?.packageName == context.packageName }
        }.getOrDefault(false)
    }
}
