package org.arkikeskus.launcher.feature.settings

import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import org.arkikeskus.launcher.data.MotoLinks
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.arkikeskus.launcher.model.ClockMinuteColor
import org.arkikeskus.launcher.model.ClockStyle
import org.arkikeskus.launcher.model.FontChoice
import org.arkikeskus.launcher.model.LauncherSettings
import org.arkikeskus.launcher.model.PopupTheme
import org.arkikeskus.launcher.model.SizeChoice
import org.arkikeskus.launcher.model.StackIndicator
import org.arkikeskus.launcher.model.ThemePreset
import org.arkikeskus.launcher.model.WidgetTheme
import org.arkikeskus.launcher.model.ScreenType
import org.arkikeskus.launcher.ui.expressive.LocalExpressivePalette
import org.arkikeskus.launcher.ui.component.LocalScreenType
import org.arkikeskus.launcher.ui.theme.LauncherFontFamily
import kotlin.math.roundToInt
import org.arkikeskus.launcher.model.catching
import androidx.compose.runtime.setValue

// The theming cards of the Theme page: one-tap presets, the look of menus and widget stacks, the
// home backdrop and Folark's own widgets. Settings that are not about looks live as rows on the
// page they belong to (see the *Row / *Rows functions below).

/** Presets: each sets the drawer, folders, menus, dots, stack indicator and dock at once. */
@Composable
internal fun ThemePresetsCard(
    s: LauncherSettings,
    viewModel: SettingsViewModel,
    screenType: ScreenType = LocalScreenType.current,
) {
    val context = LocalContext.current
    val presetApplied = stringResource(R.string.settings_theme_preset_applied)
    ExpressiveCategoryContainer(
        title = stringResource(R.string.settings_theme_presets),
        icon = Icons.Rounded.AutoAwesome,
        subtitle = stringResource(R.string.settings_theme_presets_desc),
    ) {
        listOf(
            Triple(ThemePreset.GLASS, R.string.settings_theme_preset_glass, R.string.settings_theme_preset_glass_desc),
            Triple(ThemePreset.DARK, R.string.settings_theme_preset_dark, R.string.settings_theme_preset_dark_desc),
            Triple(ThemePreset.LIGHT, R.string.settings_theme_preset_light, R.string.settings_theme_preset_light_desc),
            Triple(ThemePreset.MONO, R.string.settings_theme_preset_mono, R.string.settings_theme_preset_mono_desc),
        ).forEachIndexed { index, (preset, title, description) ->
            if (index > 0) ExpressiveRowDivider()
            ExpressiveActionItem(
                title = stringResource(title),
                description = stringResource(description),
                onClick = {
                    viewModel.applyThemePreset(preset, screenType)
                    Toast.makeText(context, presetApplied, Toast.LENGTH_SHORT).show()
                },
            )
        }
    }
}

