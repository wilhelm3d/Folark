package org.arkikeskus.launcher.recents

import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.drawBehind
import androidx.compose.runtime.getValue
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.arkikeskus.launcher.model.RecentsCardLayout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import org.arkikeskus.launcher.R
import androidx.compose.foundation.background
import androidx.compose.ui.unit.sp
import kotlin.math.abs

/** The phone's own shape (width / height), so app pictures keep their proportions. */
@Composable
internal fun screenAspect(): Float {
    val c = LocalConfiguration.current
    return (c.screenWidthDp.toFloat() / c.screenHeightDp.coerceAtLeast(1)).coerceIn(0.4f, 2f)
}

/** The screen-side margin of Recents, where an edge-to-edge row's first and last card sit. */
@Composable
private fun edgeMargin(): Dp = if (LocalConfiguration.current.smallestScreenWidthDp >= 600) 28.dp else 16.dp

/**
 * A sideways theme's card width: [wideShare] of the row on the inner screen, [narrowShare] on the
 * outer one (which screen follows the fold, as the columns do), times the card-size setting, and
 * kept between [min] and [maxShare] of the row. One rule for every theme that scrolls sideways.
 */
internal fun RecentsEnv.themeCardWidth(rowWidth: Dp, wideShare: Float, narrowShare: Float, min: Dp, maxShare: Float): Dp =
    (rowWidth * (if (coverScreen) narrowShare else wideShare) * sizeScale()).coerceIn(min, rowWidth * maxShare)

/** How much bigger than normal the cards are (Settings ▸ Recents ▸ Card height; 300 = normal). */
internal fun RecentsEnv.sizeScale(): Float = settings.recents.cardHeight / 300f

// ---------------------------------------------------------------------------- Folark: cards in a grid

@Composable
internal fun FolarkTheme(cards: List<RecentsCard>, env: RecentsEnv, columns: Int) {
    val corner = env.corner
    val overlay = env.settings.recents.cardLayout == RecentsCardLayout.OVERLAY
    // All cards fit in one row: a row in the middle, the cards grown into the room the empty
    // columns leave (two apps on the inner screen no longer sit small in its bottom-left corner).
    if (cards.isNotEmpty() && cards.size <= columns.coerceAtLeast(1)) {
        FolarkFewCards(cards, env, columns.coerceAtLeast(1), overlay)
        return
    }
    val cols = columns.coerceAtLeast(1)
    val aspects = cards.map { env.cardAspect(it) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // One height per row: as tall as the row's widest picture fits its column (and the card-height
        // setting allows), every card as wide as its own picture at that height, so a row of mixed
        // inner- and outer-screen pictures lines up without bands.
        val pictureWidth = (maxWidth - FOLARK_GAP * (cols - 1)) / cols - (if (overlay) 0.dp else 24.dp)
        val rowHeights = aspects.chunked(cols).map { row ->
            row.minOf { minOf(env.settings.recents.cardHeight.dp, pictureWidth / it) }
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(cols),
            horizontalArrangement = Arrangement.spacedBy(FOLARK_GAP),
            // Sit the cards at the bottom (near the taskbar) rather than pinned to the top with a big
            // empty area below; when there are enough to scroll, this has no effect.
            verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.Bottom),
            contentPadding = PaddingValues(bottom = FOLARK_BOTTOM),
            modifier = Modifier.fillMaxSize(),
        ) {
            itemsIndexed(cards, key = { _, c -> c.key }) { index, card ->
                val rowHeight = rowHeights.getOrElse(index / cols) { env.settings.recents.cardHeight.dp }
                if (overlay) {
                    OverlayCard(card, env, env.cardModifier(card, index, columns, sideSwipes = true), rowHeight, aspect = aspects[index])
                } else {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .then(env.cardModifier(card, index, columns, sideSwipes = true))
                            .envSurface(env, RoundedCornerShape(corner), card in env.picked)
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CardTitle(card, env)
                        // The picture's box takes the screen's own shape (a nearly square inner-screen
                        // app no longer sits small in a tall card between two bands); the card-height
                        // setting is its greatest height.
                        CardPicture(card, env, Modifier.height(rowHeight).aspectRatio(aspects[index]).align(Alignment.CenterHorizontally), (corner.value * 0.6f).dp)
                        CardActions(card, env)
                    }
                }
            }
        }
    }
}

