package org.arkikeskus.launcher.notifications

import android.app.Notification
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.service.notification.NotificationListenerService.Ranking
import android.service.notification.NotificationListenerService.RankingMap
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import org.arkikeskus.launcher.data.MessageHeuristics
import org.arkikeskus.launcher.data.PersonEntry
import org.arkikeskus.launcher.data.PersonEventKind
import org.arkikeskus.launcher.data.ReplyAction
import org.arkikeskus.launcher.model.catching

// A notification's person reading (a chat, a call, mail, or a plain app notice) and its reply action.
// Split out of NotificationDotListenerService.kt; extension functions on the service.

/**
 * Reduces a notification to a [PersonEntry] when it is about a person, else null. Recognized, in
 * order: a MessagingStyle (any chat app; newest message + its sender), a call / missed call, a
 * system-flagged conversation or CATEGORY_MESSAGE (sender = title), and mail — CATEGORY_EMAIL
 * or any notification from a mail client (sender = title, subject = text). Group summaries and
 * ongoing notifications (an active call, "now playing") are skipped.
 */
internal fun NotificationDotListenerService.personEntry(
    sbn: StatusBarNotification, serial: Long, ranking: RankingMap?, tmp: Ranking,
): PersonEntry? {
    val n = sbn.notification ?: return null
    if ((n.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return null
    if ((n.flags and Notification.FLAG_ONGOING_EVENT) != 0) return null
    val extras = n.extras ?: return null
    val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
    val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
    val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
    var subject: String? = null
    val ranked = ranking?.getRanking(sbn.key, tmp) == true
    // Ranking's conversation APIs are public from Android 12. Android 11 still uses the
    // MessagingStyle, category and title fallbacks below to identify people and batch messages.
    val conversation = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && ranked && tmp.isConversation
    val shortcutLabel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && ranked) {
        tmp.conversationShortcutInfo?.shortLabel?.toString()
    } else null

    var name: String
    var preview: String? = text
    var count = 1
    var icon: android.graphics.drawable.Icon? = null
    var uri: String? = null
    var sender: String? = null
    // A chat app's large icon is the contact's or group's picture; a dialer's, the caller's.
    val largeIcon = catching { n.getLargeIcon() }.getOrNull()
    val kind: PersonEventKind
    val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)
    when {
        style != null -> {
            // The style also carries the user's own replies: they must not count, name the tile
            // or be its preview.
            val messages = style.messages.filter { !it.text.isNullOrBlank() && !isOwnMessage(it.person, style.user) }
            if (messages.isEmpty()) return null
            val last = messages.last()
            val groupTitle = style.conversationTitle?.toString()?.trim()
                ?.takeIf { style.isGroupConversation && it.isNotEmpty() }
            val lastSender = last.person?.name?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            name = groupTitle ?: lastSender.orEmpty().ifEmpty { shortcutLabel ?: title }
            preview = last.text?.toString()?.trim()
            count = messages.size
            // The tile is the group when there is one, so its picture beats the sender's.
            val personIcon = last.person?.icon?.toIcon(this)
            icon = if (groupTitle != null) largeIcon ?: personIcon else personIcon ?: largeIcon
            if (groupTitle != null) sender = lastSender
            uri = last.person?.uri
            kind = PersonEventKind.MESSAGE
        }
        n.category == Notification.CATEGORY_MISSED_CALL || n.category == Notification.CATEGORY_CALL -> {
            // Dialers disagree on which field carries the caller: Google's "Missed call" / "Mikko"
            // vs. Samsung's "Mikko" / "Missed call". The people list settles it when present;
            // otherwise the field that reads like the generic label is the label.
            val person = catching {
                @Suppress("DEPRECATION")
                extras.getParcelableArrayList<android.app.Person>(Notification.EXTRA_PEOPLE_LIST)?.firstOrNull()
            }.getOrNull()
            val swap = MessageHeuristics.looksLikeCallLabel(title) && !text.isNullOrEmpty() &&
                !MessageHeuristics.looksLikeCallLabel(text)
            name = person?.name?.toString()?.trim().orEmpty().ifEmpty { if (swap) text.orEmpty() else title }
            preview = if (swap) title else text
            icon = person?.icon ?: largeIcon
            uri = person?.uri
            kind = PersonEventKind.MISSED_CALL
        }
        conversation || n.category == Notification.CATEGORY_MESSAGE -> {
            name = shortcutLabel ?: title
            icon = largeIcon
            kind = PersonEventKind.MESSAGE
        }
        n.category == Notification.CATEGORY_EMAIL || (sbn.packageName in mailPackages && n.category == null) -> {
            // A mail client's other notices ("Syncing…", "Sending…") carry no sender/subject pair
            // or are ongoing, and its calendar reminders declare their own category; a real mail
            // has a sender and a subject and, Gmail included, usually no category at all.
            if (title.isEmpty() || text == null) return null
            name = title
            // Mail clients put the subject in the text and the body's first lines in the
            // expanded (big) text; show the subject as a title line and the body under it.
            subject = text
            preview = bigText?.removePrefix(text)?.trim()?.takeIf { it.isNotEmpty() } ?: text
            kind = PersonEventKind.EMAIL
        }
        else -> return null
    }
    if (name.isBlank()) return null

    val reply = replyAction(n, conversationOnly = true)
    val callBack = n.actions
        ?.firstOrNull { it.semanticAction == Notification.Action.SEMANTIC_ACTION_CALL }
        ?.actionIntent
    return PersonEntry(
        key = sbn.key,
        name = name,
        title = subject,
        text = preview,
        postTime = sbn.postTime,
        packageName = sbn.packageName,
        userSerial = serial,
        kind = kind,
        count = count,
        contentIntent = n.contentIntent,
        autoCancel = (n.flags and Notification.FLAG_AUTO_CANCEL) != 0,
        reply = reply,
        callBack = callBack,
        personIcon = icon,
        sender = sender,
        personUri = uri,
    )
}

