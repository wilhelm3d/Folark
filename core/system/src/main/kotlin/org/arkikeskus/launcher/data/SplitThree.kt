package org.arkikeskus.launcher.data

import android.app.BroadcastOptions
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.content.Intent
import android.os.Process
import android.os.UserHandle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import org.arkikeskus.launcher.model.catching

/**
 * Real three-app split screen, asked of Folark's Vector module in SystemUI (its SplitThreeHook):
 * with two apps in split screen, a third joins them as a third pane. Folark sends a request to
 * SystemUI (Android tells SystemUI it came from Folark), SystemUI answers through Folark's
 * RecentsHookState provider, and [addThird] returns whether it worked — false whenever the module
 * isn't there, so callers fall back to a floating window.
 */
object SplitThree {
    const val ACTION = "org.arkikeskus.launcher.action.SPLIT_THIRD"
    const val EXTRA_REQUEST = "request"
    const val EXTRA_TASK = "task"
    const val EXTRA_INTENT = "intent"
    const val EXTRA_USER_ID = "user"
    const val EXTRA_OK = "ok"
    /** Why System UI turned a request down (the module's error), for the split screen check. */
    const val EXTRA_DETAIL = "detail"
    /** A split layout to switch to, by WM Shell's snap position (see the SNAP_* values). */
    const val EXTRA_SNAP = "snap"
    /** Native split-select: 1 = two-app picker (startTaskWithSelectRequest), 2 = three-app select. */
    const val EXTRA_SELECT = "select"
    /** Two running tasks into split screen in one step (see [startSplitTasks]). */
    const val EXTRA_SPLIT_TASKS = "split_tasks"
    const val EXTRA_TASK_1 = "split_task_1"
    const val EXTRA_TASK_2 = "split_task_2"
    const val EXTRA_SPLIT_POSITION = "split_position"
    const val EXTRA_SNAP_POSITION = "split_snap_position"
    /** With [EXTRA_SNAP]: the snap is meant for this task as if it sat left / on top (the module
     *  turns it round when the task is on the other side). */
    const val EXTRA_SNAP_FOR_TASK = "snap_for_task"
    /** Asks for the split's current snap position (answered in [EXTRA_VALUE]), for [EXTRA_SNAP_FOR_TASK]. */
    const val EXTRA_QUERY_SNAP = "query_snap"
    /** A notification's (or any) PendingIntent beside a running task in one step (see [startIntentAndTask]). */
    const val EXTRA_INTENT_AND_TASK = "intent_and_task"
    /** A number that comes back with an answer. */
    const val EXTRA_VALUE = "value"
    /** The split index / position hint that goes with a select request. */
    const val EXTRA_POS = "pos"
    /** Attach the split listener (if it isn't) and send the split state now (see [SplitEvents]). */
    const val EXTRA_EVENTS = "events"

    /** WM Shell's split positions (SplitScreenConstants). */
    const val SPLIT_POSITION_LEFT = 0
    const val SPLIT_POSITION_RIGHT = 1

    /** The left (or top) app a third, the other two thirds (SNAP_TO_2_33_66). */
    const val SNAP_ONE_THIRD = 0
    /** Half and half. */
    const val SNAP_EVEN = 1
    /** The left (or top) app two thirds (SNAP_TO_2_66_33). */
    const val SNAP_TWO_THIRDS = 2
    /** Android's peek view: the left app 90%, the right one peeking in from the edge (SNAP_TO_2_90_10). */
    const val SNAP_PEEK_RIGHT = 3
    /** Android's peek view: the right app 90%, the left one peeking in from the edge (SNAP_TO_2_10_90). */
    const val SNAP_PEEK_LEFT = 4
    /**
     * Three apps, a third each (Motorola's SNAP_TO_3_33_33_33): both dividers to the even stops
     * of the three-app split showing now. Not a stop of the two-app divider.
     */
    const val SNAP_THREE_EVEN = 5
    /**
     * Three apps as peek view (Motorola's immersive three-app layout, SplitState 21): the middle
     * app big, a strip of each other one at the screen's edges.
     */
    const val SNAP_THREE_PEEK = 21