/** Menus and widget stacks. */
@Composable
internal fun MenusAndStacksCard(
    s: LauncherSettings,
    viewModel: SettingsViewModel,
    screenType: ScreenType = LocalScreenType.current,
) {
    val overrides = LocalPreviewOverrides.current
    ExpressiveCategoryContainer(
        title = stringResource(R.string.settings_theme_details),
        icon = Icons.Rounded.Palette,
        subtitle = stringResource(R.string.settings_theme_details_desc),
    ) {
        ExpressiveSegmentedControl(
            title = stringResource(R.string.settings_popup_theme),
            options = listOf(
                PopupTheme.CLASSIC to stringResource(R.string.settings_popup_theme_classic),
                PopupTheme.MATERIAL to stringResource(R.string.settings_popup_theme_material),
                PopupTheme.DARK to stringResource(R.string.settings_folder_theme_dark),
                PopupTheme.LIGHT to stringResource(R.string.settings_folder_theme_light),
                PopupTheme.GLASS to stringResource(R.string.settings_folder_theme_glass),
            ),
            selected = s.appearance.popupTheme,
            onSelect = { viewModel.setPopupTheme(it, screenType) },
        )
        ExpressiveRowDivider()

        ExpressiveSliderRow(
            title = stringResource(R.string.settings_stack_corner),
            value = s.widgets.stackCornerRadius.toFloat(),
            onValueChange = { viewModel.setStackCornerRadius(it.roundToInt(), screenType) },
            valueRange = 0f..LauncherSettings.MAX_STACK_CORNER_RADIUS.toFloat(),
            valueDisplay = "%d dp".format(s.widgets.stackCornerRadius),
            onDragValue = { overrides?.stackCorner = it },
        )
        ExpressiveRowDivider()

        ExpressiveSliderRow(
            title = stringResource(R.string.settings_stack_auto_rotate),
            value = s.widgets.stackAutoRotateSeconds.toFloat(),
            // Steps of five seconds; 0 switches it off.
            onValueChange = { viewModel.setStackAutoRotateSeconds((it / 5f).roundToInt() * 5, screenType) },
            valueRange = 0f..LauncherSettings.MAX_STACK_AUTO_ROTATE_SECONDS.toFloat(),
            valueDisplay = if (s.widgets.stackAutoRotateSeconds == 0) stringResource(R.string.settings_stack_auto_rotate_off) else "%d s".format(s.widgets.stackAutoRotateSeconds),
            subtitle = stringResource(R.string.settings_stack_auto_rotate_desc),
        )
        ExpressiveRowDivider()

        ExpressiveSegmentedControl(
            title = stringResource(R.string.settings_stack_indicator),
            options = listOf(
                StackIndicator.DOTS to stringResource(R.string.settings_stack_indicator_dots),
                StackIndicator.BAR to stringResource(R.string.settings_stack_indicator_bar),
                StackIndicator.NONE to stringResource(R.string.settings_stack_indicator_none),
            ),
            selected = s.widgets.stackIndicator,
            onSelect = { viewModel.setStackIndicator(it, screenType) },
        )
        ExpressiveRowDivider()

        ExpressiveSwitchRow(
            title = stringResource(R.string.settings_stack_pill),
            subtitle = stringResource(R.string.settings_stack_pill_desc),
            checked = s.widgets.stackShowPill,
            onCheckedChange = { viewModel.setStackShowPill(it, screenType) },
        )
    }
}

