package org.arkikeskus.launcher.feature.home.widgets

import org.arkikeskus.launcher.data.PendingIntents
import org.arkikeskus.launcher.feature.home.MinuteTicker
import org.arkikeskus.launcher.feature.home.R
import android.Manifest
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.widget.Toast
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import kotlinx.coroutines.flow.flatMapLatest
import org.arkikeskus.launcher.model.ScreenType
import org.arkikeskus.launcher.ui.component.LocalScreenType
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.arkikeskus.launcher.data.AppRepository
import org.arkikeskus.launcher.data.NotificationBadgeRepository
import org.arkikeskus.launcher.data.NotificationWidgetLayout
import org.arkikeskus.launcher.data.PeopleGrouping
import org.arkikeskus.launcher.data.PersonEventKind
import org.arkikeskus.launcher.data.PersonTileState
import org.arkikeskus.launcher.data.PinnedPerson
import org.arkikeskus.launcher.data.SettingsRepository
import org.arkikeskus.launcher.data.search.ContactDataSource
import org.arkikeskus.launcher.data.search.PermissionChecker
import org.arkikeskus.launcher.data.search.RawContact
import org.arkikeskus.launcher.model.AppItem
import org.arkikeskus.launcher.model.PeoplePrivacy
import org.arkikeskus.launcher.ui.IconMenuItem
import org.arkikeskus.launcher.ui.IconMenuPopup
import org.arkikeskus.launcher.ui.LauncherIcons
import org.arkikeskus.launcher.ui.component.AppIcon
import org.arkikeskus.launcher.ui.component.ContactAvatar
import org.arkikeskus.launcher.ui.component.NotificationBadge
import javax.inject.Inject
import java.util.Date
import kotlin.math.abs
import org.arkikeskus.launcher.model.catching

// The People widget's pieces: one person's tile, the avatar, and the all-people, link and reply dialogs.

@Composable
internal fun HintCard(text: String, interaction: MutableInteractionSource, onClick: (() -> Unit)?) {
    Text(
        text = text,
        color = widgetContentColor().copy(alpha = 0.85f),
        fontSize = 14.sp,
        textAlign = TextAlign.Center,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .background(widgetSurfaceColor(), RoundedCornerShape(24.dp))
            .border(1.dp, Color.White.copy(alpha = 0.2f), RoundedCornerShape(24.dp))
            .then(
                if (onClick != null) Modifier.clickable(interactionSource = interaction, indication = null, onClick = onClick)
                else Modifier,
            )
            .padding(horizontal = 16.dp, vertical = 10.dp),
    )
}