    /** Divider places in thousandths of the screen (one for two apps, two for three): an IntArray. */
    const val EXTRA_SNAP_FRACTIONS = "snap_fractions"

    /** Provider methods SystemUI calls on Folark: "ready" when it starts, "result" per request. */
    const val METHOD_READY = "split3_ready"
    const val METHOD_RESULT = "split3_result"

    /**
     * With [METHOD_READY]: when System UI started (wall clock) and how long the phone had been up
     * then. The module tries "ready" again until Folark hears it (after a boot, not before the first
     * unlock), so Folark's own clock at that moment says nothing about the start.
     */
    const val EXTRA_STARTED_AT = "started_at"
    const val EXTRA_SINCE_BOOT = "since_boot"

    private const val SYSTEMUI = "com.android.systemui"
    private const val READY_AT = "split3_ready_at"
    private const val READY_FOR_MS = 14L * 24 * 3600 * 1000
    private const val TIMEOUT_MS = 4_500L

    // Crash guard: a System UI start this soon after a request means the request most likely
    // brought System UI down; the module's split requests then pause until allowed again.
    private const val LAST_REQUEST_AT = "split3_last_request_at"
    private const val LAST_REQUEST_KIND = "split3_last_request_kind"
    private const val PAUSED_AT = "split3_paused_at"
    private const val PAUSED_AFTER = "split3_paused_after"
    private const val CRASH_WINDOW_MS = 15_000L
    /** A pause outlives System UI starts this soon after it (the same start announcing itself again). */
    private const val PAUSE_KEEP_MS = 2L * 60_000L
    /** System UI starting this soon after the phone booted is a restart, not a crash. */
    private const val BOOT_GRACE_MS = 3L * 60_000L
    private const val LAST_ANSWER = "split3_last_answer"
    private const val SIZES_HOLD = "split3_sizes_hold"

    private val waiting = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    private val values = ConcurrentHashMap<String, Int>()
    private val kinds = ConcurrentHashMap<String, String>()

    private fun prefs(context: Context) = context.getSharedPreferences(ModulePrefs.FILE, 0)

    /**
     * System UI (Folark's module there) has started, at [startedAt] with the phone up [sinceBoot]
     * ms then (null from a module older than these extras: now). True when it started right after
     * one of Folark's requests: the module's split requests are paused from now on ([paused]) and
     * the caller tells the person so.
     */
    fun onReady(context: Context, startedAt: Long? = null, sinceBoot: Long? = null): Boolean = catching {
        val p = prefs(context)
        val now = System.currentTimeMillis()
        val started = startedAt ?: now
        val lastAt = p.getLong(LAST_REQUEST_AT, 0L)
        val crashed = crashedOnStart(started, sinceBoot ?: android.os.SystemClock.elapsedRealtime(), lastAt)
        // A System UI start (a new module, say) gives the divider sizes a new chance. A request
        // sent after the start (to the System UI running now) stays for the next start's check.
        // The split check shows READY_AT as "System UI started", so it keeps the start, not now.
        val edit = p.edit().putLong(READY_AT, started).remove(SIZES_HOLD)
        if (lastAt <= started) edit.remove(LAST_REQUEST_AT)
        // Crashed: paused, so a request that brings System UI down can't do it over and over. A
        // clean start (System UI restarted by hand, a new module, the phone rebooted) ends an older
        // pause: the cause may well be fixed (a pause from the night before kept the split drawer's
        // sizes and the three-app split off all day).
        if (crashed) edit.putLong(PAUSED_AT, now).putString(PAUSED_AFTER, p.getString(LAST_REQUEST_KIND, null))
        // (Not a second "ready" from the same start, moments after the pause was set.)
        else if (now - p.getLong(PAUSED_AT, now) > PAUSE_KEEP_MS) edit.remove(PAUSED_AT).remove(PAUSED_AFTER)
        edit.apply()
        SplitEvents.onSystemUiRestart()
        // Requests the old System UI took with it fail now rather than at their timeout. A "ready"
        // that comes later than that was preceded by their timeout already; what waits then was
        // sent to the System UI running now, and gets its answer.
        if (now - started < TIMEOUT_MS) waiting.values.forEach { it.complete(false) }
        crashed
    }.getOrDefault(false)

