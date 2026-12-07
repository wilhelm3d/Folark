package org.arkikeskus.launcher.device

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.LayoutDirection

/**
 * The camera hole of the window this composable is in, in window pixels; null without one.
 *
 * Read again whenever the cutout insets change: a fold or unfold swaps the display without
 * recreating the activity, and a value read once per view would keep the other screen's hole.
 * Reading the Compose insets here makes recomposition re-key on exactly that.
 */
@Composable
fun rememberCameraHole(): CameraHole? {
    val view = LocalView.current
    val density = LocalDensity.current
    val insets = WindowInsets.displayCutout
    val key = with(density) {
        listOf(
            insets.getTop(this),
            insets.getLeft(this, LayoutDirection.Ltr),
            insets.getRight(this, LayoutDirection.Ltr),
            insets.getBottom(this),
        )
    }
    return remember(view, key) { CutoutGeometry.read(view.rootWindowInsets?.displayCutout) }
}
