// AGP 9 ships built-in Kotlin (default KGP). Bump it to our target Kotlin so we get the newest
// language version AND a matching Compose compiler. See https://kotl.in/gradle/agp-built-in-kotlin
buildscript {
    dependencies {
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.0")
    }
}

// Declare plugins on the build classpath (apply false) so convention plugins in build-logic
// can apply them by id in each module.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.compose.compiler) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt) apply false
    alias(libs.plugins.detekt)
    // String check and Settings search index before every build (build-logic: RepoChecksConventionPlugin).
    id("arkikeskus.repo.checks")
}

//
// Static analysis for every module, from one task: `./gradlew detekt` (and `check`). The baseline in
// config/detekt records what the tree looked like when the gate went in, so only findings added
// afterwards fail the build; run `./gradlew detektBaseline` after fixing a batch to shrink it.
// The source list is set by hand because the plugin lives on the root project, which has no sources
// of its own: every module's src/main and src/test, Kotlin and Java.
detekt {
    parallel = true
    buildUponDefaultConfig = true
    config.setFrom(file("config/detekt/detekt.yml"))
    baseline = file("config/detekt/baseline.xml")
    source.setFrom(
        subprojects.flatMap { sub ->
            listOf("main", "test").flatMap { set ->
                listOf("kotlin", "java").map { lang -> sub.file("src/$set/$lang") }
            }
        },
    )
}
