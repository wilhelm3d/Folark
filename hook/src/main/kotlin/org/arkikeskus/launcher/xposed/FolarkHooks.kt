package org.arkikeskus.launcher.xposed

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import org.arkikeskus.launcher.model.catching
import org.arkikeskus.launcher.xposed.RecentsHook.Companion.FOLARK
import org.arkikeskus.launcher.xposed.RecentsHook.Companion.STATE_AUTHORITY
import org.arkikeskus.launcher.xposed.RecentsHook.Companion.SYSTEMUI

/**
 * What Folark's module does in a process Vector loaded it into, whichever Xposed API carried it
 * there ([FolarkModule] on API 102, [RecentsHook] on the legacy API). Both entries hand each loaded
 * package to [onPackage]; nothing here names an Xposed API, only [Hooks].
 *
 * In System UI: the unlock sync, three-app split, status bar margins, divider stops, pop-ups on
 * the other side and the shade beside the dock, then the self-test report.
 *
 * In the system launcher (Motorola's, or Android's own Launcher3 / Pixel launcher) it hands its
 * Recents over to Folark Recents, with no flash:
 * - The Recents command (Android's taskbar button, the Recents key, Alt+Tab) opens Folark Recents
 *   instead (`OverviewCommandHelper.addCommand`).
 * - Swipe up and hold ends as a swipe home, then Folark Recents opens
 *   (`AbsSwipeUpHandler.calculateEndTarget`).
 *
 * Everything else (gestures, the taskbar, switching apps) stays the launcher's own. It only acts
 * while Settings ▸ Recents ▸ Replace Android's Recents is on (asked from Folark each time, briefly
 * cached), and does nothing if Folark is missing or the launcher's code differs.
 *
 * Runs in other apps' processes: no Hilt, no Folark classes beyond the module's own.
 */
internal object FolarkHooks {

    /**
     * Packages hooked in this process, with their class loader: API 102 reports a package again for
     * each split APK, and a hot reload hooks the same ones again with new code ([resume]).
     */
    private val hooked = HashMap<String, ClassLoader>()

    init {
        Generation.hand(HANDOVER_PACKAGES) { synchronized(hooked) { HashMap(hooked) } }
    }

    /**
     * One package loaded in this process: [packageName] in process [processName] ([isFirst]: the
     * process's own app), its Application class [appClass] (null when unknown) and its class
     * [loader]. Hooks each package once.
     */
    fun onPackage(packageName: String, processName: String?, isFirst: Boolean, appClass: String?, loader: ClassLoader) {
        if (packageName == FOLARK) return
        if (packageName == SYSTEMUI) {
            // Only SystemUI's own main process, where the lock screen and WM Shell live. Other
            // apps (the system launcher among them) also load SystemUI's code into their process
            // now and then; there's nothing to hook there (and no split screen to find).
            if (!isFirst || processName != SYSTEMUI) return
            // On the razr System UI's package is loaded a second time in its own process, about
            // two seconds after start, in a class loader without System UI's classes: every look-up
            // there fails, and installing again would only restart the split hook's outbox. Only a
            // loader that has System UI's own Application class is hooked.
            if (appClass != null && Hooks.findClass(appClass, loader) == null) {
                return log("System UI loaded again without its classes; nothing to hook there")
            }
            if (!firstTime(SYSTEMUI, loader)) return
            installSystemUi(loader)
            return
        }
        hookLauncher(packageName, loader)
    }

    /**
     * After a hot reload ([FolarkModule.onHotReloaded]): hooks every package the previous copy had
     * hooked in this process ([processName]) again, with this copy's code. Returns how many.
     */
    fun resume(processName: String?): Int {
        val packages = Generation.take(HANDOVER_PACKAGES) as? Map<*, *> ?: return 0
        var again = 0
        for ((name, loader) in packages) {
            if (name !is String || loader !is ClassLoader) continue
            if (name == SYSTEMUI) {
                if (processName == SYSTEMUI && firstTime(SYSTEMUI, loader)) {
                    installSystemUi(loader)
                    again++
                }
            } else if (hookLauncher(name, loader)) {
                again++
            }
        }
        return again
    }

