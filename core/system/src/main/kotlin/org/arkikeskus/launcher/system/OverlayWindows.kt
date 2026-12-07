package org.arkikeskus.launcher.system

import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Display
import android.view.WindowManager
import org.arkikeskus.launcher.model.catching

/** Where Folark's always-on-top windows (taskbar, later the island) live. */
enum class OverlayHost(val windowType: Int) {
    /**
     * Ordinary application overlay windows in Folark's own process ("Display over other apps").
     * Preferred: no accessibility service needed, and while they show Android keeps the process
     * perceptible, so no foreground service either.
     */
    APP_OVERLAY(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY),

    /** Accessibility overlay windows of Folark's accessibility service: the fallback without that permission. */
    ACCESSIBILITY(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY),
}

/**
 * Something that draws in overlay windows: the taskbar, later the island. [OverlayWindows] hands it
 * the context to make its windows from, and takes it back when the host changes.
 */
interface OverlayClient {
    /** Start: make windows of [host]'s type from [windowContext]. Main thread. */
    fun attach(windowContext: Context, host: OverlayHost)

    /** Stop and remove every window (the host is going away or changing). Main thread. */
    fun detach()

    /** A fold, unfold or rotation reached the host's context. Main thread. */
    fun onConfigurationChanged(host: OverlayHost)
}

/**
 * The one host manager for Folark's overlay windows. Before, the taskbar decided alone between its
 * own overlay windows and the accessibility service's; the island needs the same choice, and two
 * owners would put up two sets of windows. Here:
 *
 * - [refresh] picks the host: [OverlayHost.APP_OVERLAY] when Folark may display over other apps,
 *   else [OverlayHost.ACCESSIBILITY] while the service is connected, else none.
 * - On a change every client is [OverlayClient.detach]ed from the old host first, then attached to
 *   the new one, so there are never two copies of a window.
 * - Fold and unfold reach the clients through the host context's configuration callbacks.
 *
 * Main thread only (calls from elsewhere are posted). Process-wide on purpose: Android creates the
 * accessibility service outside any object graph, and only one set of windows may exist.
 */
object OverlayWindows {
    private val main = Handler(Looper.getMainLooper())
    private val clients = LinkedHashMap<String, OverlayClient>()

    /** The host in use now; null when no client can show. */
    @Volatile
    var host: OverlayHost? = null
        private set

    private var hostContext: Context? = null
    private var overlayCallbacks: ComponentCallbacks? = null
    private var accessibilityContext: Context? = null

    /** Folark may display over other apps. */
    fun canUseOverlay(context: Context): Boolean = catching { Settings.canDrawOverlays(context) }.getOrDefault(false)

    /** Adds [client] under [key] (one per key) and attaches it to the current host, if any. */
    fun register(key: String, client: OverlayClient) = onMain {
        if (clients[key] === client) return@onMain
        clients.remove(key)?.let { old -> if (host != null) old.detach() }
        clients[key] = client
        val h = host
        val c = hostContext
        if (h != null && c != null) client.attach(c, h)
    }

    /** Picks the host again (the overlay permission may have been given or taken). */
    fun refresh(context: Context) {
        val app = context.applicationContext
        onMain {
            val want = when {
                canUseOverlay(app) -> OverlayHost.APP_OVERLAY
                accessibilityContext != null -> OverlayHost.ACCESSIBILITY
                else -> null
            }
            if (want == host) return@onMain
            switchTo(want, app)
        }
    }

    /** The accessibility service connected: it can host when the overlay can't. */
    fun onAccessibilityConnected(service: Context) = onMain {
        accessibilityContext = service
        refresh(service)
    }

    /** The accessibility service went away: its windows go with it. */
    fun onAccessibilityGone(service: Context) = onMain {
        if (accessibilityContext !== service) return@onMain
        if (host == OverlayHost.ACCESSIBILITY) switchTo(null, service.applicationContext)
        accessibilityContext = null
    }

    /** The accessibility service's configuration changed (its context hosts the windows). */
    fun onAccessibilityConfigurationChanged() = onMain {
        if (host == OverlayHost.ACCESSIBILITY) clients.values.forEach { it.onConfigurationChanged(OverlayHost.ACCESSIBILITY) }
    }

    private fun switchTo(want: OverlayHost?, app: Context) {
        val old = host
        if (old != null) {
            clients.values.forEach { catching { it.detach() } }
            if (old == OverlayHost.APP_OVERLAY) {
                overlayCallbacks?.let { cb -> catching { hostContext?.unregisterComponentCallbacks(cb) } }
                overlayCallbacks = null
            }
        }
        host = null
        hostContext = null
        val context = when (want) {
            OverlayHost.APP_OVERLAY -> overlayContext(app) ?: return
            OverlayHost.ACCESSIBILITY -> accessibilityContext ?: return
            null -> return
        }
        host = want
        hostContext = context
        clients.values.forEach { client -> catching { client.attach(context, want) } }
    }

    /** A window context for application overlays on the default display, with fold/unfold callbacks. */
    private fun overlayContext(app: Context): Context? {
        val windowContext = catching {
            val display = app.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
                ?: return@catching null
            app.createDisplayContext(display).createWindowContext(OverlayHost.APP_OVERLAY.windowType, null)
        }.getOrNull() ?: return null
        val callbacks = object : ComponentCallbacks {
            override fun onConfigurationChanged(newConfig: Configuration) {
                if (host == OverlayHost.APP_OVERLAY) clients.values.forEach { it.onConfigurationChanged(OverlayHost.APP_OVERLAY) }
            }

            @Deprecated("Required by ComponentCallbacks")
            override fun onLowMemory() = Unit
        }
        catching { windowContext.registerComponentCallbacks(callbacks) }
        overlayCallbacks = callbacks
        return windowContext
    }

    private inline fun onMain(crossinline block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post { block() }
    }
}
