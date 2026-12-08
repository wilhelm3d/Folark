package org.arkikeskus.launcher.xposed

import android.content.Context
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import org.arkikeskus.launcher.model.catching

/**
 * The one binder between the module and Folark (WP3): every call the module makes into Folark
 * (split answers and events, the unlock, the settings the hooks read, the shade's dock, the
 * self-test, the island link) goes over it, instead of each being a provider call of its own.
 *
 * Why: a provider call from System UI first asks the system for Folark's provider (a call into
 * the activity manager, which may take its lock) and lets go of it after, on every call. Over the
 * binder a call is one transaction straight to Folark. The provider stays the door: the module's
 * first call goes through it ([METHOD_LINK]), which also starts Folark when it isn't running, and
 * hands out the binder; when Folark dies the module goes through the door again.
 *
 * The calls themselves don't change: method name, argument and a [Bundle] each way, answered by
 * the provider's own handlers ([RecentsHookState]), so the binder and the provider can't drift
 * apart, and a module copy from before (legacy API, until System UI restarts) still works.
 */
internal object FolarkLink {
    /** Folark's provider method that hands out its binder (to the module's packages only). */
    const val METHOD_LINK = "folark_link"
    const val EXTRA_BINDER = "binder"
    const val EXTRA_VERSION = "version"

    /** Raised when the transaction below changes. */
    const val VERSION = 1

    const val DESCRIPTOR = "org.arkikeskus.launcher.FolarkLink"

    /** One call: method, argument, extras in; the answer [Bundle] (or null) out. */
    const val CALL = IBinder.FIRST_CALL_TRANSACTION

    /** Writes one [CALL]'s request. */
    fun writeCall(data: Parcel, method: String, arg: String?, extras: Bundle?) {
        data.writeInterfaceToken(DESCRIPTOR)
        data.writeString(method)
        data.writeString(arg)
        data.writeBundle(extras)
    }
}

/**
 * Who calls one of Folark's handlers: the provider's calling package, or every package of a
 * binder caller's uid (System UI's uid is shared by a few system packages, all equally trusted).
 */
internal class Caller(private val packages: Set<String>) {
    /** True when System UI calls (the module's System UI side). */
    val isSystemUi: Boolean get() = RecentsHook.SYSTEMUI in packages

    /** True when one of the caller's packages is in [allowed]. */
    fun isAnyOf(allowed: Set<String>): Boolean = packages.any { it in allowed }

    companion object {
        /** The packages behind [uid]; none when the package manager doesn't know it. */
        fun ofUid(context: Context, uid: Int): Caller = Caller(
            catching { context.packageManager.getPackagesForUid(uid)?.toSet() }.getOrNull().orEmpty(),
        )
    }
}

/**
 * Folark's end of [FolarkLink]: reads each call and hands it to [answer] with the caller's uid,
 * which checks it like the provider does. Runs on Folark's binder threads, like provider calls.
 */
internal class FolarkLinkBinder(
    private val answer: (uid: Int, method: String, arg: String?, extras: Bundle?) -> Bundle?,
) : Binder() {
    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code != FolarkLink.CALL) return super.onTransact(code, data, reply, flags)
        val result = catching {
            data.enforceInterface(FolarkLink.DESCRIPTOR)
            val method = data.readString() ?: return@catching null
            val arg = data.readString()
            val extras = data.readBundle(FolarkLinkBinder::class.java.classLoader)
            answer(getCallingUid(), method, arg, extras)
        }.getOrNull()
        reply?.writeBundle(result)
        return true
    }
}
