plugins {
    id("arkikeskus.android.feature")
}

android {
    namespace = "org.arkikeskus.launcher.feature.settings"
    testOptions.unitTests.isIncludeAndroidResources = true
    // Screenshot references (src/test/screenshots): -Pfolark.recordScreenshots writes them anew.
    testOptions.unitTests.all {
        it.systemProperty("folark.recordScreenshots", project.hasProperty("folark.recordScreenshots").toString())
        it.inputs.files(project.fileTree("src/test/screenshots"))
    }
}

dependencies {
    implementation(project(":core:data"))
    implementation(project(":core:system"))
    implementation(project(":core:root"))
    implementation(project(":core:model"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:ui"))
    implementation(project(":core:device"))
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.compose.material.icons.extended)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.google.truth)
    testImplementation(libs.androidx.datastore.preferences)
    testImplementation(libs.androidx.test.core.ktx)
    testImplementation(libs.androidx.room.runtime)
    testImplementation(libs.robolectric)
    testImplementation(libs.coil.core)
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
