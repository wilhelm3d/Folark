package org.arkikeskus.launcher.feature.home.widgets

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What a copied text is offered as on the clipboard card. */
class ClipActionTest {
    private fun kind(text: String) = clipAction(text)?.kind

    @Test fun `phone numbers`() {
        assertEquals(ClipKind.PHONE, kind("+49 30 1234567"))
        assertEquals(ClipKind.PHONE, kind("030/123 45-67"))
        assertEquals("+49301234567", clipAction(" +49 (30) 123 4567 ")?.value)
    }

    @Test fun `too few or too many digits are no number`() {
        assertNull(kind("12345"))
        assertNull(kind("1234 5678 9012 3456 7890"))
    }

    @Test fun `mail addresses`() = assertEquals(ClipKind.EMAIL, kind("someone@example.org"))

    @Test fun `links get https when they have none`() {
        assertEquals(ClipAction(ClipKind.LINK, "https://example.org/a?b=1"), clipAction("example.org/a?b=1"))
        assertEquals(ClipAction(ClipKind.LINK, "http://example.org"), clipAction("http://example.org"))
    }

    @Test fun `a version number is no link`() = assertNull(kind("2.2.6"))

    @Test fun `addresses`() {
        assertEquals(ClipKind.ADDRESS, kind("Hauptstraße 12, 10115 Berlin"))
        assertEquals(ClipKind.ADDRESS, kind("221b Baker Street\nLondon"))
        assertEquals("Hauptstraße 12 10115 Berlin", clipAction("Hauptstraße 12\n10115   Berlin")?.value)
    }

    @Test fun `plain text is left alone`() {
        assertNull(kind("I'll call back in a bit"))
        assertNull(kind("Meet at 12 tomorrow"))
        assertNull(kind(""))
    }
}
