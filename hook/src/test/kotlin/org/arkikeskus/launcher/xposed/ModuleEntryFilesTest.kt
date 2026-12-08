package org.arkikeskus.launcher.xposed

import com.google.common.truth.Truth.assertThat
import java.io.File
import java.util.Properties
import org.junit.Test

/**
 * Vector reads the module's entry from plain files in the APK, which no compiler checks: a renamed
 * entry class, a wrong target API or a scope that drifted from the legacy one would only show on
 * the phone (module not loaded, or loaded into the wrong apps). Tests run in `hook/`.
 */
class ModuleEntryFilesTest {
    private val xposed = File("../app/src/main/resources/META-INF/xposed")

    private fun lines(name: String) =
        File(xposed, name).readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }

    @Test
    fun `java_init lists the API 102 entry class`() {
        assertThat(lines("java_init.list")).containsExactly(FolarkModule::class.java.name)
    }

    @Test
    fun `module prop targets API 102 so Vector picks the API 102 entry`() {
        val props = Properties().apply { File(xposed, "module.prop").inputStream().use { load(it) } }
        // Vector 2.2 loads META-INF/xposed only for targetApiVersion >= 101, else xposed_init.
        assertThat(props.getProperty("targetApiVersion")?.trim()).isEqualTo("102")
        assertThat(props.getProperty("minApiVersion")?.trim()).isEqualTo("102")
        assertThat(props.getProperty("staticScope")?.trim()).isEqualTo("false")
        // A Folark update replaces the module in System UI and the launcher without a restart.
        assertThat(props.getProperty("autoHotReload")?.trim()).isEqualTo("true")
    }

    @Test
    fun `scope list is the legacy scope`() {
        val strings = File("src/main/res/values/strings.xml").readText()
        val array = Regex("""<string-array name="xposed_scope">(.*?)</string-array>""", RegexOption.DOT_MATCHES_ALL)
            .find(strings)?.groupValues?.get(1).orEmpty()
        val legacy = Regex("""<item>\s*([^<]+?)\s*</item>""").findAll(array).map { it.groupValues[1] }.toList()
        assertThat(legacy).isNotEmpty()
        assertThat(lines("scope.list")).containsExactlyElementsIn(legacy)
    }

    @Test
    fun `legacy entry stays the fallback`() {
        val init = File("../app/src/main/assets/xposed_init").readLines().map { it.trim() }.filter { it.isNotEmpty() }
        assertThat(init).containsExactly("org.arkikeskus.launcher.xposed.RecentsHook")
    }
}
