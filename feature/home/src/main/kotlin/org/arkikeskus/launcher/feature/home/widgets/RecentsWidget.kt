package org.arkikeskus.launcher.feature.home.widgets

import org.arkikeskus.launcher.system.value
import org.arkikeskus.launcher.system.SystemBridge
import org.arkikeskus.launcher.ui.theme.LauncherFontFamily
import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.text.format.DateUtils
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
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
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.arkikeskus.launcher.data.AppRepository
import org.arkikeskus.launcher.data.AppUsageRepository
import org.arkikeskus.launcher.data.FolarkRecents
import org.arkikeskus.launcher.data.OpenTask
import org.arkikeskus.launcher.data.OpenTasks
import org.arkikeskus.launcher.data.SettingsRepository
import org.arkikeskus.launcher.data.root.RootShell
import org.arkikeskus.launcher.data.root.TaskPictures
import org.arkikeskus.launcher.feature.home.R
import org.arkikeskus.launcher.model.AppItem
import org.arkikeskus.launcher.model.ScreenType
import org.arkikeskus.launcher.model.WidgetSettings
import org.arkikeskus.launcher.ui.component.AppIcon
import javax.inject.Inject

/** A recent app entry with its live task state and optional window snapshot picture. */
data class RecentTaskItem(
    val app: AppItem,
    val taskId: Int = -1,
    val userId: Int = 0,
    val isRunning: Boolean = false,
    val snapshot: Bitmap? = null,
    val lastUsed: Long = 0L,
)

private const val PREVIEW_STALE_MS = 20_000L

@HiltViewModel
class RecentsWidgetViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val appRepository: AppRepository,
    private val appUsageRepository: AppUsageRepository,
    private val settingsRepository: SettingsRepository,
) : ViewModel() {

    private val snapshotTakenAt = java.util.concurrent.ConcurrentHashMap<Int, Long>()

    val widgets: StateFlow<WidgetSettings> = settingsRepository.settings(ScreenType.OUTER)
        .map { it.widgets }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), WidgetSettings())

    /** Android's task-list changes, only while the widget is collected (on screen and started). */
    private val taskChanges = SystemBridge.taskChanges

    val recentTasks: StateFlow<List<RecentTaskItem>> = combine(
        appRepository.apps,
        appUsageRepository.usage,
        settingsRepository.hiddenApps,
        TaskPictures.version,
        taskChanges,
    ) { apps, usage, hidden, _, _ ->
        val ownPackage = context.packageName
        val appMap = apps.associateBy { it.key }
        val packageMap = apps.associateBy { it.packageName }

        // 1. Query open / running tasks from Android task dump
        val openTasks: List<OpenTask> = SystemBridge.openTasks(context).value.orEmpty()
        val runningPackages = openTasks.map { it.packageName }.toSet()
        val openTaskByPackage = openTasks.associateBy { it.packageName }

        // 2. Build ordered list of recent items: open tasks first, then usage history
        val seenKeys = mutableSetOf<String>()
        val result = mutableListOf<RecentTaskItem>()

        // Add currently running open tasks (newest first)
        for (task in openTasks) {
            val app = packageMap[task.packageName] ?: continue
            if (app.key in hidden || app.packageName == ownPackage || app.key in seenKeys) continue
            seenKeys += app.key
            val lastUsed = usage[app.key]?.lastUsed ?: System.currentTimeMillis()
            val cachedSnapshot = if (task.taskId > 0) TaskPictures.get(task.taskId) else null
            result.add(
                RecentTaskItem(
                    app = app,
                    taskId = task.taskId,
                    userId = task.userId,
                    isRunning = true,
                    snapshot = cachedSnapshot,
                    lastUsed = lastUsed,
                )
            )
        }

        // Fill remaining slots with recently used apps from usage repository
        val now = System.currentTimeMillis()
        val remainingUsageApps = apps.asSequence()
            .filter { it.key !in hidden && it.packageName != ownPackage && it.key !in seenKeys }
            .mapNotNull { app -> usage[app.key]?.let { app to it.lastUsed } }
            .sortedByDescending { it.second }
            .take(12)
            .toList()

        for ((app, lastUsed) in remainingUsageApps) {
            result.add(
                RecentTaskItem(
                    app = app,
                    taskId = -1,
                    userId = 0,
                    isRunning = false,
                    snapshot = null,
                    lastUsed = lastUsed,
                )
            )
        }

        // Trigger snapshot fetching for open tasks needing previews
        maybeFetchSnapshots(openTasks)

        result
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val runningCount: StateFlow<Int> = recentTasks.map { list -> list.count { it.isRunning } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), 0)

    /** Reads pictures of open apps that have none (or an old one) into [TaskPictures]; the list
     *  above updates through its version. */
    private fun maybeFetchSnapshots(openTasks: List<OpenTask>) {
        val now = SystemClock.elapsedRealtime()
        // Closed apps: forget when they were asked for, so this never grows without end.
        val open = openTasks.mapTo(HashSet()) { it.taskId }
        snapshotTakenAt.keys.retainAll(open)
        val wanted = openTasks
            .filter { it.taskId > 0 && it.userId >= 0 }
            .filter { now - (snapshotTakenAt[it.taskId] ?: 0L) > PREVIEW_STALE_MS }
            .associate { it.taskId to it.userId }

        if (wanted.isEmpty()) return
        wanted.keys.forEach { snapshotTakenAt[it] = now }

        viewModelScope.launch(Dispatchers.IO) {
            // In this process first (no root needed), then Android's saved pictures with root.
            val direct = TaskPictures.loadInProcess(context, wanted.keys)
            val rest = wanted.filterKeys { it !in direct }
            if (rest.isNotEmpty() && RootShell.lastKnown == true) TaskPictures.loadSaved(context, rest)
        }
    }

    fun launch(item: RecentTaskItem) {
        appRepository.launch(item.app)
    }

    fun openOverview() {
        FolarkRecents.open(context)
    }
}

