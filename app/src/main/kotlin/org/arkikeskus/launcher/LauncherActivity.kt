package org.arkikeskus.launcher

import org.arkikeskus.launcher.system.SystemBridge
import org.arkikeskus.launcher.ui.unlockReveal
import org.arkikeskus.launcher.xposed.SystemUnlock
import android.appwidget.AppWidgetHost
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import org.arkikeskus.launcher.device.RazrFoldProfile
import androidx.lifecycle.repeatOnLifecycle
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.MutableSharedFlow
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.arkikeskus.launcher.data.SettingsRepository
import org.arkikeskus.launcher.data.di.ApplicationScope
import org.arkikeskus.launcher.data.ClipboardHistoryRepository
import org.arkikeskus.launcher.data.backup.BackupRepository
import org.arkikeskus.launcher.designsystem.theme.LauncherTheme
import org.arkikeskus.launcher.ui.theme.LauncherFontFamily
import org.arkikeskus.launcher.feature.home.widgets.APPWIDGET_HOST_ID
import org.arkikeskus.launcher.feature.home.widgets.LocalAppWidgetHost
import org.arkikeskus.launcher.feature.home.widgets.LocalOrphanWidgetConfigResult
import org.arkikeskus.launcher.feature.home.widgets.LocalWidgetConfigLauncher
import org.arkikeskus.launcher.feature.home.taskbar.LockAccessibilityService
import org.arkikeskus.launcher.launcher.system.FoldStateMonitor
import org.arkikeskus.launcher.model.BatterySaverMode
import org.arkikeskus.launcher.model.FoldAction
import org.arkikeskus.launcher.model.FoldState
import org.arkikeskus.launcher.model.FoldTransition
import org.arkikeskus.launcher.model.LauncherSettings
import org.arkikeskus.launcher.model.ScreenType
import org.arkikeskus.launcher.model.UnlockStyle
import org.arkikeskus.launcher.ui.LauncherShell
import org.arkikeskus.launcher.ui.HingeAngleSource
import org.arkikeskus.launcher.ui.followHinge
import org.arkikeskus.launcher.ui.component.liveHingeEffect
import org.arkikeskus.launcher.ui.component.liveHingeTimedMs
import org.arkikeskus.launcher.ui.LauncherShellViewModel
import org.arkikeskus.launcher.ui.LocalPopupTheme
import org.arkikeskus.launcher.ui.component.BadgeStyle
import org.arkikeskus.launcher.ui.component.rememberSystemPowerSave
import org.arkikeskus.launcher.ui.component.rememberBatteryLow
import org.arkikeskus.launcher.ui.component.rememberDeviceHot
import org.arkikeskus.launcher.ui.component.LocalBatterySaver
import org.arkikeskus.launcher.ui.component.LocalBadgeStyle
import org.arkikeskus.launcher.ui.component.LocalAppLaunchZoom
import org.arkikeskus.launcher.ui.component.LocalAquamorphicTouch
import org.arkikeskus.launcher.ui.component.LocalCustomIcons
import org.arkikeskus.launcher.ui.component.LocalFoldState
import org.arkikeskus.launcher.ui.component.LocalIconEpochs
import org.arkikeskus.launcher.ui.component.LocalScreenType
import javax.inject.Inject
import org.arkikeskus.launcher.model.catching

@AndroidEntryPoint
class LauncherActivity : ComponentActivity() {

    /** Emits on every HOME intent (onNewIntent). The payload is Launcher3's "alreadyOnHome": true
     *  when HOME was pressed while the launcher was already the foreground app (→ snap the workspace
     *  back to the first page), false when the user is coming home from another app (→ keep the page
     *  they launched from; popups/drawer still get dismissed by the collectors). */
    private val homeSignals = MutableSharedFlow<Boolean>(extraBufferCapacity = 1)

    /** True between onResume and onStop. Device-verified (Pixel 8a, Android 17): the lifecycle STATE
     *  cannot tell the two HOME cases apart — the system STARTs the launcher during the app-close
     *  transition before delivering the intent, so it reads STARTED both ways. This flag can, because
     *  onResume is guaranteed to run only after onNewIntent, while a foreground HOME press only runs
     *  onPause (the flag stays true until onStop). */
    private var wasForeground = false

