package org.arkikeskus.launcher.system

import android.accessibilityservice.AccessibilityService
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.view.View
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.arkikeskus.launcher.data.OpenTask
import org.arkikeskus.launcher.data.OpenTasks
import org.arkikeskus.launcher.data.ShellSplit
import org.arkikeskus.launcher.data.SplitThree
import org.arkikeskus.launcher.data.TaskSnapshot
import org.arkikeskus.launcher.data.root.RootFeatures
import org.arkikeskus.launcher.data.root.RootGrants
import org.arkikeskus.launcher.data.root.RootShell
import org.arkikeskus.launcher.data.root.RootTasks
import org.arkikeskus.launcher.data.root.ShellSafe
import org.arkikeskus.launcher.data.root.SystemTaskbar
import org.arkikeskus.launcher.data.root.SystemUpdates
import org.arkikeskus.launcher.model.RootMode
import org.arkikeskus.launcher.model.safeScope

/**
 * Every call Folark makes past an ordinary app's rights, in one typed place.
 *
 * Why one place: the same job (read the window list, move a task into split screen, lock the
 * screen) can be done several ways depending on what the phone has — Folark's module in System UI
 * ([Backend.HOOK]), root ([Backend.ROOT]), the DUMP grant ([Backend.DUMP]) or the accessibility
 * service ([Backend.ACCESSIBILITY]). Before, each caller picked its own way and its own fallback;
 * now each call here tries the back-ends that can do it, best first, and says in a [SystemResult]
 * which one did it or why none could. Settings ▸ Support ▸ System access reads [access].
 *
 * The back-ends themselves stay where they are ([ShellSplit], [OpenTasks] and [SplitThree] in this
 * module, the root helpers in `:core:root`); only this object and the back-ends call them. The repo
 * check `checkSystemCalls` keeps it that way.
 *
 * Timeouts: `dumpsys` reads give up after 5 s, root commands after their own limit (`RootShell`),
 * module requests after 4.5 s ([SystemResult.TimedOut]). Blocking functions say so: call them off
 * the main thread.
 */
object SystemBridge {

    // ------------------------------------------------------------------ what the phone has

    /** Folark holds the DUMP permission (`dumpsys` works in its own process). Cheap. */
    fun hasDump(context: Context): Boolean = ShellSplit.hasDump(context)

    /** Folark has usage access (the app in front, recent apps). Cheap. */
    fun hasUsageAccess(context: Context): Boolean = ShellSplit.hasUsageAccess(context)

    /** DUMP and usage access: the split commands and the window list work without root. Cheap. */
    fun dumpReady(context: Context): Boolean = ShellSplit.available(context)

    /**
     * Root answers (cached for a while; [recheck] asks again, [prompt] waits for the root manager's
     * question to be answered). Blocking the first time: off the main thread.
     */
    fun rootAvailable(recheck: Boolean = false, prompt: Boolean = false): Boolean =
        RootShell.available(recheck = recheck, prompt = prompt)

    /** The module in System UI can be asked now (running, not paused by the crash guard). */
    fun moduleReady(context: Context): Boolean = SplitThree.ready(context)

    /** The accessibility service is connected (registered by the service itself). */
    val accessibilityRunning: Boolean get() = accessibility != null

    /** The window list and split commands can run: DUMP, or else root. Blocking (may ask `su`). */
    fun canRunShell(context: Context): Boolean = ShellSplit.canRun(context)

    /** The adb line that gives the DUMP and usage grants, for the setup screens. */
    fun grantCommand(packageName: String): String = ShellSplit.grantCommand(packageName)

    /** One row per back-end for Settings ▸ Support ▸ System access. Blocking: off the main thread. */
    fun access(context: Context): SystemAccess = SystemAccess.read(context)

    /**
     * The accessibility service registers itself here when it connects and clears it when it goes,
     * so the bridge can use it without `:core:system` knowing the service class (it lives in the
     * taskbar feature, created by Android).
     */
    @Volatile
    var accessibility: AccessibilityBackend? = null

    // ------------------------------------------------------------------ the window list (DUMP > ROOT)

