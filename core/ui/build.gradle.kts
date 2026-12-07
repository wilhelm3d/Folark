plugins {
    id("arkikeskus.android.library")
    id("arkikeskus.android.compose")
}

android {
    namespace = "org.arkikeskus.launcher.ui"
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:data"))
    implementation(project(":core:designsystem"))
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.coil.compose)
    // collectAsStateWithLifecycle: the shared second ticker stops while home is behind an app.
    implementation(libs.androidx.lifecycle.runtime.compose)

    // JVM unit tests (pure icon/label sizing).
    testImplementation(libs.junit)
    testImplementation(libs.google.truth)
}