/** Home backdrop: dim, blur and this display's own picture. */
@Composable
internal fun HomeBackdropCard(
    s: LauncherSettings,
    viewModel: SettingsViewModel,
    screenType: ScreenType = LocalScreenType.current,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val overrides = LocalPreviewOverrides.current
    val pickBackground = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            scope.launch {
                val path = withContext(Dispatchers.IO) { copyHomeBackground(context, uri, screenType) }
                if (path != null) viewModel.setHomeBackgroundImage(path, screenType)
            }
        }
    }
    // Wallpapers that came with the phone (Motorola keeps them in /product), as home backgrounds.
    val phoneWallpapers = remember { MotoLinks.wallpapers() }
    var showPhoneWallpapers by remember { mutableStateOf(false) }
    if (showPhoneWallpapers) {
        MotoWallpaperDialog(
            files = phoneWallpapers,
            onPick = { file ->
                showPhoneWallpapers = false
                scope.launch {
                    val path = withContext(Dispatchers.IO) { copyHomeBackground(context, Uri.fromFile(file), screenType) }
                    if (path != null) viewModel.setHomeBackgroundImage(path, screenType)
                }
            },
            onDismiss = { showPhoneWallpapers = false },
        )
    }
    val pickVideo = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            scope.launch {
                val path = withContext(Dispatchers.IO) { copyHomeBackground(context, uri, screenType, suffix = ".mp4") }
                if (path != null) viewModel.setHomeBackgroundImage(path, screenType)
            }
        }
    }
    ExpressiveCategoryContainer(
        title = stringResource(R.string.settings_home_backdrop),
        icon = Icons.Rounded.Palette,
        subtitle = stringResource(R.string.settings_home_backdrop_desc),
    ) {
        ExpressiveSliderRow(
            title = stringResource(R.string.settings_home_dim),
            value = s.home.wallpaperDim,
            onValueChange = { viewModel.setHomeWallpaperDim(it, screenType) },
            valueRange = 0f..LauncherSettings.MAX_HOME_WALLPAPER_DIM,
            valueDisplay = "%d%%".format((s.home.wallpaperDim * 100).roundToInt()),
            onDragValue = { overrides?.homeDim = it },
        )
        ExpressiveRowDivider()

        ExpressiveSliderRow(
            title = stringResource(R.string.settings_home_blur),
            value = s.home.wallpaperBlur,
            onValueChange = { viewModel.setHomeWallpaperBlur(it, screenType) },
            valueRange = 0f..LauncherSettings.MAX_HOME_WALLPAPER_BLUR,
            valueDisplay = "%d dp".format(s.home.wallpaperBlur.roundToInt()),
            subtitle = stringResource(R.string.settings_home_blur_desc),
            onDragValue = { overrides?.homeBlur = it },
        )
        ExpressiveRowDivider()
        if (hasHingeSensor(context)) {
            ExpressiveSwitchRow(
                title = stringResource(R.string.settings_wallpaper_hinge),
                subtitle = stringResource(R.string.settings_wallpaper_hinge_desc),
                checked = s.fold.wallpaperHinge,
                onCheckedChange = viewModel::setWallpaperHinge,
                shared = true,
            )
            ExpressiveRowDivider()
        }

        ExpressiveActionItem(
            title = stringResource(R.string.settings_home_background),
            description = stringResource(
                if (s.home.backgroundImage.isBlank()) R.string.settings_home_background_none
                else R.string.settings_home_background_set,
            ),
            onClick = { catching { pickBackground.launch("image/*") } },
        )
        ExpressiveRowDivider()
        ExpressiveActionItem(
            title = stringResource(R.string.settings_home_video),
            description = stringResource(R.string.settings_home_video_desc),
            onClick = { catching { pickVideo.launch("video/*") } },
        )
        // Only once a video is the background: how long it plays before resting on a still frame.
        if (s.home.backgroundImage.substringAfterLast('.', "").lowercase() in VIDEO_EXTENSIONS) {
            ExpressiveRowDivider()
            ExpressiveSegmentedControl(
                title = stringResource(R.string.settings_video_awake),
                options = listOf(
                    "15" to "15 s",
                    "30" to "30 s",
                    "120" to "2 min",
                    "0" to stringResource(R.string.settings_weather_awake_always),
                ),
                selected = s.home.videoAwakeSeconds.toString(),
                onSelect = { viewModel.setVideoAwakeSeconds(it.toInt()) },
            )
            Text(
                text = stringResource(R.string.settings_video_awake_desc),
                color = LocalExpressivePalette.current.dim,
                fontSize = 12.sp,
                lineHeight = 16.sp,
            )
        }
        if (phoneWallpapers.isNotEmpty()) {
            ExpressiveRowDivider()
            ExpressiveActionItem(
                title = stringResource(R.string.settings_moto_wallpapers),
                description = stringResource(R.string.settings_moto_wallpapers_desc),
                onClick = { showPhoneWallpapers = true },
            )
        }
        if (s.home.backgroundImage.isNotBlank()) {
            ExpressiveRowDivider()
            ExpressiveActionItem(
                title = stringResource(R.string.settings_home_background_remove),
                description = stringResource(R.string.settings_home_background_remove_desc),
                onClick = {
                    scope.launch {
                        withContext(Dispatchers.IO) { deleteHomeBackgrounds(context, screenType) }
                        viewModel.setHomeBackgroundImage("", screenType)
                    }
                },
            )
        }
    }
}

