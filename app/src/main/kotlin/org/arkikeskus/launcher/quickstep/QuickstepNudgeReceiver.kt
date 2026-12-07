package org.arkikeskus.launcher.quickstep

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.util.Log
import org.arkikeskus.launcher.model.catching

/**
 * After the first unlock, has System UI look for Folark's gesture service again.
 *
 * System UI decides at start-up whether the Recents app has its service, and before the first
 * unlock Folark's isn't there yet (Folark keeps its settings in storage that opens with the
 * unlock). It looks again when the Recents app's package changes, so this flips the service's
 * enabled state between "as in the manifest" and "enabled" (both mean enabled, nothing is
 * stopped): that change is enough. Only as a system app, i.e. with the folark-recents module.
 */
class QuickstepNudgeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        if (context.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM == 0) return
        catching {
            val pm = context.packageManager
            val service = ComponentName(context, QuickstepService::class.java)
            val next = if (pm.getComponentEnabledSetting(service) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
                PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
            } else {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            }
            pm.setComponentEnabledSetting(service, next, PackageManager.DONT_KILL_APP)
            Log.i("FolarkQS", "asked System UI to look for the gesture service again")
        }.onFailure { Log.w("FolarkQS", "can't nudge System UI", it) }
    }
}
