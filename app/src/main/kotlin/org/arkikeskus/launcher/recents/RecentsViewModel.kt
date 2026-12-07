package org.arkikeskus.launcher.recents

import org.arkikeskus.launcher.system.value
import org.arkikeskus.launcher.system.ok
import org.arkikeskus.launcher.system.SystemBridge
import android.app.ActivityManager
import android.content.Context
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.arkikeskus.launcher.data.AppRepository
import org.arkikeskus.launcher.data.OpenTask
import org.arkikeskus.launcher.data.OpenTasks
import org.arkikeskus.launcher.data.SettingsRepository
import org.arkikeskus.launcher.data.SplitApp
import org.arkikeskus.launcher.data.SplitCoordinator
import org.arkikeskus.launcher.data.SplitThree
import org.arkikeskus.launcher.data.di.ApplicationScope
import org.arkikeskus.launcher.data.root.RootShell
import org.arkikeskus.launcher.data.root.RootTasks
import org.arkikeskus.launcher.system.AppOp
import org.arkikeskus.launcher.system.AppOpMode
import org.arkikeskus.launcher.data.root.TaskPictures
import org.arkikeskus.launcher.model.AppItem
import org.arkikeskus.launcher.model.AppPair
import org.arkikeskus.launcher.model.LauncherSettings
import org.arkikeskus.launcher.model.RecentsAttachedSide
import org.arkikeskus.launcher.model.RecentsSort
import org.arkikeskus.launcher.model.ScreenType
import javax.inject.Inject
import org.arkikeskus.launcher.data.LaunchOrigin
import org.arkikeskus.launcher.data.Haptics
import org.arkikeskus.launcher.data.SplitSizes
import org.arkikeskus.launcher.model.catching
import org.arkikeskus.launcher.data.setRecentsPinned
import org.arkikeskus.launcher.data.setTaskbarPairs
import org.arkikeskus.launcher.R

/** One card in Folark's Recents: an open app, or the apps sharing a split screen. */
data class RecentsCard(
    val tasks: List<OpenTask>,
    val apps: List<AppItem?>,
    val label: String,
    val inactiveMs: Long?,
    /** Pinned: first in Recents, left open by Close all (and kept in memory with root). */
    val pinned: Boolean = false,
) {
    /** The pin keys of its apps ("package/user"). */
    val pinKeys: List<String> get() = tasks.map { pinKey(it) }
    val key: Int get() = tasks.first().taskId
    val isSplit: Boolean get() = tasks.size > 1
}

internal fun pinKey(task: OpenTask): String = "${task.packageName}/${task.userId}"

/** What the apps on the cards allow: picture-in-picture, several windows ([known]: packages read). */
data class RecentsWindowing(
    val known: Set<String> = emptySet(),
    val pip: Set<String> = emptySet(),
    val twice: Set<String> = emptySet(),
)

data class RecentsState(
    val loading: Boolean = true,
    /** The one-time DUMP grant is there (without it Android won't tell Folark what is open). */
    val canList: Boolean = true,
    val root: Boolean = false,
    val cards: List<RecentsCard> = emptyList(),
    /** Android listed tasks in a form Folark can't read (see OpenTasks.formatProblem): an empty
     *  list then means "can't tell", not "nothing open". */
    val unreadable: Boolean = false,
)

