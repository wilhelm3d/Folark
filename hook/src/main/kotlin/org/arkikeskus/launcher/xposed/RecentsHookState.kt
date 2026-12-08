package org.arkikeskus.launcher.xposed

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.arkikeskus.launcher.data.ModulePrefs
import org.arkikeskus.launcher.data.SettingsRepository
import org.arkikeskus.launcher.data.SplitEvents
import org.arkikeskus.launcher.data.SplitOutcome
import org.arkikeskus.launcher.data.SplitThree
import org.arkikeskus.launcher.model.ScreenType
import org.arkikeskus.launcher.system.IslandHost
import org.arkikeskus.launcher.system.ModuleSelfTest
import org.arkikeskus.launcher.system.SystemUiIsland
import org.arkikeskus.launcher.model.catching

/**
 * Answers Folark's Vector module ([RecentsHook]) in the system launcher: is Settings ▸ Recents ▸
 * Replace Android's Recents on? Gives out that one yes/no, nothing else, and notes when the module
 * last asked (shown in Settings as "module active").
 *
 * Every method is dispatched through [handlers] and checks who is calling before anything else.
 * The module reaches the handlers two ways: through this provider (its first call, which also
 * starts Folark when it isn't running, and a fallback), and from then on through Folark's one
 * binder ([FolarkLink]), which the provider hands out.
 * The settings it hands out come from [HookStateCache] (kept current by the app's own settings
 * stream); only when the app has not produced a snapshot yet does a question read DataStore once,
 * briefly, on the binder thread.
 */
