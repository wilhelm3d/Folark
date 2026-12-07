package org.arkikeskus.launcher.recents

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.arkikeskus.launcher.system.SystemBridge
import org.arkikeskus.launcher.system.ok

/**
 * Moves the split screen's divider, as a finger would: a touch from (x0, y0) to (x1, y1).
 *
 * [SystemBridge.swipe] prefers root: `input swipe` injects a real touch at the input layer, which
 * grabs and drags the divider far more reliably than an accessibility gesture (the service only
 * reports whether the gesture was *dispatched*, not whether it actually caught the divider, so peek
 * view came out hit-or-miss). Without root, the accessibility service is the fallback.
 */
internal object DividerDrag {
    /** True when the swipe was injected (root) or dispatched (accessibility service). */
    suspend fun drag(x0: Float, y0: Float, x1: Float, y1: Float): Boolean =
        withContext(Dispatchers.IO) { SystemBridge.swipe(x0, y0, x1, y1, DURATION_MS).ok }

    private const val DURATION_MS = 650L
}
