package org.arkikeskus.launcher.data

import org.arkikeskus.launcher.model.FolderTheme
import org.junit.Assert.assertEquals
import org.junit.Test

/** A folder's colour after "Like icons" came: Glass, the old default, becomes it; other choices stay. */
class FolderColourTest {
    @Test fun `nothing stored is Like icons`() = assertEquals(FolderTheme.ICONS, folderColour(null, null))

    @Test fun `the old default Glass becomes Like icons`() = assertEquals(FolderTheme.ICONS, folderColour(null, "glass"))

    @Test fun `an old Dark, Light or Accent stays`() {
        assertEquals(FolderTheme.DARK, folderColour(null, "dark"))
        assertEquals(FolderTheme.LIGHT, folderColour(null, "light"))
        assertEquals(FolderTheme.ACCENT, folderColour(null, "accent"))
    }

    @Test fun `a colour chosen since wins, Glass included`() {
        assertEquals(FolderTheme.GLASS, folderColour("glass", "dark"))
        assertEquals(FolderTheme.ICONS, folderColour("icons", "light"))
    }
}
