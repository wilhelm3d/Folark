package org.arkikeskus.launcher.xposed

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import android.os.SystemClock
import android.os.UserManager
import org.arkikeskus.launcher.data.SplitEvents
import org.arkikeskus.launcher.data.SplitThree
import java.util.concurrent.Executors
import org.arkikeskus.launcher.model.catching

/**
 * The module's one way into Folark ([call], over [FolarkLink]'s binder once linked), used by every
 * hook in System UI and the launcher. Also what SplitThreeHook tells Folark from inside System UI:
 * the answer to each request, and split changes gathered for a moment and sent together. All of
 * that goes out in order and off WM Shell's own thread ([outbox]).
 */
internal object ToFolark {
    /** How long split events gather before they go to Folark together. */
    private const val EVENT_BATCH_MS = 24L

    /** How long calls go through the provider after linking to Folark failed. */
    private const val LINK_RETRY_MS = 5_000L

    /** Folark's provider: the door to the binder, and the fallback. */
    private val STATE_URI: Uri = Uri.parse("content://${RecentsHook.STATE_AUTHORITY}")

    /**
     * Everything sent to Folark goes out here, in order and off WM Shell's thread.
     * Recreated by [reset] on each hook install so a reload never leaves a stale executor thread
     * alive in the system_server process.
     */
    @Volatile var outbox = Executors.newSingleThreadScheduledExecutor()
        private set

    /**
     * Shuts the current outbox down and starts a fresh one. Called by [SplitThreeHook.install]
     * before re-hooking so a hook reload (LSPosed module update, SystemUI restart) doesn't leave
     * the old executor's thread alive.
     */
    fun reset() {
        outbox.shutdown()
        outbox = Executors.newSingleThreadScheduledExecutor()
    }

    init {
        // A hot reload: the old copy's outbox ends, with whatever it still had to retry (the
        // self-test and build reports); the new copy sends its own. Its link to Folark goes too;
        // the new copy links on its first call.
        Generation.onStop {
            outbox.shutdownNow()
            unlink()
            stopWaitingForUnlock()
        }
    }

    // ------------------------------------------------------------------ the one binder to Folark

    /** Folark's binder ([FolarkLink]) once linked; null before that and after Folark died. */
    @Volatile private var folark: IBinder? = null
    private var folarkDeath: IBinder.DeathRecipient? = null

    /** When linking last failed (uptime ms): Folark is unreachable for a moment after a boot. */
    @Volatile private var linkFailedAt = Long.MIN_VALUE / 2
    private val linkLock = Any()

