package org.arkikeskus.launcher.feature.appdrawer

import org.arkikeskus.launcher.ui.R as UiR
import org.arkikeskus.launcher.ui.RemoveChoices
import org.arkikeskus.launcher.model.AzPosition
import org.arkikeskus.launcher.model.DrawerAlignment
import org.arkikeskus.launcher.model.DrawerHandle
import org.arkikeskus.launcher.model.DrawerLayout
import org.arkikeskus.launcher.model.LauncherSettings
import org.arkikeskus.launcher.model.ScreenType
import org.arkikeskus.launcher.model.SearchEngine
import org.arkikeskus.launcher.model.SearchPosition
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.WindowInsets
import org.arkikeskus.launcher.ui.component.rememberKeyboardShown
import org.arkikeskus.launcher.ui.component.keyboardInsets
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.systemBars
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.foundation.focusable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlin.math.roundToInt
import org.arkikeskus.launcher.model.AppItem
import org.arkikeskus.launcher.model.SearchResult
import org.arkikeskus.launcher.ui.AppActionPopup
import org.arkikeskus.launcher.ui.component.AppIcon
import org.arkikeskus.launcher.ui.AppActions
import org.arkikeskus.launcher.ui.HomeDragController
import org.arkikeskus.launcher.ui.LauncherIcons
import org.arkikeskus.launcher.ui.PopupAction
import org.arkikeskus.launcher.ui.RenameDialog
import org.arkikeskus.launcher.ui.component.LocalTaskbarInset
import org.arkikeskus.launcher.ui.component.LocalIconSizeScale
import org.arkikeskus.launcher.ui.component.iconSizeForCell
import org.arkikeskus.launcher.ui.component.liquidGlass
import org.arkikeskus.launcher.ui.component.LocalAppLabelLines
import org.arkikeskus.launcher.ui.component.LocalAppLabelScale
import org.arkikeskus.launcher.ui.component.LocalIconPack
import org.arkikeskus.launcher.ui.component.LocalIconShape
import org.arkikeskus.launcher.ui.component.LocalScreenType
import org.arkikeskus.launcher.ui.component.LocalThemedIcons
import org.arkikeskus.launcher.ui.drawer.DrawerColors
import org.arkikeskus.launcher.ui.drawer.DrawerStyleSpec
import org.arkikeskus.launcher.ui.drawer.drawerStyleSpec
import org.arkikeskus.launcher.ui.drawer.rememberDrawerColors
import org.arkikeskus.launcher.ui.expressive.LocalAccent
import org.arkikeskus.launcher.ui.expressive.ExpressiveTheme
import org.arkikeskus.launcher.ui.expressive.LocalExpressivePalette
import org.arkikeskus.launcher.ui.rememberHomeDragController
import org.arkikeskus.launcher.data.createDrawerFolder
import org.arkikeskus.launcher.data.renameDrawerFolder
import org.arkikeskus.launcher.data.deleteDrawerFolder
import org.arkikeskus.launcher.data.addAppsToDrawerFolder
import org.arkikeskus.launcher.data.removeAppFromDrawerFolder
import org.arkikeskus.launcher.data.moveDrawerFolder
import org.arkikeskus.launcher.model.catching