    /**
     * Whether System UI starting at [startedAt] (the phone up [sinceBoot] ms then) means it crashed
     * on Folark's request sent at [lastRequestAt] (0: none). Only a start soon *after* a request
     * counts, and not one right after a boot: a restart (to load a new module, say) is no crash.
     */
    internal fun crashedOnStart(startedAt: Long, sinceBoot: Long, lastRequestAt: Long): Boolean =
        sinceBoot >= BOOT_GRACE_MS && lastRequestAt > 0L && startedAt - lastRequestAt in 0..CRASH_WINDOW_MS

    /** System UI's answer to request [request] ([value]: a number it sent back, if any). */
    fun onResult(context: Context, request: String?, outcome: SplitOutcome) {
        request ?: return
        val ok = outcome.ok
        val detail = outcome.detail
        if (outcome is SplitOutcome.Done && outcome.value != null) values[request] = outcome.value
        val kind = kinds[request]
        // A size that System UI moved straight back: this phone keeps 50/50 only (the split drawer
        // stops offering the others). A size that held says the opposite.
        if (kind == "snap" && snapRequests.remove(request) == true) {
            catching { prefs(context).edit().putBoolean(SIZES_HOLD, ok || detail?.contains("went back") != true).apply() }
        }
        kinds.remove(request)
        if (kind != null) {
            catching {
                prefs(context).edit()
                    // LAST_REQUEST_AT stays: WM Shell can still throw on its own thread after answering.
                    .putString(
                        LAST_ANSWER,
                        "$kind ${if (ok) "ok" else "failed"}" + (detail?.let { " ($it)" } ?: "") + " at ${System.currentTimeMillis()}",
                    )
                    .apply()
            }
        }
        waiting.remove(request)?.complete(ok)
    }

    /** The module is running in System UI (it said so since System UI last started, give or take). */
    fun running(context: Context): Boolean = catching {
        val at = prefs(context).getLong(READY_AT, 0L)
        at > 0L && System.currentTimeMillis() - at < READY_FOR_MS
    }.getOrDefault(false)

    /**
     * Whether the divider stays at 30 / 70 % on this phone: false once System UI moved it straight
     * back to half and half, true once one held; null until a size was tried.
     */
    fun sizesHold(context: Context): Boolean? = catching {
        val p = prefs(context)
        if (p.contains(SIZES_HOLD)) p.getBoolean(SIZES_HOLD, true) else null
    }.getOrNull()

    /** Snap requests to a size other than half and half, waiting for their answer. */
    private val snapRequests = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    /** The module can be asked: it is [running] and its requests aren't [paused]. */
    fun ready(context: Context): Boolean = running(context) && !paused(context)

    /** The module's requests are paused by the crash guard (System UI restarted right after one). */
    fun paused(context: Context): Boolean = pausedInfo(context) != null

    /** When the crash guard paused them, and after which request (for Settings), or null. */
    fun pausedInfo(context: Context): Pair<Long, String?>? = catching {
        val p = prefs(context)
        val at = p.getLong(PAUSED_AT, 0L)
        // A pause lasts until the phone restarts: one from before this boot no longer counts.
        val bootedAt = System.currentTimeMillis() - android.os.SystemClock.elapsedRealtime()
        if (at > bootedAt) at to p.getString(PAUSED_AFTER, null) else null
    }.getOrNull()

