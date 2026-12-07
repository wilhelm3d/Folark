package org.arkikeskus.launcher.feature.home.widgets

import org.arkikeskus.launcher.feature.home.R
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Process
import android.view.View
import android.widget.FrameLayout
import android.widget.RemoteViews
import androidx.core.view.drawToBitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.arkikeskus.launcher.data.local.HomeItemEntity
import org.arkikeskus.launcher.model.LauncherSettings
import org.arkikeskus.launcher.model.ScreenType
import org.arkikeskus.launcher.ui.component.LocalScreenType
import org.arkikeskus.launcher.ui.drawer.rememberDrawerColors
import org.arkikeskus.launcher.model.catching
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

internal data class WidgetGroup(
    val packageName: String,
    val label: String,
    val appIcon: Bitmap? = null,
    val widgets: List<WidgetOption>,
)

internal data class WidgetOption(
    val choice: WidgetChoice,
    val label: String,
    val appIcon: Bitmap? = null,
)

internal data class WidgetPreviewData(val remote: RemoteViews? = null, val bitmap: Bitmap? = null)

/**
 * Searchable widget gallery. On the INNER SCREEN, renders a macOS Sonoma / iPadOS style 2-pane gallery
 * panel that automatically inherits the inner app drawer's size, positioning, theme colors, glass blur,
 * and animations. On the OUTER SCREEN, renders a compact 1-pane picker suited for narrow outer screens.
 */
@Composable
internal fun WidgetPickerScreen(
    dragController: WidgetDragController,
    columns: Int,
    rows: Int,
    screenType: ScreenType = LocalScreenType.current,
    settings: LauncherSettings = LauncherSettings(),
    onPick: (WidgetChoice, Int, Int) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = onDismiss)
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    var failed by remember { mutableStateOf(false) }

    val groups by produceState<List<WidgetGroup>?>(null, context) {
        value = withContext(Dispatchers.IO) {
            catching {
                val pm = context.packageManager
                AppWidgetManager.getInstance(context).installedProviders
                    .filter { it.widgetCategory and AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN != 0 }
                    .groupBy { it.provider.packageName }
                    .map { (pkg, providers) ->
                        val label = catching {
                            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
                        }.getOrDefault(pkg)
                        val icon = catching {
                            pm.getApplicationIcon(pkg).toBitmap(96, 96)
                        }.getOrNull()
                        WidgetGroup(
                            pkg,
                            label,
                            icon,
                            providers.map { provider ->
                                val widgetIcon = catching { provider.loadIcon(context, 0)?.toBitmap(96, 96) }.getOrNull() ?: icon
                                WidgetOption(
                                    WidgetChoice.App(provider),
                                    catching { provider.loadLabel(pm) }.getOrDefault(label),
                                    widgetIcon,
                                )
                            }.sortedBy { it.label.lowercase() },
                        )
                    }.sortedBy { it.label.lowercase() }
            }.getOrElse { failed = true; emptyList() }
        }
    }

    val builtinTitle = stringResource(R.string.widget_builtin_section)
    val builtins = listOf(
        WidgetOption(WidgetChoice.Builtin(HomeItemEntity.BUILTIN_SMARTSPACE), stringResource(R.string.smartspace_widget_name)),
        WidgetOption(WidgetChoice.Builtin(HomeItemEntity.BUILTIN_BATTERY), stringResource(R.string.battery_widget_name)),
        WidgetOption(WidgetChoice.Builtin(HomeItemEntity.BUILTIN_NOTIFICATIONS), stringResource(R.string.notifications_widget_name)),
        WidgetOption(WidgetChoice.Builtin(HomeItemEntity.BUILTIN_NOTIFICATION_WIDGET), stringResource(R.string.samsung_notification_widget_name)),
        WidgetOption(WidgetChoice.Builtin(HomeItemEntity.BUILTIN_INTERACTIVE_NOTIFICATIONS), "Pro Interactive Notifications"),
        WidgetOption(WidgetChoice.Builtin(HomeItemEntity.BUILTIN_PEOPLE), stringResource(R.string.people_widget_name)),
        WidgetOption(WidgetChoice.Builtin(HomeItemEntity.BUILTIN_NOTHING_CLOCK), stringResource(R.string.nothing_clock_widget_name)),
        WidgetOption(WidgetChoice.Builtin(HomeItemEntity.BUILTIN_SAMSUNG_WEATHER), stringResource(R.string.samsung_weather_widget_name)),
        WidgetOption(WidgetChoice.Builtin(HomeItemEntity.BUILTIN_MEDIA), stringResource(R.string.media_widget_name)),
        WidgetOption(WidgetChoice.Builtin(HomeItemEntity.BUILTIN_TOP_APPS), stringResource(R.string.top_apps_widget_name)),
        WidgetOption(WidgetChoice.Builtin(HomeItemEntity.BUILTIN_STATS), stringResource(R.string.stats_widget_name)),
        WidgetOption(WidgetChoice.Builtin(HomeItemEntity.BUILTIN_NOTE), stringResource(R.string.note_widget_name)),
        WidgetOption(WidgetChoice.Builtin(HomeItemEntity.BUILTIN_CLIPBOARD), stringResource(R.string.clipboard_widget_name)),
        WidgetOption(WidgetChoice.Builtin(HomeItemEntity.BUILTIN_MIXER), stringResource(R.string.mixer_widget_name)),
        WidgetOption(WidgetChoice.Builtin(HomeItemEntity.BUILTIN_RECENTS), stringResource(R.string.recents_widget_name)),
        WidgetOption(WidgetChoice.Builtin(HomeItemEntity.BUILTIN_WEATHER_DAY), stringResource(R.string.weather_day_widget_name)),
        WidgetOption(WidgetChoice.Builtin(HomeItemEntity.BUILTIN_WEATHER_BIG), stringResource(R.string.weather_big_widget_name)),
    )

    val trimmedQuery = query.trim()
    val filteredBuiltins = if (trimmedQuery.isEmpty()) builtins else builtins.filter {
        it.label.contains(trimmedQuery, ignoreCase = true)
    }

    val filteredAppGroups = groups.orEmpty().mapNotNull { group ->
        val matchesGroup = group.label.contains(trimmedQuery, ignoreCase = true)
        val widgets = if (matchesGroup) group.widgets else group.widgets.filter {
            it.label.contains(trimmedQuery, ignoreCase = true)
        }
        group.copy(widgets = widgets).takeIf { widgets.isNotEmpty() }
    }

    // Resolve drawer colors from inner app drawer settings
    val drawerColors = rememberDrawerColors(
        theme = settings.drawer.themeTint,
        accentArgb = settings.drawer.accentColor,
        customArgb = settings.drawer.customColor,
        glass = settings.drawer.glassEnabled,
        panelOpacity = settings.drawer.panelOpacity,
    )

    val configuration = LocalConfiguration.current
    val isInnerScreen = screenType == ScreenType.INNER || configuration.screenWidthDp >= 600

    if (isInnerScreen) {
        InnerWidgetGalleryPanel(
            dragController = dragController,
            columns = columns,
            rows = rows,
            settings = settings,
            drawerColors = drawerColors,
            query = query,
            onQueryChange = { query = it },
            builtins = filteredBuiltins,
            appGroups = filteredAppGroups,
            builtinTitle = builtinTitle,
            loading = groups == null,
            failed = failed,
            onPick = onPick,
            onDismiss = onDismiss,
            modifier = modifier,
        )
    } else {
        OuterWidgetPickerPanel(
            dragController = dragController,
            columns = columns,
            rows = rows,
            drawerColors = drawerColors,
            query = query,
            onQueryChange = { query = it },
            builtins = filteredBuiltins,
            appGroups = filteredAppGroups,
            builtinTitle = builtinTitle,
            loading = groups == null,
            failed = failed,
            onPick = onPick,
            onDismiss = onDismiss,
            modifier = modifier,
        )
    }
}

