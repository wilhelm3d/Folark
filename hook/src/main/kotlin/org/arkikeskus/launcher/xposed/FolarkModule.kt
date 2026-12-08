package org.arkikeskus.launcher.xposed

import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface

/**
 * The module's entry on libxposed API 102 (`META-INF/xposed/java_init.list`), what Vector 2.2
 * loads: an APK whose `module.prop` targets API 101 or later is loaded through this entry only,
 * and the legacy `assets/xposed_init` ([RecentsHook]) is left for frameworks without it.
 *
 * Why API 102: it is Vector's maintained API (the legacy one is kept for old modules), its hooks
 * report what failed instead of hiding it, and it can replace a module in a running process,
 * which later lets a Folark update reach System UI without a restart.
 *
 * Vector creates this class very early in each process of the module's scope, so the constructor
 * does nothing; [onModuleLoaded] picks the hook back-end and [onPackageReady] hands each package
 * (with its class loader) to [FolarkHooks], as the legacy entry does.
 */
class FolarkModule : XposedModule() {
    /** This process's name, as Vector reported it when the module was loaded. */
    @Volatile private var processName: String? = null

    override fun onModuleLoaded(param: XposedModuleInterface.ModuleLoadedParam) {
        processName = param.processName
        Hooks.use(ModernBackend(this))
    }

    override fun onPackageReady(param: XposedModuleInterface.PackageReadyParam) {
        FolarkHooks.onPackage(
            packageName = param.packageName,
            processName = processName,
            isFirst = param.isFirstPackage,
            appClass = param.applicationInfo.className,
            loader = param.classLoader,
        )
    }
}
