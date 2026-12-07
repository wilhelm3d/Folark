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
 * "NoRawSdkCheck": Android version gates belong in `Platform` (`:core:device`) only. Folark is built
 * for Android 17 (minSdk 37) and kept ready for Android 18; a `Build.VERSION` read elsewhere is
 * either dead (always true at minSdk 37) or a gate that should be findable in one file when
 * Android 18 arrives. Comments and the `Platform` file itself are skipped.
 */
object SdkGateChecks {
    /** The file allowed to read Build.VERSION. */
    const val PLATFORM_FILE = "Platform.kt"

    private val pattern = Regex("""\bBuild\.VERSION(_CODES)?\.""")

    /** Every `path:line: text` that reads Build.VERSION outside [PLATFORM_FILE]. */
    fun check(files: Collection<File>, root: File): List<String> =
        files.filter { it.isFile && it.name.endsWith(".kt") && it.name != PLATFORM_FILE }
            .sortedBy { it.path }
            .flatMap { file ->
                file.readLines().mapIndexedNotNull { i, line ->
                    val code = line.substringBefore("//").trim()
                    if (code.startsWith("*") || code.startsWith("/*") || !pattern.containsMatchIn(code)) {
                        null
                    } else {
                        "${file.relativeTo(root).invariantSeparatorsPath}:${i + 1}: ${line.trim()}"
                    }
                }
            }
}

/** Fails the build, with every place listed, when Build.VERSION is read outside Platform. */
abstract class CheckSdkGatesTask : DefaultTask() {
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
        val problems = SdkGateChecks.check(sources.files, File(rootPath.get()))
        report.get().asFile.apply { parentFile.mkdirs() }.writeText(problems.joinToString("\n"))
        if (problems.isNotEmpty()) {
            throw GradleException(
                "Build.VERSION is read outside Platform (:core:device); ask Platform instead:\n" +
                    problems.joinToString("\n"),
            )
        }
    }
}
