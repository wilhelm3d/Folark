package org.arkikeskus.launcher.launcher.system

import android.app.Activity
import android.util.Log
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.arkikeskus.launcher.model.FoldState
import org.arkikeskus.launcher.model.ScreenType
import javax.inject.Inject
import javax.inject.Singleton
import org.arkikeskus.launcher.model.catching

/**
 * Monitors the device posture using [WindowInfoTracker] to distinguish between the folded (outer screen)
 * and unfolded (inner screen) states, allowing the launcher to maintain separate profiles.
 */
@Singleton
class FoldStateMonitor @Inject constructor() {

    private companion object {
        const val TAG = "FoldStateMonitor"

        /** The large-screen breakpoint: an unfolded book foldable is at least this wide (in dp). */
        const val INNER_MIN_SHORT_SIDE_DP = 600f
    }

    /**
     * Returns a [StateFlow] emitting the current [FoldState] for the given [activity].
     * Physical display switches (OUTER <-> INNER) emit immediately without delay.
     * Transient posture micro-vibrations on the same physical display (e.g. OPENED <-> HALF_OPENED) are debounced.
     */
    fun foldStateFlow(
        activity: Activity,
        scope: CoroutineScope,
        /** Emits when the activity's configuration changed (it moved display, resized): the state is
         *  worked out again from the last folding feature, so a held OPENED (see computeFoldState,
         *  step 2) is let go as soon as the window really is on the cover screen. */
        recheck: Flow<Unit> = emptyFlow(),
    ): StateFlow<FoldState> {
        val initialFoldState = computeFoldState(activity, null)

        val features = WindowInfoTracker.getOrCreate(activity)
            .windowLayoutInfo(activity)
            .map { layoutInfo -> layoutInfo.displayFeatures.filterIsInstance<FoldingFeature>().firstOrNull() }
        return combine(features, recheck.onStart { emit(Unit) }) { foldingFeature, _ -> foldingFeature }
            .scan(initialFoldState) { previousFoldState, foldingFeature ->
                computeFoldState(foldingFeature, previousFoldState, activity)
            }
            .distinctUntilChanged()
            .transformPosturesWithInstantDisplaySwitch()
            .stateIn(
                scope = scope,
                started = SharingStarted.WhileSubscribed(5000),
                initialValue = initialFoldState
            )
    }

    /**
     * Determines the [ScreenType] for a given [FoldingFeature].
     * Evaluates to [ScreenType.INNER] when running on the inner display or folding feature state is FLAT/HALF_OPENED.
     * Otherwise evaluates to [ScreenType.OUTER].
     */
    fun determineScreenType(
        foldingFeature: FoldingFeature?,
        previousScreenType: ScreenType? = null,
        activity: Activity? = null
    ): ScreenType {
        val previousFoldState = when (previousScreenType) {
            ScreenType.INNER -> FoldState.OPENED
            ScreenType.OUTER -> FoldState.CLOSED
            null -> null
        }
        return computeFoldState(foldingFeature, previousFoldState, activity).screenType
    }

    /**
     * Computes the [FoldState] based on [activity] and optional [foldingFeature].
     * Evaluates immediately using [isInnerDisplay] when [activity] is provided.
     */
    fun computeFoldState(
        activity: Activity,
        foldingFeature: FoldingFeature? = null
    ): FoldState = computeFoldState(
        foldingFeature = foldingFeature,
        previousFoldState = null,
        activity = activity
    )

    /**
     * Computes the [FoldState] from the [foldingFeature] and the window metrics of [activity].
     *
     * A reported [FoldingFeature] is the authoritative signal for the inner display: only the
     * folding panel has a hinge, the outer screen never reports one. That is what makes clamshell
     * devices work — their inner panel is an ordinary tall phone screen (e.g. 1080 px wide) that no
     * size threshold can tell apart from a book foldable's outer screen. The size check stays as the
     * fallback for the first frame (before the first layout info arrives) and for devices that
     * report no folding feature at all.
     */
    fun computeFoldState(
        foldingFeature: FoldingFeature?,
        previousFoldState: FoldState? = null,
        activity: Activity? = null
    ): FoldState {
        val foldingState = foldingFeature?.state

        // 1. Explicit folding feature reported by WindowInfoTracker
        if (foldingFeature != null) {
            if (activity != null) {
                val bounds = activity.windowManager.currentWindowMetrics.bounds
                rememberInnerSize(bounds.width(), bounds.height())
                // The whole panel too, so isOnInnerPanel knows it while Folark's own window is smaller.
                val panel = activity.windowManager.maximumWindowMetrics.bounds
                rememberInnerSize(panel.width(), panel.height())
            }
            val motoState = activity?.let { MotoFoldHelper.getFoldState(it) }
            return when (foldingState) {
                FoldingFeature.State.HALF_OPENED -> when (motoState) {
                    FoldState.LAPTOP -> FoldState.LAPTOP
                    FoldState.STAND -> FoldState.STAND
                    else -> FoldState.HALF_OPENED
                }
                FoldingFeature.State.FLAT -> FoldState.OPENED
                else -> FoldState.CLOSED
            }
        }

        // 2. The folding feature went away after an inner state. Usually the phone was folded, but
        //    WindowInfoTracker also drops the feature when the window stops spanning the hinge (Folark
        //    in multi-window, or a transient empty emission during a configuration change). Only call
        //    it an outer state when the display itself no longer looks like the inner panel.
        if (previousFoldState != null && previousFoldState.screenType == ScreenType.INNER) {
            return if (activity != null && isOnInnerPanel(activity)) previousFoldState else (activity?.let { MotoFoldHelper.getFoldState(it) } ?: FoldState.CLOSED)
        }

        // 3. Check Motorola device state if available (e.g. for TENT posture on outer screen)
        val motoState = activity?.let { MotoFoldHelper.getFoldState(it) }
        if (motoState != null) {
            return motoState
        }

        // 4. Fallback for static displays (tablets vs phone outer screens) when no folding feature exists
        val isInner = if (activity != null) isInnerDisplay(activity) else false
        val result = if (isInner) FoldState.OPENED else FoldState.CLOSED

        if (result != previousFoldState) {
            Log.d(TAG, "fold state $previousFoldState -> $result (feature=$foldingState, isInner=$isInner)")
        }
        return result
    }