@HiltViewModel
class RecentsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val appRepository: AppRepository,
    private val settingsRepository: SettingsRepository,
    @ApplicationScope private val appScope: CoroutineScope,
    private val splitCoordinator: SplitCoordinator,
    private val homeLayoutRepository: org.arkikeskus.launcher.data.HomeLayoutRepository,
) : ViewModel() {

    val settings: StateFlow<LauncherSettings> = settingsRepository.settings(ScreenType.INNER)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LauncherSettings())

    val mutedApps: StateFlow<Set<String>> = settingsRepository.mutedApps
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    /** Per-app picked icons and glyph colours (app key → value), so the cards match home. */
    val customIcons: StateFlow<Map<String, String>> = settingsRepository.customIcons
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    private val _state = MutableStateFlow(RecentsState())
    val state: StateFlow<RecentsState> = _state.asStateFlow()

    /** The app pictures come from [TaskPictures], shared with the Recents widget and the taskbar:
     *  opened again, the cards have their pictures at once instead of waiting for the root helper. */
    private val _thumbnails = MutableStateFlow<Map<Int, ImageBitmap>>(emptyMap())
    val thumbnails: StateFlow<Map<Int, ImageBitmap>> = _thumbnails.asStateFlow()

    /** The Compose wrapper per picture, kept while the picture is the same, so cards don't redraw. */
    private val wrapped = HashMap<Int, ImageBitmap>()

    private var loadJob: Job? = null

    init {
        // Pictures that the widget or the taskbar read come in here too (and the other way round).
        viewModelScope.launch { TaskPictures.version.collect { publish() } }
    }

    /** Memory in use per package (KB), with root and Settings ▸ Recents ▸ Memory use on cards. */
    private val _memory = MutableStateFlow<Map<String, Long>>(emptyMap())
    val memory: StateFlow<Map<String, Long>> = _memory.asStateFlow()

    fun refresh() {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            val s = settings.value.takeIf { it != LauncherSettings() } ?: settingsRepository.settings(ScreenType.INNER).first()
            val result = withContext(Dispatchers.IO) { load(s) }
            _state.value = result
            readWindowing(result.cards)
            val ids = result.cards.flatMap { c -> c.tasks.map { it.taskId } }.toSet()
            TaskPictures.snapshot().keys.filterNot { it in ids }.forEach { TaskPictures.remove(it) }
            // The app just left (the newest card) has changed since its picture was taken: its
            // stale picture stays up until the fresh one is in, then is replaced.
            val newest = result.cards.minByOrNull { it.inactiveMs ?: Long.MAX_VALUE }?.tasks?.map { it.taskId }.orEmpty()
            publish()
            if (s.recents.thumbnails && result.root) loadThumbnails(result.cards, refresh = newest.toSet())
            if (s.recents.memoryBadge && result.root) {
                val packages = result.cards.flatMap { c -> c.tasks.map { it.packageName } }.toSet()
                // Read again only after a while, or when new apps show up (E16).
                val fresh = System.currentTimeMillis() - memoryAt < MEMORY_KEEP_MS && packages.all { it in _memory.value }
                if (!fresh) {
                    _memory.value = withContext(Dispatchers.IO) { SystemBridge.memoryKb(packages).value.orEmpty() }
                    memoryAt = System.currentTimeMillis()
                }
            } else {
                _memory.value = emptyMap()
            }
        }
    }

    /** When the memory badge was last read (E16). */
    private var memoryAt = 0L
    /** Tasks Android's task manager had no picture for, and when (E13: no helper start for them). */
    private val noPicture = java.util.concurrent.ConcurrentHashMap<Int, Long>()

    private suspend fun load(s: LauncherSettings): RecentsState = kotlinx.coroutines.coroutineScope {
        // The task list and the split read are two separate dumps: both at once (E11).
        val splitRead = if (s.recents.groupSplits) async { SystemBridge.stagedSplitTasks(context).map { it.taskId }.toSet() } else null
        loadWith(s, splitRead)
    }

    private suspend fun loadWith(s: LauncherSettings, splitRead: kotlinx.coroutines.Deferred<Set<Int>>?): RecentsState {
        val tasks = SystemBridge.openTasks(context).value ?: return RecentsState(loading = false, canList = false)
        if (tasks.isEmpty() && OpenTasks.formatProblem != null) {
            return RecentsState(loading = false, canList = true, unreadable = true)
        }
        val needRoot = s.recents.thumbnails || s.recents.rootClose || s.recents.memoryBadge || (s.recents.pinned.isNotEmpty() && (s.recents.pinKeepAlive || s.recents.btnCloseAll))
        val root = needRoot && SystemBridge.rootAvailable()
        val apps = appRepository.apps.first()
        // Apps by package and user, built once per load (E15).
        val byPackageUser = HashMap<String, AppItem>(apps.size * 2)
        val byPackage = HashMap<String, AppItem>(apps.size)
        for (a in apps) {
            byPackageUser.putIfAbsent("${a.packageName}#${a.user.hashCode()}", a)
            byPackage.putIfAbsent(a.packageName, a)
        }
        fun appFor(task: OpenTask, @Suppress("UNUSED_PARAMETER") all: List<AppItem>): AppItem? =
            byPackageUser["${task.packageName}#${task.userId}"] ?: byPackage[task.packageName]
        // Use stagedSplitTasks so active split pairs stay grouped on one card even when Recents is covering them.
        val inSplit = splitRead?.await() ?: emptySet()
        val splitGroup = tasks.filter { it.taskId in inSplit }
        // Older split pairs (not the one on screen) are still listed as two split-screen tasks next
        // to each other: each such pair becomes one double card too.
        val olderPairs = if (s.recents.groupSplits) pairOlderSplits(tasks.filter { it.taskId !in inSplit }) else emptyMap()
        val cards = ArrayList<RecentsCard>()
        // Task ids already on a card; a HashSet, not a flatMap per task (that was O(n²) with an
        // allocation per open task).
        val seenTasks = HashSet<Int>(tasks.size * 2)
        var splitAdded = false
        for (task in tasks) {
            val partner = olderPairs[task.taskId]
            if (partner != null) {
                if (partner.taskId in seenTasks) continue
                val pair = listOf(task, partner)
                val pairApps = pair.map { appFor(it, apps) }
                if (pairApps.all { it != null }) {
                    cards += RecentsCard(
                        tasks = pair,
                        apps = pairApps,
                        label = pairApps.filterNotNull().joinToString(" + ") { it.label },
                        inactiveMs = pair.mapNotNull { it.inactiveMs }.minOrNull(),
                        pinned = pair.all { pinKey(it) in s.recents.pinned },
                    )
                    seenTasks += pair.map { it.taskId }
                    continue
                }
            }
            if (task.taskId in inSplit && splitGroup.size > 1) {
                if (splitAdded) continue
                splitAdded = true
                val groupApps = splitGroup.map { appFor(it, apps) }
                cards += RecentsCard(
                    tasks = splitGroup,
                    apps = groupApps,
                    label = splitGroup.mapIndexed { i, t -> groupApps[i]?.label ?: t.packageName }.joinToString(" + "),
                    inactiveMs = splitGroup.mapNotNull { it.inactiveMs }.minOrNull(),
                    pinned = splitGroup.all { pinKey(it) in s.recents.pinned },
                )
                seenTasks += splitGroup.map { it.taskId }
            } else {
                val app = appFor(task, apps)
                if (app == null) continue
                cards += RecentsCard(listOf(task), listOf(app), app.label, task.inactiveMs, pinned = pinKey(task) in s.recents.pinned)
                seenTasks += task.taskId
            }
        }
        val ordered = if (s.recents.sort == RecentsSort.NAME) cards.sortedBy { it.label.lowercase() } else cards
        val sorted = ordered.sortedByDescending { it.pinned }
        val shown = sorted.filter { it.pinned } + sorted.filterNot { it.pinned }.take((s.recents.maxApps - sorted.count { it.pinned }).coerceAtLeast(0))
        if (root && s.recents.pinKeepAlive) {
            val running = shown.filter { it.pinned }.flatMap { c -> c.tasks.map { it.packageName } }.toSet()
            if (running.isNotEmpty()) rememberExemptions(SystemBridge.keepInMemory(running).value.orEmpty())
        }
        return RecentsState(loading = false, canList = true, root = root, cards = shown)
    }

    /**
     * Pairs of neighbouring split-screen tasks (Android keeps a split's two tasks together in its
     * list), each task mapped to its partner. A third split task in a row starts a new pair.
     */
    private fun pairOlderSplits(tasks: List<OpenTask>): Map<Int, OpenTask> {
        val pairs = HashMap<Int, OpenTask>()
        var i = 0
        while (i < tasks.size - 1) {
            val a = tasks[i]
            val b = tasks[i + 1]
            if (a.windowingMode == "multi-window" && b.windowingMode == "multi-window" && a.packageName != b.packageName) {
                pairs[a.taskId] = b
                pairs[b.taskId] = a
                i += 2
            } else {
                i++
            }
        }
        return pairs
    }

    /** [refresh]: tasks whose cached picture is taken again anyway (the app just left). New pictures
     *  reach the cards through [TaskPictures.version]. */
    private fun loadThumbnails(cards: List<RecentsCard>, refresh: Set<Int> = emptySet()) {
        viewModelScope.launch(Dispatchers.IO) {
            refresh.forEach { noPicture.remove(it) }
            val asked = cards.flatMap { it.tasks }
                .filter { it.taskId in refresh || TaskPictures.get(it.taskId) == null }
                .associate { it.taskId to it.userId }
            if (asked.isEmpty()) return@launch
            // First straight from Android's memory in this process (no root, no helper start).
            val direct = TaskPictures.loadInProcess(context, asked.keys)
            val wanted = asked.filterKeys { it !in direct }
            if (wanted.isEmpty()) return@launch
            // The rest: all saved pictures in one root call, shown together (E12, E14).
            val files = TaskPictures.loadSaved(context, wanted)
            // The rest from Android's task manager (a helper start, about half a second): not again
            // for a task it had nothing for a moment ago (E13), but fresh tasks from refresh are never blocked.
            val now = System.currentTimeMillis()
            noPicture.entries.removeAll { now - it.value > NO_PICTURE_KEEP_MS }
            val missing = wanted.keys.filter { it !in files && (it in refresh || !noPicture.containsKey(it)) }
            val fromSystem = if (missing.isNotEmpty()) TaskPictures.loadFromSystem(context, missing) else emptySet()
            missing.filter { it !in fromSystem && it !in refresh }.forEach { noPicture[it] = now }

            // Newly left app: Android flushes snapshot to disk ~200-400ms after exit. If first check
            // was too early, do a fast retry so the thumbnail appears without waiting for next open.
            val pendingRefresh = refresh.filter { it !in files && it !in fromSystem && TaskPictures.get(it) == null }
            if (pendingRefresh.isNotEmpty()) {
                viewModelScope.launch(Dispatchers.IO) {
                    delay(350L)
                    val retryWanted = cards.flatMap { it.tasks }
                        .filter { it.taskId in pendingRefresh && TaskPictures.get(it.taskId) == null }
                        .associate { it.taskId to it.userId }
                    if (retryWanted.isEmpty()) return@launch
                    val direct2 = TaskPictures.loadInProcess(context, retryWanted.keys)
                    val rest = retryWanted.filterKeys { it !in direct2 }
                    if (rest.isEmpty()) return@launch
                    val retryFiles = TaskPictures.loadSaved(context, rest)
                    val stillMissing = rest.keys.filter { it !in retryFiles }
                    if (stillMissing.isNotEmpty()) TaskPictures.loadFromSystem(context, stillMissing)
                }
            }
        }
    }

    private fun publish() {
        val pictures = TaskPictures.snapshot()
        _thumbnails.value = synchronized(wrapped) {
            wrapped.keys.retainAll(pictures.keys)
            pictures.mapValues { (id, picture) ->
                wrapped[id]?.takeIf { it.asAndroidBitmap() === picture }
                    ?: picture.asImageBitmap().also { wrapped[id] = it }
            }
        }
    }

    override fun onCleared() {
        // The pictures stay (TaskPictures) for the next time Recents opens.
        super.onCleared()
    }

    // ------------------------------------------------------------------ actions

    private fun openSingleTask(task: OpenTask, app: AppItem?) {
        // The app grows out of its card (when the card's place was recorded on the tap).
        val options = LaunchOrigin.takeOptions()
        val moved = catching {
            context.getSystemService(ActivityManager::class.java).moveTaskToFront(task.taskId, 0, options)
        }.isSuccess
        if (moved) Haptics.play(context, Haptics.Event.LAUNCH)
        if (!moved && app != null) appRepository.launch(app)
    }

    /** Brings [card] back to the front, as it was (a split comes back as a split). */
    fun open(card: RecentsCard) {
        if (card.isSplit && card.tasks.size >= 2) {
            appScope.launch { openNow(card) }
            return
        }
        val task = card.tasks.first()
        openSingleTask(task, card.apps.firstOrNull())
    }

    /** [open], waiting until the card is in front (a split: until it is a split again). */
    private suspend fun openNow(card: RecentsCard) {
        if (card.isSplit && card.tasks.size >= 2) {
            if (!splitCoordinator.restore(card.splitApp(0), card.splitApp(1))) openSingleTask(card.tasks[0], card.apps.getOrNull(0))
        } else {
            openSingleTask(card.tasks.first(), card.apps.firstOrNull())
            delay(SPLIT_STEP_MS)
        }
    }


    fun close(card: RecentsCard) {
        Haptics.play(context, Haptics.Event.CLOSE)
        _state.value = _state.value.copy(cards = _state.value.cards - card)
        viewModelScope.launch(Dispatchers.IO) {
            for (task in card.tasks) {
                if (!SystemBridge.removeTasks(context, listOf(task.taskId)).ok) SystemBridge.forceStop(task.packageName)
            }
        }
    }

    fun closeAll() {
        Haptics.play(context, Haptics.Event.CLOSE_ALL)
        val cards = _state.value.cards
        // Closing single tasks works with root or with Folark's own REMOVE_TASKS grant.
        val root = _state.value.root || SystemBridge.canRemoveTasks(context)
        val keep = cards.filter { it.pinned }
        _state.value = _state.value.copy(cards = if (root) keep else emptyList())
        viewModelScope.launch(Dispatchers.IO) {
            val others = cards.filterNot { it.pinned }.flatMap { c -> c.tasks.map { it.taskId } }
            val closed = when {
                keep.isNotEmpty() && root -> SystemBridge.removeTasks(context, others).ok
                else -> SystemBridge.clearAllRecents(context).ok || (root && SystemBridge.removeTasks(context, others).ok)
            }
            // Nothing was actually closed (no DUMP grant and no root): put the cards back rather
            // than showing an empty Recents over apps that are still open.
            if (!closed) refresh()
        }
    }

    /** Saving a split card as a scene: an app pair, a home shortcut, a taskbar pin. */
    private val scenes = RecentsScenes(context, appRepository, settingsRepository, homeLayoutRepository, appScope)

    fun saveAsPair(card: RecentsCard): Boolean = scenes.saveAsPair(card)
    fun addToHome(card: RecentsCard, screen: ScreenType): Boolean = scenes.addToHome(card, screen)
    fun pinSplitToTaskbar(card: RecentsCard) = scenes.pinSplitToTaskbar(card)

    fun togglePin(card: RecentsCard) {
        val pin = !card.pinned
        _state.update { state ->
            state.copy(
                cards = state.cards.map { if (it.key == card.key) it.copy(pinned = pin) else it }
                    .sortedByDescending { it.pinned },
            )
        }
        appScope.launch {
            val s = settings.value.takeIf { it != LauncherSettings() } ?: settingsRepository.settings(ScreenType.INNER).first()
            val next = if (pin) s.recents.pinned + card.pinKeys else s.recents.pinned - card.pinKeys.toSet()
            settingsRepository.setRecentsPinned(next)
            if (!s.recents.pinKeepAlive) return@launch
            withContext(Dispatchers.IO) {
                if (!SystemBridge.rootAvailable()) return@withContext
                val packages = card.tasks.map { it.packageName }.toSet()
                if (pin) {
                    rememberExemptions(SystemBridge.keepInMemory(packages).value.orEmpty())
                } else {
                    val exempt = settingsRepository.pinExemptions()
                    val stillPinned = next.map { it.substringBefore('/') }.toSet()
                    for (p in packages - stillPinned) SystemBridge.releaseFromMemory(p, p in exempt)
                    settingsRepository.setPinExemptions(exempt - (packages - stillPinned))
                }
            }
        }
    }

    private fun rememberExemptions(added: Set<String>) {
        if (added.isEmpty()) return
        appScope.launch { settingsRepository.setPinExemptions(settingsRepository.pinExemptions() + added) }
    }

    fun appInfo(card: RecentsCard) {
        val app = card.apps.firstOrNull() ?: return
        catching {
            context.getSystemService(android.content.pm.LauncherApps::class.java)
                .startAppDetailsActivity(app.componentName, app.user, null, null)
        }
    }

    fun popUp(card: RecentsCard) {
        card.apps.firstOrNull()?.let { appRepository.launchFloating(it) }
    }

    fun unsplit(card: RecentsCard) {
        val keep = card.tasks.first().taskId
        appScope.launch { splitCoordinator.exit(keep) }
    }

    // ------------------------------------------------------------------ windows: picture-in-picture, a pane as a window, twice

    /**
     * What each app on the cards allows, read once per package (off the main thread): picture-in-
     * picture, and several windows at once (Android's multi-instance property).
     */
    private val _windowing = MutableStateFlow(RecentsWindowing())
    val windowing: StateFlow<RecentsWindowing> = _windowing.asStateFlow()

    private fun readWindowing(cards: List<RecentsCard>) {
        val packages = cards.flatMap { c -> c.tasks.map { it.packageName } }.toSet() - _windowing.value.known
        if (packages.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val pm = context.packageManager
            val pip = HashSet<String>()
            val twice = HashSet<String>()
            for (p in packages) {
                val activities = catching {
                    pm.getPackageInfo(p, android.content.pm.PackageManager.GET_ACTIVITIES).activities
                }.getOrNull().orEmpty()
                if (activities.any { it.flags and FLAG_SUPPORTS_PIP != 0 }) pip += p
                val launch = pm.getLaunchIntentForPackage(p)?.component
                if (launch != null) {
                    val multi = catching { pm.getProperty(MULTI_INSTANCE_PROPERTY, launch).boolean }.getOrDefault(false) ||
                        catching { pm.getProperty(MULTI_INSTANCE_PROPERTY, p).boolean }.getOrDefault(false)
                    if (multi) twice += p
                }
            }
            _windowing.update { it.copy(known = it.known + packages, pip = it.pip + pip, twice = it.twice + twice) }
        }
    }

    /**
     * [card]'s app as picture-in-picture: brought to the front, then Home pressed (as the Home key
     * does, through Folark's accessibility service when it runs), which is when an app that plays
     * video shrinks into its little window. An app that doesn't (nothing playing, say) is brought
     * back and told about, instead of just vanishing.
     */
    fun pictureInPicture(card: RecentsCard) {
        val task = card.tasks.firstOrNull() ?: return
        appScope.launch {
            openSingleTask(task, card.apps.firstOrNull())
            delay(PIP_OPEN_MS)
            withContext(Dispatchers.Main) {
                if (!SystemBridge.goHome()) {
                    catching {
                        context.startActivity(
                            android.content.Intent(android.content.Intent.ACTION_MAIN)
                                .addCategory(android.content.Intent.CATEGORY_HOME)
                                .setPackage(context.packageName)
                                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }
                }
            }
            delay(PIP_CHECK_MS)
            val mode = withContext(Dispatchers.IO) { SystemBridge.tasks(context).value?.tasks?.firstOrNull { it.id == task.taskId }?.mode }
            if (mode != null && mode != "pinned") {
                openSingleTask(task, card.apps.firstOrNull())
                toast(R.string.recents_pip_refused, card.label)
            }
        }
    }

    /**
     * Pane [index] of the split [card] as a floating window: the split closed with the other app
     * kept full screen, then this one opened as a pop-up over it.
     */
    fun paneAsWindow(card: RecentsCard, index: Int) {
        if (!card.isSplit || index !in card.tasks.indices) return
        val app = card.apps.getOrNull(index) ?: return
        val keep = card.tasks.indices.firstOrNull { it != index }?.let { card.tasks[it].taskId } ?: return
        appScope.launch {
            splitCoordinator.exit(keep)
            delay(SPLIT_STEP_MS)
            withContext(Dispatchers.Main) { appRepository.launchFloating(app) }
        }
    }

    /** A second window of [card]'s app beside its first (apps that allow it, see [windowing]). */
    fun openTwice(card: RecentsCard) {
        val task = card.tasks.firstOrNull() ?: return
        val component = context.packageManager.getLaunchIntentForPackage(task.packageName)?.component ?: return
        appScope.launch {
            val formed = splitCoordinator.openTwice(SplitApp(task.packageName, card.apps.firstOrNull(), task.taskId), component)
            if (!formed) toast(R.string.recents_twice_refused, card.label)
        }
    }

    private suspend fun toast(text: Int, label: String) = withContext(Dispatchers.Main) {
        android.widget.Toast.makeText(context, context.getString(text, label), android.widget.Toast.LENGTH_LONG).show()
    }

    /** Making split views and peek views from cards (RecentsSplitActions.kt). */
    private val splitActions = RecentsSplitActions(context, splitCoordinator, appScope, settings, object : RecentsSplitActions.Host {
        override fun open(card: RecentsCard) = this@RecentsViewModel.open(card)
        override fun popUp(card: RecentsCard) = this@RecentsViewModel.popUp(card)
        override suspend fun openNow(card: RecentsCard) = this@RecentsViewModel.openNow(card)
        override fun openSingleTask(task: OpenTask, app: AppItem?) = this@RecentsViewModel.openSingleTask(task, app)
    })

    fun openTogether(picked: List<RecentsCard>, thirdInSplit: Boolean, threeApp: Boolean = false) = splitActions.openTogether(picked, thirdInSplit, threeApp)
    fun addThird(pair: RecentsCard, third: RecentsCard) = splitActions.addThird(pair, third)
    fun replacePane(target: RecentsCard, paneIndex: Int, with: RecentsCard) = splitActions.replacePane(target, paneIndex, with)
    fun placeAtEdge(card: RecentsCard, edge: Int) = splitActions.placeAtEdge(card, edge)
    fun openAttached(main: RecentsCard, peek: RecentsCard, side: RecentsAttachedSide, peekFraction: Float, screen: android.graphics.Rect) =
        splitActions.openAttached(main, peek, side, peekFraction, screen)
    fun nativeSplitSelect(card: RecentsCard) = splitActions.nativeSplitSelect(card)
    fun nativeThreeAppSelect(card: RecentsCard) = splitActions.nativeThreeAppSelect(card)
    fun openPeekThree(picked: List<RecentsCard>, onTwo: (RecentsCard, RecentsCard) -> Unit) = splitActions.openPeekThree(picked, onTwo)
    fun peekSplit(card: RecentsCard, side: RecentsAttachedSide, screen: android.graphics.Rect, peekFraction: Float) =
        splitActions.peekSplit(card, side, screen, peekFraction)

    fun canSplit(): Boolean = SystemBridge.hasDump(context)

    fun recheckRoot() {
        viewModelScope.launch(Dispatchers.IO) { SystemBridge.rootAvailable(recheck = true) }
    }

    fun toggleMute(card: RecentsCard) {
        val pkgs = card.tasks.map { it.packageName }.filter { it.isNotBlank() }.toSet()
        if (pkgs.isEmpty()) return
        appScope.launch {
            val current = settingsRepository.mutedPackages()
            val muting = pkgs.none { it in current }
            settingsRepository.setMutedPackages(if (muting) current + pkgs else current - pkgs)
            withContext(Dispatchers.IO) {
                if (SystemBridge.rootAvailable()) {
                    val mode = if (muting) AppOpMode.IGNORE else AppOpMode.ALLOW
                    pkgs.forEach { p -> SystemBridge.setAppOp(p, AppOp.PLAY_AUDIO, mode) }
                }
            }
        }
    }

    private companion object {
        const val MEMORY_KEEP_MS = 30_000L
        const val NO_PICTURE_KEEP_MS = 20_000L
        /** How long the app takes to come to the front before Home is pressed, and to shrink after. */
        const val PIP_OPEN_MS = 600L
        const val PIP_CHECK_MS = 1_200L
        /** ActivityInfo.FLAG_SUPPORTS_PICTURE_IN_PICTURE (hidden). */
        const val FLAG_SUPPORTS_PIP = 0x400000
        /** Android's property for apps that allow several windows of themselves side by side. */
        const val MULTI_INSTANCE_PROPERTY = "android.window.PROPERTY_SUPPORTS_MULTI_INSTANCE_SYSTEM_UI"
    }
}
