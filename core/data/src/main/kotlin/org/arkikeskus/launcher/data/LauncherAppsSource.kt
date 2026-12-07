package org.arkikeskus.launcher.data

import android.app.ActivityOptions
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.IntentSender
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.Point
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import android.view.Display
import androidx.annotation.RequiresApi
import coil3.ImageLoader
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.arkikeskus.launcher.model.AppItem
import org.arkikeskus.launcher.model.AppPair
import org.arkikeskus.launcher.model.IconEpochs
import org.arkikeskus.launcher.model.IconTint
import org.arkikeskus.launcher.model.AppOpenAnimation
import org.arkikeskus.launcher.model.LauncherSettings
import org.arkikeskus.launcher.model.SizeChoice
import org.arkikeskus.launcher.model.ThemedStyle
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import org.arkikeskus.launcher.model.catching
/** Pure decision behind [LauncherAppsSource.isAppInstalled]; [profile] is the profile lookup's outcome. */
internal fun <U : Any> installVerdict(profile: Result<U?>, appInfo: (U) -> Result<*>): Boolean {
    // A lookup that THREW is not a removed profile: only a successful null answer is definitive.
    if (profile.isFailure) return true
    val user = profile.getOrNull() ?: return false // the whole profile is gone → its rows are stale
    val result = appInfo(user)
    return result.isSuccess || result.exceptionOrNull() !is PackageManager.NameNotFoundException
}

/**
 * Wraps [LauncherApps]: streams the installed launchable apps (reacting to install/remove/change),
 * launches apps, and resolves their icons.
 */
private const val FORCED_ICON_EDGE = 192

/** Below this share of the square, a theme-less icon's artwork is a logo whose outline is enough. */
private const val SILHOUETTE_MAX_COVERAGE = 0.30f

/** A filled shape needs at least this much brightness difference inside it to give a glyph. */
private const val MIN_CONTRAST = 28

/** A made-up glyph covering less, or more, of the square than this is not recognisable. */
private const val MIN_GLYPH_SHARE = 0.015f
private const val MAX_GLYPH_SHARE = 0.55f

/** A made-up glyph covering more than this of what the mask shows is drawn inside out. */
private const val INVERT_ABOVE_SHARE = 0.5f

/**
 * The share of the visible part of a [edge]-square glyph that [pixels] draw (alpha over half). On an
 * [adaptive] foreground only the middle shows through the mask, two thirds of each side, taken as
 * the circle every icon shape contains; a plain icon's glyph is inset to show whole.
 */
internal fun visibleShare(pixels: IntArray, edge: Int, adaptive: Boolean): Float {
    val c = (edge - 1) / 2f
    val r = if (adaptive) edge / 3f else edge / 2f
    var inside = 0
    var drawn = 0
    for (y in 0 until edge) for (x in 0 until edge) {
        val dx = x - c
        val dy = y - c
        if (dx * dx + dy * dy > r * r) continue
        inside++
        if (pixels[y * edge + x] ushr 24 > 128) drawn++
    }
    return if (inside == 0) 0f else drawn.toFloat() / inside
}

