package org.arkikeskus.launcher.xposed

import android.content.pm.ApplicationInfo
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.callbacks.XC_LoadPackage

/**
 * The module's entry on the legacy Xposed API (`assets/xposed_init`), for frameworks without
 * libxposed API 102. Vector 2.2 loads [FolarkModule] instead (the APK's `META-INF/xposed` targets
 * API 102, which wins there) and hides these legacy classes from it. Both entries hand every
 * package to [FolarkHooks], which does the work.
 *
 * Keeps the names Folark and its module share (authority, extras, compatibility bits) as compile-
 * time constants: they are copied into every user, so no class here is loaded by using them, and
 * code on the API 102 path may read them.
 */
class RecentsHook : IXposedHookLoadPackage {

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        Hooks.use(LegacyBackend)
        // appInfo is read by name: the API stub Folark compiles against lacks that field; the
        // framework's real class has it.
        val app = (Reflect.get(lpparam, "appInfo") as? ApplicationInfo)?.className
        FolarkHooks.onPackage(lpparam.packageName, lpparam.processName, lpparam.isFirstApplication, app, lpparam.classLoader)
    }

    companion object {
        const val FOLARK = "org.arkikeskus.launcher"
        const val SYSTEMUI = "com.android.systemui"
        const val STATE_AUTHORITY = "org.arkikeskus.launcher.recentshook"
        const val EXTRA_TOGGLE = "org.arkikeskus.launcher.extra.TOGGLE"
        const val SEARCH_EXTRA = "org.arkikeskus.launcher.extra.ACTION"
        const val SEARCH_ACTION = "open_search"

        /** Compatibility bits reported to Folark by the launcher hooks. Carried on the "state" call. */
        const val EXTRA_COMPAT = "compat"
        const val HOOK_MAIN = 1   // the Recents command (the button / replace Android's Recents)
        const val HOOK_SEARCH = 2 // the nav-handle long-press that opens Folark search
        const val HOOK_SWIPE = 4  // the swipe-up end target that opens Folark Recents over home
    }
}
