package org.arkikeskus.launcher.xposed

import android.content.Context
import android.net.Uri
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import org.arkikeskus.launcher.device.Platform
import org.arkikeskus.launcher.model.catching
import org.arkikeskus.launcher.system.HookCheck
import org.arkikeskus.launcher.system.HookFeature
import org.arkikeskus.launcher.system.ModuleSelfTest

/**
 * Every System UI and WM Shell class the module hooks, in one table, so a new Android version is
 * one edit here instead of a hunt through six hooks. Each entry lists its names newest first:
 * when Android 18 (or a Motorola update) moves a class, its new name goes in front and the
 * Android 17 name stays behind it as the fallback. [HookProbe.cls] tries them in that order and
 * the self-test reports the first one when none exists.
 *
 * The names are as read from the razr fold's System UI on Android 17 (API 37).
 */
internal enum class SystemUiClass(vararg val names: String) {
    KEYGUARD_UNLOCK_ANIMATION("com.android.systemui.keyguard.KeyguardUnlockAnimationController"),
    PHONE_STATUS_BAR_VIEW("com.android.systemui.statusbar.phone.PhoneStatusBarView"),

    /** Motorola only: the cover screen's status bar. */
    MOTO_COVER_STATUS_BAR("com.motorola.systemui.cli.statusbar.CliStatusbarLinearLayout"),
    SHADE_CONTAINER_CONTROLLER("com.android.systemui.shade.NotificationsQSContainerController"),
    SHADE_CONTAINER("com.android.systemui.shade.NotificationsQuickSettingsContainer"),
    NOTIFICATION_STACK("com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayout"),
    HEADS_UP_MANAGER("com.android.systemui.statusbar.notification.headsup.HeadsUpManagerImpl"),
    QS_FOOTER_ACTIONS("com.android.systemui.qs.footer.ui.compose.FooterActionsKt"),
    QS_FOOTER_BUTTON_MODEL("com.android.systemui.qs.footer.ui.viewmodel.FooterActionsButtonViewModel"),
    QS_FOOTER_TEXT_MODEL("com.android.systemui.qs.footer.ui.viewmodel.FooterTextButtonViewModel"),
    SPLIT_SCREEN_CONTROLLER("com.android.wm.shell.splitscreen.SplitScreenController"),
    STAGE_COORDINATOR("com.android.wm.shell.splitscreen.StageCoordinator"),

    /** Moved between packages over Android versions; the divider stops hook every one that exists. */
    DIVIDER_SNAP_ALGORITHM(
        "com.android.wm.shell.common.split.DividerSnapAlgorithm",
        "com.android.wm.shell.shared.split.DividerSnapAlgorithm",
    ),

    /** Motorola's split layouts (WM Shell on the razr). */
    SPLIT_LAYOUT_MANAGER("com.android.wm.shell.common.split.SplitLayoutManager"),
    SPLIT_LAYOUT_TWO("com.android.wm.shell.common.split.SplitLayout2Apps"),
    SPLIT_LAYOUT_THREE("com.android.wm.shell.common.split.SplitLayoutCarousel3Apps"),

    /** What uses the camera, mic, location or screen, as the privacy chip and dot show it. */
    PRIVACY_ITEM_CONTROLLER("com.android.systemui.privacy.PrivacyItemController"),
    PRIVACY_CALLBACK("com.android.systemui.privacy.PrivacyItemController\$Callback"),
    PRIVACY_ITEM("com.android.systemui.privacy.PrivacyItem"),
    PRIVACY_APPLICATION("com.android.systemui.privacy.PrivacyApplication"),
    ;

    /** True when [name] is one of this class's names (a view's own class, a parameter type). */
    fun matches(name: String?): Boolean = name != null && names.contains(name)

    /** The class name without its package, for log lines and the self-test. */
    val shortName: String get() = names.first().substringAfterLast('.')
}

/**
 * One feature's look-ups in System UI while it installs. Each hook asks through a probe instead
 * of calling `findClass` / `hookAllMethods` itself, so every class or method a feature needs and
 * doesn't find is written down. A missing target only turns that feature off (the hook already
 * skips it); the probe makes it visible in [HookSelfTest] instead of only in Vector's log.
 *
 * Used once per System UI start on its main thread; nothing here runs per frame.
 */
internal class HookProbe(val feature: HookFeature, private val loader: ClassLoader) {
    private val missing = mutableListOf<String>()
    private var hooked = 0

