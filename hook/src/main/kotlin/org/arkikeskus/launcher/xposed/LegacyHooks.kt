package org.arkikeskus.launcher.xposed

import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge

/**
 * [HookBackend] on the legacy Xposed API (`de.robv.android.xposed`), for frameworks that load the
 * module through `assets/xposed_init` ([RecentsHook]). Only [RecentsHook] names this object: on
 * Vector 2.2 the module runs on API 102 ([ModernBackend]) and these classes are hidden from it.
 */
internal object LegacyBackend : HookBackend {
    override fun hookAll(cls: Class<*>, name: String, callback: HookCallback): Int =
        XposedBridge.hookAllMethods(cls, name, LegacyHook(callback)).size

    override fun log(text: String) {
        XposedBridge.log("Folark: $text")
    }
}

/**
 * The legacy API's side: passes each call to a [HookCallback] through a [LegacyCall] taken from a
 * small per-thread stack instead of a new object per call. Some hooks run on every frame of a
 * divider drag, and nothing the module adds may allocate per frame. Calls nest only as a stack on
 * one thread (a hooked method called from inside another one's callback or body), so a depth
 * counter is enough; deeper than [LegacyCalls.DEPTH] a fresh wrapper is made. A callback that
 * throws is logged by the legacy API itself, which then goes on as if the hook were not there.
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

    /** The wrapper for one callback on this thread, pointed at [param]. */
    fun enter(param: XC_MethodHook.MethodHookParam): LegacyCall {
        val stack = stack()
        val call = if (stack.depth < DEPTH) stack.calls[stack.depth] else LegacyCall()
        stack.depth++
        call.param = param
        return call
    }

    /** Ends the callback [enter] began and lets go of its call. */
    fun leave() {
        val stack = stack()
        stack.depth--
        if (stack.depth < DEPTH) stack.calls[stack.depth].param = null
    }
}
