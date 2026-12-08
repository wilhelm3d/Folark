package org.arkikeskus.launcher.xposed

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Bundle
import android.view.View
import java.util.Collections
import java.util.WeakHashMap
import org.arkikeskus.launcher.model.catching
import org.arkikeskus.launcher.system.HookFeature

/**
 * Settings ▸ Motorola ▸ Status bar margins: keeps at least some room at the left and right ends of
 * Android's own status bar, one amount for the inner screen (its punch-hole camera, the rounded
 * corners) and one for the cover screen. Off by default; off, nothing here touches the status bar.
 *
 * Android lays the status bar out itself (PhoneStatusBarView sets its side padding from the display
 * cutout and corners in `updateSafeInsets`); this runs right after that and only ever widens the
 * padding Android chose, never narrows it, so the clock and icons can't end up under the camera.
 * The amounts come from Folark (its RecentsHookState provider), asked off the main thread and again
 * whenever Folark says they changed.
 */
internal object StatusBarPaddingHook {

    /** Folark's answer, asked with this method on its provider. */
    const val METHOD = "statusbar_padding"
    const val EXTRA_ON = "on"
    const val EXTRA_INNER = "inner"
    const val EXTRA_COVER = "cover"
    const val EXTRA_SHADE = "shade"
    const val EXTRA_BESIDE_DOCK = "beside_dock"
    val CHANGED_URI: Uri = Uri.parse("content://${RecentsHook.STATE_AUTHORITY}/statusbar")

    private const val INNER_MIN_DP = 600
    /** A bar's entry in [bars]: Android's left and right padding, cover or not, ours left and right. */
    private const val BASE_SIZE = 5
    private const val HANDOVER_BARS = "statusbar_bars"
    private const val HANDOVER_SHADE = "statusbar_shade"

    @Volatile private var on = false
    @Volatile private var innerDp = 0
    @Volatile private var coverDp = 0
    @Volatile private var shadePercent = 100
    /** Settings ▸ Quick settings buttons beside the dock, for [ShadeDockHook]. */
    @Volatile var besideDock = false
        private set
    private var shadeController: java.lang.ref.WeakReference<Any>? = null
    @Volatile private var asked = false
    private var log: (String) -> Unit = {}

    /** Each status bar view and the side padding Android last gave it (before ours). */
    private val bars = Collections.synchronizedMap(WeakHashMap<View, IntArray>())
    private val main by lazy { Generation.mainHandler() }
    private val worker by lazy { Generation.thread("folark-statusbar") }

    fun install(loader: ClassLoader, log: (String) -> Unit) {
        this.log = log
        val probe = HookProbe(HookFeature.STATUS_BAR_PADDING, loader)
        val bar = probe.cls(SystemUiClass.PHONE_STATUS_BAR_VIEW)
        if (bar != null) {
            // Where Android sets the side padding; on builds without it, after insets and config changes.
            val exact = bar.declaredMethods.any { it.name == "updateSafeInsets" }
            val methods = if (exact) listOf("updateSafeInsets") else listOf("onApplyWindowInsets", "onConfigurationChanged", "onAttachedToWindow")
            // The fallback methods may be declared higher up on some builds: only none at all is missing.
            val barHooks = methods.sumOf { name -> probe.hookAll(bar, name, after { v -> laidOut(v, fresh = exact) }, optional = true) }
            if (barHooks == 0) probe.miss("PhoneStatusBarView.updateSafeInsets")
        }
        // Motorola's cover-screen bar: only on Motorola's System UI, so not missing elsewhere.
        val cover = probe.cls(SystemUiClass.MOTO_COVER_STATUS_BAR, optional = true)
        if (cover != null) {
            listOf("onFinishInflate", "onCliDensityOrFontScaleChanged").forEach { name ->
                probe.hookAll(cover, name, after { v -> laidOut(v, fresh = name == "onFinishInflate", cover = true) }, optional = name != "onFinishInflate")
            }
        }
        installShade(probe)
        log("status bar margins: hooked ${probe.finish().hooked} method(s)")
        takeOver()
    }

    /**
     * Hands the status bars (with the padding Android gave them, before ours) and the shade's
     * controller to the next copy of the module ([Generation]); and takes them from the previous
     * one after a hot reload. Without that, the next copy would take the padding it finds, ours
     * already, for Android's own, and widen it twice.
     */
    private fun takeOver() {
        Generation.hand(HANDOVER_BARS) { synchronized(bars) { HashMap(bars) } }
        Generation.hand(HANDOVER_SHADE) { shadeController?.get() }
        (Generation.take(HANDOVER_SHADE))?.let { shadeController = java.lang.ref.WeakReference(it) }
        val handed = Generation.take(HANDOVER_BARS) as? Map<*, *> ?: return
        for ((view, base) in handed) {
            if (view is View && base is IntArray && base.size == BASE_SIZE) bars[view] = base
        }
        // Folark's amounts and its change notice again, for this copy.
        synchronized(bars) { bars.keys.firstOrNull() }?.let { ask(it.context) }
    }

