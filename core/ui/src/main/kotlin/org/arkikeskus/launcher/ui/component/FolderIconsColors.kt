package org.arkikeskus.launcher.ui.component

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.colorResource
import org.arkikeskus.launcher.model.ThemedStyle

/**
 * The plate and glyph colours of a folder in the "Like icons" colour, matching the themed app
 * icons beside it: the same pair Folark's themed icons are drawn in (the system's neutral and
 * accent tones, light or dark as the system is), swapped for Inverted. Null means a Liquid Glass
 * folder: for the Glass style, when themed icons are off (the apps keep their own colours), or
 * before Android 12, which has no such tones.
 *
 * Each app's own colour (Own, Soft) can't be one folder's colour, so those folders take the plain
 * themed pair, as Duotone's do.
 */
@Composable
fun folderIconsColors(style: ThemedStyle?): Pair<Color, Color>? {
    if (style == null || style == ThemedStyle.GLASS || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
    val dark = isSystemInDarkTheme()
    val plate = colorResource(if (dark) android.R.color.system_neutral1_800 else android.R.color.system_accent1_100)
    val glyph = colorResource(if (dark) android.R.color.system_accent1_100 else android.R.color.system_neutral2_700)
    return if (style == ThemedStyle.INVERTED) glyph to plate else plate to glyph
}

/**
 * The solid background of a folder in [theme] (closed tile, open sheet and the Settings preview
 * alike), or null for Liquid Glass, which is not one colour. [icons] is how the app icons are
 * themed, for Like icons (null: they aren't).
 */
@Composable
fun folderSolidColor(theme: org.arkikeskus.launcher.model.FolderTheme, icons: ThemedStyle?): Color? = when (theme) {
    org.arkikeskus.launcher.model.FolderTheme.ICONS -> folderIconsColors(icons)?.first
    org.arkikeskus.launcher.model.FolderTheme.DARK -> Color(0xE6131418)
    org.arkikeskus.launcher.model.FolderTheme.LIGHT -> Color(0xEBF5F5F7)
    org.arkikeskus.launcher.model.FolderTheme.ACCENT -> androidx.compose.material3.MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.94f)
    org.arkikeskus.launcher.model.FolderTheme.GLASS -> null
}
