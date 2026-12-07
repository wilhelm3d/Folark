package org.arkikeskus.launcher.notifications

import android.app.Notification
import android.os.Build
import android.service.notification.StatusBarNotification
import org.arkikeskus.launcher.model.LiveActivity
import org.arkikeskus.launcher.model.catching
import org.arkikeskus.launcher.notifications.NotificationDotListenerService.Companion.LIVE_CATEGORIES

// The live pill's entries: what is going on right now (timers, calls, navigation, downloads). Split
// out of NotificationDotListenerService.kt; extension functions on the service.

/** Live updates and calls first, then navigation and clocks, then progress bars. */
internal val liveOrder: Comparator<LiveActivity> =
    compareByDescending<LiveActivity> { livePriority(it) }.thenByDescending { it.postTime }

private fun livePriority(a: LiveActivity): Int = when {
    a.critical != null -> 4
    a.category == Notification.CATEGORY_CALL -> 4
    a.category == Notification.CATEGORY_NAVIGATION -> 3
    a.chronometerBase > 0L -> 2
    else -> 1
}

/** The live activities among the active notifications, most important first; null when Android can't be read. */
internal fun NotificationDotListenerService.buildLive(): List<LiveActivity>? {
    val active = catching { activeNotifications }.getOrNull() ?: return null
    val live = ArrayList<LiveActivity>()
    for (sbn in active) {
        if (sbn == null) continue
        // Muted channels stay out of the live pill too, as in the full rebuild.
        if (isHiddenChannel(sbn)) continue
        val serial = catching { userManager?.getSerialNumberForUser(sbn.user) }.getOrNull() ?: 0L
        catching { liveEntry(sbn, serial) }.getOrNull()?.let(live::add)
    }
    return live.sortedWith(liveOrder)
}

/**
 * An ongoing notification about something happening right now, as a [LiveActivity]: Android 16
 * live updates (promoted ongoing), anything with a running clock (timers, stopwatches, calls),
 * navigation, a workout, location sharing, or a task with a progress bar (downloads, uploads).
 * Media has its own widget and taskbar icon, so players are left out; so is Folark itself.
 */
internal fun NotificationDotListenerService.liveEntry(sbn: StatusBarNotification, serial: Long): LiveActivity? {
    val n = sbn.notification ?: return null
    if (sbn.packageName == packageName) return null
    if ((n.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return null
    val ongoing = (n.flags and (Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE)) != 0
    val promoted = Build.VERSION.SDK_INT >= 36 && (n.flags and Notification.FLAG_PROMOTED_ONGOING) != 0
    if (!ongoing && !promoted) return null
    val extras = n.extras
    if (extras?.containsKey(Notification.EXTRA_MEDIA_SESSION) == true) return null
    val chronometer = extras?.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER) == true && n.`when` > 0L
    val max = extras?.getInt(Notification.EXTRA_PROGRESS_MAX) ?: 0
    val indeterminate = extras?.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE) == true
    val category = n.category
    val live = promoted || chronometer || max > 0 || indeterminate || category in LIVE_CATEGORIES
    if (!live) return null
    val critical = if (Build.VERSION.SDK_INT >= 36) catching { n.shortCriticalText }.getOrNull() else null
    val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.takeIf { it.isNotBlank() }
        ?: appLabel(sbn.packageName)
    return LiveActivity(
        key = sbn.key,
        packageName = sbn.packageName,
        userSerial = serial,
        icon = n.smallIcon,
        color = n.color.takeIf { it != Notification.COLOR_DEFAULT },
        title = title,
        text = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty(),
        critical = critical,
        chronometerBase = if (chronometer) n.`when` else 0L,
        countDown = extras?.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN) == true,
        progress = if (max > 0) ((extras?.getInt(Notification.EXTRA_PROGRESS) ?: 0).toFloat() / max).coerceIn(0f, 1f) else null,
        indeterminate = indeterminate,
        category = category,
        postTime = sbn.postTime,
        contentIntent = n.contentIntent,
        appLabel = appLabel(sbn.packageName),
        subText = extras?.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.takeIf { it.isNotBlank() },
        bigText = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.takeIf { it.isNotBlank() },
        actions = liveActions(n),
        // Android draws its own chip for these: a promoted Live update, or an ongoing call.
        systemChip = promoted || (category == Notification.CATEGORY_CALL && ongoing),
    )
}

/** Up to three of [n]'s buttons that just do something (no reply boxes), for the opened-up pill. */
private fun liveActions(n: Notification): List<LiveActivity.Action> =
    n.actions.orEmpty()
        .filter { it.actionIntent != null && it.remoteInputs.isNullOrEmpty() && !it.title.isNullOrBlank() }
        .take(3)
        .map { LiveActivity.Action(it.title.toString(), it.actionIntent) }
