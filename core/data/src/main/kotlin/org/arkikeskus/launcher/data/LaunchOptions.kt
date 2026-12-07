package org.arkikeskus.launcher.data

import android.app.ActivityOptions
import android.content.Context
import android.graphics.Point
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.view.Display
import org.arkikeskus.launcher.model.AppOpenAnimation
import org.arkikeskus.launcher.model.SizeChoice
import org.arkikeskus.launcher.model.catching

/** ActivityOptions' bundle key for the launch windowing mode, and WindowConfiguration's freeform value. */
private const val KEY_LAUNCH_WINDOWING_MODE = "android.activity.windowingMode"
private const val WINDOWING_MODE_FREEFORM = 5

// Motorola's pop-up window, as Motorola's ActivityOptions stores it (FLAG_INHERITABLE_MOTO_GLOBAL_FREEFORM).
private const val KEY_MOTO_FLAGS = "key_moto_flags"
private const val MOTO_FLAG_GLOBAL_FREEFORM = 1048576
private const val KEY_MOTO_POPUP_DEFAULT_BOUNDS = "android.globalfreeform.use_default_bounds"

/** The ActivityOptions [LauncherAppsSource] opens apps with: an open animation, or a floating window. */
internal class LaunchOptions(private val context: Context) {
    /** The app's window grows out of the icon at [bounds] (on screen), measured from [view]; with
     *  [reveal] it is uncovered from there instead (a clip that widens to the full window). */
    fun fromIconOptions(view: android.view.View, bounds: Rect, reveal: Boolean = false): Bundle? = catching {
        val at = IntArray(2)
        view.getLocationOnScreen(at)
        val x = bounds.left - at[0]
        val y = bounds.top - at[1]
        if (reveal) {
            ActivityOptions.makeClipRevealAnimation(view, x, y, bounds.width(), bounds.height()).toBundle()
        } else {
            ActivityOptions.makeScaleUpAnimation(view, x, y, bounds.width(), bounds.height()).toBundle()
        }
    }.getOrNull()

    /**
     * Launch options for the chosen app-open animation; null leaves it to the system. View
     * animations have fixed lengths, so the speed setting picks one of three prepared sets.
     */
    fun openOptions(animation: AppOpenAnimation, speed: Float): Bundle? {
        val tier = when {
            speed >= 1.4f -> 0
            speed <= 0.75f -> 2
            else -> 1
        }
        val enter = when (animation) {
            AppOpenAnimation.ZOOM ->
                intArrayOf(R.anim.folark_open_zoom_fast, R.anim.folark_open_zoom_normal, R.anim.folark_open_zoom_slow)[tier]
            AppOpenAnimation.SLIDE ->
                intArrayOf(R.anim.folark_open_slide_fast, R.anim.folark_open_slide_normal, R.anim.folark_open_slide_slow)[tier]
            AppOpenAnimation.FADE ->
                intArrayOf(R.anim.folark_open_fade_fast, R.anim.folark_open_fade_normal, R.anim.folark_open_fade_slow)[tier]
            AppOpenAnimation.POP ->
                intArrayOf(R.anim.folark_open_pop_fast, R.anim.folark_open_pop_normal, R.anim.folark_open_pop_slow)[tier]
            AppOpenAnimation.UNFOLD ->
                intArrayOf(R.anim.folark_open_unfold_fast, R.anim.folark_open_unfold_normal, R.anim.folark_open_unfold_slow)[tier]
            AppOpenAnimation.NONE -> return ActivityOptions.makeCustomAnimation(context, 0, 0).toBundle()
            else -> return null
        }
        val exit = intArrayOf(R.anim.folark_open_hold_fast, R.anim.folark_open_hold_normal, R.anim.folark_open_hold_slow)[tier]
        return ActivityOptions.makeCustomAnimation(context, enter, exit).toBundle()
    }

    /** Launch options for a floating window: a Motorola pop-up where possible, else Folark's own. */
    fun floatingOptions(size: SizeChoice): Bundle {
        motoPopupOptions()?.let { return it }
        return plainFloatingOptions(size)
    }

    /**
     * Motorola's pop-up window, as its own launcher asks for it: freeform mode plus Motorola's
     * global-freeform flag, placed and sized by the system. Motorola's ActivityOptions keeps its
     * flags as a plain number under "key_moto_flags" and the default-place switch under
     * "android.globalfreeform.use_default_bounds", so both go straight into the options. Null on
     * phones without Motorola's pop-up windows.
     */
    private fun motoPopupOptions(): Bundle? {
        val available = motoPopupAvailable ?: MotoPopup.isAvailable(context).also { motoPopupAvailable = it }
        if (!available) return null
        return ActivityOptions.makeBasic().toBundle().apply {
            putInt(KEY_LAUNCH_WINDOWING_MODE, WINDOWING_MODE_FREEFORM)
            putInt(KEY_MOTO_FLAGS, MOTO_FLAG_GLOBAL_FREEFORM)
            putBoolean(KEY_MOTO_POPUP_DEFAULT_BOUNDS, true)
        }
    }

    private var motoPopupAvailable: Boolean? = null

    /** Launch options for a centred freeform window of the chosen [size] on the current display. */
    private fun plainFloatingOptions(size: SizeChoice): Bundle {
        val screen = currentScreenSize()
        val width = screen.x
        val height = screen.y
        // A wide (unfolded) display gets a phone-shaped window; a narrow one a shorter, near-full-width one.
        val wide = width > height * 0.85f
        val factor = when (size) {
            SizeChoice.SMALL -> 0.78f
            SizeChoice.LARGE -> 1.22f
            else -> 1f
        }
        val density = context.resources.displayMetrics.density
        val margin = (16 * density).toInt()
        val usableTop = systemBarHeight("status_bar_height") + margin
        val usableBottom = height - systemBarHeight("navigation_bar_height") - margin
        val usableHeight = (usableBottom - usableTop).coerceAtLeast(height / 2)
        val windowWidth = (width * ((if (wide) 0.46f else 0.82f) * factor).coerceAtMost(0.9f)).toInt()
        val windowHeight = (usableHeight * ((if (wide) 0.8f else 0.62f) * factor).coerceAtMost(0.9f)).toInt()
        val left = (width - windowWidth) / 2
        val top = usableTop + (usableHeight - windowHeight) / 2
        val options = ActivityOptions.makeBasic()
            .setLaunchBounds(Rect(left, top, left + windowWidth, top + windowHeight))
            .toBundle()
        options.putInt(KEY_LAUNCH_WINDOWING_MODE, WINDOWING_MODE_FREEFORM)
        return options
    }

    /** A system bar's height from the system's own dimensions, or a safe guess. */
    private fun systemBarHeight(name: String): Int {
        val res = context.resources
        @Suppress("DiscouragedApi")
        val id = res.getIdentifier(name, "dimen", "android")
        return if (id > 0) res.getDimensionPixelSize(id) else (48 * res.displayMetrics.density).toInt()
    }

    /**
     * The real size of the screen right now, in pixels. The app context's own metrics can lag a fold
     * or still describe the other screen; the display itself always has the current size.
     */
    private fun currentScreenSize(): Point {
        val size = Point()
        catching {
            val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
            @Suppress("DEPRECATION")
            display?.getRealSize(size)
        }
        if (size.x <= 0 || size.y <= 0) {
            val metrics = context.resources.displayMetrics
            size.set(metrics.widthPixels, metrics.heightPixels)
        }
        return size
    }
}
