package org.arkikeskus.launcher.xposed

import android.os.IBinder
import android.os.Parcel
import java.lang.reflect.Proxy
import org.arkikeskus.launcher.model.catching
import org.arkikeskus.launcher.system.HookFeature
import org.arkikeskus.launcher.system.IslandHost
import org.arkikeskus.launcher.system.PrivacyKind
import org.arkikeskus.launcher.system.PrivacyUse

/**
 * Tells Folark what uses the camera, microphone, location or screen, and which app, for the
 * island (WP7). Only System UI knows all four with the app behind each: its `PrivacyItemController`
 * feeds the privacy chip and dot. The module reads that list for Folark; it changes nothing there.
 *
 * How: the controller is caught when System UI's own parts register with it (`addCallback`, at
 * System UI's start and each time the shade opens). While Folark watches ([watch], through the
 * island host binder), the module registers a callback of its own and sends each new list to
 * Folark, one-way. When Folark stops watching or dies, the callback goes again, so with the island
 * hidden nothing of this runs.
 *
 * Cost in System UI: one hooked method that only stores its object; while Folark watches, one
 * callback on System UI's main thread per change of the list (an app starting or stopping the
 * camera), never per frame.
 */
internal object PrivacyTap {
    private const val HANDOVER_CONTROLLER = "privacy_controller"

    private var log: (String) -> Unit = {}
    private val main by lazy { Generation.mainHandler() }

    /** System UI's PrivacyItemController, once one of its parts registered with it. */
    @Volatile private var controller: Any? = null
    private var callbackType: Class<*>? = null

    /** The callback registered with the controller. Held here: System UI keeps only a weak reference. */
    private var listener: Any? = null
    private var registered = false

    /** Folark's callback binder while it watches, and its death link. Main thread only. */
    private var watcher: IBinder? = null
    private var watcherDeath: IBinder.DeathRecipient? = null

    /** Finds the controller and checks what reading its list needs; reports to the self-test. */
    fun install(loader: ClassLoader, log: (String) -> Unit) {
        this.log = log
        val probe = HookProbe(HookFeature.PRIVACY, loader)
        val cls = probe.cls(SystemUiClass.PRIVACY_ITEM_CONTROLLER)
        val callback = probe.cls(SystemUiClass.PRIVACY_CALLBACK)
        probe.cls(SystemUiClass.PRIVACY_ITEM)?.let { item ->
            for (name in ITEM_FIELDS) if (Reflect.field(item, name) == null) probe.miss("PrivacyItem.$name")
        }
        probe.cls(SystemUiClass.PRIVACY_APPLICATION)?.let { app ->
            for (name in APP_FIELDS) if (Reflect.field(app, name) == null) probe.miss("PrivacyApplication.$name")
        }
        val keep = object : HookCallback() {
            override fun after(param: HookCall) {
                if (controller != null) return
                controller = param.thisObject
                // Folark asked before System UI's parts registered (right after a boot): answer now.
                main.post { catching { watcher?.let { watch(it) } } }
            }
        }
        probe.hookAll(cls, "addCallback", keep)
        probe.hookAll(cls, "removeCallback", keep, optional = true)
        probe.finish()
        // A second pass over System UI's code in another class loader finds nothing (HookSelfTest):
        // it must not replace what the first one set up.
        if (cls == null || callback == null) return
        callbackType = callback
        // Across a hot reload: System UI's parts registered at its start, long before the new copy
        // hooked addCallback, so the old copy hands its controller over; its callback goes.
        Generation.hand(HANDOVER_CONTROLLER) { controller }
        Generation.onStop { main.post { catching { stop() } } }
        Generation.take(HANDOVER_CONTROLLER)?.takeIf { cls.isInstance(it) }?.let { controller = it }
    }

    /**
     * Folark wants the list ([IslandHost.WATCH_PRIVACY]): registers the module's callback, whose
     * first call brings the list as it is now. Only one watcher (Folark has one callback binder);
     * a new one (Folark restarted) replaces the old.
     */
    fun watch(callback: IBinder) {
        if (Generation.retired) return
        if (watcher !== callback) {
            unlinkWatcher()
            val death = IBinder.DeathRecipient { main.post { catching { unwatch(callback) } } }
            if (catching { callback.linkToDeath(death, 0) }.isFailure) return
            watcher = callback
            watcherDeath = death
        }
        val c = controller
        val l = listener ?: makeListener()
        if (c == null || l == null) {
            sendNotFound(callback)
            return
        }
        if (registered) {
            // Already registered for an earlier watch: the controller won't call again until the
            // list changes, so the list as it is now goes out at once.
            send(callback, (Reflect.get(c, "privacyList") as? List<*>).orEmpty())
            return
        }
        if (call(c, "addCallback", l)) registered = true else sendNotFound(callback)
    }