/**
 * macOS Sonoma / iPadOS 2-Pane Widget Gallery for the Inner Display. Sized and styled automatically
 * using the inner app drawer's settings (`drawerWidthFraction`, `drawerHeightFraction`, `drawerAlignment`,
 * `drawerGlassEnabled`, `drawerPanelOpacity`, `drawerBackgroundBlur`, `drawerThemeTint`, `drawerAccentColor`).
 */
@Composable
internal fun WidgetPreview(
    choice: WidgetChoice, modifier: Modifier, widthDp: Float, heightDp: Float,
    onSnapshot: (() -> Bitmap?) -> Unit,
) {
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val provider = (choice as? WidgetChoice.App)?.provider
    val preview by produceState(WidgetPreviewData(), provider) {
        if (provider == null) return@produceState
        value = withContext(Dispatchers.IO) {
            val generated = if (Build.VERSION.SDK_INT >= 35) catching {
                AppWidgetManager.getInstance(context).getWidgetPreview(
                    provider.provider, provider.profile, AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN,
                )
            }.getOrNull() else null
            val remote = generated ?: if (Build.VERSION.SDK_INT >= 31 && provider.previewLayout != 0 &&
                provider.profile == Process.myUserHandle()
            ) catching { RemoteViews(provider.provider.packageName, provider.previewLayout) }.getOrNull() else null
            val bitmap = catching {
                val d = provider.loadPreviewImage(context, 0) ?: provider.loadIcon(context, 0)
                val w = d.intrinsicWidth.coerceAtLeast(1)
                val h = d.intrinsicHeight.coerceAtLeast(1)
                val scale = minOf(1f, 640f / maxOf(w, h))
                d.toBitmap((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
            }.getOrNull()
            WidgetPreviewData(remote, bitmap)
        }
    }
    var failedRemote by remember(provider, preview.remote) { mutableStateOf(false) }
    when {
        choice is WidgetChoice.Builtin -> {
            BuiltinWidgetPreview(choice.type, modifier)
            SideEffect { onSnapshot { null } }
        }
        preview.remote != null && !failedRemote -> AndroidView(
            factory = { c ->
                WidgetPreviewContainer(c).apply {
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                }
            },
            update = { view ->
                view.onRenderFailed = { failedRemote = true }
                val w = (widthDp * density).toInt().coerceAtLeast(1)
                val h = (heightDp * density).toInt().coerceAtLeast(1)
                // Read once: the preview of a previous choice can still be here for a frame.
                val remote = preview.remote
                val info = provider
                if (remote != null && info != null) view.render(remote, w, h)
                onSnapshot { view.capture() }
            },
            modifier = modifier,
        )
        preview.bitmap != null -> {
            val bitmap = preview.bitmap
            if (bitmap != null) {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = null,
                    modifier = modifier,
                )
            }
            SideEffect { onSnapshot { preview.bitmap } }
        }
        else -> {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = modifier,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        painter = painterResource(R.drawable.ic_widgets),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(32.dp),
                    )
                }
            }
            SideEffect { onSnapshot { null } }
        }
    }
}

