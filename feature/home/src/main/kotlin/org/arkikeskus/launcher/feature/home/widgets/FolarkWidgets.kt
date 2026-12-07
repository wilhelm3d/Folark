package org.arkikeskus.launcher.feature.home.widgets

import org.arkikeskus.launcher.ui.theme.InkOnLight
import org.arkikeskus.launcher.model.WidgetSettings
import org.arkikeskus.launcher.feature.home.R
import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckBox
import androidx.compose.material.icons.rounded.CheckBoxOutlineBlank
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.arkikeskus.launcher.data.AppRepository
import org.arkikeskus.launcher.data.AppUsageRepository
import org.arkikeskus.launcher.data.SettingsRepository
import org.arkikeskus.launcher.launcher.system.BatteryMonitor
import org.arkikeskus.launcher.model.AppItem
import org.arkikeskus.launcher.model.BatteryStatus
import org.arkikeskus.launcher.model.LauncherSettings
import org.arkikeskus.launcher.model.ScreenType
import org.arkikeskus.launcher.model.SizeChoice
import org.arkikeskus.launcher.model.WidgetTheme
import org.arkikeskus.launcher.ui.component.AppIcon
import javax.inject.Inject
import org.arkikeskus.launcher.model.catching
import org.arkikeskus.launcher.data.setNoteWidgetText

/** What the device-status widget shows besides the battery (which has its own live stream). */
data class DeviceStats(
    /** Used share of internal storage and of RAM, 0..1. */
    val storageUsed: Float = 0f,
    val memoryUsed: Float = 0f,
    /** Connected Bluetooth devices that report a battery level: name to percent. */
    val bluetooth: List<Pair<String, Int>> = emptyList(),
    /** True when Bluetooth batteries cannot be read until the user grants the permission. */
    val bluetoothNeedsPermission: Boolean = false,
)

