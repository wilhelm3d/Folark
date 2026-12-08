package org.arkikeskus.launcher.system

import android.content.Context
import android.content.SharedPreferences
import android.util.Xml
import java.io.File
import java.io.StringReader
import org.arkikeskus.launcher.data.root.ShellSafe
import org.arkikeskus.launcher.model.catching
import org.xmlpull.v1.XmlPullParser

/**
 * Brings Folark's own small settings files back from Vector's folder, once.
 *
 * Why: while Folark's module was loaded through the legacy Xposed API, Vector moved Folark's whole
 * SharedPreferences folder into its own (`/data/misc/<id>/prefs/<package>`, because the manifest
 * asks for `xposedminversion` 93). Since the module targets libxposed API 102 Vector no longer does
 * that, so Folark reads its normal folder again, where these files are old or missing. The split
 * history and sizes, pair schedules, taskbar and system-control choices live in [FILES]; the main
 * settings are in DataStore and never moved.
 *
 * How: root lists Vector's folder for this package (its id is random, only root can see it) and
 * reads each file in [FILES] with its modification time. A file is brought over only when Folark's
 * own copy is missing or older, so running again never undoes a newer choice. The values are
 * written through [SharedPreferences], so a file some part of Folark has already opened is updated
 * in memory too. Vector's copies are left where they are (a rollback to the legacy module finds
 * them again). A marker in `noBackupFilesDir` makes it run once; without root it waits for the
 * next start. Every command is fixed text made of Folark's own package name and folder names it
 * checked.
 */
object VectorPrefsImport {
    /**
     * Folark's SharedPreferences files worth keeping: choices and learned values. Not the module's
     * own report file ([org.arkikeskus.launcher.data.ModulePrefs.FILE]): System UI sends it again at
     * each start, and an old copy would only make Settings show a stale state.
     */
    val FILES = listOf(
        "folark_split_history",
        "folark_split_sizes",
        "pair_schedules",
        "system_controls",
        "taskbar",
        "folark_app_colors",
        "share_beside",
        "system_updates_appops",
    )

    /**
     * Marks the import done. "_3": the first two runs on the phone took a failed root command for
     * a missing file and marked themselves done ([RootShell][org.arkikeskus.launcher.data.root.RootShell]
     * failed every second command there); this one runs once more and fills in what is still
     * missing or older (see [run]).
     */
    private const val MARKER = "vector_prefs_imported_3"

    /** What the read command prints for a file Vector's folder does not have. */
    private const val NO_FILE = "-"
    private const val TAG = "Folark"
    private const val PER_USER_RANGE = 100_000

    /** Whether the import has yet to run (one file check; fine on any thread). */
    fun due(context: Context): Boolean = !File(context.noBackupFilesDir, MARKER).exists()

    /**
     * The import itself, with [root] running a command as root (null when it failed). Returns how
     * many files were brought over, or null when root did not answer for the folder or a file
     * (then it runs again at the next start; files brought over already are then newer than
     * Vector's and stay). Blocking.
     */
    internal fun run(context: Context, root: (String) -> String?): Int? {
        val pkg = context.packageName
        if (!ShellSafe.isName(pkg)) return 0
        if (redirected(context)) {
            android.util.Log.i(TAG, "Vector still keeps Folark's settings files in this process; importing at a later start")
            return 0
        }
        val user = android.os.Process.myUid() / PER_USER_RANGE
        val prefs = prefsFolder(user)
        val listing = root("ls -1dt /data/misc/*/$prefs/$pkg 2>/dev/null | head -n 1")
        if (listing == null) {
            android.util.Log.w(TAG, "root could not list Vector's folders; trying again at the next start")
            return null
        }
        val dir = pickDir(listing, prefs, pkg)
        val own = File(context.dataDir, "shared_prefs")
        val imported = mutableListOf<String>()
        val skipped = mutableListOf<String>()
        val unanswered = mutableListOf<String>()
        if (dir != null) {
            for (name in FILES) {
                val file = "$dir/$name.xml"
                // Its time and text, or NO_FILE; null only when root itself failed.
                val output = root("if [ -f '$file' ]; then stat -c %Y '$file' && cat '$file'; else echo $NO_FILE; fi")
                if (output == null) {
                    unanswered += name
                    continue
                }
                val theirs = output.substringBefore('\n').trim().toLongOrNull() ?: continue
                val mine = File(own, "$name.xml").lastModified() / 1000
                if (mine >= theirs) continue
                val values = parse(output.substringAfter('\n'), Xml.newPullParser())
                if (values == null) {
                    skipped += name
                    continue
                }
                if (values.isEmpty()) continue
                if (write(context.getSharedPreferences(name, Context.MODE_PRIVATE), values)) imported += name
            }
        }
        val report = when {
            dir == null -> "no settings files in Vector's folder"
            else -> "brought ${imported.size} settings file(s) over from Vector's folder $imported" +
                (if (skipped.isEmpty()) "" else "; could not read $skipped")
        }
        if (unanswered.isNotEmpty()) {
            android.util.Log.w(TAG, "$report; root did not answer for $unanswered, trying again at the next start")
            return null
        }
        catching { File(context.noBackupFilesDir, MARKER).writeText(imported.size.toString()) }
        android.util.Log.i(TAG, report)
        return imported.size
    }

