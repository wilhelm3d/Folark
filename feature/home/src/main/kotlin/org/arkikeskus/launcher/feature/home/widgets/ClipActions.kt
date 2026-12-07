package org.arkikeskus.launcher.feature.home.widgets

import android.content.Context
import android.content.Intent
import android.net.Uri
import org.arkikeskus.launcher.model.catching

/** What a copied text can be opened as, straight from the clipboard card. */
internal enum class ClipKind { PHONE, EMAIL, LINK, ADDRESS }

/** A copied text and what it can be opened as. */
internal data class ClipAction(val kind: ClipKind, val value: String)

private val PHONE = Regex("""^\+?[0-9][0-9 ()/.\-]{4,22}[0-9]$""")
private val EMAIL = Regex("""^[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}$""")
private val LINK = Regex("""^(https?://)?([A-Za-z0-9\-]+\.)+[A-Za-z]{2,}(:[0-9]+)?(/\S*)?$""")
/** A street with a house number ("Hauptstraße 12", "Baker Street 221b", "12 Main St"). */
private val STREET = Regex(
    """(?i)(\p{L}+(straße|strasse|str\.|weg|platz|allee|gasse|ring|damm|ufer)\s*\d+\w?)|(\b\d+\w?\s+\p{L}+(\s\p{L}+)?\s(street|st\.?|road|rd\.?|avenue|ave\.?|lane|way|drive|boulevard)\b)|(\b(street|road|avenue|lane)\s+\d+\w?)""",
)
/** A postcode before a place name ("10115 Berlin"). */
private val POSTCODE_TOWN = Regex("""\b\d{4,5}\s+\p{Lu}\p{L}+""")

/**
 * What [text] can be opened as, or null: a phone number (digits, maybe a + and separators, 6 to
 * 15 digits), an e-mail address, a web link (one word with a dot and a known shape), or a postal
 * address (a street with a number, or a postcode and town, on at most three lines). The whole clip
 * has to be the one thing, so a sentence that merely contains a number is not offered as a call.
 */
internal fun clipAction(text: String): ClipAction? {
    val t = text.trim()
    if (t.isEmpty() || t.length > 200) return null
    if (PHONE.matches(t)) {
        val digits = t.count { it.isDigit() }
        if (digits in 6..15) return ClipAction(ClipKind.PHONE, t.filter { it.isDigit() || it == '+' })
    }
    if (EMAIL.matches(t)) return ClipAction(ClipKind.EMAIL, t)
    if (!t.contains(' ') && LINK.matches(t) && !t.all { it.isDigit() || it == '.' }) {
        return ClipAction(ClipKind.LINK, if (t.startsWith("http://") || t.startsWith("https://")) t else "https://$t")
    }
    if (t.lines().size <= 3 && (STREET.containsMatchIn(t) || POSTCODE_TOWN.containsMatchIn(t)) && t.any { it.isLetter() }) {
        return ClipAction(ClipKind.ADDRESS, t.replace('\n', ' ').replace(Regex("\\s+"), " "))
    }
    return null
}

/** Opens [action]: the dialer (nothing is called by itself), a new mail, the browser, or a map. */
internal fun openClipAction(context: Context, action: ClipAction) {
    val intent = when (action.kind) {
        ClipKind.PHONE -> Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(action.value)))
        ClipKind.EMAIL -> Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:" + action.value))
        ClipKind.LINK -> Intent(Intent.ACTION_VIEW, Uri.parse(action.value))
        ClipKind.ADDRESS -> Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(action.value)))
    }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    catching { context.startActivity(intent) }
}
