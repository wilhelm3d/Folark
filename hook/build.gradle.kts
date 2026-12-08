plugins {
    id("arkikeskus.android.library")
    id("arkikeskus.android.hilt")
}

// The Vector (LSPosed) module lives here, alone, so it cannot quietly use app-only machinery: its
// files compile against the Xposed API stub (provided by Vector at runtime), :core:model and
// :core:data — and nothing else. The classes stay in the APK under the same package
// (org.arkikeskus.launcher.xposed), so the manifest's provider entry and Vector's class scan
// are unchanged; :app depends on this module and ships the code.
android {
    namespace = "org.arkikeskus.launcher.hook"
}

dependencies {
    implementation(project(":core:data"))
    implementation(project(":core:model"))
    // Platform: which Android System UI runs on, for the self-test report (no Build.VERSION here).
    implementation(project(":core:device"))

    // The Xposed API is compile-only on purpose: a project() or implementation dependency leaked
    // the stub classes into classes.dex once (see settings.gradle.kts), and at runtime the module
    // host provides the real de.robv.android.xposed classes.
    compileOnly(files("$rootDir/app/libs/xposed-api-stub.jar"))
    // libxposed API 102 (FolarkModule, ModernBackend), vendored because upstream publishing
    // stopped; Apache 2.0, see libs/libxposed-api-LICENSE.txt. Compile-only for the same reason as
    // the stub: Vector provides these classes and refuses a module that bundles its own copy.
    compileOnly(files("libs/libxposed-api-102.0.0.jar"))

    // The tests name FolarkModule (the class META-INF/xposed/java_init.list must list), which
    // needs its API superclass on the test classpath.
    testImplementation(files("libs/libxposed-api-102.0.0.jar"))
    testImplementation(libs.junit)
    testImplementation(libs.google.truth)
}
