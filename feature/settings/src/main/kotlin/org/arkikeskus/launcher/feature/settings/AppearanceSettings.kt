package org.arkikeskus.launcher.feature.settings

import android.os.Build
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material.icons.rounded.Widgets
import androidx.compose.material.icons.rounded.ViewCarousel
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import org.arkikeskus.launcher.data.IconPackInfo
import org.arkikeskus.launcher.model.CountStyle
import org.arkikeskus.launcher.model.IconShape
import org.arkikeskus.launcher.model.LauncherSettings
import org.arkikeskus.launcher.model.PeoplePrivacy
import org.arkikeskus.launcher.model.SettingsStyle
import org.arkikeskus.launcher.model.ThemedStyle
import org.arkikeskus.launcher.model.ScreenType
import org.arkikeskus.launcher.ui.component.LocalScreenType
import kotlin.math.roundToInt

// The cards of the Look pages (Theme, Icons, Motion) and of the Home screen page, one function each.

/** The look of these settings screens. */
@Composable
internal fun SettingsLookCard(
    s: LauncherSettings,
    viewModel: SettingsViewModel,
    screenType: ScreenType = LocalScreenType.current,
) {
    ExpressiveCategoryContainer(
        title = stringResource(R.string.settings_look),
        icon = Icons.Rounded.Palette,
        subtitle = stringResource(R.string.settings_look_desc),
    ) {
        ExpressiveSegmentedControl(
            title = stringResource(R.string.settings_look_style),
            options = listOf(
                SettingsStyle.STANDARD to stringResource(R.string.settings_look_standard),
                SettingsStyle.STUDIO to stringResource(R.string.settings_look_studio),
            ),
            selected = s.appearance.settingsStyle,
            onSelect = viewModel::setSettingsStyle,
        )
    }
}

/** Animations and fluid motion. */
@Composable
internal fun AnimationsCard(
    s: LauncherSettings,
    viewModel: SettingsViewModel,
    screenType: ScreenType = LocalScreenType.current,
) {
    ExpressiveCategoryContainer(
        title = stringResource(R.string.settings_animations_fluid_motion),
        icon = Icons.Rounded.AutoAwesome,
        subtitle = stringResource(R.string.settings_category_animations_desc),
    ) {
        ExpressiveSwitchRow(
            title = stringResource(R.string.settings_aquamorphic_touch),
            checked = s.motion.aquamorphicTouchEnabled,
            onCheckedChange = { viewModel.setAquamorphicTouchEnabled(it, screenType) },
        )
        ExpressiveRowDivider()

        ExpressiveSwitchRow(
            title = stringResource(R.string.settings_app_launch_zoom),
            checked = s.motion.appLaunchZoomEnabled,
            onCheckedChange = { viewModel.setAppLaunchZoomEnabled(it, screenType) },
        )
        ExpressiveRowDivider()

        ExpressiveSwitchRow(
            title = stringResource(R.string.settings_page_bounce),
            checked = s.home.pageBounceEnabled,
            onCheckedChange = { viewModel.setPageBounceEnabled(it, screenType) },
        )
        ExpressiveRowDivider()

        AnimationStyleRows(s = s, viewModel = viewModel)
    }
}

