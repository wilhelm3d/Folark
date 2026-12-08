plugins {
    id("arkikeskus.android.library")
    id("arkikeskus.android.compose")
}

android {
    namespace = "org.arkikeskus.launcher.system"
}

// The system layer: every way Folark reaches into Android beyond an app's own rights (the Vector
// module in System UI, root, the DUMP grant, the accessibility service) behind one SystemBridge,
// the overlay window hosts, and System UI's state. The data layer, the screens and the app build on
// it; it builds only on the model and the root shell.
dependencies {
    implementation(project(":core:model"))
    api(project(":core:root"))
    // Hidden Android classes (TaskStackListener) at compile time only; the real ones are on the device.
    compileOnly(files("$rootDir/app/libs/hidden-api-stub.jar"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)
    // @Immutable on the state models (the compose runtime; foundation keeps the offline cache's versions).
    implementation(libs.androidx.compose.foundation)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.google.truth)
    testImplementation(libs.kxml2)
}
