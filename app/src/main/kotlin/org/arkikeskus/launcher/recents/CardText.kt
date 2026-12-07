package org.arkikeskus.launcher.recents

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.util.Patterns
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.arkikeskus.launcher.R
import org.arkikeskus.launcher.model.catching

/** One line of text read from a card's picture, and where it sits in that picture (its pixels). */
internal class ReadLine(val text: String, val box: Rect)

/**
 * Reads the text in [picture] on the phone (ML Kit's Latin model, which ships inside Folark:
 * nothing is downloaded, nothing leaves the phone). Lines top to bottom; empty when there is none
 * or reading failed.
 */
internal suspend fun readCardText(picture: ImageBitmap): List<ReadLine> = withContext(Dispatchers.Default) {
    val bitmap = picture.asAndroidBitmap().let { b ->
        if (b.config == Bitmap.Config.HARDWARE) b.copy(Bitmap.Config.ARGB_8888, false) else b
    } ?: return@withContext emptyList()
    val client = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    try {
        val text = suspendCancellableCoroutine<com.google.mlkit.vision.text.Text?> { done ->
            client.process(InputImage.fromBitmap(bitmap, 0))
                .addOnSuccessListener { done.resume(it) }
                .addOnFailureListener { done.resume(null) }
        } ?: return@withContext emptyList()
        text.textBlocks.flatMap { it.lines }
            .mapNotNull { line -> line.boundingBox?.let { ReadLine(line.text, it) } }
            .sortedWith(compareBy<ReadLine> { it.box.top }.thenBy { it.box.left })
    } catch (e: Exception) {
        emptyList()
    } finally {
        catching { client.close() }
    }
}

/** The web and mail addresses in [text], as something to open. */
internal fun linksIn(text: String): List<String> {
    val found = LinkedHashSet<String>()
    val web = Patterns.WEB_URL.matcher(text)
    while (web.find()) {
        val s = web.group().trimEnd('.', ',', ')', ';', ':')
        // A bare word with a dot ("z.B") is not a link: a scheme, www. or a path makes one.
        if (s.contains("://") || s.startsWith("www.", ignoreCase = true) || (s.contains('/') && s.contains('.'))) found += s
    }
    val mail = Patterns.EMAIL_ADDRESS.matcher(text)
    while (mail.find()) found += "mailto:" + mail.group()
    return found.toList()
}

private fun linkUri(link: String): Uri =
    Uri.parse(if (link.contains("://") || link.startsWith("mailto:")) link else "https://$link")

/**
 * Text from a card: its pictures with every line read from them marked; tap lines to pick them,
 * then copy them, or open a link found in them (nothing picked: all of it). [onOpened] after a link
 * was opened (Recents leaves).
 */
@Composable
internal fun CardTextDialog(pictures: List<ImageBitmap>, onDismiss: () -> Unit, onOpened: () -> Unit) {
    val context = LocalContext.current
    var lines by remember(pictures) { mutableStateOf<List<List<ReadLine>>?>(null) }
    val picked = remember(pictures) { mutableStateListOf<Pair<Int, Int>>() }
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(pictures) { lines = pictures.map { readCardText(it) } }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.92f))
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(16.dp),
        ) {
            val read = lines
            Text(
                when {
                    read == null -> stringResource(R.string.recents_text_reading)
                    read.all { it.isEmpty() } -> stringResource(R.string.recents_text_none)
                    else -> stringResource(R.string.recents_text_hint)
                },
                color = Color.White.copy(alpha = 0.8f),
                fontSize = 14.sp,
                modifier = Modifier.padding(bottom = 12.dp),
            )
            Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                pictures.forEachIndexed { i, picture ->
                    PictureWithLines(
                        picture = picture,
                        lines = read?.getOrNull(i).orEmpty(),
                        isPicked = { j -> (i to j) in picked },
                        onLine = { j ->
                            if (!picked.remove(i to j)) picked += i to j
                            copied = false
                        },
                        modifier = Modifier.weight(1f).fillMaxSize(),
                    )
                }
            }
            if (read != null && read.any { it.isNotEmpty() }) {
                val chosen = if (picked.isEmpty()) {
                    read.flatMap { it.map { line -> line.text } }
                } else {
                    picked.sortedWith(compareBy({ it.first }, { read[it.first][it.second].box.top }))
                        .map { (i, j) -> read[i][j].text }
                }
                val text = chosen.joinToString("\n")
                val links = remember(text) { linksIn(text) }
                Row(
                    Modifier.fillMaxWidth().padding(top = 12.dp).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Chip(
                        stringResource(
                            when {
                                copied -> R.string.recents_text_copied
                                picked.isEmpty() -> R.string.recents_text_copy_all
                                else -> R.string.recents_text_copy
                            },
                        ),
                        strong = true,
                    ) {
                        copy(context, text)
                        copied = true
                    }
                    if (picked.isNotEmpty()) Chip(stringResource(R.string.recents_text_clear)) { picked.clear(); copied = false }
                    links.forEach { link ->
                        Chip("↗ " + link.removePrefix("mailto:")) {
                            val opened = catching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, linkUri(link)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            }.isSuccess
                            if (opened) onOpened()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PictureWithLines(
    picture: ImageBitmap,
    lines: List<ReadLine>,
    isPicked: (Int) -> Boolean,
    onLine: (Int) -> Unit,
    modifier: Modifier,
) {
    val accent = MaterialTheme.colorScheme.primary
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        // The picture fitted into the room there; the lines are placed with the same scale.
        val density = LocalDensity.current
        val roomW = constraints.maxWidth.toFloat()
        val roomH = constraints.maxHeight.toFloat()
        val scale = minOf(roomW / picture.width, roomH / picture.height)
        val w = picture.width * scale
        val h = picture.height * scale
        with(density) {
            Box(Modifier.size(w.toDp(), h.toDp()).clip(RoundedCornerShape(12.dp))) {
                Image(picture, contentDescription = null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
                lines.forEachIndexed { j, line ->
                    val on = isPicked(j)
                    val pad = 2.dp.toPx()
                    Box(
                        Modifier
                            .offset((line.box.left * scale - pad).toDp(), (line.box.top * scale - pad).toDp())
                            .size((line.box.width() * scale + 2 * pad).toDp(), (line.box.height() * scale + 2 * pad).toDp())
                            .clip(RoundedCornerShape(4.dp))
                            .background(if (on) accent.copy(alpha = 0.4f) else accent.copy(alpha = 0.08f))
                            .border(1.dp, accent.copy(alpha = if (on) 0.9f else 0.45f), RoundedCornerShape(4.dp))
                            .clickable { onLine(j) },
                    )
                }
            }
        }
    }
}

@Composable
private fun Chip(label: String, strong: Boolean = false, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Box(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(if (strong) scheme.primary else Color.White.copy(alpha = 0.14f))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Text(
            label,
            color = if (strong) scheme.onPrimary else Color.White,
            fontSize = 14.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(0.dp),
        )
    }
}

private fun copy(context: Context, text: String) {
    catching {
        context.getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText(context.getString(R.string.recents_text_clip_label), text))
    }
}