/** Dark mode, parallax and the folder glass. */
@Composable
internal fun BaseLookCard(
    s: LauncherSettings,
    viewModel: SettingsViewModel,
    screenType: ScreenType = LocalScreenType.current,
) {
    val overrides = LocalPreviewOverrides.current
    ExpressiveCategoryContainer(
        title = stringResource(R.string.settings_appearance),
        icon = Icons.Rounded.Palette,
        subtitle = stringResource(R.string.settings_base_look_desc),
    ) {
        ExpressiveSwitchRow(
            title = stringResource(R.string.settings_amoled_dark),
            checked = s.appearance.amoledDark,
            onCheckedChange = { viewModel.setAmoledDark(it, screenType) },
        )
        ExpressiveRowDivider()

        ExpressiveSwitchRow(
            title = stringResource(R.string.settings_parallax_wallpaper),
            checked = s.home.parallaxWallpaper,
            onCheckedChange = { viewModel.setParallaxWallpaper(it, screenType) },
        )
        ExpressiveRowDivider()

        // Glass look of home-screen folders (the drawer has its own glass controls).
        ExpressiveSliderRow(
            title = stringResource(R.string.settings_glass_blur_radius),
            value = s.drawer.glassBlurRadius,
            valueRange = 0f..50f,
            onValueChange = { viewModel.setGlassBlurRadius(it, screenType) },
            valueDisplay = "%d%%".format((s.drawer.glassBlurRadius * 2).roundToInt()),
            onDragValue = { overrides?.glassBlur = it },
        )
        ExpressiveRowDivider()

        ExpressiveSliderRow(
            title = stringResource(R.string.settings_glass_dark_tint),
            value = s.drawer.glassDarkTint,
            valueRange = 0f..0.9f,
            onValueChange = { viewModel.setGlassDarkTint(it, screenType) },
            valueDisplay = "%d%%".format((s.drawer.glassDarkTint * 100).roundToInt()),
            onDragValue = { overrides?.glassTint = it },
        )
    }
}

/** Themed icons, icon pack and shape. */
@Composable
internal fun IconsCard(
    s: LauncherSettings,
    viewModel: SettingsViewModel,
    screenType: ScreenType = LocalScreenType.current,
    iconPacks: List<IconPackInfo>,
    onIconPack: () -> Unit,
) {
    ExpressiveCategoryContainer(
        title = stringResource(R.string.settings_heading_icons),
        icon = Icons.Rounded.Apps,
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ExpressiveSwitchRow(
                title = stringResource(R.string.settings_themed_icons),
                checked = s.icons.useThemedIcons,
                onCheckedChange = { viewModel.setUseThemedIcons(it, screenType) },
            )
            ExpressiveRowDivider()
            if (s.icons.useThemedIcons) {
                ExpressiveSegmentedControl(
                    title = stringResource(R.string.settings_themed_style),
                    options = listOf(
                        ThemedStyle.CLASSIC to stringResource(R.string.settings_themed_style_classic),
                        ThemedStyle.INVERTED to stringResource(R.string.settings_themed_style_inverted),
                        ThemedStyle.GLASS to stringResource(R.string.settings_themed_style_glass),
                        ThemedStyle.DUOTONE to stringResource(R.string.settings_themed_style_duotone),
                        ThemedStyle.OWN to stringResource(R.string.settings_themed_style_own),
                        ThemedStyle.SOFT to stringResource(R.string.settings_themed_style_soft),
                    ),
                    selected = s.icons.themedIconStyle,
                    onSelect = viewModel::setThemedIconStyle,
                )
                ExpressiveRowDivider()
                ExpressiveSwitchRow(
                    title = stringResource(R.string.settings_force_themed_icons),
                    subtitle = stringResource(R.string.settings_force_themed_icons_desc),
                    checked = s.icons.forceThemedIcons,
                    onCheckedChange = viewModel::setForceThemedIcons,
                    shared = true,
                )
                ExpressiveRowDivider()
            }
        }

        val iconPackName = iconPacks.firstOrNull { it.packageName == s.icons.iconPack }?.label
            ?: stringResource(R.string.settings_icon_pack_system)
        ExpressiveActionItem(
            title = stringResource(R.string.settings_icon_pack),
            description = iconPackName,
            onClick = onIconPack,
        )
        ExpressiveRowDivider()

        IconShapeRow(selected = s.icons.shape, onSelect = viewModel::setIconShape)
        if (s.icons.shape != IconShape.SYSTEM) {
            ExpressiveRowDivider()
            ExpressiveSwitchRow(
                title = stringResource(R.string.settings_icon_shape_all),
                subtitle = stringResource(R.string.settings_icon_shape_all_desc),
                checked = s.icons.shapeAllIcons,
                onCheckedChange = viewModel::setShapeAllIcons,
                shared = true,
            )
        }
    }
}

