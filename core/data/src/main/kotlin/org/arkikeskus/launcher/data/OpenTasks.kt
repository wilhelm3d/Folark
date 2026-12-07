package org.arkikeskus.launcher.data

import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.conflate
import org.arkikeskus.launcher.model.catching

/** An app that is open now, as Android's list of recent tasks has it. */
data class OpenTask(
    val taskId: Int,
    val packageName: String,
    /** The task's main activity, when Android printed it. */
    val className: String?,
    val userId: Int,
    /** How long ago it was last in front, in ms (null when Android didn't say). */
    val inactiveMs: Long?,
    /** "fullscreen", "multi-window" (split), "freeform" (pop-up), or null. */
    val windowingMode: String?,
    /** Where the task sits on screen (left, top, right, bottom) as Android last laid it out, or null. */
    val bounds: List<Int>? = null,
)

/**
 * Reads Android's list of recent tasks (`dumpsys activity recents`, allowed by the one-time DUMP
 * grant) into [OpenTask]s, newest first. Only ordinary app tasks: home, Recents and Folark itself
 * are left out.
 */
object OpenTasks {

    /**
     * The open apps, newest first; null without the DUMP grant (or when Android refused).
     * Read straight from Android's task service when Folark may see every task there (checked once
     * against the text dump, see [InProcessTasks]); the dump stays the fallback.
     */
    fun list(context: android.content.Context): List<OpenTask>? {
        InProcessTasks.list(context)?.let { return it }
        return listFromDump(context)
    }

    /**
     * Fires once at start and again whenever Android's task list changes (an app opened, moved,
     * closed), conflated. Without the listener (no grant, or Android refused) it ticks every
     * [FALLBACK_POLL_MS] instead, as the widgets did before.
     */
    val changes: kotlinx.coroutines.flow.Flow<Unit> = kotlinx.coroutines.flow.callbackFlow {
        trySend(Unit)
        val listener = catching {
            object : android.app.TaskStackListener() {
                override fun onTaskStackChanged() { trySend(Unit) }
                override fun onTaskRemoved(taskId: Int) { trySend(Unit) }
            }
        }.getOrNull()
        val registered = listener != null && InProcessTasks.listen(listener, register = true)
        if (!registered) {
            while (true) {
                kotlinx.coroutines.delay(FALLBACK_POLL_MS)
                trySend(Unit)
            }
        }
        awaitClose { InProcessTasks.listen(listener!!, register = false) }
    }.conflate()

    private const val FALLBACK_POLL_MS = 4_000L

    internal fun listFromDump(context: android.content.Context): List<OpenTask>? {
        val text = ShellSplit.dump(context, arrayOf("recents")) ?: return null
        val tasks = parse(text, context.packageName)
        val problem = formatProblem(text, tasks)
        if (problem != null && formatProblem == null) {
            android.util.Log.w("OpenTasks", "dumpsys activity recents not understood: $problem")
        }
        formatProblem = problem
        return tasks
    }

    /**
     * Why the last read of the task list looked unreadable (Android printed tasks in a form this
     * parser doesn't know, e.g. after a system update), or null when it read fine. An empty list
     * with a problem set means "can't tell", not "nothing open". Shown in Recents and in
     * Settings ▸ Recents ▸ Check split screen.
     */
    @Volatile
    var formatProblem: String? = null
        private set

    /** Pure check, for tests: tasks are in [text] but [parsed] found none of them. */
    fun formatProblem(text: String, parsed: List<OpenTask>): String? {
        if (parsed.isNotEmpty()) return null
        val blocks = text.lineSequence().count { it.contains("Recent #") }
        val taskLines = TASK_ID.findAll(text).count() + TASK_ID_FIELD.findAll(text).count()
        return when {
            // "Recent #" blocks whose task id, type or package can't be read. Blocks that are all
            // home/Recents (type≠standard) or Folark itself are a real empty list, not a problem.
            blocks > 0 && text.lineSequence().filter { it.contains("Recent #") }
                .none { TASK_ID.containsMatchIn(it) || TYPE.containsMatchIn(it) } ->
                "$blocks task entries without a readable id or type"
            blocks == 0 && taskLines > 0 -> "$taskLines tasks listed, but no \"Recent #\" entries"
            else -> null
        }
    }

    /**
     * The activity in front right now ("package/class"), from Android's activity list; null
     * without the DUMP grant or when it can't be told.
     */
    fun topResumed(context: android.content.Context): String? {
        val text = ShellSplit.dump(context, arrayOf("activities")) ?: return null
        val m = TOP_RESUMED.find(text) ?: return null
        val pkg = m.groupValues[1]
        val cls = m.groupValues[2].let { if (it.startsWith(".")) pkg + it else it }
        return "$pkg/$cls"
    }

    /** Pure parsing, for tests. */
    fun parse(text: String, ownPackage: String): List<OpenTask> {
        val out = LinkedHashMap<Int, OpenTask>()
        var current: TaskBuilder? = null

        fun flush() {
            current?.build(ownPackage)?.let { task ->
                out.putIfAbsent(task.taskId, task)
            }
        }

        for (line in text.lineSequence()) {
            if (line.contains("Recent #")) {
                flush()
                current = TaskBuilder().apply { feedHeader(line) }
            } else {
                current?.feedLine(line)
            }
        }
        flush()

        return out.values.toList()
    }

