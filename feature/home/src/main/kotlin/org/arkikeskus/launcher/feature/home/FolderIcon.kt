package org.arkikeskus.launcher.feature.home

import org.arkikeskus.launcher.ui.theme.InkOnLight
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.arkikeskus.launcher.data.IconShapes
import org.arkikeskus.launcher.model.AppItem
import org.arkikeskus.launcher.model.FolderPreview
import org.arkikeskus.launcher.model.FolderShape
import org.arkikeskus.launcher.model.FolderTheme
import org.arkikeskus.launcher.model.LauncherSettings
import org.arkikeskus.launcher.model.SizeChoice
import org.arkikeskus.launcher.model.ThemedStyle
import org.arkikeskus.launcher.ui.component.folderIconsColors
import org.arkikeskus.launcher.ui.component.folderSolidColor
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import org.arkikeskus.launcher.ui.component.AppIcon
import org.arkikeskus.launcher.ui.component.AppLabel
import org.arkikeskus.launcher.ui.component.LocalIconShape
import org.arkikeskus.launcher.ui.component.LiquidGlassContainer
import org.arkikeskus.launcher.ui.component.NotificationBadge
import org.arkikeskus.launcher.ui.component.badgeAlignment
import org.arkikeskus.launcher.ui.component.folderTileGap
import org.arkikeskus.launcher.ui.component.folderTileInset
import org.arkikeskus.launcher.ui.component.folderTileShape

/**
 * How home folders look (Settings ▸ Grid ▸ Folders): the closed tile's [shape], colour [theme] and
 * [preview], and the opened folder's grid [openColumns] and [openSize].
 */
internal data class FolderStyle(
    val shape: FolderShape = FolderShape.ICON,
    val theme: FolderTheme = FolderTheme.ICONS,
    val preview: FolderPreview = FolderPreview.GRID_2,
    val openColumns: Int = 4,
    val openSize: SizeChoice = SizeChoice.MEDIUM,
    /** The apps in the tile open with a tap on them (Settings ▸ Folders ▸ Open apps from the tile). */
    val directApps: Boolean = false,
    /** How the app icons are themed (null: they aren't), for the "Like icons" colour. */
    val icons: ThemedStyle? = null,
)

/** The folder style of the display in use; provided by HomeScreen from the settings. */
internal val LocalFolderStyle = compositionLocalOf { FolderStyle() }

/** The solid background of a folder [theme], or null for Liquid Glass (which is not one colour). */
@Composable
internal fun folderThemeColor(theme: FolderTheme): Color? = folderSolidColor(theme, LocalFolderStyle.current.icons)

/** The text colour that reads on a folder [theme]'s background. */
@Composable
internal fun folderContentColor(theme: FolderTheme): Color = when (theme) {
    FolderTheme.ICONS -> folderIconsColors(LocalFolderStyle.current.icons)?.second ?: MaterialTheme.colorScheme.onSurface
    FolderTheme.DARK -> Color.White
    FolderTheme.LIGHT -> InkOnLight
    FolderTheme.ACCENT -> MaterialTheme.colorScheme.onPrimaryContainer
    else -> MaterialTheme.colorScheme.onSurface
}

/** A folder background in the chosen [theme]: Liquid Glass, or a solid themed colour. */
@Composable
internal fun FolderSurface(
    theme: FolderTheme,
    shape: Shape,
    glassBlurRadius: Float,
    glassDarkTint: Float,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val color = folderThemeColor(theme)
    if (color == null) {
        LiquidGlassContainer(
            blurRadiusDp = glassBlurRadius,
            darkTintAlpha = glassDarkTint,
            shape = shape,
            modifier = modifier,
        ) { content() }
    } else {
        Box(modifier = modifier.clip(shape).background(color)) { content() }
    }
}

/**
 * A home-screen folder: a tile previewing its apps (a 2×2 or 3×3 grid, or the first app as a cover),
 * an optional label, and a notification badge (aggregated from its contents). Shape, theme and
 * preview come from [LocalFolderStyle].
 */