    /** Lets the module be asked again (Settings ▸ Recents ▸ Split screen). */
    fun resume(context: Context) {
        catching { prefs(context).edit().remove(PAUSED_AT).remove(PAUSED_AFTER).apply() }
    }

    /** System UI's last answer ("startTasks ok at <ms>"), for the split screen check. */
    fun lastAnswer(context: Context): String? = catching { prefs(context).getString(LAST_ANSWER, null) }.getOrNull()

    /** When the module last said it started in System UI (0: never). */
    fun readyAt(context: Context): Long = catching { prefs(context).getLong(READY_AT, 0L) }.getOrDefault(0L)

    /**
     * Asks the module to attach its split listener (if it isn't) and to send the split state now,
     * so [SplitEvents] goes [SplitEvents.live] without waiting for a change.
     */
    suspend fun requestEvents(context: Context): Boolean {
        if (!ready(context)) return false
        return send(context, kind = null) { putExtra(EXTRA_EVENTS, true) }
    }

    /**
     * With two apps in split screen (or about to be), adds a third as the third pane: the open task
     * [taskId], or else the app [component] (opened in the third pane). Only apps of this profile can
     * be opened by [component]. Suspends until SystemUI answers (a few seconds at most).
     */
    suspend fun addThird(
        context: Context,
        taskId: Int? = null,
        component: ComponentName? = null,
        user: UserHandle? = null,
    ): Boolean {
        if (taskId == null && component == null) return false
        if (taskId == null && user != null && user != Process.myUserHandle()) return false
        return send(context, "addThird") { request ->
            if (taskId != null) {
                putExtra(EXTRA_TASK, taskId)
            } else if (component != null) {
                val launch = Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LAUNCHER)
                    .setComponent(component)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                val pending = PendingIntent.getActivity(
                    context, request.hashCode(), launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
                putExtra(EXTRA_INTENT, pending).putExtra(EXTRA_USER_ID, Process.myUid() / PER_USER_RANGE)
            }
        }
    }

    /**
     * Switches the two-app split showing now (or about to) to [snap]: Android's own peek view
     * ([SNAP_PEEK_LEFT] / [SNAP_PEEK_RIGHT], one app pushed off the edge with a strip to tap) or
     * half and half ([SNAP_EVEN]) — as if the divider had been dragged there. False when the
     * module isn't running in SystemUI or the phone has no such layout.
     */
    suspend fun snap(context: Context, snap: Int, forTask: Int = -1): Boolean {
        return send(context, "snap") { request ->
            // Not half and half: its answer tells whether sizes hold here.
            if (snap != SNAP_EVEN && snap != SNAP_THREE_EVEN && snap != SNAP_THREE_PEEK) snapRequests[request] = true
            putExtra(EXTRA_SNAP, snap)
            if (forTask > 0) putExtra(EXTRA_SNAP_FOR_TASK, forTask)
        }
    }

    /**
     * The split showing now to the divider places [fractions] (thousandths of the screen from the
     * left / top): one for two apps, two for three. False without the module, or when the split
     * showing has a different number of apps.
     */
    suspend fun snapFractions(context: Context, fractions: List<Int>): Boolean {
        if (fractions.size !in 1..2) return false
        return send(context, "sizes") { putExtra(EXTRA_SNAP_FRACTIONS, fractions.toIntArray()) }
    }

    /**
     * The snap position the two-app split is at now, seen from [forTask] (as if it sat left / on
     * top), or null when the module can't tell (no split, [forTask] not in it, no module).
     */
    suspend fun currentSnap(context: Context, forTask: Int): Int? {
        if (forTask <= 0 || !ready(context)) return null
        var asked: String? = null
        val ok = send(context, kind = null) { request ->
            asked = request
            putExtra(EXTRA_QUERY_SNAP, true)
            putExtra(EXTRA_SNAP_FOR_TASK, forTask)
        }
        val value = asked?.let { values.remove(it) }
        return if (ok) value else null
    }