    /**
     * Calls Folark's [method] (one of the provider's methods, [RecentsHookState]) and returns its
     * answer. Over Folark's binder once linked (linked on the first call); through the provider
     * when there is no link (Folark not running yet, or an older Folark), which also starts Folark.
     * Blocking: only off System UI's and the launcher's own threads. Throws only as the provider
     * call does; callers keep their `catching`.
     */
    fun call(context: Context, method: String, arg: String? = null, extras: Bundle? = null): Bundle? {
        val binder = folark ?: link(context)
        if (binder != null) {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                FolarkLink.writeCall(data, method, arg, extras)
                val answered = catching { binder.transact(FolarkLink.CALL, data, reply, 0) }.getOrDefault(false)
                if (answered) return catching { reply.readBundle(ToFolark::class.java.classLoader) }.getOrNull()
            } finally {
                data.recycle()
                reply.recycle()
            }
            // Folark died during the call (or the binder is from an older Folark): through the door.
            drop(binder)
        }
        return context.contentResolver.call(STATE_URI, method, arg, extras)
    }

    /**
     * Asks Folark's provider for its binder and keeps it until Folark dies. One link at a time;
     * after a failed one, calls go through the provider for [LINK_RETRY_MS] before trying again.
     */
    private fun link(context: Context): IBinder? = synchronized(linkLock) {
        folark?.let { return it }
        if (SystemClock.uptimeMillis() - linkFailedAt < LINK_RETRY_MS) return null
        val answer = catching { context.contentResolver.call(STATE_URI, FolarkLink.METHOD_LINK, null, null) }.getOrNull()
        val binder = answer?.takeIf { it.getInt(FolarkLink.EXTRA_VERSION) == FolarkLink.VERSION }?.getBinder(FolarkLink.EXTRA_BINDER)
        val death = IBinder.DeathRecipient { binder?.let { drop(it) } }
        if (binder == null || catching { binder.linkToDeath(death, 0) }.isFailure) {
            linkFailedAt = SystemClock.uptimeMillis()
            return null
        }
        folark = binder
        folarkDeath = death
        binder
    }

    /** Forgets [binder] if it is the current link (Folark died; the next call links again). */
    private fun drop(binder: IBinder) {
        synchronized(linkLock) {
            if (folark !== binder) return
            folarkDeath?.let { d -> catching { binder.unlinkToDeath(d, 0) } }
            folark = null
            folarkDeath = null
        }
    }

    private fun unlink() {
        folark?.let { drop(it) }
    }

    // ------------------------------------------------------------------ after the first unlock

    /** Reports waiting for the phone's first unlock ([whenUnlocked]), and the receiver that waits. */
    private val unlockWaiters = ArrayList<(waited: Boolean) -> Unit>()
    private var unlockReceiver: BroadcastReceiver? = null
    private var unlockContext: Context? = null

    /**
     * Runs [action] now if this user's storage is open, else once it opens (the first unlock after
     * a boot). Folark's data is locked until then, so it can't start and every call to it fails:
     * a report sent before that is lost, and trying every few seconds while the phone lies locked
     * only wakes System UI for nothing. [action] learns whether it waited (what was sent before
     * then got lost); it runs on the main thread when it waited, so it should only hand work to
     * [outbox].
     */
    fun whenUnlocked(context: Context, action: (waited: Boolean) -> Unit) {
        if (unlocked(context)) return action(false)
        val listening = synchronized(unlockWaiters) {
            unlockWaiters += action
            if (unlockReceiver == null) {
                val receiver = object : BroadcastReceiver() {
                    override fun onReceive(c: Context, intent: Intent) = onUnlocked()
                }
                // A system broadcast: not exported still lets the system deliver it.
                val registered = catching {
                    context.registerReceiver(receiver, IntentFilter(Intent.ACTION_USER_UNLOCKED), Context.RECEIVER_NOT_EXPORTED)
                }.isSuccess
                if (registered) {
                    unlockReceiver = receiver
                    unlockContext = context
                }
            }
            unlockReceiver != null
        }
        // Unlocked between the check and the registration (or no receiver): don't wait for nothing.
        if (!listening || unlocked(context)) onUnlocked()
    }

    /** The storage is open: runs what waited, once, and stops listening. */
    private fun onUnlocked() {
        val actions = synchronized(unlockWaiters) {
            stopWaitingForUnlock()
            ArrayList(unlockWaiters).also { unlockWaiters.clear() }
        }
        actions.forEach { catching { it(true) } }
    }

    /** Unregisters the unlock receiver (also on a hot reload: the new copy waits for itself). */
    private fun stopWaitingForUnlock() {
        synchronized(unlockWaiters) {
            val receiver = unlockReceiver ?: return
            unlockContext?.let { c -> catching { c.unregisterReceiver(receiver) } }
            unlockReceiver = null
            unlockContext = null
        }
    }

    /** This user's credential-protected storage is open (true when that can't be told). */
    private fun unlocked(context: Context): Boolean =
        catching { context.getSystemService(UserManager::class.java)?.isUserUnlocked ?: true }.getOrDefault(true)

    /** Split events waiting to go to Folark together (E4: a three-app start fires about six). */
    private val pendingEvents = ArrayList<Bundle>()
    private var flushQueued = false
    /** SplitThreeHook's log, for an answer that didn't arrive. */
    @Volatile var log: (String) -> Unit = {}

    /** Passes a split change on to Folark (its RecentsHookState), off WM Shell's thread. */
    fun send(context: Context, extras: Bundle) {
        synchronized(pendingEvents) {
            pendingEvents += extras
            if (flushQueued) return
            flushQueued = true
        }
        outbox.schedule({ flush(context) }, EVENT_BATCH_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    /** Everything [send] collected in the last [EVENT_BATCH_MS], in order, in one call. */
    private fun flush(context: Context) {
        val batch = synchronized(pendingEvents) {
            flushQueued = false
            ArrayList(pendingEvents).also { pendingEvents.clear() }
        }
        if (batch.isEmpty()) return
        val extras = if (batch.size == 1) batch[0] else Bundle().apply { putParcelableArrayList(SplitEvents.EXTRA_BATCH, batch) }
        catching {
            call(context, SplitEvents.METHOD_EVENT, null, extras)
        }
    }

    fun reply(context: Context, request: String, ok: Boolean, value: Int? = null, detail: String? = null) {
        // On the same ordered outbox the events use: one thread, answers never race each other.
        outbox.execute {
            catching {
                call(
                    context, SplitThree.METHOD_RESULT, request,
                    Bundle().apply {
                        putBoolean(SplitThree.EXTRA_OK, ok)
                        if (value != null) putInt(SplitThree.EXTRA_VALUE, value)
                        if (detail != null) putString(SplitThree.EXTRA_DETAIL, detail)
                    },
                )
            }.onFailure { log("split hook: answer for $request didn't reach Folark: $it") }
        }
    }
}