    /**
     * Which shell back-end runs a window-list read or split command: [via] when the caller (the
     * split engine the person chose) asks for one and it is there, else DUMP, else root.
     */
    private fun shell(context: Context, via: Backend?): Backend? = when (via) {
        Backend.ROOT -> Backend.ROOT.takeIf { rootAvailable() }
        Backend.DUMP -> Backend.DUMP.takeIf { hasDump(context) }
        null -> when {
            hasDump(context) -> Backend.DUMP
            rootAvailable() -> Backend.ROOT
            else -> null
        }
        else -> null
    }

    private const val NO_SHELL = "no DUMP grant and no root"

    /** One fresh read of what is open (tasks, the split and its stages). Blocking. */
    fun tasks(context: Context, via: Backend? = null): SystemResult<TaskSnapshot> {
        val b = shell(context, via) ?: return SystemResult.Unavailable(NO_SHELL)
        return ShellSplit.snapshot(context, root = b == Backend.ROOT).asResult(b, "window list not readable")
    }

    /** Like [tasks], reusing a read from the last moment (the same gesture). Blocking. */
    fun recentTasks(context: Context, via: Backend? = null): SystemResult<TaskSnapshot> {
        val b = shell(context, via) ?: return SystemResult.Unavailable(NO_SHELL)
        return ShellSplit.recent(context, root = b == Backend.ROOT).asResult(b, "window list not readable")
    }

    /** Forgets the cached read: something was just changed. */
    fun forgetTasks() = ShellSplit.forget()

    /** The front-most task of [packageName], from [read] or a fresh read. Blocking without [read]. */
    fun taskIdOf(context: Context, packageName: String, via: Backend? = null, read: TaskSnapshot? = null): Int? =
        (read ?: tasks(context, via).value)?.taskOf(packageName)?.id

    /** The apps of the split showing now (empty when none). Blocking without [read]. */
    fun splitTasks(context: Context, via: Backend? = null, read: TaskSnapshot? = null): List<ShellSplit.SplitTask> =
        (read ?: recentTasks(context, via).value)?.let { ShellSplit.splitTasks(context, read = it) }.orEmpty()

    /** Like [splitTasks], also while the split is hidden behind Recents or Home. */
    fun stagedSplitTasks(context: Context, via: Backend? = null, read: TaskSnapshot? = null): List<ShellSplit.SplitTask> =
        (read ?: recentTasks(context, via).value)?.let { ShellSplit.stagedSplitTasks(context, read = it) }.orEmpty()

    /** Every task in a split stage. */
    fun allStagedTaskIds(context: Context, via: Backend? = null, read: TaskSnapshot? = null): Set<Int> =
        (read ?: tasks(context, via).value)?.stagedIds.orEmpty()

    /** [taskId] is running and could be moved into split screen now. */
    fun isRunning(context: Context, taskId: Int, via: Backend? = null, read: TaskSnapshot? = null): Boolean =
        taskId > 0 && (read ?: tasks(context, via).value)?.isRunning(taskId) == true

    /** Open apps for Recents and the widgets (Android's own list in-process, else the `dumpsys` text). Blocking. */
    fun openTasks(context: Context): SystemResult<List<OpenTask>> =
        OpenTasks.list(context).asResult(Backend.DUMP, "open apps not readable")

    /** Ticks when the task list may have changed (Android's task listener; nothing without it). */
    val taskChanges: Flow<Unit> get() = OpenTasks.changes

    /** "package/class" of the activity in front, or null. Blocking. */
    fun topActivity(context: Context): String? = OpenTasks.topResumed(context)

    // ------------------------------------------------------------------ split commands (DUMP > ROOT)

    /** Moves running task [taskId] into split screen on the right ([right]) or left. Blocking. */
    fun moveToSide(context: Context, taskId: Int, right: Boolean, via: Backend? = null, read: TaskSnapshot? = null): SystemResult<Unit> {
        val b = shell(context, via) ?: return SystemResult.Unavailable(NO_SHELL)
        return ShellSplit.moveToSide(context, taskId, right, root = b == Backend.ROOT, read = read).asResult(b, "task not running")
    }

    /** Closes the split, keeping [keepTaskId] in front (-1: none); [wait]s until it is gone. Blocking. */
    fun exitSplit(context: Context, keepTaskId: Int, via: Backend? = null, read: TaskSnapshot? = null, wait: Boolean = true): SystemResult<Unit> {
        val b = shell(context, via) ?: return SystemResult.Unavailable(NO_SHELL)
        return ShellSplit.exitSplit(context, keepTaskId, root = b == Backend.ROOT, read = read, wait = wait).asResult(b, "split still open")
    }