/** Shared state of Folark's own widgets (now playing, most used, device status, quick note). */
@HiltViewModel
class FolarkWidgetsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val appRepository: AppRepository,
    appUsageRepository: AppUsageRepository,
    batteryMonitor: BatteryMonitor,
) : ViewModel() {

    /** The widgets' themes and options are stored once for both displays, so either profile reads them. */
    // Only the widgets' part: any other setting changing doesn't redraw these widgets.
    val widgets: StateFlow<WidgetSettings> = settingsRepository.settings(ScreenType.OUTER)
        .map { it.widgets }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), WidgetSettings())

    val battery: StateFlow<BatteryStatus?> = batteryMonitor.status
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), null)

    /** Anfo PowerLab's charging profile, when Anfo is installed and answers (see [AnfoCharge]). */
    val anfoCharge: StateFlow<AnfoCharge?> = AnfoChargeApi.watch(context)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), null)

    /** A tap on the charging ring: Anfo's next profile (off → fast, then gentle → battery care → off). */
    fun cycleAnfoCharge() {
        val now = anfoCharge.value ?: return
        if (now.status == AnfoChargeApi.STATUS_BUSY || now.status == AnfoChargeApi.STATUS_STARTING) return
        viewModelScope.launch(Dispatchers.IO) { AnfoChargeApi.set(context, AnfoChargeApi.next(now.profile)) }
    }

    /** Installed, non-hidden apps by how much they are used lately (the drawer's own ranking). */
    val topApps: StateFlow<List<AppItem>> = combine(
        appRepository.apps,
        appUsageRepository.usage,
        settingsRepository.hiddenApps,
    ) { apps, usage, hidden ->
        val now = System.currentTimeMillis()
        apps.asSequence()
            .filter { it.key !in hidden }
            .mapNotNull { app -> usage[app.key]?.let { app to AppUsageRepository.currentScore(it, now) } }
            .filter { it.second > 0f }
            .sortedWith(compareByDescending<Pair<AppItem, Float>> { it.second }.thenBy { it.first.label.lowercase() })
            .take(MAX_TOP_APPS)
            .map { it.first }
            .toList()
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    private val statsRefresh = MutableStateFlow(0)

    // Battery levels as the system announces them, by device address. This is the route open to
    // an ordinary app holding the Bluetooth permission; the direct getters below are refused on
    // most current devices.
    private val announcedLevels = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Int>>()

    /** What the direct getters last said, read at most every ten minutes. */
    @Volatile private var directLevels: Map<String, Pair<String, Int>> = emptyMap()

    /**
     * The system's Bluetooth battery announcements. Listened to only while a status widget is on
     * screen; an announcement updates the widget from memory, without reading the devices again.
     */
    private val bluetoothEvents = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            @SuppressLint("MissingPermission")
            override fun onReceive(receiverContext: Context?, intent: Intent?) {
                val device = catching {
                    @Suppress("DEPRECATION")
                    intent?.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                }.getOrNull() ?: return
                val address = catching { device.address }.getOrNull() ?: return
                val level = intent?.getIntExtra(EXTRA_BLUETOOTH_BATTERY, -1) ?: -1
                if (intent?.action == ACTION_BLUETOOTH_BATTERY && level in 0..100) {
                    val name = catching { device.alias ?: device.name }.getOrNull() ?: "Bluetooth"
                    announcedLevels[address] = name to level
                } else {
                    // Disconnected, or the level is no longer known.
                    announcedLevels.remove(address)
                    directLevels = directLevels - address
                }
                trySend(Unit)
            }
        }
        val filter = IntentFilter().apply {
            addAction(ACTION_BLUETOOTH_BATTERY)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
        }
        val registered = catching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                context.registerReceiver(receiver, filter)
            }
        }.isSuccess
        awaitClose { if (registered) catching { context.unregisterReceiver(receiver) } }
    }

    /** Re-read the device stats now (after the Bluetooth permission was answered). */
    fun refreshStats() {
        bluetoothReadAt = 0L
        statsRefresh.value++
    }

    // Storage hardly moves and Bluetooth batteries move slowly: both are kept between the
    // once-a-minute memory readings (storage for a day, Bluetooth for ten minutes).
    @Volatile private var storageReadAt = 0L
    @Volatile private var cachedStorage = 0f
    @Volatile private var bluetoothReadAt = 0L

    /** Polled only while a status widget is on screen (WhileSubscribed), once a minute. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val deviceStats: StateFlow<DeviceStats> = merge(statsRefresh.map { }, bluetoothEvents).flatMapLatest {
        flow {
            while (true) {
                emit(readDeviceStats())
                delay(STATS_INTERVAL_MS)
            }
        }
    }.flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), DeviceStats())

    private fun readDeviceStats(): DeviceStats {
        val clock = SystemClock.elapsedRealtime()
        if (storageReadAt == 0L || clock - storageReadAt >= STORAGE_INTERVAL_MS) {
            cachedStorage = catching {
                val stat = StatFs(Environment.getDataDirectory().path)
                val total = stat.totalBytes.toFloat()
                if (total <= 0f) 0f else 1f - stat.availableBytes / total
            }.getOrDefault(0f)
            storageReadAt = clock
        }
        val storage = cachedStorage
        val memory = catching {
            val info = ActivityManager.MemoryInfo()
            context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(info)
            if (info.totalMem <= 0L) 0f else 1f - info.availMem.toFloat() / info.totalMem
        }.getOrDefault(0f)
        val needsPermission = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        return DeviceStats(
            storageUsed = storage.coerceIn(0f, 1f),
            memoryUsed = memory.coerceIn(0f, 1f),
            bluetooth = if (needsPermission) {
                emptyList()
            } else {
                if (bluetoothReadAt == 0L || clock - bluetoothReadAt >= BLUETOOTH_INTERVAL_MS) {
                    directLevels = readDirectLevels()
                    bluetoothReadAt = clock
                }
                bluetoothBatteries()
            },
            bluetoothNeedsPermission = needsPermission,
        )
    }

    /** The connected devices' batteries: the direct readings, with every newer announcement on top. */
    private fun bluetoothBatteries(): List<Pair<String, Int>> {
        val levels = LinkedHashMap(directLevels)
        levels.putAll(announcedLevels)
        return levels.values.sortedBy { it.first.lowercase() }.take(MAX_BLUETOOTH_DEVICES)
    }

    /**
     * Battery levels of the connected Bluetooth devices, by address. The platform keeps these two
     * getters out of the public SDK, so they are looked up by name; on a system that refuses the
     * lookup only the announced levels are shown.
     */
    @SuppressLint("MissingPermission")
    private fun readDirectLevels(): Map<String, Pair<String, Int>> = catching {
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null || !adapter.isEnabled) {
            announcedLevels.clear()
            return@catching emptyMap()
        }
        val levels = LinkedHashMap<String, Pair<String, Int>>()
        adapter.bondedDevices.orEmpty().forEach { device ->
            val level = catching { device.javaClass.getMethod("getBatteryLevel").invoke(device) as? Int }
                .getOrNull() ?: -1
            val connected = catching { device.javaClass.getMethod("isConnected").invoke(device) as? Boolean }
                .getOrNull() ?: (level >= 0)
            if (connected && level in 0..100) levels[device.address] = (device.alias ?: device.name ?: "Bluetooth") to level
        }
        levels
    }.getOrDefault(emptyMap())

    fun launch(appItem: AppItem) { appRepository.launch(appItem) }

    fun setNoteText(text: String) = viewModelScope.launch { settingsRepository.setNoteWidgetText(text) }

    private companion object {
        const val MAX_TOP_APPS = 24
        const val MAX_BLUETOOTH_DEVICES = 2

        /** Sent by the system when a connected device reports its battery; not in the public SDK by name. */
        const val ACTION_BLUETOOTH_BATTERY = "android.bluetooth.device.action.BATTERY_LEVEL_CHANGED"
        const val EXTRA_BLUETOOTH_BATTERY = "android.bluetooth.device.extra.BATTERY_LEVEL"
        /** Memory is re-read this often while a status widget is on screen. */
        const val STATS_INTERVAL_MS = 60_000L
        const val STORAGE_INTERVAL_MS = 24L * 60 * 60 * 1000
        const val BLUETOOTH_INTERVAL_MS = 10L * 60 * 1000
    }
}