@Composable
internal fun FolderIcon(
    name: String,
    apps: List<AppItem>,
    showLabel: Boolean,
    badgeCount: Int,
    badgeShowCount: Boolean,
    badgeScale: Float = 1f,
    labelColor: Color = Color.White,
    size: Dp = 52.dp,
    glassBlurRadius: Float = 25f,
    glassDarkTint: Float = 0.45f,
    modifier: Modifier = Modifier,
    /** Where each place of the tile is on screen (its index, bounds in the root), for a tap on an app. */
    onSlotBounds: ((Int, androidx.compose.ui.geometry.Rect) -> Unit)? = null,
) {
    val style = LocalFolderStyle.current
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(contentAlignment = badgeAlignment()) {
            // EVERYTHING inside scales with the tile — padding and gap included. A fixed padding/gap
            // with linearly scaled icons inverted the margin below ~45dp tiles (6–7 columns on a
            // narrow screen), squeezing the preview asymmetrically out of its card.
            // "Like icons" takes the icons' own outline, so a folder matches the apps beside it.
            val iconShape = LocalIconShape.current
            val iconOutline = remember(iconShape) { IconShapes.pathData(iconShape) }
            val tileShape = remember(style.shape, iconOutline, size) { folderTileShape(style.shape, iconOutline, size) }
            val inset = folderTileInset(style.shape, iconShape, size)
            val gap = folderTileGap(size)
            FolderSurface(
                theme = style.theme,
                shape = tileShape,
                glassBlurRadius = glassBlurRadius,
                glassDarkTint = glassDarkTint,
                modifier = Modifier.size(size),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(inset),
                    contentAlignment = Alignment.Center,
                ) {
                    if (style.preview == FolderPreview.COVER) {
                        PreviewSlot(apps.firstOrNull(), size - inset * 2)
                    } else {
                        val perSide = if (style.preview == FolderPreview.GRID_3) 3 else 2
                        val mini = (size - inset * 2 - gap * (perSide - 1)) / perSide
                        val slots = perSide * perSide
                        // Apps open from the tile: with more apps than places, the last place says how
                        // many more there are, and a tap there opens the folder.
                        val more = if (style.directApps && apps.size > slots) apps.size - (slots - 1) else 0
                        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                            for (row in 0 until perSide) {
                                Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                                    for (column in 0 until perSide) {
                                        val index = row * perSide + column
                                        val place = if (onSlotBounds != null && style.directApps) {
                                            Modifier.onGloballyPositioned { onSlotBounds(index, it.boundsInRoot()) }
                                        } else {
                                            Modifier
                                        }
                                        Box(place) {
                                            if (more > 0 && index == slots - 1) {
                                                MoreSlot(more, mini, folderContentColor(style.theme))
                                            } else {
                                                PreviewSlot(apps.getOrNull(index), mini)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            NotificationBadge(count = badgeCount, showCount = badgeShowCount, scale = badgeScale)
        }
        // Home-only tile in a fixed centred cell: reserve the full label block (see AppLabel).
        if (showLabel) AppLabel(name, labelColor, reserveLines = true)
    }
}

@Composable
private fun PreviewSlot(app: AppItem?, size: Dp) {
    if (app == null) {
        Spacer(Modifier.size(size))
    } else {
        // Purely a picture: the tile around it owns the touch feedback and the gestures.
        AppIcon(
            appItem = app,
            labelColor = Color.Transparent,
            showLabel = false,
            iconSize = size,
            aquamorphicTouchEnabled = false,
        )
    }
}

/** The last place of a tile that opens apps directly: "+N" more apps, opening the folder. */
@Composable
private fun MoreSlot(count: Int, size: Dp, color: Color) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(color.copy(alpha = 0.16f)),
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.material3.Text(
            text = "+$count",
            color = color,
            fontSize = androidx.compose.ui.unit.TextUnit(size.value * 0.42f, androidx.compose.ui.unit.TextUnitType.Sp),
            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}