/**
 * Builtin Recent Apps Widget for Folark launcher.
 * Displays 3D angled window snapshot cards of running apps (or compact rail / bento depending on space).
 */
@Composable
internal fun RecentsWidget(
    modifier: Modifier = Modifier,
    viewModel: RecentsWidgetViewModel = hiltViewModel(),
) {
    val widgets by viewModel.widgets.collectAsStateWithLifecycle()
    val tasks by viewModel.recentTasks.collectAsStateWithLifecycle()
    val runningCount by viewModel.runningCount.collectAsStateWithLifecycle()

    FolarkWidgetSurface(theme = widgets.appsTheme, modifier = modifier) { ink ->
        BoxWithConstraints(
            modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            when {
                tasks.isEmpty() -> {
                    Text(
                        text = stringResource(R.string.recents_widget_empty),
                        color = ink.copy(alpha = 0.65f),
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center,
                    )
                }
                maxHeight < 82.dp -> {
                    // 4×1 Compact Quick Rail Mode
                    RecentsRailLayout(
                        items = tasks.take(5),
                        onLaunch = viewModel::launch,
                        onOverview = viewModel::openOverview,
                        ink = ink,
                    )
                }
                maxWidth < 210.dp -> {
                    // 2×2 Bento Mode
                    RecentsBentoLayout(
                        items = tasks.take(4),
                        onLaunch = viewModel::launch,
                        onOverview = viewModel::openOverview,
                        ink = ink,
                    )
                }
                else -> {
                    // 4×2 Live 3D Angled Cards Mode
                    RecentsCardsLayout(
                        items = tasks.take(3),
                        runningCount = runningCount,
                        onLaunch = viewModel::launch,
                        onOverview = viewModel::openOverview,
                        ink = ink,
                    )
                }
            }
        }
    }
}