/** Host view for foreign RemoteViews that catches measure/layout/draw exceptions to avoid crashing home. */
internal class WidgetPreviewContainer(context: Context) : FrameLayout(context) {
    var widgetWidth: Int = 0
    var widgetHeight: Int = 0
    var onRenderFailed: (() -> Unit)? = null

    fun render(remote: RemoteViews, widthPx: Int, heightPx: Int) {
        widgetWidth = widthPx
        widgetHeight = heightPx
        removeAllViews()
        try {
            val view = remote.apply(this.context, this)
            addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        } catch (_: Exception) {
            onRenderFailed?.invoke()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        try {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        } catch (_: Exception) {
            onRenderFailed?.invoke()
            setMeasuredDimension(0, 0)
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        try {
            super.onLayout(changed, left, top, right, bottom)
        } catch (_: Exception) {
            onRenderFailed?.invoke()
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        try {
            super.dispatchDraw(canvas)
        } catch (_: Exception) {
            onRenderFailed?.invoke()
        }
    }

    fun capture(): Bitmap? = catching {
        if (measuredWidth <= 0 || measuredHeight <= 0) null else drawToBitmap()
    }.getOrNull()
}

@Composable
private fun BuiltinWidgetPreview(type: String, modifier: Modifier) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier,
    ) {
        Box(modifier = Modifier.fillMaxSize().padding(8.dp), contentAlignment = Alignment.Center) {
            when (type) {
                HomeItemEntity.BUILTIN_NOTIFICATIONS -> NotificationsWidget(Modifier.fillMaxSize())
                HomeItemEntity.BUILTIN_NOTIFICATION_WIDGET -> SamsungNotificationWidget(Modifier.fillMaxSize())
                HomeItemEntity.BUILTIN_BATTERY -> BatteryWidget(Modifier.fillMaxSize())
                HomeItemEntity.BUILTIN_PEOPLE -> PeopleWidget(Modifier.fillMaxSize())
                HomeItemEntity.BUILTIN_NOTHING_CLOCK -> NothingClockWidget(Modifier.fillMaxSize())
                HomeItemEntity.BUILTIN_SAMSUNG_WEATHER -> SamsungWeatherWidget(Modifier.fillMaxSize())
                HomeItemEntity.BUILTIN_INTERACTIVE_NOTIFICATIONS -> InteractiveNotificationWidget(Modifier.fillMaxSize())
                HomeItemEntity.BUILTIN_MEDIA, HomeItemEntity.BUILTIN_TOP_APPS,
                HomeItemEntity.BUILTIN_STATS, HomeItemEntity.BUILTIN_NOTE, HomeItemEntity.BUILTIN_CLIPBOARD, HomeItemEntity.BUILTIN_MIXER,
                HomeItemEntity.BUILTIN_RECENTS,
                HomeItemEntity.BUILTIN_WEATHER_DAY, HomeItemEntity.BUILTIN_WEATHER_BIG -> BuiltinWidget(type, Modifier.fillMaxSize())
                else -> SmartspaceWidget(Modifier.fillMaxSize())
            }
        }
    }
}