    /** Swaps the two sides of the split. Blocking. */
    fun swapSides(context: Context, via: Backend? = null): SystemResult<Unit> {
        val b = shell(context, via) ?: return SystemResult.Unavailable(NO_SHELL)
        return ShellSplit.swapSides(context, root = b == Backend.ROOT).asResult(b)
    }

    /** Clears every task from Recents (WM Shell's own "clear all"). Blocking. */
    fun clearAllRecents(context: Context): SystemResult<Unit> {
        val b = shell(context, null) ?: return SystemResult.Unavailable(NO_SHELL)
        return ShellSplit.clearAllRecents(context, root = b == Backend.ROOT).asResult(b)
    }

    // ------------------------------------------------------------------ the module in System UI (HOOK)

    /** Runs a module request, or says why it can't: not running, paused by the crash guard, no answer. */
    private suspend fun module(context: Context, request: suspend () -> Boolean): SystemResult<Unit> {
        if (!SplitThree.running(context)) return SystemResult.Unavailable("module not running in System UI")
        if (SplitThree.paused(context)) return SystemResult.Unavailable("module paused after a System UI restart")
        val asked = System.currentTimeMillis()
        if (request()) return SystemResult.Done(Unit, Backend.HOOK)
        return if (SplitThree.lastTimeoutAt >= asked) SystemResult.TimedOut(Backend.HOOK)
        else SystemResult.Refused(Backend.HOOK, SplitThree.lastAnswer(context))
    }

    /** Asks the module to send split events now ([org.arkikeskus.launcher.data.SplitEvents]). */
    suspend fun requestSplitEvents(context: Context): SystemResult<Unit> = module(context) { SplitThree.requestEvents(context) }

    /** Adds a third app (a running task, or [component] to open) to the split. */
    suspend fun addThird(context: Context, taskId: Int? = null, component: ComponentName? = null, user: UserHandle? = null): SystemResult<Unit> =
        module(context) { SplitThree.addThird(context, taskId, component, user) }

    /** Moves the divider to [snap] (a SplitThree.SNAP_* layout). */
    suspend fun snap(context: Context, snap: Int, forTask: Int = -1): SystemResult<Unit> =
        module(context) { SplitThree.snap(context, snap, forTask) }

    /** Sets the three-app split's sizes. */
    suspend fun snapFractions(context: Context, fractions: List<Int>): SystemResult<Unit> =
        module(context) { SplitThree.snapFractions(context, fractions) }

    /** The layout of the split [forTask] is in (a SplitThree.SNAP_* value). */
    suspend fun currentSnap(context: Context, forTask: Int): SystemResult<Int> {
        if (!SplitThree.ready(context)) return SystemResult.Unavailable("module not ready")
        return SplitThree.currentSnap(context, forTask).asResult(Backend.HOOK, "no answer")
    }

    /** Opens [intent] beside running task [taskId] in one split. */
    suspend fun startIntentAndTask(context: Context, intent: PendingIntent, userId: Int, taskId: Int, intentOnRight: Boolean): SystemResult<Unit> =
        module(context) { SplitThree.startIntentAndTask(context, intent, userId, taskId, intentOnRight) }

    /** Starts System UI's own split selection with [taskId]. */
    suspend fun splitSelect(context: Context, taskId: Int, index: Int): SystemResult<Unit> =
        module(context) { SplitThree.splitSelect(context, taskId, index) }

    /** Puts two running tasks side by side in one step. */
    suspend fun startSplitTasks(context: Context, taskId1: Int, taskId2: Int, splitPosition: Int, snapPosition: Int = SplitThree.SNAP_EVEN): SystemResult<Unit> =
        module(context) { SplitThree.startSplitTasks(context, taskId1, taskId2, splitPosition, snapPosition) }

    /** Picks which pane the third app goes into. */
    suspend fun selectThird(context: Context, position: Int): SystemResult<Unit> =
        module(context) { SplitThree.selectThird(context, position) }

    // ------------------------------------------------------------------ the island's place in System UI (HOOK)

