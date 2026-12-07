package org.arkikeskus.launcher.data

import org.arkikeskus.launcher.system.value
import org.arkikeskus.launcher.system.ok
import org.arkikeskus.launcher.system.SystemBridge
import android.os.UserHandle
import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.arkikeskus.launcher.data.di.ApplicationScope
import org.arkikeskus.launcher.model.AppItem
import org.arkikeskus.launcher.model.AppPair
import org.arkikeskus.launcher.model.ScreenType
import javax.inject.Inject
import javax.inject.Singleton
import org.arkikeskus.launcher.model.AppOpenAnimation
import org.arkikeskus.launcher.model.SizeChoice
import org.arkikeskus.launcher.model.catching

/**
 * What the launcher asks the app list for: the apps themselves, Private Space, and every way of
 * opening one (normally, as a scene/split, beside the current app, floating). An interface so
 * ViewModel tests can stand in a fake; bound to [AppRepositoryImpl] in `RepositoryModule`.
 */
interface AppRepository {
    /** Every app outside Private Space: what home, the drawer, search, widgets and the taskbar show. */
    val apps: Flow<List<AppItem>>

    /** Private Space apps (none while it is locked), for the drawer's Private section only. */
    val privateApps: Flow<List<AppItem>>

    /** See [LauncherAppsSource.privateSpace]. */
    val privateSpace: StateFlow<PrivateSpaceState?>

    /** See [LauncherAppsSource.packageEvents]. */
    val packageEvents: Flow<String>

    /** See [LauncherAppsSource.packageRemovals]. */
    val packageRemovals: Flow<Pair<String, Long>>

    /** See [LauncherAppsSource.packageAdditions] (none in fakes). */
    val packageAdditions: Flow<Pair<String, Long>> get() = kotlinx.coroutines.flow.emptyFlow()

    /** The saved app scenes (pairs), as settings keep them. */
    val appPairs: Flow<List<AppPair>>

    fun setPrivateSpaceLocked(locked: Boolean): Boolean

    fun privateSpaceInstallSender(): android.content.IntentSender?

    /** Opens a Private Space app; unlike [launch] it is not counted for "most used". */
    fun launchPrivate(appItem: AppItem): Result<Unit>

    /** Persists a custom label for [componentName] in DataStore. */
    fun setCustomAppLabel(componentName: String, label: String): kotlinx.coroutines.Job

    /** See [LauncherAppsSource.isAppInstalled] (fail-safe: unknown → true). */
    fun isAppInstalled(packageName: String, userSerial: Long): Boolean

    /** Invalidates icon/layout caches across the launcher. */
    fun invalidateCaches()

    /** See [LauncherAppsSource.launchClassName]. */
    fun launchClassName(packageName: String, user: UserHandle): String?

    /** Opens [appItem]; [haptic]: with the launch click (off where another haptic follows, a split). */
    fun launch(appItem: AppItem, haptic: Boolean = true): Result<Unit>

    fun saveAppPair(pair: AppPair): kotlinx.coroutines.Job

    fun deleteAppPair(id: String): kotlinx.coroutines.Job

    /** Opens the scene [pair] (first app, second beside it, third pane or floating — see impl). */
    fun launchAppPair(pair: AppPair): Result<Unit>

    /** Opens [first] and, once it is in front, [second] beside it as a split screen. */
    fun launchSplit(first: AppItem, second: AppItem): Result<Unit>

    /** Opens [appItem] as a split half beside whatever app is in front (the taskbar's drag-to-split). */
    fun launchBeside(appItem: AppItem): Result<Unit>

    /** Opens [appItem] in a floating window (see [LauncherAppsSource.launchFloating]). */
    fun launchFloating(appItem: AppItem): Result<Unit>
}

