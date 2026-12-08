package org.arkikeskus.launcher.xposed

import android.util.Log
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Modifier
import org.arkikeskus.launcher.model.catching

/**
 * [HookBackend] on libxposed API 102, the API Vector 2.2 loads Folark through
 * (`META-INF/xposed`, [FolarkModule]). Only [FolarkModule] names this class; frameworks without
 * API 102 load [RecentsHook] and never touch it.
 *
 * API 102 hooks are interceptors (one call: run code, `proceed()`, run code); the module's hooks
 * are before/after callbacks ([HookCallback]). [ModernHooker] keeps the legacy API's rules for
 * them, so the hooks behave the same on both: a result set before skips the method, `after`
 * also runs for a skipped or throwing method, and a callback that throws is logged and ignored.
 */
internal class ModernBackend(private val xposed: XposedInterface) : HookBackend {
    override fun hookAll(cls: Class<*>, name: String, callback: HookCallback): Int {
        var hooked = 0
        // Declared methods only, as the legacy API's hookAllMethods: a feature names the class
        // that declares what it hooks. Abstract methods have no body to hook.
        for (method in cls.declaredMethods) {
            if (method.name != name || Modifier.isAbstract(method.modifiers)) continue
            catching { xposed.hook(method).intercept(ModernHooker(callback, method.parameterCount, ::failed)) }
                .onSuccess { hooked++ }
                .onFailure { failed("can't hook ${cls.simpleName}.$name", it) }
        }
        return hooked
    }

    // "Folark: " also in the text: Vector writes the module's package before it, not the tag,
    // and Settings ▸ Support ▸ Module log finds Folark's lines by this prefix on both back-ends.
    override fun log(text: String) {
        xposed.log(Log.INFO, TAG, "Folark: $text")
    }

    /** A hook that threw: logged with its stack, as the legacy API did. Not on any normal path. */
    fun failed(text: String, error: Throwable) {
        catching { xposed.log(Log.ERROR, TAG, "Folark: $text", error) }
    }

    private companion object {
        const val TAG = "Folark"
    }
}

/**
 * One hooked method's interceptor: runs the [callback]'s before/after around `proceed()` through a
 * [ModernCall] from a per-thread stack, so a call allocates nothing of Folark's (some hooks run
 * on every frame of a divider drag). [argCount] is the method's parameter count, read once here;
 * [failed] logs a callback that threw. Internal for the unit tests.
 */
internal class ModernHooker(
    private val callback: HookCallback,
    private val argCount: Int,
    private val failed: (String, Throwable) -> Unit,
) : XposedInterface.Hooker {
    override fun intercept(chain: XposedInterface.Chain): Any? {
        // Replaced by a newer copy (hot reload): what this copy started has stopped, so its hooks
        // only let the call through until Vector takes them out.
        if (Generation.retired) return chain.proceed()
        val call = ModernCalls.enter(chain, argCount)
        try {
            try {
                callback.before(call)
            } catch (error: Throwable) {
                failed("hook before ${chain.executable.name} failed", error)
                call.undoBefore()
            }
            if (!call.skipped) {
                try {
                    call.returned(chain.proceed())
                } catch (error: Throwable) {
                    call.threw(error)
                }
            }
            call.afterPhase()
            val value = call.value
            val thrown = call.thrown
            try {
                callback.after(call)
            } catch (error: Throwable) {
                failed("hook after ${chain.executable.name} failed", error)
                call.restore(value, thrown)
            }
            call.thrown?.let { throw it }
            return call.value
        } finally {
            ModernCalls.leave()
        }
    }
}

/**
 * [HookCall] over one API 102 call. [args] is read from the chain into a buffer this wrapper
 * keeps per argument count, only when a hook asks for it; everything is cleared when the call
 * ends so nothing of System UI's stays reachable from here.
 */
