package org.arkikeskus.launcher.data.root

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.hardware.HardwareBuffer
import java.io.File
import org.arkikeskus.launcher.model.catching

/**
 * Runs as root through `app_process` (see [RootTasks]), outside the app, so it may ask Android's
 * task manager for what only the system may do. Kept small and fixed:
 * - `remove-task <id>`: closes one app, as swiping its Recents card away does.
 * - `snapshots <dir> <id>...`: Android's own screenshot of each task (the picture the system
 *   Recents shows, from memory or disk), saved as `<dir>/<id>.jpg` for Folark to read.
 */
class RootMain {
    companion object {
        const val OK = "folark-ok"

        @JvmStatic
        fun main(args: Array<String>) {
            val result = catching {
                when (args.getOrNull(0)) {
                    "remove-task" -> {
                        val taskId = args.getOrNull(1)?.toIntOrNull() ?: error("no task")
                        if (removeTasksDirect(listOf(taskId)) == 1) OK else "not removed"
                    }
                    "remove-tasks" -> "$OK ${removeTasksDirect(args.drop(1).mapNotNull { it.toIntOrNull() })}"
                    "snapshots" -> {
                        val dir = File(args.getOrNull(1) ?: error("no dir"))
                        dir.mkdirs()
                        var saved = 0
                        for (id in args.drop(2).mapNotNull { it.toIntOrNull() }) {
                            val ok = catching { saveSnapshot(id, File(dir, "$id.jpg")) }
                                .onFailure { System.err.println("task $id: ${it.javaClass.name}: ${it.message} ${(it.cause ?: it).stackTrace.take(3).joinToString(" | ")}") }
                                .getOrDefault(false)
                            if (ok) saved++ else System.err.println("task $id: no picture")
                        }
                        "$OK $saved"
                    }
                    else -> "unknown"
                }
            }.getOrElse { "error: ${it.javaClass.simpleName}" }
            println(result)
            System.exit(0)
        }

        private fun taskManager(): Any = Class.forName("android.app.ActivityTaskManager")
            .getMethod("getService")
            .invoke(null) ?: error("no task manager")

        /**
         * Where Android hands out task screenshots: the task manager itself (up to Android 16), or
         * the separate snapshot manager it gives out (`getTaskSnapshotManager()`, Android 17).
         */
        private fun snapshotSources(): List<Any> {
            val manager = taskManager()
            val sources = mutableListOf(manager)
            val getter = manager.javaClass.methods.firstOrNull { it.name == "getTaskSnapshotManager" && it.parameterTypes.isEmpty() }
            if (getter != null) {
                val got = catching { getter.invoke(manager) }.getOrNull()
                val service = if (got is android.os.IBinder) asInterface(got) else got
                if (service != null) sources.add(0, service)
            }
            return sources
        }

        /** An AIDL binder as its interface (`<descriptor>$Stub.asInterface`). */
        private fun asInterface(binder: android.os.IBinder): Any? = catching {
            val descriptor = binder.interfaceDescriptor ?: return null
            Class.forName("$descriptor\$Stub").getMethod("asInterface", android.os.IBinder::class.java).invoke(null, binder)
        }.getOrNull()

        /** What the last snapshot call threw, for helper.log. */
        @Volatile private var lastError: Throwable? = null

        /**
         * `getTaskSnapshot(taskId, isLowResolution, ...)` on whichever source has it: its parameters
         * differ between Android versions, so it is found by name and given the task, "small copy",
         * false for any further switch, 0 for any further number.
         */
        private fun snapshot(taskId: Int, lowRes: Boolean): Any? {
            snapshotViaManager(taskId, lowRes)?.let { return it }
            for (source in snapshotSources()) {
                val methods = source.javaClass.methods
                    .filter {
                        it.name.startsWith("getTaskSnapshot") && it.name != "getTaskSnapshotManager" &&
                            it.parameterTypes.firstOrNull() == Int::class.javaPrimitiveType
                    }
                    .sortedBy { it.parameterTypes.size }
                for (method in methods) {
                    var firstBoolean = true
                    val params: List<Any?> = method.parameterTypes.mapIndexed { i, type ->
                        when {
                            i == 0 -> taskId
                            type == Boolean::class.javaPrimitiveType -> (if (firstBoolean) lowRes else false).also { firstBoolean = false }
                            type == Int::class.javaPrimitiveType -> 0
                            type == Long::class.javaPrimitiveType -> 0L
                            else -> null
                        } as Any?
                    }
                    val result = catching { method.invoke(source, *params.toTypedArray()) }
                        .onFailure { lastError = (it as? java.lang.reflect.InvocationTargetException)?.targetException ?: it }
                        .getOrNull()
                    if (result != null) return result
                }
            }
            return null
        }

        /**
         * Android 17's own way, as the system launcher does it: `TaskSnapshotManager.getInstance()`
         * hands out the saved screenshot for a retrieve flag made from "small copy"
         * (`convertRetrieveFlag`); the raw service call wants a valid resolution, and a plain 0 is
         * refused ("Invalidate resolution=0"). When Android has none saved (an app opened since the
         * reboot that never went to the background), a fresh one is taken (`takeTaskSnapshot`).
         * Null before Android 17, where this class doesn't exist.
         */
        private fun snapshotViaManager(taskId: Int, lowRes: Boolean): Any? {
            val type = catching { Class.forName("android.window.TaskSnapshotManager") }.getOrNull() ?: return null
            return catching {
                val manager = type.getMethod("getInstance").invoke(null)
                val flag = type.getMethod("convertRetrieveFlag", Boolean::class.javaPrimitiveType).invoke(null, lowRes) as Int
                type.getMethod("getTaskSnapshot", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                    .invoke(manager, taskId, flag)
                    ?: type.getMethod("takeTaskSnapshot", Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
                        .invoke(manager, taskId, false)
            }.onFailure { lastError = (it as? java.lang.reflect.InvocationTargetException)?.targetException ?: it }
                .getOrNull()
        }

        /** The snapshot methods each source offers, for helper.log. */
        private fun describeSources(): String = snapshotSources().joinToString(" ; ") { source ->
            source.javaClass.name + ": " + source.javaClass.methods
                .filter { it.name.contains("Snapshot") }
                .joinToString { m -> m.name + m.parameterTypes.joinToString(",", "(", ")") { it.simpleName } }
        }

        private fun saveSnapshot(taskId: Int, out: File): Boolean {
            // Thumbnails: at most 720 px tall is plenty.
            val scaled = bitmapOf(taskId, MAX_EDGE, report = true) ?: return false
            out.outputStream().use { scaled.compress(Bitmap.CompressFormat.JPEG, 82, it) }
            out.setReadable(true, false)
            return true
        }

        /**
         * Task [taskId]'s picture as a software bitmap at most [maxEdge] tall, or null. Works in any
         * process that may read task pictures: this root helper, or Folark itself while it holds
         * READ_FRAME_BUFFER (no helper start, no root, no JPEG round trip).
         */
        @JvmStatic
        fun bitmapOf(taskId: Int, maxEdge: Int, report: Boolean = false): Bitmap? {
            val snap = snapshot(taskId, lowRes = true) ?: snapshot(taskId, lowRes = false)
            if (snap == null) {
                if (report) System.err.println("task $taskId: Android has no snapshot. Last error: $lastError. Sources: " + describeSources())
                return null
            }
            val hardware = try {
                wrap(snap) ?: return null.also { if (report) System.err.println("task $taskId: snapshot (${snap.javaClass.name}) has no picture") }
            } finally {
                // Android 17: the snapshot holds its picture until told to let go.
                catching { snap.javaClass.getMethod("closeBuffer").invoke(snap) }
            }
            val bitmap = hardware.copy(Bitmap.Config.ARGB_8888, false)
                ?: return null.also { if (report) System.err.println("task $taskId: can't copy the hardware bitmap") }
            if (bitmap.height <= maxEdge) return bitmap
            val scaled = Bitmap.createScaledBitmap(bitmap, bitmap.width * maxEdge / bitmap.height, maxEdge, true)
            if (scaled !== bitmap) bitmap.recycle()
            return scaled
        }

        /** Closes [ids] through the task manager; how many went. This root helper, or Folark with REMOVE_TASKS. */
        @JvmStatic
        fun removeTasksDirect(ids: List<Int>): Int {
            val manager = taskManager()
            val remove = manager.javaClass.getMethod("removeTask", Int::class.javaPrimitiveType)
            return ids.count { id -> catching { remove.invoke(manager, id) == true }.getOrDefault(false) }
        }

        /**
         * The snapshot's picture as a (hardware) bitmap: `wrapToBitmap()` on Android 17 (where
         * `getHardwareBuffer()` stays empty), the hardware buffer before that.
         */
        private fun wrap(snap: Any): Bitmap? {
            catching { snap.javaClass.getMethod("wrapToBitmap").invoke(snap) as? Bitmap }.getOrNull()?.let { return it }
            val buffer = catching { snap.javaClass.getMethod("getHardwareBuffer").invoke(snap) as? HardwareBuffer }.getOrNull()
                ?: return null
            val space = catching { snap.javaClass.getMethod("getColorSpace").invoke(snap) as? ColorSpace }.getOrNull()
                ?: ColorSpace.get(ColorSpace.Named.SRGB)
            return Bitmap.wrapHardwareBuffer(buffer, space)
        }

        private const val MAX_EDGE = 720
    }
}
