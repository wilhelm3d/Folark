package org.arkikeskus.launcher.system

import androidx.compose.runtime.Immutable

/**
 * What an app is using that Android marks with the privacy dot and chip. The island (WP7) shows
 * these like System UI's own chip does; only System UI knows them all with the app behind each
 * (camera, microphone, location and screen sharing together), so Folark reads them from there
 * through its module ([SystemBridge.privacyInUse]).
 */
enum class PrivacyKind(private val systemUiName: String) {
    CAMERA("TYPE_CAMERA"),
    MICROPHONE("TYPE_MICROPHONE"),
    LOCATION("TYPE_LOCATION"),

    /** Screen recording or sharing (System UI's "media projection"). */
    SCREEN_SHARE("TYPE_MEDIA_PROJECTION"),
    ;

    companion object {
        /**
         * The kind for System UI's `PrivacyType` constant [name], or null for one Folark doesn't
         * know (a newer Android may add types; those are left out rather than shown wrong).
         */
        fun fromSystemUi(name: String?): PrivacyKind? = entries.firstOrNull { it.systemUiName == name }

        /** The kind sent over the wire as [name] (Folark's own constant names, both sides one APK). */
        fun of(name: String?): PrivacyKind? = entries.firstOrNull { it.name == name }
    }
}

/**
 * One use System UI shows now: [kind] by [packageName] ([uid] tells a work-profile or clone copy of
 * the same app apart). [paused] is a use System UI keeps showing for a moment after it ended (the
 * dot doesn't blink off between two short uses); the island may show it dimmed.
 */
@Immutable
data class PrivacyUse(val kind: PrivacyKind, val packageName: String, val uid: Int, val paused: Boolean)

/**
 * System UI's list as Folark keeps it: one entry per kind and app, in a fixed order (camera, mic,
 * location, screen; then by app), so the island doesn't reorder when System UI's list only changes
 * its time stamps, and a use reported twice shows once. A use that is still going wins over a
 * paused one of the same kind and app.
 */
fun List<PrivacyUse>.tidy(): List<PrivacyUse> {
    if (isEmpty()) return emptyList()
    val byKey = LinkedHashMap<Triple<PrivacyKind, String, Int>, PrivacyUse>(size)
    for (use in this) {
        val key = Triple(use.kind, use.packageName, use.uid)
        val old = byKey[key]
        if (old == null || (old.paused && !use.paused)) byKey[key] = use
    }
    return byKey.values.sortedWith(compareBy<PrivacyUse>({ it.kind.ordinal }, { it.packageName }, { it.uid }))
}
