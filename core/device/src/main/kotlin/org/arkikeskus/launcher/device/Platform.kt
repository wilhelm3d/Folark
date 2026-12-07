package org.arkikeskus.launcher.device

import android.os.Build
import androidx.annotation.ChecksSdkIntAtLeast

/**
 * The one place that asks which Android the phone runs. Folark is built for the razr fold on
 * Android 17 (minSdk 37) and is kept working on Android 18, so the only questions left are "is this
 * Android 18 or newer?" and the build's own names. Every other module asks here: the repo check
 * `checkSdkGates` stops the build when `Build.VERSION` appears anywhere else, so a version gate can
 * always be found (and removed again) in one file.
 */
object Platform {
    /** Android 17, the oldest Android Folark installs on (minSdk). */
    const val ANDROID_17 = 37

    /** Android 18, the next one Folark is prepared for (PLAN.md WP12). */
    const val ANDROID_18 = 38

    /** The running Android's API level. */
    val sdk: Int get() = Build.VERSION.SDK_INT

    /** Whether the phone runs Android 18 or newer: memory budgets, new haptics, new hook targets. */
    @get:ChecksSdkIntAtLeast(api = ANDROID_18)
    val isAndroid18OrNewer: Boolean get() = Build.VERSION.SDK_INT >= ANDROID_18

    /** Whether the running Android is at least [api]; for gates newer than [ANDROID_18] later on. */
    @ChecksSdkIntAtLeast(parameter = 0)
    fun atLeast(api: Int): Boolean = Build.VERSION.SDK_INT >= api

    /** The build's incremental name (Motorola's build number), for "an update was installed" checks. */
    val buildIncremental: String get() = Build.VERSION.INCREMENTAL.orEmpty()

    /** The Android version as the user knows it ("17"), for Support and reports. */
    val release: String get() = Build.VERSION.RELEASE.orEmpty()
}
