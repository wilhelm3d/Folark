package org.arkikeskus.launcher.system

import android.content.Context
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.view.SurfaceControlViewHost
import android.view.View
import android.window.InputTransferToken
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.arkikeskus.launcher.model.catching

/**
 * The wire between Folark and the island host its module keeps in System UI (`IslandHostHook`):
 * method and URI names, binder descriptors and transaction codes, and how a rectangle travels.
 * Both sides read the same constants, so a change on one side can't silently miss the other.
 *
 * How it goes:
 * 1. The module offers its host binder to Folark's provider ([METHOD_LINK], [EXTRA_HOST]) when
 *    System UI starts, after a hot reload, and whenever Folark asks for it ([ASK_URI]).
 * 2. Folark sends [PREPARE] with the display, the bounds and its own callback binder; System UI
 *    adds an empty window there and answers [HOST_READY] with that window's host token.
 * 3. Folark draws the island in its own process ([SurfaceControlViewHost]) and sends the surface
 *    with [ATTACH]; [MOVE] and [REMOVE] follow as the island changes.
 * Every call is one-way: neither process ever waits for the other.
 */
object IslandHost {
    /** Folark's provider method that takes System UI's host binder. */
    const val METHOD_LINK = "island_link"
    const val EXTRA_HOST = "host"
    const val EXTRA_VERSION = "version"
    const val EXTRA_LINKED = "linked"

    /** Raised when the wire changes in a way the other side must know about. */
    const val VERSION = 1

    /** Folark's provider (the module's `RecentsHook.STATE_AUTHORITY`). */
    private const val AUTHORITY = "org.arkikeskus.launcher.recentshook"

    /** Folark changes this to ask the module for its host binder again (Folark restarted). */
    val ASK_URI: Uri = Uri.parse("content://$AUTHORITY/island")

    const val HOST_DESCRIPTOR = "org.arkikeskus.launcher.IslandHost"
    const val CALLBACK_DESCRIPTOR = "org.arkikeskus.launcher.IslandHostCallback"

    /** Folark → System UI: add or place the window (display, bounds, callback binder). */
    const val PREPARE = IBinder.FIRST_CALL_TRANSACTION

    /** Folark → System UI: show this surface in the window (display, SurfacePackage). */
    const val ATTACH = IBinder.FIRST_CALL_TRANSACTION + 1

    /** Folark → System UI: new bounds for the window (display, bounds). */
    const val MOVE = IBinder.FIRST_CALL_TRANSACTION + 2

    /** Folark → System UI: take the window away (display). */
    const val REMOVE = IBinder.FIRST_CALL_TRANSACTION + 3

    /** System UI → Folark: the window is up; here is its input transfer token (display, token). */
    const val HOST_READY = IBinder.FIRST_CALL_TRANSACTION

    /** Writes [rect] as four ints (display pixels). */
    fun writeRect(parcel: Parcel, rect: Rect) {
        parcel.writeInt(rect.left)
        parcel.writeInt(rect.top)
        parcel.writeInt(rect.right)
        parcel.writeInt(rect.bottom)
    }

    /** Reads what [writeRect] wrote; an empty or inverted one comes back null. */
    fun readRect(parcel: Parcel): Rect? {
        val rect = Rect(parcel.readInt(), parcel.readInt(), parcel.readInt(), parcel.readInt())
        return rect.takeIf { it.width() > 0 && it.height() > 0 }
    }

    /** Whether [uid] belongs to [packageName] (each side checks who calls it). */
    fun isUid(context: Context, uid: Int, packageName: String): Boolean =
        catching { context.packageManager.getPackagesForUid(uid)?.contains(packageName) == true }.getOrDefault(false)
}

/**
 * Folark's side of the island host in System UI: what lets the island (WP7) sit above the lock
 * screen, the shade and System UI's own chips, where Folark's own windows can't go (WP0 spike:
 * only a window from System UI's process is placed there on purpose).
 *
 * Folark draws the island itself, in its own process, with a [SurfaceControlViewHost]; System UI
 * only gives it a place: one window per display, sized to the island, holding Folark's surface.
 * So the island's code exists once for all hosts, and System UI does no island work of its own.
 *
 * Main thread only for [show], [move] and [hide] (they post when called from elsewhere). Nothing
 * runs while nothing shows: no session, no binder traffic. Callers go through [SystemBridge].
 */
object SystemUiIsland {
    private const val SYSTEMUI = "com.android.systemui"

    private val main = Handler(Looper.getMainLooper())

    /** System UI's host binder, from the module's last offer; null while there is none. */
    @Volatile private var host: IBinder? = null
    private var hostDeath: IBinder.DeathRecipient? = null
    private var appContext: Context? = null

    private val linkedState = MutableStateFlow(false)

    /** Whether the module in System UI has offered a working host (the island can use it). */
    val linked: StateFlow<Boolean> = linkedState.asStateFlow()

    /** What is shown (or about to be) on each display. Main thread only. */
    private val sessions = HashMap<Int, Session>()

    /** One island surface on one display: what to draw, where, and Folark's renderer for it. */
    private class Session(val displayId: Int, var bounds: Rect, val content: (Context) -> View) {
        var renderer: SurfaceControlViewHost? = null
    }