    /** Every System UI feature, then the self-test report. */
    private fun installSystemUi(loader: ClassLoader) {
        UnlockHook.install(loader, ::log)
        SplitThreeHook.install(loader, ::log)
        StatusBarPaddingHook.install(loader, ::log)
        DividerStopsHook.install(loader, ::log)
        HeadsUpSideHook.install(loader, ::log)
        ShadeDockHook.install(loader, ::log)
        // Reads System UI's privacy list for the island, only while Folark watches (through the host).
        PrivacyTap.install(loader, ::log)
        // Hooks nothing: offers Folark a place for the island in System UI's own window stack.
        IslandHostHook.install(::log)
        // Last: every feature above has reported what it found; Folark shows it in System access.
        HookSelfTest.send(::log)
    }

    /** True the first time [packageName] is hooked in this process (keeping its [loader]), false after. */
    private fun firstTime(packageName: String, loader: ClassLoader): Boolean = synchronized(hooked) {
        if (hooked.containsKey(packageName)) return false
        hooked[packageName] = loader
        true
    }

    /** The Recents hand-over in a system launcher; false when [packageName] isn't one or is hooked already. */
    private fun hookLauncher(packageName: String, loader: ClassLoader): Boolean {
        val helper = Hooks.findClass("com.android.quickstep.OverviewCommandHelper", loader)
        if (helper == null) {
            // Only worth a line for something that looks like a launcher (the scope also holds
            // system packages, which load in many processes).
            if (packageName.contains("launcher", ignoreCase = true)) {
                log("no OverviewCommandHelper in $packageName; not a Quickstep launcher")
            }
            return false
        }
        if (!firstTime(packageName, loader)) return false
        log("hooking Recents in $packageName")
        // The main Recents command is always hooked here (we returned above if its class was gone).
        compat = RecentsHook.HOOK_MAIN

        Hooks.hookAll(helper, "addCommand", object : HookCallback() {
            override fun before(param: HookCall) {
                val kind = commandKind(param.args.getOrNull(0)) ?: return
                if (kind != KIND_SHOW && kind != KIND_TOGGLE && kind != KIND_KEYBOARD) return
                // Swipe-to-split also sends TOGGLE, but through its own method (not this one).
                val context = appContext() ?: return
                if (!replaceOn(context)) return
                openFolarkRecents(context, toggle = kind == KIND_TOGGLE)
                // addCommand returns nothing in older launchers, a CommandInfo (nullable) in newer.
                param.result = null
            }
        })

        // A long press on the gesture handle: open Folark search instead of the assistant.
        // This class moves or disappears between launcher builds; when it is gone the search gesture
        // can't be hooked, and Folark notes that (see [compat]) so Settings can say so.
        val navHandle = Hooks.findClass("com.android.quickstep.inputconsumers.NavHandleLongPressHandler", loader)
        if (navHandle != null) {
            compat = compat or RecentsHook.HOOK_SEARCH
            Hooks.hookAll(navHandle, "getLongPressRunnable", object : HookCallback() {
                override fun after(param: HookCall) {
                    val context = appContext() ?: return
                    if (!searchOn(context)) return
                    param.result = Runnable { openFolarkSearch(context) }
                }
            })
        } else {
            log("no NavHandleLongPressHandler in $packageName; search gesture unavailable")
        }

        val swipe = Hooks.findClass("com.android.quickstep.AbsSwipeUpHandler", loader)
        if (swipe != null) {
            compat = compat or RecentsHook.HOOK_SWIPE
            Hooks.hookAll(swipe, "calculateEndTarget", object : HookCallback() {
                override fun after(param: HookCall) {
                    val target = param.result as? Enum<*> ?: return
                    if (target.name != "RECENTS") return
                    val context = appContext() ?: return
                    if (!replaceOn(context)) return
                    val home = target.declaringJavaClass.enumConstants?.firstOrNull { (it as Enum<*>).name == "HOME" } ?: return
                    param.result = home
                    // Open Folark Recents when the launcher says its swipe-home animation is done
                    // (below); the timer is only the safety net for launcher builds without those
                    // methods, so it waits a little longer than the animation.
                    pendingRecents?.let { main.removeCallbacks(it) }
                    val open = Runnable {
                        pendingRecents = null
                        openFolarkRecents(context, toggle = false)
                    }
                    pendingRecents = open
                    main.postDelayed(open, afterHomeMs(context) + SETTLE_FALLBACK_EXTRA_MS)
                }
            })
            // The end of the swipe-home animation, as the launcher itself reports it. Names differ
            // between Launcher3 versions; whichever exists and comes first opens Recents.
            var settled = 0
            for (name in SETTLED_METHODS) {
                settled += catching {
                    Hooks.hookAll(swipe, name, object : HookCallback() {
                        override fun after(param: HookCall) {
                            val open = pendingRecents ?: return
                            main.removeCallbacks(open)
                            // After this frame: the launcher finishes its own bookkeeping first.
                            main.post(open)
                        }
                    })
                }.getOrDefault(0)
            }
            log(if (settled > 0) "swipe-home end: $settled hook(s)" else "swipe-home end not found; Recents opens on a timer")
        } else {
            log("no AbsSwipeUpHandler in $packageName; swipe-up to Folark Recents unavailable")
        }

        // Tell Folark the module is live as soon as the launcher is ready (so it shows "active"
        // without having to open Recents first), now that [compat] is known. Retries until the
        // launcher's context exists.
        pingWhenReady(0)
        return true
    }