/** Per-display typography customization card (font family, bold weight, font size scaling). */
@Composable
internal fun TypographySection(
    s: LauncherSettings,
    viewModel: SettingsViewModel,
    screenType: ScreenType = LocalScreenType.current,
) {
    // Which fonts this phone can show (the Motorola ones are files on the phone), checked once.
    val phoneFonts = remember { FontChoice.BODY.associateWith { LauncherFontFamily.isAvailable(it) } }
    ExpressiveCategoryContainer(
        title = stringResource(R.string.settings_typography),
        icon = Icons.Rounded.AutoAwesome,
        subtitle = stringResource(R.string.settings_typography_desc),
    ) {
        val fontOptions = listOf(
            FontChoice.DEFAULT to stringResource(R.string.settings_font_default),
            FontChoice.NDOT to stringResource(R.string.settings_font_ndot),
            FontChoice.NTYPE to stringResource(R.string.settings_font_ntype),
            FontChoice.SPACE_GROTESK to stringResource(R.string.settings_font_space_grotesk),
            FontChoice.SERIF to stringResource(R.string.settings_font_serif),
            FontChoice.MONOSPACE to stringResource(R.string.settings_font_monospace),
            FontChoice.CONDENSED to stringResource(R.string.settings_font_condensed),
            FontChoice.LIGHT to stringResource(R.string.settings_font_light),
            FontChoice.MEDIUM to stringResource(R.string.settings_font_medium),
            FontChoice.CASUAL to stringResource(R.string.settings_font_casual),
            FontChoice.SMALLCAPS to stringResource(R.string.settings_font_smallcaps),
            FontChoice.CURSIVE to stringResource(R.string.settings_font_cursive),
            FontChoice.MOTO_ROOKERY to stringResource(R.string.settings_font_moto_rookery),
            FontChoice.MOTO_WORK_SANS to stringResource(R.string.settings_font_moto_work_sans),
            FontChoice.MOTO_EXO2 to stringResource(R.string.settings_font_moto_exo2),
            FontChoice.MOTO_ROBOTO_SLAB to stringResource(R.string.settings_font_moto_roboto_slab),
        ).filter { (key, _) -> phoneFonts.getValue(key) }
        ExpressiveSegmentedControl(
            title = stringResource(R.string.settings_font_family),
            options = fontOptions,
            selected = s.appearance.fontFamily,
            onSelect = { viewModel.setAppFontFamily(it, screenType) },
            icon = null,
        )
        ExpressiveRowDivider()

        // Headings apart from the text: pixel titles over plain text, or plain titles over a pixel font.
        ExpressiveSegmentedControl(
            title = stringResource(R.string.settings_heading_font),
            options = listOf(FontChoice.SAME to stringResource(R.string.settings_heading_font_same)) + fontOptions,
            selected = s.appearance.headingFont,
            onSelect = { viewModel.setAppHeadingFont(it, screenType) },
            icon = null,
        )
        ExpressiveRowDivider()

        ExpressiveSwitchRow(
            title = stringResource(R.string.settings_font_bold),
            subtitle = stringResource(R.string.settings_font_bold_desc),
            checked = s.appearance.fontBold,
            onCheckedChange = { viewModel.setAppFontBold(it, screenType) },
        )
        ExpressiveRowDivider()

        ExpressiveSliderRow(
            title = stringResource(R.string.settings_font_size_scale),
            value = s.appearance.fontSizeScale,
            onValueChange = { viewModel.setAppFontSizeScale(it, screenType) },
            valueRange = 0.7f..1.4f,
            valueDisplay = "%.2fx".format(s.appearance.fontSizeScale),
        )
    }
}

/**
 * Folark's own widgets (now playing, most used apps, device status, quick note): a theme each and
 * their options. One set for both displays — a widget looks the same wherever it is placed.
 */
