package checks

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.File

/**
 * Every call past an ordinary app's rights goes through `SystemBridge` (`:core:system`), which
 * picks the back-end (module, root, DUMP, accessibility) and says what happened. A screen or the
 * data layer that calls a back-end directly skips that choice and its fallback, so it fails here.
 * The back-ends themselves (`:core:system`, `:core:root`) and the Vector module (`:hook`, which
 * *is* the module back-end, inside System UI) are not checked. Types and protocol constants
 * (`ShellSplit.SplitTask`, `SplitThree.SNAP_*`, `RootGrants.DUMP`) stay usable everywhere.
 */
object SystemCallChecks {
    /** Module folders whose sources are back-ends and may call them. */
    val BACKEND_DIRS = listOf("core/system/", "core/root/", "hook/")

    private val forbidden = Regex(
        listOf(
            """\bShellSplit\.[a-z]\w*""",
            """\bRootShell\.(run|runBytes|available|close)\b""",
            """\bRootTasks\.\w+\(""",
            """\bOpenTasks\.(list|topResumed|changes|listFromDump)\b""",
            """\bSplitThree\.(snap|snapFractions|addThird|currentSnap|startIntentAndTask|splitSelect|startSplitTasks|selectThird|requestEvents)\(""",
            """\bRootGrants\.(grant|grantEverything|grantRuntime|allowOverlay|makeDefaultHome|restoreIfNeeded)\(""",
            """\bSystemTaskbar\.apply\(""",
            """\bSystemUpdates\.(setEnabled|allowed)\(""",
            """\bSystemUiIsland\.(show|move|hide|ask|privacy)\(""",
        ).joinToString("|"),
    )

    /** Every `path:line: text` that calls a back-end directly outside [BACKEND_DIRS]. */
    fun check(files: Collection<File>, root: File): List<String> =
        files.filter { it.isFile && it.name.endsWith(".kt") }
            .map { it to it.relativeTo(root).invariantSeparatorsPath }
            .filter { (_, path) -> BACKEND_DIRS.none { path.startsWith(it) } }
            .sortedBy { it.second }
            .flatMap { (file, path) ->
                file.readLines().mapIndexedNotNull { i, line ->
                    val code = line.substringBefore("//").trim()
                    if (code.startsWith("*") || code.startsWith("/*") || !forbidden.containsMatchIn(code)) null
                    else "$path:${i + 1}: ${line.trim()}"
                }
            }
}

/** Fails the build, with every place listed, when a back-end is called around SystemBridge. */
abstract class CheckSystemCallsTask : DefaultTask() {
    /** Every module's main Kotlin sources. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    /** The repository's root folder, so the messages show short paths. */
    @get:Internal
    abstract val rootPath: Property<String>

    /** What was found (empty when all is well); lets Gradle skip the check while nothing changed. */
    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun check() {
        val problems = SystemCallChecks.check(sources.files, File(rootPath.get()))
        report.get().asFile.apply { parentFile.mkdirs() }.writeText(problems.joinToString("\n"))
        if (problems.isNotEmpty()) {
            throw GradleException(
                "A system back-end is called directly; go through SystemBridge (:core:system):\n" +
                    problems.joinToString("\n"),
            )
        }
    }
}