/** Any other notification as an entry under its app: label as the name, title + text shown. */
internal fun NotificationDotListenerService.appEntry(sbn: StatusBarNotification, serial: Long): PersonEntry? {
    val n = sbn.notification ?: return null
    // An empty incoming MessagingStyle is deliberately absent, not an ordinary app notice.
    if (NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n) != null) return null
    val extras = n.extras
    val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
    val body = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        ?: extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
    // Some apps repeat the title at the start of the text; the tile already shows the title.
    val text = if (title != null && body != null) body.removePrefix(title).trim().ifEmpty { body } else body
    if (title == null && text == null) return null
    val label = appLabel(sbn.packageName)
    val reply = replyAction(n, conversationOnly = false)
    return PersonEntry(
        key = sbn.key,
        name = label,
        groupKey = "app:${sbn.packageName}/$serial",
        title = title,
        text = text,
        postTime = sbn.postTime,
        packageName = sbn.packageName,
        userSerial = serial,
        kind = PersonEventKind.APP,
        contentIntent = n.contentIntent,
        autoCancel = (n.flags and Notification.FLAG_AUTO_CANCEL) != 0,
        reply = reply,
    )
}

internal fun NotificationDotListenerService.appLabel(pkg: String): String = appLabels.getOrPut(pkg) {
    catching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() }
        .getOrDefault(pkg)
}

/**
 * The first free-text RemoteInput action, as a [ReplyAction]. For a person's notification only
 * a reply (or an unlabelled) semantic counts — a chat app's "mark as read" with a text field
 * must not become the tile's reply; an app tile takes any text input it offers.
 */
internal fun replyAction(n: Notification, conversationOnly: Boolean): ReplyAction? =
    n.actions?.firstNotNullOfOrNull { action ->
        val input = action.remoteInputs?.firstOrNull { it.allowFreeFormInput } ?: return@firstNotNullOfOrNull null
        val semantic = action.semanticAction
        if (conversationOnly && semantic != Notification.Action.SEMANTIC_ACTION_REPLY &&
            semantic != Notification.Action.SEMANTIC_ACTION_NONE
        ) return@firstNotNullOfOrNull null
        action.actionIntent?.let { ReplyAction(it, input) }
    }

/** A message without a sender (legacy style) or from the style's own user is the user's. The
 *  persons come from separate bundles, so they are matched by key, else uri, else name. */
private fun isOwnMessage(person: Person?, user: Person): Boolean {
    if (person == null) return true
    person.key?.let { return it == user.key }
    person.uri?.let { return it == user.uri }
    return person.name?.toString() == user.name?.toString()
}

/** The installed apps that offer to compose mail (handle mailto:), i.e. the mail clients. */
internal fun NotificationDotListenerService.queryMailPackages(): Set<String> = catching {
    val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:someone@example.com"))
    packageManager.queryIntentActivities(intent, PackageManager.MATCH_ALL)
        .map { it.activityInfo.packageName }
        .filter { it != packageName }
        .toSet()
}.getOrDefault(emptySet())
