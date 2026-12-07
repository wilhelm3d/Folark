package org.arkikeskus.launcher.data.root

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.arkikeskus.launcher.model.catching

/**
 * The pictures of open apps (task id → picture), one store for the whole process: Recents, the
 * Recents widget and the taskbar previews all read and fill it, so an app's picture is decoded and
 * held once instead of once per surface. Pictures are RGB_565 (no alpha needed, half the memory)
 * and at most [MAX_EDGE] px on the long side, sharp enough for the largest user (a Recents card).
 *
 * Capped in bytes; halved when Folark is hidden and emptied on low memory, so it never competes
 * with the app in front for RAM.
 */
object TaskPictures {

    /** Long side of a stored picture: a full Recents card on the inner display. */
    const val MAX_EDGE = 720

    private val cache = object : LruCache<Int, Bitmap>(budget()) {
        override fun sizeOf(key: Int, value: Bitmap): Int = value.allocationByteCount
    }

    private val _version = MutableStateFlow(0L)

    /** Goes up whenever a picture is added or removed, for surfaces that show them. */
    val version: StateFlow<Long> = _version.asStateFlow()

    @Volatile
    private var watching = false

    private fun bump() = _version.update { it + 1 }

    fun get(taskId: Int): Bitmap? = cache.get(taskId)

    fun snapshot(): Map<Int, Bitmap> = cache.snapshot()

    fun put(taskId: Int, picture: Bitmap) {
        cache.put(taskId, picture)
        bump()
    }

    fun remove(taskId: Int) {
        if (cache.remove(taskId) != null) bump()
    }

    /** Pictures of [ids] from Android's memory in this process (no root helper); the ids that got one. */
    fun loadInProcess(context: Context, ids: Collection<Int>): Set<Int> {
        watch(context)
        val got = RootTasks.snapshotsInProcess(context, ids, MAX_EDGE)
        for ((id, bitmap) in got) {
            val small = bitmap.copy(Bitmap.Config.RGB_565, false) ?: bitmap
            if (small !== bitmap) bitmap.recycle()
            put(id, small)
        }
        return got.keys
    }

    /** Android's saved pictures of [tasks] (task id → user id), read with root in one call. */
    fun loadSaved(context: Context, tasks: Map<Int, Int>): Set<Int> {
        watch(context)
        return store(RootTasks.snapshots(context, tasks))
    }

    /** Pictures from Android's task manager through the root helper (slower; a helper start). */
    fun loadFromSystem(context: Context, ids: List<Int>): Set<Int> {
        watch(context)
        return store(RootTasks.snapshotsFromSystem(context, ids))
    }

    private fun store(files: Map<Int, ByteArray>): Set<Int> {
        val added = HashSet<Int>()
        for ((id, bytes) in files) decode(bytes)?.let { put(id, it); added += id }
        return added
    }

    /** [bytes] (a PNG/JPEG/WebP) as an RGB_565 picture no longer than about [MAX_EDGE] px. */
    fun decode(bytes: ByteArray): Bitmap? = catching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val edge = maxOf(bounds.outWidth, bounds.outHeight)
        if (edge <= 0) return@catching null
        var sample = 1
        while (edge / (sample * 2) >= MAX_EDGE) sample *= 2
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }.getOrNull()

    /** Registers the memory listener once, on the application context. */
    private fun watch(context: Context) {
        if (watching) return
        synchronized(this) {
            if (watching) return
            context.applicationContext.registerComponentCallbacks(memoryCallbacks)
            watching = true
        }
    }

    private val memoryCallbacks = object : ComponentCallbacks2 {
        // Folark is the home screen: it is "hidden" whenever an app is open, which is exactly when
        // Recents is about to be needed, so that only halves the pictures; low memory empties them.
        override fun onTrimMemory(level: Int) {
            if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
                cache.trimToSize(cache.maxSize() / 2)
                bump()
            }
        }

        override fun onConfigurationChanged(newConfig: Configuration) = Unit

        @Deprecated("Deprecated in Java")
        override fun onLowMemory() {
            cache.evictAll()
            bump()
        }
    }

    /** An eighth of the heap limit, at most 24 MB: 25+ apps at RGB_565, about 0.5–1 MB each. */
    private fun budget(): Int = (Runtime.getRuntime().maxMemory() / 8).coerceAtMost(24L * 1024 * 1024).toInt()
}
