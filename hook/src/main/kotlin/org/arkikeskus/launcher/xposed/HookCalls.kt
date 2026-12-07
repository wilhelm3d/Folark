package org.arkikeskus.launcher.xposed

import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge

/**
 * One call of a hooked System UI or launcher method, as the module's hooks see it. The hooks
 * are written against this instead of the legacy Xposed API's `MethodHookParam`, so the same
 * hook code can run on the legacy API (today) and on libxposed API 102 (WP3, next), whose calls
 * look different (an interceptor chain). Only what the hooks use is here.
 */
internal abstract class HookCall {
    /**
     * The object the method was called on. Only for hooks of instance methods (all of the
     * module's but the Compose footer buttons, which don't read it): a static call has none and
     * reading it throws, as passing the legacy API's null on would have.
     */
    abstract val thisObject: Any

    /** The call's arguments. Changing an element in [HookCallback.before] changes what the method gets. */
    abstract val args: Array<Any?>

    /**
     * The method's result. Setting it in [HookCallback.before] skips the method and returns this
     * value instead; setting it in [HookCallback.after] replaces what the method returned.
     */
    abstract var result: Any?
}

/**
 * What a hook does around a method: [before] it runs (it may skip it by setting a result) and
 * [after] it returned. Both are no-ops unless overridden, like the legacy API's XC_MethodHook.
 */
internal abstract class HookCallback {
    /** Runs before the method; see [HookCall.result] for skipping it. */
    open fun before(param: HookCall) {}

    /** Runs after the method returned (or was skipped). */
    open fun after(param: HookCall) {}
}

/**
 * Hooks methods through whichever Xposed API runs the module. Today that is the legacy API
 * (Vector loads `assets/xposed_init`); the libxposed API 102 back-end comes with WP3's move.
 */
internal object Hooks {
    /**
     * Hooks every method named [name] declared by [cls] with [callback]. Returns one entry per
     * hooked method, so callers can count them (`.size`).
     */
    fun hookAll(cls: Class<*>, name: String, callback: HookCallback): List<*> =
        XposedBridge.hookAllMethods(cls, name, LegacyHook(callback)).toList()
}

/**
 * The legacy API's side: passes each call to a [HookCallback] through a [LegacyCall] taken from a
 * small per-thread stack instead of a new object per call. Some hooks run on every frame of a
 * divider drag, and nothing the module adds may allocate per frame. Calls nest only as a stack on
 * one thread (a hooked method called from inside another one's callback or body), so a depth
 * counter is enough; deeper than [LegacyCalls.DEPTH] a fresh wrapper is made.
 */
private class LegacyHook(private val callback: HookCallback) : XC_MethodHook() {
    override fun beforeHookedMethod(param: MethodHookParam) {
        val call = LegacyCalls.enter(param)
        try {
            callback.before(call)
        } finally {
            LegacyCalls.leave()
        }
    }

    override fun afterHookedMethod(param: MethodHookParam) {
        val call = LegacyCalls.enter(param)
        try {
            callback.after(call)
        } finally {
            LegacyCalls.leave()
        }
    }
}

/** [HookCall] over the legacy API's `MethodHookParam`; [param] is set for the length of one callback. */
private class LegacyCall : HookCall() {
    var param: XC_MethodHook.MethodHookParam? = null

    override val thisObject: Any get() = param?.thisObject ?: throw IllegalStateException("static method: no this")

    @Suppress("UNCHECKED_CAST")
    override val args: Array<Any?> get() = (param?.args ?: EMPTY) as Array<Any?>

    override var result: Any?
        get() = param?.result
        set(value) {
            param?.result = value
        }

    private companion object {
        val EMPTY = arrayOfNulls<Any>(0)
    }
}

/**
 * The per-thread stack of [LegacyCall]s. A callback holds its wrapper only while it runs; the
 * wrapper is cleared afterwards so it never keeps a System UI object alive.
 */
private object LegacyCalls {
    /** Nesting deeper than this gets a new wrapper (never seen; a safety net, not a limit). */
    const val DEPTH = 8

    private class Stack {
        val calls = Array(DEPTH) { LegacyCall() }
        var depth = 0
    }

    private val stacks = ThreadLocal<Stack>()

    /** This thread's stack, made on its first hooked call. */
    private fun stack(): Stack = stacks.get() ?: Stack().also { stacks.set(it) }

    fun enter(param: XC_MethodHook.MethodHookParam): LegacyCall {
        val stack = stack()
        val call = if (stack.depth < DEPTH) stack.calls[stack.depth] else LegacyCall()
        stack.depth++
        call.param = param
        return call
    }

    fun leave() {
        val stack = stack()
        stack.depth--
        if (stack.depth < DEPTH) stack.calls[stack.depth].param = null
    }
}