    /**
     * [intent] (a notification's tap action) into split screen beside the running task [taskId], in
     * one step (WM Shell's `startIntentAndTask`): the intent's app on [intentOnRight]'s side, half
     * and half. [userId] is the profile the intent belongs to.
     */
    suspend fun startIntentAndTask(context: Context, intent: PendingIntent, userId: Int, taskId: Int, intentOnRight: Boolean): Boolean {
        if (taskId <= 0) return false
        return send(context, "startIntentAndTask") {
            putExtra(EXTRA_INTENT_AND_TASK, true)
            putExtra(EXTRA_INTENT, intent)
            putExtra(EXTRA_USER_ID, userId)
            putExtra(EXTRA_TASK, taskId)
            putExtra(EXTRA_SPLIT_POSITION, if (intentOnRight) SPLIT_POSITION_RIGHT else SPLIT_POSITION_LEFT)
            putExtra(EXTRA_SNAP_POSITION, SNAP_EVEN)
        }
    }

    /** The snap for a scene's [layout] (AppPair.LAYOUT_*), for its first app as if it sat left / on top. */
    fun snapForLayout(layout: String): Int = when (layout) {
        org.arkikeskus.launcher.model.AppPair.LAYOUT_FIRST_THIRD -> SNAP_ONE_THIRD
        org.arkikeskus.launcher.model.AppPair.LAYOUT_FIRST_TWO_THIRDS -> SNAP_TWO_THIRDS
        org.arkikeskus.launcher.model.AppPair.LAYOUT_PEEK -> SNAP_PEEK_RIGHT
        else -> SNAP_EVEN
    }

    /** The other way round: a scene layout for a [snap] seen from its first app. */
    fun layoutForSnap(snap: Int?): String = when (snap) {
        SNAP_ONE_THIRD -> org.arkikeskus.launcher.model.AppPair.LAYOUT_FIRST_THIRD
        SNAP_TWO_THIRDS -> org.arkikeskus.launcher.model.AppPair.LAYOUT_FIRST_TWO_THIRDS
        SNAP_PEEK_RIGHT -> org.arkikeskus.launcher.model.AppPair.LAYOUT_PEEK
        else -> org.arkikeskus.launcher.model.AppPair.LAYOUT_EVEN
    }

    /**
     * Motorola's native two-app split-select: put [taskId] in split and let the system's own app
     * picker choose the other app. [index] is the side (0 left / 1 right). Returns false where the
     * module or the method isn't there.
     */
    suspend fun splitSelect(context: Context, taskId: Int, index: Int): Boolean {
        return send(context, "splitSelect") { putExtra(EXTRA_SELECT, 1); putExtra(EXTRA_TASK, taskId); putExtra(EXTRA_POS, index) }
    }

    /**
     * Two running tasks into split screen in one step (WM Shell's `startTasks`): [taskId1] on
     * [splitPosition] ([SPLIT_POSITION_LEFT] / [SPLIT_POSITION_RIGHT]), [taskId2] on the other side,
     * divided as [snapPosition] (a SNAP_* value). Both tasks must be running: with one missing,
     * Android would just open the other full screen, so this refuses instead.
     */
    suspend fun startSplitTasks(context: Context, taskId1: Int, taskId2: Int, splitPosition: Int, snapPosition: Int = SNAP_EVEN): Boolean {
        if (taskId1 <= 0 || taskId2 <= 0 || taskId1 == taskId2) return false
        return send(context, "startTasks") {
            putExtra(EXTRA_SPLIT_TASKS, true)
            putExtra(EXTRA_TASK_1, taskId1)
            putExtra(EXTRA_TASK_2, taskId2)
            putExtra(EXTRA_SPLIT_POSITION, splitPosition)
            putExtra(EXTRA_SNAP_POSITION, snapPosition)
        }
    }

