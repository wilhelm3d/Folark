package org.arkikeskus.launcher.recents

import android.graphics.Color
import android.os.Bundle
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableSharedFlow
import org.arkikeskus.launcher.launcher.system.FoldStateMonitor
import org.arkikeskus.launcher.designsystem.theme.LauncherTheme
import org.arkikeskus.launcher.model.FoldState
import org.arkikeskus.launcher.model.LauncherSettings
import org.arkikeskus.launcher.model.ScreenType
import org.arkikeskus.launcher.ui.theme.LauncherFontFamily
import org.arkikeskus.launcher.model.catching

/**
 * Folark's own Recents (Settings ▸ Recents), over the wallpaper: what is open, with split view for
 * up to three apps side by side plus a pop-up, and with root the apps' screenshots and closing one.
 * Opened from the taskbar's Recents button or a home gesture.
 */
@AndroidEntryPoint
class RecentsActivity : ComponentActivity() {

    private val viewModel: RecentsViewModel by viewModels()

    /** The fold state of the display this Recents window is on: decides cover vs main behaviour
     *  (aero edge placement, per-screen recents columns) — not the window's width. */
    @Inject lateinit var foldStateMonitor: FoldStateMonitor

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A gentle swell as Recents comes up (not again when only recreated, a fold or rotation).
        if (savedInstanceState == null) {
            org.arkikeskus.launcher.data.Haptics.play(this, org.arkikeskus.launcher.data.Haptics.Event.RECENTS)
        }
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        // Recents handles fold and resize itself (manifest configChanges): each change re-reads the fold state.
        val foldStates = foldStateMonitor.foldStateFlow(this, lifecycleScope, recheck = configChanges)
        setContent {
            val settings by viewModel.settings.collectAsStateWithLifecycle()
            val state by viewModel.state.collectAsStateWithLifecycle()
            val thumbnails by viewModel.thumbnails.collectAsStateWithLifecycle()
            val memory by viewModel.memory.collectAsStateWithLifecycle()
            val mutedApps by viewModel.mutedApps.collectAsStateWithLifecycle()
            val customIcons by viewModel.customIcons.collectAsStateWithLifecycle()
            val windowing by viewModel.windowing.collectAsStateWithLifecycle()
            // Window actions in the card menu (picture-in-picture, a pane as a window, an app twice).
            // Text from a card (its pictures, read on the phone), while that screen is open.
            var reading by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<List<androidx.compose.ui.graphics.ImageBitmap>?>(null) }
            val more = androidx.compose.runtime.remember(windowing) {
                RecentsMore(
                    windowing = windowing,
                    onPip = { card -> viewModel.pictureInPicture(card); leave() },
                    onPaneWindow = { card, i -> viewModel.paneAsWindow(card, i); leave() },
                    onTwice = { card -> viewModel.openTwice(card); leave() },
                    onText = { card -> reading = card.tasks.mapNotNull { thumbnails[it.taskId] }.ifEmpty { null } },
                )
            }
            // Cover vs main: the fold state of the display this window is on (not its width —
            // a folded main panel can be narrower than 600 dp and still be the big screen).
            val foldState = foldStates.collectAsStateWithLifecycle().value
            val onCover = foldState.screenType == ScreenType.OUTER
            // Liquid Glass: Android blurs whatever is behind Recents (home, or the app).
            val blurPx = if (settings.recents.glass) (settings.recents.glassBlur * resources.displayMetrics.density).toInt() else 0
            LaunchedEffect(blurPx) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) catching { window.setBackgroundBlurRadius(blurPx) }
            }
            LauncherTheme(
                darkTheme = true,
                amoledDark = settings.appearance.amoledDark,
                fontFamily = LauncherFontFamily.resolveOrNull(settings.appearance.fontFamily),
                headingFontFamily = LauncherFontFamily.resolveOrNull(settings.appearance.headingFont),
                boldText = settings.appearance.fontBold,
                fontScale = settings.appearance.fontSizeScale,
            ) {
                // Card icons as on home: themed, from the icon pack, in the icon shape.
                androidx.compose.runtime.CompositionLocalProvider(
                    org.arkikeskus.launcher.ui.component.LocalThemedIcons provides settings.icons.useThemedIcons,
                    org.arkikeskus.launcher.ui.component.LocalIconPack provides settings.icons.iconPack,
                    org.arkikeskus.launcher.ui.component.LocalIconShape provides settings.icons.shape,
                    org.arkikeskus.launcher.ui.component.LocalCustomIcons provides customIcons,
                ) {
                RecentsScreen(
                    state = state,
                    thumbnails = thumbnails,
                    memory = memory,
                    settings = settings,
                    onCover = onCover,
                    onOpen = { card -> viewModel.open(card); leave() },
                    onClose = viewModel::close,
                    onCloseAll = { viewModel.closeAll(); leave() },
                    onPopUp = { card -> viewModel.popUp(card); leave() },
                    onUnsplit = { card -> viewModel.unsplit(card); viewModel.open(card); leave() },
                    onOpenTogether = { cards ->
                        viewModel.openTogether(cards, settings.recents.thirdInSplit, settings.launch.threeAppSplit)
                        leave()
                    },
                    // "Split 3 apps" from a card's menu: the third always joins the split.
                    onOpenThree = { cards -> viewModel.openTogether(cards, thirdInSplit = true, threeApp = settings.launch.threeAppSplit); leave() },
                    onPeek = { main, peek ->
                        viewModel.openAttached(main, peek, settings.recents.attachedSide, settings.recents.attachedPeek, windowManager.maximumWindowMetrics.bounds)
                        leave()
                    },
                    onPeekThree = { cards ->
                        viewModel.openPeekThree(cards) { main, peek ->
                            viewModel.openAttached(main, peek, settings.recents.attachedSide, settings.recents.attachedPeek, windowManager.maximumWindowMetrics.bounds)
                        }
                        leave()
                    },
                    onPeekSplit = { card -> viewModel.peekSplit(card, settings.recents.attachedSide, windowManager.maximumWindowMetrics.bounds, settings.recents.attachedPeek); leave() },
                    onCombine = { dragged, target, how ->
                        if (how == COMBINE_THIRD) {
                            viewModel.addThird(target, dragged)
                        } else if (how.startsWith(COMBINE_REPLACE)) {
                            viewModel.replacePane(target, how.substringAfter(':', "").toIntOrNull() ?: 0, dragged)
                        } else if (how == COMBINE_ATTACHED) {
                            viewModel.openAttached(dragged, target, settings.recents.attachedSide, settings.recents.attachedPeek, windowManager.maximumWindowMetrics.bounds)
                        } else {
                            viewModel.openTogether(listOf(target, dragged), settings.recents.thirdInSplit, settings.launch.threeAppSplit)
                        }
                        leave()
                    },
                    onAppInfo = { card -> viewModel.appInfo(card); leave() },
                    onTogglePin = viewModel::togglePin,
                    onPlaceAtEdge = { card, edge -> viewModel.placeAtEdge(card, edge); leave() },
                    isMuted = { card -> card.tasks.any { it.packageName in mutedApps } },
                    onToggleMute = { card -> viewModel.toggleMute(card) },
                    onNativeSplit = { card -> viewModel.nativeSplitSelect(card); leave() },
                    onNativeThird = { card -> viewModel.nativeThreeAppSelect(card); leave() },
                    onSavePair = { card ->
                        val saved = viewModel.saveAsPair(card)
                        if (!isFinishing) android.widget.Toast.makeText(
                            applicationContext,
                            if (saved) org.arkikeskus.launcher.R.string.recents_pair_saved else org.arkikeskus.launcher.R.string.recents_pair_not_saved,
                            android.widget.Toast.LENGTH_SHORT,
                        ).show()
                    },
                    onAddToHome = { card ->
                        val inner = resources.configuration.smallestScreenWidthDp >= 600
                        val added = viewModel.addToHome(card, if (inner) org.arkikeskus.launcher.model.ScreenType.INNER else org.arkikeskus.launcher.model.ScreenType.OUTER)
                        if (!isFinishing) android.widget.Toast.makeText(
                            applicationContext,
                            if (added) org.arkikeskus.launcher.R.string.recents_home_added else org.arkikeskus.launcher.R.string.recents_pair_not_saved,
                            android.widget.Toast.LENGTH_SHORT,
                        ).show()
                    },
                    onPinSplit = { card -> viewModel.pinSplitToTaskbar(card) },
                    more = more,
                    onDismiss = ::leave,
                )
                reading?.let { pictures ->
                    CardTextDialog(pictures, onDismiss = { reading = null }, onOpened = { reading = null; leave() })
                }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refresh()
    }

    /** Opened again while open: a Recents button or key pressed a second time closes it. */
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        val toggle = intent.getBooleanExtra(org.arkikeskus.launcher.xposed.RecentsHook.EXTRA_TOGGLE, false)
        if (toggle && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) leave()
    }

    /**
     * Recents is a passing screen: leaving it ends it, so it never waits in the background. Not again
     * when [leave] already did (a second finish() only made Android log a duplicate request).
     */
    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations && !isFinishing) finish()
    }

    /** A fold/unfold moves this window to another display: the fold state is worked out again. */
    private val configChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        configChanges.tryEmit(Unit)
    }

    private fun leave() {
        finish()
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, android.R.anim.fade_out)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, android.R.anim.fade_out)
        }
    }
}