// The drawer's content: search, tabs, the app grid or list, folders and drag.

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun AppDrawerContent(
    colors: DrawerColors,
    style: DrawerStyleSpec,
    searchAtBottom: Boolean,
    sidebar: Boolean,
    apps: List<AppItem>,
    frequentApps: List<AppItem>,
    folders: List<DrawerFolderUi>,
    /** The folders drawn as tiles in the list. Empty when folders are shown as tabs instead. */
    folderTiles: List<DrawerFolderUi> = folders,
    /** Settings ▸ App drawer ▸ Clipboard row (shown above the most used apps). */
    clipboardRow: Boolean = false,
    query: String,
    columns: Int,
    badges: DrawerBadges,
    badgeShowCount: Boolean,
    badgeScale: Float,
    showSearch: Boolean,
    onQueryChange: (String) -> Unit,
    onFolderClick: (DrawerFolderUi) -> Unit,
    onNewFolder: () -> Unit = {},
    /** Opens the tab editor: its name, the apps it holds and deleting it. */
    onEditTab: (Long) -> Unit = {},
    onAppClick: (AppItem) -> Unit,
    onAppLongClick: (AppItem, Rect) -> Unit,
    onClose: () -> Unit = {},
    onDrawerDrag: (Float) -> Unit,
    onDrawerSettle: (Float) -> Unit,
    dragController: HomeDragController,
    folderDrag: DrawerFolderDrag,
    onDragOutStart: () -> Unit,
    onDropOnHome: (AppItem, Int, Int, Int) -> Unit,
    onDropOnDock: (AppItem) -> Unit,
    onDropOnTab: (AppItem, Long?) -> Unit = { _, _ -> },
    showLabels: Boolean,
    calc: SearchResult.Calculation?,
    settingResults: List<SearchResult.Setting>,
    contactResults: List<SearchResult.Contact>,
    shortcutResults: List<SearchResult.Shortcut> = emptyList(),
    actionResults: List<SearchResult.Action> = emptyList(),
    searchWeb: Boolean = false,
    searchWebEngine: SearchEngine = SearchEngine.SYSTEM,
    hiddenCount: Int = 0,
    hiddenLock: Boolean = false,
    onHiddenApps: () -> Unit = {},
    searchInlineShortcuts: Boolean = false,
    azHoldScroll: Boolean = false,
    twoPane: Boolean = false,
    // Drawer folders shown as tabs (id to name); empty = the feature is off or there are none.
    tabs: List<Pair<Long, String>> = emptyList(),
    /** Whether the tab bar is shown at all — it stays up with no tabs, so the first one can be made. */
    tabBar: Boolean = tabs.isNotEmpty(),
    selectedTab: Long? = null,
    onSelectTab: (Long?) -> Unit = {},
    /** Moves a tab chip to another place in the row/rail (the same move Settings offers). */
    onMoveTab: (Int, Int) -> Unit = { _, _ -> },
    /** Settings ▸ App drawer ▸ Lock the tab order: chips stay put. */
    tabsReorderable: Boolean = true,
    locked: Boolean,
    gridState: LazyGridState,
    listState: LazyListState,
    drawerLayoutMode: DrawerLayout = DrawerLayout.GRID,
    drawerIndexBarEnabled: Boolean = true,
    azIndexPosition: AzPosition = AzPosition.VERTICAL_RIGHT,
    azIndexScale: Float = 1f,
    drawerCornerRadius: Int = LauncherSettings.DRAWER_CORNER_AUTO,
    drawerHandleStyle: DrawerHandle = DrawerHandle.BAR,
    drawerBottomSpace: Int = 0,
    drawerLetterHeaders: Boolean = false,
    drawerLetterTiles: Boolean = false,
    drawerLargeLetterPopup: Boolean = true,
    drawerSwipeTabs: Boolean = true,
    drawerFlickClose: Boolean = false,
    drawerOpen: Boolean = true,
    drawerHeightFraction: Float = 1.0f,
    drawerWidthFraction: Float = 1.0f,
    drawerAlignment: DrawerAlignment = DrawerAlignment.CENTER,
    drawerScrimOpacity: Float = 0.5f,
    /** How far open the drawer is, 0..1 — a lambda so it is read while drawing, not composing. */
    drawerProgress: () -> Float = { 1.0f },
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    val privateSpace = LocalPrivateSpace.current
    // While an app is dragged out of the drawer, the folder tabs become the drop-target chips over
    // home (the drawer itself slides away): what the chips are and where a drop on one lands.
    androidx.compose.runtime.DisposableEffect(tabs) {
        dragController.folderTargets = tabs
        dragController.folderDrop = onDropOnTab
        onDispose {
            dragController.folderTargets = emptyList()
            dragController.folderDrop = null
        }
    }
    val pullConnection = rememberDrawerPullConnection(onDrawerDrag, onDrawerSettle, drawerOpen, drawerFlickClose, onClose)

    val sheetAlignment = when (drawerAlignment) {
        DrawerAlignment.LEFT -> Alignment.BottomStart
        DrawerAlignment.RIGHT -> Alignment.BottomEnd
        else -> Alignment.BottomCenter
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = sheetAlignment,
    ) {
        DrawerScrim(drawerScrimOpacity, drawerProgress, onClose)

        val panelShape = drawerPanelShape(
            sidebar, drawerCornerRadius, style.corner, drawerHeightFraction, drawerWidthFraction, drawerAlignment,
        )
        Box(
            modifier = Modifier
                .fillMaxWidth(drawerWidthFraction.coerceIn(0.4f, 1.0f))
                .fillMaxHeight(drawerHeightFraction.coerceIn(0.4f, 1.0f))
                .graphicsLayer {
                    translationY = (1f - drawerProgress()) * size.height
                }
                .liquidGlass(
                    shape = panelShape,
                    tint = colors.container,
                    highlight = if (colors.glass) 1f else 0f,
                )
                // Swallow touches on the panel itself so they never reach the tap-to-close scrim.
                .pointerInput(Unit) {},
        ) {
        DrawerPanelTheme(colors = colors, style = style) {
            // Keyboard navigation (D-pad / hardware keyboard): the panel takes focus when the
            // drawer opens, and the arrows then walk the app list (the focus indicator draws on
            // the icons; the lazy lists scroll to whatever is focused). Touch is unaffected.
            val kbGrab = remember { FocusRequester() }
            val focusManager = LocalFocusManager.current
            LaunchedEffect(drawerOpen) {
                if (drawerOpen) kbGrab.requestFocus() else focusManager.clearFocus(force = true)
            }
            Column(
                modifier = Modifier
                    .focusRequester(kbGrab)
                    .focusable()
                    .fillMaxSize()
                    // A drawer that stops short of the top must not reserve the status bar's height
                    // above its handle (that was the empty band at the top of the panel).
                    .windowInsetsPadding(
                        // The keyboard's room only while Android really shows it (keyboardInsets).
                        if (sidebar || drawerHeightFraction >= 1.0f) {
                            WindowInsets.systemBars.union(WindowInsets.displayCutout).union(keyboardInsets())
                        } else {
                            WindowInsets.systemBars.union(WindowInsets.displayCutout)
                                .only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)
                                .union(keyboardInsets())
                        },
                    )
                    // Settings ▸ App drawer ▸ space below the drawer (a taskbar the system does not report),
                    // or at least the room Folark's own taskbar takes when it stays on screen.
                    .padding(bottom = maxOf(drawerBottomSpace.dp, LocalTaskbarInset.current))
                    .nestedScroll(pullConnection),
            ) {
            DragHandle(width = style.handleWidth, arrow = drawerHandleStyle == DrawerHandle.ARROW, progress = drawerProgress)
            if (showSearch && !searchAtBottom) {
                DrawerSearchField(query = query, onQueryChange = onQueryChange, colors = colors, style = style)
            }
            if (tabBar && query.isBlank() && !(twoPane && LocalScreenType.current == ScreenType.INNER)) {
                DrawerTabBar(
                    tabs = tabs, selectedTab = selectedTab, onSelectTab = onSelectTab,
                    folderDrag = folderDrag, onEditTab = onEditTab,
                    onMoveTab = onMoveTab, tabsReorderable = tabsReorderable, onNewFolder = onNewFolder,
                )
            }
            val searching = query.isNotBlank()
            var gridWidthPx by remember { mutableStateOf(0) }
            val density = LocalDensity.current
            val preferredIconSize = 56.dp * LocalIconSizeScale.current
            val drawerIconSize = if (gridWidthPx > 0 && columns > 0) {
                iconSizeForCell(with(density) { (gridWidthPx.toFloat() / columns).toDp() }, preferredIconSize)
            } else {
                preferredIconSize
            }

            // Room kept free for a horizontal A-Z bar, so it never lies over the apps.
            val indexStrip = if (drawerIndexBarEnabled && !searching) 26.dp * azIndexScale else 0.dp
            val indexStripPadding = PaddingValues(
                top = if (azIndexPosition == AzPosition.HORIZONTAL_TOP) indexStrip else 0.dp,
                bottom = if (azIndexPosition == AzPosition.HORIZONTAL_BOTTOM) indexStrip else 0.dp,
            )
            // Letter headings: the apps in runs under their first letter (one run when off or searching).
            val letterRuns = remember(apps, drawerLetterHeaders, searching) { runsByLetter(apps, drawerLetterHeaders && !searching) }
            // What the list shows, written once for both layouts (DrawerItems.kt).
            val appDeps = remember(
                badges, badgeShowCount, badgeScale, showLabels, drawerIconSize, onAppClick, onAppLongClick, dragController,
                folderDrag, selectedTab, onDragOutStart, onDropOnHome, onDropOnDock, onDropOnTab, haptics, locked, onClose,
            ) {
                DrawerAppDeps(
                    badges = badges, badgeShowCount = badgeShowCount, badgeScale = badgeScale, showLabels = showLabels,
                    iconSize = drawerIconSize, onAppClick = onAppClick, onAppLongClick = onAppLongClick,
                    dragController = dragController, folderDrag = folderDrag, sourceTab = selectedTab,
                    onDragOutStart = onDragOutStart, onDropOnHome = onDropOnHome, onDropOnDock = onDropOnDock,
                    onDropOnTab = onDropOnTab, haptics = haptics, locked = locked, onClose = onClose,
                )
            }
            val drawerItems: DrawerItems.() -> Unit = {
                if (searching) {
                    searchResults(
                        query, calc, actionResults, apps, settingResults, contactResults, shortcutResults,
                        searchWeb, searchWebEngine, searchInlineShortcuts,
                    )
                } else {
                    browse(
                        clipboardRow, frequentApps, columns, folderTiles, letterRuns,
                        drawerLetterTiles && drawerLayoutMode != DrawerLayout.LIST, onFolderClick, privateSpace, colors,
                        hiddenCount, hiddenLock, onHiddenApps,
                    )
                }
            }
            val currentSelectedTab by rememberUpdatedState(selectedTab)
            val currentSelectTab by rememberUpdatedState(onSelectTab)
            // Settings ▸ App drawer ▸ two-pane (unfolded): the tabs as a list on the left.
            val railTabs = twoPane && LocalScreenType.current == ScreenType.INNER && tabBar && !searching
            Row(Modifier.weight(1f).fillMaxWidth()) {
            if (railTabs) DrawerTabRail(
                    tabs = tabs, selected = selectedTab, onSelect = onSelectTab,
                    drag = folderDrag, onEdit = onEditTab,
                    onNewFolder = onNewFolder,
                    onMove = onMoveTab, reorderable = tabsReorderable,
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    // The apps' area: a drag that stays over it is a folder drag (drop onto another
                    // app or onto a folder tile). Carrying the app up over the header — the one
                    // strip that never holds a drop target — is how it goes out to home.
                    .onGloballyPositioned { folderDrag.gridBounds = it.boundsInRoot() }
                    .swipeToChangeTab(
                        enabled = drawerSwipeTabs, tabs = tabs, searching = searching,
                        azIndexPosition = azIndexPosition, indexStrip = indexStrip, dragController = dragController,
                        selectedTab = { currentSelectedTab }, onSelectTab = { currentSelectTab(it) },
                    ),
            ) {
                if (drawerLayoutMode == DrawerLayout.LIST) {
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(vertical = 8.dp),
                        modifier = Modifier.fillMaxSize().padding(indexStripPadding),
                    ) { DrawerListItems(this, appDeps).drawerItems() }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(columns),
                        state = gridState,
                        contentPadding = PaddingValues(vertical = 4.dp),
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(indexStripPadding)
                            .padding(horizontal = 12.dp)
                            .onSizeChanged { gridWidthPx = it.width },
                    ) { DrawerGridItems(this, appDeps).drawerItems() }
                }

                if (drawerIndexBarEnabled && !searching) {
                    if (railTabs && selectedTab != null) {
                        OpenTabSettingsMenu(folders, selectedTab, onEditTab, Modifier.align(Alignment.TopEnd).padding(8.dp))
                    }
                    DrawerIndexOverlay(
                        position = azIndexPosition,
                        scale = azIndexScale,
                        apps = apps,
                        letterRuns = letterRuns,
                        // Only the tiles drawn above the list push the apps down; with folders
                        // as tabs there are none, so counting folders here would overshoot.
                        itemsAbove = (if (clipboardRow) 1 else 0) + (if (frequentApps.isNotEmpty()) 1 else 0) + folderTiles.size,
                        listLayout = drawerLayoutMode == DrawerLayout.LIST,
                        listState = listState,
                        gridState = gridState,
                        largeLetterPopup = drawerLargeLetterPopup,
                        holdScroll = azHoldScroll,
                    )
                }
            }
            }
            if (showSearch && searchAtBottom) {
                DrawerSearchField(query = query, onQueryChange = onQueryChange, colors = colors, style = style)
            }
            }
        }
        }

        DrawerDragGhost(folderDrag)
    }
}
