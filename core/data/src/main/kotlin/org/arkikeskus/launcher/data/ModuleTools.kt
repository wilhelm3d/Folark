package org.arkikeskus.launcher.data

import org.arkikeskus.launcher.system.SystemBridge
import org.arkikeskus.launcher.system.ok
import org.arkikeskus.launcher.system.value

/**
 * Root helpers for Folark's Vector module (Settings ▸ Recents ▸ Split screen): restarting System UI
 * after the module was updated, and reading the module's own log lines on the phone. Nothing here
 * leaves the phone; the log is only shown, and copied only when the person taps Copy. The work is
 * done by [SystemBridge]; this keeps the module's log tag and line limit in one place.
 */
object ModuleTools {
    /** Every line the module writes starts with this (XposedBridge.log in RecentsHook). */
    private const val TAG = "Folark:"
    private const val MAX_LINES = 300

    /** Restarts System UI with root (it comes back by itself in a few seconds). False without root. */
    fun restartSystemUi(): Boolean = SystemBridge.restartSystemUi().ok

    /**
     * The module's last log lines, newest last: from Android's log, else from Vector's (LSPosed's)
     * log files. Null without root; empty when there are none (the module hasn't run, or its lines
     * have scrolled out of the log).
     */
    fun moduleLog(): String? = SystemBridge.moduleLog(TAG, MAX_LINES).value
}