class RecentsHookState : ContentProvider() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Deps {
        fun settingsRepository(): SettingsRepository
        fun hookStateCache(): HookStateCache
    }

    /** The app's object graph, looked up once (from the first call on). */
    @Volatile private var deps: Deps? = null

    /** One handler per call method, all behind the caller checks they each need. */
    private val handlers: Map<String, (caller: Caller, arg: String?, extras: Bundle?) -> Bundle?> by lazy {
        buildMap {
            put(FolarkLink.METHOD_LINK) { caller, _, _ -> onLink(caller) }
            put("state") { caller, _, extras -> state(caller, extras) }
            put(SystemUnlock.METHOD_UNLOCK) { caller, _, extras -> onUnlock(caller, extras) }
            for (method in listOf(SplitThree.METHOD_READY, SplitThree.METHOD_RESULT, SplitEvents.METHOD_EVENT)) {
                put(method) { caller, arg, extras -> onSplit(caller, method, arg, extras) }
            }
            put(StatusBarPaddingHook.METHOD) { caller, _, _ -> statusBarPadding(caller) }
            put(DividerStopsHook.METHOD) { caller, _, _ -> dividerStops(caller) }
            put(org.arkikeskus.launcher.data.ShadeDock.METHOD) { caller, _, extras -> shadeDock(caller, extras) }
            put(ModulePrefs.METHOD_BUILD) { caller, _, extras -> onModuleBuild(caller, extras) }
            put(ModuleSelfTest.METHOD) { caller, _, extras -> onSelfTest(caller, extras) }
            put(IslandHost.METHOD_LINK) { caller, _, extras -> onIslandLink(caller, extras) }
        }
    }

    /**
     * Folark's end of the one binder ([FolarkLink]): the module's calls arrive here once linked,
     * answered by the same [handlers] as the provider's calls, with the caller taken from the
     * binder's uid instead of the provider's calling package.
     */
    private val link: FolarkLinkBinder by lazy {
        FolarkLinkBinder { uid, method, arg, extras ->
            val context = context ?: return@FolarkLinkBinder null
            handlers[method]?.invoke(Caller.ofUid(context, uid), arg, extras)
        }
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? =
        handlers[method]?.invoke(Caller(setOfNotNull(callingPackage)), arg, extras)

    /** The module's packages: the system launchers and System UI ([R.array.xposed_scope]). */
    private fun scope(context: android.content.Context): Set<String> =
        catching { context.resources.getStringArray(org.arkikeskus.launcher.hook.R.array.xposed_scope).toSet() }
            .getOrDefault(emptySet())

    /**
     * The module asks for Folark's binder ([FolarkLink]); its later calls go over it. Only the
     * module's own packages get it, and each call on it checks its caller again.
     */
    private fun onLink(caller: Caller): Bundle? {
        val context = context ?: return null
        if (!caller.isAnyOf(scope(context))) return null
        return Bundle().apply {
            putBinder(FolarkLink.EXTRA_BINDER, link)
            putInt(FolarkLink.EXTRA_VERSION, FolarkLink.VERSION)
        }
    }

    /** The launcher's two Recents questions (and a note that the module is alive). */
    private fun state(caller: Caller, extras: Bundle?): Bundle? {
        val context = context ?: return null
        // Only the launchers in the module's scope ask this (anyone else could fake "module active").
        if (!caller.isAnyOf(scope(context))) return null
        // Record that the module is alive first, so Folark shows it active even if the settings
        // below are briefly not ready (the launcher may call this very early).
        catching {
            val edit = context.getSharedPreferences(ModulePrefs.FILE, 0).edit()
                .putLong(ModulePrefs.SEEN_AT, System.currentTimeMillis())
            // Which gesture hooks this launcher build allowed (RecentsHook.HOOK_*); shown in Settings.
            if (extras?.containsKey(RecentsHook.EXTRA_COMPAT) == true) {
                edit.putInt(ModulePrefs.COMPAT, extras.getInt(RecentsHook.EXTRA_COMPAT))
            }
            edit.apply()
        }
        val cache = ensureCache()
        return Bundle().apply {
            putBoolean("replace", cache?.replaceRecents ?: false)
            putBoolean("search", cache?.navHandleSearch ?: false)
        }
    }

    /** System UI says which Folark install its module code comes from (ModulePrefs.systemUiOutdated). */
    private fun onModuleBuild(caller: Caller, extras: Bundle?): Bundle? {
        if (!caller.isSystemUi) return null
        val context = context ?: return null
        val build = extras?.getLong(ModulePrefs.EXTRA_BUILD, 0L) ?: 0L
        context.getSharedPreferences(ModulePrefs.FILE, 0).edit().putLong(ModulePrefs.SYSTEMUI_BUILD, build).apply()
        return Bundle().apply { putBoolean(ModulePrefs.EXTRA_BUILD, true) }
    }

    /**
     * System UI's self-test after the module installed there (HookSelfTest): stored for Settings ▸
     * Support ▸ System access. Only System UI may send it, so no app can fake a healthy module.
     */
    private fun onSelfTest(caller: Caller, extras: Bundle?): Bundle? {
        if (!caller.isSystemUi) return null
        val context = context ?: return null
        val report = ModuleSelfTest.fromBundle(extras) ?: return null
        report.save(context)
        return Bundle().apply { putBoolean(ModuleSelfTest.EXTRA_STORED, true) }
    }

    /**
     * System UI's module offers its island host ([IslandHostHook]). Only System UI may: an app that
     * slipped Folark a host of its own would get the island's surface (and with it what it shows).
     */
    private fun onIslandLink(caller: Caller, extras: Bundle?): Bundle? {
        if (!caller.isSystemUi) return null
        val context = context ?: return null
        val binder = extras?.getBinder(IslandHost.EXTRA_HOST) ?: return null
        val linked = SystemUiIsland.link(context, binder, extras.getInt(IslandHost.EXTRA_VERSION))
        return Bundle().apply { putBoolean(IslandHost.EXTRA_LINKED, linked) }
    }

    /**
     * System UI only: split requests and reports (the module's [SplitThreeHook] there). "Ready" is
     * answered: the module tries it again until Folark has heard it (after a boot Folark can't be
     * reached before the first unlock).
     */
    private fun onSplit(caller: Caller, method: String, arg: String?, extras: Bundle?): Bundle? {
        if (!caller.isSystemUi) return null
        val context = context ?: return null
        when (method) {
            SplitThree.METHOD_READY -> {
                val startedAt = extras?.getLong(SplitThree.EXTRA_STARTED_AT)?.takeIf { it > 0L }
                val sinceBoot = extras?.getLong(SplitThree.EXTRA_SINCE_BOOT, -1L)?.takeIf { it >= 0L }
                if (SplitThree.onReady(context, startedAt, sinceBoot)) {
                    // System UI restarted right after a split request: the crash guard paused them.
                    Handler(Looper.getMainLooper()).post {
                        Toast.makeText(context, org.arkikeskus.launcher.hook.R.string.split_native_paused, Toast.LENGTH_LONG).show()
                    }
                }
                return Bundle().apply { putBoolean(SplitThree.EXTRA_OK, true) }
            }
            SplitThree.METHOD_RESULT -> SplitThree.onResult(context, arg, SplitOutcome.from(extras))
            else -> extras?.let { SplitEvents.onEvent(it) }
        }
        return null
    }

    /** System UI (the module's [StatusBarPaddingHook]) asks how much room to keep at the status bar's ends. */
    private fun statusBarPadding(caller: Caller): Bundle? {
        if (!caller.isSystemUi) return null
        val cache = ensureCache() ?: return null
        val on = cache.statusBarOn ?: return null
        return Bundle().apply {
            putBoolean(StatusBarPaddingHook.EXTRA_ON, on)
            putInt(StatusBarPaddingHook.EXTRA_INNER, cache.statusBarInner ?: 0)
            putInt(StatusBarPaddingHook.EXTRA_COVER, cache.statusBarCover ?: 0)
            putInt(StatusBarPaddingHook.EXTRA_SHADE, cache.shadeHeight ?: 100)
            putBoolean(StatusBarPaddingHook.EXTRA_BESIDE_DOCK, cache.shadeBesideDock ?: true)
        }
    }

    /** For the module's [DividerStopsHook] (System UI only): whether the divider stops at 30/50/70. */
    private fun dividerStops(caller: Caller): Bundle? {
        if (!caller.isSystemUi) return null
        val cache = ensureCache()
        return Bundle().apply {
            putBoolean(DividerStopsHook.EXTRA_ON, cache?.dividerOn ?: true)
            putBoolean(DividerStopsHook.EXTRA_FREE, cache?.dividerFree ?: true)
            putString(DividerStopsHook.EXTRA_LOCK, cache?.dividerLock ?: "off")
            putBoolean(DividerStopsHook.EXTRA_MARKS, cache?.dividerMarks ?: false)
            putBoolean(DividerStopsHook.EXTRA_HAPTICS, cache?.dividerHaptics ?: false)
            putBoolean(DividerStopsHook.EXTRA_KEEP, cache?.keepSplitSize ?: true)
            putBoolean(DividerStopsHook.EXTRA_PEEK_FLING, cache?.peekFlingClose ?: false)
            putBoolean(DividerStopsHook.EXTRA_SPRING, cache?.dividerSpring ?: true)
            putBoolean(DividerStopsHook.EXTRA_HUN_OTHER_SIDE, cache?.hunOtherSide ?: true)
        }
    }

    /** System UI (the module's [ShadeDockHook]): the shade opened or closed; the taskbar answers where its dock is. */
    private fun shadeDock(caller: Caller, extras: Bundle?): Bundle? {
        if (!caller.isSystemUi || extras == null) return null
        val answer = org.arkikeskus.launcher.data.ShadeDock.onShade ?: return null
        val open = extras.getBoolean(org.arkikeskus.launcher.data.ShadeDock.EXTRA_OPEN)
        val footer = extras.getInt(org.arkikeskus.launcher.data.ShadeDock.EXTRA_FOOTER_WIDTH)
        val gap = extras.getInt(org.arkikeskus.launcher.data.ShadeDock.EXTRA_GAP)
        val result = java.util.concurrent.atomic.AtomicReference<IntArray?>()
        val done = java.util.concurrent.CountDownLatch(1)
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            result.set(catching { answer(open, footer, gap) }.getOrNull())
            done.countDown()
        }
        done.await(SHADE_WAIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
        val dock = result.get() ?: return null
        return Bundle().apply { putIntArray(org.arkikeskus.launcher.data.ShadeDock.EXTRA_DOCK, dock) }
    }

    /** SystemUI (the module's [UnlockHook]) says the lock screen has started to leave. */
    private fun onUnlock(caller: Caller, extras: Bundle?): Bundle? {
        if (!caller.isSystemUi || extras == null) return null
        val context = context ?: return null
        SystemUnlock.report(
            SystemUnlock.Exit(
                atUptime = extras.getLong(SystemUnlock.EXTRA_AT),
                topPackage = extras.getString(SystemUnlock.EXTRA_TOP),
                bySwipe = extras.getBoolean(SystemUnlock.EXTRA_SWIPE),
            ),
        )
        catching {
            context.getSharedPreferences(ModulePrefs.FILE, 0).edit().putLong(ModulePrefs.UNLOCK_SEEN_AT, System.currentTimeMillis()).apply()
        }
        return null
    }

    /**
     * The app's mirror of the settings the module asks for ([HookStateCache]). It has every answer
     * as soon as the app's settings stream has run once. Before that (the app may have been started
     * by the module's question itself), one short blocking read fills it; afterwards the stream
     * keeps it current and no binder thread ever waits. Null only while the app's object graph
     * can't be reached; never throws (the callers are the system launcher and System UI).
     */
    private fun ensureCache(): HookStateCache? {
        val context = context ?: return null
        val deps = deps ?: catching { EntryPointAccessors.fromApplication(context, Deps::class.java) }.getOrNull()
            ?.also { deps = it } ?: return null
        val cache = deps.hookStateCache()
        if (cache.replaceRecents != null) return cache
        catching {
            runBlocking { kotlinx.coroutines.withTimeoutOrNull(PROVIDER_WAIT_MS) {
                cache.update(deps.settingsRepository().settings(ScreenType.INNER).first())
            } }
        }
        return cache
    }

    override fun onCreate(): Boolean = true
    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, s: String?, a: Array<out String>?): Int = 0

    companion object {
        /** Watched by the module in the launcher: changes when Replace Android's Recents or the
         *  gesture handle's search switch does, so it asks again (see LauncherApplication). */
        val STATE_URI: Uri = Uri.parse("content://${RecentsHook.STATE_AUTHORITY}/state")
    }
}

/** How long System UI's first question may wait for Folark's settings on the binder thread (E5). */
private const val PROVIDER_WAIT_MS = 400L
/** How long System UI's shade question waits for the taskbar on Folark's main thread. */
private const val SHADE_WAIT_MS = 300L
