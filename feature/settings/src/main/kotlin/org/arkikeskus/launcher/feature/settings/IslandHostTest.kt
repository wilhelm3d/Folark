package org.arkikeskus.launcher.feature.settings

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import kotlin.math.max
import kotlin.math.roundToInt
import org.arkikeskus.launcher.device.CutoutGeometry
import org.arkikeskus.launcher.device.HoleRect
import org.arkikeskus.launcher.model.catching
import org.arkikeskus.launcher.system.SystemBridge
import org.arkikeskus.launcher.system.SystemResult

/** A test pill's place on the display, in pixels. */
internal data class PillBounds(val left: Int, val top: Int, val right: Int, val bottom: Int)

/**
 * Where Settings ▸ Support ▸ System access puts its test island: around the camera [hole] as the
 * island will be (WP7's placement engine replaces this), so the test also shows whether the pill
 * sits right on each screen. Cover: centred on the hole. Inner (hole near the right edge): the
 * hole at the pill's right end, the pill reaching left. No hole: a pill at the top centre.
 */
internal fun testPillBounds(hole: HoleRect?, screenWidth: Int, density: Float): PillBounds {
    val margin = 6 * density
    val minWidth = 120 * density
    if (hole == null || hole.isEmpty) {
        val left = (screenWidth - minWidth) / 2f
        val top = 8 * density
        return PillBounds(left.roundToInt(), top.roundToInt(), (left + minWidth).roundToInt(), (top + 36 * density).roundToInt())
    }
    val height = hole.height + 2 * margin
    val width = max(minWidth, height * 3)
    val atRightEdge = hole.centerX > screenWidth * INNER_RIGHT_SHARE
    val wantedLeft = if (atRightEdge) hole.right + margin - width else hole.centerX - width / 2f
    val left = wantedLeft.coerceIn(0f, (screenWidth - width).coerceAtLeast(0f))
    val top = (hole.top - margin).coerceAtLeast(0f)
    return PillBounds(left.roundToInt(), top.roundToInt(), (left + width).roundToInt(), (top + height).roundToInt())
}

/** Past this share of the width a hole counts as the inner screen's top-right one. */
private const val INNER_RIGHT_SHARE = 0.8f

/** How long the test island stays up unless tapped. */
private const val TEST_SHOW_MS = 5_000L

/**
 * Puts the test island up in System UI's window on the display [context] is on, for five seconds
 * or until tapped (a tap shows that touches reach Folark through System UI's window).
 */
internal fun showTestIsland(context: Context, label: String): SystemResult<Unit> {
    // A context without a display throws here rather than returning null.
    val display = catching { context.display }.getOrNull() ?: return SystemResult.Unavailable("no display")
    val metrics = context.getSystemService(WindowManager::class.java)?.maximumWindowMetrics
        ?: return SystemResult.Unavailable("no window manager")
    val hole = CutoutGeometry.read(metrics.windowInsets.displayCutout)?.rect
    val b = testPillBounds(hole, metrics.bounds.width(), context.resources.displayMetrics.density)
    val displayId = display.displayId
    return SystemBridge.showIslandInSystemUi(context, displayId, Rect(b.left, b.top, b.right, b.bottom)) { c ->
        TestPill(c, label) { SystemBridge.hideIslandInSystemUi(displayId) }
    }
}

/**
 * The test island: black like the camera hole it sits around, with one word. Closes itself after
 * [TEST_SHOW_MS] or on a tap. Drawn by Folark, shown inside System UI's window.
 */
@SuppressLint("ViewConstructor")
private class TestPill(context: Context, private val label: String, private val close: () -> Unit) : View(context) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        textSize = 14 * context.resources.displayMetrics.density
    }
    private val box = RectF()
    private val timeout = Runnable { close() }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        postDelayed(timeout, TEST_SHOW_MS)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(timeout)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        box.set(0f, 0f, width.toFloat(), height.toFloat())
        canvas.drawRoundRect(box, height / 2f, height / 2f, fill)
        canvas.drawText(label, width / 2f, height / 2f - (text.ascent() + text.descent()) / 2f, text)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_UP) close()
        return true
    }
}
