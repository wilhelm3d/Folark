package org.arkikeskus.launcher.xposed

import com.google.common.truth.Truth.assertThat
import java.io.File
import org.junit.Test

/**
 * The module reaches Folark through one door ([ToFolark.call]: Folark's binder once linked, the
 * provider before that). A hook that called Folark's provider itself would skip the binder and
 * its caller check by uid, unnoticed until someone measured it; and a caller check that let the
 * wrong app through would let any app fake a split answer or the self-test. Tests run in `hook/`.
 */
class FolarkLinkTest {
    @Test
    fun `only ToFolark calls Folark's provider`() {
        val sources = File("src/main/kotlin").walkTopDown().filter { it.isFile && it.name.endsWith(".kt") }
        val direct = sources
            .filter { it.name != "ToFolark.kt" }
            .filter { file -> file.readLines().any { "contentResolver.call(" in it && !it.trimStart().startsWith("*") } }
            .map { it.name }
            .toList()
        assertThat(direct).isEmpty()
    }

    @Test
    fun `system ui is told apart from everyone else`() {
        assertThat(Caller(setOf(RecentsHook.SYSTEMUI)).isSystemUi).isTrue()
        // System UI's uid is shared by a few system packages: any of them counts as System UI.
        assertThat(Caller(setOf("com.android.systemui.accessibility", RecentsHook.SYSTEMUI)).isSystemUi).isTrue()
        assertThat(Caller(setOf("org.example.app")).isSystemUi).isFalse()
        assertThat(Caller(emptySet()).isSystemUi).isFalse()
    }

    @Test
    fun `a caller is allowed only with one of its packages in scope`() {
        val scope = setOf("com.motorola.launcher3", RecentsHook.SYSTEMUI)
        assertThat(Caller(setOf("com.motorola.launcher3")).isAnyOf(scope)).isTrue()
        assertThat(Caller(setOf("org.example.app", "org.example.other")).isAnyOf(scope)).isFalse()
        assertThat(Caller(emptySet()).isAnyOf(scope)).isFalse()
    }
}