private class ModernCall : HookCall() {
    private var chain: XposedInterface.Chain? = null
    private var argCount = 0
    private var argsRead = false
    private var current: Array<Any?> = EMPTY
    private val buffers = arrayOfNulls<Array<Any?>>(MAX_BUFFERED + 1)
    private var inBefore = true

    /** A callback set a result before the method ran: the method is skipped. */
    var skipped = false
        private set

    /** What the call returns (unless [thrown]). */
    var value: Any? = null
        private set

    /** What the method threw, rethrown at the end unless a callback set a result. */
    var thrown: Throwable? = null
        private set

    override val thisObject: Any
        get() = chain?.thisObject ?: throw IllegalStateException("static method: no this")

    override val args: Array<Any?>
        get() {
            if (!argsRead) {
                val source = chain
                val buffer = buffer(argCount)
                for (i in 0 until argCount) buffer[i] = source?.getArg(i)
                current = buffer
                argsRead = true
            }
            return current
        }

    override var result: Any?
        get() = value
        set(newValue) {
            value = newValue
            thrown = null
            if (inBefore) skipped = true
        }

    /** Starts a call of [chain] whose method takes [count] arguments. */
    fun start(chain: XposedInterface.Chain, count: Int) {
        this.chain = chain
        argCount = count
        argsRead = false
        inBefore = true
        skipped = false
        value = null
        thrown = null
    }

    /** A before callback threw: forget what it set, as the legacy API did. */
    fun undoBefore() {
        skipped = false
        value = null
        thrown = null
    }

    /** The method (and the hooks after Folark's) returned [result]. */
    fun returned(result: Any?) {
        value = result
        thrown = null
    }

    /** The method threw [error]. */
    fun threw(error: Throwable) {
        value = null
        thrown = error
    }

    /** From here on a set result replaces the method's, it no longer skips it. */
    fun afterPhase() {
        inBefore = false
    }

    /** An after callback threw: back to what the call had before it ran. */
    fun restore(result: Any?, error: Throwable?) {
        value = result
        thrown = error
    }

    /** The call ended: let go of everything of System UI's. */
    fun clear() {
        if (argsRead) current.fill(null)
        current = EMPTY
        chain = null
        value = null
        thrown = null
    }

    /** The reusable argument array for [size] arguments (a new one only past [MAX_BUFFERED]). */
    private fun buffer(size: Int): Array<Any?> {
        if (size == 0) return EMPTY
        if (size > MAX_BUFFERED) return arrayOfNulls(size)
        return buffers[size] ?: arrayOfNulls<Any?>(size).also { buffers[size] = it }
    }

    private companion object {
        val EMPTY = arrayOfNulls<Any?>(0)

        /** Longer argument lists than this get a fresh array per call (none of the hooked methods has one). */
        const val MAX_BUFFERED = 16
    }
}

/**
 * The per-thread stack of [ModernCall]s, as [LegacyCalls] for the legacy API: hooked calls on one
 * thread nest strictly (a hooked method called from a hook or from the method itself), so a depth
 * counter is enough; deeper than [DEPTH] a fresh wrapper is made.
 */
private object ModernCalls {
    /** Nesting deeper than this gets a new wrapper (never seen; a safety net, not a limit). */
    const val DEPTH = 8

    private class Stack {
        val calls = Array(DEPTH) { ModernCall() }
        var depth = 0
    }

    private val stacks = ThreadLocal<Stack>()

    /** This thread's stack, made on its first hooked call. */
    private fun stack(): Stack = stacks.get() ?: Stack().also { stacks.set(it) }

    /** The wrapper for one call on this thread, started for [chain]. */
    fun enter(chain: XposedInterface.Chain, argCount: Int): ModernCall {
        val stack = stack()
        val call = if (stack.depth < DEPTH) stack.calls[stack.depth] else ModernCall()
        stack.depth++
        call.start(chain, argCount)
        return call
    }

    /** Ends the call [enter] began and clears its wrapper. */
    fun leave() {
        val stack = stack()
        stack.depth--
        if (stack.depth < DEPTH) stack.calls[stack.depth].clear()
    }
}
