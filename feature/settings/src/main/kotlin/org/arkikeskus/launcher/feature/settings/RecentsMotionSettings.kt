package org.arkikeskus.launcher.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.arkikeskus.launcher.model.GestureBackAnim
import org.arkikeskus.launcher.model.GestureHomeAnim
import org.arkikeskus.launcher.model.GestureRecentsAnim
import org.arkikeskus.launcher.model.LauncherSettings
import org.arkikeskus.launcher.model.PressEffect
import org.arkikeskus.launcher.model.RecentsEnter
import org.arkikeskus.launcher.model.RecentsSelect
import org.arkikeskus.launcher.ui.component.recentsEnter
import org.arkikeskus.launcher.ui.component.recentsSelect
import org.arkikeskus.launcher.ui.component.pressClick
import org.arkikeskus.launcher.ui.expressive.LocalAccent
import org.arkikeskus.launcher.ui.expressive.LocalExpressivePalette

private val ENTER_LABELS = listOf(
    RecentsEnter.RISE to R.string.settings_recents_enter_rise,
    RecentsEnter.ZOOM to R.string.settings_recents_enter_zoom,
    RecentsEnter.CASCADE to R.string.settings_recents_enter_cascade,
    RecentsEnter.FLIP to R.string.settings_recents_enter_flip,
    RecentsEnter.FAN to R.string.settings_recents_enter_fan,
    RecentsEnter.FOCUS to R.string.settings_recents_enter_focus,
    RecentsEnter.WAVE to R.string.settings_recents_enter_wave,
    RecentsEnter.SWING to R.string.settings_recents_enter_swing,
    RecentsEnter.DROP to R.string.settings_recents_enter_drop,
    RecentsEnter.NONE to R.string.settings_recents_anim_none,
)

private val SELECT_LABELS = listOf(
    RecentsSelect.POP to R.string.settings_recents_select_pop,
    RecentsSelect.RING to R.string.settings_recents_select_ring,
    RecentsSelect.LIFT to R.string.settings_recents_select_lift,
    RecentsSelect.TILT to R.string.settings_recents_select_tilt,
    RecentsSelect.GLOW to R.string.settings_recents_select_glow,
    RecentsSelect.JIGGLE to R.string.settings_recents_select_jiggle,
    RecentsSelect.NONE to R.string.settings_recents_anim_none,
)

/**
 * Settings ▸ Recents ▸ Animations: how the cards come in, how a picked card answers in split view,
 * and how fast; with a live preview (tap a card to pick it, Replay to see the entrance again).
 */
@Composable
internal fun RecentsMotionRows(s: LauncherSettings, viewModel: SettingsViewModel) {
    var dragSpeed by remember { mutableStateOf<Float?>(null) }
    val overrides = LocalPreviewOverrides.current
    val speed = dragSpeed ?: s.recents.animationSpeed
    ExpressiveSegmentedControl(
        title = stringResource(R.string.settings_recents_enter),
        options = ENTER_LABELS.map { (key, label) -> key to stringResource(label) },
        selected = s.recents.enterAnimation,
        onSelect = viewModel::setRecentsEnterAnimation,
    )
    ExpressiveRowDivider()
    ExpressiveSegmentedControl(
        title = stringResource(R.string.settings_recents_select),
        options = SELECT_LABELS.map { (key, label) -> key to stringResource(label) },
        selected = s.recents.selectAnimation,
        onSelect = viewModel::setRecentsSelectAnimation,
    )
    ExpressiveRowDivider()
    GestureLookPicker(
        title = stringResource(R.string.settings_gesture_anim_home),
        labels = GESTURE_HOME_LABELS,
        selected = s.recents.gestureHome,
        onSelect = viewModel::setGestureHomeAnimation,
    )
    ExpressiveRowDivider()
    GestureLookPicker(
        title = stringResource(R.string.settings_gesture_anim_recents),
        labels = GESTURE_RECENTS_LABELS,
        selected = s.recents.gestureRecents,
        onSelect = viewModel::setGestureRecentsAnimation,
    )
    ExpressiveRowDivider()
    GestureLookPicker(
        title = stringResource(R.string.settings_gesture_anim_back),
        labels = GESTURE_BACK_LABELS,
        selected = s.recents.gestureBack,
        onSelect = viewModel::setGestureBackAnimation,
    )
    ExpressiveRowDivider()
    ExpressiveSliderRow(
        title = stringResource(R.string.settings_recents_anim_speed),
        value = s.recents.animationSpeed,
        onValueChange = viewModel::setRecentsAnimationSpeed,
        valueRange = LauncherSettings.MIN_RECENTS_ANIM_SPEED..LauncherSettings.MAX_RECENTS_ANIM_SPEED,
        valueDisplay = "%.1f×".format(speed),
        onDragValue = { dragSpeed = it; overrides?.recentsSpeed = it },
    )
    ExpressiveRowDivider()
    ExpressiveSegmentedControl(
        title = stringResource(R.string.settings_recents_press),
        options = PRESS_LABELS.map { (key, label) -> key to stringResource(label) },
        selected = s.recents.pressAnimation,
        onSelect = viewModel::setRecentsPressAnimation,
    )
    ExpressiveRowDivider()
    ExpressiveSwitchRow(
        title = stringResource(R.string.settings_recents_menu_motion),
        subtitle = stringResource(R.string.settings_recents_menu_motion_desc),
        checked = s.recents.menuMotion,
        onCheckedChange = viewModel::setRecentsMenuMotion,
    )
    ExpressiveRowDivider()
    ExpressiveSwitchRow(
        title = stringResource(R.string.settings_recents_scroll_ticks),
        subtitle = stringResource(R.string.settings_recents_scroll_ticks_desc),
        checked = s.recents.scrollTicks,
        onCheckedChange = viewModel::setRecentsScrollTicks,
    )
}

