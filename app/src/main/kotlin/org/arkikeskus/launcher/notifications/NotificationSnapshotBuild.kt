package org.arkikeskus.launcher.notifications

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.service.notification.NotificationListenerService.Ranking
import android.service.notification.NotificationListenerService.RankingMap
import android.service.notification.StatusBarNotification
import android.util.Log
import org.arkikeskus.launcher.data.PeopleGrouping
import org.arkikeskus.launcher.data.PersonTileState
import org.arkikeskus.launcher.data.StatusNotification
import org.arkikeskus.launcher.model.LiveActivity
import org.arkikeskus.launcher.model.catching
import org.arkikeskus.launcher.notifications.NotificationDotListenerService.Companion.RELEASE_SLACK_MS
import org.arkikeskus.launcher.notifications.NotificationDotListenerService.Companion.TAG

// Building a snapshot (dots, status-bar icons, people tiles, live activities) from Android's active
// notifications. Split out of NotificationDotListenerService.kt; extension functions on the service,
// so they read its state through the same implicit receiver.

/** One rebuild's results: built off the main thread ([buildSnapshot]), published on it (`publish`). */
internal class Snapshot(
    val counts: Map<String, Int>,
    val icons: List<StatusNotification>,
    val all: List<StatusNotification>,
    val live: List<LiveActivity>,
    val people: List<PersonTileState>,
    val activeKeys: Set<String>,
    /** Held deadlines to forget: delivered now, or their notification is gone for good. */
    val forget: Map<String, Long>,
)

/**
 * Off the main thread: reads Android's active notifications and builds everything the launcher
 * shows from them. [heldUntil], [settingsReady] and [batchEnabled] are the main thread's values
 * at the start (copied). Null when Android's list can't be read.
 */
