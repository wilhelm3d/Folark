package org.arkikeskus.launcher.feature.appdrawer

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.arkikeskus.launcher.model.AppItem
import org.arkikeskus.launcher.ui.component.AppIcon
import org.arkikeskus.launcher.ui.expressive.LocalAccent

/**
 * One drawer tab, edited in one place: its name, the apps it holds and the way to delete it.
 *
 * Reached by holding a tab chip (without sliding it) or from the options button of the open tab in
 * the two-pane drawer. A new tab opens here straight away, so naming it and picking its apps is a
 * single step instead of a name dialog followed by drags onto a 56 dp chip.
 *
 * Every checkmark applies at once — the sheet is a view of the stored folder, not a form to submit —
 * so the drawer behind it already shows the tab the way it will stay.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DrawerTabEditor(
    folder: DrawerFolderUi,
    allApps: List<AppItem>,
    onRename: (String) -> Unit,
    onAddApps: (List<String>) -> Unit,
    onRemoveApp: (AppItem) -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var name by remember(folder.id) { mutableStateOf(folder.name) }
    var query by remember(folder.id) { mutableStateOf("") }
    var confirmDelete by remember(folder.id) { mutableStateOf(false) }

    // One write for the name, when the sheet is done — not one per keystroke.
    fun commitName() {
        val trimmed = name.trim()
        if (trimmed.isNotEmpty() && trimmed != folder.name) onRename(trimmed)
    }

    val members = folder.apps.mapTo(HashSet()) { it.key }
    val shown = remember(allApps, query) {
        if (query.isBlank()) allApps else allApps.filter { it.label.contains(query, ignoreCase = true) }
    }
    val accent = LocalAccent.current

    ModalBottomSheet(
        onDismissRequest = {
            commitName()
            onDismiss()
        },
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    ) {
        // A fixed share of the screen: the name and the search stay at the top, the app list takes
        // the middle (and scrolls), the buttons sit at the bottom — on a folded phone as much as on
        // an unfolded one.
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.85f)
                .padding(horizontal = 20.dp)
                .navigationBarsPadding(),
        ) {
            Text(
                text = stringResource(R.string.folder_editor_edit),
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = stringResource(R.string.folder_add_to_count, folder.apps.size),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 2.dp),
            )
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                label = { Text(stringResource(R.string.folder_name_label)) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { commitName() }),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp),
            )
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                label = { Text(stringResource(R.string.folder_popover_search)) },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp),
            )
            if (shown.isEmpty()) {
                Text(
                    text = stringResource(R.string.folder_popover_no_match),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(vertical = 16.dp),
                )
            }
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(top = 4.dp),
            ) {
                items(shown, key = { it.key }) { app ->
                    val member = app.key in members
                    // A checkmark is the state, the row is the switch: tap adds, tap again removes.
                    TabAppRow(
                        app = app,
                        member = member,
                        accent = accent,
                        onToggle = { if (member) onRemoveApp(app) else onAddApps(listOf(app.key)) },
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp, bottom = 12.dp),
            ) {
                TextButton(onClick = { confirmDelete = true }) {
                    Text(stringResource(R.string.folder_delete), color = MaterialTheme.colorScheme.error)
                }
                Spacer(Modifier.weight(1f))
                Button(
                    onClick = {
                        commitName()
                        onDismiss()
                    },
                    shape = RoundedCornerShape(50),
                    colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                        containerColor = accent,
                        contentColor = Color(0xFF0B1512),
                    ),
                ) {
                    Text(
                        stringResource(R.string.folder_editor_done),
                        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                    )
                }
            }
        }
    }

    if (confirmDelete) {
        // Deleting a folder is not undoable, so it asks first — the apps themselves stay in the drawer.
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            shape = RoundedCornerShape(24.dp),
            containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
            title = {
                Text(
                    text = stringResource(R.string.folder_delete),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                )
            },
            text = {
                Text(
                    text = stringResource(R.string.folder_delete_confirm, folder.name),
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmDelete = false
                        onDelete()
                        onDismiss()
                    },
                    colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                    shape = RoundedCornerShape(50),
                ) {
                    Text(
                        stringResource(R.string.folder_delete),
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) {
                    Text(stringResource(R.string.folder_cancel))
                }
            },
        )
    }
}

/** One app of the tab editor: its icon, its name and whether the tab holds it. */
@Composable
private fun TabAppRow(app: AppItem, member: Boolean, accent: Color, onToggle: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .toggleable(value = member, role = Role.Checkbox, onValueChange = { onToggle() })
            .padding(horizontal = 8.dp, vertical = 8.dp),
    ) {
        AppIcon(appItem = app, labelColor = Color.Transparent, showLabel = false, iconSize = 30.dp)
        Text(
            text = app.label,
            color = MaterialTheme.colorScheme.onSurface,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .padding(start = 14.dp),
        )
        if (member) {
            Icon(
                Icons.Rounded.Check,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(20.dp),
            )
        } else {
            Spacer(Modifier.width(20.dp))
        }
    }
}