    /**
     * The Recents command's kind: an Int constant in older Launcher3, an enum (CommandType: SHOW,
     * KEYBOARD_INPUT, HIDE, TOGGLE, HOME) since Launcher3's OverviewCommandHelper went Kotlin.
     */
    private fun commandKind(arg: Any?): String? = when (arg) {
        is Enum<*> -> arg.name
        is Int -> when (arg) {
            TYPE_SHOW -> KIND_SHOW
            TYPE_KEYBOARD_INPUT -> KIND_KEYBOARD
            TYPE_TOGGLE -> KIND_TOGGLE
            else -> null
        }
        else -> null
    }

    // Lazy, not built when this object is: the entry classes are created very early during the
    // framework's bootstrap, before the main looper is ready, and a Handler made there throws.
    // First touch happens inside a hook or [pingWhenReady], by which point the looper is up.
    // Its posts (a pending Recents, ping retries) are dropped when this copy retires.
    private val main by lazy { Generation.mainHandler() }

    @Volatile private var cachedAt = 0L
    @Volatile private var cached = false
    @Volatile private var cachedSearch = false
    @Volatile private var fetching = false
    @Volatile private var observing = false

    /** Which optional launcher internals this build could hook, OR of [RecentsHook.HOOK_MAIN]/
     *  [RecentsHook.HOOK_SEARCH]/[RecentsHook.HOOK_SWIPE]. Sent to Folark so Settings can tell
     *  "active" from "active, but a gesture isn't available on this launcher version". 0 until the
     *  launcher is hooked. */
    @Volatile private var compat = 0

    /** Folark Recents waiting for the swipe-home animation to end (main thread only). */
    private var pendingRecents: Runnable? = null

    /**
     * Folark is asked on a thread of its own, never on the launcher's main thread: these hooks run
     * there (the Recents button, the end of a swipe), and a call into Folark can take long when
     * Folark has to be started first. The answer is kept and reused; it is asked again in the
     * background when Folark says a switch changed (a ContentObserver), and otherwise when it is
     * older than [CACHE_MS] — then the next press already sees the new answer.
     */
    private val worker by lazy { Generation.thread("folark-state") }

    /** Asks Folark for its two switches (blocking; on [worker] only). */
    private fun fetch(context: Context) {
        val bundle = catching {
            context.contentResolver.call(
                Uri.parse("content://$STATE_AUTHORITY"), "state", null,
                Bundle().apply { putInt(RecentsHook.EXTRA_COMPAT, compat) },
            )
        }.getOrNull() ?: return // Folark not answering: keep the last known answer
        cached = bundle.getBoolean("replace", false)
        cachedSearch = bundle.getBoolean("search", false)
        cachedAt = SystemClock.uptimeMillis()
    }

    /** [fetch] on [worker], at most one at a time. */
    private fun refreshInBackground(context: Context) {
        if (fetching) return
        fetching = true
        worker.post {
            try { fetch(context) } finally { fetching = false }
        }
    }

    /** Folark's two switches as last known; refreshed in the background when old. */
    private fun state(context: Context): Int {
        if (SystemClock.uptimeMillis() - cachedAt >= CACHE_MS) refreshInBackground(context)
        return packed()
    }

    private fun packed() = (if (cached) 1 else 0) or (if (cachedSearch) 2 else 0)