private val GESTURE_HOME_LABELS = listOf(
    GestureHomeAnim.SHRINK to R.string.settings_gesture_anim_shrink,
    GestureHomeAnim.FLY_UP to R.string.settings_gesture_anim_fly_up,
    GestureHomeAnim.DISSOLVE to R.string.settings_gesture_anim_dissolve,
    GestureHomeAnim.TOSS to R.string.settings_gesture_anim_toss,
    GestureHomeAnim.CURTAIN to R.string.settings_gesture_anim_curtain,
    GestureHomeAnim.SLIDE to R.string.settings_gesture_anim_slide,
    GestureHomeAnim.SPIRAL to R.string.settings_gesture_anim_spiral,
    GestureHomeAnim.FULL_SLIDE to R.string.settings_gesture_anim_full_slide,
    GestureHomeAnim.FULL_FADE to R.string.settings_gesture_anim_full_fade,
    GestureHomeAnim.FULL_WIPE to R.string.settings_gesture_anim_full_wipe,
)

private val GESTURE_RECENTS_LABELS = listOf(
    GestureRecentsAnim.CARD to R.string.settings_gesture_anim_card,
    GestureRecentsAnim.TILT to R.string.settings_gesture_anim_tilt,
    GestureRecentsAnim.SWING to R.string.settings_gesture_anim_swing,
    GestureRecentsAnim.GLIDE to R.string.settings_gesture_anim_glide,
    GestureRecentsAnim.PULSE to R.string.settings_gesture_anim_pulse,
    GestureRecentsAnim.SQUEEZE to R.string.settings_gesture_anim_squeeze,
    GestureRecentsAnim.SINK to R.string.settings_gesture_anim_sink,
    GestureRecentsAnim.FULL_SLIDE to R.string.settings_gesture_anim_full_slide,
    GestureRecentsAnim.FULL_FADE to R.string.settings_gesture_anim_full_fade,
    GestureRecentsAnim.FULL_WIPE to R.string.settings_gesture_anim_full_wipe,
)

private val GESTURE_BACK_LABELS = listOf(
    GestureBackAnim.SPRING to R.string.settings_gesture_anim_spring,
    GestureBackAnim.SMOOTH to R.string.settings_gesture_anim_smooth,
    GestureBackAnim.OVERSHOOT to R.string.settings_gesture_anim_overshoot,
    GestureBackAnim.BOUNCE to R.string.settings_gesture_anim_bounce,
    GestureBackAnim.FADE to R.string.settings_gesture_anim_fade,
    GestureBackAnim.POP to R.string.settings_gesture_anim_pop,
    GestureBackAnim.INSTANT to R.string.settings_gesture_anim_instant,
    GestureBackAnim.FULL_SLIDE to R.string.settings_gesture_anim_full_slide_in,
    GestureBackAnim.FULL_FADE to R.string.settings_gesture_anim_full_fade_in,
    GestureBackAnim.FULL_WIPE to R.string.settings_gesture_anim_full_wipe_in,
)

