package org.arkikeskus.launcher.feature.home.taskbar

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import org.arkikeskus.launcher.feature.home.taskbar.AppTaskbar.Companion.AUTO_COLLAPSE_MS
import org.arkikeskus.launcher.feature.home.taskbar.AppTaskbar.Companion.MAX_PINNED
import org.arkikeskus.launcher.feature.home.taskbar.AppTaskbar.Companion.MODE_BAR
import org.arkikeskus.launcher.feature.home.taskbar.AppTaskbar.Companion.MODE_BAR_FIXED
import org.arkikeskus.launcher.feature.home.taskbar.AppTaskbar.Companion.homeVisible
import org.arkikeskus.launcher.model.ScreenType
import org.arkikeskus.launcher.model.TaskbarRecentsButton
import org.arkikeskus.launcher.model.TaskbarSource
import org.arkikeskus.launcher.model.catching
import org.arkikeskus.launcher.ui.component.DEFAULT_NUDGE_COLOR

// Starting and stopping the bar: the Hilt entry point, the settings → TaskbarSetup flow, the screen
// receiver and the collectors for keyboard/notification/split changes. Split out of AppTaskbar.kt;
// extension functions on [AppTaskbar].

fun AppTaskbar.start() {
    val entry = catching {
        EntryPointAccessors.fromApplication(context.applicationContext, AppTaskbarEntryPoint::class.java)
    }.getOrNull() ?: return
    val settingsRepository = entry.settingsRepository()
    settingsRepo = settingsRepository
    org.arkikeskus.launcher.data.ShadeDock.onShade = { open, footer, gap -> onShade(open, footer, gap) }
    // A drop from the drawer or home onto the bar pins the app (while the bar stays on home).
    org.arkikeskus.launcher.ui.TaskbarDropTarget.onPin = { app -> pin(app) }
    // Recents: while a card is dragged the bar comes up as a drop target, then goes again.
    org.arkikeskus.launcher.ui.TaskbarDropTarget.onDragging = { dragging ->
        handler.post {
            if (dragging) {
                if (shownMode != MODE_BAR && shownMode != MODE_BAR_FIXED) {
                    expanded = true
                    handler.removeCallbacks(collapse)
                    refresh(rebuild = true)
                }
            } else if (expanded && !homeVisible) {
                handler.removeCallbacks(collapse)
                handler.postDelayed(collapse, AUTO_COLLAPSE_MS / 2)
            }
        }
    }
    val appRepository = entry.appRepository()
    repository = appRepository
    split = entry.splitCoordinator()
    // "Undo split" for a few seconds after a split forms (any way: the taskbar, Recents, the picker).
    scope.launch { split?.undoOffer?.collect { offer -> if (offer != null) showUndo() else hideUndo() } }
    // "Open with …" for a few seconds after an app you often pair is opened (off by default).
    scope.launch { split?.suggestion?.collect { offer -> if (offer != null) showSuggestion(offer) else hideSuggestion() } }
    source = entry.launcherAppsSource()
    catching {
        context.registerReceiver(
            screenReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            },
        )
    }
    scope.launch {
        combine(
            settingsRepository.settings(ScreenType.INNER),
            settingsRepository.dockFavorites(ScreenType.INNER),
            appRepository.apps,
            combine(settingsRepository.customIcons, settingsRepository.iconShapes) { c, sh -> c to sh },
            entry.appUsageRepository().usage,
        ) { s, favorites, all, (custom, shapes), usage ->
            val byKey = all.associateBy { it.key }
            allApps = all
            TaskbarSetup(
                // Android's taskbar chosen instead (Settings ▸ Taskbar): Folark's stays away.
                enabled = s.taskbar.enabled && s.taskbar.source == TaskbarSource.FOLARK,
                pinned = (s.taskbar.pinnedApps ?: favorites).mapNotNull { byKey[it] }.take(MAX_PINNED),
                recentCount = s.taskbar.recentCount,
                iconSizeDp = s.taskbar.iconSize,
                spacingDp = s.taskbar.iconSpacing,
                bottomDp = s.taskbar.bottomOffset,
                clearInset = s.taskbar.clearSystemInset,
                theme = s.taskbar.theme,
                opacity = s.taskbar.opacity,
                glassBlur = s.taskbar.glassBlur,
                handles = s.taskbar.handles,
                handleHint = s.taskbar.handleHint,
                handleStyle = s.taskbar.taskbarHandleStyle,
                hideButton = s.taskbar.hideButton,
                pinsLocked = s.taskbar.pinsLocked,
                swipeDownHide = s.taskbar.swipeDownHide,
                openPreviews = s.taskbar.openPreviews,
                taskbarAnim = s.taskbar.taskbarAnim,
                launchGlow = s.taskbar.launchGlow,
                onHome = s.taskbar.onHome,
                keepOpen = s.taskbar.keepOpen,
                themedIcons = s.icons.useThemedIcons,
                iconPack = s.icons.iconPack,
                customIcons = custom,
                iconShapes = shapes,
                iconShape = s.icons.shape,
                shapeAllIcons = s.icons.shapeAllIcons,
                // Apps opened through Folark, newest first: the recent apps without Usage access.
                launchHistory = usage.entries.sortedByDescending { it.value.lastUsed }.map { it.key }.take(24),
                mediaEnabled = s.taskbar.mediaEnabled,
                mediaShowPaused = s.taskbar.mediaShowPaused,
                mediaPosition = s.taskbar.mediaPosition,
                dividerStyle = s.taskbar.dividerStyle,
                dividerLock = s.recents.dividerLock,
                mediaTap = s.taskbar.mediaTap,
                mediaControls = s.taskbar.mediaControls,
                mediaShape = s.taskbar.mediaShape,
                mediaBadge = s.taskbar.mediaBadge,
                systemDrag = s.taskbar.systemDrag,
                edgeSnap = s.taskbar.edgeSnap,
                zones = s.recents.dropZones,
                // Folark Recents switched off: the button opens Android's again.
                recentsButton = s.taskbar.recentsButton.let {
                    if (it == TaskbarRecentsButton.FOLARK && !s.recents.enabled) TaskbarRecentsButton.SYSTEM else it
                },
                runningApps = s.taskbar.runningApps,
                runningDots = s.taskbar.runningDots,
                multiDots = s.taskbar.multiInstanceDots,
                quickSwitch = s.taskbar.quickSwitch,
                splitControls = s.taskbar.splitControls,
                splitSide = s.taskbar.splitSide,
                threeApp = s.taskbar.threeApp,
                hideFullScreen = s.taskbar.hideFullScreen,
                hiddenApps = s.taskbar.hiddenApps,
                replaceRecents = s.recents.enabled && s.recents.replaceSystem,
                alwaysApps = s.taskbar.alwaysApps,
                autoHideApps = s.taskbar.autoHideApps,
                miniApps = s.taskbar.miniApps,
                liveEnabled = s.live.activities && s.live.activitiesTaskbar,
                liveEffect = s.live.activityEffect,
                liveExpand = s.live.expandOnLongPress,
                liveSkipChips = s.live.skipSystemChips,
                nudgeEnabled = s.icons.nudge && s.icons.nudgeTaskbar,
                nudgeEffect = s.icons.nudgeEffect,
                nudgeSoftness = s.icons.nudgeSoftness,
                pairIds = s.taskbar.pinnedPairs,
                sceneSlots = s.taskbar.sceneSlots,
                coverBar = s.taskbar.coverBar,
                coverCount = s.taskbar.coverCount,
                ratioMenu = s.recents.splitRatioMenu,
                notificationSplit = s.recents.notificationSplit,
            )
        }.combine(appRepository.appPairs) { setup, saved ->
            setup.copy(pairs = setup.pairIds.mapNotNull { id -> saved.firstOrNull { it.id == id } })
        }.distinctUntilChanged().collect { next ->
            val previous = setup
            val style = "${next.themedIcons}|${next.iconPack}|${next.customIcons.hashCode()}|${next.iconShape}|${next.iconShapes.hashCode()}|${next.shapeAllIcons}"
            if (style != iconStyle) {
                iconStyle = style
                iconCache.clear()
            }
            setup = next
            preloadIcons(next)
            if (previous?.liveSkipChips != next.liveSkipChips) live = liveShown(liveAll)
            // Per-app rules need to know which app is in front: only then is the service told.
            // ...and so does handing Android's Recents over to Folark Recents.
            LockAccessibilityService.replaceSystemRecents = next.replaceRecents
            updateWatching(next)
            // The media session is only followed while the media icon is wanted.
            if (next.enabled && next.mediaEnabled) media.start() else media.stop()
            // Only Folark's own launch order moved (every launch): rebuild only if the recent apps changed.
            val onlyHistory = previous != null && previous.copy(launchHistory = next.launchHistory) == next
            loadRecents(rebuild = true, force = !onlyHistory)
        }
    }
    // The keyboard came up over Folark (or went): the bar steps aside and comes back.
    scope.launch {
        TaskbarSpace.keyboardOnHome.drop(1).collect { refresh() }
    }
    scope.launch {
        TaskbarSpace.drawerOpen.drop(1).collect { refresh() }
    }
    // A new notification: its app's icon on the bar nudges (not in battery saver).
    scope.launch {
        entry.notificationBadgeRepository().nudges.collect { n ->
            val s = setup ?: return@collect
            if (!s.nudgeEnabled || (shownMode != MODE_BAR && shownMode != MODE_BAR_FIXED)) return@collect
            if (context.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true) return@collect
            iconViews[n.badgeKey]?.let { playTaskbarNudge(it, s.nudgeEffect, n.color ?: DEFAULT_NUDGE_COLOR, s.nudgeSoftness) }
        }
    }
    // Notification badges on the bar's icons (pinned and recents alike): the count each app's
    // icon carries, drawn over it next to the running dot. Redrawn only for icons that changed.
    scope.launch {
        entry.notificationBadgeRepository().badges.collect { next ->
            badgeCounts = next
            applyBadges()
        }
    }
    // Live activities: the pill follows them; it appears or goes with a rebuild of the bar.
    scope.launch {
        entry.notificationBadgeRepository().live.collect { all ->
            liveAll = all
            val next = liveShown(all)
            val had = live.isNotEmpty()
            live = next
            val pill = livePill
            if (pill != null && next.isNotEmpty() && had) {
                pill.activity = next[liveIndex % next.size]
                pill.extra = next.size - 1
            } else if (had != next.isNotEmpty()) {
                refresh(rebuild = shownMode == MODE_BAR || shownMode == MODE_BAR_FIXED)
            }
        }
    }
    // An app update, a new icon style or icon pack: drawn again.
    scope.launch {
        entry.launcherAppsSource().iconEpochs.drop(1).collect {
            iconCache.clear()
            if (shownMode == MODE_BAR || shownMode == MODE_BAR_FIXED) refresh(rebuild = true)
        }
    }
}

fun AppTaskbar.stop() {
    org.arkikeskus.launcher.data.ShadeDock.onShade = null
    shadeAnimator?.cancel()
    shadeShift = 0
    TaskbarSpace.set(0)
    org.arkikeskus.launcher.ui.TaskbarDropTarget.clear()
    hideUndo()
    hideSuggestion()
    scope.cancel()
    media.stop()
    releaseGlow()
    handler.removeCallbacksAndMessages(null)
    catching { context.unregisterReceiver(screenReceiver) }
    remove()
    ensureProbe(false)
}