    /**
     * Whether [activity]'s window is on the inner (folding) display, judged by configuration:
     * at least [INNER_MIN_SHORT_SIDE_DP] smallest width in DP.
     */
    fun isInnerDisplay(activity: Activity?): Boolean {
        if (activity == null) return false
        val config = activity.resources?.configuration ?: return false
        if (config.smallestScreenWidthDp >= INNER_MIN_SHORT_SIDE_DP.toInt()) return true

        val density = activity.resources?.displayMetrics?.density ?: 0f
        if (density > 0f) {
            val bounds = activity.windowManager.currentWindowMetrics.bounds
            val width = bounds.width()
            val height = bounds.height()
            if (width > 0 && height > 0) {
                val shortSideDp = minOf(width, height) / density
                val longSideDp = maxOf(width, height) / density
                val aspectRatio = longSideDp / shortSideDp
                if (shortSideDp >= INNER_MIN_SHORT_SIDE_DP || (shortSideDp >= 500f && aspectRatio < 1.4f)) {
                    return true
                }
            }
        }
        return false
    }

    /**
     * Whether the DISPLAY [activity] is on is the inner panel, whatever size its own window has:
     * judged by the largest window the display allows (the whole panel, also while Folark is in
     * split screen), against the panel sizes seen with a folding feature and the large-screen
     * breakpoint.
     */
    internal fun isOnInnerPanel(activity: Activity): Boolean = catching {
        val bounds = activity.windowManager.maximumWindowMetrics.bounds
        val width = bounds.width()
        val height = bounds.height()
        if (width <= 0 || height <= 0) return@catching false
        if (sizeKey(width, height) in knownInnerSizes) return@catching true
        val density = activity.resources.displayMetrics.density
        density > 0f && minOf(width, height) / density >= INNER_MIN_SHORT_SIDE_DP
    }.getOrDefault(false)

    /** Window sizes (orientation-independent) that were seen with a folding feature, so the next
     *  cold start on that panel picks the inner profile on its very first frame. */
    private val knownInnerSizes: MutableSet<Long> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    private fun rememberInnerSize(width: Int, height: Int) {
        if (width > 0 && height > 0) knownInnerSizes.add(sizeKey(width, height))
    }

    private fun sizeKey(width: Int, height: Int): Long =
        (maxOf(width, height).toLong() shl 32) or minOf(width, height).toLong()

    private fun Flow<FoldState>.transformPosturesWithInstantDisplaySwitch(): Flow<FoldState> = channelFlow {
        var lastEmittedState: FoldState? = null
        var postureDebounceJob: Job? = null

        collect { incomingState ->
            val lastState = lastEmittedState
            if (lastState == null) {
                lastEmittedState = incomingState
                send(incomingState)
                return@collect
            }

            val prevScreenType = lastState.screenType
            val newScreenType = incomingState.screenType

            if (newScreenType != prevScreenType) {
                // Instant physical display switch: emit immediately without delay
                postureDebounceJob?.cancel()
                postureDebounceJob = null
                lastEmittedState = incomingState
                send(incomingState)
            } else if (incomingState != lastState) {
                // Transient posture change on same physical display: debounce 300ms
                postureDebounceJob?.cancel()
                postureDebounceJob = launch {
                    delay(300L)
                    lastEmittedState = incomingState
                    send(incomingState)
                }
            }
        }
    }

    internal object MotoFoldHelper {
        /**
         * Reflective lookup for Motorola's `MotoFoldManager.getDeviceState()`.
         * 0 = CLOSED, 1 = TENT, 2 = STAND, 3 = LAPTOP, 4 = OPENED, 8 = HALF_OPENED
         */
        fun getFoldState(context: android.content.Context): FoldState? = catching {
            val service = context.getSystemService("moto_fold") ?: getServiceFromServiceManager("moto_fold")
                ?: return@catching null
            val method = service.javaClass.getMethod("getDeviceState")
            val code = method.invoke(service) as? Int ?: return@catching null
            mapDeviceState(code)
        }.getOrNull()

        private fun getServiceFromServiceManager(name: String): Any? = catching {
            val smClass = Class.forName("android.os.ServiceManager")
            val getService = smClass.getMethod("getService", String::class.java)
            val binder = getService.invoke(null, name) as? android.os.IBinder ?: return@catching null
            val stubClass = Class.forName("com.motorola.fold.IMotoFoldManager\$Stub")
            val asInterface = stubClass.getMethod("asInterface", android.os.IBinder::class.java)
            asInterface.invoke(null, binder)
        }.getOrNull()

        internal fun mapDeviceState(code: Int): FoldState? = when (code) {
            0 -> FoldState.CLOSED
            1 -> FoldState.TENT
            2 -> FoldState.STAND
            3 -> FoldState.LAPTOP
            4 -> FoldState.OPENED
            8 -> FoldState.HALF_OPENED
            else -> null
        }
    }
}
