package org.arkikeskus.launcher.notifications

import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import org.arkikeskus.launcher.model.catching

/**
 * The most vivid colour of an app's icon (its brand colour, usually), or null for a grey one.
 *
 * Cached by "package:lastUpdateTime", so an app update (a new icon) is coloured afresh. Safe to call
 * from any thread: [NotificationDotListenerService.maybeNudge] decodes off the main thread, and
 * multiple notifications can arrive back-to-back for different packages.
 */
internal class IconColorCache(private val packageManager: PackageManager) {

    private val colors = HashMap<String, Int?>()

    @Synchronized
    fun colorOf(pkg: String): Int? {
        val updated = catching { packageManager.getPackageInfo(pkg, 0).lastUpdateTime }.getOrDefault(0L)
        val key = "$pkg:$updated"
        if (colors.containsKey(key)) return colors[key]
        // An older entry of the same app is stale now.
        colors.keys.removeAll { it.startsWith("$pkg:") }
        return compute(pkg).also { colors[key] = it }
    }

    private fun compute(pkg: String): Int? =
        catching {
            val drawable = packageManager.getApplicationIcon(pkg)
            val size = 24
            val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            drawable.setBounds(0, 0, size, size)
            drawable.draw(Canvas(bitmap))
            val hsv = FloatArray(3)
            var weight = 0f
            var r = 0f
            var g = 0f
            var b = 0f
            // One call for all pixels instead of one per pixel.
            val pixels = IntArray(size * size)
            bitmap.getPixels(pixels, 0, size, 0, 0, size, size)
            for (c in pixels) {
                if (Color.alpha(c) < 200) continue
                Color.colorToHSV(c, hsv)
                // Vivid, not too dark or washed out, counts most.
                val w = hsv[1] * hsv[1] * hsv[2]
                if (w < 0.05f) continue
                weight += w
                r += Color.red(c) * w
                g += Color.green(c) * w
                b += Color.blue(c) * w
            }
            bitmap.recycle()
            if (weight < 1f) null else Color.rgb((r / weight).toInt(), (g / weight).toInt(), (b / weight).toInt())
        }.getOrNull()
}
