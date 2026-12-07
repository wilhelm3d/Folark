package org.arkikeskus.launcher.share

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.arkikeskus.launcher.R
import org.arkikeskus.launcher.data.SplitCoordinator
import org.arkikeskus.launcher.designsystem.theme.LauncherTheme
import org.arkikeskus.launcher.model.catching

/**
 * "Open beside" in Android's share sheet (Settings ▸ Recents ▸ Split screen ▸ Share beside): the
 * person picks the app to share to, and it opens in split screen beside the app they shared from,
 * with what they shared — the photo, the link — already in it. Without a way to make a split it
 * just opens, as the share sheet would.
 *
 * Its own task (manifest), so the app shared from is the last app behind it and becomes the other
 * half. It stays alive until the split has formed: what was shared is often a content:// address
 * Folark may only pass on while this screen is open.
 */
@AndroidEntryPoint
class ShareBesideActivity : ComponentActivity() {

    @Inject lateinit var splitCoordinator: SplitCoordinator

    private class Target(val component: ComponentName, val label: String, val icon: ImageBitmap?)

    private var targets by mutableStateOf<List<Target>?>(null)
    private var working by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setBackgroundDrawable(ColorDrawable(AndroidColor.TRANSPARENT))
        if (!isShare(intent)) return finish()
        loadTargets(intent)
        setContent {
            LauncherTheme(darkTheme = true) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.45f))
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                            if (!working) finish()
                        },
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    Sheet()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (working || !isShare(intent)) return
        setIntent(intent)
        loadTargets(intent)
    }

    @androidx.compose.runtime.Composable
    private fun Sheet() {
        Column(
            Modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                // Taps on the sheet stay on it (only the dim around it closes the screen).
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { }
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(top = 20.dp, bottom = 12.dp),
        ) {
            Text(
                stringResource(R.string.share_beside_title),
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 24.dp),
            )
            Text(
                stringResource(R.string.share_beside_hint),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 14.sp,
                modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 4.dp, bottom = 12.dp),
            )
            val list = targets
            when {
                working || list == null -> Box(Modifier.fillMaxWidth().heightIn(min = 160.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                list.isEmpty() -> Text(
                    stringResource(R.string.share_beside_none),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(24.dp),
                )
                else -> LazyVerticalGrid(
                    columns = GridCells.Adaptive(88.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp).padding(horizontal = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(list, key = { it.component.flattenToShortString() }) { target ->
                        Column(
                            Modifier
                                .clip(RoundedCornerShape(16.dp))
                                .clickable { share(target.component) }
                                .padding(vertical = 10.dp, horizontal = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            target.icon?.let { Image(it, contentDescription = null, modifier = Modifier.size(48.dp)) }
                                ?: Box(Modifier.size(48.dp))
                            Text(
                                target.label,
                                color = MaterialTheme.colorScheme.onSurface,
                                fontSize = 12.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(top = 6.dp),
                            )
                        }
                    }
                }
            }
        }
    }

    /** The apps that take this share (not Folark), the ones picked here most often first. */
    private fun loadTargets(share: Intent) {
        targets = null
        lifecycleScope.launch {
            targets = withContext(Dispatchers.IO) {
                val pm = packageManager
                val query = Intent(share).setComponent(null).setPackage(null)
                val found = catching { pm.queryIntentActivities(query, PackageManager.MATCH_DEFAULT_ONLY) }.getOrNull().orEmpty()
                val counts = ShareBesideHistory.counts(this@ShareBesideActivity)
                val size = (48 * resources.displayMetrics.density).toInt()
                found
                    .filter { it.activityInfo.packageName != packageName && it.activityInfo.exported }
                    .distinctBy { it.activityInfo.packageName to it.activityInfo.name }
                    .map { info ->
                        val component = ComponentName(info.activityInfo.packageName, info.activityInfo.name)
                        Target(
                            component = component,
                            label = info.loadLabel(pm).toString(),
                            icon = catching { info.loadIcon(pm).toBitmap(size, size).asImageBitmap() }.getOrNull(),
                        )
                    }
                    .sortedWith(compareByDescending<Target> { counts[it.component.flattenToShortString()] ?: 0 }.thenBy { it.label.lowercase() })
            }
        }
    }

    /**
     * Opens what was shared in [component], beside the app it came from. The share's own grants
     * (a photo's content:// address) are passed on with it; Folark holds them only while this
     * screen is open, so it closes once the split is there (or the app opened on its own).
     */
    private fun share(component: ComponentName) {
        if (working) return
        working = true
        ShareBesideHistory.picked(this, component)
        val grants = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
        val target = Intent(intent).apply {
            setComponent(component)
            flags = (intent.flags and grants) or Intent.FLAG_ACTIVITY_NEW_TASK
            if (clipData != null || hasExtra(Intent.EXTRA_STREAM)) addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        lifecycleScope.launch {
            val pending = PendingIntent.getActivity(
                this@ShareBesideActivity, REQUEST, target,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val userId = android.os.Process.myUid() / PER_USER_RANGE
            val beside = catching { splitCoordinator.openBeside(pending, component.packageName, userId) }.getOrDefault(false)
            if (!beside) catching { startActivity(target) }
            finish()
        }
    }

    private fun isShare(intent: Intent?): Boolean =
        intent?.action == Intent.ACTION_SEND || intent?.action == Intent.ACTION_SEND_MULTIPLE

    private companion object {
        const val REQUEST = 0x5913
        const val PER_USER_RANGE = 100_000
    }
}

/** How often each app was picked in "Open beside" (most picked first next time); a small preference file. */
internal object ShareBesideHistory {
    private const val FILE = "share_beside"

    fun counts(context: android.content.Context): Map<String, Int> = catching {
        context.getSharedPreferences(FILE, 0).all.mapNotNull { (k, v) -> (v as? Int)?.let { k to it } }.toMap()
    }.getOrDefault(emptyMap())

    fun picked(context: android.content.Context, component: ComponentName) {
        catching {
            val prefs = context.getSharedPreferences(FILE, 0)
            val key = component.flattenToShortString()
            prefs.edit().putInt(key, prefs.getInt(key, 0) + 1).apply()
        }
    }
}