    private fun after(block: (View) -> Unit) = object : HookCallback() {
        override fun after(param: HookCall) {
            val v = param.thisObject as? View ?: return
            catching { block(v) }.onFailure { log("status bar margins failed: $it") }
        }
    }

    /**
     * [view] was just laid out ([fresh]: by the method where Android sets its padding, so what is
     * there now is Android's own): that is kept as the base, then widened to the amount for its
     * screen. Otherwise the padding there is the base unless it is still ours from last time.
     */
    private fun laidOut(view: View, fresh: Boolean, cover: Boolean = false) {
        ask(view.context)
        val base = bars[view]
        val ours = base != null && view.paddingLeft == base[3] && view.paddingRight == base[4]
        if (base == null || fresh || !ours) {
            bars[view] = intArrayOf(view.paddingLeft, view.paddingRight, if (cover) 1 else 0, -1, -1)
        }
        apply(view)
    }

    private fun apply(view: View) {
        val base = bars[view] ?: return
        val cover = base[2] == 1 || view.resources.configuration.smallestScreenWidthDp < INNER_MIN_DP
        val px = if (!on) 0 else ((if (cover) coverDp else innerDp) * view.resources.displayMetrics.density).toInt()
        val left = maxOf(base[0], px)
        val right = maxOf(base[1], px)
        if (view.paddingLeft != left || view.paddingRight != right) {
            view.setPadding(left, view.paddingTop, right, view.paddingBottom)
        }
        base[3] = left
        base[4] = right
    }

    /** Asks Folark once for the amounts, and watches for changes from then on. */
    internal fun ask(context: Context) {
        if (asked) return
        asked = true
        val app = context.applicationContext ?: context
        worker.post {
            fetch(app)
            catching {
                Generation.observe(app, CHANGED_URI, object : ContentObserver(worker) {
                    override fun onChange(selfChange: Boolean) = fetch(app)
                })
            }.onFailure { log("status bar margins: can't watch Folark ($it)") }
        }
    }

    private fun fetch(context: Context) {
        val answer: Bundle = catching {
            context.contentResolver.call(Uri.parse("content://${RecentsHook.STATE_AUTHORITY}"), METHOD, null, null)
        }.getOrNull() ?: return
        on = answer.getBoolean(EXTRA_ON, false)
        innerDp = answer.getInt(EXTRA_INNER, 0)
        coverDp = answer.getInt(EXTRA_COVER, 0)
        shadePercent = answer.getInt(EXTRA_SHADE, 100).coerceIn(60, 100)
        besideDock = answer.getBoolean(EXTRA_BESIDE_DOCK, false)
        // Every bar again, on the main thread (turning it off gives Android's padding back).
        main.post { bars.keys.toList().forEach { v -> catching { apply(v) } }; reshade() }
    }

    // ------------------------------------------------------------------ shade height

    /**
     * Settings ▸ Height of notifications and quick settings: on the inner screen the shade (the
     * notification list and the quick settings with their profile, settings and power buttons)
     * ends at [shadePercent] of the screen's height, above Folark's dock. System UI sets the
     * bottom room of the shade's container in `updateBottomSpacing` (insets, the taskbar); this
     * runs right after it and only ever adds room, never takes any away.
     */
    private fun installShade(probe: HookProbe) {
        val controller = probe.cls(SystemUiClass.SHADE_CONTAINER_CONTROLLER) ?: return
        probe.hookAll(controller, "updateBottomSpacing", object : HookCallback() {
            override fun after(param: HookCall) {
                catching {
                    shadeController = java.lang.ref.WeakReference(param.thisObject)
                    shade(param.thisObject)
                }.onFailure { log("shade height failed: $it") }
            }
        })
    }

    private fun shade(controller: Any) {
        val view = Reflect.get(controller, "mView") as? View ?: return
        ask(view.context)
        val percent = shadePercent
        // With the buttons beside the dock (ShadeDockHook) the shade keeps its full height.
        if (percent >= 100 || besideDock || view.resources.configuration.smallestScreenWidthDp < INNER_MIN_DP) return
        val height = view.height.takeIf { it > 0 } ?: view.resources.displayMetrics.heightPixels
        val room = height * (100 - percent) / 100
        if (view.paddingBottom < room) view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, room)
    }

    /** After a change: System UI works out its own room again, then ours is added. */
    private fun reshade() {
        val controller = shadeController?.get() ?: return
        catching {
            Reflect.methods(controller.javaClass).firstOrNull { it.name == "updateBottomSpacing" && it.parameterCount == 0 }
                ?.invoke(controller)
        }.onFailure { log("shade height: can't redo ($it)") }
    }
}