    private class TaskBuilder {
        var isStandardType = true
        var taskId: Int? = null
        var userId: Int? = null
        var affinityPkg: String? = null
        var component: String? = null
        var windowingMode: String? = null
        var bounds: List<Int>? = null
        var inactiveMs: Long? = null

        fun feedHeader(header: String) {
            feedLine(header)
            val type = TYPE.find(header)?.groupValues?.get(1)
            if (type != null && type != "standard") {
                isStandardType = false
                return
            }
            if (taskId == null) {
                taskId = TASK_ID.find(header)?.groupValues?.get(1)?.toIntOrNull()
            }
            if (userId == null) {
                userId = USER.find(header)?.groupValues?.get(1)?.toIntOrNull()
            }
            if (affinityPkg == null) {
                affinityPkg = AFFINITY.find(header)?.groupValues?.get(1)
            }
            if (windowingMode == null) {
                windowingMode = MODE.find(header)?.groupValues?.get(1)
            }
        }

        fun feedLine(line: String) {
            if (!isStandardType) return
            if (taskId == null && line.contains("taskId=")) {
                taskId = TASK_ID_FIELD.find(line)?.groupValues?.get(1)?.toIntOrNull()
            }
            if (component == null) {
                if (line.contains("mActivityComponent=")) {
                    component = COMPONENT.find(line)?.groupValues?.get(1)
                } else if (line.contains("realActivity=")) {
                    component = REAL_ACTIVITY.find(line)?.groupValues?.get(1)
                } else if (line.contains("cmp=")) {
                    component = INTENT_CMP.find(line)?.groupValues?.get(1)
                }
            }
            if (userId == null && line.contains("userId=")) {
                userId = USER_FIELD.find(line)?.groupValues?.get(1)?.toIntOrNull()
            }
            if (bounds == null && line.contains("mBounds=Rect")) {
                bounds = BOUNDS.find(line)?.groupValues?.drop(1)?.mapNotNull { it.toIntOrNull() }?.takeIf { it.size == 4 }
            }
            if (inactiveMs == null && line.contains("inactive for")) {
                inactiveMs = parseInactive(line)
            }
            if (windowingMode == null && (line.contains("WindowingMode=") || line.contains("winMode=") || line.contains("mode="))) {
                windowingMode = (WINDOWING_MODE_FIELD.find(line) ?: MODE.find(line))?.groupValues?.get(1)
            }
        }

        fun build(ownPackage: String): OpenTask? {
            if (!isStandardType) return null
            val id = taskId ?: return null
            val comp = component
            val pkg = comp?.substringBefore('/') ?: affinityPkg ?: return null
            if (pkg == ownPackage) return null
            val cls = comp?.substringAfter('/', "")?.takeIf { it.isNotEmpty() }?.let {
                if (it.startsWith(".")) pkg + it else it
            }
            return OpenTask(
                taskId = id,
                packageName = pkg,
                className = cls,
                userId = userId ?: 0,
                inactiveMs = inactiveMs,
                windowingMode = windowingMode,
                bounds = bounds,
            )
        }
    }

    /** "lastActiveTime=123 (inactive for 42s)" → 42 000 ms. */
    private fun parseInactive(line: String): Long? {
        val m = INACTIVE.find(line) ?: return null
        val value = m.groupValues[1].toLongOrNull() ?: return null
        return when (m.groupValues[2]) {
            "ms" -> value
            "s" -> value * 1_000
            "m" -> value * 60_000
            "h" -> value * 3_600_000
            "d" -> value * 86_400_000
            else -> value * 1_000
        }
    }

    private val TOP_RESUMED = Regex("""(?:topResumedActivity|ResumedActivity)\s*[=:]\s*ActivityRecord\{\S+ u\d+ ([\w.]+)/([\w.$]+)""")
    private val TASK_ID = Regex("""Task\{\S+ #(\d+)""")
    private val TASK_ID_FIELD = Regex("""\btaskId=(\d+)""")
    private val TYPE = Regex("""\btype=(\w+)""")
    private val MODE = Regex("""\bmode=([\w-]+)""")
    private val WINDOWING_MODE_FIELD = Regex("""\b(?:mWindowingMode|windowingMode|winMode)=([\w-]+)""")
    private val USER = Regex("""\bU=(\d+)""")
    private val USER_FIELD = Regex("""\buserId=(\d+)""")
    private val AFFINITY = Regex("""\bA=\d+:([\w.]+)""")
    private val COMPONENT = Regex("""mActivityComponent=([\w.]+/[\w.$]+)""")
    private val REAL_ACTIVITY = Regex("""realActivity=\{?([\w.]+/[\w.$]+)""")
    private val INTENT_CMP = Regex("""\bcmp=([\w.]+/[\w.$]+)""")
    /** A task's laid-out bounds in its configuration: `mBounds=Rect(0, 0 - 600, 2000)`. */
    private val BOUNDS = Regex("""mBounds=Rect\((-?\d+), (-?\d+) - (-?\d+), (-?\d+)\)""")
    private val INACTIVE = Regex("""inactive for (\d+)(ms|s|m|h|d)?""")
}
