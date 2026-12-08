package org.arkikeskus.launcher.system

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.kxml2.io.KXmlParser

/**
 * The one-time import reads files Folark can't look at again later (it runs once), so every value
 * kind SharedPreferences writes must come through, also as empty elements (`<int … />`, an empty
 * `<set … />`: the split history and pair schedules on the phone have them), and the folder root
 * reports must be exactly Vector's prefs folder before it goes into the next root command.
 */
class VectorPrefsImportTest {
    private val pkg = "org.arkikeskus.launcher"

    private fun parse(xml: String) = VectorPrefsImport.parse(xml, KXmlParser())

    @Test
    fun `reads every value kind SharedPreferences writes`() {
        val xml = """
            <?xml version='1.0' encoding='utf-8' standalone='yes' ?>
            <map>
                <string name="text">a &amp; b &lt;c&gt;</string>
                <int name="count" value="25" />
                <long name="at" value="1796682363686" />
                <float name="ratio" value="0.5" />
                <boolean name="hidden_here" value="true" />
                <set name="tags">
                    <string>one</string>
                    <string>two</string>
                </set>
                <null name="gone" />
                <string name="after">still read</string>
            </map>
        """.trimIndent()
        assertThat(parse(xml)).containsExactly(
            "text", "a & b <c>",
            "count", 25,
            "at", 1796682363686L,
            "ratio", 0.5f,
            "hidden_here", true,
            "tags", setOf("one", "two"),
            "after", "still read",
        )
    }

    @Test
    fun `empty elements and keys with odd characters come through`() {
        val history = """
            <?xml version='1.0' encoding='utf-8' standalone='yes' ?>
            <map>
                <string name="times_a.b|c.d">1,2,3</string>
                <int name="ignored_a.b|c.d" value="2" />
                <string name="empty"></string>
            </map>
        """.trimIndent()
        assertThat(parse(history)).containsExactly("times_a.b|c.d", "1,2,3", "ignored_a.b|c.d", 2, "empty", "")

        val schedules = """
            <?xml version='1.0' encoding='utf-8' standalone='yes' ?>
            <map>
                <set name="scheduled" />
            </map>
        """.trimIndent()
        assertThat(parse(schedules)).containsExactly("scheduled", emptySet<String>())
    }

    @Test
    fun `an empty map is empty, anything else is not a prefs file`() {
        assertThat(parse("<map />")).isEmpty()
        assertThat(parse("<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map />")).isEmpty()
        assertThat(parse("<other><int name=\"a\" value=\"1\"/></other>")).isNull()
        assertThat(parse("not xml")).isNull()
        assertThat(parse("")).isNull()
    }

    @Test
    fun `only Vector's prefs folder for Folark is taken`() {
        val good = "/data/misc/85cbfa5a-f8d4-4741-8c6b-e23b72f3b401/prefs/$pkg"
        assertThat(VectorPrefsImport.pickDir("$good\n", "prefs", pkg)).isEqualTo(good)
        assertThat(VectorPrefsImport.pickDir("", "prefs", pkg)).isNull()
        assertThat(VectorPrefsImport.pickDir("/data/misc/x y/prefs/$pkg", "prefs", pkg)).isNull()
        assertThat(VectorPrefsImport.pickDir("/data/misc/abc/prefs/$pkg'; rm -rf /", "prefs", pkg)).isNull()
        assertThat(VectorPrefsImport.pickDir("/data/misc/abc/prefs10/$pkg", "prefs", pkg)).isNull()
        assertThat(VectorPrefsImport.pickDir("/data/misc/abc/prefs/other.app", "prefs", pkg)).isNull()
    }

    @Test
    fun `other Android users have their own prefs folder`() {
        assertThat(VectorPrefsImport.prefsFolder(0)).isEqualTo("prefs")
        assertThat(VectorPrefsImport.prefsFolder(10)).isEqualTo("prefs10")
    }

    @Test
    fun `the module's own report file is not imported`() {
        assertThat(VectorPrefsImport.FILES).doesNotContain("folark_recents_hook")
        assertThat(VectorPrefsImport.FILES).containsAtLeast("folark_split_history", "pair_schedules", "taskbar")
    }
}
