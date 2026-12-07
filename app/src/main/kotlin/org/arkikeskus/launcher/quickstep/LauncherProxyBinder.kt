package org.arkikeskus.launcher.quickstep

import android.graphics.Region
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import android.util.Log
import org.arkikeskus.launcher.model.catching

/**
 * What System UI talks to when Folark is Android's Recents app: Android's hidden
 * `ILauncherProxy` interface, answered by hand (no AIDL), with this phone's transaction numbers as
 * read from Motorola's own launcher (Launcher3QuickStep, Android 17). Only the calls Folark acts on
 * are read; every other one is accepted and ignored, as a launcher without that feature would.
 *
 * Calls arrive on binder threads; [listener] gets them there and must hand them on itself.
 */
internal class LauncherProxyBinder(private val listener: Listener) : Binder() {

    interface Listener {
        /** System UI is connected: [extras] holds its own interfaces (System UI proxy, shell parts). */
        fun onInitialize(extras: Bundle?)
        /** The Recents key, the taskbar's Recents button: open Folark Recents, or close it if open. */
        fun onOverviewToggle()
        /** Alt+Tab pressed ([fromAltTab]) or Recents asked for: show Folark Recents. */
        fun onOverviewShown(fromAltTab: Boolean)
        /** Alt+Tab released. */
        fun onOverviewHidden(fromAltTab: Boolean, fromHomeKey: Boolean)
        /** Where the navigation bar takes touches now. */
        fun onNavBarRegion(region: Region?)
        /** System UI's state flags (lock screen, shade, pinned app ...). */
        fun onSystemUiState(flags: Long, displayId: Int)
    }

    init {
        attachInterface(null, DESCRIPTOR)
    }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code !in FIRST_CALL_TRANSACTION..LAST_CALL_TRANSACTION) return super.onTransact(code, data, reply, flags)
        data.enforceInterface(DESCRIPTOR)
        catching { dispatch(code, data) }.onFailure { Log.w(TAG, "call $code failed", it) }
        if (flags and FLAG_ONEWAY == 0) reply?.writeNoException()
        return true
    }

    private fun dispatch(code: Int, data: Parcel) {
        when (code) {
            ON_OVERVIEW_TOGGLE -> listener.onOverviewToggle()
            ON_OVERVIEW_SHOWN -> listener.onOverviewShown(data.readBoolean())
            ON_OVERVIEW_HIDDEN -> listener.onOverviewHidden(data.readBoolean(), data.readBoolean())
            ON_ACTIVE_NAV_BAR_REGION_CHANGES -> listener.onNavBarRegion(readTyped(data, Region.CREATOR))
            ON_INITIALIZE -> listener.onInitialize(readTyped(data, Bundle.CREATOR))
            ON_SYSTEM_UI_STATE_CHANGED -> listener.onSystemUiState(data.readLong(), data.readInt())
            ON_UNBIND -> answerUnbind(data.readStrongBinder())
            // Everything else (assistant, rotation, nav bar looks, split from a running app, extra
            // displays ...) is not part of Folark's Recents yet.
            else -> Unit
        }
    }

    /** System UI waits for an answer before it lets go of the launcher: give it at once. */
    private fun answerUnbind(callback: IBinder?) {
        callback ?: return
        val parcel = Parcel.obtain()
        try {
            parcel.writeInterfaceToken(REMOTE_CALLBACK)
            parcel.writeInt(0) // sendResult(null)
            callback.transact(FIRST_CALL_TRANSACTION, parcel, null, FLAG_ONEWAY)
        } finally {
            parcel.recycle()
        }
    }

    private fun <T> readTyped(data: Parcel, creator: android.os.Parcelable.Creator<T>): T? =
        if (data.readInt() != 0) creator.createFromParcel(data) else null

    companion object {
        const val DESCRIPTOR = "com.android.systemui.shared.recents.ILauncherProxy"
        private const val REMOTE_CALLBACK = "android.os.IRemoteCallback"
        private const val TAG = "FolarkQS"

        // ILauncherProxy's transaction numbers on this phone (read from Launcher3QuickStep's stub).
        const val ON_OVERVIEW_TOGGLE = 7
        const val ON_OVERVIEW_SHOWN = 8
        const val ON_OVERVIEW_HIDDEN = 9
        const val ON_ACTIVE_NAV_BAR_REGION_CHANGES = 12
        const val ON_INITIALIZE = 13
        const val ON_SYSTEM_UI_STATE_CHANGED = 17
        const val ON_UNBIND = 36
    }
}