internal fun NotificationDotListenerService.buildSnapshot(
    heldUntil: Map<String, Long>, settingsReady: Boolean, batchEnabled: Boolean,
): Snapshot? {
    val active = catching { activeNotifications }.getOrNull() ?: return null
    val ranking = catching { currentRanking }.getOrNull()
    val tmp = Ranking()
    val counts = HashMap<String, Int>()
    val iconCounts = HashMap<String, Int>()
    val visual = LinkedHashMap<String, StatusNotification>()
    val openable = HashMap<String, StatusNotification>()
    val allNotifs = ArrayList<StatusNotification>()
    val people = ArrayList<org.arkikeskus.launcher.data.PersonEntry>()
    val live = ArrayList<LiveActivity>()
    val now = System.currentTimeMillis()
    val activeKeys = active.filterNotNull().map { it.key }.toSet()
    val released = heldUntil.filter { (key, until) ->
        settingsReady && key in activeKeys && (!batchEnabled || now >= until)
    }
    // Released ones are delivered with this snapshot: they no longer count as held below.
    val held = heldUntil - released.keys
    for (sbn in active) {
        if (sbn == null) continue
        val serial = catching { userManager?.getSerialNumberForUser(sbn.user) }.getOrNull() ?: 0L
        val key = "${sbn.packageName}/$serial"
        // A channel hidden for this app (the notification widget's mute action): none of Folark's
        // surfaces show it — dots, status icons, widgets, people tiles. Android's shade is untouched.
        if (isHiddenChannel(sbn)) continue
        // People tiles: conversation-like notifications reduced to sender + text + actions; any
        // other real (icon-worthy, not ongoing) notification becomes an app-grouped entry.
        val person = catching { personEntry(sbn, serial, ranking, tmp) }.getOrNull()
        when {
            person != null -> people.add(person.copy(heldUntil = held[sbn.key] ?: 0L))
            isIconWorthy(sbn) && (sbn.notification.flags and Notification.FLAG_ONGOING_EVENT) == 0 ->
                catching { appEntry(sbn, serial) }.getOrNull()?.let(people::add)
        }
        // Live pill: what is going on right now (never held: it is about this moment).
        catching { liveEntry(sbn, serial) }.getOrNull()?.let(live::add)
        // Only launcher surfaces wait. Android's shade, sound and heads-up remain unchanged.
        if (sbn.key in held) continue
        // Dots: strict badge-worthy filter (meaningful home-icon badges).
        if (isBadgeWorthy(sbn, ranking, tmp)) {
            counts[key] = (counts[key] ?: 0) + 1
        }
        // Status-bar icons + the notifications widget: looser filter so silent/low-priority
        // notifs (Google News etc.) show too. One entry per app — the most recent — carrying
        // the app's icon-worthy total so the widget's count always matches what it lists.
        if (isIconWorthy(sbn)) {
            val smallIcon = sbn.notification?.smallIcon ?: continue
            iconCounts[key] = (iconCounts[key] ?: 0) + 1
            val flags = sbn.notification?.flags ?: 0
            val extras = sbn.notification?.extras
            val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            val text = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()
            val color = if (sbn.notification?.color != Notification.COLOR_DEFAULT) sbn.notification?.color else null
            val actions = sbn.notification?.actions?.toList() ?: emptyList()
            val entry = StatusNotification(
                key = sbn.key,
                packageName = sbn.packageName,
                icon = smallIcon,
                postTime = sbn.postTime,
                userSerial = serial,
                contentIntent = sbn.notification?.contentIntent,
                autoCancel = (flags and Notification.FLAG_AUTO_CANCEL) != 0,
                preferSmallIcon = extras?.getBoolean(Notification.EXTRA_PREFER_SMALL_ICON) == true,
                title = title,
                text = text,
                color = color,
                actions = actions,
                channelId = sbn.notification?.channelId,
                channelName = channelName(sbn, ranking, tmp),
            )

            val isSilent = if (ranking != null && ranking.getRanking(sbn.key, tmp)) {
                tmp.importance < NotificationManager.IMPORTANCE_DEFAULT
            } else false
            val isOngoing = sbn.isOngoing

            // The system itself ("android": USB, debugging, module manager notices) is no app news.
            if (!isSilent && !isOngoing && sbn.packageName != SYSTEM_PACKAGE) {
                allNotifs.add(entry)
            }

            val curVisual = visual[key]
            if (curVisual == null || sbn.postTime > curVisual.postTime) visual[key] = entry
            if (entry.contentIntent != null) {
                val curOpen = openable[key]
                if (curOpen == null || sbn.postTime > curOpen.postTime) openable[key] = entry
            }
        }
    }
    Log.d(TAG, "badge snapshot: ${counts.size} app(s) badged")
    val icons = (
        visual.map { (k, v) ->
            // Visual icon = newest notification; tap action = newest OPENABLE notification, so a
            // newer intentless post never buries an older tappable one. count = app's total.
            val open = openable[k]
            v.copy(
                count = iconCounts[k] ?: 1,
                key = open?.key ?: v.key,
                contentIntent = open?.contentIntent,
                autoCancel = open?.autoCancel ?: false,
            )
        }.sortedByDescending { it.postTime }
    )
    // Migration: earlier betas snoozed in Android. Those existing snoozes cannot be released
    // through the public listener API; keep showing them until Android delivers them.
    var stale: Map<String, Long> = emptyMap()
    if (held.isNotEmpty()) {
        val snoozed = catching { snoozedNotifications }.getOrNull().orEmpty().filterNotNull()
        val snoozedKeys = snoozed.map { it.key }.toSet()
        for (sbn in snoozed) {
            if (sbn.key in activeKeys) continue
            val until = held[sbn.key] ?: continue
            val serial = catching { userManager?.getSerialNumberForUser(sbn.user) }.getOrNull() ?: 0L
            val entry = catching { personEntry(sbn, serial, ranking, tmp) }.getOrNull() ?: continue
            people.add(entry.copy(heldUntil = until))
        }
        // Forget entries whose notification is gone for good (delivered and then dismissed, or
        // cancelled by its app while snoozed), so the persisted map doesn't grow forever.
        stale = held.filter { (k, until) -> k !in activeKeys && k !in snoozedKeys && now > until + RELEASE_SLACK_MS }
    }
    return Snapshot(
        counts = counts,
        icons = icons,
        all = allNotifs.sortedByDescending { it.postTime },
        live = live.sortedWith(liveOrder),
        people = PeopleGrouping.group(people),
        activeKeys = activeKeys,
        forget = released + stale,
    )
}