    /**
     * System UI's answers ([IslandHost.HOST_READY]). Only System UI may call it: another app with
     * this binder could otherwise make Folark draw into a window of its own.
     */
    private val callback = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != IslandHost.HOST_READY) return super.onTransact(code, data, reply, flags)
            catching {
                data.enforceInterface(IslandHost.CALLBACK_DESCRIPTOR)
                val context = appContext ?: return@catching
                if (!IslandHost.isUid(context, Binder.getCallingUid(), SYSTEMUI)) return@catching
                val displayId = data.readInt()
                val token = data.readTypedObject(InputTransferToken.CREATOR) ?: return@catching
                main.post { catching { hostReady(displayId, token) } }
            }
            return true
        }
    }

    /**
     * The module in System UI offers its host (Folark's provider, after it checked the caller).
     * A new offer replaces the old one: System UI restarted, or a module update replaced the copy
     * there and the old windows went with it, so whatever shows is put up again in the new host.
     */
    fun link(context: Context, binder: IBinder, version: Int): Boolean {
        if (version != IslandHost.VERSION) return false
        appContext = context.applicationContext
        main.post { catching { onLinked(binder) } }
        return true
    }

    /**
     * Asks the module for its host when there is none yet (Folark started after System UI). The
     * answer comes as [link]; [linked] says when.
     */
    fun ask(context: Context) {
        appContext = context.applicationContext
        if (host != null) return
        catching { context.contentResolver.notifyChange(IslandHost.ASK_URI, null) }
    }

    /**
     * Shows [content] at [bounds] (display pixels) on [displayId] in System UI's island window, in
     * place of whatever showed there. False when there is no host now: the caller uses its own
     * window instead (accessibility or app overlay).
     */
    fun show(context: Context, displayId: Int, bounds: Rect, content: (Context) -> View): Boolean {
        appContext = context.applicationContext
        if (host == null) {
            ask(context)
            return false
        }
        onMain {
            sessions.remove(displayId)?.let { release(it) }
            val session = Session(displayId, Rect(bounds), content)
            sessions[displayId] = session
            prepare(session)
        }
        return true
    }

    /** New [bounds] for what shows on [displayId] (a grow, a fold, a rotation). */
    fun move(displayId: Int, bounds: Rect) = onMain {
        val session = sessions[displayId] ?: return@onMain
        session.bounds = Rect(bounds)
        session.renderer?.relayout(bounds.width(), bounds.height())
        send(IslandHost.MOVE) { writeInt(displayId); IslandHost.writeRect(this, bounds) }
    }

    /** Takes the island away from [displayId]; its renderer is released at once. */
    fun hide(displayId: Int) = onMain {
        val session = sessions.remove(displayId) ?: return@onMain
        release(session)
        send(IslandHost.REMOVE) { writeInt(displayId) }
    }

    private fun onLinked(binder: IBinder) {
        val old = host
        if (old === binder) return
        hostDeath?.let { death -> old?.let { catching { it.unlinkToDeath(death, 0) } } }
        val death = IBinder.DeathRecipient { main.post { onHostGone(binder) } }
        if (catching { binder.linkToDeath(death, 0) }.isFailure) return
        host = binder
        hostDeath = death
        linkedState.value = true
        // The old windows are gone with the old host: each island is put up again, freshly drawn
        // (a renderer is tied to the window it was made for).
        sessions.values.forEach { session ->
            release(session)
            prepare(session)
        }
    }

    /** System UI died (or restarted): its windows are gone; the next System UI offers again. */
    private fun onHostGone(binder: IBinder) {
        if (host !== binder) return
        host = null
        hostDeath = null
        linkedState.value = false
        sessions.values.forEach { release(it) }
    }

    private fun prepare(session: Session) {
        send(IslandHost.PREPARE) {
            writeInt(session.displayId)
            IslandHost.writeRect(this, session.bounds)
            writeStrongBinder(callback)
        }
    }

    /** System UI's window on [displayId] is up: draw the island and hand it the surface. */
    private fun hostReady(displayId: Int, token: InputTransferToken) {
        val session = sessions[displayId] ?: return
        val context = appContext ?: return
        val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(displayId) ?: return
        val displayContext = context.createDisplayContext(display)
        release(session)
        val renderer = SurfaceControlViewHost(displayContext, display, token)
        renderer.setView(session.content(displayContext), session.bounds.width(), session.bounds.height())
        session.renderer = renderer
        val surface = renderer.surfacePackage ?: return
        send(IslandHost.ATTACH) {
            writeInt(displayId)
            surface.writeToParcel(this, 0)
        }
        // The parcel carried System UI its own reference; this one is no longer needed.
        surface.release()
    }

    private fun release(session: Session) {
        session.renderer?.let { catching { it.release() } }
        session.renderer = null
    }

    /** One one-way call to System UI's host; nothing when there is none. */
    private inline fun send(code: Int, write: Parcel.() -> Unit) {
        val binder = host ?: return
        val data = Parcel.obtain()
        try {
            data.writeInterfaceToken(IslandHost.HOST_DESCRIPTOR)
            data.write()
            catching { binder.transact(code, data, null, IBinder.FLAG_ONEWAY) }
        } finally {
            data.recycle()
        }
    }

    private inline fun onMain(crossinline block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) catching { block() } else main.post { catching { block() } }
    }
}