    /** Configuration changes (a fold/unfold moves the window to another display): the fold state
     *  is worked out again on each (see FoldStateMonitor.foldStateFlow). */
    private val configChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    @Inject lateinit var foldStateMonitor: FoldStateMonitor
    @Inject lateinit var settingsRepository: SettingsRepository
    @Inject lateinit var backupRepository: BackupRepository
    @Inject lateinit var clipboardHistory: ClipboardHistoryRepository
    @Inject @field:ApplicationScope lateinit var appScope: kotlinx.coroutines.CoroutineScope

    /** The restore count this screen was built with; a restore made in Settings reloads it. */
    private var seenRestore = 0

    // Use the Activity context (not applicationContext) for the host — Launcher3 does the same; a
    // collection widget's RemoteViewsAdapter and the host's listener callbacks register against this.
    private val appWidgetHost by lazy { AppWidgetHost(this, APPWIDGET_HOST_ID) }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        seenRestore = backupRepository.restoreGeneration.value
        enableEdgeToEdge()
        requestHighRefreshRate()
        // One fold-state flow for the activity's lifetime. Building it inside setContent created a
        // new shared flow (and a new coroutine in lifecycleScope) on every recomposition.
        val foldStates = foldStateMonitor.foldStateFlow(this, lifecycleScope, recheck = configChanges)
        registerLockReceiver()
        // The lock screen's exit, reported by SystemUI (Vector module), and the switch for using it.
        lifecycleScope.launch { SystemUnlock.exits.collect { onSystemUnlock(it) } }
        // The screen and its camera hole, re-read on every fold, unfold and rotation while home is
        // visible; RazrFoldProfile logs a hole that disagrees with the razr fold's profile.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { RazrFoldProfile.watch(this@LauncherActivity).collect {} }
        }
        lifecycleScope.launch {
            // One key, not the whole profile: this collector lives as long as the activity.
            settingsRepository.unlockSystemHook.collect { unlockSync = it }
        }
        setContent {
            val foldState by foldStates.collectAsStateWithLifecycle()
            val screenType = foldState.screenType
            // Both profiles are collected for the whole activity. A fold switches between them in
            // one frame, and the display being switched TO has to have its profile already: the
            // transition effects used to read it with .first(), a store read inside the animation.
            val outerSettingsFlow = remember { settingsRepository.settings(ScreenType.OUTER) }
            val innerSettingsFlow = remember { settingsRepository.settings(ScreenType.INNER) }
            val outerSettings by outerSettingsFlow.collectAsStateWithLifecycle(initialValue = LauncherSettings())
            val innerSettings by innerSettingsFlow.collectAsStateWithLifecycle(initialValue = LauncherSettings())
            val settings = if (screenType == ScreenType.INNER) innerSettings else outerSettings
            fun settingsFor(type: ScreenType): LauncherSettings =
                if (type == ScreenType.INNER) innerSettings else outerSettings
            // Folark's battery saver: on, off, or together with the system's own.
            val systemPowerSave = rememberSystemPowerSave()
            val batteryLow = rememberBatteryLow(LauncherSettings.BATTERY_SAVER_LOW_PERCENT)
            val deviceHot = rememberDeviceHot()
            val batterySaver = when (settings.motion.batterySaverMode) {
                BatterySaverMode.ON -> true
                BatterySaverMode.OFF -> false
                // "With system": the system's own saver, or (on its own) a low or hot battery.
                else -> systemPowerSave ||
                    (settings.motion.batterySaverLowBattery && batteryLow) ||
                    (settings.motion.batterySaverWhenHot && deviceHot)
            }
            SideEffect {
                if (batterySaverActive != batterySaver) {
                    batterySaverActive = batterySaver
                    // Ask again: the cap on the refresh rate just changed.
                    requestedRefreshRate = 0f
                    applyRefreshRate(idle = true)
                }
            }

            // Live hinge (Inner display ▸ Fold transition): the hinge sensor is read only while
            // home is started and that transition is chosen for the inner display. Started, not
            // resumed: unfolding switches displays (home pauses on the way), and the effect has to
            // follow the hinge from the first degrees. Battery saver: the plain timed transition
            // plays instead and the sensor stays off.
            val liveHinge = innerSettings.fold.transitionStyle == FoldTransition.LIVE_HINGE && hinge.available && !batterySaver
            LifecycleStartEffect(liveHinge) {
                if (liveHinge) hinge.start()
                onStopOrDispose { hinge.stop() }
            }

            var previousFoldState by remember { mutableStateOf(foldState) }
            // Plays the fold transition of the display that was just switched TO.
            val foldTransition = remember { Animatable(1f) }
            // The unlock styles' own progress (UnlockReveal), and the style that is playing.
            val unlockReveal = remember { Animatable(1f) }
            var unlockStyle by remember { mutableStateOf(UnlockStyle.DISPLAY) }
            LaunchedEffect(foldState) {
                val previous = previousFoldState
                previousFoldState = foldState
                if (previous.screenType == foldState.screenType) return@LaunchedEffect
                // The profile of the display just switched to (both are collected above).
                val target = settingsFor(foldState.screenType)
                if (foldState.screenType == ScreenType.INNER) {
                    when (target.fold.unfoldAction) {
                        FoldAction.SEARCH, FoldAction.DRAWER ->
                            shellCommands.tryEmit(target.fold.unfoldAction)
                        else -> Unit
                    }
                } else {
                    when (target.fold.foldAction) {
                        // "Already on home" semantics: close the drawer and snap to the home page.
                        FoldAction.PAGE_0 -> homeSignals.tryEmit(true)
                        FoldAction.LOCK -> catching { SystemBridge.lock() }
                        else -> Unit
                    }
                }
            }

            // Keyed on the display, not the posture: a flat -> half-opened change must not cancel
            // a running transition and strand the launcher half transparent. A second display
            // switch restarts the effect, which again ends fully visible.
            val skipFirstTransition = remember { booleanArrayOf(true) }
            LaunchedEffect(screenType) {
                if (skipFirstTransition[0]) {
                    skipFirstTransition[0] = false
                    return@LaunchedEffect
                }
                foldTransition.snapTo(0f)
                // The display just switched to: its transition and how fast it plays.
                val target = settings
                val speed = target.fold.transitionSpeed
                if (screenType == ScreenType.INNER && liveHinge) {
                    // Follows the hinge while it moves, never faster than the display's speed, then
                    // plays what is left at that speed (fully open, or resting half open).
                    val effectMs = liveHingeTimedMs(speed)
                    followHinge(
                        hinge,
                        foldTransition,
                        innerSettings.fold.liveHingeEndAngle.toFloat(),
                        innerSettings.fold.liveHingeSmoothingMs,
                        maxPerMs = 1f / effectMs,
                    )
                    val restMs = ((1f - foldTransition.value) * effectMs).toInt().coerceAtLeast(MIN_FINISH_MS)
                    foldTransition.animateTo(1f, tween(durationMillis = restMs, easing = LinearOutSlowInEasing))
                } else if (screenType == ScreenType.OUTER && target.fold.transitionStyle == FoldTransition.LIVE_HINGE) {
                    // Closed: the outer display plays its hinge effect on a timer (the hinge has stopped).
                    foldTransition.animateTo(1f, tween(liveHingeTimedMs(speed), easing = FastOutSlowInEasing))
                } else {
                    val ms = (CLASSIC_TRANSITION_MS / speed.coerceAtLeast(0.1f)).toInt().coerceIn(120, 4_200)
                    foldTransition.animateTo(1f, tween(durationMillis = ms, easing = FastOutSlowInEasing))
                }
            }

            // Unlocking straight to home plays the display's transition too (Settings ▸ each
            // display ▸ Also when unlocking): hidden while the phone is locked, revealed with the
            // effect at the display's speed once it is unlocked.
            val currentScreen by rememberUpdatedState(screenType)
            LaunchedEffect(Unit) {
                unlockSignals.collect { signal ->
                    val target = settingsFor(currentScreen)
                    val style = target.fold.transitionStyle
                    // An unlock style of its own (Zoom, Bloom...) instead of the display's transition.
                    val ownStyle = target.motion.unlockStyle.takeIf { it != UnlockStyle.DISPLAY }
                    if (!target.motion.unlockTransition || signal == UNLOCK_SHOW) {
                        foldTransition.snapTo(1f)
                        unlockReveal.snapTo(1f)
                        return@collect
                    }
                    if (signal == UNLOCK_HIDE) {
                        if (ownStyle != null) {
                            unlockStyle = ownStyle
                            foldTransition.snapTo(1f)
                            unlockReveal.snapTo(0f)
                        } else {
                            unlockReveal.snapTo(1f)
                            foldTransition.snapTo(0f)
                        }
                        return@collect
                    }
                    val speed = target.fold.transitionSpeed
                    if (ownStyle != null) {
                        unlockStyle = ownStyle
                        foldTransition.snapTo(1f)
                        unlockReveal.snapTo(0f)
                        val ms = (UNLOCK_STYLE_MS / speed.coerceAtLeast(0.1f)).toInt().coerceIn(160, 2_400)
                        unlockReveal.animateTo(1f, tween(durationMillis = ms, easing = FastOutSlowInEasing))
                        return@collect
                    }
                    unlockReveal.snapTo(1f)
                    foldTransition.snapTo(0f)
                    if (style == FoldTransition.LIVE_HINGE) {
                        // The hinge isn't moving: the live effect plays on a timer, as on the outer screen.
                        foldTransition.animateTo(1f, tween(liveHingeTimedMs(speed), easing = FastOutSlowInEasing))
                    } else {
                        val ms = (CLASSIC_TRANSITION_MS / speed.coerceAtLeast(0.1f)).toInt().coerceIn(120, 4_200)
                        foldTransition.animateTo(1f, tween(durationMillis = ms, easing = FastOutSlowInEasing))
                    }
                }
            }

            LaunchedEffect(settings.home.allowLandscape) {
                requestedOrientation = if (settings.home.allowLandscape) {
                    ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                } else {
                    ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                }
            }

            LauncherTheme(
                amoledDark = settings.appearance.amoledDark,
                fontFamily = LauncherFontFamily.resolveOrNull(settings.appearance.fontFamily),
                headingFontFamily = LauncherFontFamily.resolveOrNull(settings.appearance.headingFont),
                boldText = settings.appearance.fontBold,
                fontScale = settings.appearance.fontSizeScale,
            ) {
                val shellViewModel = hiltViewModel<LauncherShellViewModel>()
                val iconEpochs by shellViewModel.iconEpochs.collectAsStateWithLifecycle()
                val customIcons by shellViewModel.customIcons.collectAsStateWithLifecycle()
                val iconShapes by shellViewModel.iconShapes.collectAsStateWithLifecycle()
                CompositionLocalProvider(
                    LocalAppWidgetHost provides appWidgetHost,
                    LocalWidgetConfigLauncher provides ::startWidgetConfig,
                    LocalOrphanWidgetConfigResult provides orphanConfigResult,
                    LocalIconEpochs provides iconEpochs,
                    LocalCustomIcons provides customIcons,
                    org.arkikeskus.launcher.ui.component.LocalIconShapes provides iconShapes,
                    LocalPopupTheme provides settings.appearance.popupTheme,
                    org.arkikeskus.launcher.ui.component.LocalGlassLevel provides settings.appearance.liquidGlassLevel,
                    LocalBadgeStyle provides BadgeStyle(settings.dots.shape, settings.dots.color, settings.dots.position),
                    LocalBatterySaver provides batterySaver,
                    LocalScreenType provides foldState.screenType,
                    LocalFoldState provides foldState,
                    LocalAquamorphicTouch provides settings.motion.aquamorphicTouchEnabled,
                    LocalAppLaunchZoom provides settings.motion.appLaunchZoomEnabled,
                ) {
                    val transitionStyle = settings.fold.transitionStyle
                    val liveBook = liveHinge && screenType == ScreenType.INNER &&
                        transitionStyle == FoldTransition.LIVE_HINGE
                    // The outer display's hinge effect, on a timer after closing (no sensor needed).
                    val outerEffect = screenType == ScreenType.OUTER &&
                        transitionStyle == FoldTransition.LIVE_HINGE
                    LauncherShell(
                        homeSignals = homeSignals,
                        shellCommands = shellCommands,
                        onOpenSettings = { startActivity(Intent(this@LauncherActivity, SettingsActivity::class.java)) },
                        modifier = Modifier.then(
                            if (liveBook) {
                                Modifier.liveHingeEffect(
                                    progress = { foldTransition.value },
                                    style = innerSettings.fold.liveHingeStyle,
                                    blurDp = innerSettings.fold.liveHingeBlurDp.toFloat(),
                                    frost = innerSettings.fold.liveHingeFrost,
                                )
                            } else if (outerEffect) {
                                Modifier.liveHingeEffect(
                                    progress = { foldTransition.value },
                                    style = innerSettings.fold.liveHingeOuterStyle,
                                    blurDp = innerSettings.fold.liveHingeBlurDp.toFloat(),
                                    frost = innerSettings.fold.liveHingeFrost,
                                )
                            } else {
                                Modifier
                            },
                        ).graphicsLayer {
                            val t = foldTransition.value
                            if (t >= 1f || liveBook || outerEffect) return@graphicsLayer
                            alpha = t
                            when (transitionStyle) {
                                FoldTransition.CROSSFADE -> Unit
                                FoldTransition.SLIDE -> translationX = (1f - t) * size.width * 0.12f
                                FoldTransition.SCALE -> {
                                    scaleX = 0.88f + 0.12f * t
                                    scaleY = 0.88f + 0.12f * t
                                }
                                FoldTransition.AQUAMORPHIC_RIPPLE -> {
                                    scaleX = 1.08f - 0.08f * t
                                    scaleY = 1.08f - 0.08f * t
                                }
                                // Live hinge folding shut (or without a sensor): the timed book sweep.
                                FoldTransition.BOOK_UNFOLD_SWEEP, FoldTransition.LIVE_HINGE -> {
                                    cameraDistance = 16f * density
                                    transformOrigin = TransformOrigin(0f, 0.5f)
                                    rotationY = (1f - t) * -18f
                                }
                                else -> {
                                    scaleX = 0.95f + 0.05f * t
                                    scaleY = 0.95f + 0.05f * t
                                }
                            }
                        }.unlockReveal(unlockStyle) { unlockReveal.value },
                    )
                }
            }
        }
    }

    /** The classic transitions' length at speed 1 (ms), and the shortest finish of a live one. */
    private val CLASSIC_TRANSITION_MS = 420f

    /** The unlock styles' length at speed 1 (ms). */
    private val UNLOCK_STYLE_MS = 520f
    private val MIN_FINISH_MS = 60

    /** The hinge angle, for the live-hinge fold transition (read only while it is chosen). */
    private val hinge by lazy { HingeAngleSource(this) }

    /** One-shot commands for the shell (currently: open the drawer after an unfold). */
    private val shellCommands = MutableSharedFlow<FoldAction>(extraBufferCapacity = 1)

    private val refreshHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val dropToIdleRefreshRate = Runnable { applyRefreshRate(idle = true) }

    /** The rate last asked of the window; 0 = nothing asked yet (or the display changed). */
    private var requestedRefreshRate = 0f

    /** Android's top refresh rate setting, read each time home comes back; unknown = no cap. */
    private var peakRefreshCap = Float.POSITIVE_INFINITY

    /** Mirrors [LocalBatterySaver] for the refresh-rate code, which runs outside composition. */
    private var batterySaverActive = false

    /**
     * Asks the window for the panel's fastest refresh rate — or, when [idle], for the slowest one
     * that is still at least 60 Hz, so a home screen nobody is touching does not keep the panel at
     * its top rate. Read from the display in use each time rather than hard-coded: the cover and
     * the inner display of a foldable usually top out at different rates.
     */
    private fun applyRefreshRate(idle: Boolean) {
        catching {
            // Android 16+ panels with adaptive refresh rate (LTPO, as on the Razr Fold) pick the rate
            // per frame themselves, going far below 60 Hz on a still screen and boosting on touch.
            // A window-level ask would pin them at 60 Hz or more, so there Folark asks nothing.
            if (hasAdaptiveRefreshRate()) {
                if (requestedRefreshRate != NO_PREFERENCE) {
                    requestedRefreshRate = NO_PREFERENCE
                    window.attributes = window.attributes.apply { preferredRefreshRate = 0f }
                }
                return
            }
            val all = display?.supportedModes?.map { it.refreshRate }?.distinct().orEmpty()
            // Never above Android's own top rate (Settings ▸ Smooth display): such an ask is ignored
            // at best, and each change of ask is a window relayout.
            val rates = all.filter { it <= peakRefreshCap + 1f }.ifEmpty { all }
            val top = rates.maxOrNull() ?: return
            // Battery saver: never above the idle rate, even while a finger is down.
            val fastest = if (batterySaverActive) rates.filter { it <= IDLE_REFRESH_RATE + 1f }.maxOrNull() ?: top else top
            val target = if (idle) rates.filter { it >= IDLE_REFRESH_RATE - 1f }.minOrNull() ?: fastest else fastest
            if (target == requestedRefreshRate) return
            requestedRefreshRate = target
            window.attributes = window.attributes.apply { preferredRefreshRate = target }
        }
    }

    /**
     * Whether the display in use has Android 16's adaptive refresh rate (`Display.hasArrSupport()`,
     * API 36). Looked up by name so the build doesn't depend on the exact SDK stub.
     */
    private fun hasAdaptiveRefreshRate(): Boolean {
        val d = display ?: return false
        return catching { d.javaClass.getMethod("hasArrSupport").invoke(d) as? Boolean }.getOrNull() == true
    }

    /** Full rate now (a touch, a fold, coming home), back to the idle rate after a quiet moment. */
    private fun requestHighRefreshRate() {
        refreshHandler.removeCallbacks(dropToIdleRefreshRate)
        applyRefreshRate(idle = false)
        refreshHandler.postDelayed(dropToIdleRefreshRate, REFRESH_IDLE_AFTER_MS)
    }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        when (ev.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                // Stay fast for as long as a finger is down; the countdown starts on release.
                refreshHandler.removeCallbacks(dropToIdleRefreshRate)
                applyRefreshRate(idle = false)
            }
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                if (ev.actionMasked == android.view.MotionEvent.ACTION_UP) {
                    // Before the tap reaches the icon: an app opened by it grows out of this spot.
                    org.arkikeskus.launcher.data.LaunchOrigin.touch(
                        window.decorView,
                        ev.rawX,
                        ev.rawY,
                        (LAUNCH_ORIGIN_DP * resources.displayMetrics.density).toInt(),
                    )
                }
                refreshHandler.removeCallbacks(dropToIdleRefreshRate)
                refreshHandler.postDelayed(dropToIdleRefreshRate, REFRESH_IDLE_AFTER_MS)
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        // A fold/unfold arrives here (the activity is not recreated) and moves the window to a
        // display with other modes: forget what was asked of the old one and ask again.
        requestedRefreshRate = 0f
        requestHighRefreshRate()
        configChanges.tryEmit(Unit)
    }

    /** Pending callback for the in-flight widget configuration activity (see [startWidgetConfig]). */
    private var pendingConfigCallback: ((Boolean) -> Unit)? = null

    /** A config result that arrived with NO live callback: the process was killed while the widget's
     *  configuration activity was in front and the system redelivered the result to a fresh instance.
     *  The home screen consumes it against its process-death-surviving pending-bind state. */
    private val orphanConfigResult = MutableStateFlow<Boolean?>(null)

    /**
     * Launches [appWidgetId]'s configuration activity through the system so the framework marks the
     * widget configured (a raw ACTION_APPWIDGET_CONFIGURE Intent does not). The result arrives in
     * [onActivityResult]. Used by the home screen's add-widget flow via [LocalWidgetConfigLauncher].
     */
    private fun startWidgetConfig(appWidgetId: Int, onResult: (Boolean) -> Unit) {
        pendingConfigCallback = onResult
        val launched = catching {
            appWidgetHost.startAppWidgetConfigureActivityForResult(this, appWidgetId, 0, WIDGET_CONFIG_REQUEST, null)
        }.isSuccess
        if (!launched) {
            pendingConfigCallback = null
            onResult(false)
        }
    }

    @Deprecated("Required for AppWidgetHost.startAppWidgetConfigureActivityForResult (legacy result API)")
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == WIDGET_CONFIG_REQUEST) {
            val ok = resultCode == RESULT_OK
            val cb = pendingConfigCallback
            pendingConfigCallback = null
            if (cb != null) cb(ok) else orphanConfigResult.value = ok
        }
    }

    override fun onStart() {
        super.onStart()
        // A launcher is the device HOME — a host hiccup must never crash it.
        catching { appWidgetHost.startListening() }
        // "Display over other apps" may have been given or taken meanwhile: the taskbar's host follows.
        catching { org.arkikeskus.launcher.feature.home.taskbar.TaskbarHost.refresh(this) }
        LockAccessibilityService.setHomeVisible(true)
        keepAccessibilityServiceOn()
        // Back from Settings after a restore: rebuild the home screen from the restored layout.
        val restore = backupRepository.restoreGeneration.value
        if (restore != seenRestore) {
            seenRestore = restore
            recreate()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) revealAfterLock()
        // Android lets only the focused app read the clipboard: home just came into view, so pick
        // up what was copied meanwhile (only while a clipboard widget is on home).
        if (hasFocus) clipboardHistory.capture()
    }

    override fun onResume() {
        super.onResume()
        wasForeground = true
        // A corrupted settings store was reset to defaults (DataModule): say so once, so the
        // launcher never just looks mysteriously empty.
        val resetNotice = org.arkikeskus.launcher.data.di.SettingsResetNotice
        if (resetNotice.reset && !resetNotice.shown) {
            resetNotice.shown = true
            catching {
                android.widget.Toast.makeText(
                    this, org.arkikeskus.launcher.R.string.settings_reset_notice, android.widget.Toast.LENGTH_LONG,
                ).show()
            }
        }
        // Settings ▸ Root ▸ keep: give back a grant Android took away (cheap unless one is missing).
        SystemBridge.restoreGrants(this, appScope)
        val cap = org.arkikeskus.launcher.data.SystemControls.peakRefreshRate(this)
            ?.takeIf { it > 0f && it.isFinite() } ?: Float.POSITIVE_INFINITY
        if (cap != peakRefreshCap) {
            peakRefreshCap = cap
            requestedRefreshRate = 0f
        }
        // Coming home plays an animation without any touch on the launcher.
        requestHighRefreshRate()
    }

    override fun onStop() {
        super.onStop()
        catching { appWidgetHost.stopListening() }
        LockAccessibilityService.setHomeVisible(false)
        wasForeground = false
        refreshHandler.removeCallbacks(dropToIdleRefreshRate)
        // Once a day, when automatic backups are on (Settings ▸ Backup & restore).
        backupRepository.autoBackupSoon()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // The Vector module (system launcher) asks for Folark's search on a gesture-handle long press.
        if (intent.getStringExtra(EXTRA_ACTION) == ACTION_OPEN_SEARCH) {
            shellCommands.tryEmit(FoldAction.SEARCH)
            return
        }
        // Not hasWindowFocus() like Launcher3 — our Compose popups are separate windows and would
        // steal focus from the activity. See [wasForeground] for why not lifecycle.currentState.
        homeSignals.tryEmit(wasForeground)
    }

    // ---------------------------------------------------------------- unlock transition

    /** Hide / play / show signals for the unlock transition (see setContent). */
    private val unlockSignals = MutableSharedFlow<Int>(extraBufferCapacity = 4)

    /** Home was hidden when the screen went off and waits to be revealed. */
    private var hiddenForLock = false
    private var screenOnAt = 0L

    /** Home was in front when the screen went off (so an unlock reveals it). */
    private var frontAtLock = false

    /** Settings ▸ Also when unlocking ▸ Sync with the lock screen (kept up to date in onCreate). */
    @Volatile private var unlockSync = true

    /** USER_PRESENT while SystemUI is expected to report the exit: the old timing, if it doesn't. */
    private val unlockFallback = Runnable { revealAfterLock() }

    private val lockReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: Intent?) {
            when (intent?.action) {
                // Locked: home is hidden behind the lock screen, ready to be revealed.
                Intent.ACTION_SCREEN_OFF -> {
                    frontAtLock = hasWindowFocus()
                    hiddenForLock = true
                    unlockSignals.tryEmit(UNLOCK_HIDE)
                }
                Intent.ACTION_SCREEN_ON -> screenOnAt = android.os.SystemClock.elapsedRealtime()
                Intent.ACTION_USER_PRESENT -> if (hasWindowFocus()) {
                    if (unlockSync && SystemUnlock.live) {
                        // SystemUI reports the lock screen's exit itself (onSystemUnlock); this is
                        // only the safety net in case that report never comes.
                        window.decorView.removeCallbacks(unlockFallback)
                        window.decorView.postDelayed(unlockFallback, UNLOCK_FALLBACK_MS)
                    } else {
                        revealAfterLock()
                    }
                }
            }
        }
    }

    /**
     * Home in front with the phone unlocked after the screen was off: play the transition when this
     * follows the unlock, or just show home when the phone was unlocked into another app earlier.
     */
    private fun revealAfterLock() {
        if (!hiddenForLock) return
        val keyguard = getSystemService(android.app.KeyguardManager::class.java)
        if (keyguard?.isKeyguardLocked == true) return
        hiddenForLock = false
        val sinceScreenOn = android.os.SystemClock.elapsedRealtime() - screenOnAt
        unlockSignals.tryEmit(if (sinceScreenOn < UNLOCK_WINDOW_MS) UNLOCK_PLAY else UNLOCK_SHOW)
    }

    /**
     * The lock screen started to leave (told by SystemUI through Folark's Vector module): play the
     * reveal now when it is uncovering Folark, or just show home when it is uncovering another app.
     * No timing guess: SystemUI knows.
     */
    private fun onSystemUnlock(exit: SystemUnlock.Exit) {
        if (!unlockSync || !hiddenForLock) return
        window.decorView.removeCallbacks(unlockFallback)
        hiddenForLock = false
        val revealsHome = exit.topPackage?.let { it == packageName } ?: frontAtLock
        unlockSignals.tryEmit(if (revealsHome) UNLOCK_PLAY else UNLOCK_SHOW)
    }

    private fun registerLockReceiver() {
        val filter = android.content.IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        catching { registerReceiver(lockReceiver, filter, RECEIVER_NOT_EXPORTED) }
    }

    override fun onDestroy() {
        catching { unregisterReceiver(lockReceiver) }
        window.decorView.removeCallbacks(unlockFallback)
        super.onDestroy()
    }

    /** If Android switched Folark's accessibility service off, turn it back on (System controls). */
    private fun keepAccessibilityServiceOn() {
        val service = android.content.ComponentName(this, LockAccessibilityService::class.java)
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            org.arkikeskus.launcher.data.SystemControls.keepServiceOn(applicationContext, service)
        }
    }

    private companion object {
        const val EXTRA_ACTION = "org.arkikeskus.launcher.extra.ACTION"
        const val ACTION_OPEN_SEARCH = "open_search"
        const val UNLOCK_HIDE = 0
        const val UNLOCK_PLAY = 1
        const val UNLOCK_SHOW = 2

        /** Unlocked this soon after the screen came on: the unlock just happened, so it plays.
         *  (Only used without the SystemUI report, see [onSystemUnlock].) */
        const val UNLOCK_WINDOW_MS = 20_000L

        /** How long to wait for SystemUI's report after USER_PRESENT before using the old timing. */
        const val UNLOCK_FALLBACK_MS = 700L

        /** Request code for the system-routed widget configuration activity. */
        const val WIDGET_CONFIG_REQUEST = 0x4357

        /** The rate an untouched home screen settles at, and how long after the last touch. */
        const val IDLE_REFRESH_RATE = 60f
        /** [requestedRefreshRate] when the window asks nothing (adaptive-refresh displays). */
        const val NO_PREFERENCE = -1f
        const val REFRESH_IDLE_AFTER_MS = 3_000L

        /** The size of the spot an app grows out of: about an icon. */
        const val LAUNCH_ORIGIN_DP = 56
    }
}
