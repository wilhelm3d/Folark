package org.arkikeskus.launcher.data

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import org.arkikeskus.launcher.model.catching

/**
 * Android's recent tasks read straight from its task service in Folark's own process, instead of
 * running and parsing `dumpsys activity recents` every time.
 *
 * Android only hands every task to a caller it trusts (the system Recents or REAL_GET_TASKS);
 * anyone else silently gets just their own tasks, which would look like "nothing open". So the
 * first read is checked against the text dump: only when both name the same tasks is this path
 * used from then on. Any error or mismatch falls back to the dump for the rest of the process.
 */
internal object InProcessTasks {

    /** null = not checked yet, true = matches the dump, false = use the dump. */
    @Volatile
    private var trusted: Boolean? = null

    @Volatile
    private var mismatches = 0

    fun list(context: Context): List<OpenTask>? {
        if (trusted == false) return null
        val own = catching { read(context) }.getOrNull()
        if (own == null) {
            trusted = false
            return null
        }
        if (trusted == null) {
            val dump = OpenTasks.listFromDump(context) ?: return null
            // Two empty lists prove nothing (an untrusted caller also sees none): decide only once
            // something is open. A list that changed between the two reads gets a few more tries.
            if (dump.isEmpty()) return dump
            val same = own.map { it.taskId }.toSet() == dump.map { it.taskId }.toSet()
            if (same) {
                trusted = true
                android.util.Log.i(TAG, "task list read in process from now on (${own.size} tasks)")
            } else if (++mismatches >= MAX_MISMATCHES) {
                trusted = false
                android.util.Log.i(TAG, "task list differs from dump (${own.size} vs ${dump.size}); using dump")
            }
            return dump
        }
        return own
    }

    /** Registers or removes [listener] with Android's task service; whether that worked. */
    fun listen(listener: Any, register: Boolean): Boolean = catching {
        val service = service()
        val name = if (register) "registerTaskStackListener" else "unregisterTaskStackListener"
        val method = service.javaClass.methods.first { it.name == name && it.parameterTypes.size == 1 }
        method.invoke(service, listener)
        true
    }.getOrDefault(false)

    private fun service(): Any = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)!!

    /** The standard (ordinary app) tasks, newest first, without Folark's own. */
    private fun read(context: Context): List<OpenTask> {
        val service = service()
        val method = service.javaClass.getMethod(
            "getRecentTasks", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
        )
        val user = android.os.Process.myUserHandle().hashCode()
        val slice = method.invoke(service, MAX_TASKS, RECENT_WITH_EXCLUDED, user) ?: error("no answer")
        val items = slice.javaClass.getMethod("getList").invoke(slice) as List<*>
        val now = SystemClock.elapsedRealtime()
        val out = LinkedHashMap<Int, OpenTask>()
        for (info in items) {
            info ?: continue
            if (activityType(info) != ACTIVITY_TYPE_STANDARD) continue
            val taskId = field<Int>(info, "taskId") ?: continue
            val component = field<ComponentName>(info, "realActivity")
                ?: field<Intent>(info, "baseIntent")?.component
                ?: field<ComponentName>(info, "baseActivity")
                ?: continue
            if (component.packageName == context.packageName) continue
            val window = field<Any>(field<Any>(info, "configuration") ?: Any(), "windowConfiguration")
            val bounds = window?.let { catching { it.javaClass.getMethod("getBounds").invoke(it) as Rect }.getOrNull() }
            val lastActive = field<Long>(info, "lastActiveTime")
            out.putIfAbsent(
                taskId,
                OpenTask(
                    taskId = taskId,
                    packageName = component.packageName,
                    className = component.className,
                    userId = field<Int>(info, "userId") ?: user,
                    inactiveMs = lastActive?.takeIf { it > 0 }?.let { (now - it).coerceAtLeast(0) },
                    windowingMode = windowingMode(info),
                    bounds = bounds?.let { listOf(it.left, it.top, it.right, it.bottom) },
                ),
            )
        }
        return out.values.toList()
    }

    private fun activityType(info: Any): Int? =
        catching { info.javaClass.getMethod("getActivityType").invoke(info) as Int }.getOrNull()
            ?: field<Int>(info, "topActivityType")

    /** The names `dumpsys` prints (WindowConfiguration.windowingModeToString). */
    private fun windowingMode(info: Any): String? {
        val mode = catching { info.javaClass.getMethod("getWindowingMode").invoke(info) as Int }.getOrNull() ?: return null
        return when (mode) {
            1 -> "fullscreen"
            2 -> "pinned"
            5 -> "freeform"
            6 -> "multi-window"
            else -> null
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> field(target: Any, name: String): T? = catching {
        var type: Class<*>? = target.javaClass
        while (type != null) {
            val f = type.declaredFields.firstOrNull { it.name == name }
            if (f != null) {
                f.isAccessible = true
                return@catching f.get(target) as T?
            }
            type = type.superclass
        }
        null
    }.getOrNull()

    private const val TAG = "OpenTasks"
    private const val MAX_TASKS = 100
    private const val MAX_MISMATCHES = 3
    private const val RECENT_WITH_EXCLUDED = 0x0001
    private const val ACTIVITY_TYPE_STANDARD = 1
}