@Singleton
class LauncherAppsSource @Inject constructor(
    @ApplicationContext private val context: Context,
    private val iconPacks: IconPackRepository,
    // Provider breaks the instantiation cycle: the ImageLoader itself is built with this source.
    private val imageLoader: Provider<ImageLoader>,
) {
    private val launcherApps = context.getSystemService(LauncherApps::class.java)
    private val launchOptions = LaunchOptions(context)
    private val userManager = context.getSystemService(UserManager::class.java)

    /** Package names from LauncherApps callbacks — lets feature-layer caches (e.g. resolved pinned
     *  shortcuts) invalidate per package instead of guessing from full app-list reloads. */
    private val _packageEvents = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val packageEvents: SharedFlow<String> = _packageEvents

    /** (package, profile serial) from onPackageRemoved — a DEFINITIVE uninstall for that profile.
     *  Updates fire onPackageChanged and storage ejection onPackagesUnavailable, so neither can
     *  reach this flow and trigger a wrongful home-row cleanup. */
    private val _packageRemovals = MutableSharedFlow<Pair<String, Long>>(extraBufferCapacity = 16)
    val packageRemovals: SharedFlow<Pair<String, Long>> = _packageRemovals

    /** A newly installed package (not an update) and the profile serial it came in. */
    private val _packageAdditions = MutableSharedFlow<Pair<String, Long>>(extraBufferCapacity = 16)
    val packageAdditions: SharedFlow<Pair<String, Long>> = _packageAdditions

    /** Re-fetch tokens for app icons (see [IconEpochs]): a package update bumps that package, an
     *  icon-pack content change bumps the global generation. AppIcon feeds these into the Coil
     *  model/cache key, so even icons already on screen re-fetch immediately. */
    private val _iconEpochs = MutableStateFlow(IconEpochs())
    val iconEpochs: StateFlow<IconEpochs> = _iconEpochs

    /** Private Space (Android 15+), as of the last app scan; null when there is none or it is hidden. */
    private val _privateSpace = MutableStateFlow<PrivateSpaceState?>(null)
    val privateSpace: StateFlow<PrivateSpaceState?> = _privateSpace

    /** Locks or unlocks Private Space; unlocking asks for the screen lock first (Android's prompt).
     *  The default launcher may do this; the app list follows through the profile broadcasts. */
    fun setPrivateSpaceLocked(locked: Boolean): Boolean {
        val space = _privateSpace.value ?: return false
        return catching { userManager?.requestQuietModeEnabled(locked, space.user) == true }.getOrDefault(false)
    }

    /** Opens the app store inside Private Space, to install apps there (Android 15+). */
    fun privateSpaceInstallSender(): IntentSender? {
        val space = _privateSpace.value ?: return null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return null
        return catching { launcherApps.getAppMarketActivityIntent(null, space.user) }.getOrNull()
    }

    private fun isPrivateProfile(user: UserHandle): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM && catching {
            launcherApps.getLauncherUserInfo(user)?.userType == UserManager.USER_TYPE_PROFILE_PRIVATE
        }.getOrDefault(false)

    /** Fail-safe install check for the ghost-row sweep: only a definitive "name not found" (or a
     *  removed profile) answers false — any other failure keeps the row (a locked work profile or
     *  a transient Binder error must never wipe real items). */
    fun isAppInstalled(packageName: String, userSerial: Long): Boolean {
        val um = userManager ?: return true
        return installVerdict(catching { um.getUserForSerialNumber(userSerial) }) { user ->
            catching { launcherApps.getApplicationInfo(packageName, 0, user) }
        }
    }

    /** Forces global icon epoch bump, clears icon pack and Coil memory caches. */
    fun invalidateCachesAndReload() {
        appColors.evictAll()
        _iconEpochs.update { it.bumpGlobal() }
        iconPacks.clearCache()
        catching { imageLoader.get().memoryCache?.clear() }
    }

    fun appsFlow(): Flow<List<AppItem>> = callbackFlow {
        val handler = Handler(Looper.getMainLooper())

        // One serial worker fed by a conflated trigger, NOT a coroutine per event: overlapping
        // queryApps() calls could complete out of order, leaving the flow's latest value a stale
        // snapshot after a burst of package events (install storms, batch updates). Serializing
        // guarantees the newest scan is emitted last; conflation coalesces the burst into one rescan.
        val reloads = Channel<Unit>(Channel.CONFLATED)
        fun reload() { reloads.trySend(Unit) }
        launch(Dispatchers.IO) {
            for (unused in reloads) trySend(queryApps())
        }

        fun packageEvent(vararg packageNames: String, iconsMayHaveChanged: Boolean = false) {
            packageNames.forEach { _packageEvents.tryEmit(it) }
            // An update/removal can change an activity's icon, label or install path.
            forgetActivityInfos(packageNames)
            // An updated/replaced package bumps its icon epoch: the epoch is in the Coil model/cache
            // key, so the changed app's icon re-fetches everywhere — including AsyncImages already on
            // screen (dock, open home page, drawer top), which only re-launch when the model changes.
            // A memory-cache clear alone left those painters showing the OLD icon until process death.
            if (iconsMayHaveChanged) {
                _iconEpochs.update { it.bump(packageNames.asIterable()) }
                // Its colour is read again from the new icon.
                appColors.snapshot().keys.filter { key -> packageNames.any { key.startsWith("$it/") } }.forEach { appColors.remove(it) }
            }
            // A changed icon PACK invalidates every mapped/masked icon, not just its own package:
            // bump the global generation (re-keys all icons) and drop the now-dead cache entries.
            if (packageNames.any { iconPacks.invalidate(it) }) {
                _iconEpochs.update { it.bumpGlobal() }
                catching { imageLoader.get().memoryCache?.clear() }
            }
            reload()
        }

        val callback = object : LauncherApps.Callback() {
            override fun onPackageAdded(packageName: String, user: UserHandle) {
                val serial = catching { userManager?.getSerialNumberForUser(user) }.getOrNull() ?: 0L
                _packageAdditions.tryEmit(packageName to serial)
                packageEvent(packageName)
            }
            override fun onPackageRemoved(packageName: String, user: UserHandle) {
                val serial = catching { userManager?.getSerialNumberForUser(user) }.getOrNull() ?: 0L
                _packageRemovals.tryEmit(packageName to serial)
                packageEvent(packageName)
            }
            override fun onPackageChanged(packageName: String, user: UserHandle) =
                packageEvent(packageName, iconsMayHaveChanged = true)
            override fun onPackagesAvailable(names: Array<out String>, user: UserHandle, replacing: Boolean) =
                packageEvent(*names, iconsMayHaveChanged = replacing)
            override fun onPackagesUnavailable(names: Array<out String>, user: UserHandle, replacing: Boolean) =
                packageEvent(*names)
        }

        // A profile locked, unlocked, added or removed (Private Space, a work profile): scan again.
        val profileReceiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) = reload()
        }
        val profileFilter = IntentFilter().apply { PROFILE_ACTIONS.forEach { addAction(it) } }
        val profileRegistered = catching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(profileReceiver, profileFilter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                context.registerReceiver(profileReceiver, profileFilter)
            }
        }.isSuccess

        launcherApps.registerCallback(callback, handler)
        reload()
        awaitClose {
            launcherApps.unregisterCallback(callback)
            if (profileRegistered) catching { context.unregisterReceiver(profileReceiver) }
        }
    }

    private fun queryApps(): List<AppItem> {
        // LauncherApps' profiles include Private Space (Android 15+, for the default launcher that
        // holds ACCESS_HIDDEN_PROFILES); UserManager's list leaves it out.
        val profiles = catching { launcherApps.profiles }.getOrNull()?.takeIf { it.isNotEmpty() }
            ?: catching { userManager?.userProfiles }.getOrNull()
            ?: listOf(Process.myUserHandle())
        var privateSpace: PrivateSpaceState? = null
        val apps = profiles.flatMap { user ->
            val isPrivate = isPrivateProfile(user)
            if (isPrivate) {
                val locked = catching { userManager?.isQuietModeEnabled(user) }.getOrNull() ?: true
                privateSpace = PrivateSpaceState(user, locked)
                // Locked: none of its apps are listed, not even their names.
                if (locked) return@flatMap emptyList()
            }
            val serial = catching { userManager?.getSerialNumberForUser(user) }.getOrNull() ?: 0L
            val list = catching {
                launcherApps.getActivityList(null, user)
            }.getOrElse { emptyList() }
            val userApps = list.map { info ->
                // The scan already has every ActivityInfo: remember them, so loading the icons
                // afterwards does not re-query the profile once per icon and per size.
                rememberActivityInfo(info)
                AppItem(
                    packageName = info.componentName.packageName,
                    className = info.componentName.className,
                    user = user,
                    userSerial = serial,
                    label = info.label?.toString().orEmpty(),
                    privateProfile = isPrivate,
                    isArchived = if (Build.VERSION.SDK_INT >= 35) info.applicationInfo.isArchived else false,
                )
            }.toMutableList()
            if (!isPrivate && user == Process.myUserHandle() && smartModeAvailable()) {
                userApps.add(
                    AppItem(
                        packageName = SMART_MODE_PACKAGE,
                        className = "com.motorola.smartmode.ui.activities.HomePageActivity",
                        user = user,
                        userSerial = serial,
                        label = "Smart Rules",
                        privateProfile = false,
                    ),
                )
            }
            userApps
        }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
        _privateSpace.value = privateSpace
        return apps
    }

    /**
     * Launches [appItem]. A launcher is the device's HOME, so a single failed launch (app removed
     * mid-tap, profile locked, activity no longer launchable) must never crash the process — the
     * error is captured in the [Result] for the caller to log or surface.
     */
    fun launch(
        appItem: AppItem,
        animation: AppOpenAnimation = AppOpenAnimation.SYSTEM,
        speed: Float = 1f,
    ): Result<Unit> = catching {
        val fromIcon = animation == AppOpenAnimation.ICON || animation == AppOpenAnimation.REVEAL
        val origin = if (fromIcon) LaunchOrigin.take() else null
        val options = if (origin != null) {
            launchOptions.fromIconOptions(origin.first, origin.second, reveal = animation == AppOpenAnimation.REVEAL)
        } else {
            launchOptions.openOptions(animation, speed)
        }
        catching {
            launcherApps.startMainActivity(appItem.componentName, appItem.user, origin?.second, options)
        }.getOrElse {
            val intent = context.packageManager.getLaunchIntentForPackage(appItem.packageName)
                ?: Intent("com.motorola.smartmode.LAUNCH_SMART_ZONE").setComponent(appItem.componentName)
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent, options)
        }
    }

    /**
     * Opens [appItem] in a freeform ("floating" / pop-up) window, centred on the current display.
     *
     * There is no public API to ask for a windowing mode, so this passes the platform's own
     * ActivityOptions bundle key next to the public launch bounds. The system honours it only where
     * freeform windows exist (desktop/pop-up capable devices, or "Enable freeform windows" in
     * developer options); everywhere else the app simply opens full screen.
     */
    fun launchFloating(
        appItem: AppItem,
        size: SizeChoice = SizeChoice.MEDIUM,
    ): Result<Unit> = catching {
        launcherApps.startMainActivity(appItem.componentName, appItem.user, null, launchOptions.floatingOptions(size))
    }

    /** Whether the one-time split-screen grant was given (see [ShellSplit]). */
    fun canSplitByCommand(): Boolean = ShellSplit.available(context)

    /**
     * Moves [packageName]'s newest task into the right half of a split screen, beside the app
     * behind it, with Android's split-screen command. Reads the window list (blocking): call it on
     * an IO dispatcher. False when the task wasn't found or the command refused. Cancellable while
     * it waits for the task to appear.
     */
    suspend fun moveIntoSplit(packageName: String): Boolean {
        repeat(SPLIT_FIND_TRIES) {
            // One read per try: it finds the task and is what the move is checked against.
            val read = ShellSplit.snapshot(context)
            val id = read?.taskOf(packageName)?.id
            if (read != null && id != null) return ShellSplit.moveToSide(context, id, right = true, read = read)
            kotlinx.coroutines.delay(SPLIT_RETRY_MS)
        }
        return false
    }

    /**
     * Puts the third app of [pair] into the split screen as a real third pane (Folark's Vector
     * module in SystemUI, see [SplitThree]); false when that isn't possible here.
     */
    suspend fun launchAppPairThirdInSplit(pair: AppPair): Boolean =
        SplitThree.ready(context) &&
            SplitThree.addThird(context, component = pair.app3ComponentName, user = userForSerial(pair.app3UserSerial))

    /** Switches the split showing now to Android's layout [snap] (see [SplitThree.snap]). */
    suspend fun snapSplit(snap: Int, forTask: Int = -1): Boolean = SplitThree.ready(context) && SplitThree.snap(context, snap, forTask)

    /** Opens the optional third app of [pair] in a floating window over the split pair. */
    fun launchAppPairThird(pair: AppPair, size: SizeChoice): Result<Unit> = catching {
        launcherApps.startMainActivity(
            pair.app3ComponentName, userForSerial(pair.app3UserSerial), null, launchOptions.floatingOptions(size),
        )
    }

    /**
     * Opens [appItem] next to the app that is in front right now, i.e. as the second half of a split
     * screen (FLAG_ACTIVITY_LAUNCH_ADJACENT — Android 12L+ enters split screen for it; older or
     * unsupported systems just open the app normally).
     */
    fun launchAdjacent(appItem: AppItem): Result<Unit> = catching {
        startAdjacent(appItem.componentName, appItem.user)
    }

    private fun startAdjacent(component: ComponentName, user: UserHandle) {
        if (user == Process.myUserHandle()) {
            context.startActivity(
                Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LAUNCHER)
                    .setComponent(component)
                    .addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED or
                            Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT,
                    ),
            )
        } else {
            // An app in another profile (work / Private Space) can only be started through
            // LauncherApps, which takes no intent flags — it opens, but not as a split half.
            launcherApps.startMainActivity(component, user, null, null)
        }
    }

    private fun userForSerial(serial: Long): UserHandle =
        catching { userManager?.getUserForSerialNumber(serial) }.getOrNull() ?: Process.myUserHandle()

    /** Starts the first app of [pair]; [launchAppPairSecond] then puts the second one beside it. */
    fun launchAppPair(pair: AppPair): Result<Unit> = catching {
        launcherApps.startMainActivity(pair.app1ComponentName, userForSerial(pair.app1UserSerial), null, null)
    }

    /** Opens the second app of [pair] as the other half of a split screen (see [launchAdjacent]). */
    fun launchAppPairSecond(pair: AppPair): Result<Unit> = catching {
        startAdjacent(pair.app2ComponentName, userForSerial(pair.app2UserSerial))
    }

    /**
     * The launcher entry the system lists first for [packageName] in [user] — the one the package's
     * launch intent resolves to when it declares several MAIN/LAUNCHER activities. Resolved through
     * [LauncherApps] so work-profile packages resolve in their own profile. Null when the package has
     * no launcher entry or the profile is unavailable.
     */
    fun launchClassName(packageName: String, user: UserHandle): String? = catching {
        launcherApps.getActivityList(packageName, user).firstOrNull()?.componentName?.className
    }.getOrNull()

    /**
     * Resolves [appItem]'s icon. Like [launch], this must never crash the process (the launcher is the
     * device HOME): the app can be removed mid-load or its profile locked, so any failure resolves to
     * a null icon instead of propagating.
     *
     * A selected [iconPack] takes priority: a mapped app uses the pack's drawable, an unmapped app keeps
     * its normal icon. Otherwise, when [themed] is set (and the device + app support it) the Material You
     * monochrome icon is returned, tinted for the [dark]/light theme; else the normal icon.
     */
    fun loadIcon(
        appItem: AppItem,
        themed: Boolean = false,
        dark: Boolean = false,
        iconPack: String = "",
        customIcon: String = "",
    ): Drawable? = catching {
        // The user's own pick for this app ("pack|drawable") wins over the pack-wide and themed
        // styles; if its pack or drawable is gone, the normal resolution below still applies.
        // A glyph colour of its own ("tint|#RRGGBB") only colours the themed icon below.
        val glyph = IconTint.parse(customIcon)
        if (customIcon.isNotBlank() && glyph == null) {
            val pack = customIcon.substringBefore('|')
            val name = customIcon.substringAfter('|', "")
            if (name.isNotEmpty()) iconPacks.get(pack)?.getDrawable(name)?.let { return@catching it }
        }
        val info = activityInfoFor(appItem) ?: return@catching null
        // A selected icon pack overrides themed icons: use the pack's drawable if it maps this app,
        // otherwise fall through to the normal icon below.
        if (iconPack.isNotBlank()) {
            iconPacks.get(iconPack)?.getIcon(appItem.componentName)?.let { return@catching it }
        } else if (themed && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            themedIcon(info, dark, glyph)?.let { return@catching it }
            // Settings ▸ Theme all icons: an app without a themed icon gets one made from its own.
            if (forceThemedIcons) forcedThemedIcon(info, dark, glyph)?.let { return@catching it }
        }
        info.getBadgedIcon(0)
    }.getOrNull()

    /**
     * Launcher activities by (package, profile, class), filled by the app scan and used by
     * [loadIcon]. Icons are resolved at several sizes, each a separate fetch: without this cache
     * every fetch did a `getActivityList` Binder round-trip and then threw the list away, which is
     * the most expensive thing a drawer scroll did.
     */
    private val activityInfos = android.util.LruCache<String, LauncherActivityInfo>(ACTIVITY_INFO_CACHE)

    private fun activityInfoKey(packageName: String, user: UserHandle, className: String) =
        "$packageName#${user.hashCode()}#$className"

    private fun rememberActivityInfo(info: LauncherActivityInfo) {
        activityInfos.put(
            activityInfoKey(info.componentName.packageName, info.user, info.componentName.className),
            info,
        )
    }

    private fun activityInfoFor(appItem: AppItem): LauncherActivityInfo? {
        val key = activityInfoKey(appItem.packageName, appItem.user, appItem.className)
        activityInfos.get(key)?.let { return it }
        val info = catching { launcherApps.getActivityList(appItem.packageName, appItem.user) }
            .getOrNull()?.firstOrNull { it.componentName.className == appItem.className } ?: return null
        activityInfos.put(key, info)
        return info
    }

    /** Drops the remembered activities of [packageNames] (an update may change any of their fields). */
    private fun forgetActivityInfos(packageNames: Array<out String>) {
        if (packageNames.any { it == SMART_MODE_PACKAGE }) smartModeEnabled = null
        if (activityInfos.size() == 0) return
        val keys = activityInfos.snapshot().keys
        for (pkg in packageNames) {
            val prefix = "$pkg#"
            keys.filter { it.startsWith(prefix) }.forEach { activityInfos.remove(it) }
        }
    }

    /** Motorola's Smart Rules app, probed once per process instead of on every app scan. */
    @Volatile
    private var smartModeEnabled: Boolean? = null

    private fun smartModeAvailable(): Boolean = smartModeEnabled ?: catching {
        context.packageManager.getPackageInfo(SMART_MODE_PACKAGE, 0).applicationInfo?.enabled == true
    }.getOrDefault(false).also { smartModeEnabled = it }

    /** Mirrors Settings ▸ Theme all icons (kept current by AppRepository). */
    @Volatile
    var forceThemedIcons: Boolean = false

    /** Mirrors Settings ▸ Shape every icon (kept current by AppRepository). */
    @Volatile
    var shapeAllIcons: Boolean = true

    /** Mirrors Settings ▸ Themed icon style, (kept current by AppRepository). */
    @Volatile
    var themedIconStyle: ThemedStyle = ThemedStyle.CLASSIC

    /**
     * Builds a themed icon from [info]'s monochrome layer, or null if it has none (most non-Google
     * apps). The monochrome drawable is the adaptive-icon foreground glyph; it is tinted and laid
     * over the style's background as a fresh AdaptiveIconDrawable, so the platform applies the icon
     * mask and foreground scaling for us.
     */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun themedIcon(info: LauncherActivityInfo, dark: Boolean, glyph: Int? = null): Drawable? =
        info.getIcon(0)?.let { themedIcon(it, dark, colorKey(info), glyph) }

    /** [icon]'s monochrome layer as a themed icon (colours read under [key]), or null without one. */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun themedIcon(icon: Drawable, dark: Boolean, key: String, glyph: Int? = null): Drawable? {
        val adaptive = icon as? AdaptiveIconDrawable ?: return null
        val mono = (adaptive.monochrome ?: return null).mutate()
        val colors = withGlyph(themedColors(dark, adaptive, key), glyph)
        mono.setTint(styleForeground(colors, glyph))
        return AdaptiveIconDrawable(styleBackground(colors), mono)
    }

    /**
     * A pinned shortcut's [icon] in the themed style, as an app's would be: its monochrome layer
     * when it has one, else (with Theme all icons on) one made from its artwork; null leaves it as
     * it is. [key] names the shortcut, for the Own and Soft styles' colour.
     */
    fun themedShortcutIcon(icon: Drawable, dark: Boolean, key: String): Drawable? = catching {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return@catching null
        themedIcon(icon, dark, key) ?: if (forceThemedIcons) forcedThemedIcon(icon, dark, key) else null
    }.getOrNull()

    /** The themed (plate, glyph) [colors] with an app's own [glyph] colour, when it has one. */
    private fun withGlyph(colors: Pair<Int, Int>, glyph: Int?): Pair<Int, Int> =
        if (glyph == null) colors else colors.first to (glyph or (0xFF shl 24))

    /** The glyph colour of the chosen themed style, from its (plate, glyph) [colors]. */
    @RequiresApi(Build.VERSION_CODES.S)
    private fun styleForeground(colors: Pair<Int, Int>, glyph: Int? = null): Int {
        val (bg, fg) = colors
        return when (themedIconStyle) {
            ThemedStyle.INVERTED -> bg
            ThemedStyle.GLASS -> glyph ?: Color.argb(242, 255, 255, 255)
            else -> fg
        }
    }

    /** The plate behind the glyph: solid for most styles, a frosted see-through gradient for Glass. */
    @RequiresApi(Build.VERSION_CODES.S)
    private fun styleBackground(colors: Pair<Int, Int>): Drawable {
        val (bg, fg) = colors
        return when (themedIconStyle) {
            ThemedStyle.INVERTED -> ColorDrawable(fg)
            ThemedStyle.GLASS -> {
                // Lighter at the top, like light catching a pane of glass, with a hint of the accent.
                val accent = context.getColor(android.R.color.system_accent1_300)
                GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(
                        Color.argb(110, 255, 255, 255),
                        Color.argb(70, Color.red(accent), Color.green(accent), Color.blue(accent)),
                        Color.argb(40, 255, 255, 255),
                    ),
                )
            }
            else -> ColorDrawable(bg)
        }
    }

    /**
     * A themed icon for an app that ships none, made from its own artwork. The artwork is reduced to
     * one colour: a small logo on nothing becomes its outline; a filled shape or a full picture keeps
     * what stands out from its main colour (the "M" on a red disc, the text on a logo plate), so it
     * no longer turns into a plain blob. In the Duotone style the whole picture is instead mapped onto
     * two theme colours by brightness, keeping every detail. When the result would still be
     * unrecognisable (almost empty, or almost entirely filled) this gives up and returns null, and
     * the app keeps its normal icon.
     */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun forcedThemedIcon(info: LauncherActivityInfo, dark: Boolean, glyph: Int? = null): Drawable? =
        info.getIcon(0)?.let { forcedThemedIcon(it, dark, colorKey(info), glyph) }

    /** [icon] made into a themed icon from its own artwork (colours read under [key]); see above. */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun forcedThemedIcon(icon: Drawable, dark: Boolean, key: String, glyph: Int? = null): Drawable? {
        val adaptive = icon as? AdaptiveIconDrawable
        val edge = FORCED_ICON_EDGE
        val colors = withGlyph(themedColors(dark, icon, key), glyph)
        val (themeBg, themeFg) = colors
        fun luminance(c: Int): Int = (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000

        if (themedIconStyle == ThemedStyle.DUOTONE) {
            // The full picture (background layer included), each pixel placed between the two colours.
            val bitmap = Bitmap.createBitmap(edge, edge, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            if (adaptive != null) {
                adaptive.background?.mutate()?.let { it.setBounds(0, 0, edge, edge); it.draw(canvas) }
                adaptive.foreground?.mutate()?.let { it.setBounds(0, 0, edge, edge); it.draw(canvas) }
            } else {
                icon.mutate().setBounds(0, 0, edge, edge)
                icon.draw(canvas)
            }
            val pixels = IntArray(edge * edge)
            bitmap.getPixels(pixels, 0, edge, 0, 0, edge, edge)
            var low = 255
            var high = 0
            for (c in pixels) if (Color.alpha(c) > 128) { val l = luminance(c); low = minOf(low, l); high = maxOf(high, l) }
            val span = (high - low).coerceAtLeast(1)
            for (i in pixels.indices) {
                val c = pixels[i]
                val t = ((luminance(c) - low).toFloat() / span).coerceIn(0f, 1f)
                val r = (Color.red(themeBg) + (Color.red(themeFg) - Color.red(themeBg)) * t).toInt()
                val g = (Color.green(themeBg) + (Color.green(themeFg) - Color.green(themeBg)) * t).toInt()
                val b = (Color.blue(themeBg) + (Color.blue(themeFg) - Color.blue(themeBg)) * t).toInt()
                pixels[i] = Color.argb(Color.alpha(c), r, g, b)
            }
            bitmap.setPixels(pixels, 0, edge, 0, 0, edge, edge)
            val picture: Drawable = BitmapDrawable(context.resources, bitmap)
            return AdaptiveIconDrawable(ColorDrawable(themeBg), if (adaptive != null) picture else InsetDrawable(picture, 0.12f))
        }

        val artwork = (adaptive?.foreground ?: icon).mutate()
        val bitmap = Bitmap.createBitmap(edge, edge, Bitmap.Config.ARGB_8888)
        artwork.setBounds(0, 0, edge, edge)
        artwork.draw(Canvas(bitmap))
        val pixels = IntArray(edge * edge)
        bitmap.getPixels(pixels, 0, edge, 0, 0, edge, edge)
        val artAlpha = IntArray(pixels.size) { Color.alpha(pixels[it]) }

        // How much of the square the artwork covers, and its average brightness there.
        var solid = 0
        var solidLuminance = 0L
        for (c in pixels) if (Color.alpha(c) > 200) { solid++; solidLuminance += luminance(c) }
        val coverage = solid.toFloat() / pixels.size
        val tint = styleForeground(colors, glyph) and 0x00FFFFFF
        val tintAlpha = Color.alpha(styleForeground(colors, glyph))

        if (coverage < SILHOUETTE_MAX_COVERAGE) {
            // A small logo on nothing: its own shape is the glyph.
            for (i in pixels.indices) pixels[i] = ((Color.alpha(pixels[i]) * tintAlpha / 255) shl 24) or tint
        } else {
            // A filled shape or a full picture: keep what differs from its main colour.
            val base = (solidLuminance / solid.coerceAtLeast(1)).toInt()
            var strongest = 0
            for (c in pixels) if (Color.alpha(c) > 200) strongest = maxOf(strongest, kotlin.math.abs(luminance(c) - base))
            if (strongest < MIN_CONTRAST) return null // one flat colour: nothing to draw
            for (i in pixels.indices) {
                val c = pixels[i]
                val stand = (kotlin.math.abs(luminance(c) - base) * 255 / strongest).coerceIn(0, 255)
                // Soft edges of faint differences are dropped so noise doesn't smear the glyph.
                val keep = if (stand < 40) 0 else stand
                pixels[i] = ((Color.alpha(c) * keep / 255 * tintAlpha / 255).coerceIn(0, 255) shl 24) or tint
            }
        }

        // A glyph that covers most of what the mask shows reads as a tinted disc with the logo cut
        // out of it, unlike every other themed icon. Turned inside out (the artwork's own outline
        // minus the glyph), the logo is drawn in the glyph colour on the plate like the rest.
        if (visibleShare(pixels, edge, adaptive != null) > INVERT_ABOVE_SHARE) {
            for (i in pixels.indices) {
                val glyphAlpha = Color.alpha(pixels[i])
                val inverted = (artAlpha[i] * tintAlpha / 255 - glyphAlpha).coerceIn(0, 255)
                pixels[i] = (inverted shl 24) or tint
            }
        }

        // Is the result still a recognisable mark? Almost nothing drawn, or nearly everything
        // drawn, means no: the app keeps its normal icon.
        var drawn = 0
        for (c in pixels) if (Color.alpha(c) > 128) drawn++
        val drawnShare = drawn.toFloat() / pixels.size
        if (drawnShare < MIN_GLYPH_SHARE || drawnShare > MAX_GLYPH_SHARE) return null

        bitmap.setPixels(pixels, 0, edge, 0, 0, edge, edge)
        val glyph: Drawable = BitmapDrawable(context.resources, bitmap)
        // An adaptive foreground already carries the platform's margins; a plain icon fills its
        // square, so it is inset to sit inside the mask like the others.
        val layer = if (adaptive != null) glyph else InsetDrawable(glyph, 0.26f)
        return AdaptiveIconDrawable(styleBackground(colors), layer)
    }

    /**
     * Plate and glyph colours for a themed [icon]: in the app's own colour for the Own colour and
     * Soft colour styles (a grey app gets greys), else from the system dynamic (Monet) palette.
     */
    @RequiresApi(Build.VERSION_CODES.S)
    private fun themedColors(dark: Boolean, icon: Drawable, key: String): Pair<Int, Int> {
        val own = themedIconStyle == ThemedStyle.OWN || themedIconStyle == ThemedStyle.SOFT
        val appColor = if (own) appColor(key, icon) else null
        if (appColor == null) return themedColors(dark)
        val sat = IconColors.saturation(appColor)
        return if (themedIconStyle == ThemedStyle.OWN) {
            // A bold plate in the app's colour, the glyph almost white with a hint of it.
            if (dark) {
                IconColors.tone(appColor, sat.coerceIn(0.45f, 0.8f), 0.5f) to IconColors.tone(appColor, 0.12f, 1f)
            } else {
                IconColors.tone(appColor, sat.coerceIn(0.5f, 0.85f), 0.78f) to Color.WHITE
            }
        } else {
            // A quiet plate tinted with the app's colour, the glyph in the colour itself.
            if (dark) {
                IconColors.tone(appColor, 0.35f, 0.22f) to IconColors.tone(appColor, 0.45f, 1f)
            } else {
                IconColors.tone(appColor, 0.16f, 0.97f) to IconColors.tone(appColor, 0.8f, 0.55f)
            }
        }
    }

    /**
     * Each app's own colour, read from its icon once and kept until icons are reloaded: an icon
     * is drawn at several sizes (each a separate fetch), and the colour is the same for all.
     */
    private val appColors = android.util.LruCache<String, Int>(APP_COLOR_CACHE)

    /** The app's install path is in the key: an update (new path) gets its colour read again. */
    private fun colorKey(info: LauncherActivityInfo): String =
        "${info.componentName.flattenToShortString()}#${info.user.hashCode()}@${info.applicationInfo.sourceDir.hashCode()}"

    /** App colours kept across restarts (E9): reading one means drawing the icon and its pixels. */
    private val savedColors by lazy { context.getSharedPreferences(APP_COLOR_PREFS, Context.MODE_PRIVATE) }

    private fun appColor(key: String, icon: Drawable): Int? {
        appColors.get(key)?.let { return if (it == NO_APP_COLOR) null else it }
        val saved = catching { if (savedColors.contains(key)) savedColors.getInt(key, NO_APP_COLOR) else null }.getOrNull()
        val color = if (saved != null) saved.takeIf { it != NO_APP_COLOR } else IconColors.dominant(icon)
        appColors.put(key, color ?: NO_APP_COLOR)
        if (saved == null) catching {
            // Old keys (apps updated or removed) pile up: start over now and then.
            val edit = savedColors.edit()
            if (savedColors.all.size > APP_COLOR_SAVED_MAX) edit.clear()
            edit.putInt(key, color ?: NO_APP_COLOR).apply()
        }
        return color
    }

    /** Background/foreground colours for themed icons, from the system dynamic (Monet) palette. */
    @RequiresApi(Build.VERSION_CODES.S)
    private fun themedColors(dark: Boolean): Pair<Int, Int> = if (dark) {
        context.getColor(android.R.color.system_neutral1_800) to
            context.getColor(android.R.color.system_accent1_100)
    } else {
        context.getColor(android.R.color.system_accent1_100) to
            context.getColor(android.R.color.system_neutral2_700)
    }
}

private const val SPLIT_FIND_TRIES = 10
/** Remembered launcher activities (a few hundred bytes each) — one per installed activity. */
private const val ACTIVITY_INFO_CACHE = 512
private const val SMART_MODE_PACKAGE = "com.motorola.smartmode"
/** Apps whose colour is remembered (a few bytes each). */
private const val APP_COLOR_CACHE = 512
private const val APP_COLOR_PREFS = "folark_app_colors"
private const val APP_COLOR_SAVED_MAX = 1_500
/** "This icon has no colour of its own" in the colour cache (a fully transparent black). */
private const val NO_APP_COLOR = 0
private const val SPLIT_RETRY_MS = 100L

/** Profile changes that change the app list (Private Space locked or unlocked among them). */
private val PROFILE_ACTIONS = listOf(
    "android.intent.action.PROFILE_AVAILABLE",
    "android.intent.action.PROFILE_UNAVAILABLE",
    "android.intent.action.PROFILE_ADDED",
    "android.intent.action.PROFILE_REMOVED",
    Intent.ACTION_MANAGED_PROFILE_AVAILABLE,
    Intent.ACTION_MANAGED_PROFILE_UNAVAILABLE,
)
