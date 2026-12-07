plugins {
    id("arkikeskus.android.library")
    id("arkikeskus.android.compose")
}

// The phone itself: which Android it runs (Platform), where the camera holes are (CutoutGeometry)
// and which screen Folark is on (RazrFoldProfile). It sits low in the module graph so every other
// module, the Vector module included, can ask it instead of reading Build.VERSION or insets itself.
android {
    namespace = "org.arkikeskus.launcher.device"
}

dependencies {
    implementation(project(":core:model"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.compose.foundation)

    testImplementation(libs.junit)
    testImplementation(libs.google.truth)
}
