plugins {
    id("arkikeskus.android.feature")
}

android {
    namespace = "org.arkikeskus.launcher.feature.home"
    testOptions.unitTests.isIncludeAndroidResources = true
    // Screenshot references (src/test/screenshots): -Pfolark.recordScreenshots writes them anew.
    testOptions.unitTests.all {
        it.systemProperty("folark.recordScreenshots", project.hasProperty("folark.recordScreenshots").toString())
        it.inputs.files(project.fileTree("src/test/screenshots"))
    }
    defaultConfig {
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
}

dependencies {
    implementation(project(":core:data"))
    implementation(project(":core:system"))
    implementation(project(":core:model"))
    implementation(project(":core:root"))
    implementation(project(":core:ui"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:launcher"))
    implementation(project(":core:device"))
    implementation(project(":feature:taskbar"))
    implementation(libs.androidx.window)
    implementation(libs.androidx.compose.material.icons.extended)
    testImplementation(libs.junit)
    testImplementation(libs.google.truth)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.google.truth)
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
