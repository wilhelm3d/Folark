package org.arkikeskus.launcher.notifications

import android.service.notification.NotificationListenerService.Ranking
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.launch
import org.arkikeskus.launcher.data.BatchDelivery
import org.arkikeskus.launcher.data.BatchSchedule
import org.arkikeskus.launcher.model.catching
import org.arkikeskus.launcher.notifications.NotificationDotListenerService.Companion.HELD_MAX
import org.arkikeskus.launcher.notifications.NotificationDotListenerService.Companion.HELD_SAVE_DELAY_MS

// The held-notification ledger: which notifications the batch holds back, their local deadlines, and
// how they are saved. Split out of NotificationDotListenerService.kt; extension functions on the
// service, which owns the map (main thread) and the [NotificationDotListenerService.persistScope].

/**
 * Saves the held notifications a moment after the last change: a group chat holding message after
 * message was one rewrite of the whole settings file per message. The map in memory is what counts
 * while Folark runs; the saved copy only bridges a restart, so a few seconds of delay lose nothing
 * (the listener being stopped saves at once, see [flushHeld]).
 */
internal fun NotificationDotListenerService.persistHeld() {
    heldDirty = true
    handler.removeCallbacks(heldSaver)
    handler.postDelayed(heldSaver, HELD_SAVE_DELAY_MS)
}

/** Writes the held notifications now, if they changed since the last write. */
internal fun NotificationDotListenerService.flushHeld() {
    handler.removeCallbacks(heldSaver)
    if (!heldDirty) return
    heldDirty = false
    val snapshot = HashMap(heldUntil)
    // Not [scope]: it is cancelled when the service is destroyed, and this last write must land.
    NotificationDotListenerService.persistScope.launch { catching { settingsRepository.setHeldNotifications(snapshot) } }
}

/** Keep the notification active in Android so every new message can be checked for exceptions. */
internal fun NotificationDotListenerService.holdForBatch(sbn: StatusBarNotification) {
    val now = System.currentTimeMillis()
    val previous = heldUntil[sbn.key]
    // Batching off and nothing held for this key: holdUntil can only answer null, so the
    // PersonEntry (extras parsing, avatar) is not built at all. This runs for every posted
    // notification on the listener's main thread.
    if (!batchEnabled && previous == null) return
    val entry = catching { personEntry(sbn, 0L, currentRanking, Ranking()) }.getOrNull()
    val until = BatchDelivery.holdUntil(
        entry, previous, now, batchEnabled, vipKeys, BatchSchedule.nextDelivery(now, batchTimes),
    )
    if (until == null) heldUntil.remove(sbn.key) else heldUntil[sbn.key] = until
    // A cap keeps a pathological app (thousands of notifications held at once) from growing
    // the map and the settings store without end: the soonest-expiring entries go first.
    while (heldUntil.size > HELD_MAX) {
        heldUntil.entries.minByOrNull { it.value }?.let { heldUntil.remove(it.key) } ?: break
    }
    if (until != previous) persistHeld()
}

/** Notification keys are "user|package|id|tag": forget the held ones for an uninstalled [pkg]. */
internal fun NotificationDotListenerService.pruneHeldFor(pkg: String) {
    val gone = heldUntil.keys.filter { it.substringAfter('|').substringBefore('|') == pkg }
    if (gone.isEmpty()) return
    gone.forEach(heldUntil::remove)
    persistHeld()
}
