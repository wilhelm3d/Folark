package org.arkikeskus.launcher.feature.home.taskbar

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import org.arkikeskus.launcher.feature.home.taskbar.AppTaskbar.Companion.ACCENT_DEEP
import org.arkikeskus.launcher.feature.home.taskbar.AppTaskbar.Companion.ACCENT_MID
import org.arkikeskus.launcher.model.catching

// The bar's windows and the measurements they need: adding and removing them, the 1 px probe that
// hears about full screen and the keyboard, the system accent and the bottom inset. Split out of
// AppTaskbar.kt; extension functions on [AppTaskbar].

// Read each time: the cover and inner displays need not share a density.
internal fun AppTaskbar.dp(value: Int): Int = (value * context.resources.displayMetrics.density).toInt()
internal fun AppTaskbar.dpf(value: Float): Float = value * context.resources.displayMetrics.density

internal fun AppTaskbar.prefs() = context.getSharedPreferences(AppTaskbar.PREFS_NAME, Context.MODE_PRIVATE)

internal fun AppTaskbar.remove() {
    org.arkikeskus.launcher.ui.TaskbarDropTarget.bounds = null
    livePill = null
    iconViews.clear()
    shown.forEach { catching { windowManager.removeView(it) } }
    shown.clear()
    shownMode = AppTaskbar.MODE_NONE
    ghostEnd()
    if (!systemDragging) hideShortcuts()
    barRow = null
    handler.removeCallbacks(collapse)
}

/** [watchOutside]: only the opened bar needs to hear touches elsewhere (to close itself). */
internal fun AppTaskbar.params(gravity: Int, x: Int, y: Int, watchOutside: Boolean = false) = WindowManager.LayoutParams(
    WindowManager.LayoutParams.WRAP_CONTENT,
    WindowManager.LayoutParams.WRAP_CONTENT,
    windowType,
    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
        (if (watchOutside) WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH else 0) or
        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
    PixelFormat.TRANSLUCENT,
).apply {
    this.gravity = gravity
    this.x = x
    this.y = y
}

internal fun AppTaskbar.add(view: View, params: WindowManager.LayoutParams) {
    if (catching { windowManager.addView(view, params) }.isSuccess) shown += view
}

internal fun AppTaskbar.ensureProbe(wanted: Boolean) {
    if (!wanted) {
        probe?.let { catching { windowManager.removeView(it) } }
        probe = null
        fullScreen = false
        keyboardUp = false
        return
    }
    if (probe != null) return
    val view = View(context)
    view.setOnApplyWindowInsetsListener { v, insets ->
        val barsShown = insets.isVisible(WindowInsets.Type.statusBars()) ||
            insets.isVisible(WindowInsets.Type.navigationBars())
        val ime = insets.isVisible(WindowInsets.Type.ime())
        if (fullScreen == barsShown || keyboardUp != ime) {
            fullScreen = !barsShown
            keyboardUp = ime
            handler.post { refresh() }
        }
        v.onApplyWindowInsets(insets)
    }
    val params = WindowManager.LayoutParams(
        1,
        1,
        windowType,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        // Nothing to see in it, and as an application overlay it must not block touches below.
        if (passThroughAlpha != null) alpha = 0f
    }
    if (catching { windowManager.addView(view, params) }.isSuccess) probe = view
}

/**
 * The system's accent colour (Material You) in one of three shades, the same everywhere on the
 * bar: [ACCENT_LIGHT] for highlights and chips, [ACCENT_MID] for rims, [ACCENT_DEEP] for fills.
 * Before Android 12 (no system palette) a fixed blue of the same lightness.
 */
internal fun AppTaskbar.accent(shade: Int): Int {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        return context.getColor(
            when (shade) {
                ACCENT_DEEP -> android.R.color.system_accent1_800
                ACCENT_MID -> android.R.color.system_accent1_300
                else -> android.R.color.system_accent1_200
            },
        )
    }
    return when (shade) {
        ACCENT_DEEP -> Color.rgb(30, 50, 90)
        ACCENT_MID -> Color.rgb(90, 160, 255)
        else -> Color.rgb(180, 200, 255)
    }
}

/**
 * The space the system keeps at the bottom of the current display for its gesture handle (gesture
 * navigation) or its navigation bar (3-button), in px. Read fresh from the display's own insets,
 * not from Folark's tiny overlay windows, so it is right on either screen of the fold. 0 if unknown.
 */
internal fun AppTaskbar.systemBottomInset(): Int = catching {
    val insets = windowManager.currentWindowMetrics.windowInsets
    maxOf(
        insets.getInsets(WindowInsets.Type.navigationBars()).bottom,
        insets.getInsets(WindowInsets.Type.systemGestures()).bottom,
    )
}.getOrDefault(0)

/** Keeps Android's back gesture from taking swipes that start on [view] at a side edge. */
internal fun AppTaskbar.excludeFromSystemGestures(view: View) {
    view.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
        v.systemGestureExclusionRects = listOf(Rect(0, 0, v.width, v.height))
    }
}
