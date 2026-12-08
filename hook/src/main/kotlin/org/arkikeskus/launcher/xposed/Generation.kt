package org.arkikeskus.launcher.xposed

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import org.arkikeskus.launcher.model.catching

/**
 * The running copy of the module's code in this process, and what it holds open there, so a
 * Folark update can replace it without restarting System UI (libxposed API 102's hot reload,
 * [FolarkModule.onHotReloading]).
 *
 * Why: each Folark update loads the module's code anew, in a class loader of its own. The old
 * copy's hooks are taken out by Vector, but what it started keeps running unless it stops it:
 * threads, observers, a receiver, a listener in WM Shell, a view in the shade. Each of those is
 * registered here when it is made ([onStop], [thread], [mainHandler], [observe]) and stopped in
 * [retire]. From that moment the old copy's hooks only pass calls through ([retired]), until
 * Vector removes them.
 *
 * Some things the new copy can't find again by itself: what System UI made once at its start (the
 * split controller, the shade's views, the status bar's own padding). The old copy hands those
 * over ([hand], [retire]); the new copy reads them ([receive], [take]). Only System UI's objects,
 * class loaders and plain values go across, never the module's own objects: those would keep the
 * old code alive (Vector refuses them).
 *
 * On the legacy API nothing of this runs: there the module lives until System UI restarts.
 */
internal object Generation {
    /** Set by [retire]: this copy is being replaced, its hooks pass straight through. */
    @Volatile var retired = false
        private set

    private val stops = ArrayList<() -> Unit>()
    private val givers = LinkedHashMap<String, () -> Any?>()
    @Volatile private var received: Map<*, *> = emptyMap<Any, Any>()

    /**
     * Runs [action] when this copy retires (in the reverse order of registration). Registered
     * after retirement, it runs at once: something made then must not outlive the old code.
     */
    fun onStop(action: () -> Unit) {
        val late = synchronized(this) {
            if (!retired) stops += action
            retired
        }
        if (late) catching { action() }
    }

    /**
     * Hands [key] to the next copy: [value] is read in [retire], before anything stops, so it is
     * the live state. A null value hands nothing.
     */
    fun hand(key: String, value: () -> Any?) {
        synchronized(this) { givers[key] = value }
    }

    /** What the previous copy handed over under [key] (null on a normal start). */
    fun take(key: String): Any? = received[key]

    /** Keeps what the previous copy handed over ([FolarkModule.onHotReloaded]). */
    fun receive(state: Any?) {
        received = state as? Map<*, *> ?: emptyMap<Any, Any>()
    }

    /**
     * Retires this copy ([FolarkModule.onHotReloading]): its hooks pass through from now on, what
     * it hands over is read, then everything it started is stopped. Returns the handover, a plain
     * [HashMap] the next copy gets back as its saved state.
     */
    fun retire(): HashMap<String, Any?> {
        val (gives, toStop) = synchronized(this) {
            retired = true
            LinkedHashMap(givers) to stops.asReversed().toList().also { stops.clear() }
        }
        val handover = HashMap<String, Any?>()
        for ((key, give) in gives) {
            catching { give() }.getOrNull()?.takeUnless { fromThisCopy(it) }?.let { handover[key] = it }
        }
        toStop.forEach { stop -> catching { stop() } }
        return handover
    }

    /**
     * Whether [value]'s class comes from this copy's own class loader (or one below it). Vector
     * refuses a handover that holds one, and by then this copy has already stopped everything, so
     * such a value is left out here rather than costing the whole reload. Same rule as Vector's.
     */
    private fun fromThisCopy(value: Any): Boolean {
        val own = Generation::class.java.classLoader ?: return false
        val cls = value.javaClass.let { if (it.isArray) it.componentType else it }
        var loader: ClassLoader? = cls?.classLoader
        while (loader != null) {
            if (loader === own) return true
            loader = loader.parent
        }
        return false
    }

    /**
     * A handler on a new thread [name], which ends when this copy retires (quitSafely: what is due
     * still runs, a Folark call queued there is not cut off).
     */
    fun thread(name: String): Handler {
        val thread = HandlerThread(name).apply { start() }
        onStop { thread.quitSafely() }
        return Handler(thread.looper)
    }

    /** A handler on the main thread whose pending posts are dropped when this copy retires. */
    fun mainHandler(): Handler = Handler(Looper.getMainLooper()).also { main ->
        onStop { main.removeCallbacksAndMessages(null) }
    }

    /** Registers [observer] for [uri] until this copy retires. */
    fun observe(context: Context, uri: Uri, observer: ContentObserver) {
        context.contentResolver.registerContentObserver(uri, false, observer)
        onStop { context.contentResolver.unregisterContentObserver(observer) }
    }

    /** Back to a fresh copy; only for the unit tests, which share this object. */
    internal fun resetForTests() {
        synchronized(this) {
            retired = false
            stops.clear()
            givers.clear()
        }
        received = emptyMap<Any, Any>()
    }
}
