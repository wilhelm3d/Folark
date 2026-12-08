package org.arkikeskus.launcher.xposed

import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface
import org.arkikeskus.launcher.model.catching

/**
 * The module's entry on libxposed API 102 (`META-INF/xposed/java_init.list`), what Vector 2.2
 * loads: an APK whose `module.prop` targets API 101 or later is loaded through this entry only,
 * and the legacy `assets/xposed_init` ([RecentsHook]) is left for frameworks without it.
 *
 * Why API 102: it is Vector's maintained API (the legacy one is kept for old modules), its hooks
 * report what failed instead of hiding it, and it replaces the module in a running process: with
 * `autoHotReload` in `module.prop`, a Folark update reaches System UI and the launcher without a
 * restart ([onHotReloading], [onHotReloaded]).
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

    /**
     * A newer Folark is about to replace this copy of the module in this process. Everything this
     * copy started stops, its hooks only pass calls through from here on, and what the next copy
     * can't find by itself (System UI's objects, the hooked class loaders) is handed over. Always
     * accepted: there is nothing a running copy has to finish first.
     */
    override fun onHotReloading(param: XposedModuleInterface.HotReloadingParam): Boolean {
        val handover = Generation.retire()
        param.setSavedInstanceState(handover)
        return true
    }

    /**
     * This copy replaces an older one ([onHotReloading] ran there). It hooks every package the old
     * copy had hooked, with what that copy handed over, and only then takes the old hooks out:
     * they have only passed calls through since the old copy retired, so nothing is applied
     * twice and nothing goes unhooked in between. Vector calls neither [onModuleLoaded] nor
     * [onPackageReady] for this copy.
     */
    override fun onHotReloaded(param: XposedModuleInterface.HotReloadedParam) {
        processName = param.processName
        Hooks.use(ModernBackend(this))
        Generation.receive(param.savedInstanceState)
        val again = FolarkHooks.resume(processName)
        var removed = 0
        param.oldHookHandles.forEach { old -> catching { old.unhook() }.onSuccess { removed++ } }
        if (again > 0) Hooks.log("updated in place: $again package(s) hooked by the new code, $removed old hook(s) removed")
    }
}