    /** Folark stopped watching ([IslandHost.UNWATCH_PRIVACY]) or died: the callback goes. */
    fun unwatch(callback: IBinder) {
        if (watcher !== callback) return
        unlinkWatcher()
        unregister()
    }

    /** This copy retires: nothing of it may stay registered in System UI. */
    private fun stop() {
        unlinkWatcher()
        unregister()
        listener = null
    }

    private fun unregister() {
        val c = controller
        val l = listener
        if (registered && c != null && l != null) call(c, "removeCallback", l)
        registered = false
    }

    private fun unlinkWatcher() {
        val w = watcher ?: return
        watcherDeath?.let { d -> catching { w.unlinkToDeath(d, 0) } }
        watcher = null
        watcherDeath = null
    }

    /**
     * The module's `PrivacyItemController.Callback`: a proxy of System UI's interface (the module
     * can't implement a class of System UI's at compile time). Equal only to itself, so System UI's
     * removeCallback finds it; PrivacyConfig's flag calls need nothing.
     */
    private fun makeListener(): Any? {
        val type = callbackType ?: return null
        return catching {
            Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { self, method, args ->
                when (method.name) {
                    "onPrivacyItemsChanged" -> {
                        catching { changed(args?.getOrNull(0) as? List<*>) }
                        null
                    }
                    "equals" -> self === args?.getOrNull(0)
                    "hashCode" -> System.identityHashCode(self)
                    "toString" -> "FolarkPrivacyTap"
                    else -> null
                }
            }
        }.getOrNull()?.also { listener = it }
    }

    /** System UI's list changed (its main thread): on to Folark while it watches. */
    private fun changed(list: List<*>?) {
        if (Generation.retired) return
        val w = watcher ?: return
        send(w, list.orEmpty())
    }

    private fun send(to: IBinder, items: List<*>) {
        val uses = items.mapNotNull { item -> item?.let { read(it) } }
        transact(to) {
            writeInt(IslandHost.PRIVACY_FOUND)
            IslandHost.writePrivacy(this, uses)
        }
    }

    private fun sendNotFound(to: IBinder) = transact(to) { writeInt(IslandHost.PRIVACY_NOT_FOUND) }

    private inline fun transact(to: IBinder, write: Parcel.() -> Unit) {
        val data = Parcel.obtain()
        try {
            data.writeInterfaceToken(IslandHost.CALLBACK_DESCRIPTOR)
            data.write()
            catching { to.transact(IslandHost.PRIVACY_CHANGED, data, null, IBinder.FLAG_ONEWAY) }
        } finally {
            data.recycle()
        }
    }

    /**
     * One of System UI's `PrivacyItem`s as Folark's [PrivacyUse]; null for a type Folark doesn't
     * know or an item without an app. Internal for the unit tests, which read look-alike objects.
     */
    internal fun read(item: Any): PrivacyUse? {
        val kind = PrivacyKind.fromSystemUi((Reflect.get(item, "privacyType") as? Enum<*>)?.name) ?: return null
        val app = Reflect.get(item, "application") ?: return null
        val packageName = Reflect.get(app, "packageName") as? String ?: return null
        val uid = Reflect.get(app, "uid") as? Int ?: -1
        val paused = Reflect.get(item, "paused") as? Boolean ?: false
        return PrivacyUse(kind, packageName, uid, paused)
    }

    /** Calls the controller's one-argument [name] (addCallback, removeCallback); false if it failed. */
    private fun call(target: Any, name: String, arg: Any): Boolean = catching {
        val method = Reflect.methods(target.javaClass).first { it.name == name && it.parameterCount == 1 }
        method.invoke(target, arg)
    }.onFailure { log("privacy: $name failed ($it)") }.isSuccess

    /** The fields [read] uses, checked once at install so a renamed one shows in the self-test. */
    private val ITEM_FIELDS = listOf("privacyType", "application", "paused")
    private val APP_FIELDS = listOf("packageName", "uid")
}
