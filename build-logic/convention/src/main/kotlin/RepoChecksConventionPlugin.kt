import checks.CheckSdkGatesTask
import checks.CheckStringsTask
import checks.CheckSystemCallsTask
import checks.GenerateSettingsIndexTask
import checks.SettingsIndexGenerator
import org.gradle.api.Plugin
import org.gradle.api.Project
import java.io.File

/**
 * Repository checks that run with every build (applied to the root project):
 *  - `checkStrings`: string resources aapt2 would refuse (unescaped apostrophe, two non-positional
 *    "%", a bare "&") fail at once, all listed, before any module builds;
 *  - `generateSettingsIndex`: the search index of Settings is written from the settings screens
 *    before :feature:settings builds, so a new setting is always findable;
 *  - `checkSdkGates` ("NoRawSdkCheck"): `Build.VERSION` is read only in `Platform` (:core:device).
 *  - `checkSystemCalls`: back-ends (root, DUMP, the module) are called only through `SystemBridge`.
 * All are plain Kotlin (no Python needed) and run before each module's `preBuild`.
 */
class RepoChecksConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        require(this == rootProject) { "arkikeskus.repo.checks belongs on the root project" }
        val root = rootDir

        val checkStrings = tasks.register("checkStrings", CheckStringsTask::class.java) {
            group = "verification"
            description = "Finds string resources aapt2 would refuse, before the build gets there."
            for (sub in subprojects) {
                stringFiles.from(fileTree(File(sub.projectDir, "src/main/res")) { include("values*/*.xml") })
            }
            rootPath.set(root.absolutePath)
            report.set(layout.buildDirectory.file("repo-checks/strings.txt"))
        }

        val checkSdkGates = tasks.register("checkSdkGates", CheckSdkGatesTask::class.java) {
            group = "verification"
            description = "Finds Build.VERSION reads outside Platform (:core:device)."
            for (sub in subprojects) {
                sources.from(fileTree(File(sub.projectDir, "src/main")) { include("**/*.kt") })
            }
            rootPath.set(root.absolutePath)
            report.set(layout.buildDirectory.file("repo-checks/sdk-gates.txt"))
        }

        val checkSystemCalls = tasks.register("checkSystemCalls", CheckSystemCallsTask::class.java) {
            group = "verification"
            description = "Finds back-end calls (root, DUMP, the module) that go around SystemBridge."
            for (sub in subprojects) {
                sources.from(fileTree(File(sub.projectDir, "src/main")) { include("**/*.kt") })
            }
            rootPath.set(root.absolutePath)
            report.set(layout.buildDirectory.file("repo-checks/system-calls.txt"))
        }

        val settingsDir = File(root, "feature/settings/src/main/kotlin/org/arkikeskus/launcher/feature/settings")
        val settingsIndex = tasks.register("generateSettingsIndex", GenerateSettingsIndexTask::class.java) {
            group = "build"
            description = "Writes the Settings search index from the settings screens."
            sources.from(fileTree(settingsDir) {
                include("*.kt")
                exclude(SettingsIndexGenerator.INDEX_FILE)
            })
            indexPath.set(File(settingsDir, SettingsIndexGenerator.INDEX_FILE).absolutePath)
        }

        subprojects {
            val isSettings = path == ":feature:settings"
            tasks.matching { it.name == "preBuild" }.configureEach {
                dependsOn(checkStrings)
                dependsOn(checkSdkGates)
                dependsOn(checkSystemCalls)
                if (isSettings) dependsOn(settingsIndex)
            }
        }
    }
}
