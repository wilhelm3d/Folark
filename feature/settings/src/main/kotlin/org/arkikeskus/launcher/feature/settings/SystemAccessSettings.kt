package org.arkikeskus.launcher.feature.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.arkikeskus.launcher.system.Backend
import org.arkikeskus.launcher.system.BackendState
import org.arkikeskus.launcher.model.catching
import org.arkikeskus.launcher.system.HookFeature
import org.arkikeskus.launcher.system.PrivacyKind
import org.arkikeskus.launcher.system.PrivacyUse
import org.arkikeskus.launcher.system.SystemAccess
import org.arkikeskus.launcher.system.SystemBridge
import org.arkikeskus.launcher.system.SystemResult
import org.arkikeskus.launcher.system.ok
import java.text.DateFormat
import java.util.Date

/**
 * Settings ▸ Support ▸ System access: one line per way Folark reaches past an app's rights (the
 * module in System UI, root, the DUMP grant, the accessibility service), whether it is there, and
 * one Fix button. It answers "why doesn't split screen / Recents / lock work here?" in one place
 * instead of four pages. Read when the page opens and on each tap, never polled.
 */
@Composable
internal fun SystemAccessRow() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var checks by remember { mutableIntStateOf(0) }
    var access by remember { mutableStateOf<SystemAccess?>(null) }
    var fixing by remember { mutableStateOf(false) }
    LaunchedEffect(checks) {
        access = withContext(Dispatchers.IO) { SystemBridge.access(context) }
    }
    ExpressiveActionItem(
        title = stringResource(R.string.settings_support_access),
        description = stringResource(R.string.settings_support_access_desc),
        onClick = { checks++ },
    )
    val dateFormat = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
    val now = access
    Text(
        text = if (now == null) {
            stringResource(R.string.settings_support_access_checking)
        } else {
            // A plain loop: stringResource may not be called inside joinToString's (non-inline) lambda.
            val lines = ArrayList<String>(now.rows.size)
            for (row in now.rows) {
                val name = stringResource(backendName(row.backend))
                val state = when (row.state) {
                    BackendState.READY -> row.sinceMs?.let {
                        stringResource(R.string.settings_support_access_ready_since, dateFormat.format(Date(it)))
                    } ?: stringResource(R.string.settings_support_access_ready)
                    BackendState.HELD -> stringResource(R.string.settings_support_access_held)
                    BackendState.PARTLY -> stringResource(partlyText(row.backend))
                    BackendState.MISSING -> stringResource(R.string.settings_support_access_missing)
                }
                lines += stringResource(R.string.settings_support_access_row, if (row.state == BackendState.READY) "✓" else "✗", name, state)
            }
            // Which module features System UI's last start turned off, and what each one missed.
            for (check in now.selfTest?.broken.orEmpty()) {
                val missing = check.missing.joinToString().ifEmpty { stringResource(R.string.settings_support_access_nothing_hooked) }
                lines += stringResource(R.string.settings_support_access_feature_off, stringResource(featureName(check.feature)), missing)
            }
            lines.joinToString("\n")
        },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, top = 2.dp),
    )
    // The island's place in System UI (WP3): only with the module there, else there is nothing to test.
    if (now != null && now[Backend.HOOK].state != BackendState.MISSING) {
        val label = stringResource(R.string.settings_support_access_island_label)
        ExpressiveRowDivider()
        ExpressiveActionItem(
            title = stringResource(R.string.settings_support_access_island_test),
            description = stringResource(R.string.settings_support_access_island_test_desc),
            onClick = {
                scope.launch {
                    // Folark may have started after System UI: the module offers its host when asked.
                    val linked = withTimeoutOrNull(ISLAND_LINK_WAIT_MS) {
                        SystemBridge.islandHostLinked(context.applicationContext).first { it }
                    } ?: false
                    val shown = linked && showTestIsland(context, label).ok
                    Toast.makeText(
                        context,
                        if (shown) R.string.settings_support_access_island_shown else R.string.settings_support_access_island_unavailable,
                        Toast.LENGTH_LONG,
                    ).show()
                }
            },
        )
        PrivacyInUseLine()
    }
    // Fix only what Folark can fix itself: the grants (root gives them; without root, the adb line).
    val missingGrants = now != null && (now[Backend.DUMP].state != BackendState.READY || now[Backend.ACCESSIBILITY].state == BackendState.MISSING)
    if (missingGrants) {
        ExpressiveRowDivider()
        ExpressiveActionItem(
            title = stringResource(R.string.settings_support_access_fix),
            description = stringResource(R.string.settings_support_access_fix_desc),
            onClick = {
                if (fixing) return@ExpressiveActionItem
                fixing = true
                scope.launch {
                    val rooted = withContext(Dispatchers.IO) { SystemBridge.rootAvailable(recheck = true, prompt = true) }
                    if (rooted) {
                        withContext(Dispatchers.IO) { SystemBridge.grantEverything(context.applicationContext) }
                        Toast.makeText(context, R.string.settings_support_access_fixed, Toast.LENGTH_SHORT).show()
                    } else {
                        context.getSystemService(ClipboardManager::class.java)
                            ?.setPrimaryClip(ClipData.newPlainText("Folark", SystemBridge.grantCommand(context.packageName)))
                        Toast.makeText(context, R.string.settings_support_access_copied, Toast.LENGTH_LONG).show()
                    }
                    fixing = false
                    checks++
                }
            },
        )
    }
}

