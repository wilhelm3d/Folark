package org.arkikeskus.launcher.data

import org.arkikeskus.launcher.system.value
import org.arkikeskus.launcher.system.SystemBridge
import android.content.Context
import org.arkikeskus.launcher.data.root.RootShell
import org.arkikeskus.launcher.data.root.RootTasks
import org.arkikeskus.launcher.model.catching

/**
 * Settings ▸ Recents ▸ Check screenshots: every step of getting an app's screenshot, and what each
 * one answered, as text to read or copy. It lives here, not with [RootTasks], because it also asks
 * for the open apps ([OpenTasks]).
 */
object ScreenshotCheck {

    /** The report. Blocking: call off the main thread. */
    fun run(context: Context): String = buildString {
        appendLine("Folark screenshot check")
        appendLine("Root switch (Settings ▸ Root): " + if (RootShell.enabled) "on" else "OFF")
        val rootOk = SystemBridge.rootAvailable(recheck = true)
        appendLine("1. Root: " + if (rootOk) "yes" else "NO (su refused or missing)")
        appendLine("   id: " + (SystemBridge.rootIdentity().value ?: "-"))
        val tasks = SystemBridge.openTasks(context).value
        if (tasks == null) {
            appendLine("2. Open apps: CAN'T READ (no DUMP grant)")
            return@buildString
        }
        appendLine("2. Open apps: ${tasks.size}")
        tasks.take(4).forEach { appendLine("   #${it.taskId} ${it.packageName} user ${it.userId}") }
        if (!rootOk) return@buildString
        val first = tasks.firstOrNull() ?: return@buildString
        appendLine("3. Folder /data/system_ce/${first.userId}/snapshots:")
        val listing = SystemBridge.taskPictureFolder(first.userId, first.taskId).value
        appendLine(listing?.trimEnd()?.prependIndent("   ") ?: "   (no answer)")
        val file = SystemBridge.taskPicture(first.taskId, first.userId).value
        appendLine("4. File for #${first.taskId}: " + (file?.let { "${it.size} bytes" } ?: "none"))
        val fromSystem = SystemBridge.taskPicturesFromSystem(context, listOf(first.taskId)).value.orEmpty()
        appendLine("5. From the task manager: " + (fromSystem[first.taskId]?.let { "${it.size} bytes" } ?: "none"))
        val log = catching { java.io.File(java.io.File(context.cacheDir, "recents_shots"), "helper.log").readText() }.getOrNull()
        if (!log.isNullOrBlank()) appendLine("   helper said:\n" + log.trim().lines().take(12).joinToString("\n") { "   $it" })
        val decoded = (file ?: fromSystem[first.taskId])?.let {
            android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size)
        }
        appendLine("6. Picture: " + (decoded?.let { "${it.width}×${it.height}" } ?: "can't be read"))
    }
}