    private fun replaceOn(context: Context): Boolean = state(context) and 1 != 0
    private fun searchOn(context: Context): Boolean = state(context) and 2 != 0

    /** Folark tells the launcher when one of its switches changes (see LauncherApplication). */
    private fun observe(context: Context) {
        if (observing) return
        observing = catching {
            Generation.observe(
                context, Uri.parse("content://$STATE_AUTHORITY/state"),
                object : ContentObserver(worker) {
                    override fun onChange(selfChange: Boolean) = fetch(context)
                },
            )
            true
        }.getOrElse {
            log("can't watch Folark's switches ($it); asking from time to time instead")
            false
        }
    }

    /** Asks Folark once the launcher's app context is up (announces the module), then watches it. */
    private fun pingWhenReady(tries: Int) {
        val context = appContext()
        if (context != null) {
            worker.post { fetch(context) }
            observe(context)
            return
        }
        if (tries < PING_MAX_TRIES) main.postDelayed({ pingWhenReady(tries + 1) }, PING_RETRY_MS)
    }

    private fun openFolarkSearch(context: Context) {
        catching {
            context.startActivity(
                Intent()
                    .setComponent(ComponentName(FOLARK, "$FOLARK.LauncherActivity"))
                    .setAction(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_HOME)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra(RecentsHook.SEARCH_EXTRA, RecentsHook.SEARCH_ACTION),
            )
        }.onFailure { log("can't open Folark search: $it") }
    }

    private fun openFolarkRecents(context: Context, toggle: Boolean) {
        catching {
            context.startActivity(
                Intent()
                    .setComponent(ComponentName(FOLARK, "$FOLARK.recents.RecentsActivity"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra(RecentsHook.EXTRA_TOGGLE, toggle),
            )
        }.onFailure { log("can't open Folark Recents: $it") }
    }

    /**
     * How long the launcher's swipe-home animation runs here: [AFTER_HOME_MS] at normal speed,
     * scaled by Developer options ▸ Animator duration scale (0 when animations are off), so Folark
     * Recents neither waits on a fast phone nor covers a slow animation half-way.
     */
    private fun afterHomeMs(context: Context): Long {
        val scale = catching {
            android.provider.Settings.Global.getFloat(
                context.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f,
            )
        }.getOrDefault(1f).coerceIn(0f, 10f)
        return (AFTER_HOME_MS * scale).toLong().coerceAtLeast(MIN_AFTER_HOME_MS)
    }

    /** The hooked app's Application, once it exists (null this early in its start). */
    private fun appContext(): Context? = catching {
        Class.forName("android.app.ActivityThread").getMethod("currentApplication").invoke(null) as? Context
    }.getOrNull()

    private fun log(text: String) = Hooks.log(text)

    // OverviewCommandHelper's command types.
    private const val TYPE_SHOW = 1
    private const val TYPE_KEYBOARD_INPUT = 2
    private const val TYPE_TOGGLE = 4

    /** Lets the launcher's own swipe-home finish before Folark Recents opens over home. */
    private const val AFTER_HOME_MS = 260L
    /** Even with animations off, a frame or two for the launcher to finish going home. */
    private const val MIN_AFTER_HOME_MS = 32L
    /** The timer waits this much longer than the animation, so the launcher's own report wins. */
    private const val SETTLE_FALLBACK_EXTRA_MS = 250L

    /**
     * AbsSwipeUpHandler methods called once the gesture's end animation has finished:
     * `onSettledOnEndTarget` (the animation settled on its target) and
     * `finishCurrentTransitionToHome` (the move to home is being completed).
     */
    private val SETTLED_METHODS = listOf("onSettledOnEndTarget", "finishCurrentTransitionToHome")
    /** How old Folark's answer may be before it is asked again (in the background). */
    private const val CACHE_MS = 30_000L

    private const val KIND_SHOW = "SHOW"
    private const val KIND_TOGGLE = "TOGGLE"
    private const val KIND_KEYBOARD = "KEYBOARD_INPUT"
    /** The hooked packages and their class loaders, handed to the next copy ([resume]). */
    private const val HANDOVER_PACKAGES = "hooked_packages"
    private const val PING_RETRY_MS = 1_500L
    private const val PING_MAX_TRIES = 12
}