    /**
     * Whether Vector still sends this process's SharedPreferences to its own folder. It does
     * while it loaded the legacy entry here, which happens right after an update: Folark restarts
     * at once, before Vector has read the new APK. Then the files are still in use where they are,
     * and the import waits for a start under API 102. Writes and deletes one tiny probe file.
     */
    private fun redirected(context: Context): Boolean {
        val probe = "vector_prefs_probe"
        val written = context.getSharedPreferences(probe, Context.MODE_PRIVATE).edit().putBoolean(probe, true).commit()
        val own = File(context.dataDir, "shared_prefs/$probe.xml").exists()
        context.deleteSharedPreferences(probe)
        return written && !own
    }

    /** Vector's prefs folder name for Android user [user] ("prefs", "prefs10", …). */
    internal fun prefsFolder(user: Int): String = if (user == 0) "prefs" else "prefs$user"

    /**
     * The folder in root's [listing] (newest first), if it is exactly Vector's prefs folder for
     * [pkg]: it goes into the next command, so anything else is ignored.
     */
    internal fun pickDir(listing: String, prefs: String, pkg: String): String? {
        val shape = Regex("^/data/misc/[A-Za-z0-9-]+/${Regex.escape(prefs)}/${Regex.escape(pkg)}$")
        return listing.lineSequence().map { it.trim() }.firstOrNull { shape.matches(it) }
    }

    /**
     * The values of one SharedPreferences file ([xml] as Android writes it: a `<map>` of `<string>`,
     * `<int>`, `<long>`, `<float>`, `<boolean>` and `<set>`), or null when it is not one. Read with
     * [parser], a pull parser as Android itself uses for these files (the app passes
     * `Xml.newPullParser()`; tests pass kxml2's). Entries of other kinds are skipped; no DOCTYPE is
     * processed.
     */
    internal fun parse(xml: String, parser: XmlPullParser): Map<String, Any>? = catching {
        parser.setInput(StringReader(xml))
        var event = parser.eventType
        while (event != XmlPullParser.START_TAG && event != XmlPullParser.END_DOCUMENT) event = parser.next()
        if (event != XmlPullParser.START_TAG || parser.name != "map") return null
        val values = LinkedHashMap<String, Any>()
        event = parser.next()
        while (event != XmlPullParser.END_DOCUMENT && !(event == XmlPullParser.END_TAG && parser.depth == 1)) {
            if (event == XmlPullParser.START_TAG && parser.depth == 2) {
                val name = parser.getAttributeValue(null, "name")
                val raw = parser.getAttributeValue(null, "value")
                val value: Any? = when (parser.name) {
                    "string" -> parser.nextText()
                    "int" -> raw?.toIntOrNull()
                    "long" -> raw?.toLongOrNull()
                    "float" -> raw?.toFloatOrNull()
                    "boolean" -> raw?.toBooleanStrictOrNull()
                    "set" -> readSet(parser)
                    else -> null
                }
                if (name != null && value != null) values[name] = value
            }
            event = parser.next()
        }
        values
    }.getOrNull()

    /** The `<string>` items of the `<set>` [parser] stands on; leaves it on the set's end tag. */
    private fun readSet(parser: XmlPullParser): Set<String> {
        val strings = LinkedHashSet<String>()
        val depth = parser.depth
        var event = parser.next()
        while (event != XmlPullParser.END_DOCUMENT && !(event == XmlPullParser.END_TAG && parser.depth == depth)) {
            if (event == XmlPullParser.START_TAG && parser.depth == depth + 1 && parser.name == "string") {
                strings += parser.nextText()
            }
            event = parser.next()
        }
        return strings
    }

    /** Puts [values] into [prefs] (keeping keys that only exist there); true once written. */
    private fun write(prefs: SharedPreferences, values: Map<String, Any>): Boolean {
        val edit = prefs.edit()
        for ((key, value) in values) {
            when (value) {
                is String -> edit.putString(key, value)
                is Int -> edit.putInt(key, value)
                is Long -> edit.putLong(key, value)
                is Float -> edit.putFloat(key, value)
                is Boolean -> edit.putBoolean(key, value)
                is Set<*> -> edit.putStringSet(key, value.filterIsInstance<String>().toSet())
            }
        }
        return edit.commit()
    }
}
