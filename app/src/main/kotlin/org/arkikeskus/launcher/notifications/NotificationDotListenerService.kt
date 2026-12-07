package org.arkikeskus.launcher.notifications

import org.arkikeskus.launcher.model.safeScope
import android.app.Notification
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.UserManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.content.ContextCompat
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.arkikeskus.launcher.data.BatchSchedule
import org.arkikeskus.launcher.data.NotificationBadgeRepository
import org.arkikeskus.launcher.data.SettingsRepository
import org.arkikeskus.launcher.model.ScreenType
import javax.inject.Inject
import org.arkikeskus.launcher.model.catching

/**
 * Streams notification-dot counts into [NotificationBadgeRepository]. On every connect/post/remove we
 * recompute the full snapshot from [getActiveNotifications] (simple and always consistent) and group
 * the notifications by package + profile.
 *
 * Two filters, deliberately different (this is why the status-bar icons show more than the dots):
 * - **Dots** use the strict "badge-worthy" filter, mirroring AOSP Launcher3's
 *   `NotificationListener.notificationIsValidForUI`: the channel must allow badges, group summaries and
 *   content-less notifications are skipped, and ongoing notifications on the legacy default channel
 *   don't count. This keeps the home-icon dots meaningful.
 * - **Status-bar icons** use a looser "icon-worthy" filter (not a group summary + has a title or text),
 *   like the real system status bar — so low-priority/silent notifications whose channel sets
 *   `canShowBadge = false` (e.g. Google News) still show their glyph in the bar.
 * - **People tiles** take only conversation-like notifications (messages, calls, mail — see
 *   [personEntry]) and reduce each to its sender, newest text and quick actions; the repository
 *   groups them by person across apps.
 * - **Batch delivery** (opt-in, see [NotificationHeld]) keeps the launcher's dots and status icons
 *   quiet until delivery; people tiles show "waiting". Android notifications stay active, so updates
 *   to the same key still arrive here and can bypass the batch for pinned people, missed calls and
 *   one-time codes.
 *
 * This class owns the listener's lifecycle and refresh scheduling; what a snapshot contains is built
 * in `NotificationSnapshotBuild.kt`, a notification's person/live/held readings in
 * `NotificationPeople.kt`, `NotificationLive.kt` and `NotificationHeld.kt`.
 *
 * Requires the user to grant notification access (Settings → Notifications → Device & app
 * notifications); until then the system never binds this service.
 */
@AndroidEntryPoint
class NotificationDotListenerService : NotificationListenerService() {

    @Inject
    lateinit var badgeRepository: NotificationBadgeRepository

    @Inject
    lateinit var settingsRepository: SettingsRepository

    /** Lives while the listener is connected; carries the batch settings + pins into [holdForBatch]. */
    private var settingsJob: Job? = null
    private var hiddenJob: Job? = null
    internal val scope: CoroutineScope = safeScope(Dispatchers.Main.immediate)

    @Volatile internal var batchEnabled = false
    @Volatile internal var batchTimes: List<Int> = emptyList()
    /** Person keys that always come through: pinned people and the aliases that merge into them. */
    @Volatile internal var vipKeys: Set<String> = emptySet()

    /** Packages that handle mailto: links — the mail clients. Their notifications carry the sender
     *  as the title and the subject as the text, but almost none set CATEGORY_EMAIL (Gmail doesn't),
     *  so the app being a mail client is the signal. Re-read on connect and package changes. */
    @Volatile internal var mailPackages: Set<String> = emptySet()

    /** Notification channels hidden per package (the widget's mute action); read at each snapshot. */
    @Volatile internal var hiddenChannels: Map<String, Set<String>> = emptyMap()

    /**
     * Local delivery deadlines, including legacy snoozes made by earlier beta versions. Written from
     * the listener's callbacks (main thread) and read by a snapshot build (see [NotificationHeld]).
     */
    internal val heldUntil = HashMap<String, Long>()
    internal var heldLoaded = false
    internal var settingsReady = false
    internal var heldDirty = false
    internal val heldSaver = Runnable { flushHeld() }

    internal val userManager by lazy { getSystemService(UserManager::class.java) }

    /** Keys that have already fired a heads-up, so a FLAG_ONLY_ALERT_ONCE re-post doesn't re-trigger.
     *  Touched only from NLS callbacks (main thread), so it needs no synchronisation. */
    private val alertedKeys = HashSet<String>()