    /**
     * Whether the module in System UI has offered its island host ([SystemUiIsland]). Reading it
     * asks the module once when it hasn't (Folark started after System UI).
     */
    fun islandHostLinked(context: Context): StateFlow<Boolean> {
        SystemUiIsland.ask(context)
        return SystemUiIsland.linked
    }

    /**
     * Shows [content] at [bounds] (display pixels) on [displayId] in System UI's island window,
     * above the lock screen and the shade. [SystemResult.Unavailable] without the module's host:
     * the caller then uses its own window (accessibility or app overlay).
     */
    fun showIslandInSystemUi(context: Context, displayId: Int, bounds: Rect, content: (Context) -> View): SystemResult<Unit> =
        if (SystemUiIsland.show(context, displayId, bounds, content)) {
            SystemResult.Done(Unit, Backend.HOOK)
        } else {
            SystemResult.Unavailable("the module in System UI has not offered its island host")
        }

    /** Moves (or resizes) what [showIslandInSystemUi] put on [displayId]. */
    fun moveIslandInSystemUi(displayId: Int, bounds: Rect) = SystemUiIsland.move(displayId, bounds)

    /** Takes it away again. */
    fun hideIslandInSystemUi(displayId: Int) = SystemUiIsland.hide(displayId)

    /**
     * What uses the camera, microphone, location or screen now, and which app, from System UI's
     * privacy list (only the module can read it there), then each change. System UI is asked only
     * while this is collected: collect it only while the result is on screen.
     */
    fun privacyInUse(context: Context): Flow<SystemResult<List<PrivacyUse>>> = SystemUiIsland.privacy(context)

    // ------------------------------------------------------------------ tasks and apps (ROOT)

    private const val NO_ROOT = "no root"

    /** Folark may remove tasks itself (REMOVE_TASKS, given by root once). Cheap. */
    fun canRemoveTasks(context: Context): Boolean = RootTasks.canRemoveTasks(context)

    /** Removes [taskIds] from Recents, as swiping their cards away would. Blocking. */
    fun removeTasks(context: Context, taskIds: List<Int>): SystemResult<Unit> {
        if (!canRemoveTasks(context) && !rootAvailable()) return SystemResult.Unavailable(NO_ROOT)
        return RootTasks.removeTasks(context, taskIds).asResult(Backend.ROOT)
    }

    /** Stops [packageName] as Settings ▸ Force stop does. Blocking. */
    fun forceStop(packageName: String): SystemResult<Unit> {
        if (!rootAvailable()) return SystemResult.Unavailable(NO_ROOT)
        return RootTasks.forceStop(packageName).asResult(Backend.ROOT)
    }

    /** Memory in use by each of [packages], in kB. Blocking. */
    fun memoryKb(packages: Collection<String>): SystemResult<Map<String, Long>> {
        if (!rootAvailable()) return SystemResult.Unavailable(NO_ROOT)
        return SystemResult.Done(RootTasks.memoryKb(packages), Backend.ROOT)
    }

    /** Keeps [packages] in memory as far as Android allows; returns the ones newly exempted. Blocking. */
    fun keepInMemory(packages: Collection<String>): SystemResult<Set<String>> {
        if (!rootAvailable()) return SystemResult.Unavailable(NO_ROOT)
        return SystemResult.Done(RootTasks.protect(packages), Backend.ROOT)
    }

    /** Lets [packageName] go again ([exempted]: its battery exemption was Folark's). Blocking. */
    fun releaseFromMemory(packageName: String, exempted: Boolean) {
        if (rootAvailable()) RootTasks.unprotect(packageName, exempted)
    }

    /** The saved picture of task [taskId] (JPEG bytes). Blocking. */
    fun taskPicture(taskId: Int, userId: Int): SystemResult<ByteArray> {
        if (!rootAvailable()) return SystemResult.Unavailable(NO_ROOT)
        return RootTasks.snapshot(taskId, userId).asResult(Backend.ROOT, "no saved picture")
    }

    /** Pictures of [taskIds] straight from Android's task manager. Blocking. */
    fun taskPicturesFromSystem(context: Context, taskIds: List<Int>): SystemResult<Map<Int, ByteArray>> {
        if (!rootAvailable()) return SystemResult.Unavailable(NO_ROOT)
        return SystemResult.Done(RootTasks.snapshotsFromSystem(context, taskIds), Backend.ROOT)
    }