@Singleton
class AppRepositoryImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val source: LauncherAppsSource,
    private val settingsRepository: SettingsRepository,
    private val appUsageRepository: AppUsageRepository,
    @ApplicationScope private val scope: CoroutineScope,
) : AppRepository {
    /**
     * All launchable apps, sorted by (effective) label, updating on install/remove/change. Any
     * user-chosen custom label (see [SettingsRepository.customLabels]) is applied over the system
     * label so it shows everywhere apps are rendered, and re-sorted to stay alphabetical.
     *
     * Shared (Eagerly, replay 1): the upstream is a cold callbackFlow that registers a
     * LauncherApps.Callback and scans every profile's activities per collector — and this flow has
     * 3–4 permanent collectors (home, the two drawer combines, the notifications widget) plus a
     * `.first()` per search keystroke. Unshared, ONE package update on the device triggered 3–4
     * duplicate Binder scans and every search keystroke re-registered + re-scanned the world.
     * Eagerly (not WhileSubscribed) keeps the single callback registered for the process lifetime —
     * a HOME process — so package events (and their icon-epoch bumps) are never missed while
     * collectors are briefly detached.
     */
    private val allApps: Flow<List<AppItem>> = combine(source.appsFlow(), settingsRepository.customLabels.distinctUntilChanged()) { apps, labels ->
        if (labels.isEmpty()) {
            apps
        } else {
            apps
                .map { a ->
                    val custom = labels[a.key]
                        ?: labels[a.componentName.flattenToString()]
                        ?: labels[a.componentName.flattenToShortString()]
                        ?: labels["${a.packageName}/${a.className}"]
                    if (custom != null) a.copy(label = custom) else a
                }
                .sortedBy { it.label.lowercase() }
        }
    }.flowOn(Dispatchers.Default).shareIn(scope, SharingStarted.Eagerly, replay = 1)

    /** Every app outside Private Space: what home, the drawer, search, widgets and the taskbar show. */
    override val apps: Flow<List<AppItem>> = allApps
        .map { list -> if (list.none { it.privateProfile }) list else list.filterNot { it.privateProfile } }
        .shareIn(scope, SharingStarted.Eagerly, replay = 1)

    /** Private Space apps (none while it is locked), for the drawer's Private section only. */
    override val privateApps: Flow<List<AppItem>> = allApps.map { list -> list.filter { it.privateProfile } }

    /** See [LauncherAppsSource.privateSpace]. */
    override val privateSpace: StateFlow<PrivateSpaceState?> get() = source.privateSpace

    override fun setPrivateSpaceLocked(locked: Boolean): Boolean = source.setPrivateSpaceLocked(locked)

    override fun privateSpaceInstallSender() = source.privateSpaceInstallSender()

    /** Opens a Private Space app; unlike [launch] it is not counted for "most used". */
    override fun launchPrivate(appItem: AppItem): Result<Unit> = source.launch(appItem, cachedOpenAnimation, cachedAnimationSpeed)

    /** Persists a custom label for [componentName] in DataStore. */
    override fun setCustomAppLabel(componentName: String, label: String) = scope.launch {
        settingsRepository.setCustomAppLabel(componentName, label)
    }

    /** See [LauncherAppsSource.packageEvents]. */
    override val packageEvents: Flow<String> get() = source.packageEvents

    /** See [LauncherAppsSource.packageRemovals]. */
    override val packageRemovals: Flow<Pair<String, Long>> get() = source.packageRemovals

    override val packageAdditions: Flow<Pair<String, Long>> get() = source.packageAdditions

    /** See [LauncherAppsSource.isAppInstalled] (fail-safe: unknown → true). */
    override fun isAppInstalled(packageName: String, userSerial: Long): Boolean =
        source.isAppInstalled(packageName, userSerial)

    /** Invalidates icon/layout caches across the launcher. */
    override fun invalidateCaches() = source.invalidateCachesAndReload()

    /** Launches [appItem]; on success, records the launch for the "most used" ranking (fire-and-forget). */
    /** See [LauncherAppsSource.launchClassName]. */
    override fun launchClassName(packageName: String, user: UserHandle): String? = source.launchClassName(packageName, user)

    /** Opens [appItem]; [haptic]: with the launch click (off where another haptic follows, a split). */
    override fun launch(appItem: AppItem, haptic: Boolean): Result<Unit> {
        val result = source.launch(appItem, cachedOpenAnimation, cachedAnimationSpeed)
        if (result.isSuccess) {
            if (haptic) Haptics.play(context, Haptics.Event.LAUNCH)
            scope.launch { appUsageRepository.recordLaunch(appItem.key) }
            // Opened once: no longer marked new in the drawer (a store write only when it was).
            if (appItem.key in newAppKeys) scope.launch { settingsRepository.clearNewApp(appItem.key) }
        }
        return result
    }

    /** The apps marked new (settingsRepository.newApps), kept here so a launch can check cheaply. */
    @Volatile private var newAppKeys: Set<String> = emptySet()

    init {
        scope.launch { settingsRepository.newApps.collect { newAppKeys = it } }
    }

    override val appPairs: Flow<List<AppPair>> = settingsRepository.appPairs

    override fun saveAppPair(pair: AppPair) = scope.launch { settingsRepository.saveAppPair(pair) }

    override fun deleteAppPair(id: String) = scope.launch { settingsRepository.deleteAppPair(id) }

    /**
     * Opens the scene [pair]: the first app normally, the second beside it, in the scene's layout
     * (half and half, a third, two thirds, peek), and the third app as a third pane or floating.
     * On the cover screen a scene set to "first app only" just opens its first app.
     */
    override fun launchAppPair(pair: AppPair): Result<Unit> {
        val result = source.launchAppPair(pair)
        if (result.isSuccess && pair.coverMode == AppPair.COVER_FIRST && !Screens.innerShowing(context)) {
            scope.launch { appUsageRepository.recordLaunches(listOf(pair.app1Key)) }
            return result
        }
        if (result.isSuccess) {
            scope.launch {
                // An earlier split still staged (hidden behind Home) would take the second app in:
                // close it first. When the pair's first app was part of it (it just came back with
                // that split), it stays in front.
                if (SystemBridge.hasDump(context)) withContext(Dispatchers.IO) {
                    val read = SystemBridge.tasks(context).value
                    val keep = read?.splitStaged?.firstOrNull { it.isApp(pair.app1ComponentName.packageName) }?.id ?: -1
                    SystemBridge.exitSplit(context, keep, read = read).ok
                }
                // Every app that opened is counted, in one write at the end.
                val launched = mutableListOf(pair.app1Key)
                delay(SPLIT_SECOND_APP_DELAY_MS)
                val thirdInPane = pair.hasThirdApp && when (pair.thirdMode) {
                    AppPair.THIRD_PANE -> true
                    AppPair.THIRD_FLOAT -> false
                    else -> cachedThreeAppSplit
                }
                if (source.launchAppPairSecond(pair).isSuccess) {
                    launched += pair.app2Key
                    settleIntoSplit(pair.app2ComponentName.packageName)
                    // The scene's layout, for the first app wherever it landed (Vector module). Not
                    // with a third pane coming: three panes have their own layout.
                    val layout = pair.effectiveLayout
                    val twoSizes = pair.sizeList.takeIf { it.size == 1 }
                    if (twoSizes != null && !thirdInPane) {
                        // S11: the scene's own divider place (a free size, saved with it).
                        SystemBridge.snapFractions(context, twoSizes).ok
                    } else if (layout != AppPair.LAYOUT_EVEN && !thirdInPane) {
                        val first = if (SystemBridge.hasDump(context)) withContext(Dispatchers.IO) {
                            SystemBridge.tasks(context).value?.taskOf(pair.app1ComponentName.packageName)?.id
                        } else null
                        source.snapSplit(SplitThree.snapForLayout(layout), forTask = first ?: -1)
                    }
                }
                if (pair.hasThirdApp) {
                    // The third app joins the split as a third pane (Vector module in SystemUI), or
                    // else floats over the pair once the split has settled.
                    delay(SPLIT_THIRD_APP_DELAY_MS)
                    val inSplit = thirdInPane && source.launchAppPairThirdInSplit(pair)
                    // S11: a three-app scene at its saved sizes (a third each, peek, or as it was).
                    val threeSizes = pair.sizeList.takeIf { it.size == 2 }
                    if (inSplit && threeSizes != null) SystemBridge.snapFractions(context, threeSizes).ok
                    if (inSplit || source.launchAppPairThird(pair, floatingWindowSize()).isSuccess) {
                        launched += pair.app3Key
                    }
                }
                appUsageRepository.recordLaunches(launched)
            }
        }
        return result
    }

    /** Opens [first] and, once it is in front, [second] beside it as a split screen. */
    override fun launchSplit(first: AppItem, second: AppItem): Result<Unit> {
        val result = source.launch(first)
        if (result.isSuccess) {
            scope.launch {
                delay(SPLIT_SECOND_APP_DELAY_MS)
                if (source.launchAdjacent(second).isSuccess) {
                    appUsageRepository.recordLaunches(listOf(first.key, second.key))
                    settleIntoSplit(second.packageName)
                } else {
                    appUsageRepository.recordLaunch(first.key)
                }
            }
        }
        return result
    }

    /**
     * After an app was opened over the one in front, puts the two in split screen with Android's
     * own split-screen command. The plain "open next to the current app" request is ignored on many
     * phones when it doesn't come from the app in front; the command works from anywhere once the
     * one-time grant was given (see [org.arkikeskus.launcher.system.SystemBridge]). Without it, nothing happens here.
     */
    private suspend fun settleIntoSplit(packageName: String) {
        if (!source.canSplitByCommand()) return
        delay(SPLIT_SETTLE_DELAY_MS)
        withContext(Dispatchers.IO) { source.moveIntoSplit(packageName) }
    }

    /** Opens [appItem] as a split half beside whatever app is in front (the taskbar's drag-to-split). */
    override fun launchBeside(appItem: AppItem): Result<Unit> {
        val result = source.launchAdjacent(appItem)
        if (result.isSuccess) {
            scope.launch {
                appUsageRepository.recordLaunch(appItem.key)
                settleIntoSplit(appItem.packageName)
            }
        }
        return result
    }

    /** Opens [appItem] in a floating window (see [LauncherAppsSource.launchFloating]). */
    override fun launchFloating(appItem: AppItem): Result<Unit> {
        val result = source.launchFloating(appItem, cachedFloatingSize)
        if (result.isSuccess) scope.launch { appUsageRepository.recordLaunch(appItem.key) }
        return result
    }

    /** The floating-window size setting, kept current so a launch from a tap never waits on storage. */
    @Volatile
    private var cachedFloatingSize: SizeChoice = SizeChoice.MEDIUM

    /** The app-open animation and animation speed settings, kept current the same way. */
    @Volatile
    private var cachedOpenAnimation: AppOpenAnimation = AppOpenAnimation.ICON

    @Volatile
    private var cachedAnimationSpeed: Float = 1f

    private fun floatingWindowSize(): SizeChoice = cachedFloatingSize

    @Volatile
    private var cachedThreeAppSplit: Boolean = true

    init {
        scope.launch {
            // A failure handles one settings change, not the whole watch (it ended for good before).
            settingsRepository.settings(ScreenType.OUTER).collect {
                catching {
                    cachedFloatingSize = it.launch.floatingWindowSize
                    cachedThreeAppSplit = it.launch.threeAppSplit
                    cachedOpenAnimation = it.motion.appOpenAnimation
                    cachedAnimationSpeed = it.motion.animationSpeed
                    // "Theme all icons" changes how icons are drawn: re-render them when it flips.
                    if (source.forceThemedIcons != it.icons.forceThemedIcons ||
                        source.themedIconStyle != it.icons.themedIconStyle ||
                        source.shapeAllIcons != it.icons.shapeAllIcons
                    ) {
                        source.forceThemedIcons = it.icons.forceThemedIcons
                        source.themedIconStyle = it.icons.themedIconStyle
                        source.shapeAllIcons = it.icons.shapeAllIcons
                        source.invalidateCachesAndReload()
                    }
                }
            }
        }
    }

    private companion object {
        /** The first app must be the task in front before the "adjacent" launch can pair with it. */
        const val SPLIT_SECOND_APP_DELAY_MS = 300L

        /** How long an opened app gets to come to the front before it is moved into split screen. */
        const val SPLIT_SETTLE_DELAY_MS = 150L

        /** The split needs longer to settle before a floating window is put over it. */
        const val SPLIT_THIRD_APP_DELAY_MS = 800L
    }
}
