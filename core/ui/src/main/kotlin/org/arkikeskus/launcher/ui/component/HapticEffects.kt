package org.arkikeskus.launcher.ui.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import org.arkikeskus.launcher.data.Haptics

/**
 * Plays [event] each time [value] changes after the first composition (a page settling, a widget
 * size or stack position stepping): the moment something lands in its new place, not on the way
 * there. Nothing plays for the starting value.
 */
@Composable
fun HapticOnChange(value: () -> Any?, event: Haptics.Event = Haptics.Event.TICK) {
    val context = LocalContext.current
    val read = rememberUpdatedState(value)
    LaunchedEffect(Unit) {
        snapshotFlow { read.value() }
            .distinctUntilChanged()
            .drop(1)
            .collect { Haptics.play(context, event) }
    }
}
