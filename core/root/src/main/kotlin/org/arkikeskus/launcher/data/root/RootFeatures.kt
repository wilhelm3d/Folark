package org.arkikeskus.launcher.data.root

import org.arkikeskus.launcher.model.LauncherSettings
import org.arkikeskus.launcher.model.RootMode

/**
 * Settings ▸ Root, as plain values any part of Folark can read without waiting (the taskbar, the
 * accessibility service, the home gestures). Kept up to date from the settings by the app.
 * Process-wide on purpose: Android creates the accessibility service and the grant check runs in
 * onResume, and none of them can wait for DataStore; the app's settings stream is the one writer.
 */
object RootFeatures {
    @Volatile var lockMode: RootMode = RootMode.FALLBACK
        private set
    @Volatile var recentsMode: RootMode = RootMode.FALLBACK
        private set
    @Volatile var shadeMode: RootMode = RootMode.FALLBACK
        private set
    @Volatile var keep: Set<String> = emptySet()
        private set

    fun update(s: LauncherSettings) {
        RootShell.enabled = s.root.enabled
        lockMode = s.root.lockMode
        recentsMode = s.root.recentsMode
        shadeMode = s.root.shadeMode
        keep = if (!s.root.enabled) emptySet() else buildSet {
            if (s.root.keepDump) add(RootGrants.DUMP)
            if (s.root.keepUsage) add(RootGrants.USAGE)
            if (s.root.keepSecureSettings) add(RootGrants.SECURE_SETTINGS)
            if (s.root.keepNotifications) add(RootGrants.NOTIFICATIONS)
            if (s.root.keepAccessibility) add(RootGrants.ACCESSIBILITY)
            if (s.root.keepWidgets) add(RootGrants.WIDGETS)
        }
    }
}

