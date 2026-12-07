package org.arkikeskus.launcher.feature.home

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import org.arkikeskus.launcher.model.AppItem
import org.arkikeskus.launcher.model.IconShape

/**
 * Picks one icon for one app out of the installed icon packs ([packs]: package to label). The grid
 * lists the icons the chosen pack ships ([loadNames]), each drawn on demand ([loadIcon]); a search
 * field narrows them by name. [onReset] returns the app to its normal icon.
 */
@Composable
internal fun IconPickerDialog(
    app: AppItem,
    /** This app's own shape (null: it follows the global one), and setting it (null: follow again). */
    shape: IconShape?,
    onShape: (IconShape?) -> Unit,
    /** Themed icons are on: the glyph colour row is offered. */
    themed: Boolean,
    /** This app's own glyph colour (0xRRGGBB; null: the theme's), and setting it. */
    glyph: Int?,
    onGlyph: (Int?) -> Unit,
    packs: List<Pair<String, String>>,
    hasCustomIcon: Boolean,
    loadNames: suspend (pack: String) -> List<String>,
    loadIcon: suspend (pack: String, drawable: String) -> ImageBitmap?,
    onPick: (pack: String, drawable: String) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
) {
    var chosenPack by remember { mutableStateOf<String?>(null) }
    val pack = chosenPack ?: packs.firstOrNull()?.first
    var query by remember { mutableStateOf("") }
    // null = still loading the pack's icon list.
    val names by produceState<List<String>?>(initialValue = null, pack) {
        value = null
        value = if (pack == null) emptyList() else loadNames(pack)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.icon_picker_title, app.label)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                // Its shape, for this app alone (works without an icon pack too).
                Text(stringResource(R.string.icon_picker_shape), style = MaterialTheme.typography.labelLarge)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = shape == null,
                        onClick = { onShape(null) },
                        label = { Text(stringResource(R.string.icon_shape_follow), maxLines = 1) },
                    )
                    APP_SHAPES.forEach { (value, label) ->
                        FilterChip(
                            selected = shape == value,
                            onClick = { onShape(value) },
                            label = { Text(stringResource(label), maxLines = 1) },
                        )
                    }
                }
                // The themed icon's glyph in a colour of its own, to make one app stand out.
                if (themed) {
                    Text(stringResource(R.string.icon_picker_glyph), style = MaterialTheme.typography.labelLarge)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FilterChip(
                            selected = glyph == null,
                            onClick = { onGlyph(null) },
                            label = { Text(stringResource(R.string.icon_picker_glyph_theme), maxLines = 1) },
                        )
                        GLYPH_COLOURS.forEach { rgb ->
                            val chosen = glyph == rgb
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(androidx.compose.foundation.shape.CircleShape)
                                    .background(androidx.compose.ui.graphics.Color(0xFF000000 or rgb.toLong()))
                                    .then(
                                        if (chosen) Modifier.border(3.dp, MaterialTheme.colorScheme.onSurface, androidx.compose.foundation.shape.CircleShape)
                                        else Modifier,
                                    )
                                    .selectable(selected = chosen, role = Role.RadioButton) { onGlyph(rgb) },
                            )
                        }
                    }
                }
                if (pack == null) {
                    Text(
                        text = stringResource(R.string.icon_picker_no_packs),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                } else {
                    if (packs.size > 1) {
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            packs.forEach { (packageName, label) ->
                                FilterChip(
                                    selected = packageName == pack,
                                    onClick = { chosenPack = packageName },
                                    label = { Text(label, maxLines = 1) },
                                )
                            }
                        }
                    }
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        label = { Text(stringResource(R.string.icon_picker_search)) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    val all = names
                    val shown = remember(all, query) {
                        val q = query.trim()
                        if (all == null || q.isEmpty()) all.orEmpty() else all.filter { it.contains(q, ignoreCase = true) }
                    }
                    when {
                        all == null -> Text(stringResource(R.string.icon_picker_loading))
                        shown.isEmpty() -> Text(stringResource(R.string.icon_picker_empty))
                        else -> LazyVerticalGrid(
                            columns = GridCells.Adaptive(56.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 340.dp),
                        ) {
                            items(items = shown, key = { it }) { name ->
                                val bitmap by produceState<ImageBitmap?>(initialValue = null, pack, name) {
                                    value = loadIcon(pack, name)
                                }
                                Box(
                                    modifier = Modifier
                                        .padding(4.dp)
                                        .size(48.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable { onPick(pack, name) },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    bitmap?.let {
                                        Image(bitmap = it, contentDescription = name, modifier = Modifier.size(42.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.split_pick_cancel)) }
        },
        dismissButton = {
            if (hasCustomIcon) {
                TextButton(onClick = onReset) { Text(stringResource(R.string.icon_picker_reset)) }
            }
        },
    )
}

/** The glyph colours an app can have of its own (0xRRGGBB): red, orange, yellow, green, teal, blue, violet, pink. */
private val GLYPH_COLOURS = listOf(0xFF6B6B, 0xFFA94D, 0xFFD43B, 0x69DB7C, 0x38D9A9, 0x4DABF7, 0x9775FA, 0xF783AC)

/** The shapes an app can have of its own, with their names. */
private val APP_SHAPES = listOf(
    IconShape.SYSTEM to R.string.icon_shape_system,
    IconShape.CIRCLE to R.string.icon_shape_circle,
    IconShape.SQUIRCLE to R.string.icon_shape_squircle,
    IconShape.ROUNDED to R.string.icon_shape_rounded,
    IconShape.SQUARE to R.string.icon_shape_square,
    IconShape.TEARDROP to R.string.icon_shape_teardrop,
    IconShape.PEBBLE to R.string.icon_shape_pebble,
    IconShape.ARCH to R.string.icon_shape_arch,
    IconShape.HEXAGON to R.string.icon_shape_hexagon,
    IconShape.DIAMOND to R.string.icon_shape_diamond,
    IconShape.COOKIE to R.string.icon_shape_cookie,
)