@Composable
internal fun FolarkWidgetsSection(s: LauncherSettings, viewModel: SettingsViewModel) {
    ExpressiveCategoryContainer(
        title = stringResource(R.string.settings_folark_widgets),
        icon = Icons.Rounded.AutoAwesome,
        subtitle = stringResource(R.string.settings_folark_widgets_desc),
        sharedByBothDisplays = true,
    ) {
        ExpressiveSwitchRow(
            title = stringResource(R.string.settings_weather_animated),
            subtitle = stringResource(R.string.settings_weather_animated_desc),
            checked = s.widgets.weatherAnimated,
            onCheckedChange = viewModel::setWeatherWidgetAnimated,
        )
        ExpressiveRowDivider()
        if (s.widgets.weatherAnimated) {
            ExpressiveSegmentedControl(
                title = stringResource(R.string.settings_weather_awake),
                options = listOf(
                    "15" to "15 s",
                    "45" to "45 s",
                    "120" to "2 min",
                    "0" to stringResource(R.string.settings_weather_awake_always),
                ),
                selected = s.widgets.weatherAwakeSeconds.toString(),
                onSelect = { viewModel.setWeatherAwakeSeconds(it.toInt()) },
            )
            Text(
                text = stringResource(R.string.settings_weather_awake_desc),
                color = LocalExpressivePalette.current.dim,
                fontSize = 12.sp,
                lineHeight = 16.sp,
            )
            ExpressiveRowDivider()
        }

        WeatherLocationRow()
        ExpressiveRowDivider()

        ExpressiveSegmentedControl(
            title = stringResource(R.string.settings_clock_style),
            options = listOf(
                ClockStyle.CLASSIC to stringResource(R.string.settings_clock_style_classic),
                ClockStyle.DUO to stringResource(R.string.settings_clock_style_duo),
                ClockStyle.LIGHT to stringResource(R.string.settings_clock_style_light),
                ClockStyle.DOT to stringResource(R.string.settings_clock_style_dot),
                ClockStyle.STACKED to stringResource(R.string.settings_clock_style_stacked),
                ClockStyle.GLASS_PILL to "Glass Pill",
                ClockStyle.OUTLINE to "Outline",
                ClockStyle.VERTICAL_STACK to "Vertical Stack",
                ClockStyle.NEUMORPHIC to "Embossed Glass",
                ClockStyle.NOTHING_NDOT to "Nothing NDot 57",
            ),
            selected = s.widgets.clockStyle,
            onSelect = viewModel::setClockWidgetStyle,
            icon = null,
        )
        ExpressiveRowDivider()

        ExpressiveSwitchRow(
            title = stringResource(R.string.settings_clock_glass),
            subtitle = stringResource(R.string.settings_clock_glass_desc),
            checked = s.widgets.clockGlassEffect,
            onCheckedChange = viewModel::setClockWidgetGlassEffect,
        )
        ExpressiveRowDivider()

        ExpressiveSegmentedControl(
            title = stringResource(R.string.settings_clock_text),
            options = listOf(
                false to stringResource(R.string.settings_clock_text_white),
                true to stringResource(R.string.settings_clock_text_dark),
            ),
            selected = s.widgets.clockDarkText,
            onSelect = viewModel::setClockWidgetDarkText,
            icon = null,
        )
        ExpressiveRowDivider()

        ExpressiveSegmentedControl(
            title = stringResource(R.string.settings_clock_minutes),
            options = listOf(
                ClockMinuteColor.STYLE to stringResource(R.string.settings_clock_minutes_style),
                ClockMinuteColor.WHITE to stringResource(R.string.settings_clock_minutes_white),
                ClockMinuteColor.LIGHT_GREY to stringResource(R.string.settings_clock_minutes_light_grey),
                ClockMinuteColor.GREY to stringResource(R.string.settings_clock_minutes_grey),
                ClockMinuteColor.DARK_GREY to stringResource(R.string.settings_clock_minutes_dark_grey),
                ClockMinuteColor.BLACK to stringResource(R.string.settings_clock_minutes_black),
            ),
            selected = s.widgets.clockMinuteColor,
            onSelect = viewModel::setClockMinuteColor,
            icon = null,
        )
        ExpressiveRowDivider()

        ExpressiveSliderRow(
            title = stringResource(R.string.settings_clock_minutes_opacity),
            value = s.widgets.clockMinuteOpacity,
            onValueChange = viewModel::setClockMinuteOpacity,
            valueRange = 0.1f..1f,
            valueDisplay = "${(s.widgets.clockMinuteOpacity * 100).roundToInt()}%",
        )
        ExpressiveRowDivider()

        ExpressiveSegmentedControl(
            title = stringResource(R.string.settings_widget_media_theme),
            options = listOf(
                WidgetTheme.DEFAULT to stringResource(R.string.settings_widget_theme_default),
                WidgetTheme.DARK to stringResource(R.string.settings_folder_theme_dark),
                WidgetTheme.LIGHT to stringResource(R.string.settings_folder_theme_light),
                WidgetTheme.ACCENT to stringResource(R.string.settings_folder_theme_accent),
            ),
            selected = s.widgets.mediaTheme,
            onSelect = viewModel::setMediaWidgetTheme,
            icon = null,
        )
        ExpressiveRowDivider()

        ExpressiveSwitchRow(
            title = stringResource(R.string.settings_widget_media_artwork),
            checked = s.widgets.mediaArtwork,
            onCheckedChange = viewModel::setMediaWidgetArtwork,
        )
        ExpressiveRowDivider()

        ExpressiveSegmentedControl(
            title = stringResource(R.string.settings_widget_apps_theme),
            options = listOf(
                WidgetTheme.DEFAULT to stringResource(R.string.settings_widget_theme_default),
                WidgetTheme.DARK to stringResource(R.string.settings_folder_theme_dark),
                WidgetTheme.LIGHT to stringResource(R.string.settings_folder_theme_light),
                WidgetTheme.ACCENT to stringResource(R.string.settings_folder_theme_accent),
            ),
            selected = s.widgets.appsTheme,
            onSelect = viewModel::setAppsWidgetTheme,
            icon = null,
        )
        ExpressiveRowDivider()

        ExpressiveSwitchRow(
            title = stringResource(R.string.settings_widget_apps_labels),
            checked = s.widgets.appsLabels,
            onCheckedChange = viewModel::setAppsWidgetLabels,
        )
        ExpressiveRowDivider()

        ExpressiveSegmentedControl(
            title = stringResource(R.string.settings_widget_stats_theme),
            options = listOf(
                WidgetTheme.DEFAULT to stringResource(R.string.settings_widget_theme_default),
                WidgetTheme.DARK to stringResource(R.string.settings_folder_theme_dark),
                WidgetTheme.LIGHT to stringResource(R.string.settings_folder_theme_light),
                WidgetTheme.ACCENT to stringResource(R.string.settings_folder_theme_accent),
            ),
            selected = s.widgets.statsTheme,
            onSelect = viewModel::setStatsWidgetTheme,
            icon = null,
        )
        ExpressiveRowDivider()

        ExpressiveSwitchRow(
            title = stringResource(R.string.settings_widget_stats_battery),
            checked = s.widgets.statsShowBattery,
            onCheckedChange = viewModel::setStatsShowBattery,
        )
        ExpressiveRowDivider()

        ExpressiveSwitchRow(
            title = stringResource(R.string.settings_widget_stats_storage),
            checked = s.widgets.statsShowStorage,
            onCheckedChange = viewModel::setStatsShowStorage,
        )
        ExpressiveRowDivider()

        ExpressiveSwitchRow(
            title = stringResource(R.string.settings_widget_stats_memory),
            checked = s.widgets.statsShowMemory,
            onCheckedChange = viewModel::setStatsShowMemory,
        )
        ExpressiveRowDivider()

        ExpressiveSwitchRow(
            title = stringResource(R.string.settings_widget_stats_bluetooth),
            checked = s.widgets.statsShowBluetooth,
            onCheckedChange = viewModel::setStatsShowBluetooth,
        )
        ExpressiveRowDivider()

        ExpressiveSegmentedControl(
            title = stringResource(R.string.settings_widget_note_theme),
            options = listOf(
                WidgetTheme.DEFAULT to stringResource(R.string.settings_widget_theme_default),
                WidgetTheme.DARK to stringResource(R.string.settings_folder_theme_dark),
                WidgetTheme.LIGHT to stringResource(R.string.settings_folder_theme_light),
                WidgetTheme.ACCENT to stringResource(R.string.settings_folder_theme_accent),
            ),
            selected = s.widgets.noteTheme,
            onSelect = viewModel::setNoteWidgetTheme,
            icon = null,
        )
        ExpressiveRowDivider()

        ExpressiveSegmentedControl(
            title = stringResource(R.string.settings_widget_note_size),
            options = listOf(
                SizeChoice.SMALL to stringResource(R.string.settings_folder_open_small),
                SizeChoice.MEDIUM to stringResource(R.string.settings_folder_open_medium),
                SizeChoice.LARGE to stringResource(R.string.settings_folder_open_large),
            ),
            selected = s.widgets.noteTextSize,
            onSelect = viewModel::setNoteWidgetTextSize,
            icon = null,
        )
    }
}