/** Folark's status bar and weather on home, and room at the ends of Android's status bar. */
@Composable
internal fun StatusBarCard(
    s: LauncherSettings,
    viewModel: SettingsViewModel,
    screenType: ScreenType = LocalScreenType.current,
) {
    ExpressiveCategoryContainer(
        title = stringResource(R.string.settings_heading_status_bar),
        icon = Icons.Rounded.WbSunny,
    ) {
        WeatherToggle(enabled = s.widgets.showWeather, onSetEnabled = { viewModel.setShowWeather(it, screenType) })
        ExpressiveRowDivider()

        StatusBarToggle(enabled = s.statusBar.enabled, onSetEnabled = { viewModel.setShowStatusBar(it, screenType) })
        if (s.statusBar.enabled) {
            ExpressiveRowDivider()
            ExpressiveSliderRow(
                title = stringResource(R.string.settings_status_bar_scrim),
                value = s.statusBar.scrimOpacity,
                onValueChange = { viewModel.setStatusBarScrimOpacity(it, screenType) },
                valueDisplay = "%d%%".format((s.statusBar.scrimOpacity * 100).toInt()),
            )
        }
        ExpressiveRowDivider()

        ExpressiveSwitchRow(
            title = stringResource(R.string.settings_hide_status_bar),
            checked = s.statusBar.hideSystem,
            onCheckedChange = { viewModel.setHideSystemStatusBar(it, screenType) },
        )
        ExpressiveRowDivider()
        StatusBarIconsRow()
        ExpressiveRowDivider()

        // Android's own status bar (both displays, Vector module): room at its ends.
        ExpressiveSwitchRow(
            title = stringResource(R.string.settings_system_bar_padding),
            subtitle = stringResource(R.string.settings_system_bar_padding_desc),
            checked = s.statusBar.systemPadding,
            onCheckedChange = viewModel::setSystemBarPadding,
            shared = true,
        )
        if (s.statusBar.systemPadding) {
            ExpressiveStepperRow(
                title = stringResource(R.string.settings_system_bar_padding_inner),
                value = s.statusBar.systemPaddingInner,
                min = LauncherSettings.MIN_SYSTEM_PADDING,
                max = LauncherSettings.MAX_SYSTEM_PADDING,
                onValueChange = viewModel::setSystemBarPaddingInner,
            )
            ExpressiveStepperRow(
                title = stringResource(R.string.settings_system_bar_padding_cover),
                value = s.statusBar.systemPaddingCover,
                min = LauncherSettings.MIN_SYSTEM_PADDING,
                max = LauncherSettings.MAX_SYSTEM_PADDING,
                onValueChange = viewModel::setSystemBarPaddingCover,
            )
        }
        ExpressiveRowDivider()
        ExpressiveSliderRow(
            title = stringResource(R.string.settings_shade_height),
            subtitle = stringResource(R.string.settings_shade_height_desc),
            value = s.statusBar.shadeHeight / 100f,
            valueRange = 0.6f..1f,
            onValueChange = { viewModel.setShadeHeight(Math.round(it * 100)) },
            valueDisplay = "%d%%".format(s.statusBar.shadeHeight),
        )
        ExpressiveRowDivider()
        ExpressiveSwitchRow(
            title = stringResource(R.string.settings_shade_beside_dock),
            subtitle = stringResource(R.string.settings_shade_beside_dock_desc),
            checked = s.statusBar.shadeBesideDock,
            onCheckedChange = viewModel::setShadeBesideDock,
        )
    }
}

