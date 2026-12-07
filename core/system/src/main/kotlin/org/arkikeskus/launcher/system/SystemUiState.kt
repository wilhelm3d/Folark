package org.arkikeskus.launcher.system

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import org.arkikeskus.launcher.model.catching

/**
 * System UI's state bits (QuickStepContract, as read from this phone's launcher). One copy for the
 * gesture code and [SystemUiState]: System UI sends them as one Long to the Recents service.
 */
object SystemUiFlags {
    const val SCREEN_PINNING = 1L
    const val NAV_BAR_HIDDEN = 2L
    const val NOTIFICATION_PANEL_EXPANDED = 4L
    const val BOUNCER_SHOWING = 8L
    const val KEYGUARD_SHOWING = 64L
    const val HOME_DISABLED = 256L
    const val KEYGUARD_OCCLUDED = 512L
    const val QUICK_SETTINGS_EXPANDED = 2048L
    const val ALLOW_IGNORING_BAR_VISIBILITY = 131072L
    const val DEVICE_DOZING = 2097152L
    const val NAVIGATION_BAR_DISABLED = 137438953472L
}

/** Where a [SystemUiState] came from: how much it knows. */
enum class SystemUiSource {
    /** System UI's own flags, sent to Folark's Recents service (Folark is the system Recents). */
    QUICKSTEP,

    /** Folark's module inside System UI (WP3 adds it). */
    HOOK,

    /** Only what any app can know: the keyguard and whether the screen is on. */
    FALLBACK,
}

/**
 * What System UI shows now, for the taskbar and the island: whether the lock screen is up (and an
 * app over it), the shade or quick settings open, the phone dozing, an app immersive. With only
 * [SystemUiSource.FALLBACK] the shade and immersive fields stay false (unknown), and the
 * lock-screen fields come from [KeyguardManager].
 */
@Immutable
data class SystemUiState(
    val keyguardShowing: Boolean = false,
    val keyguardOccluded: Boolean = false,
    val bouncerShowing: Boolean = false,
    val shadeExpanded: Boolean = false,
    val quickSettingsExpanded: Boolean = false,
    val dozing: Boolean = false,
    val immersive: Boolean = false,
    val screenPinning: Boolean = false,
    val source: SystemUiSource = SystemUiSource.FALLBACK,
) {
    /** The lock screen covers the screen (not an app shown over it). */
    val lockScreenVisible: Boolean get() = keyguardShowing && !keyguardOccluded

    /** Something of System UI's own is over the apps: lock screen, bouncer, shade or quick settings. */
    val systemUiOnTop: Boolean get() = lockScreenVisible || bouncerShowing || shadeExpanded || quickSettingsExpanded

    companion object {
        /** From System UI's flag Long ([SystemUiFlags]). Pure: unit-tested. */
        fun fromFlags(flags: Long, source: SystemUiSource = SystemUiSource.QUICKSTEP): SystemUiState = SystemUiState(
            keyguardShowing = flags has SystemUiFlags.KEYGUARD_SHOWING,
            keyguardOccluded = flags has SystemUiFlags.KEYGUARD_OCCLUDED,
            bouncerShowing = flags has SystemUiFlags.BOUNCER_SHOWING,
            shadeExpanded = flags has SystemUiFlags.NOTIFICATION_PANEL_EXPANDED,
            quickSettingsExpanded = flags has SystemUiFlags.QUICK_SETTINGS_EXPANDED,
            dozing = flags has SystemUiFlags.DEVICE_DOZING,
            immersive = flags has SystemUiFlags.NAV_BAR_HIDDEN,
            screenPinning = flags has SystemUiFlags.SCREEN_PINNING,
            source = source,
        )

        private infix fun Long.has(bit: Long): Boolean = this and bit != 0L
    }
}

/**
 * The one source of [SystemUiState]. The best source wins: System UI's flags while Folark is the
 * system Recents ([onQuickstepFlags]), the module once WP3 sends them, else the keyguard and screen
 * broadcasts — those are registered only while someone collects [watch], so nothing runs for a
 * hidden surface.
 */
object SystemUiStates {
    /** The last flags from the Recents service for the default display; null while it isn't bound. */
    private val quickstep = MutableStateFlow<Long?>(null)

    /** The Recents service got new flags for the default display (any thread). */
    fun onQuickstepFlags(flags: Long) {
        quickstep.value = flags
    }

    /** The Recents service went away: its flags no longer say anything. */
    fun onQuickstepGone() {
        quickstep.value = null
    }

    /** System UI's state as it changes; cold, lifecycle-aware (collect it with repeatOnLifecycle). */
    fun watch(context: Context): Flow<SystemUiState> {
        val app = context.applicationContext
        @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
        return quickstep.flatMapLatest { flags ->
            if (flags != null) flowOf(SystemUiState.fromFlags(flags)) else fallback(app)
        }.distinctUntilChanged()
    }

    /** Keyguard and screen broadcasts: what an ordinary app can know, read on each change. */
    private fun fallback(app: Context): Flow<SystemUiState> = callbackFlow {
        fun now() = fallbackState(app)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                trySend(now())
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        val registered = catching { app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED) }.isSuccess
        trySend(now())
        awaitClose { if (registered) catching { app.unregisterReceiver(receiver) } }
    }

    private fun fallbackState(app: Context): SystemUiState {
        val keyguard = app.getSystemService(KeyguardManager::class.java)
        val power = app.getSystemService(PowerManager::class.java)
        return SystemUiState(
            keyguardShowing = keyguard?.isKeyguardLocked == true,
            dozing = power?.isInteractive == false,
            source = SystemUiSource.FALLBACK,
        )
    }
}