    internal val handler = Handler(Looper.getMainLooper())
    private var snapshotRetriesLeft = 0
    private val retryRefresh = Runnable { refresh() }
    private val deliverBatch = Runnable { refreshWithRetries() }
    internal var connected = false
    private var packageRefreshJob: Job? = null
    private var receiverRegistered = false
    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            appLabels.clear()
            // An uninstalled app's held notifications would sit in the map (and the settings
            // store) forever: forget them.
            if (intent?.action == Intent.ACTION_PACKAGE_REMOVED) {
                intent.data?.schemeSpecificPart?.let { pruneHeldFor(it) }
            }
            refreshMailPackages()
        }
    }
    private val timeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (heldUntil.isNotEmpty()) refreshWithRetries()
        }
    }

    internal companion object {
        /**
         * Saves the held notifications. One for the whole process, not one per listener: a save
         * started as a listener stops must still land, and a scope per listener would outlive it.
         */
        val persistScope = safeScope(Dispatchers.IO)

        /** Notification categories that are about something going on now. */
        val LIVE_CATEGORIES = setOf(
            Notification.CATEGORY_CALL,
            Notification.CATEGORY_NAVIGATION,
            Notification.CATEGORY_STOPWATCH,
            Notification.CATEGORY_WORKOUT,
            Notification.CATEGORY_LOCATION_SHARING,
        )

        const val TAG = "NotifDots"

        /** How long after the last change the held notifications are saved. */
        const val HELD_SAVE_DELAY_MS = 3_000L

        /** Cap on the held-notification map (and the settings store it persists to). */
        const val HELD_MAX = 300
        const val MAX_SNAPSHOT_RETRIES = 2
        const val SNAPSHOT_RETRY_DELAY_MS = 500L

        /** How long posts and removals are gathered into one rebuild (well under a frame's notice). */
        const val COALESCE_MS = 40L
        /** Updates of an ongoing notification already shown: at most one rebuild a second. */
        const val QUIET_UPDATE_MS = 1_000L

        /** Floor between full snapshot rebuilds: a sustained stream of posts (a mail sync, a group
         *  chat) is not an ongoing update, so it would otherwise rebuild up to 25 times a second. */
        const val MIN_FULL_REBUILD_MS = 250L

        /** Grace period for legacy snoozes to reappear before deleting stale bookkeeping. */
        const val RELEASE_SLACK_MS = 60_000L
    }

    /** Refresh now, allowing a bounded number of delayed retries if the snapshot read fails —
     *  without one, a single transient Binder failure would leave a removed notification visible
     *  until the next callback happens to fire. */
    private fun refreshWithRetries() {
        snapshotRetriesLeft = MAX_SNAPSHOT_RETRIES
        handler.removeCallbacks(retryRefresh)
        handler.removeCallbacks(coalescedRefresh)
        refreshQueued = false
        refresh()
    }

    /**
     * For posts and removals: one rebuild for a burst. A messaging app waking from Doze can post a
     * dozen notifications within a few ms; each rebuild reads Android's whole list and redraws the
     * dots, the people tiles and the notifications widget, so they are gathered for [COALESCE_MS]
     * and done once. A steady stream still refreshes every [COALESCE_MS], never later.
     */
    private fun scheduleRefresh(delayMs: Long = COALESCE_MS) {
        // A full rebuild supersedes any pending live-only update.
        if (liveRefreshQueued) {
            handler.removeCallbacks(liveRefreshRunnable)
            liveRefreshQueued = false
        }
        // A full rebuild is deferred to the floor, never dropped: nothing is lost, it is only
        // gathered (the snapshot read copies every active notification over Binder).
        val sinceLast = android.os.SystemClock.uptimeMillis() - lastFullRefreshAt
        val wait = maxOf(delayMs, MIN_FULL_REBUILD_MS - sinceLast)
        // Already coming at least as soon: nothing to do. A slow one waiting is brought forward.
        if (refreshQueued && queuedDelay <= wait) return
        handler.removeCallbacks(coalescedRefresh)
        refreshQueued = true
        queuedDelay = wait
        handler.postDelayed(coalescedRefresh, wait)
    }

    /**
     * Ongoing notifications seen before (a download, a timer, music, navigation): their updates
     * come several times a second and change only a progress or a time, so they rebuild at most
     * every [QUIET_UPDATE_MS] instead of after [COALESCE_MS]. Every rebuild reads Android's whole
     * list and redraws dots, people tiles, widgets and the live pill.
     */
    private val ongoingKeys = HashSet<String>()

    private fun isQuietUpdate(sbn: StatusBarNotification): Boolean {
        val flags = sbn.notification?.flags ?: return false
        val ongoing = (flags and (Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE)) != 0
        if (!ongoing) return false
        return !ongoingKeys.add(sbn.key)
    }

    private var queuedDelay = 0L
    private var refreshQueued = false

    /** When the last full snapshot began (uptime millis): see [MIN_FULL_REBUILD_MS]. */
    private var lastFullRefreshAt = 0L
    private val coalescedRefresh = Runnable {
        refreshQueued = false
        refreshWithRetries()
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        Log.d(TAG, "listener connected")
        connected = true
        settingsReady = false
        badgeRepository.registerCanceller { key -> catching { cancelNotification(key) } }
        badgeRepository.registerAllCanceller { excludeKeys ->
            catching {
                val activeKeys = activeNotifications.map { it.key }
                val toCancel = activeKeys.filter { it !in excludeKeys }
                toCancel.forEach { cancelNotification(it) }
            }
        }
        if (!receiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addAction(Intent.ACTION_PACKAGE_REMOVED)
                addAction(Intent.ACTION_PACKAGE_CHANGED)
                addAction(Intent.ACTION_PACKAGE_REPLACED)
                addDataScheme("package")
            }
            ContextCompat.registerReceiver(this, packageReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            ContextCompat.registerReceiver(this, timeReceiver, IntentFilter().apply {
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
                addAction(Intent.ACTION_SCREEN_ON)
            }, ContextCompat.RECEIVER_NOT_EXPORTED)
            receiverRegistered = true
        }
        mailPackages = queryMailPackages()
        settingsJob?.cancel()
        // Hidden notification channels (the widget's mute action, undone in Settings): kept current
        // for the snapshot filter. A change rebuilds at once, so a muted channel leaves (or an
        // unmuted one comes back) right away instead of at the next notification.
        hiddenJob?.cancel()
        hiddenJob = scope.launch {
            settingsRepository.hiddenChannels.distinctUntilChanged().collect {
                val changed = it != hiddenChannels
                hiddenChannels = it
                if (changed) scheduleRefresh()
            }
        }
        settingsJob = scope.launch {
            if (!heldLoaded) {
                val saved = catching { settingsRepository.heldNotifications.first() }.getOrDefault(emptyMap())
                for ((k, v) in saved) heldUntil.putIfAbsent(k, v)
                heldLoaded = true
            }
            combine(
                settingsRepository.settings(ScreenType.OUTER), settingsRepository.pinnedPeople, settingsRepository.peopleAliases,
            ) { s, pinned, aliases ->
                val pins = pinned.map { it.key }.toSet()
                Triple(s.widgets.peopleBatchEnabled, BatchSchedule.parse(s.widgets.peopleBatchTimes), pins + aliases.filterValues { it in pins }.keys)
            }.distinctUntilChanged().onEach { (enabled, times, vips) ->
                batchEnabled = enabled
                batchTimes = times
                vipKeys = vips
                settingsReady = true
                refreshWithRetries()
            }.collect {}
        }
        refreshWithRetries()
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        flushHeld()
        connected = false
        handler.removeCallbacks(retryRefresh)
        handler.removeCallbacks(deliverBatch)
        handler.removeCallbacks(coalescedRefresh)
        handler.removeCallbacks(liveRefreshRunnable)
        refreshQueued = false
        liveRefreshQueued = false
        stopPackageRefresh()
        settingsJob?.cancel()
        settingsJob = null
        hiddenJob?.cancel()
        hiddenJob = null
        badgeRepository.clearCanceller()
        badgeRepository.clearAllCanceller()
        badgeRepository.setBadges(emptyMap())
        badgeRepository.setIcons(emptyList())
        badgeRepository.setAllNotifications(emptyList())
        badgeRepository.setPeople(emptyList())
        alertedKeys.clear()
        nudgedKeys.clear()
        // Aggressive OEM battery managers (Samsung, Xiaomi, …) can unbind the listener; ask the system
        // to rebind so dots + status-bar icons come back on their own instead of the user having to
        // re-toggle notification access. No-op if the system declines.
        catching { requestRebind(ComponentName(this, NotificationDotListenerService::class.java)) }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        // A heads-up post makes the system transiently show ITS status bar over our content; tell the
        // repo so the home screen can blank the themed bar for that window (the reveal isn't dispatched
        // as an inset, so this is the only app-observable signal — see the audit note in StatusBar).
        if (sbn != null && isHeadsUpWorthy(sbn) && shouldAlert(sbn)) badgeRepository.notifyHeadsUp()
        if (sbn != null && settingsReady) holdForBatch(sbn)
        if (sbn != null) catching { maybeNudge(sbn) }
        // FIX #3: for quiet updates (ongoing notifications whose progress/time changed — timers,
        // navigation, music, downloads) only the live pill needs to change. Avoid a full snapshot
        // rebuild (Binder IPC + badge/people/icon re-sort) up to 60 times a minute by updating
        // only the live list. A full rebuild is still issued when a genuinely new or removed
        // notification arrives (COALESCE_MS path).
        if (sbn != null && isQuietUpdate(sbn)) {
            scheduleLiveRefresh()
        } else {
            scheduleRefresh()
        }
    }

    /** Handler runnable for the lightweight live-only update. */
    private val liveRefreshRunnable = Runnable { refreshLiveOnly() }
    private var liveRefreshQueued = false

    /**
     * Schedules a lightweight live-pill-only refresh, coalesced like the full refresh.
     * Cancelled and superseded whenever a full [scheduleRefresh] is queued (a full rebuild
     * already updates the live list too).
     */
    private fun scheduleLiveRefresh() {
        if (refreshQueued || liveRefreshQueued) return
        liveRefreshQueued = true
        handler.postDelayed(liveRefreshRunnable, QUIET_UPDATE_MS)
    }

    /**
     * Lightweight refresh that updates only [badgeRepository.setLive]: iterates active
     * notifications to recompute live-activity entries (progress values, elapsed times) without
     * touching badge counts, status-bar icons, or people tiles. Used for ongoing-notification
     * quiet updates (timers, downloads, navigation) where only the live pill changes.
     */
    private fun refreshLiveOnly() {
        liveRefreshQueued = false
        if (!connected || !heldLoaded) return
        // A full rebuild under way publishes the live list too.
        if (refreshJob?.isActive == true) return
        liveJob?.cancel()
        liveJob = scope.launch {
            val live = withContext(buildDispatcher) { buildLive() } ?: return@launch
            if (connected) badgeRepository.setLive(live)
        }
    }

    /**
     * The rebuilds under way. Reading Android's list copies every active notification over Binder,
     * and building the dots, icons, people tiles and live list from it is real work: both happen off
     * the main thread, which the listener shares with the home screen. A newer rebuild replaces one
     * still under way.
     */
    private var refreshJob: Job? = null
    private var liveJob: Job? = null

    /** Where a rebuild is read and built: off the main thread (the listener test builds in place). */
    internal var buildDispatcher: CoroutineDispatcher = Dispatchers.Default

    /** Notifications that already nudged their app's icon (a silent update must not nudge again). */
    private val nudgedKeys = HashSet<String>()

    /**
     * A new notification someone would want to notice: its app's icon nudges on home and on the
     * taskbar. Not for ongoing ones, silent ones, ones held for the batch, or quiet updates.
     *
     * FIX #2: the icon-colour bitmap decode (createBitmap + draw + getPixels) used to run on the
     * NLS main thread. All gate checks still run on main for thread-safety (nudgedKeys, heldUntil);
     * only the bitmap work is dispatched to Default when the notification itself carries no colour.
     */
    private fun maybeNudge(sbn: StatusBarNotification) {
        val n = sbn.notification ?: return
        if ((n.flags and (Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE)) != 0) return
        if (sbn.key in heldUntil) return
        val first = nudgedKeys.add(sbn.key)
        if (!first && (n.flags and Notification.FLAG_ONLY_ALERT_ONCE) != 0) return
        val ranking = catching { currentRanking }.getOrNull()
        val tmp = Ranking()
        if (!isBadgeWorthy(sbn, ranking, tmp)) return
        if (ranking?.getRanking(sbn.key, tmp) == true && tmp.importance < NotificationManager.IMPORTANCE_DEFAULT) return
        val serial = catching { userManager?.getSerialNumberForUser(sbn.user) }.getOrNull() ?: 0L
        val notifColor = n.color.takeIf { it != Notification.COLOR_DEFAULT && it != 0 }
        val pkg = sbn.packageName
        val badgeKey = "${pkg}/$serial"
        if (notifColor != null) {
            // Fast path: the notification itself supplies a colour; no bitmap work needed.
            badgeRepository.nudge(badgeKey, notifColor)
        } else {
            // Slow path: decode the app icon to find its brand colour off the main thread.
            scope.launch(Dispatchers.Default) {
                badgeRepository.nudge(badgeKey, iconColors.colorOf(pkg))
            }
        }
    }

    /** Icon colours by icon version, so an app update (a new icon) is coloured afresh. */
    private val iconColors by lazy { IconColorCache(packageManager) }

    override fun onNotificationRemoved(sbn: StatusBarNotification?, rankingMap: RankingMap?, reason: Int) {
        if (sbn != null) alertedKeys.remove(sbn.key)
        if (sbn != null) nudgedKeys.remove(sbn.key)
        if (sbn != null) ongoingKeys.remove(sbn.key)
        // A user snoozing an already-held notification leaves its deadline intact. Only a real
        // removal (dismissed or cancelled by the app) forgets it.
        if (sbn != null && reason != REASON_SNOOZED && heldUntil.remove(sbn.key) != null) persistHeld()
        scheduleRefresh()
    }

    /** A FLAG_ONLY_ALERT_ONCE notification heads-ups only on its FIRST post; a re-post (same key) must
     *  not re-trigger (mirrors SystemUI's alertAgain / shouldHunAgain) — otherwise a frequently-updating
     *  ongoing HIGH-importance notification would keep the themed bar blanked forever. */
    private fun shouldAlert(sbn: StatusBarNotification): Boolean {
        val firstTime = alertedKeys.add(sbn.key)
        val onlyOnce = ((sbn.notification?.flags ?: 0) and Notification.FLAG_ONLY_ALERT_ONCE) != 0
        return firstTime || !onlyOnce
    }

    private fun refresh() {
        if (!connected || !heldLoaded) return
        lastFullRefreshAt = android.os.SystemClock.uptimeMillis()
        // What the main thread owns, copied for the build: the held deadlines and the batch switches.
        val held = HashMap(heldUntil)
        val ready = settingsReady
        val batch = batchEnabled
        liveJob?.cancel()
        refreshJob?.cancel()
        refreshJob = scope.launch {
            val snapshot = withContext(buildDispatcher) { buildSnapshot(held, ready, batch) }
            if (snapshot == null) {
                // A transient Binder failure: keep the last good snapshot (a stale removal self-heals on
                // the next post/remove callback) but leave a trail so a persistent failure is visible.
                Log.w(TAG, "activeNotifications unavailable; keeping the previous snapshot")
                if (snapshotRetriesLeft > 0) {
                    snapshotRetriesLeft--
                    handler.postDelayed(retryRefresh, SNAPSHOT_RETRY_DELAY_MS)
                }
                return@launch
            }
            publish(snapshot)
        }
    }

    /** Main thread: forgets the deadlines the build found done, publishes, lays the next delivery. */
    private fun publish(s: Snapshot) {
        if (!connected) return
        // Only a deadline the main thread didn't change while the snapshot was built.
        var changed = false
        for ((key, until) in s.forget) {
            if (heldUntil[key] == until) {
                heldUntil.remove(key)
                changed = true
            }
        }
        if (changed) persistHeld()
        badgeRepository.setBadges(s.counts)
        badgeRepository.setIcons(s.icons)
        badgeRepository.setAllNotifications(s.all)
        badgeRepository.setLive(s.live)
        badgeRepository.setPeople(s.people)
        handler.removeCallbacks(deliverBatch)
        if (settingsReady) {
            heldUntil.filterKeys { it in s.activeKeys }.values.minOrNull()?.let { until ->
                handler.postDelayed(deliverBatch, (until - System.currentTimeMillis()).coerceAtLeast(1L))
            }
        }
    }

    /**
     * App labels by package, filled lazily and emptied when any package changes (an update can
     * rename an app). Concurrent: read while a snapshot is built, emptied by the package receiver.
     */
    internal val appLabels = java.util.concurrent.ConcurrentHashMap<String, String>()

    private fun refreshMailPackages() {
        packageRefreshJob?.cancel()
        packageRefreshJob = scope.launch {
            val packages = withContext(Dispatchers.IO) { queryMailPackages() }
            if (!connected) return@launch
            mailPackages = packages
            refreshWithRetries()
        }
    }

    private fun stopPackageRefresh() {
        packageRefreshJob?.cancel()
        packageRefreshJob = null
        if (receiverRegistered) {
            unregisterReceiver(packageReceiver)
            unregisterReceiver(timeReceiver)
            receiverRegistered = false
        }
    }

    override fun onDestroy() {
        connected = false
        flushHeld()
        handler.removeCallbacksAndMessages(null)
        liveRefreshQueued = false
        stopPackageRefresh()
        scope.cancel()
        super.onDestroy()
    }
}
