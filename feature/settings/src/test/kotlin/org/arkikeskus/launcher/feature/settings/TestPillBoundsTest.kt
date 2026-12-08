package org.arkikeskus.launcher.feature.settings

import com.google.common.truth.Truth.assertThat
import org.arkikeskus.launcher.device.HoleRect
import org.junit.Test

/**
 * The island test in System access should show the pill where the island will sit: around the
 * hole, never off the screen. A pill beside the hole would make the test look broken when only
 * its place is wrong, so the place is pinned for both of the razr's holes (sizes as measured).
 */
class TestPillBoundsTest {

    private fun PillBounds.holds(hole: HoleRect, slack: Float) =
        hole.left - left >= slack && right - hole.right >= slack && hole.top - top >= slack && bottom - hole.bottom >= slack

    @Test
    fun `cover hole sits in the middle of the pill`() {
        val hole = HoleRect(504f, 30f, 576f, 102f)
        val pill = testPillBounds(hole, screenWidth = 1080, density = 3f)
        assertThat(pill).isEqualTo(PillBounds(360, 12, 720, 120))
        assertThat((pill.left + pill.right) / 2).isEqualTo(540)
        assertThat(pill.holds(hole, slack = 2 * 3f)).isTrue()
    }

    @Test
    fun `inner hole sits at the pill's right end and the pill reaches left`() {
        val hole = HoleRect(2098f, 20f, 2174f, 96f)
        val pill = testPillBounds(hole, screenWidth = 2232, density = 3f)
        assertThat(pill).isEqualTo(PillBounds(1832, 2, 2192, 114))
        assertThat(pill.right).isAtMost(2232)
        assertThat(pill.holds(hole, slack = 2 * 3f)).isTrue()
    }

    @Test
    fun `without a hole the pill is at the top centre`() {
        assertThat(testPillBounds(null, screenWidth = 1080, density = 3f)).isEqualTo(PillBounds(360, 24, 720, 132))
    }

    @Test
    fun `a pill never runs off the screen`() {
        val pill = testPillBounds(HoleRect(950f, 10f, 1000f, 60f), screenWidth = 1000, density = 1f)
        assertThat(pill.right).isAtMost(1000)
        assertThat(pill.left).isAtLeast(0)
        assertThat(pill.top).isAtLeast(0)
    }
}
