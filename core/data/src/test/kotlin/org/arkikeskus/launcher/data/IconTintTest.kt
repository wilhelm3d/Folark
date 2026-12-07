package org.arkikeskus.launcher.data

import org.arkikeskus.launcher.model.IconTint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** An app's own glyph colour, kept with the custom icons. */
class IconTintTest {
    @Test fun `round trip`() {
        assertEquals("tint|#FF8800", IconTint.value(0xFFFF8800.toInt()))
        assertEquals(0xFF8800, IconTint.parse("tint|#FF8800"))
    }

    @Test fun `a picked icon or nothing is no colour`() {
        assertNull(IconTint.parse("com.pack|ic_mail"))
        assertNull(IconTint.parse(""))
        assertNull(IconTint.parse(null))
        assertNull(IconTint.parse("tint|#12"))
    }
}