/** The notification came in on a channel muted from the notifications widget. */
internal fun NotificationDotListenerService.isHiddenChannel(sbn: StatusBarNotification): Boolean {
    val id = sbn.notification?.channelId ?: return false
    return hiddenChannels[sbn.packageName]?.contains(id) == true
}

/** The name the app gave [sbn]'s channel, from the ranking (null when it is not known). */
internal fun NotificationDotListenerService.channelName(
    sbn: StatusBarNotification, ranking: RankingMap?, tmp: Ranking,
): String? =
    catching {
        if (ranking?.getRanking(sbn.key, tmp) == true) tmp.channel?.name?.toString()?.takeIf { it.isNotBlank() } else null
    }.getOrNull()

/**
 * Approximates SystemUI's heads-up decision (NotificationInterruptStateProvider.shouldHeadsUp): a
 * high-importance (or full-screen-intent) notification that isn't peek-suppressed. On a match the
 * system transiently reveals its own status bar over our content. A false positive only briefly
 * blanks the themed bar, so the check is deliberately lenient.
 */
internal fun NotificationDotListenerService.isHeadsUpWorthy(sbn: StatusBarNotification): Boolean {
    val n = sbn.notification ?: return false
    val r = Ranking()
    val ranked = catching { currentRanking?.getRanking(sbn.key, r) == true }.getOrDefault(false)
    val importance = if (ranked) r.importance else NotificationManager.IMPORTANCE_DEFAULT
    val peekSuppressed = ranked &&
        (r.suppressedVisualEffects and NotificationManager.Policy.SUPPRESSED_EFFECT_PEEK) != 0
    return !peekSuppressed &&
        (importance >= NotificationManager.IMPORTANCE_HIGH || n.fullScreenIntent != null)
}

internal fun NotificationDotListenerService.isBadgeWorthy(
    sbn: StatusBarNotification, ranking: RankingMap?, tmp: Ranking,
): Boolean {
    val n = sbn.notification ?: return false
    if ((n.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return false
    if (ranking?.getRanking(sbn.key, tmp) == true) {
        if (!tmp.canShowBadge()) return false
        if (tmp.channel?.id == NotificationChannel.DEFAULT_CHANNEL_ID &&
            (n.flags and Notification.FLAG_ONGOING_EVENT) != 0
        ) {
            return false
        }
    }
    val title = n.extras?.getCharSequence(Notification.EXTRA_TITLE)
    val text = n.extras?.getCharSequence(Notification.EXTRA_TEXT)
    return !title.isNullOrEmpty() || !text.isNullOrEmpty()
}

/**
 * Looser filter for the status-bar icons: like the system status bar, it shows a glyph for any real
 * notification — including silent / low-importance ones whose channel disables badges (Google News,
 * "now playing", etc.) and custom-view/MediaStyle ones that carry a small icon but no title/text.
 * We only drop group summaries (they duplicate their children's icons). Notably it does NOT consult
 * `canShowBadge()`, which is what the strict [isBadgeWorthy] dot filter uses.
 */
internal fun NotificationDotListenerService.isIconWorthy(sbn: StatusBarNotification): Boolean {
    val n = sbn.notification ?: return false
    if ((n.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return false
    // A custom-RemoteViews / MediaStyle notification can carry a user-visible glyph with neither
    // EXTRA_TITLE nor EXTRA_TEXT — the system bar shows it, so we do too. Require a small icon.
    val title = n.extras?.getCharSequence(Notification.EXTRA_TITLE)
    val text = n.extras?.getCharSequence(Notification.EXTRA_TEXT)
    return !title.isNullOrEmpty() || !text.isNullOrEmpty() || n.smallIcon != null
}

/** Android itself as a notification sender (USB, debugging, overlay and module manager notices). */
private const val SYSTEM_PACKAGE = "android"