    /**
     * Motorola's native three-app split-select (only while a split is showing): the system shows
     * its picker for the third app. [position] is the place hint (as Moto's gesture manager passes).
     */
    suspend fun selectThird(context: Context, position: Int): Boolean {
        return send(context, "selectThird") { putExtra(EXTRA_SELECT, 2); putExtra(EXTRA_POS, position) }
    }

    /**
     * Sends one request to SystemUI (Android shares Folark's identity with it) and waits for the
     * answer. A request that changes the split ([kind] set) is noted first, so the crash guard can
     * tell whether a System UI restart came right after it.
     */
    private suspend fun send(context: Context, kind: String?, fill: Intent.(request: String) -> Unit): Boolean {
        if (kind != null && paused(context)) return false
        val request = UUID.randomUUID().toString()
        val answer = CompletableDeferred<Boolean>()
        waiting[request] = answer
        if (kind != null) {
            kinds[request] = kind
            catching {
                prefs(context).edit().putLong(LAST_REQUEST_AT, System.currentTimeMillis()).putString(LAST_REQUEST_KIND, kind).apply()
            }
        }
        val intent = Intent(ACTION).setPackage(SYSTEMUI).putExtra(EXTRA_REQUEST, request)
        intent.fill(request)
        val sent = catching {
            val options = BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle()
            context.sendBroadcast(intent, null, options)
        }.isSuccess
        if (!sent) {
            waiting.remove(request)
            kinds.remove(request)
            return false
        }
        val ok = withTimeoutOrNull(TIMEOUT_MS) { answer.await() }
        waiting.remove(request)
        snapRequests.remove(request)
        if (ok == null) lastTimeoutAt = System.currentTimeMillis()
        // No answer at all: say so in the split check (line 9), not an old answer.
        if (ok == null && kinds.remove(request) != null) {
            catching {
                prefs(context).edit()
                    .putString(LAST_ANSWER, "$kind: no answer from System UI within ${TIMEOUT_MS / 1000.0} s at ${System.currentTimeMillis()}")
                    .apply()
            }
        }
        kinds.remove(request)
        // A number nobody reads (no caller asked) mustn't pile up.
        if (ok != true) values.remove(request)
        return ok == true
    }

    /**
     * When a request last went unanswered (System UI busy or gone), so [org.arkikeskus.launcher.system.SystemBridge]
     * can tell a timeout from a "no" without every request returning three states.
     */
    @Volatile var lastTimeoutAt = 0L
        private set

    /** UserHandle.PER_USER_RANGE: a uid's user is uid / 100000. */
    private const val PER_USER_RANGE = 100_000
}

/**
 * What the module answered to a split request: it worked (optionally with a number System UI sent
 * back, and a detail line) or it did not (with a detail). The wire format stays a binder bundle
 * ([EXTRA_OK]/[EXTRA_VALUE]/[EXTRA_DETAIL]); this types it in one place at each end of the bridge.
 */
sealed interface SplitOutcome {
    val ok: Boolean
    val detail: String?

    /** The request worked; [value] is a number the module sent back, when it sends one. */
    data class Done(val value: Int? = null, override val detail: String? = null) : SplitOutcome {
        override val ok = true
    }

    /** The request did not work ([detail] says why, shown in Settings ▸ Split screen ▸ module log). */
    data class Failed(override val detail: String? = null) : SplitOutcome {
        override val ok = false
    }

    companion object {
        /** Reads the module's answer bundle out of [SplitThree.onResult]'s extras. */
        fun from(extras: Bundle?): SplitOutcome =
            if (extras?.getBoolean(SplitThree.EXTRA_OK) == true) {
                Done(
                    value = extras.takeIf { it.containsKey(SplitThree.EXTRA_VALUE) }?.getInt(SplitThree.EXTRA_VALUE),
                    detail = extras.getString(SplitThree.EXTRA_DETAIL),
                )
            } else {
                Failed(extras?.getString(SplitThree.EXTRA_DETAIL))
            }
    }
}
