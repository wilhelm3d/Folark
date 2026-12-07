package org.arkikeskus.launcher.feature.settings

import org.junit.Assert.assertEquals
import org.junit.Test

/** A segmented control's options spread over rows with none standing alone. */
class SegmentRowsTest {
    private fun sizes(n: Int) = segmentRows((1..n).toList()).map { it.size }

    @Test fun `up to three sit in one row`() {
        assertEquals(listOf(2), sizes(2))
        assertEquals(listOf(3), sizes(3))
    }

    @Test fun `four are two rows of two`() = assertEquals(listOf(2, 2), sizes(4))

    @Test fun `five are three and two`() = assertEquals(listOf(3, 2), sizes(5))

    @Test fun `seven are three, two and two`() = assertEquals(listOf(3, 2, 2), sizes(7))

    @Test fun `order is kept`() = assertEquals(listOf(listOf(1, 2, 3), listOf(4, 5)), segmentRows(listOf(1, 2, 3, 4, 5)))
}