/** Background and text colour of one of Folark's own widgets in [theme]. */
@Composable
internal fun folarkWidgetColors(theme: WidgetTheme): Pair<Color, Color> {
    val (background, ink) = folarkThemeColors(theme)
    val alpha = LocalWidgetBackgroundAlpha.current
    // A faded card no longer backs dark text, so the text turns white on the wallpaper.
    return background.copy(alpha = background.alpha * alpha) to (if (alpha < WIDGET_LIGHT_TEXT_BELOW) Color.White else ink)
}

@Composable
private fun folarkThemeColors(theme: WidgetTheme): Pair<Color, Color> = when (theme) {
    WidgetTheme.DARK -> Color(0xE6131418) to Color.White
    WidgetTheme.LIGHT -> Color(0xF0F5F5F7) to InkOnLight
    WidgetTheme.ACCENT ->
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.95f) to MaterialTheme.colorScheme.onPrimaryContainer
    // Default: the same translucent (or tonal) card as the other built-in widgets.
    else -> widgetSurfaceColor() to widgetContentColor()
}

/** The card every Folark widget sits on, in its chosen [theme]; [content] gets the text colour. */
@Composable
internal fun FolarkWidgetSurface(
    theme: WidgetTheme,
    modifier: Modifier = Modifier,
    seeThrough: Boolean = false,
    content: @Composable BoxScope.(ink: Color) -> Unit,
) {
    val (background, ink) = folarkWidgetColors(theme)
    val shape = RoundedCornerShape(24.dp)
    Surface(
        // See-through: no fill and no outline, so only the wallpaper shows behind the content.
        modifier = if (seeThrough) modifier else modifier.border(1.dp, ink.copy(alpha = 0.16f * LocalWidgetBackgroundAlpha.current), shape),
        shape = shape,
        color = if (seeThrough) Color.Transparent else background,
        contentColor = ink,
    ) {
        Box { content(ink) }
    }
}