/** 4×2 Live Cards: Prominent 3D angled running window snapshot cards. */
@Composable
private fun RecentsCardsLayout(
    items: List<RecentTaskItem>,
    runningCount: Int,
    onLaunch: (RecentTaskItem) -> Unit,
    onOverview: () -> Unit,
    ink: Color,
) {
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        // Telemetry Header
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                // Pulsing green running indicator dot
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .background(RunningGreen, CircleShape),
                )
                Text(
                    text = stringResource(R.string.recents_widget_name).uppercase(),
                    color = ink,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = LauncherFontFamily.Monospace,
                    letterSpacing = 1.sp,
                )
                if (runningCount > 0) {
                    Text(
                        text = "• $runningCount ${stringResource(R.string.recents_widget_running).uppercase()}",
                        color = RunningGreen,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = LauncherFontFamily.Monospace,
                    )
                }
            }

            // Quick Recents Overview Trigger (⊞)
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(ink.copy(alpha = 0.12f))
                    .clickable(onClick = onOverview),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "⊞",
                    color = ink,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        // Row of 3D Angled Snapshot Cards
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items.forEach { item ->
                AngledSnapshotCard(
                    item = item,
                    onClick = { onLaunch(item) },
                    ink = ink,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                )
            }
        }
    }
}

/** One 3D angled snapshot card with running window picture and corner disc badge. */
@Composable
private fun AngledSnapshotCard(
    item: RecentTaskItem,
    onClick: () -> Unit,
    ink: Color,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()

    // Smooth spring back to 0° when tapped
    val rotationY by animateFloatAsState(
        targetValue = if (isPressed) 0f else -8f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessLow),
        label = "cardYaw",
    )
    val rotationX by animateFloatAsState(
        targetValue = if (isPressed) 0f else 2.5f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessLow),
        label = "cardPitch",
    )

    val cardShape = RoundedCornerShape(16.dp)

    Box(
        modifier = modifier
            .graphicsLayer {
                this.rotationY = rotationY
                this.rotationX = rotationX
                this.cameraDistance = 16f * density
                this.shadowElevation = 14.dp.toPx()
            }
            .clip(cardShape)
            .background(Color(0xFF141820).copy(alpha = 0.92f))
            .border(1.dp, ink.copy(alpha = if (isPressed) 0.5f else 0.16f), cardShape)
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Upper: App Window Snapshot Picture (Taskbar Parity)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(0.68f)
                    .clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
                    .background(Color(0xFF0F1218)),
            ) {
                if (item.snapshot != null) {
                    Image(
                        bitmap = remember(item.snapshot) { item.snapshot.asImageBitmap() },
                        contentDescription = item.app.label,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    // Stylized placeholder window canvas when snapshot is pending
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    listOf(
                                        Color(0xFF242C38),
                                        Color(0xFF151922),
                                    )
                                )
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        AppIcon(
                            appItem = item.app,
                            labelColor = ink,
                            showLabel = false,
                            iconSize = 34.dp,
                        )
                    }
                }

                // Window Border Tint
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .border(
                            1.dp,
                            Color(0x2BFFFFFF),
                            RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
                        )
                )

                // Corner App Icon Badge Disc (Taskbar PreviewTileDrawable parity)
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .offset(x = (-4).dp, y = (-4).dp)
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(Color(0xCC000000))
                        .border(1.dp, Color(0x33FFFFFF), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    AppIcon(
                        appItem = item.app,
                        labelColor = Color.White,
                        showLabel = false,
                        iconSize = 13.dp,
                    )
                }
            }

            // Lower: App Label & Recency Info
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(0.32f)
                    .background(Color(0x80000000))
                    .padding(horizontal = 6.dp, vertical = 3.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = item.app.label,
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (item.isRunning) {
                        Box(
                            modifier = Modifier
                                .size(5.dp)
                                .background(RunningGreen, CircleShape),
                        )
                    }
                }
                Text(
                    text = if (item.isRunning) stringResource(R.string.recents_widget_running) else formatRecency(item.lastUsed),
                    color = if (item.isRunning) RunningGreen else Color(0x99FFFFFF),
                    fontSize = 8.sp,
                    fontFamily = LauncherFontFamily.Monospace,
                    maxLines = 1,
                )
            }
        }
    }
}