    /** Sets app-op [op] of [packageName] to [mode] ("allow", "ignore", …). Blocking. */
    fun setAppOp(packageName: String, op: AppOp, mode: AppOpMode): SystemResult<Unit> {
        if (!ShellSafe.isName(packageName)) return SystemResult.Refused(Backend.ROOT, "not a package name")
        if (!rootAvailable()) return SystemResult.Unavailable(NO_ROOT)
        return (RootShell.run("appops set $packageName ${op.name} ${mode.shell}") != null).asResult(Backend.ROOT)
    }

    /**
     * Writes Settings.Secure [key] through root (callers try their own WRITE_SECURE_SETTINGS first).
     * [key] and [value] are Folark's own fixed names: letters, digits, '_', '.', ','; null deletes.
     */
    fun putSecureSetting(key: String, value: String?): SystemResult<Unit> {
        val safe = Regex("""^[\w.,]+$""")
        if (!safe.matches(key) || (value != null && !safe.matches(value))) return SystemResult.Refused(Backend.ROOT, "unsafe value")
        if (!rootAvailable()) return SystemResult.Unavailable(NO_ROOT)
        val command = if (value == null) "settings delete secure $key" else "settings put secure $key $value"
        return (RootShell.run(command) != null).asResult(Backend.ROOT)
    }

    /**
     * Whether [importVectorPrefs] has yet to run, so the app starts no coroutine for it after
     * that. One file check.
     */
    fun vectorPrefsImportDue(context: Context): Boolean = VectorPrefsImport.due(context)

    /**
     * Once after the module moved to libxposed API 102: brings Folark's own small settings files
     * back from the folder Vector kept them in ([VectorPrefsImport]). Done(count) when it ran (or
     * had already run: 0); Unavailable without root, then it is tried again at the next start.
     * Blocking.
     */
    fun importVectorPrefs(context: Context): SystemResult<Int> {
        if (!VectorPrefsImport.due(context)) return SystemResult.Done(0, Backend.ROOT)
        if (!rootAvailable()) {
            android.util.Log.w("Folark", "no root for the one-time settings import; trying again at the next start")
            return SystemResult.Unavailable(NO_ROOT)
        }
        return VectorPrefsImport.run(context) { command -> RootShell.run(command) }.asResult(Backend.ROOT, "root did not answer")
    }

    // ------------------------------------------------------------------ System UI tools (ROOT)

    /** Restarts System UI (it comes back by itself in a few seconds). Blocking. */
    fun restartSystemUi(): SystemResult<Unit> {
        if (!rootAvailable(prompt = true)) return SystemResult.Unavailable(NO_ROOT)
        return (RootShell.run("killall com.android.systemui || pkill -f com.android.systemui; echo done", RESTART_TIMEOUT_MS)
            ?.contains("done") == true).asResult(Backend.ROOT)
    }

    /**
     * The module's last log lines ([tag]-prefixed), newest last: Android's log, else Vector's log
     * files. Empty when there are none. Blocking.
     */
    fun moduleLog(tag: String, maxLines: Int): SystemResult<String> {
        if (!ShellSafe.isName(tag.trimEnd(':')) || maxLines !in 1..5_000) return SystemResult.Refused(Backend.ROOT, "bad request")
        if (!rootAvailable(prompt = true)) return SystemResult.Unavailable(NO_ROOT)
        val fromLogcat = RootShell.run("logcat -d -v time -t 20000 2>/dev/null | grep -F '$tag' | tail -n $maxLines", LOG_TIMEOUT_MS)
            ?.trim().orEmpty()
        if (fromLogcat.isNotEmpty()) return SystemResult.Done(fromLogcat, Backend.ROOT)
        val fromFiles = RootShell.run(
            "for f in /data/adb/lspd/log/*.log /data/adb/lspd/log/*/*.log; do [ -f \"\$f\" ] && grep -hF '$tag' \"\$f\"; done 2>/dev/null | tail -n $maxLines",
            LOG_TIMEOUT_MS,
        )?.trim().orEmpty()
        return SystemResult.Done(fromFiles, Backend.ROOT)
    }

