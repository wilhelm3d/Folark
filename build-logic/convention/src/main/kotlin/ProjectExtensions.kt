import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalog
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.kotlin.dsl.getByType

/**
 * Access the `libs` version catalog from inside a convention plugin.
 * MUST be `internal` so it does not leak into consuming module build scripts and shadow the
 * generated type-safe `libs` accessor (which would break `libs.androidx.*` references).
 */
internal val Project.libs: VersionCatalog
    get() = extensions.getByType<VersionCatalogsExtension>().named("libs")

/**
 * Robolectric (4.16) runs Android up to API 36, but Folark's minSdk is 37, and Robolectric refuses
 * to load a test APK whose manifest asks for a newer Android ("Requires newer sdk version #37").
 * So only the unit-test manifest is lowered to [ROBOLECTRIC_SDK] after AGP merges and writes it; the app, its
 * code and lint still see minSdk 37. Drop this once Robolectric ships an Android 17 runtime.
 */
internal fun Project.letRobolectricLoadTestApk() {
    tasks.matching { it.name.matches(Regex("""(process|merge)\w*UnitTestManifest""")) }.configureEach {
        doLast {
            outputs.files.asFileTree.matching { include("**/AndroidManifest.xml") }.forEach { file ->
                val text = file.readText()
                val lowered = text.replace(
                    Regex("""android:minSdkVersion="\d+""""),
                    """android:minSdkVersion="$ROBOLECTRIC_SDK"""",
                )
                if (lowered != text) file.writeText(lowered)
            }
        }
    }
}

/** Lowest Android Robolectric runs, so every test's `@Config(sdk = ...)` can load the APK (see [letRobolectricLoadTestApk]). */
private const val ROBOLECTRIC_SDK = 21
