package org.arkikeskus.launcher.recents

import android.content.ComponentName
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import org.arkikeskus.launcher.model.catching

/**
 * What an app's media session is playing, for the live strip on its Recents card: the cover, the
 * title and artist, and where playback was at [updatedAt] (elapsed realtime), moving at [speed]
 * while [playing], so the card can work out the position for every frame without asking again.
 */
@Immutable
internal class RecentsMedia(
    val title: String,
    val artist: String?,
    val art: ImageBitmap?,
    val durationMs: Long,
    val positionMs: Long,
    val updatedAt: Long,
    val speed: Float,
    val playing: Boolean,
) {
    /** Where playback is at [now] (elapsed realtime), within the track. */
    fun positionAt(now: Long): Long {
        if (!playing || durationMs <= 0) return positionMs.coerceAtLeast(0)
        return (positionMs + ((now - updatedAt) * speed).toLong()).coerceIn(0, durationMs)
    }
}

/**
 * Active media sessions, read through the notification-listener grant Folark already uses, so a
 * Recents card can show a speaker badge for an app that is playing and pause/resume just that app,
 * and (Settings ▸ Recents ▸ Live media on cards) what it plays.
 *
 * Android offers no public per-UID stream mute, so "mute this app" is the app's own media session
 * paused (and "unmute" is play) — the one per-app audio control there is. Apps without a media
 * session (no badge) can't be controlled this way.
 *
 * An app in the background isn't drawn, so its card picture can't move; what plays comes from its
 * media session instead, which stays current.
 */
internal class RecentsAudio {
    /** package name -> is it playing right now; a package is "active" (has a session) when it is a key. */
    var state by mutableStateOf<Map<String, Boolean>>(emptyMap())
        private set

    /** package name -> what its session plays (only packages with a title). */
    var media by mutableStateOf<Map<String, RecentsMedia>>(emptyMap())
        private set

    private var controllers: Map<String, MediaController> = emptyMap()

    /** Covers already turned into ImageBitmaps (the same bitmap comes back on every update). */
    private val arts = HashMap<Bitmap, ImageBitmap>()

    fun active(packageName: String): Boolean = packageName in state
    fun playing(packageName: String): Boolean = state[packageName] == true

    fun toggle(packageName: String) {
        val controller = controllers[packageName] ?: return
        if (playing(packageName)) catching { controller.transportControls.pause() }
        else catching { controller.transportControls.play() }
    }

    internal fun refresh(list: List<MediaController>) {
        controllers = list.associateBy { it.packageName.orEmpty() }.filterKeys { it.isNotEmpty() }
        state = controllers.mapValues { (_, c) -> c.playbackState?.state == PlaybackState.STATE_PLAYING }
        val bitmaps = HashSet<Bitmap>()
        media = controllers.mapNotNull { (pkg, c) -> catching { describe(c, bitmaps) }.getOrNull()?.let { pkg to it } }.toMap()
        arts.keys.retainAll(bitmaps)
    }

    private fun describe(c: MediaController, used: MutableSet<Bitmap>): RecentsMedia? {
        val meta = c.metadata ?: return null
        val title = meta.getText(MediaMetadata.METADATA_KEY_TITLE)?.toString()?.takeIf { it.isNotBlank() }
            ?: meta.getText(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)?.toString()?.takeIf { it.isNotBlank() }
            ?: return null
        val artist = (meta.getText(MediaMetadata.METADATA_KEY_ARTIST) ?: meta.getText(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE))
            ?.toString()?.takeIf { it.isNotBlank() }
        val bitmap = meta.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: meta.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: meta.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        val art = bitmap?.takeIf { !it.isRecycled }?.let { b -> used += b; arts.getOrPut(b) { b.asImageBitmap() } }
        val playback = c.playbackState
        return RecentsMedia(
            title = title,
            artist = artist,
            art = art,
            durationMs = meta.getLong(MediaMetadata.METADATA_KEY_DURATION),
            positionMs = playback?.position ?: 0L,
            updatedAt = playback?.lastPositionUpdateTime?.takeIf { it > 0 } ?: SystemClock.elapsedRealtime(),
            speed = playback?.playbackSpeed ?: 1f,
            playing = playback?.state == PlaybackState.STATE_PLAYING,
        )
    }
}

@Composable
internal fun rememberRecentsAudio(enabled: Boolean): RecentsAudio {
    val context = LocalContext.current
    val audio = remember { RecentsAudio() }
    DisposableEffect(enabled) {
        if (!enabled) {
            audio.refresh(emptyList())
            return@DisposableEffect onDispose { }
        }
        val manager = context.getSystemService(MediaSessionManager::class.java)
        val component = ComponentName(context.packageName, LISTENER_CLASS)
        val callbacks = mutableListOf<Pair<MediaController, MediaController.Callback>>()
        fun watch(list: List<MediaController>?) {
            callbacks.forEach { (c, cb) -> catching { c.unregisterCallback(cb) } }
            callbacks.clear()
            val ctrls = list.orEmpty()
            ctrls.forEach { c ->
                val cb = object : MediaController.Callback() {
                    override fun onPlaybackStateChanged(s: PlaybackState?) = audio.refresh(ctrls)
                    override fun onMetadataChanged(metadata: MediaMetadata?) = audio.refresh(ctrls)
                    override fun onSessionDestroyed() = audio.refresh(ctrls)
                }
                catching { c.registerCallback(cb) }
                callbacks += c to cb
            }
            audio.refresh(ctrls)
        }
        val listener = MediaSessionManager.OnActiveSessionsChangedListener { watch(it) }
        // Needs the notification-listener grant; without it getActiveSessions throws and no badge shows.
        val ok = catching {
            manager?.addOnActiveSessionsChangedListener(listener, component)
            watch(manager?.getActiveSessions(component))
            true
        }.getOrDefault(false)
        onDispose {
            if (ok) catching { manager?.removeOnActiveSessionsChangedListener(listener) }
            callbacks.forEach { (c, cb) -> catching { c.unregisterCallback(cb) } }
            callbacks.clear()
        }
    }
    return audio
}

private const val LISTENER_CLASS = "org.arkikeskus.launcher.notifications.NotificationDotListenerService"