/** Widgets on home: background, counts and the People widget. */
@Composable
internal fun WidgetsCard(
    s: LauncherSettings,
    viewModel: SettingsViewModel,
    screenType: ScreenType = LocalScreenType.current,
    onCountStyle: () -> Unit,
    onPeoplePrivacy: () -> Unit,
    onBatchTimes: () -> Unit,
) {
    val overrides = LocalPreviewOverrides.current
    ExpressiveCategoryContainer(
        title = stringResource(R.string.settings_heading_widgets),
        icon = Icons.Rounded.Widgets,
    ) {
        ExpressiveSwitchRow(
            title = stringResource(R.string.settings_widget_tonal),
            checked = s.widgets.tonalBackground,
            onCheckedChange = { viewModel.setWidgetTonalBackground(it, screenType) },
        )
        ExpressiveRowDivider()

        ExpressiveSliderRow(
            title = stringResource(R.string.settings_widget_background_opacity),
            value = s.widgets.backgroundOpacity,
            onValueChange = { viewModel.setWidgetBackgroundOpacity((it * 20f).roundToInt() / 20f) },
            valueDisplay = "%d%%".format((s.widgets.backgroundOpacity * 100).roundToInt()),
            subtitle = stringResource(R.string.settings_widget_background_opacity_desc),
            onDragValue = { overrides?.widgetOpacity = it },
        )
        ExpressiveRowDivider()

        ExpressiveActionItem(
            title = stringResource(R.string.settings_notif_widget_count),
            description = stringResource(
                when (s.widgets.notificationCountStyle) {
                    CountStyle.DOT -> R.string.settings_notif_widget_count_dot
                    CountStyle.NONE -> R.string.settings_notif_widget_count_none
                    else -> R.string.settings_notif_widget_count_number
                },
            ),
            onClick = onCountStyle,
        )
        ExpressiveRowDivider()

        ExpressiveActionItem(
            title = stringResource(R.string.settings_people_privacy),
            shared = true,
            description = stringResource(
                when (s.widgets.peoplePrivacy) {
                    PeoplePrivacy.SENDER -> R.string.settings_people_privacy_sender
                    PeoplePrivacy.COUNT -> R.string.settings_people_privacy_count
                    else -> R.string.settings_people_privacy_all
                },
            ),
            onClick = onPeoplePrivacy,
        )
        ExpressiveRowDivider()

        ExpressiveSwitchRow(
            title = stringResource(R.string.settings_people_show_apps),
            shared = true,
            checked = s.widgets.peopleShowApps,
            onCheckedChange = viewModel::setPeopleShowApps,
        )
        ExpressiveRowDivider()

        ExpressiveSwitchRow(
            title = stringResource(R.string.settings_people_batch),
            shared = true,
            checked = s.widgets.peopleBatchEnabled,
            onCheckedChange = viewModel::setPeopleBatchEnabled,
        )
        if (s.widgets.peopleBatchEnabled) {
            ExpressiveRowDivider()
            ExpressiveActionItem(
                title = stringResource(R.string.settings_people_batch_times),
            shared = true,
                description = s.widgets.peopleBatchTimes.replace(",", ", "),
                onClick = onBatchTimes,
            )
        }
    }
}

/** Home pages: the page indicator and the lock. */
@Composable
internal fun HomePagesCard(
    s: LauncherSettings,
    viewModel: SettingsViewModel,
    screenType: ScreenType = LocalScreenType.current,
) {
    ExpressiveCategoryContainer(
        title = stringResource(R.string.settings_heading_home_pages),
        icon = Icons.Rounded.ViewCarousel,
    ) {
        ExpressiveSwitchRow(
            title = stringResource(R.string.settings_page_indicator),
            checked = s.home.showPageIndicator,
            onCheckedChange = { viewModel.setShowPageIndicator(it, screenType) },
        )
        ExpressiveRowDivider()

        ExpressiveSwitchRow(
            title = stringResource(R.string.settings_lock_desktop),
            shared = true,
            checked = s.home.desktopLocked,
            onCheckedChange = viewModel::setDesktopLocked,
        )
    }
}

