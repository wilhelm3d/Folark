package org.arkikeskus.launcher.xposed

import org.arkikeskus.launcher.model.catching

/**
 * One call of a hooked System UI or launcher method, as the module's hooks see it. The hooks
 * are written against this instead of an Xposed API's own call object, so the same hook code runs
 * on libxposed API 102 ([FolarkModule], what Vector 2.2 loads) and on the legacy API ([RecentsHook],
 * the fallback for frameworks without API 102). Only what the hooks use is here.
 */
internal abstract class HookCall {
    /**
     * The object the method was called on. Only for hooks of instance methods (all of the
     * module's but the Compose footer buttons, which don't read it): a static call has none and
     * reading it throws, as passing the legacy API's null on would have.
     */
    abstract val thisObject: Any

    /**
     * The call's arguments, for reading. Valid only while the callback runs: the array is reused
     * for the next call (no allocation per call), so a hook copies what it wants to keep.
     */
    abstract val args: Array<Any?>

    /**
     * The method's result. Setting it in [HookCallback.before] skips the method and returns this
     * value instead; setting it in [HookCallback.after] replaces what the method returned (or the
     * exception it threw).
     */
    abstract var result: Any?
}

/**
 * What a hook does around a method: [before] it runs (it may skip it by setting a result) and
 * [after] it returned. Both are no-ops unless overridden. On both back-ends an exception thrown
 * here is logged and the call goes on as if the hook were not there, as the legacy API always did.
 */
internal abstract class HookCallback {
    /** Runs before the method; see [HookCall.result] for skipping it. */
    open fun before(param: HookCall) {}

    /** Runs after the method returned, threw, or was skipped. */
    open fun after(param: HookCall) {}
}

/**
 * The Xposed API the module runs on, as the hooks need it. One implementation per API, each in
 * its own file and loaded only by its own entry class: Vector 2.2 hides the legacy API's classes
 * from a module that targets API 102, so code that names them must never load there (and the
 * other way round on frameworks without API 102).
 */
internal interface HookBackend {
    /** Hooks every method named [name] declared by [cls]; returns how many were hooked. */
    fun hookAll(cls: Class<*>, name: String, callback: HookCallback): Int

    /** One line in the framework's module log. Not for hot paths. */
    fun log(text: String)
}

/**
 * The entry points' choice of [HookBackend], for all hook code. Set once per process by the entry
 * class Vector loaded ([FolarkModule] or [RecentsHook]) before any hook is installed.
 */
internal object Hooks {
    @Volatile private var backend: HookBackend? = null

    /** Called by the entry class first thing; later calls (a second package in one process) keep it. */
    fun use(chosen: HookBackend) {
        if (backend == null) backend = chosen
    }

    /**
     * Hooks every method named [name] declared by [cls] with [callback] and returns how many were
     * hooked (0 before an entry chose a back-end, which can't happen in practice).
     */
    fun hookAll(cls: Class<*>, name: String, callback: HookCallback): Int =
        backend?.hookAll(cls, name, callback) ?: 0

    /** One line in Vector's module log, prefixed by the back-end ("Folark: …"). */
    fun log(text: String) {
        catching { backend?.log(text) }
    }

    /**
     * The class [name] in [loader], or null. Plain `Class.forName` without initialising, as the
     * legacy API's `findClass` did: works the same on both back-ends.
     */
    fun findClass(name: String, loader: ClassLoader): Class<*>? =
        catching { Class.forName(name, false, loader) }.getOrNull()
}
