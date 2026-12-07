package org.arkikeskus.launcher.feature.home.taskbar

import android.view.View
import android.widget.ImageView
import android.widget.TextView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.arkikeskus.launcher.model.AppItem
import org.arkikeskus.launcher.model.catching

// Icons for the bar, loaded off the main thread. Split out of AppTaskbar.kt; extension functions on
// [AppTaskbar] (the cache itself stays with the bar, in [AppTaskbar.iconCache]).

/**
 * The pinned apps' icons loaded together in the background before the bar needs them (E24),
 * instead of one by one as each icon view asks.
 */
internal fun AppTaskbar.preloadIcons(s: TaskbarSetup) {
    val missing = s.pinned.filter { iconCache[it.key] == null }
    if (missing.isEmpty()) return
    scope.launch {
        val loaded = withContext(Dispatchers.IO) { missing.mapNotNull { app -> loadIcon(app, s)?.let { app.key to it } } }
        loaded.forEach { (key, drawable) -> if (iconCache[key] == null) iconCache[key] = drawable }
    }
}

/** Puts [app]'s launcher icon into [view], from the cache or loaded in the background. */
internal fun AppTaskbar.setIconInto(view: ImageView, app: AppItem, s: TaskbarSetup) {
    val cached = iconCache[app.key]
    if (cached != null) {
        view.setImageDrawable(cached)
        return
    }
    scope.launch {
        val drawable = withContext(Dispatchers.IO) { loadIcon(app, s) }
        if (drawable != null) {
            iconCache[app.key] = drawable
            view.setImageDrawable(drawable)
        }
    }
}

internal fun AppTaskbar.resetIcon(view: View, hint: TextView) {
    view.animate().cancel()
    view.translationX = 0f; view.translationY = 0f; view.scaleX = 1f; view.scaleY = 1f
    view.alpha = 1f
    hint.visibility = View.GONE
    ghostEnd()
}