private val PRESS_LABELS = listOf(
    PressEffect.SHRINK to R.string.settings_recents_press_shrink,
    PressEffect.BOUNCE to R.string.settings_recents_press_bounce,
    PressEffect.GLOW to R.string.settings_recents_press_glow,
    PressEffect.RIPPLE to R.string.settings_recents_press_ripple,
    PressEffect.TILT to R.string.settings_recents_press_tilt,
    PressEffect.JELLY to R.string.settings_recents_press_jelly,
    PressEffect.NONE to R.string.settings_recents_anim_none,
)

/** Three buttons to press, answering with the chosen effect. */
@Composable
internal fun PressPreview(effect: PressEffect, speed: Float) {
    val accent = LocalAccent.current
    val palette = LocalExpressivePalette.current
    androidx.compose.runtime.CompositionLocalProvider(
        org.arkikeskus.launcher.ui.component.LocalPressStyle provides org.arkikeskus.launcher.ui.component.PressStyle(effect, accent, speed),
    ) {
        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(PreviewBackdrop).padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
            ) {
                listOf(R.string.settings_recents_press_sample_split, R.string.settings_recents_press_sample_popup, R.string.settings_recents_press_sample_close)
                    .forEachIndexed { i, label ->
                        Box(
                            Modifier
                                .pressClick { }
                                .clip(RoundedCornerShape(999.dp))
                                .background(if (i == 2) accent else Color.White.copy(alpha = 0.1f))
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                        ) { Text(stringResource(label), color = if (i == 2) Color.White else accent, fontSize = 14.sp) }
                    }
            }
            Text(stringResource(R.string.settings_recents_press_hint), color = palette.faint, fontSize = 12.sp)
        }
    }
}

@Composable
internal fun RecentsMotionPreview(enter: RecentsEnter, select: RecentsSelect, speed: Float) {
    val palette = LocalExpressivePalette.current
    val accent = LocalAccent.current
    var play by remember { mutableIntStateOf(0) }
    val picked = remember { mutableStateListOf<Int>() }
    val tints = listOf(Color(0xFF16302E), Color(0xFF2A1E33), Color(0xFF1C2A22), Color(0xFF1F2427))
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(PreviewBackdrop)
                .padding(14.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                tints.forEachIndexed { i, tint ->
                    val slot = picked.indexOf(i)
                    Column(
                        Modifier
                            .weight(1f)
                            .height(112.dp)
                            .recentsEnter(enter, i, columns = 4, speed = speed, playKey = play)
                            .recentsSelect(select, slot >= 0, slot, picked.size, accent, 14.dp, speed)
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color(0xFF131D20))
                            .clickable {
                                if (slot >= 0) picked.remove(i) else if (picked.size < 4) picked.add(i)
                            }
                            .padding(7.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            Box(Modifier.size(14.dp).clip(CircleShape).background(accent.copy(alpha = 0.7f)))
                            Box(Modifier.weight(1f).height(6.dp).clip(RoundedCornerShape(4.dp)).background(Color.White.copy(alpha = 0.25f)))
                        }
                        Box(Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(8.dp)).background(tint))
                    }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.settings_recents_anim_preview),
                color = palette.faint, fontSize = 12.sp, modifier = Modifier.weight(1f),
            )
            Box(
                Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(accent)
                    .clickable { play++; picked.clear() }
                    .padding(horizontal = 14.dp, vertical = 7.dp),
            ) { Text(stringResource(R.string.settings_recents_anim_replay), color = Color.White, fontSize = 13.sp) }
        }
    }
}

/**
 * A gesture-animation choice in two groups, so ten options never read as one long block: the
 * effects on the app's window first, then (under their own heading) the whole-screen ones. One
 * value for both; only the group holding it shows it picked.
 */
@Composable
private fun <T : Enum<T>> GestureLookPicker(title: String, labels: List<Pair<T, Int>>, selected: T, onSelect: (T) -> Unit) {
    val (whole, window) = labels.partition { it.first.name.startsWith("FULL_") }
    ExpressiveSegmentedControl(
        title = title,
        options = window.map { (key, label) -> key to stringResource(label) },
        selected = selected,
        onSelect = onSelect,
    )
    if (whole.isNotEmpty()) {
        Text(
            stringResource(R.string.settings_gesture_anim_group_full),
            color = LocalExpressivePalette.current.dim,
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 4.dp, bottom = 2.dp),
        )
        ExpressiveSegmentedControl(
            options = whole.map { (key, label) -> key to stringResource(label) },
            selected = selected,
            onSelect = onSelect,
        )
    }
}
