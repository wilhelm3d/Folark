package org.arkikeskus.launcher.xposed

import com.google.common.truth.Truth.assertThat
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Executable
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * The API 102 back-end must keep the legacy API's rules for the module's before/after hooks, or
 * every hook would behave differently after the move: a result set before skips the method,
 * `after` runs for skipped and throwing calls, a set result replaces a thrown exception, and a
 * hook that throws is logged and ignored. Also: arguments read right in nested calls (the wrappers
 * are reused per thread).
 */
class ModernHookerTest {
    private val failures = mutableListOf<String>()

    private fun hooker(callback: HookCallback, argCount: Int = 1) =
        ModernHooker(callback, argCount) { text, _ -> failures += text }

    @Test
    fun `a result set before skips the method and after still runs`() {
        val chain = FakeChain(arrayOf("a")) { "original" }
        var afterSaw: Any? = null
        val result = hooker(object : HookCallback() {
            override fun before(param: HookCall) {
                param.result = "replaced"
            }

            override fun after(param: HookCall) {
                afterSaw = param.result
            }
        }).intercept(chain)
        assertThat(result).isEqualTo("replaced")
        assertThat(chain.proceeded).isEqualTo(0)
        assertThat(afterSaw).isEqualTo("replaced")
    }

    @Test
    fun `after sees the method's result and can replace it`() {
        val chain = FakeChain(arrayOf("a")) { 41 }
        val result = hooker(object : HookCallback() {
            override fun after(param: HookCall) {
                param.result = (param.result as Int) + 1
            }
        }).intercept(chain)
        assertThat(result).isEqualTo(42)
        assertThat(chain.proceeded).isEqualTo(1)
    }

    @Test
    fun `an exception of the method is rethrown unless after sets a result`() {
        val boom = IllegalStateException("boom")
        val thrown = assertThrows(IllegalStateException::class.java) {
            hooker(object : HookCallback() {}).intercept(FakeChain(arrayOf("a")) { throw boom })
        }
        assertThat(thrown).isSameInstanceAs(boom)

        val rescued = hooker(object : HookCallback() {
            override fun after(param: HookCall) {
                param.result = "rescued"
            }
        }).intercept(FakeChain(arrayOf("a")) { throw boom })
        assertThat(rescued).isEqualTo("rescued")
    }

    @Test
    fun `a hook that throws is logged and the call goes on as without it`() {
        val chain = FakeChain(arrayOf("a")) { "original" }
        val result = hooker(object : HookCallback() {
            override fun before(param: HookCall) {
                param.result = "half set"
                error("bug before")
            }

            override fun after(param: HookCall) {
                param.result = "half replaced"
                error("bug after")
            }
        }).intercept(chain)
        assertThat(result).isEqualTo("original")
        assertThat(chain.proceeded).isEqualTo(1)
        assertThat(failures).hasSize(2)
    }

    @Test
    fun `arguments stay right around a nested hooked call`() {
        val inner = hooker(object : HookCallback() {}, argCount = 2)
        val seen = mutableListOf<Any?>()
        val outer = hooker(object : HookCallback() {
            override fun before(param: HookCall) {
                seen += param.args[0]
                inner.intercept(FakeChain(arrayOf("inner", 2)) { null })
                seen += param.args[0]
            }

            override fun after(param: HookCall) {
                seen += param.args.size
            }
        })
        outer.intercept(FakeChain(arrayOf("outer")) { null })
        assertThat(seen).containsExactly("outer", "outer", 1).inOrder()
    }

    @Test
    fun `a retired copy passes the call straight through`() {
        Generation.resetForTests()
        try {
            Generation.retire()
            var called = false
            val chain = FakeChain(arrayOf("a")) { "original" }
            val result = hooker(object : HookCallback() {
                override fun before(param: HookCall) {
                    called = true
                    param.result = "replaced"
                }
            }).intercept(chain)
            assertThat(result).isEqualTo("original")
            assertThat(chain.proceeded).isEqualTo(1)
            assertThat(called).isFalse()
        } finally {
            Generation.resetForTests()
        }
    }

    @Test
    fun `reading this of a static call throws`() {
        var error: Throwable? = null
        hooker(object : HookCallback() {
            override fun before(param: HookCall) {
                error = runCatching { param.thisObject }.exceptionOrNull()
            }
        }).intercept(FakeChain(arrayOf("a"), thisObject = null) { null })
        assertThat(error).isInstanceOf(IllegalStateException::class.java)
    }

    /** A call as Vector hands it over: [args], [thisObject] and the method's [body]. */
    private class FakeChain(
        private val args: Array<Any?>,
        private val thisObject: Any? = Any(),
        private val body: () -> Any?,
    ) : XposedInterface.Chain {
        var proceeded = 0

        override fun getExecutable(): Executable = Any::class.java.getMethod("toString")
        override fun getThisObject(): Any? = thisObject
        override fun getArgs(): List<Any?> = args.toList()
        override fun getArg(index: Int): Any? = args[index]
        override fun proceed(): Any? {
            proceeded++
            return body()
        }
        override fun proceed(args: Array<Any?>): Any? = proceed()
        override fun proceedWith(thisObject: Any): Any? = proceed()
        override fun proceedWith(thisObject: Any, args: Array<Any?>): Any? = proceed()
    }
}
