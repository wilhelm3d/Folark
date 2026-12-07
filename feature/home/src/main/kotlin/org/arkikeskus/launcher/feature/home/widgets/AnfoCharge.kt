package org.arkikeskus.launcher.feature.home.widgets

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import org.arkikeskus.launcher.model.catching

/**
 * The charging profile of Anfo PowerLab, when it is installed (its "Fast, then gentle" and
 * "Battery care" tiles): read from Anfo's provider, which answers Folark only. Null when Anfo
 * isn't there, too old to have the provider, or can't control charging on this phone.
 */
data class AnfoCharge(
    /** [AnfoChargeApi.NONE], [AnfoChargeApi.FAST], [AnfoChargeApi.CARE] or [AnfoChargeApi.MORNING]. */
    val profile: Int,
    /** One of the AnfoChargeApi.STATUS_ values. */
    val status: String,
    /** The current cap Anfo applies now, mA, while a profile is on and charging. */
    val currentMa: Int?,
)

/** Anfo's side of the deal: the provider's names and values (see Anfo's ChargeProvider). */
internal object AnfoChargeApi {
    private const val AUTHORITY = "com.anfo.powerlab.charge"
    val BASE: Uri get() = Uri.parse("content://$AUTHORITY")
    val CHANGED: Uri get() = Uri.parse("content://$AUTHORITY/state")
    const val METHOD_STATE = "charge_state"
    const val METHOD_SET = "charge_set"
    const val EXTRA_PROFILE = "profile"
    const val EXTRA_STATUS = "status"
    const val EXTRA_CURRENT_MA = "current_ma"

    const val NONE = 0
    const val FAST = 1
    const val CARE = 2
    const val MORNING = 3

    const val STATUS_STARTING = "starting"
    const val STATUS_BUSY = "busy"
    const val STATUS_NEEDS_ROOT = "needs_root"
    const val STATUS_UNSUPPORTED = "unsupported"
    const val STATUS_OFF = "off"
    const val STATUS_ON = "on"
    const val STATUS_PAUSED_LIMIT = "paused_limit"
    const val STATUS_PAUSED_HEAT = "paused_heat"

    /** A tap's next profile: off → fast, then gentle → battery care → off (morning, set in Anfo, → off). */
    fun next(profile: Int): Int = when (profile) {
        NONE -> FAST
        FAST -> CARE
        else -> NONE
    }

    fun read(context: Context): AnfoCharge? {
        val answer: Bundle = catching { context.contentResolver.call(BASE, METHOD_STATE, null, null) }.getOrNull() ?: return null
        val status = answer.getString(EXTRA_STATUS) ?: return null
        if (status == STATUS_UNSUPPORTED) return null
        val ma = if (answer.containsKey(EXTRA_CURRENT_MA)) answer.getInt(EXTRA_CURRENT_MA) else null
        return AnfoCharge(answer.getInt(EXTRA_PROFILE, NONE), status, ma)
    }

    /** Asks Anfo to switch to [profile]; the change comes back through [CHANGED]. Off the main thread. */
    fun set(context: Context, profile: Int): Boolean = catching {
        context.contentResolver.call(BASE, METHOD_SET, null, Bundle().apply { putInt(EXTRA_PROFILE, profile) })
    }.getOrNull() != null

    /** The profile now and on every change Anfo announces; read again when Anfo isn't up yet. */
    fun watch(context: Context): Flow<AnfoCharge?> = callbackFlow {
        val app = context.applicationContext
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                trySend(Unit)
            }
        }
        catching { app.contentResolver.registerContentObserver(CHANGED, false, observer) }
        trySend(Unit)
        awaitClose { catching { app.contentResolver.unregisterContentObserver(observer) } }
    }.conflate().let { ticks ->
        kotlinx.coroutines.flow.flow {
            ticks.collect {
                val now = read(context)
                emit(now)
                // Anfo was still starting: its first real answer follows the announcement, but
                // ask once more in case it has none to give yet.
                if (now?.status == STATUS_STARTING) {
                    kotlinx.coroutines.delay(1_500L)
                    emit(read(context))
                }
            }
        }
    }.distinctUntilChanged().flowOn(Dispatchers.IO)
}