    /** The tail of Android's crash log (`logcat -b crash`). Blocking. */
    fun crashLog(): SystemResult<String> {
        if (!rootAvailable()) return SystemResult.Unavailable(NO_ROOT)
        return RootShell.run("logcat -b crash -d -v time 2>/dev/null | tail -n 400", CRASH_TIMEOUT_MS).asResult(Backend.ROOT)
    }

    /** `id` as root, for the screenshot check. Blocking. */
    fun rootIdentity(): SystemResult<String> {
        if (!rootAvailable()) return SystemResult.Unavailable(NO_ROOT)
        return RootShell.run("id")?.trim().asResult(Backend.ROOT)
    }

    /** What lies in Android's task-picture folder of [userId] (for task [taskId]), for the screenshot check. Blocking. */
    fun taskPictureFolder(userId: Int, taskId: Int): SystemResult<String> {
        if (userId < 0 || taskId < 0) return SystemResult.Refused(Backend.ROOT, "bad request")
        if (!rootAvailable()) return SystemResult.Unavailable(NO_ROOT)
        val dir = "/data/system_ce/$userId/snapshots"
        return RootShell.run(
            "ls -la $dir 2>&1 | head -8; echo '   inside:'; find $dir -mindepth 2 -maxdepth 3 2>&1 | head -12; " +
                "echo \"   files for #$taskId:\"; find $dir -name '$taskId*' 2>&1 | head -6",
        ).asResult(Backend.ROOT)
    }

    // ------------------------------------------------------------------ grants and system switches (ROOT)

    /** Gives back grants root gave before, if Android dropped them (an update). Not blocking. */
    fun restoreGrants(context: Context, scope: CoroutineScope) = RootGrants.restoreIfNeeded(context, scope)

    /** Every grant Folark can use, in one go (onboarding). Blocking. */
    fun grantEverything(context: Context): RootGrants.Outcome = RootGrants.grantEverything(context)

    /** One grant ([RootGrants.DUMP] …). Blocking. */
    fun grant(context: Context, which: String): SystemResult<Unit> {
        if (!rootAvailable()) return SystemResult.Unavailable(NO_ROOT)
        return RootGrants.grant(context, which).asResult(Backend.ROOT)
    }

    /** Whether grant [which] is held (null: can't tell). Cheap. */
    fun granted(context: Context, which: String): Boolean? = RootGrants.granted(context, which)

    /** Makes Folark the home app. Blocking. */
    fun makeDefaultHome(context: Context): SystemResult<Unit> {
        if (!rootAvailable()) return SystemResult.Unavailable(NO_ROOT)
        return RootGrants.makeDefaultHome(context).asResult(Backend.ROOT)
    }

    /** Sets Motorola's own taskbar to [mode]. Blocking. */
    fun setSystemTaskbar(mode: Int): SystemResult<Unit> {
        if (!rootAvailable()) return SystemResult.Unavailable(NO_ROOT)
        return SystemTaskbar.apply(mode).asResult(Backend.ROOT)
    }

    /** Turns Motorola's system updates on or off. Blocking. */
    fun setSystemUpdates(context: Context, enable: Boolean): SystemResult<Unit> {
        if (!rootAvailable()) return SystemResult.Unavailable(NO_ROOT)
        return SystemUpdates.setEnabled(context, enable).asResult(Backend.ROOT)
    }

    /** Whether system updates may run now (reads app ops through root). Blocking. */
    fun systemUpdatesAllowed(context: Context): Boolean = SystemUpdates.allowed(context)

    // ------------------------------------------------------------------ keys and gestures (ACCESSIBILITY / ROOT)

