package org.arkikeskus.launcher.feature.home.widgets

import org.junit.Assert.assertEquals
import org.junit.Test

class AnfoChargeTest {

    @Test
    fun `a tap goes off, fast, care, off`() {
        assertEquals(AnfoChargeApi.FAST, AnfoChargeApi.next(AnfoChargeApi.NONE))
        assertEquals(AnfoChargeApi.CARE, AnfoChargeApi.next(AnfoChargeApi.FAST))
        assertEquals(AnfoChargeApi.NONE, AnfoChargeApi.next(AnfoChargeApi.CARE))
    }

    @Test
    fun `morning, set in Anfo, goes off on a tap`() {
        assertEquals(AnfoChargeApi.NONE, AnfoChargeApi.next(AnfoChargeApi.MORNING))
    }
}
