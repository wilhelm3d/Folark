package org.arkikeskus.launcher.model

/**
 * An app's own glyph colour for its themed icon, kept with the per-app custom icons as
 * "tint|#RRGGBB" (one app has either a picked icon or a colour of its own, not both).
 */
object IconTint {
    private const val PREFIX = "tint|#"

    /** The custom-icon value that gives an app the glyph colour [rgb] (alpha is ignored). */
    fun value(rgb: Int): String = PREFIX + "%06X".format(rgb and 0xFFFFFF)

    /** The colour (0xRRGGBB) in a custom-icon [value], or null when it is not one. */
    fun parse(value: String?): Int? =
        value?.takeIf { it.startsWith(PREFIX) && it.length == PREFIX.length + 6 }
            ?.substring(PREFIX.length)?.toIntOrNull(16)
}
