package org.arkikeskus.launcher.data

import android.content.Context
import android.content.Intent
import org.arkikeskus.launcher.model.HomeGesture
import org.arkikeskus.launcher.model.LauncherSettings
import java.io.File
import org.arkikeskus.launcher.model.catching

/**
 * Motorola's own screens that any app may open (each found in the phone's system image, exported
 * without a permission), and the wallpapers that ship with the phone. On other phones nothing
 * resolves and the callers hide their rows.
 */
object MotoLinks {
    /** Motorola Weather (the app behind Motorola's weather widgets). */
    const val WEATHER = "com.motorola.commandcenter.action.START_WEATHER_APPLICATION"
    /** Moto Styles: colours, fonts, icon shape and grid for the whole phone. */
    const val STYLES = "com.motorola.personalize.action.STYLES"
    /** Wallpaper picker for the second display (a flip's or fold's outer screen). */
    const val SECOND_SCREEN_WALLPAPER = "com.motorola.intent.action.SET_SECONDARY_WALLPAPER"
    /** Clock faces for the second display. */
    const val SECOND_SCREEN_CLOCK = "com.motorola.intent.action.SECONDARY_CLOCKFACE_PICKER"
    /** Moto gestures (chop for the torch, twist for the camera, ...). */
    const val GESTURES = "com.motorola.actions.ACTION_SETTINGS"
    /** Motorola's swipe-to-split gesture. */
    const val SWIPE_TO_SPLIT = "com.motorola.actions.swipe_to_split.SETTINGS"
    /** Motorola Mode Chooser (Ready For / Desktop / TV / Game / Video chat mode picker). */
    const val MODE_CHOOSER = "com.motorola.taskbar.action.MODE_CHOOSER"
    /** Motorola Mobile Desktop / Ready For start action. */
    const val MOBILE_DESKTOP = "com.motorola.mobiledesktop.action.START"
    /** Motorola Family Space package name. */
    const val FAMILY_SPACE_PACKAGE = "com.motorola.spaces"

    private val WALLPAPER_DIR = File("/product/wallpaper/image")

    fun intent(action: String): Intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Whether this phone has a screen for [action]. */
    fun available(context: Context, action: String): Boolean = catching {
        context.packageManager.resolveActivity(Intent(action), 0) != null
    }.getOrDefault(false)

    /** Opens [action]; false if this phone has no such screen. */
    fun open(context: Context, action: String): Boolean = catching {
        context.startActivity(intent(action))
        true
    }.getOrDefault(false)

    /** The wallpapers that came with the phone (readable pictures only). */
    fun wallpapers(): List<File> = catching {
        WALLPAPER_DIR.listFiles()
            ?.filter { it.isFile && it.canRead() && it.extension.lowercase() in PICTURE_TYPES }
            ?.sortedBy { it.name }
            .orEmpty()
    }.getOrDefault(emptyList())

    private val PICTURE_TYPES = setOf("jpg", "jpeg", "png", "webp")

    /** What each Motorola home gesture ([HomeGesture.MOTO]) opens: the first the phone has. */
    private fun gestureIntents(context: Context, gesture: HomeGesture): List<Intent> = when (gesture) {
        // Moto Note (Journal), or the older stylus notes app: a new drawing, else the notes list.
        HomeGesture.MOTO_NOTE -> listOf(
            "com.motorola.journal.DRAW_NOTE",
            "com.motorola.stylus.DRAW_NOTE",
            "com.motorola.journal.OPEN",
            "com.motorola.stylus.OPEN",
        ).map(::intent)
        HomeGesture.MOTO_VAULT -> listOf(intent("com.motorola.securevault.LAUNCH_SECURE_VAULT"))
        HomeGesture.MOTO_READY_FOR -> listOf(
            intent("com.motorola.readyfor.OPEN_READY_FOR"),
            intent(MOBILE_DESKTOP),
            intent(MODE_CHOOSER),
        )
        HomeGesture.MOTO_GAMES -> listOfNotNull(
            catching { context.packageManager.getLaunchIntentForPackage(GAME_MODE_PACKAGE) }.getOrNull()
                ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        HomeGesture.MOTO_WEATHER -> listOf(intent(WEATHER))
        HomeGesture.MOTO_STYLES -> listOf(intent(STYLES))
        else -> emptyList()
    }

    private fun resolves(context: Context, intent: Intent): Boolean = catching {
        context.packageManager.resolveActivity(intent, 0) != null
    }.getOrDefault(false)

    /** Whether this phone has what [gesture] opens (Settings offers only those). */
    fun gestureAvailable(context: Context, gesture: HomeGesture): Boolean =
        gestureIntents(context, gesture).any { resolves(context, it) }

    /** Runs a Motorola home gesture; false if the phone has nothing for it. */
    fun runGesture(context: Context, gesture: HomeGesture): Boolean {
        val target = gestureIntents(context, gesture).firstOrNull { resolves(context, it) } ?: return false
        return catching { context.startActivity(target) }.isSuccess
    }

    private const val GAME_MODE_PACKAGE = "com.motorola.gamemode"
}