/** 1 = full color (fresh), sliding to [FADED_STRENGTH] over [FADE_MS]; never 0 while unread. */
internal fun freshness(ageMs: Long): Float {
    if (ageMs <= FRESH_MS) return 1f
    val t = ((ageMs - FRESH_MS).toFloat() / (FADE_MS - FRESH_MS)).coerceIn(0f, 1f)
    return 1f - (1f - FADED_STRENGTH) * t
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PersonTile(
    tile: PeopleWidgetViewModel.Tile,
    privacy: PeoplePrivacy,
    now: Long,
    wide: Boolean,
    onOpen: () -> Unit,
    onDismiss: () -> Unit,
    onLongPress: (IntOffset) -> Unit,
    interaction: MutableInteractionSource,
    modifier: Modifier = Modifier,
) {
    val quietBg = widgetSurfaceColor()
    val quietFg = widgetContentColor()
    val liveBg = MaterialTheme.colorScheme.primaryContainer
    val liveFg = MaterialTheme.colorScheme.onPrimaryContainer
    // A tile whose messages wait for the batch stays quiet-colored: nothing is asking for you yet.
    val strength = if (tile.hasContent && !tile.held) freshness(now - tile.postTime) else 0f
    val bg by animateColorAsState(lerp(quietBg, liveBg, strength), label = "tileBg")
    val fg by animateColorAsState(lerp(quietFg, liveFg, strength), label = "tileFg")
    val shape = RoundedCornerShape(20.dp)
    // An old-but-unread tile keeps a thin border in the full color, so "pale" still reads as "new".
    val outlined = tile.hasContent && strength < 0.6f
    val borderModifier = if (outlined) {
        Modifier.border(1.5.dp, liveBg, shape)
    } else {
        Modifier.border(1.dp, Color.White.copy(alpha = 0.2f), shape)
    }

    val offsetX = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    // The drag detector is keyed on the person, not on the notifications behind the tile, so it
    // must read the latest dismiss action rather than the one captured when the gesture started.
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val swipeable = tile.hasContent && !tile.held
    var center by remember { mutableStateOf(IntOffset.Zero) }
    var widthPx by remember { mutableStateOf(1f) }

    Box(
        modifier = modifier
            .onGloballyPositioned { c ->
                val pos = c.positionInRoot()
                widthPx = c.size.width.toFloat().coerceAtLeast(1f)
                center = IntOffset((pos.x + c.size.width / 2f).toInt(), (pos.y + c.size.height / 2f).toInt())
            }
            .graphicsLayer {
                translationX = offsetX.value
                alpha = 1f - (abs(offsetX.value) / widthPx).coerceIn(0f, 0.6f)
            }
            .then(
                if (swipeable) Modifier.pointerInput(tile.key) {
                    // Sideways = dismiss; the page swipe still works from quiet tiles and the gaps.
                    detectHorizontalDragGestures(
                        onDragEnd = {
                            scope.launch {
                                if (abs(offsetX.value) > widthPx * 0.45f) {
                                    offsetX.animateTo(if (offsetX.value > 0) widthPx else -widthPx)
                                    currentOnDismiss()
                                    offsetX.snapTo(0f)
                                } else {
                                    offsetX.animateTo(0f)
                                }
                            }
                        },
                        onDragCancel = { scope.launch { offsetX.animateTo(0f) } },
                    ) { change, dx ->
                        change.consume()
                        scope.launch { offsetX.snapTo(offsetX.value + dx) }
                    }
                } else Modifier,
            )
            .clip(shape)
            .background(bg)
            .then(borderModifier)
            .combinedClickable(
                interactionSource = interaction, indication = null,
                onClick = onOpen, onLongClick = { onLongPress(center) },
            )
            .padding(10.dp),
    ) {
        val hideName = tile.hidesName(privacy)
        val shownName = tile.shownName(privacy)
        if (!wide) {
            // Quiet (or squeezed) tile: avatar over the name, centered.
            Column(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Box(contentAlignment = Alignment.TopEnd) {
                    Avatar(tile, hideName, 32.dp)
                    NotificationBadge(count = tile.count, showCount = true, scale = 0.9f)
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = shownName, color = fg, fontSize = 12.sp, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                )
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Avatar(tile, hideName, 26.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = shownName, color = fg, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                    )
                    NotificationBadge(count = tile.count, showCount = true, scale = 0.9f)
                }
                Spacer(Modifier.height(4.dp))
                val appTitle = tile.shownTitle(privacy)
                Column(Modifier.weight(1f)) {
                    if (appTitle != null) {
                        Text(
                            text = appTitle, color = fg, fontSize = 13.sp, lineHeight = 17.sp,
                            fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        text = previewText(tile, privacy),
                        color = fg.copy(alpha = 0.9f),
                        fontSize = 13.sp,
                        lineHeight = 17.sp,
                        maxLines = if (appTitle != null) 1 else 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = tileTimeLabel(tile, now),
                    color = fg.copy(alpha = 0.7f),
                    fontSize = 12.sp,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
internal fun Avatar(tile: PeopleWidgetViewModel.Tile, anonymous: Boolean, size: Dp) {
    val app = tile.app
    val isMail = tile.live?.newest?.kind == PersonEventKind.EMAIL
    if (tile.isApp && app != null) {
        AppIcon(appItem = app, labelColor = Color.White, showLabel = false, iconSize = size, badgeCount = 0, badgeShowCount = false)
    } else if (tile.isApp) {
        Icon(
            painter = painterResource(R.drawable.ic_notification_generic), contentDescription = null,
            tint = widgetContentColor(), modifier = Modifier.size(size),
        )
    } else if (isMail && app != null && tile.photoUri == null) {
        // A mail sender is rarely a contact with a photo; the mail app's icon says more than an initial.
        AppIcon(appItem = app, labelColor = Color.White, showLabel = false, iconSize = size, badgeCount = 0, badgeShowCount = false)
    } else if (anonymous) {
        Box(
            modifier = Modifier.size(size).clip(RoundedCornerShape(50)).background(widgetContentColor().copy(alpha = 0.2f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(LauncherIcons.Message), null, Modifier.size(size * 0.55f), tint = widgetContentColor())
        }
    } else {
        // The person's avatar — the contact photo, else the picture the notification carried
        // (a chat's contact or group picture), else an initial — with the app the newest message
        // came from in the corner.
        val newest = tile.live?.newest
        val carried = if (tile.photoUri == null && newest?.personIcon != null) rememberAvatarBitmap(newest, size) else null
        Box(Modifier.size(size)) {
            if (carried != null) {
                Image(
                    bitmap = carried, contentDescription = null, contentScale = ContentScale.Crop,
                    modifier = Modifier.size(size).clip(CircleShape),
                )
            } else {
                ContactAvatar(name = tile.name, photoUri = tile.photoUri, size = size)
            }
            if (app != null && tile.hasContent) {
                Box(Modifier.align(Alignment.BottomEnd).offset(x = 3.dp, y = 3.dp)) {
                    AppIcon(
                        appItem = app, labelColor = Color.White, showLabel = false,
                        iconSize = size * 0.5f, badgeCount = 0, badgeShowCount = false,
                    )
                }
            }
        }
    }
}

/** Rasterises the notification's avatar icon at [size]; null until decoded or on any failure
 *  (the initial shows). Decoded off the main thread: a URI or resource icon reads from a content
 *  provider or an APK, and each listener refresh may bring a new one for every tile. */
@Composable
internal fun rememberAvatarBitmap(entry: org.arkikeskus.launcher.data.PersonEntry, size: Dp): ImageBitmap? {
    val context = LocalContext.current
    val px = with(LocalDensity.current) { size.roundToPx() }
    var bitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(entry.key, entry.postTime, px) {
        val icon = entry.personIcon
        bitmap = withContext(Dispatchers.IO) {
            catching { icon?.loadDrawable(context)?.toBitmap(width = px, height = px)?.asImageBitmap() }.getOrNull()
        }
    }
    return bitmap
}

/** "Batch at 17:00" while held, "now" within the first minute, else how long ago it arrived. */
@Composable
internal fun tileTimeLabel(tile: PeopleWidgetViewModel.Tile, now: Long): String = when {
    tile.held ->
        stringResource(R.string.people_held_until, DateFormat.getTimeFormat(LocalContext.current).format(Date(tile.heldUntil)))
    now - tile.postTime < DateUtils.MINUTE_IN_MILLIS -> stringResource(R.string.people_time_now)
    else -> DateUtils.getRelativeTimeSpanString(
        tile.postTime, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE,
    ).toString()
}

/** What the wide tile says under the name, honoring the privacy setting. */
@Composable
internal fun previewText(tile: PeopleWidgetViewModel.Tile, privacy: PeoplePrivacy): String {
    val newest = tile.live?.newest ?: return ""
    val kindLabel = stringResource(
        when (newest.kind) {
            PersonEventKind.MISSED_CALL -> R.string.people_kind_missed_call
            PersonEventKind.EMAIL -> R.string.people_kind_email
            PersonEventKind.MESSAGE -> R.string.people_kind_message
            PersonEventKind.APP -> R.string.people_kind_app
        },
    )
    if (newest.kind == PersonEventKind.APP) {
        // The title line already shows in "sender only"; the text is the private part.
        return if (privacy == PeoplePrivacy.ALL) newest.text?.takeIf { it.isNotBlank() } ?: kindLabel else kindLabel
    }
    // In a group the tile is the group; the sender goes in front of the text ("Mikko: Oletko…").
    val sender = newest.sender?.takeIf { it.isNotBlank() }
    if (privacy != PeoplePrivacy.ALL) return if (privacy == PeoplePrivacy.SENDER && sender != null) sender else kindLabel
    if (newest.kind == PersonEventKind.MISSED_CALL) return kindLabel
    val body = newest.text?.takeIf { it.isNotBlank() } ?: kindLabel
    return if (sender != null) "$sender: $body" else body
}

/** Every tile as a list, for what the widget's footprint couldn't fit. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun AllTilesDialog(
    tiles: List<PeopleWidgetViewModel.Tile>,
    privacy: PeoplePrivacy,
    now: Long,
    onOpen: (PeopleWidgetViewModel.Tile) -> Unit,
    onLongPress: (PeopleWidgetViewModel.Tile) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.people_all_title)) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                tiles.forEach { tile ->
                    val hideName = tile.hidesName(privacy)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .combinedClickable(onClick = { onOpen(tile) }, onLongClick = { onLongPress(tile) })
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Avatar(tile, hideName, 32.dp)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = tile.shownName(privacy),
                                fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            if (tile.hasContent) {
                                // One line here where the tile has two: the list is narrow.
                                val line = listOfNotNull(
                                    tile.shownTitle(privacy),
                                    previewText(tile, privacy).takeIf { it.isNotBlank() },
                                ).joinToString(" · ")
                                if (line.isNotEmpty()) Text(line, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(text = tileTimeLabel(tile, now), fontSize = 12.sp, maxLines = 1)
                            }
                        }
                        NotificationBadge(count = tile.count, showCount = true, scale = 0.9f)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.people_reply_cancel)) }
        },
    )
}

/** Picks the tile this one should merge into from now on. */
@Composable
internal fun LinkDialog(
    tile: PeopleWidgetViewModel.Tile,
    privacy: PeoplePrivacy,
    candidates: List<PeopleWidgetViewModel.Tile>,
    onPick: (PeopleWidgetViewModel.Tile) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.people_link_title, tile.shownName(privacy))) },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.people_link_hint), fontSize = 13.sp, modifier = Modifier.padding(bottom = 8.dp))
                candidates.forEach { c ->
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { onPick(c) }.padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Avatar(c, c.hidesName(privacy), 28.dp)
                        Spacer(Modifier.width(12.dp))
                        Text(c.shownName(privacy), fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.people_reply_cancel)) }
        },
    )
}

@Composable
internal fun PeopleWidgetViewModel.Tile.shownName(privacy: PeoplePrivacy): String =
    if (hidesName(privacy)) stringResource(R.string.people_hidden_name) else name

@Composable
internal fun ReplyDialog(
    tile: PeopleWidgetViewModel.Tile,
    privacy: PeoplePrivacy,
    onSend: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.people_reply_title, tile.shownName(privacy))) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                placeholder = { Text(stringResource(R.string.people_reply_hint)) },
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(onClick = { if (text.isNotBlank()) onSend(text.trim()) }) {
                Text(stringResource(R.string.people_reply_send))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.people_reply_cancel)) }
        },
    )
}
