package org.arkikeskus.launcher.xposed

import android.app.KeyguardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentHashMap
import org.arkikeskus.launcher.data.ShadeDock
import org.arkikeskus.launcher.model.catching

/**
 * Settings ▸ Quick settings buttons beside the dock: while the shade is open on the inner screen,
 * Android's profile, settings and power buttons move down to the dock's height, left of Folark's
 * dock, and one bar is drawn behind both, so they read as one row. The dock moves right to make
 * room (Folark's taskbar, asked through [ShadeDock]).
 *
 * The buttons are Compose (`FooterActionsKt.IconButton`); each gets two modifiers on top of its
 * own: one notes where it sits, one moves it by the same amount as the others. Both are built
 * from System UI's own Compose classes, by reflection, with its own Kotlin function type behind a
 * [Proxy] (the module's Kotlin is a different copy). The bar is a plain view behind the shade's
 * content. When System UI's code differs, nothing is hooked and the buttons stay where Android
 * puts them.
 */
internal object ShadeDockHook {
    private const val FOOTER = "com.android.systemui.qs.footer.ui.compose.FooterActionsKt"
    private const val BUTTON_MODEL = "com.android.systemui.qs.footer.ui.viewmodel.FooterActionsButtonViewModel"
    private const val TEXT_MODEL = "com.android.systemui.qs.footer.ui.viewmodel.FooterTextButtonViewModel"
    private const val CONTAINER = "com.android.systemui.shade.NotificationsQuickSettingsContainer"
    private const val NSSL = "com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayout"

    private const val GAP_DP = 16
    private const val SIDE_DP = 12
    private const val INNER_MIN_DP = 600
    /** Buttons not laid out for this long are taken as gone (left the footer). */
    private const val STALE_MS = 3_000L
    private const val FADE_MS = 180L
    private const val RETRY_MS = 250L
    private const val MAX_TRIES = 10
    private val BAR_COLOR = 0xF0202426.toInt()

    private var log: (String) -> Unit = {}
    private var compose: ComposeBits? = null

    /** Where each button sits, without our move: window px, and when it was last laid out. */
    private class Seen(val bounds: RectF, val at: Long)
    private val seen = ConcurrentHashMap<Int, Seen>()
    /** The same for the "N apps are active" pill. */
    private val pills = ConcurrentHashMap<Int, Seen>()

    /** While open and arranged: where the buttons go (their left edge, their centre line) and the bar. */
    private class Plan(val left: Int, val centerY: Int, val bar: Rect, val gap: Int)
    @Volatile private var plan: Plan? = null
    private var open = false
    private var barView: WeakReference<BarView>? = null
    private var appContext: Context? = null

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val worker by lazy { Handler(HandlerThread("folark-shade-dock").apply { start() }.looper) }

