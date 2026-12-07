package org.arkikeskus.launcher.feature.home.taskbar

import android.animation.ValueAnimator
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import org.arkikeskus.launcher.data.ShadeDock
import org.arkikeskus.launcher.model.catching

private const val SLIDE_MS = 260L

/**
 * The shade opened or closed (Folark's module in System UI asks, see [ShadeDock]). Open: the dock
 * moves right so Android's profile, settings and power buttons fit left of it, and drops its own
 * backdrop (the module draws one behind both). Answers where the dock was before it moved, or
 * null when it stays (not the fixed bar on the inner screen, or the two don't fit side by side).
 * Main thread.
 */
internal fun AppTaskbar.onShade(open: Boolean, footerWidth: Int, gap: Int): IntArray? {
    if (!open) {
        slideDock(0)
        return null
    }
    if (shownMode != AppTaskbar.MODE_BAR_FIXED || !largeScreen() || footerWidth <= 0) {
        return stays("mode $shownMode, large ${largeScreen()}, buttons $footerWidth px")
    }
    val box = barRow?.parent as? View ?: return stays("no bar")
    val column = barColumn ?: return stays("no window")
    if (!box.isAttachedToWindow) return stays("bar not attached")
    val lp = column.layoutParams as? WindowManager.LayoutParams ?: return stays("no window params")
    val at = IntArray(2)
    box.getLocationOnScreen(at)
    // Where it sits unmoved (it may still be on its way back from the last time).
    val left = at[0] - lp.x
    val screen = windowManager.currentWindowMetrics.bounds.width()
    if (footerWidth + gap + box.width > screen - dp(32)) return stays("too wide: ${footerWidth + gap + box.width} of $screen px")
    val groupLeft = ShadeDock.groupLeft(screen, footerWidth, gap, box.width)
    slideDock(groupLeft + footerWidth + gap - left)
    return intArrayOf(left, at[1], left + box.width, at[1] + box.height, screen)
}

/** The dock stays put, and why (Android's log, for the module log's "Folark didn't answer"). */
private fun stays(why: String): IntArray? {
    android.util.Log.i("Folark", "shade beside dock: dock stays ($why)")
    return null
}

/** Slides the dock window [target] px right of its place (0: back home, with its backdrop). */
private fun AppTaskbar.slideDock(target: Int) {
    val column = barColumn ?: run { shadeShift = target; return }
    val lp = column.layoutParams as? WindowManager.LayoutParams ?: return
    shadeAnimator?.cancel()
    shadeShift = target
    val box = barRow?.parent as? View
    if (target != 0 && box != null && box.background != null) {
        shadeBackground = box.background
        box.background = null
    }
    if (lp.x == target) {
        if (target == 0) restoreBackdrop()
        return
    }
    shadeAnimator = ValueAnimator.ofInt(lp.x, target).apply {
        duration = SLIDE_MS
        interpolator = DecelerateInterpolator(1.6f)
        addUpdateListener {
            if (!column.isAttachedToWindow) return@addUpdateListener cancel()
            lp.x = it.animatedValue as Int
            catching { windowManager.updateViewLayout(column, lp) }
        }
        if (target == 0) {
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (shadeShift == 0) restoreBackdrop()
                }
            })
        }
        start()
    }
}

private fun AppTaskbar.restoreBackdrop() {
    val saved = shadeBackground ?: return
    (barRow?.parent as? View)?.let { if (it.background == null) it.background = saved }
    shadeBackground = null
}
