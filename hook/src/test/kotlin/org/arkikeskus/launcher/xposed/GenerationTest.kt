package org.arkikeskus.launcher.xposed

import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * A hot reload on the phone can't be stepped through, and a mistake there leaves two copies of
 * the module working in System UI at once (padding widened twice, a split listener called twice)
 * or a copy that never stops its threads. So the rules [Generation] keeps are pinned here: the
 * handover is the live state from before anything stopped, the stops run newest first and all of
 * them run even when one fails, and nothing made after retirement outlives it.
 */
class GenerationTest {

    @Before
    fun fresh() = Generation.resetForTests()

    @After
    fun clean() = Generation.resetForTests()

    @Test
    fun `stops run newest first and only once`() {
        val order = mutableListOf<String>()
        Generation.onStop { order += "thread" }
        Generation.onStop { order += "observer" }
        Generation.onStop { order += "view" }
        Generation.retire()
        Generation.retire()
        assertThat(order).containsExactly("view", "observer", "thread").inOrder()
    }

    @Test
    fun `a stop that fails does not keep the others from running`() {
        val ran = mutableListOf<String>()
        Generation.onStop { ran += "first" }
        Generation.onStop { error("receiver already gone") }
        Generation.onStop { ran += "last" }
        Generation.retire()
        assertThat(ran).containsExactly("last", "first").inOrder()
    }

    @Test
    fun `retire marks the copy retired`() {
        assertThat(Generation.retired).isFalse()
        Generation.retire()
        assertThat(Generation.retired).isTrue()
    }

    @Test
    fun `something registered after retirement stops at once`() {
        Generation.retire()
        var stopped = false
        Generation.onStop { stopped = true }
        assertThat(stopped).isTrue()
    }

    @Test
    fun `the handover is read before anything stops`() {
        val bars = mutableMapOf("bar" to 12)
        Generation.hand("bars") { HashMap(bars) }
        Generation.onStop { bars.clear() }
        val handover = Generation.retire()
        assertThat(handover["bars"]).isEqualTo(mapOf("bar" to 12))
        assertThat(bars).isEmpty()
    }

    @Test
    fun `null and failing values are left out of the handover`() {
        Generation.hand("none") { null }
        Generation.hand("broken") { error("view detached") }
        Generation.hand("kept") { "controller" }
        val handover = Generation.retire()
        assertThat(handover).containsExactly("kept", "controller")
    }

    @Test
    fun `the module's own objects are left out of the handover`() {
        // Vector refuses those; here a class of the test's (the module's) class loader stands in.
        class Mine
        Generation.hand("mine") { Mine() }
        Generation.hand("mine_too") { arrayOf(Mine()) }
        Generation.hand("plain") { java.util.ArrayList<Int>() }
        val handover = Generation.retire()
        assertThat(handover.keys).containsExactly("plain")
    }

    @Test
    fun `the next copy takes what was handed over`() {
        Generation.hand("split_controller") { "controller" }
        val handover = Generation.retire()
        Generation.resetForTests()
        Generation.receive(handover)
        assertThat(Generation.take("split_controller")).isEqualTo("controller")
        assertThat(Generation.take("statusbar_bars")).isNull()
    }

    @Test
    fun `a normal start takes nothing`() {
        Generation.receive(null)
        assertThat(Generation.take("split_controller")).isNull()
        Generation.receive("not a map")
        assertThat(Generation.take("split_controller")).isNull()
    }
}