/** 4×1 Compact Quick Rail layout. */
@Composable
private fun RecentsRailLayout(
    items: List<RecentTaskItem>,
    onLaunch: (RecentTaskItem) -> Unit,
    onOverview: () -> Unit,
    ink: Color,
) {
    Row(
        modifier = Modifier.fillMaxSize().padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Left badge pill
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(end = 6.dp),
        ) {
            Box(
                modifier = Modifier.size(6.dp).background(RunningGreen, CircleShape)
            )
            Text(
                text = "RECENTS",
                color = RunningGreen,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = LauncherFontFamily.Monospace,
            )
        }

        // Mini Angled Snapshot Tiles (1.3x aspect ratio)
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items.forEach { item ->
                Box(
                    modifier = Modifier
                        .graphicsLayer {
                            rotationY = -10f
                            cameraDistance = 14f * density
                        }
                        .size(width = 44.dp, height = 34.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF141820))
                        .border(1.dp, ink.copy(alpha = 0.2f), RoundedCornerShape(8.dp))
                        .clickable { onLaunch(item) },
                ) {
                    if (item.snapshot != null) {
                        Image(
                            bitmap = remember(item.snapshot) { item.snapshot.asImageBitmap() },
                            contentDescription = item.app.label,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            AppIcon(appItem = item.app, labelColor = ink, showLabel = false, iconSize = 20.dp)
                        }
                    }

                    // Mini corner disc badge
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .offset(x = (-2).dp, y = (-2).dp)
                            .size(14.dp)
                            .clip(CircleShape)
                            .background(Color(0xCC000000))
                            .border(1.dp, Color(0x33FFFFFF), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        AppIcon(appItem = item.app, labelColor = Color.White, showLabel = false, iconSize = 9.dp)
                    }

                    // Running dot
                    if (item.isRunning) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .offset(x = 3.dp, y = 3.dp)
                                .size(4.dp)
                                .background(RunningGreen, CircleShape)
                        )
                    }
                }
            }
        }

        // Overview button
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(ink.copy(alpha = 0.12f))
                .clickable(onClick = onOverview),
            contentAlignment = Alignment.Center,
        ) {
            Text(text = "⊞", color = ink, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        }
    }
}

/** 2×2 Bento Grid layout. */
@Composable
private fun RecentsBentoLayout(
    items: List<RecentTaskItem>,
    onLaunch: (RecentTaskItem) -> Unit,
    onOverview: () -> Unit,
    ink: Color,
) {
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "RECENTS",
                color = RunningGreen,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = LauncherFontFamily.Monospace,
            )
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(ink.copy(alpha = 0.1f))
                    .clickable(onClick = onOverview),
                contentAlignment = Alignment.Center,
            ) {
                Text(text = "⊞", color = ink, fontSize = 10.sp)
            }
        }

        Spacer(modifier = Modifier.height(2.dp))

        // 2×2 Grid of snapshot tiles
        val rows = items.chunked(2)
        rows.forEach { rowItems ->
            Row(
                modifier = Modifier.fillMaxWidth().weight(1f),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                rowItems.forEach { item ->
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF141820))
                            .border(1.dp, ink.copy(alpha = 0.18f), RoundedCornerShape(12.dp))
                            .clickable { onLaunch(item) },
                    ) {
                        if (item.snapshot != null) {
                            Image(
                                bitmap = remember(item.snapshot) { item.snapshot.asImageBitmap() },
                                contentDescription = item.app.label,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center,
                            ) {
                                AppIcon(appItem = item.app, labelColor = ink, showLabel = false, iconSize = 22.dp)
                            }
                        }

                        // App title at bottom
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .background(Color(0x99000000))
                                .padding(horizontal = 4.dp, vertical = 1.dp),
                        ) {
                            Text(
                                text = item.app.label,
                                color = Color.White,
                                fontSize = 8.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
        }
    }
}

private fun formatRecency(timestamp: Long): String {
    if (timestamp <= 0L) return "Recent"
    val diff = System.currentTimeMillis() - timestamp
    return when {
        diff < 60_000L -> "Just now"
        diff < 3600_000L -> "${diff / 60_000L}m ago"
        diff < 86400_000L -> "${diff / 3600_000L}h ago"
        else -> DateUtils.getRelativeTimeSpanString(timestamp).toString()
    }
}

/** The "running now" green of the widget's dots and labels. */
private val RunningGreen = Color(0xFF00E599)
