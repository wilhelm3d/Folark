package org.arkikeskus.launcher.recents

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Task pictures from the other screen are shown whole; ones that nearly fit stay cropped.
 * Real aspects on the razr fold: the outer screen is 1080 × 2520 (0.43 wide per height), the
 * inner one 2232 × 2484 (0.90 — nearly square).
 */
class ThumbFitTest {
    @Test fun `outer screen picture in a nearly square inner card is shown whole`() {
        // 0.43 against 0.90: the picture is far taller than the card.
        assertTrue(thumbNeedsFit(0.43f, 0.90f))
    }

    @Test fun `outer screen picture in a wide card is shown whole`() {
        // 0.43 against 1.2: even wider — shown whole.
        assertTrue(thumbNeedsFit(0.43f, 1.2f))
    }

    @Test fun `inner screen picture in an inner card is cropped`() {
        // A nearly square picture in a nearly square card: crops fine.
        assertFalse(thumbNeedsFit(0.90f, 0.90f))
    }

    @Test fun `outer screen picture in an outer card nearly fits and stays cropped`() {
        // 0.43 against 0.53: one ratio step, inside the 1.35 threshold.
        assertFalse(thumbNeedsFit(0.43f, 0.53f))
    }

    @Test fun `empty sizes are left alone`() {
        assertFalse(thumbNeedsFit(0f, 0.5f))
        assertFalse(thumbNeedsFit(0.5f, 0f))
    }
}