    fun install(loader: ClassLoader, log: (String) -> Unit) {
        this.log = log
        val bits = catching { ComposeBits(loader) }.onFailure { log("shade beside dock: Compose differs ($it), off") }.getOrNull() ?: return
        compose = bits
        val footer = catching { XposedHelpers.findClass(FOOTER, loader) }.getOrNull() ?: return log("shade beside dock: no footer, off")
        var hooked = 0
        // Only the button that takes its view model (the others are its insides or rare extras), and
        // the "N apps are active" pill, which would sit under the bar: it moves up, above it.
        for ((name, model, pill) in listOf(Triple("IconButton", BUTTON_MODEL, false), Triple("AnimatedFooterTextButton", TEXT_MODEL, true))) {
            val m = footer.declaredMethods.firstOrNull { it.name == name && it.parameterTypes.firstOrNull()?.name == model } ?: continue
            val at = m.parameterTypes.indexOfFirst { it == bits.modifier }
            if (at < 0) continue
            hooked += catching {
                XposedBridge.hookAllMethods(footer, name, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val args = param.args ?: return
                        if (args.size != m.parameterCount || args.getOrNull(0)?.javaClass?.let { bits.isModel(model, it) } != true) return
                        val modifier = args.getOrNull(at) ?: return
                        catching { args[at] = bits.wrap(modifier, System.identityHashCode(args[0]), pill) }
                            .onFailure { log("shade beside dock: can't move a button ($it)") }
                    }
                }).size
            }.getOrDefault(0)
        }
        catching { XposedHelpers.findClass(CONTAINER, loader) }.getOrNull()?.let { container ->
            hooked += catching {
                XposedBridge.hookAllMethods(container, "onFinishInflate", after { p ->
                    val v = p.thisObject as? View ?: return@after
                    v.post { catching { attachBar(v) } }
                }).size
            }.getOrDefault(0)
        }
        catching { XposedHelpers.findClass(NSSL, loader) }.getOrNull()?.let { nssl ->
            hooked += catching {
                XposedBridge.hookAllMethods(nssl, "setIsExpanded", after { p ->
                    val v = p.thisObject as? View ?: return@after
                    if (v.javaClass.name != NSSL) return@after
                    shadeChanged(v.context, p.args?.getOrNull(0) == true)
                }).size
            }.getOrDefault(0)
        }
        log("shade beside dock: hooked $hooked method(s)")
    }

    private fun after(block: (XC_MethodHook.MethodHookParam) -> Unit) = object : XC_MethodHook() {
        override fun afterHookedMethod(param: MethodHookParam) {
            catching { block(param) }.onFailure { log("shade beside dock failed: $it") }
        }
    }

    // ------------------------------------------------------------------ open and close

    /** Main thread. */
    private fun shadeChanged(context: Context, nowOpen: Boolean) {
        if (nowOpen == open) return
        open = nowOpen
        appContext = context.applicationContext ?: context
        StatusBarPaddingHook.ask(context)
        main.removeCallbacks(retry)
        if (!nowOpen) {
            setPlan(null)
            // Folark may have moved its dock without a plan coming of it (a late answer): always put it back.
            if (askedOpen) {
                askedOpen = false
                ask(false, 0, 0)
            }
            return
        }
        tries = 0
        why = null
        arrange()
    }

    private var tries = 0
    private var askedOpen = false
    /** Why the last try didn't arrange anything, logged once per reason and opening. */
    private var why: String? = null
    private val retry = Runnable { catching { arrange() } }

    /** One try at placing the buttons beside the dock; tried again shortly while the shade stays open. */
    private fun arrange() {
        val context = appContext ?: return
        if (!open || plan != null) return
        if (!StatusBarPaddingHook.besideDock) return
        if (context.resources.configuration.smallestScreenWidthDp < INNER_MIN_DP) return
        if (catching { context.getSystemService(KeyguardManager::class.java).isKeyguardLocked }.getOrDefault(true)) return
        val buttons = buttons() ?: return again("buttons not laid out yet")
        val gap = (GAP_DP * context.resources.displayMetrics.density).toInt()
        val side = (SIDE_DP * context.resources.displayMetrics.density).toInt()
        val width = buttons.width().toInt()
        askedOpen = true
        ask(true, width, gap, failed = { again("Folark's dock isn't up as the fixed bar, or Folark didn't answer") }) { dock ->
            if (!open || dock.size < 5) return@ask
            val dockWidth = dock[2] - dock[0]
            val left = ShadeDock.groupLeft(dock[4], width, gap, dockWidth)
            setPlan(Plan(left, (dock[1] + dock[3]) / 2, Rect(left - side, dock[1], left + width + gap + dockWidth + side, dock[3]), gap))
            if (tries > 0) log("shade beside dock: arranged on try ${tries + 1}")
        }
    }

    private fun again(reason: String) {
        if (!open) return
        if (why != reason) {
            why = reason
            log("shade beside dock: $reason (try ${tries + 1})")
        }
        if (++tries < MAX_TRIES) main.postDelayed(retry, RETRY_MS)
    }

    /** Folark is asked on a thread of its own (it answers from its main thread); [then] or [failed] on the main thread. */
    private fun ask(open: Boolean, footerWidth: Int, gap: Int, failed: (() -> Unit)? = null, then: ((IntArray) -> Unit)? = null) {
        val context = appContext ?: return
        worker.post {
            val answer = catching {
                context.contentResolver.call(
                    Uri.parse("content://${RecentsHook.STATE_AUTHORITY}"), ShadeDock.METHOD, null,
                    Bundle().apply {
                        putBoolean(ShadeDock.EXTRA_OPEN, open)
                        putInt(ShadeDock.EXTRA_FOOTER_WIDTH, footerWidth)
                        putInt(ShadeDock.EXTRA_GAP, gap)
                    },
                )
            }.getOrNull()
            val dock = answer?.getIntArray(ShadeDock.EXTRA_DOCK)
            if (dock == null) {
                if (failed != null) main.post { catching { failed() } }
                return@post
            }
            if (then != null) main.post { catching { then(dock) } }
        }
    }

    private fun setPlan(next: Plan?) {
        plan = next
        compose?.bump()
        barView?.get()?.let { bar ->
            bar.invalidate()
            bar.animate().cancel()
            bar.animate().alpha(if (next != null) 1f else 0f).setDuration(FADE_MS).start()
        }
    }

    /** The buttons together, as Android placed them; null until they have been laid out. */
    private fun buttons(): RectF? {
        val now = SystemClock.uptimeMillis()
        val fresh = seen.values.filter { now - it.at < STALE_MS }.ifEmpty {
            // Laid out a while ago and unchanged since (the shade was closed): the newest set.
            val newest = seen.values.maxOfOrNull { it.at } ?: return null
            seen.values.filter { newest - it.at < STALE_MS }
        }
        if (fresh.isEmpty()) return null
        return RectF(fresh.minOf { it.bounds.left }, fresh.minOf { it.bounds.top }, fresh.maxOf { it.bounds.right }, fresh.maxOf { it.bounds.bottom })
    }

    /** How far each button moves: from where they sit together to the plan's place. */
    private fun shift(): Long {
        val p = plan ?: return 0L
        val b = buttons() ?: return 0L
        val dx = (p.left - b.left).toInt()
        val dy = (p.centerY - (b.top + b.bottom) / 2f).toInt()
        return (dx.toLong() shl 32) or (dy.toLong() and 0xFFFFFFFFL)
    }

    /** The pill stays where it is unless the bar would cover it; then it moves up, a gap above the bar. */
    private fun pillShift(key: Int): Long {
        val p = plan ?: return 0L
        val b = pills[key]?.bounds ?: return 0L
        if (b.bottom <= p.bar.top) return 0L
        val dy = (p.bar.top - p.gap - b.bottom).toInt()
        return dy.toLong() and 0xFFFFFFFFL
    }

    // ------------------------------------------------------------------ the bar behind both

    private fun attachBar(container: View) {
        val parent = container.parent as? ViewGroup ?: return
        if (barView?.get()?.parent === parent) return
        val bar = BarView(container.context).apply { alpha = if (plan != null) 1f else 0f }
        parent.addView(bar, parent.indexOfChild(container).coerceAtLeast(0), ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        barView = WeakReference(bar)
    }

    private class BarView(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = BAR_COLOR }
        private val at = IntArray(2)
        private val box = RectF()

        init {
            isClickable = false
            isFocusable = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        override fun onDraw(canvas: Canvas) {
            val p = plan ?: return
            getLocationOnScreen(at)
            box.set(p.bar)
            box.offset(-at[0].toFloat(), -at[1].toFloat())
            val r = box.height() / 2f
            canvas.drawRoundRect(box, r, r, paint)
        }
    }

    // ------------------------------------------------------------------ Compose, by reflection

    /** System UI's own Compose pieces this needs; constructing it fails when any is missing. */
    private class ComposeBits(private val loader: ClassLoader) {
        val modifier: Class<*> = loader.loadClass("androidx.compose.ui.Modifier")
        private val fn1: Class<*> = loader.loadClass("kotlin.jvm.functions.Function1")
        private val unit: Any = loader.loadClass("kotlin.Unit").getField("INSTANCE").get(null)!!
        private val onPositioned: Method = loader.loadClass("androidx.compose.ui.layout.OnGloballyPositionedModifierKt")
            .getMethod("onGloballyPositioned", modifier, fn1)
        private val offset: Method = loader.loadClass("androidx.compose.foundation.layout.OffsetKt")
            .getMethod("offset", modifier, fn1)
        private val coordinates: Class<*> = loader.loadClass("androidx.compose.ui.layout.LayoutCoordinates")
        private val boundsInWindow: Method = loader.loadClass("androidx.compose.ui.layout.LayoutCoordinatesKt")
            .getMethod("boundsInWindow", coordinates, Boolean::class.javaPrimitiveType)
        private val rect: Class<*> = loader.loadClass("androidx.compose.ui.geometry.Rect")
        private val left = rect.getDeclaredField("left").apply { isAccessible = true }
        private val top = rect.getDeclaredField("top").apply { isAccessible = true }
        private val right = rect.getDeclaredField("right").apply { isAccessible = true }
        private val bottom = rect.getDeclaredField("bottom").apply { isAccessible = true }
        private val boxOffset: Method = loader.loadClass("androidx.compose.ui.unit.IntOffset")
            .getMethod("box-impl", Long::class.javaPrimitiveType)
        private val models = ConcurrentHashMap<String, Class<*>>()

        /** A snapshot state the move reads, so changing the plan places the buttons again. */
        private val stateClass = loader.loadClass("androidx.compose.runtime.ParcelableSnapshotMutableIntState")
        private val version: Any = stateClass.getConstructor(Int::class.javaPrimitiveType).newInstance(0)
        private val getVersion: Method = stateClass.getMethod("getIntValue")
        private val setVersion: Method = stateClass.getMethod("setIntValue", Int::class.javaPrimitiveType)

        fun isModel(name: String, c: Class<*>): Boolean = c.name == name ||
            (models.getOrPut(name) { catching { loader.loadClass(name) }.getOrNull() ?: Void::class.java }.let { it != Void::class.java && it.isAssignableFrom(c) })

        fun bump() {
            catching { setVersion.invoke(version, (getVersion.invoke(version) as Int) + 1) }
        }

        fun wrap(base: Any, key: Int, pill: Boolean): Any {
            val into = if (pill) pills else seen
            val noted = onPositioned.invoke(null, base, function(unit) { coords ->
                val r = boundsInWindow.invoke(null, coords, false)
                into[key] = Seen(RectF(left.getFloat(r), top.getFloat(r), right.getFloat(r), bottom.getFloat(r)), SystemClock.uptimeMillis())
                unit
            })
            val still = boxOffset.invoke(null, 0L)!!
            return offset.invoke(null, noted, function(still) { _ ->
                getVersion.invoke(version)
                boxOffset.invoke(null, if (pill) pillShift(key) else shift())
            })!!
        }

        /** System UI's Function1, answered by [body] ([fallback] when that fails: System UI never sees an exception or a wrong type). */
        private fun function(fallback: Any, body: (Any?) -> Any?): Any =
            Proxy.newProxyInstance(loader, arrayOf(fn1)) { proxy, method, args ->
                when (method.name) {
                    "invoke" -> catching { body(args?.getOrNull(0)) }.getOrNull() ?: fallback
                    "equals" -> proxy === args?.getOrNull(0)
                    "hashCode" -> System.identityHashCode(proxy)
                    "toString" -> "folark-shade-dock"
                    else -> null
                }
            }
    }
}