    /** Locks the screen, Android's way or with root as Settings ▸ Root says. */
    fun lock(): Boolean = androidOrRoot(RootFeatures.lockMode, RootKey.LOCK) {
        accessibility?.globalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN) == true
    }

    /** Opens Android's own Recents. */
    fun openSystemRecents(): Boolean = androidOrRoot(RootFeatures.recentsMode, RootKey.RECENTS) {
        accessibility?.globalAction(AccessibilityService.GLOBAL_ACTION_RECENTS) == true
    }

    /** Back to the previous app: Recents twice, as a double press of the Recents key. */
    fun quickSwitch(): Boolean = androidOrRoot(RootFeatures.recentsMode, RootKey.QUICK_SWITCH) {
        val service = accessibility ?: return@androidOrRoot false
        if (!service.globalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)) return@androidOrRoot false
        main.postDelayed({ accessibility?.globalAction(AccessibilityService.GLOBAL_ACTION_RECENTS) }, QUICK_SWITCH_DELAY_MS)
        true
    }

    /** Pulls the notification shade down: [android] (the status bar service) or root. */
    fun expandNotifications(android: () -> Boolean): Boolean =
        androidOrRoot(RootFeatures.shadeMode, RootKey.EXPAND_NOTIFICATIONS, android)

    /** Home as the Home key does it (an app playing video goes into picture-in-picture). */
    fun goHome(): Boolean = accessibility?.globalAction(AccessibilityService.GLOBAL_ACTION_HOME) == true

    /** Android's own split-screen action with the app in front. */
    fun toggleSplitScreen(): Boolean = accessibility?.globalAction(AccessibilityService.GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN) == true

    /**
     * A finger's swipe from (x0, y0) to (x1, y1) over [durationMs]. Root's `input swipe` first (a
     * real touch: it catches the split divider reliably), the accessibility service's gesture as
     * the fallback (which only says it was dispatched). Blocking when root is used.
     */
    fun swipe(x0: Float, y0: Float, x1: Float, y1: Float, durationMs: Long): SystemResult<Unit> {
        if (rootAvailable()) {
            val byRoot = RootShell.run(
                "input swipe ${x0.toInt()} ${y0.toInt()} ${x1.toInt()} ${y1.toInt()} $durationMs",
            ) != null
            if (byRoot) return SystemResult.Done(Unit, Backend.ROOT)
        }
        val service = accessibility ?: return SystemResult.Unavailable("no root and no accessibility service")
        return service.swipe(x0, y0, x1, y1, durationMs).asResult(Backend.ACCESSIBILITY)
    }

    /**
     * Does something Android's way ([android]) or with root key [key], as Settings ▸ Root says:
     * OFF Android only; FALLBACK Android, root when that can't; ALWAYS root, Android when root
     * isn't there. Root runs off the main thread; true means done or on its way.
     */
    fun androidOrRoot(mode: RootMode, key: RootKey, android: () -> Boolean): Boolean {
        if (!RootShell.enabled || mode == RootMode.OFF) return android()
        if (RootShell.lastKnown == false && !RootShell.recheckDue()) return android()
        if (mode == RootMode.ALWAYS) {
            worker.launch {
                val ok = rootAvailable() && RootShell.run(key.command) != null
                if (!ok) main.post { android() }
            }
            return true
        }
        if (android()) return true
        worker.launch { if (rootAvailable()) RootShell.run(key.command) }
        return true
    }

    private val main = Handler(Looper.getMainLooper())

    /** Root keys and gestures: off the main thread, one shared pool, failures logged. */
    private val worker = safeScope(Dispatchers.IO)

    private const val QUICK_SWITCH_DELAY_MS = 320L
    private const val RESTART_TIMEOUT_MS = 8_000L
    private const val LOG_TIMEOUT_MS = 10_000L
    private const val CRASH_TIMEOUT_MS = 4_000L
}

/** Android's keys as root types them: fixed commands, nothing from outside goes in. */
enum class RootKey(val command: String) {
    LOCK("input keyevent 223"),
    RECENTS("input keyevent 187"),
    QUICK_SWITCH("input keyevent 187; sleep 0.32; input keyevent 187"),
    EXPAND_NOTIFICATIONS("cmd statusbar expand-notifications"),
}

/** The app ops Folark sets through root (their shell names). */
enum class AppOp { PLAY_AUDIO }

/** App-op modes as `appops set` writes them. */
enum class AppOpMode(val shell: String) { ALLOW("allow"), IGNORE("ignore") }

/**
 * What the bridge needs of the accessibility service. The service (in the taskbar feature, made by
 * Android) implements it and registers itself in [SystemBridge.accessibility] while connected.
 */
interface AccessibilityBackend {
    /** `performGlobalAction`. */
    fun globalAction(action: Int): Boolean

    /** A dispatched one-stroke gesture; true when Android took it. */
    fun swipe(x0: Float, y0: Float, x1: Float, y1: Float, durationMs: Long): Boolean
}