/** A grid of the apps used most lately; it fills whatever footprint it is given and reorders itself. */
@Composable
internal fun TopAppsWidget(modifier: Modifier = Modifier, viewModel: FolarkWidgetsViewModel = hiltViewModel()) {
    val widgets by viewModel.widgets.collectAsStateWithLifecycle()
    val apps by viewModel.topApps.collectAsStateWithLifecycle()
    FolarkWidgetSurface(theme = widgets.appsTheme, modifier = modifier) { ink ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(8.dp), contentAlignment = Alignment.Center) {
            val labels = widgets.appsLabels
            val cellWidth = 64.dp
            val cellHeight = if (labels) 78.dp else 56.dp
            val columns = (maxWidth / cellWidth).toInt().coerceAtLeast(1)
            val rows = (maxHeight / cellHeight).toInt().coerceAtLeast(1)
            val shown = apps.take(columns * rows)
            if (shown.isEmpty()) {
                Text(
                    text = stringResource(R.string.top_apps_widget_empty),
                    color = ink.copy(alpha = 0.8f),
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center,
                )
            } else {
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceEvenly) {
                    shown.chunked(columns).forEach { rowApps ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                            rowApps.forEach { app ->
                                AppIcon(
                                    appItem = app,
                                    labelColor = ink,
                                    iconSize = 44.dp,
                                    showLabel = labels,
                                    maxLabelLines = 1,
                                    modifier = Modifier.clickable { viewModel.launch(app) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** A sticky note: shows the text, a tap opens an editor. One note, shared by every note widget.
 *  A line starting with "[ ] " or "[x] " is a checklist item whose box taps right on the widget. */
@Composable
internal fun NoteWidget(modifier: Modifier = Modifier, viewModel: FolarkWidgetsViewModel = hiltViewModel()) {
    val widgets by viewModel.widgets.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf(false) }
    val fontSize = when (widgets.noteTextSize) {
        SizeChoice.SMALL -> 13.sp
        SizeChoice.LARGE -> 20.sp
        else -> 16.sp
    }
    // One stored line each: null = plain text, true/false = a checklist item's box.
    val lines = remember(widgets.noteText) { parseNoteLines(widgets.noteText) }
    FolarkWidgetSurface(theme = widgets.noteTheme, modifier = modifier) { ink ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable { editing = true }
                .padding(14.dp),
        ) {
            val text = widgets.noteText
            if (lines.none { it.checked != null }) {
                Text(
                    text = text.ifBlank { stringResource(R.string.note_widget_hint) },
                    color = if (text.isBlank()) ink.copy(alpha = 0.6f) else ink,
                    fontSize = fontSize,
                    lineHeight = fontSize * 1.3f,
                    overflow = TextOverflow.Ellipsis,
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    lines.forEachIndexed { index, line ->
                        val check = line.checked
                        if (check == null) {
                            Text(
                                text = line.text,
                                color = ink,
                                fontSize = fontSize,
                                lineHeight = fontSize * 1.3f,
                                overflow = TextOverflow.Ellipsis,
                            )
                        } else {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                // A checkbox to screen readers too (checked or not, with the line as its label).
                                modifier = Modifier.toggleable(value = check, role = Role.Checkbox) { viewModel.setNoteText(toggleNoteLine(widgets.noteText, index)) },
                            ) {
                                Icon(
                                    imageVector = if (check) Icons.Rounded.CheckBox else Icons.Rounded.CheckBoxOutlineBlank,
                                    contentDescription = null,
                                    tint = ink,
                                    modifier = Modifier.size(fontSize.value.dp * 1.1f),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = line.text,
                                    color = if (check) ink.copy(alpha = 0.5f) else ink,
                                    fontSize = fontSize,
                                    lineHeight = fontSize * 1.3f,
                                    textDecoration = if (check) TextDecoration.LineThrough else null,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    if (editing) {
        // Edited in a dialog, not in place: a text field on the home screen would fight the
        // launcher's own gestures and leave the keyboard over the icons.
        var draft by remember { mutableStateOf(widgets.noteText) }
        AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text(stringResource(R.string.note_widget_name)) },
            text = {
                Column {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp, max = 320.dp),
                    )
                    Text(
                        text = stringResource(R.string.note_checklist_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                    JournalButtons(draft = draft, onLeave = { editing = false })
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.setNoteText(draft)
                    editing = false
                }) { Text(stringResource(R.string.save)) }
            },
            dismissButton = {
                TextButton(onClick = { editing = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

/** Motorola's notes apps, newest first: Moto Note (stylus) on recent phones, then the older Journal. */
private val MOTO_NOTES = listOf("com.motorola.stylus", "com.motorola.journal")

/** The first of [MOTO_NOTES] that can be opened, with its name and its share target for text (if any). */
private class MotoNotes(val name: String, val open: Intent, val send: Intent?)

private fun findMotoNotes(context: android.content.Context): MotoNotes? {
    val pm = context.packageManager
    for (pkg in MOTO_NOTES) {
        val open = catching { pm.getLaunchIntentForPackage(pkg) }.getOrNull() ?: continue
        val name = catching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrNull() ?: continue
        val share = Intent(Intent.ACTION_SEND).setPackage(pkg).setType("text/plain")
        // Moto Note answers with two screens (a plain text note and a journal entry): the plain one,
        // named, so Android doesn't ask which.
        val targets = catching { pm.queryIntentActivities(share, 0) }.getOrDefault(emptyList())
        val target = targets.firstOrNull { it.activityInfo.name.endsWith(".TextNoteActivity") } ?: targets.firstOrNull()
        val send = target?.let { Intent(share).setClassName(pkg, it.activityInfo.name) }
        return MotoNotes(name, open, send)
    }
    return null
}

/**
 * Motorola's own notes app, when the phone has it: the note goes there as a new note (its share
 * target for text), or it opens for drawing and longer notes. Nothing shows without it.
 */
@Composable
private fun JournalButtons(draft: String, onLeave: () -> Unit) {
    val context = LocalContext.current
    val notes = remember { findMotoNotes(context) } ?: return
    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (draft.isNotBlank() && notes.send != null) {
            TextButton(onClick = {
                val send = Intent(notes.send).putExtra(Intent.EXTRA_TEXT, draft).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (startNotes(context, send, notes.name)) onLeave()
            }) { Text(stringResource(R.string.note_to_journal, notes.name)) }
        }
        TextButton(onClick = {
            if (startNotes(context, Intent(notes.open).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), notes.name)) onLeave()
        }) { Text(stringResource(R.string.note_open_journal, notes.name)) }
    }
}

private fun startNotes(context: android.content.Context, intent: Intent, name: String): Boolean =
    catching { context.startActivity(intent) }.isSuccess.also { ok ->
        if (!ok) android.widget.Toast.makeText(context, context.getString(R.string.note_journal_failed, name), android.widget.Toast.LENGTH_SHORT).show()
    }

/** One stored note line: [checked] null = plain text, true/false = a checklist item. */
private data class NoteLine(val checked: Boolean?, val text: String)

private fun parseNoteLines(text: String): List<NoteLine> = text.lines().map { line ->
    when {
        line.startsWith("[ ] ") -> NoteLine(checked = false, text = line.removePrefix("[ ] "))
        line.startsWith("[x] ") || line.startsWith("[X] ") -> NoteLine(checked = true, text = line.substring(4))
        else -> NoteLine(checked = null, text = line)
    }
}

/** Rewrites note line [index] to its opposite check state, leaving every other line untouched. */
private fun toggleNoteLine(text: String, index: Int): String {
    val lines = text.lines().toMutableList()
    if (index !in lines.indices) return text
    val line = lines[index]
    lines[index] = when {
        line.startsWith("[ ] ") -> "[x] " + line.removePrefix("[ ] ")
        line.startsWith("[x] ") || line.startsWith("[X] ") -> "[ ] " + line.substring(4)
        else -> line
    }
    return lines.joinToString("\n")
}
