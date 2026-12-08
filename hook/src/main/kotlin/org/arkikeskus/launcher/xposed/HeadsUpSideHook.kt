package org.arkikeskus.launcher.xposed

import android.app.ActivityManager
import android.app.KeyguardManager
import android.content.Context
import android.graphics.Rect
import android.view.View
import java.lang.ref.WeakReference
import org.arkikeskus.launcher.model.catching
import org.arkikeskus.launcher.system.HookFeature

/**
 * Settings ▸ Split screen ▸ Notifications on the other side: in a side-by-side split on the inner
 * screen, a pop-up notification shows over the half that is not in use instead of over the one
 * being typed in.
 *
 * On a wide screen System UI already uses its split shade: notifications live in the right half,
 * so a pop-up always lands there. When the app in focus is the right one, this moves the whole
 * notification list (NotificationStackScrollLayout) over the left pane while only the pop-up shows, and back the moment
 * the shade opens or the pop-up has gone. Android reads where the pop-up may be touched from the
 * row's place on screen (`HeadsUpManagerImpl.getTouchableRegion`: getLocationOnScreen), so taps
 * follow it. Nothing in System UI moves the list sideways itself; this only ever undoes its own
 * offset.
 */
internal object HeadsUpSideHook {

    private const val INNER_MIN_DP = 600
    /** Gone pop-ups slide out for a moment; the list stays put until then. */
    private const val SETTLE_MS = 700L
    private const val BACK_MS = 160L
    private const val HANDOVER_LIST = "headsup_list"

    private var log: (String) -> Unit = {}
    private var list: WeakReference<View>? = null
    /** The offset this hook gave the list (NaN: none). Main thread only. */
    private var ours = Float.NaN
    private var pinned = false
    private val back = Runnable { reset(animated = false) }

    fun install(loader: ClassLoader, log: (String) -> Unit) {
        this.log = log
        val probe = HookProbe(HookFeature.HEADS_UP_SIDE, loader)
        val heads = probe.cls(SystemUiClass.HEADS_UP_MANAGER)
        val nssl = probe.cls(SystemUiClass.NOTIFICATION_STACK)
        if (heads == null || nssl == null) {
            probe.finish()
            return log("pop-ups on the other side: System UI differs, off")
        }
        // Optional: the razr's list doesn't override it, so nothing is hooked there. setIsExpanded
        // below finds the list too, from the first time the shade moves after a System UI start.
        probe.hookAll(nssl, "onFinishInflate", after { p -> keep(p.thisObject) }, optional = true)
        probe.hookAll(heads, "setEntryPinned", after { p ->
            pinnedChanged(Reflect.get(p.thisObject, "mHasPinnedNotification") as? Boolean ?: return@after)
        })
        // The shade opening (also a pop-up pulled down): the list goes home at once.
        probe.hookAll(nssl, "setIsExpanded", after { p ->
            keep(p.thisObject)
            if (p.args.getOrNull(0) == true) reset(animated = true)
        })
        // The last pop-up finished sliding away. Optional for the self-test: without it the list
        // still goes home when the shade opens or the next pop-up comes (the razr hooks none here).
        nssl.declaredMethods.map { it.name }.filter { it.startsWith("setHeadsUpAnimatingAway") }.distinct().forEach { name ->
            probe.hookAll(nssl, name, after { p ->
                if (p.args.getOrNull(0) == false && !pinned) reset(animated = false)
            }, optional = true)
        }
        log("pop-ups on the other side: hooked ${probe.finish().hooked} method(s)")
        takeOver()
    }

    /**
     * Across a hot reload ([Generation]): the old copy puts the list back where it was (only if it
     * is still where that copy moved it) and hands the list to the new copy, which would otherwise
     * only find it the next time the shade moves.
     */
    private fun takeOver() {
        Generation.hand(HANDOVER_LIST) { list?.get() }
        Generation.onStop { list?.get()?.let { v -> v.post { catching { reset(animated = false) } } } }
        (Generation.take(HANDOVER_LIST) as? View)?.let { keep(it) }
    }

    private fun after(block: (HookCall) -> Unit) = object : HookCallback() {
        override fun after(param: HookCall) {
            catching { block(param) }.onFailure { log("pop-ups on the other side failed: $it") }
        }
    }

    /** Only System UI's own list for the main screen (Motorola's cover screen has its own class). */
    private fun keep(view: Any?) {
        val v = view as? View ?: return
        if (!SystemUiClass.NOTIFICATION_STACK.matches(v.javaClass.name)) return
        if (list?.get() !== v) list = WeakReference(v)
        DividerStopsHook.ask()
    }

    private fun pinnedChanged(now: Boolean) {
        pinned = now
        val v = list?.get() ?: return
        v.removeCallbacks(back)
        if (!now) {
            // The pop-up still slides out where it is; the list goes back after that.
            v.postDelayed(back, SETTLE_MS)
            return
        }
        val offset = if (DividerStopsHook.hunOtherSide) offsetFor(v) else null
        if (offset == null) return reset(animated = false)
        v.animate().cancel()
        v.translationX = offset
        ours = offset
    }

    /**
     * How far to move the list so it sits over the left pane, or null when it should stay: not the
     * inner screen, not a split shade, locked, or the app in focus isn't the right half of a
     * side-by-side split.
     */
    private fun offsetFor(v: View): Float? {
        val context = v.context
        if (context.resources.configuration.smallestScreenWidthDp < INNER_MIN_DP) return null
        if (!v.isAttachedToWindow || v.left <= 0) return null
        if (catching { context.getSystemService(KeyguardManager::class.java).isKeyguardLocked }.getOrDefault(true)) return null
        val screen = v.rootView.width.takeIf { it > 0 } ?: return null
        val focused = focusedBounds(context) ?: return null
        val sideBySide = focused.width() < screen * 0.8f && focused.height() > v.rootView.height * 0.6f
        if (!sideBySide || focused.left < screen / 4) return null
        // Centred over the left pane, never past the screen's left edge.
        val at = IntArray(2).also { v.getLocationOnScreen(it) }
        val left = at[0] - (if (ours.isNaN()) 0f else v.translationX)
        val centred = focused.left / 2f - (left + v.width / 2f)
        return maxOf(centred, -left)
    }

    /** Where the task in front is (the pane last touched, in a split). */
    @Suppress("DEPRECATION")
    private fun focusedBounds(context: Context): Rect? = catching {
        val task = context.getSystemService(ActivityManager::class.java).getRunningTasks(1).firstOrNull() ?: return@catching null
        val config = Reflect.get(task, "configuration") ?: return@catching null
        val window = Reflect.get(config, "windowConfiguration") ?: return@catching null
        window.javaClass.getMethod("getBounds").invoke(window) as? Rect
    }.getOrNull()

    private fun reset(animated: Boolean) {
        val v = list?.get() ?: return
        v.removeCallbacks(back)
        if (ours.isNaN()) return
        // Someone else moved it since: theirs to keep.
        if (v.translationX == ours) {
            if (animated) v.animate().translationX(0f).setDuration(BACK_MS).start() else v.translationX = 0f
        }
        ours = Float.NaN
    }
}