/**
 * A card picture's width / height: its own picture's shape (taken on the inner or the outer screen,
 * whichever this is), so it fills the card without bands; the screen's shape for a split or a card
 * without a picture yet.
 */
@Composable
private fun RecentsEnv.cardAspect(card: RecentsCard): Float {
    val screen = screenAspect()
    if (card.isSplit) return screen
    val picture = thumb(card.tasks.first().taskId) ?: return screen
    return (picture.width.toFloat() / picture.height.coerceAtLeast(1)).coerceIn(0.3f, 2.5f)
}

/** The gap between Folark cards, and the room kept free under them (as in the grid). */
private val FOLARK_GAP = 14.dp
private val FOLARK_BOTTOM = 96.dp
/** A few cards grow at most this much over their grid size. */
internal const val FEW_CARDS_MAX_GROW = 1.8f
/** Title row and buttons of a framed card, beside its picture. */
private val FRAME_EXTRA = 120.dp

/** [FolarkTheme] with all cards in one row: centred both ways, grown up to [FEW_CARDS_MAX_GROW]. */
@Composable
private fun FolarkFewCards(cards: List<RecentsCard>, env: RecentsEnv, columns: Int, overlay: Boolean) {
    val corner = env.corner
    BoxWithConstraints(Modifier.fillMaxSize().padding(bottom = FOLARK_BOTTOM), contentAlignment = Alignment.Center) {
        val cardHeight = env.settings.recents.cardHeight.dp
        val room = if (overlay) maxHeight else maxHeight - FRAME_EXTRA
        // Every picture keeps its own shape ([cardAspect]); all share one height: as tall as the
        // row's width, the room and the grown card-height setting allow.
        val aspects = cards.map { env.cardAspect(it) }
        val framePad = if (overlay) 0.dp else 24.dp
        val free = maxWidth - FOLARK_GAP * (cards.size - 1) - framePad * cards.size
        val pictureHeight = minOf(free / aspects.sum().coerceAtLeast(0.1f), room, cardHeight * FEW_CARDS_MAX_GROW)
        Row(horizontalArrangement = Arrangement.spacedBy(FOLARK_GAP), verticalAlignment = Alignment.CenterVertically) {
            cards.forEachIndexed { index, card ->
                val width = pictureHeight * aspects[index] + framePad
                key(card.key) {
                    if (overlay) {
                        OverlayCard(card, env, Modifier.width(width).then(env.cardModifier(card, index, cards.size, sideSwipes = true)), pictureHeight)
                    } else {
                        Column(
                            Modifier
                                .width(width)
                                .then(env.cardModifier(card, index, cards.size, sideSwipes = true))
                                .envSurface(env, RoundedCornerShape(corner), card in env.picked)
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            CardTitle(card, env)
                            CardPicture(card, env, Modifier.fillMaxWidth().height(pictureHeight), (corner.value * 0.6f).dp)
                            CardActions(card, env)
                        }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------- iPad: big windows in a row

/** Like iPadOS: each app as a big window picture with its icon and name above, side by side. */
@Composable
internal fun IpadTheme(cards: List<RecentsCard>, env: RecentsEnv) {
    val aspect = screenAspect()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val pictureHeight = (maxHeight * 0.62f * env.sizeScale()).coerceIn(140.dp, maxHeight * 0.86f)
        val oneWidth = pictureHeight * aspect
        LazyRow(
            Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(30.dp),
            verticalAlignment = Alignment.CenterVertically,
            contentPadding = PaddingValues(horizontal = edgeMargin()),
        ) {
            itemsIndexed(cards, key = { _, c -> c.key }) { index, card ->
                val width = if (card.isSplit) oneWidth * 1.4f else oneWidth
                if (env.overlay) {
                    OverlayCard(card, env, Modifier.width(width).then(env.cardModifier(card, index, cards.size)), pictureHeight)
                } else Column(
                    Modifier.width(width).then(env.cardModifier(card, index, cards.size)),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        card.apps.forEach { AppBadge(it, 28.dp) }
                        Text(card.label, color = Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        CardTrailing(card, env)
                    }
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(pictureHeight)
                            .envSurface(env, RoundedCornerShape(env.corner * 0.75f), card in env.picked)
                            .padding(if (env.glass) 4.dp else 0.dp),
                    ) {
                        CardPicture(card, env, Modifier.fillMaxSize(), env.corner * 0.65f, 72.dp)
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------- Carousel: one big card in the middle

/** Like Android's own: big cards in a row, the middle one in front, its neighbours smaller. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun CarouselTheme(cards: List<RecentsCard>, env: RecentsEnv) {
    val aspect = screenAspect()
    val list = rememberLazyListState()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val cardWidth = env.themeCardWidth(maxWidth, wideShare = 0.56f, narrowShare = 0.8f, min = 160.dp, maxShare = 0.92f)
        val pictureHeight = (cardWidth / aspect).coerceAtMost(maxHeight * 0.76f)
        val side = (maxWidth - cardWidth) / 2
        LazyRow(
            Modifier.fillMaxSize(),
            state = list,
            flingBehavior = rememberSnapFlingBehavior(list),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
            verticalAlignment = Alignment.CenterVertically,
            contentPadding = PaddingValues(horizontal = side),
        ) {
            itemsIndexed(cards, key = { _, c -> c.key }) { index, card ->
                val carouselModifier = Modifier
                        .width(cardWidth)
                        // Smaller and dimmer away from the middle (read while drawing: smooth scrolling).
                        .graphicsLayer {
                            val info = list.layoutInfo
                            val item = info.visibleItemsInfo.firstOrNull { it.key == card.key }
                            if (item != null) {
                                val center = (info.viewportStartOffset + info.viewportEndOffset) / 2f
                                val mid = item.offset + item.size / 2f
                                val d = (abs(mid - center) / item.size.coerceAtLeast(1)).coerceIn(0f, 1f)
                                val k = 1f - 0.14f * d
                                scaleX = k; scaleY = k
                                alpha = 1f - 0.45f * d
                            }
                        }
                        .then(env.cardModifier(card, index, cards.size))
                if (env.overlay) {
                    OverlayCard(card, env, carouselModifier, pictureHeight)
                } else Column(
                    carouselModifier,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        card.apps.forEach { AppBadge(it, 34.dp) }
                        Column(Modifier.weight(1f)) {
                            Text(card.label, color = Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (env.settings.recents.showTime) Text(timeLabel(LocalContext.current, card.inactiveMs), color = Muted, fontSize = 11.sp, fontFamily = Mono)
                        }
                        CardTrailing(card, env)
                    }
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(pictureHeight)
                            .envSurface(env, RoundedCornerShape(env.corner), card in env.picked)
                            .padding(if (env.glass) 5.dp else 0.dp),
                    ) { CardPicture(card, env, Modifier.fillMaxSize(), env.corner * 0.85f, 80.dp) }
                    CardActions(card, env)
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------- Deck: overlapping cards

/** Like the iPhone: cards laid over each other in a row, each a little in front of the last. */
@Composable
internal fun DeckTheme(cards: List<RecentsCard>, env: RecentsEnv) {
    val aspect = screenAspect()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val cardWidth = env.themeCardWidth(maxWidth, wideShare = 0.36f, narrowShare = 0.66f, min = 140.dp, maxShare = 0.9f)
        val pictureHeight = (cardWidth / aspect).coerceAtMost(maxHeight * 0.78f)
        LazyRow(
            Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(-(cardWidth * 0.42f)),
            verticalAlignment = Alignment.CenterVertically,
            contentPadding = PaddingValues(horizontal = edgeMargin()),
        ) {
            itemsIndexed(cards, key = { _, c -> c.key }) { index, card ->
                val deckModifier = Modifier
                        .width(cardWidth)
                        .graphicsLayer {
                            rotationY = -7f
                            cameraDistance = 18f * density
                            shadowElevation = 28f
                        }
                        .then(env.cardModifier(card, index, cards.size))
                if (env.overlay) {
                    OverlayCard(card, env, deckModifier, pictureHeight)
                } else Column(
                    deckModifier,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        card.apps.forEach { AppBadge(it, 26.dp) }
                        Text(card.label, color = Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        CardTrailing(card, env, showClose = false)
                    }
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(pictureHeight)
                            .envSurface(env, RoundedCornerShape(env.corner * 1.2f), card in env.picked)
                            .padding(if (env.glass) 4.dp else 0.dp),
                    ) { CardPicture(card, env, Modifier.fillMaxSize(), env.corner * 1.1f, 72.dp) }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------- Compact: a list

/** A tidy list: icon, name, when, a small picture; flick sideways to close. */
@Composable
internal fun CompactTheme(cards: List<RecentsCard>, env: RecentsEnv, columns: Int) {
    val rowHeight = (88f * env.sizeScale().coerceIn(0.7f, 1.5f)).dp
    LazyVerticalGrid(
        columns = GridCells.Fixed(columns.coerceAtLeast(1)),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(bottom = FOLARK_BOTTOM),
    ) {
        itemsIndexed(cards, key = { _, c -> c.key }) { index, card ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(rowHeight)
                    .then(env.cardModifier(card, index, columns, closeAxis = Orientation.Horizontal))
                    .envSurface(env, RoundedCornerShape(env.corner * 0.7f), card in env.picked)
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(Modifier.weight(1f)) { CardTitle(card, env, iconSize = 40.dp) }
                CardPicture(
                    card, env,
                    Modifier.width(rowHeight * 0.75f * card.tasks.size).fillMaxSize(),
                    env.corner * 0.4f, 28.dp,
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------- Switcher: big icons

/** Like a computer's app switcher: big icons on one panel, no pictures. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SwitcherTheme(cards: List<RecentsCard>, env: RecentsEnv) {
    val icon: Dp = (72f * env.sizeScale().coerceIn(0.7f, 1.6f)).dp
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        FlowRow(
            Modifier
                .envSurface(env, RoundedCornerShape(env.corner * 1.3f), false)
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            cards.forEachIndexed { index, card ->
                Column(
                    Modifier
                        .width(icon + 36.dp)
                        .then(env.cardModifier(card, index, 6, sideSwipes = true))
                        .envSurface(env, RoundedCornerShape(24.dp), card in env.picked)
                        .padding(vertical = 12.dp, horizontal = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy((-14).dp)) {
                        card.apps.forEach { AppBadge(it, if (card.isSplit) icon * 0.7f else icon) }
                    }
                    Text(card.label, color = Ink, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                    val slot = env.slotLabel(card)
                    if (slot != null || env.canClose) Box(Modifier.height(30.dp)) { CardTrailing(card, env) }
                }
            }
        }
    }
}

/**
 * The clean, borderless card (Android 17 / iOS style): the app's picture fills the whole card to
 * its rounded corners and casts a soft shadow, the app icon floats on top over a faint shade (just
 * behind the icon, not a band across the card), and small round close / pin buttons sit in the top
 * corner. No frame, no header row; the app's name can sit underneath (Settings ▸ Recents ▸ App
 * names under the cards). Picked for split view, the card shrinks a touch inside an accent ring
 * that floats just outside it — the card itself never gets a border.
 */
@Composable
internal fun OverlayCard(
    card: RecentsCard,
    env: RecentsEnv,
    cardModifier: Modifier,
    height: Dp,
    showLabel: Boolean = env.settings.recents.overlayLabels,
    /** When set, the picture takes this width / height instead of [height]. */
    aspect: Float? = null,
) {
    val shape = RoundedCornerShape(env.corner)
    val picked = card in env.picked
    val slot = env.slotLabel(card)
    val pick by animateFloatAsState(
        if (picked) 1f else 0f,
        spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMediumLow),
        label = "pick",
    )
    Column(cardModifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                // With [aspect]: as wide as the card allows, but never taller than [height].
                .then(if (aspect != null) Modifier.heightIn(max = height).aspectRatio(aspect) else Modifier.fillMaxWidth().height(height))
                .drawBehind {
                    if (pick > 0.01f) {
                        val gap = 4.dp.toPx()
                        drawRoundRect(
                            color = env.accent.copy(alpha = pick),
                            topLeft = Offset(-gap, -gap),
                            size = Size(size.width + 2 * gap, size.height + 2 * gap),
                            cornerRadius = CornerRadius(env.corner.toPx() + gap),
                            style = Stroke(width = 2.5.dp.toPx()),
                        )
                    }
                }
                .graphicsLayer {
                    val k = 1f - 0.05f * pick
                    scaleX = k; scaleY = k
                    shadowElevation = if (env.cardShadow) 14f else 0f
                    this.shape = shape
                    clip = true
                },
        ) {
            CardPicture(card, env, Modifier.matchParentSize(), env.corner, iconSize = 56.dp)
            // With names under the cards the icons sit beside the name (below), so they never cover
            // the app's own content (search bars, tabs); without names they stay on the picture.
            if (env.cardIcons && !showLabel) {
                Box(
                    Modifier
                        .align(Alignment.TopCenter)
                        .size(124.dp, 76.dp)
                        .background(Brush.radialGradient(listOf(Color.Black.copy(alpha = 0.34f), Color.Transparent))),
                )
                Row(
                    Modifier.align(Alignment.TopCenter).padding(top = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy((-10).dp),
                ) {
                    card.apps.forEach { app ->
                        Box(Modifier.graphicsLayer { shadowElevation = 12f; this.shape = CircleShape; clip = false }) {
                            AppBadge(app, 38.dp)
                        }
                    }
                }
            }
            if (!env.selecting) {
                Row(
                    Modifier.align(Alignment.TopEnd).padding(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (env.settings.recents.btnPin) {
                        OverlayCircle(
                            if (card.pinned) env.accent else Color.Black.copy(alpha = 0.38f),
                            { env.onTogglePin(card) },
                            stringResource(if (card.pinned) R.string.recents_menu_unpin else R.string.recents_menu_pin),
                        ) {
                            PinGlyph(if (card.pinned) env.onAccent else Color.White)
                        }
                    }
                    if (env.canClose && env.settings.recents.btnClose && !card.pinned) {
                        OverlayCircle(
                            Color.Black.copy(alpha = 0.38f),
                            { env.onClose(card) },
                            stringResource(R.string.recents_menu_close),
                        ) {
                            CrossGlyph(Color.White)
                        }
                    }
                }
            }
            if (env.selecting) {
                Box(Modifier.align(Alignment.BottomStart).padding(10.dp)) {
                    when {
                        slot != null -> OverlayChip(stringResource(slot), env.accent, env.onAccent)
                        !card.isSplit -> OverlayChip(stringResource(R.string.recents_add), Color.Black.copy(alpha = 0.5f), Color.White)
                    }
                }
            }
        }
        if (showLabel) {
            Row(
                Modifier.padding(top = 8.dp, start = 6.dp, end = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (env.cardIcons) {
                    Row(horizontalArrangement = Arrangement.spacedBy((-6).dp)) {
                        card.apps.forEach { app -> AppBadge(app, 20.dp * env.labelScale) }
                    }
                }
                Text(
                    card.label,
                    color = Ink,
                    fontSize = 12.sp * env.labelScale,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun OverlayCircle(bg: Color, onClick: () -> Unit, label: String? = null, glyph: @Composable () -> Unit) {
    Box(
        Modifier.size(30.dp).clip(CircleShape).background(bg).clickable(onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { glyph() }
}

@Composable
private fun OverlayChip(text: String, bg: Color, fg: Color) {
    Box(Modifier.clip(RoundedCornerShape(999.dp)).background(bg).padding(horizontal = 12.dp, vertical = 6.dp)) {
        Text(text, color = fg, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}