    /**
     * The first of [names] that exists in System UI. More than one name covers a class that moved
     * between Android versions (the newer name first). When none exists the first name is noted
     * as missing, unless [optional] (a class only some builds have, such as Motorola's cover bar).
     */
    fun cls(vararg names: String, optional: Boolean = false): Class<*>? {
        for (name in names) {
            Hooks.findClass(name, loader)?.let { return it }
        }
        if (!optional) missing += names.first()
        return null
    }

    /** [cls] for an entry of the module's [SystemUiClass] table, its names in order. */
    fun cls(target: SystemUiClass, optional: Boolean = false): Class<*>? = cls(*target.names, optional = optional)

    /**
     * Hooks every method [method] of [cls] and counts them. Nothing found (no class, or a class
     * without that method) is noted as missing, unless [optional].
     */
    fun hookAll(cls: Class<*>?, method: String, callback: HookCallback, optional: Boolean = false): Int {
        if (cls == null) return 0
        val count = catching { Hooks.hookAll(cls, method, callback) }.getOrDefault(0)
        if (count == 0 && !optional) missing += "${cls.simpleName}.$method"
        hooked += count
        return count
    }

    /** Counts [count] methods a feature hooked its own way (constructors, a found [java.lang.reflect.Method]). */
    fun counted(count: Int) {
        hooked += count
    }

    /** Notes a target a feature looked for its own way and did not find. */
    fun miss(what: String) {
        missing += what
    }

    /** Hands the result to [HookSelfTest]; the probe isn't used after this. */
    fun finish(): HookCheck = HookCheck(feature, hooked, missing.toList()).also(HookSelfTest::record)
}

/**
 * The module's self-test in System UI: every feature's [HookCheck], gathered as the hooks install
 * and sent to Folark once ([send]), where Settings ▸ Support ▸ System access shows it. Right after
 * a boot Folark can't be reached yet (its storage is still locked), so the report is retried a few
 * times, like the module's build report. Runs on [ToFolark]'s outbox, never on System UI's threads.
 */
internal object HookSelfTest {
    /** Wait between tries while Folark can't be reached. */
    private const val RETRY_MS = 5_000L

    /** Tries before giving up (about two minutes). */
    private const val MAX_TRIES = 24

    private val checks = ConcurrentHashMap<HookFeature, HookCheck>()

    /**
     * Keeps [check]. System UI's code is loaded a second time in the same process now and then
     * (another class loader, about two seconds later, seen on the razr: every look-up fails
     * there). That pass must not hide the real one, so a check that hooked nothing never replaces
     * one that hooked something.
     */
    fun record(check: HookCheck) {
        checks.merge(check.feature, check) { old, new -> if (old.hooked > 0 && new.hooked == 0) old else new }
    }

    /** What is kept for [feature] now; the unit tests read the merge rule through it. */
    internal fun recorded(feature: HookFeature): HookCheck? = checks[feature]

    /**
     * Sends what was recorded so far to Folark. Called after the install calls in System UI; the
     * features that report later (none today) would need another send.
     */
    fun send(log: (String) -> Unit) {
        val report = ModuleSelfTest(Platform.sdk, System.currentTimeMillis(), HookFeature.entries.mapNotNull { checks[it] })
        report.broken.forEach { log("self-test: ${it.feature.key} is off, missing ${it.missing.joinToString()}") }
        sendTry(report, 0)
    }

    private fun sendTry(report: ModuleSelfTest, tries: Int) {
        ToFolark.outbox.schedule({
            val stored = catching {
                val context = appContext() ?: return@catching false
                context.contentResolver.call(Uri.parse("content://${RecentsHook.STATE_AUTHORITY}"), ModuleSelfTest.METHOD, null, report.toBundle())
                    ?.getBoolean(ModuleSelfTest.EXTRA_STORED) == true
            }.getOrDefault(false)
            if (!stored && tries < MAX_TRIES) sendTry(report, tries + 1)
        }, if (tries == 0) 0L else RETRY_MS, TimeUnit.MILLISECONDS)
    }

    /** System UI's application, once it exists (it doesn't yet while the hooks install). */
    private fun appContext(): Context? = catching {
        Class.forName("android.app.ActivityThread").getMethod("currentApplication").invoke(null) as? Context
    }.getOrNull()
}