/**
 * What System UI's privacy chip shows now (camera, microphone, location, screen sharing, and which
 * app), as the island will get it from the module. It lets the user check the module's privacy tap
 * by opening the camera. Read only while the page is on screen (lifecycle-aware): System UI is
 * asked only while something collects it.
 */
@Composable
private fun PrivacyInUseLine() {
    val context = LocalContext.current
    val uses = remember(context) { SystemBridge.privacyInUse(context.applicationContext) }
    val result by uses.collectAsStateWithLifecycle(initialValue = null)
    val text = remember(result) { privacyText(context, result) }
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, top = 2.dp),
    )
}

/** The privacy line's text for [result] (null: no answer yet), with each app's name. */
private fun privacyText(context: Context, result: SystemResult<List<PrivacyUse>>?): String = when (result) {
    null -> context.getString(R.string.settings_support_access_privacy_reading)
    is SystemResult.Done -> if (result.value.isEmpty()) {
        context.getString(R.string.settings_support_access_privacy_none)
    } else {
        val lines = result.value.joinToString("\n") { use ->
            context.getString(
                if (use.paused) R.string.settings_support_access_privacy_use_ended else R.string.settings_support_access_privacy_use,
                context.getString(privacyKindName(use.kind)),
                appLabel(context, use.packageName),
            )
        }
        context.getString(R.string.settings_support_access_privacy_in_use, lines)
    }
    is SystemResult.Unavailable -> context.getString(R.string.settings_support_access_privacy_off, result.reason)
    is SystemResult.Refused -> context.getString(R.string.settings_support_access_privacy_off, result.reason.orEmpty())
    is SystemResult.TimedOut -> context.getString(R.string.settings_support_access_privacy_off, result.via.name)
}

/** The app's name as the launcher shows it, or its package when it can't be read. */
private fun appLabel(context: Context, packageName: String): String = catching {
    val pm = context.packageManager
    pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
}.getOrDefault(packageName)

/** The name of a privacy [kind] as the page shows it. */
private fun privacyKindName(kind: PrivacyKind): Int = when (kind) {
    PrivacyKind.CAMERA -> R.string.settings_support_access_privacy_camera
    PrivacyKind.MICROPHONE -> R.string.settings_support_access_privacy_microphone
    PrivacyKind.LOCATION -> R.string.settings_support_access_privacy_location
    PrivacyKind.SCREEN_SHARE -> R.string.settings_support_access_privacy_screen
}

/** The name of [backend] as the page shows it. */
private fun backendName(backend: Backend): Int = when (backend) {
    Backend.HOOK -> R.string.settings_support_access_hook
    Backend.ROOT -> R.string.settings_support_access_root
    Backend.DUMP -> R.string.settings_support_access_dump
    Backend.ACCESSIBILITY -> R.string.settings_support_access_accessibility
}

/** What "partly" means for [backend]. */
private fun partlyText(backend: Backend): Int = when (backend) {
    Backend.HOOK -> R.string.settings_support_access_partly_hook
    Backend.ACCESSIBILITY -> R.string.settings_support_access_partly_accessibility
    else -> R.string.settings_support_access_partly_dump
}

/** The name of a module [feature] as the page shows it (the same words as its own setting). */
private fun featureName(feature: HookFeature): Int = when (feature) {
    HookFeature.UNLOCK_SYNC -> R.string.settings_support_access_feature_unlock
    HookFeature.SPLIT_THREE -> R.string.settings_support_access_feature_split
    HookFeature.STATUS_BAR_PADDING -> R.string.settings_support_access_feature_status_bar
    HookFeature.DIVIDER_STOPS -> R.string.settings_support_access_feature_divider
    HookFeature.HEADS_UP_SIDE -> R.string.settings_support_access_feature_heads_up
    HookFeature.SHADE_DOCK -> R.string.settings_support_access_feature_shade_dock
    HookFeature.PRIVACY -> R.string.settings_support_access_feature_privacy
}

/** How long the island test waits for the module in System UI to offer its host after Folark asks. */
private const val ISLAND_LINK_WAIT_MS = 2_000L
