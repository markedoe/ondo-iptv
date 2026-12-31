package com.markedoe.ondo.ui.tv

import com.markedoe.ondo.ui.components.drawnIcon
import com.markedoe.ondo.core.library.CatalogueMatcher
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Info
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.window.Dialog
import androidx.tv.material3.ListItem
import androidx.tv.material3.ListItemDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.SurfaceDefaults
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.bringIntoViewResponder
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.Glow
import androidx.tv.material3.Icon
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import androidx.tv.material3.darkColorScheme
import coil3.compose.AsyncImage
import com.markedoe.ondo.R
import com.markedoe.ondo.ui.components.Artwork
import com.markedoe.ondo.ui.components.ChannelLogo
import com.markedoe.ondo.ui.components.LocalPosterMyList
import com.markedoe.ondo.ui.components.MyListBadge
import com.markedoe.ondo.ui.components.ScoreBadge
import com.markedoe.ondo.ui.components.posterScore
import com.markedoe.ondo.ui.components.scoreDescription
import com.markedoe.ondo.ui.components.PlayIcon
import com.markedoe.ondo.ui.components.ResumeCardMenu
import com.markedoe.ondo.ui.components.posterLongClick
import com.markedoe.ondo.ui.components.posterSemantics
import com.markedoe.ondo.ui.components.WatchedBadge
import com.markedoe.ondo.ui.components.isWatched
import com.markedoe.ondo.ui.model.ChannelRow
import com.markedoe.ondo.ui.model.ResumeItem
import com.markedoe.ondo.ui.timeLeftText
import com.markedoe.ondo.ui.model.ShowcaseItem
import com.markedoe.ondo.ui.theme.OndoColors
import com.markedoe.ondo.ui.theme.inter
import com.markedoe.ondo.ui.theme.tightTitles
import androidx.compose.ui.platform.LocalConfiguration
import kotlinx.coroutines.delay

/**
 * The look of Ondo on Android TV and Google TV: Google's Compose for TV components on pure black, neutral greys and
 * Inter; a card that has the focus rises, with a shadow and a sheen, and a button turns white.
 * Sizes follow Google's TV guidelines for a 960 × 540 dp screen: 48 × 27 dp kept clear at the edges, rows of cards
 * 20 dp apart with the next one peeking.
 */
object TvTokens {
    /** Where the pages' text and rows start: clear of the 5 % a TV may crop, with room for a card that grows. */
    val ContentStart = 56.dp

    /** Where a tab page's content starts, below the top bar ([TvNavigationFrame]). */
    val TopBarSpace = 84.dp

    /** The right and bottom margins a TV may crop (TV-OV). */
    val EdgeEnd = 48.dp
    val EdgeTop = 27.dp

    val CardGap = 20.dp

    /** A poster's width in a row: about five across a 960 dp wide screen, the sixth peeking at the end. */
    val PosterWidth = 148.dp

    /** A landscape card's width (continue watching), grown with the posters. */
    val WideCardWidth = 240.dp

    /** A channel's card's width, grown with the posters. */
    val ChannelCardWidth = 190.dp

    /** An episode's card's width on a series' page. */
    val EpisodeCardWidth = 196.dp
    val CardShape = RoundedCornerShape(10.dp)

    val Ink = OndoColors.Ink
    val Accent = OndoColors.Accent
}

/** Compose for TV's theme in Ondo's colours: pure black, neutral greys, white focus; Inter throughout. */
@Composable
fun OndoTvTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = OndoColors.Accent,
            onPrimary = Color.Black,
            secondary = Color.White,
            onSecondary = Color.Black,
            secondaryContainer = Color.White.copy(alpha = 0.22f),
            onSecondaryContainer = Color.White,
            background = OndoColors.Ink,
            onBackground = Color.White,
            surface = OndoColors.Ink,
            onSurface = Color.White,
            surfaceVariant = OndoColors.SurfaceHigh,
            onSurfaceVariant = OndoColors.Secondary,
            inverseSurface = Color.White,
            inverseOnSurface = OndoColors.Ink,
            border = Color.White,
            borderVariant = Color.White.copy(alpha = 0.4f),
            scrim = Color.Black,
        ),
        typography = if (tightTitles(LocalConfiguration.current.locales[0])) TvTypography else TvPlainTypography,
    ) {
        // Text outside a Compose for TV surface takes this colour (black otherwise).
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface, content = content)
    }
}

private val TvTypography = tvTypography(tight = true)

/** Without the tighter large titles, for Arabic and Hindi ([tightTitles]). */
private val TvPlainTypography = tvTypography(tight = false)

private fun tvTypography(tight: Boolean): androidx.tv.material3.Typography = androidx.tv.material3.Typography().let { t ->
    androidx.tv.material3.Typography(
        displayLarge = t.displayLarge.inter(tight),
        displayMedium = t.displayMedium.inter(tight).copy(fontWeight = FontWeight.ExtraBold),
        displaySmall = t.displaySmall.inter(tight).copy(fontWeight = FontWeight.ExtraBold),
        headlineLarge = t.headlineLarge.inter(tight),
        headlineMedium = t.headlineMedium.inter(tight),
        headlineSmall = t.headlineSmall.inter(tight),
        titleLarge = t.titleLarge.inter(),
        titleMedium = t.titleMedium.inter(),
        titleSmall = t.titleSmall.inter(),
        bodyLarge = t.bodyLarge.inter(),
        bodyMedium = t.bodyMedium.inter(),
        bodySmall = t.bodySmall.inter(),
        labelLarge = t.labelLarge.inter(),
        labelMedium = t.labelMedium.inter(),
        labelSmall = t.labelSmall.inter(),
    )
}

/**
 * A gradient from the start edge towards the end: from the left, or from the right in a right-to-left language,
 * where the text and the drawer are on the right.
 */
@Composable
fun startToEndGradient(vararg stops: Pair<Float, Color>): Brush {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    return Brush.horizontalGradient(
        *stops,
        startX = if (rtl) Float.POSITIVE_INFINITY else 0f,
        endX = if (rtl) 0f else Float.POSITIVE_INFINITY,
    )
}

/**
 * Gives the focus back to [requester] once a dialog that was [open] closes: without it, the remote's focus is lost
 * on the page behind and the next key press does nothing.
 */
@Composable
fun FocusBackAfter(open: Boolean, requester: FocusRequester) {
    var wasOpen by remember { mutableStateOf(false) }
    LaunchedEffect(open) {
        if (open) {
            wasOpen = true
        } else if (wasOpen) {
            wasOpen = false
            runCatching { requester.requestFocus() }
        }
    }
}

/**
 * The choices of OK held on a "Continue watching" card ([com.markedoe.ondo.ui.components.ResumeCardMenu]): Go to its
 * page, where the remote starts, then Remove from History ([removeLabel], null for none). The OK that opened it, still
 * held, chooses nothing.
 */
@Composable
fun TvResumeMenu(title: String, openLabel: String, onOpen: () -> Unit, removeLabel: String?, onRemove: () -> Unit, onDismiss: () -> Unit) {
    val first = remember { FocusRequester() }
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            colors = SurfaceDefaults.colors(containerColor = OndoColors.SurfaceHigh, contentColor = Color.White),
            modifier = Modifier.widthIn(min = 360.dp, max = 480.dp).newOkPressesOnly().testTag("resumeMenu"),
        ) {
            Column(Modifier.padding(vertical = 24.dp, horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 12.dp, bottom = 12.dp))
                FocusOnOpen(first)
                ListItem(
                    selected = false,
                    onClick = onOpen,
                    headlineContent = { Text(openLabel, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingContent = { Icon(Icons.Rounded.Info, contentDescription = null, modifier = Modifier.size(24.dp)) },
                    modifier = Modifier.focusRequester(first).testTag("resumeOpen"),
                    colors = tvRowColors(),
                    shape = ListItemDefaults.shape(RoundedCornerShape(12.dp)),
                )
                removeLabel?.let { label ->
                    ListItem(
                        selected = false,
                        onClick = onRemove,
                        headlineContent = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        leadingContent = { Icon(Icons.Rounded.Delete, contentDescription = null, modifier = Modifier.size(24.dp)) },
                        modifier = Modifier.testTag("resumeRemove"),
                        colors = tvRowColors(),
                        shape = ListItemDefaults.shape(RoundedCornerShape(12.dp)),
                    )
                }
            }
        }
    }
}

/**
 * Puts the focus on [requester] when a dialog opens: called inside the dialog, it waits for the dialog's window to
 * lay the item out (a few frames), so the remote starts on it.
 */
@Composable
fun FocusOnOpen(requester: FocusRequester) {
    LaunchedEffect(requester) {
        repeat(20) {
            if (runCatching { requester.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
            delay(16)
        }
    }
}

/**
 * What every card does with the remote's focus: it rises (grows, with a deep shadow beneath) and catches the light
 * ([CardSheen]); no border.
 */
@Composable
private fun cardFocus() = Triple(
    CardDefaults.scale(focusedScale = CARD_FOCUS_SCALE),
    CardDefaults.border(),
    CardDefaults.glow(focusedGlow = Glow(elevationColor = Color.Black.copy(alpha = 0.9f), elevation = 18.dp)),
)

/** Whether a chip shows the remote's focus ([tvFocusRing]): tests check it apart from the chip's selection. */
val TvFocusRing = SemanticsPropertyKey<Boolean>("TvFocusRing")
var SemanticsPropertyReceiver.tvFocusRing by TvFocusRing

/** How much a chip with the remote's focus grows, as a focused card. */
const val CHIP_FOCUSED_SCALE = 1.08f

/** The white ring around a focused chip, and the dark gap between it and the chip (seen around a white chip too). */
private val FocusRingWidth = 3.dp
private val FocusRingGap = 2.dp

/**
 * The remote's focus on a pill-shaped chip, the same on every chip row and apart from its selection (a selected chip is
 * white): a white ring around it, set apart by a dark gap, and the chip [scale]d up, as a focused card. Drawn outside
 * the chip: the row keeps its layout. [focused] also goes to the semantics ([TvFocusRing]).
 */
fun Modifier.tvFocusRing(focused: Boolean, scale: Float): Modifier = this
    .graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
    .drawWithContent {
        drawContent()
        if (focused) {
            val gap = FocusRingGap.toPx()
            val width = FocusRingWidth.toPx()
            fun ring(outset: Float, stroke: Float, color: Color) {
                val height = size.height + 2 * outset
                drawRoundRect(
                    color = color,
                    topLeft = Offset(-outset, -outset),
                    size = Size(size.width + 2 * outset, height),
                    cornerRadius = CornerRadius(height / 2),
                    style = Stroke(stroke),
                )
            }
            ring(gap / 2, gap, TvTokens.Ink)
            ring(gap + width / 2, width, Color.White)
        }
    }
    .semantics { tvFocusRing = focused }

/** The scale of a chip ([tvFocusRing]): [CHIP_FOCUSED_SCALE] with the remote's focus, eased. */
@Composable
fun chipScale(focused: Boolean): Float = animateFloatAsState(if (focused) CHIP_FOCUSED_SCALE else 1f, label = "chipScale").value

/** The light a focused card catches: a soft white sheen from its top-left corner. Drawn over the card's picture. */
@Composable
fun BoxScope.CardSheen(focused: Boolean) {
    if (focused) {
        Box(Modifier.matchParentSize().background(Brush.linearGradient(0f to Color.White.copy(alpha = 0.26f), 0.4f to Color.Transparent)))
    }
}

/**
 * A titled row of cards, starting at [start] and peeking past the right edge. [order]: its cards' keys in the page's focus
 * memory ([focusMemory]), in their order ([KeepsFocusedCardWhole]). [enterAt]: the card Down from above goes to; null, the
 * nearest one.
 */
@OptIn(ExperimentalFoundationApi::class)
fun LazyListScope.tvShelf(title: String, tag: String, start: Dp = TvTokens.ContentStart, order: () -> List<String>, enterAt: (() -> String?)? = null, content: LazyListScope.() -> Unit) {
    item(key = "shelf:$tag") {
        Column((if (enterAt == null) Modifier else Modifier.entersAt(FocusDirection.Down, scrolls = true, enterAt)).testTag(tag)) {
            Text(
                title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = start, bottom = 12.dp),
            )
            // A screen of cards ahead is composed (and its pictures asked for) before it scrolls in.
            val row = rememberLazyListState(cacheWindow = LazyLayoutCacheWindow(aheadFraction = 1f, behindFraction = 0.5f))
            KeepsFocusedCardWhole(row, order)
            TvRow {
                LazyRow(
                    state = row,
                    modifier = Modifier.testTag("shelfRow").keepsToItsLine(),
                    contentPadding = PaddingValues(start = start, end = TvTokens.EdgeEnd, top = 8.dp, bottom = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(TvTokens.CardGap),
                    content = content,
                )
            }
        }
    }
}

/** A 2:3 poster; the title is the artwork's (or the generated cover's) and TalkBack's. */
@Composable
fun TvPosterCard(item: ShowcaseItem, onClick: () -> Unit, modifier: Modifier = Modifier, width: Dp = TvTokens.PosterWidth) {
    val (scale, border, glow) = cardFocus()
    var focused by remember { mutableStateOf(false) }
    // OK held adds the title to My List or takes it away.
    val myList = LocalPosterMyList.current
    val kept = myList != null && item.key in myList.keys
    Card(
        onClick = onClick,
        onLongClick = posterLongClick(item),
        modifier = modifier
            .width(width)
            .aspectRatio(2f / 3f)
            .onFocusChanged { focused = it.isFocused }
            .reportsFocus(item)
            .posterSemantics(item, kept),
        shape = CardDefaults.shape(TvTokens.CardShape),
        scale = scale,
        border = border,
        glow = glow,
    ) {
        Box(Modifier.fillMaxSize()) {
            Artwork(url = item.posterUrl, title = item.title, modifier = Modifier.fillMaxSize())
            CardSheen(focused)
            if (isWatched(item)) WatchedBadge(Modifier.align(Alignment.TopStart))
            if (kept) MyListBadge(Modifier.align(Alignment.TopEnd), size = 28.dp)
            posterScore(item.key)?.let { ScoreBadge(it, Modifier.align(Alignment.BottomStart).padding(6.dp)) }
        }
    }
}

/**
 * A 16:9 "continue watching" card: the picture with its progress, the title and the time left beneath. OK held down
 * asks whether to take the card away ([onRemove]).
 */
@Composable
fun TvResumeCard(
    item: ResumeItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    preparing: Boolean = false,
    onRemove: (() -> Unit)? = null,
    /** OK held offers the movie's page, or the series' of the episode, too ([ResumeCardMenu]). */
    onOpen: (() -> Unit)? = null,
) {
    val (scale, border, glow) = cardFocus()
    var asking by remember { mutableStateOf(false) }
    if (asking) ResumeCardMenu(item, onOpen, onRemove, onDismiss = { asking = false })
    var focused by remember { mutableStateOf(false) }
    val score = scoreDescription(item.showcase?.key)
    Column(modifier.width(TvTokens.WideCardWidth), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Card(
            onClick = onClick,
            onLongClick = if (onRemove != null || onOpen != null) ({ asking = true }) else null,
            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).onFocusChanged { focused = it.isFocused }.reportsFocus(item.showcase).semantics {
                contentDescription = item.title
                // TMDb's score of the title, said as its state where its badge shows it.
                if (score != null) stateDescription = score
            },
            shape = CardDefaults.shape(TvTokens.CardShape),
            scale = scale,
            border = border,
            glow = glow,
        ) {
            Box(Modifier.fillMaxSize()) {
                Artwork(url = item.imageUrl, title = item.title, modifier = Modifier.fillMaxSize(), showsTitleFallback = false)
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.55f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.7f))))
                // The play icon, then TMDb's score of the title beside it, above the progress bar.
                Row(Modifier.align(Alignment.BottomStart).padding(start = 10.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    PlayIcon(preparing, Modifier.size(22.dp), tint = Color.White)
                    posterScore(item.showcase?.key)?.let { ScoreBadge(it, Modifier.padding(start = 8.dp)) }
                }
                TvProgress(item.progress, Modifier.align(Alignment.BottomCenter).fillMaxWidth())
                CardSheen(focused)
            }
        }
        Text(CatalogueMatcher.displayTitle(item.title), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            listOfNotNull(
                item.subtitle,
                if (item.minutesLeft > 1) timeLeftText(item.minutesLeft) else null,
            ).joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** A live channel: its logo on a dark card, the name and what is on now beneath. */
@Composable
fun TvChannelCard(row: ChannelRow, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val (scale, border, glow) = cardFocus()
    var focused by remember { mutableStateOf(false) }
    Column(modifier.width(TvTokens.ChannelCardWidth), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Card(
            onClick = onClick,
            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).onFocusChanged { focused = it.isFocused }.semantics { contentDescription = row.channel.name },
            shape = CardDefaults.shape(TvTokens.CardShape),
            colors = CardDefaults.colors(containerColor = OndoColors.SurfaceHigh),
            scale = scale,
            border = border,
            glow = glow,
        ) {
            Box(Modifier.fillMaxSize().padding(18.dp), contentAlignment = Alignment.Center) {
                ChannelLogo(url = row.channel.logoUrl, name = row.channel.name, ground = 18.dp, corner = 10.dp)
            }
            row.nowProgress?.let { TvProgress(it, Modifier.fillMaxWidth()) }
            Box(Modifier.fillMaxSize()) { CardSheen(focused) }
        }
        Text(row.channel.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        row.nowTitle?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** A thin progress bar: white over a dim track. */
@Composable
fun TvProgress(value: Float, modifier: Modifier = Modifier, height: Dp = 4.dp) {
    Box(modifier.height(height).background(Color.White.copy(alpha = 0.25f))) {
        Box(Modifier.fillMaxWidth(value.coerceIn(0f, 1f)).height(height).background(TvTokens.Accent))
    }
}

/** A small outlined tag for the format or the quality (MKV, 4K, 5.1…). */
@Composable
fun TvBadge(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Bold,
        modifier = modifier
            .border(1.dp, Color.White.copy(alpha = 0.6f), RoundedCornerShape(4.dp))
            .padding(horizontal = 6.dp, vertical = 1.dp),
    )
}

/**
 * Facts of a title ("2024 · 1 h 52 · ★ 7.1"), the format as a badge, then what the version is made of ([specs]: "4K",
 * "Dolby Vision", "5.1 AAC"), which a screen reader says in one sentence ([specDescription]). The badges keep their
 * room: the facts give way (ellipsis) when the line is full.
 */
@Composable
fun TvFacts(facts: List<String>, badges: List<String>, modifier: Modifier = Modifier, specs: List<String> = emptyList(), specDescription: String = "") {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (facts.isNotEmpty()) {
            Text(
                facts.joinToString("  ·  "),
                style = MaterialTheme.typography.bodyLarge,
                color = Color.White.copy(alpha = 0.8f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
        }
        badges.forEach { TvBadge(it) }
        specs.forEachIndexed { index, text ->
            // The first says them all, in words ("4K, Dolby Vision, 5.1 surround sound"); the others say nothing more.
            val spoken = if (index == 0) specDescription.ifEmpty { specs.joinToString(", ") } else null
            TvBadge(text, Modifier.testTag("spec-$index").clearAndSetSemantics { spoken?.let { contentDescription = it } })
        }
    }
}

/**
 * A round 1:1 card for people (cast and crew): their photo ([photoUrl], TMDb's), over their initials, which show
 * while it loads and when there is none; [role] beneath the name (Director).
 */
@Composable
fun TvPersonCard(name: String, onClick: () -> Unit, modifier: Modifier = Modifier, role: String? = null, photoUrl: String? = null) {
    val (scale, _, glow) = cardFocus()
    Column(modifier.width(112.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Card(
            onClick = onClick,
            modifier = Modifier.size(72.dp).semantics { contentDescription = name },
            shape = CardDefaults.shape(CircleShape),
            colors = CardDefaults.colors(containerColor = OndoColors.SurfaceHigh),
            scale = scale,
            border = CardDefaults.border(focusedBorder = Border(BorderStroke(3.dp, Color.White), shape = CircleShape)),
            glow = glow,
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(initials(name), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = Color.White.copy(alpha = 0.85f))
                if (photoUrl != null) {
                    AsyncImage(model = photoUrl, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().testTag("personPhoto"))
                }
            }
        }
        Text(name, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        role?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1) }
    }
}

internal fun initials(name: String): String =
    name.split(' ', '-').filter { it.isNotBlank() }.take(2).joinToString("") { it.first().uppercase() }

/** "Play" / "Resume" in the language of the interface. */
@Composable
fun playLabel(resumable: Boolean): String = stringResource(if (resumable) R.string.resume else R.string.play)

/**
 * A button of the TV pages: translucent, white with dark text when the remote is on it (Compose for TV's own
 * focus), slightly larger.
 */
@Composable
fun TvActionButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, prominent: Boolean = false, content: @Composable RowScope.() -> Unit) {
    Button(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        scale = ButtonDefaults.scale(focusedScale = 1.06f),
        shape = ButtonDefaults.shape(RoundedCornerShape(8.dp)),
        // The main action (Play) is white even without the focus, which then makes it grow, with a shadow.
        glow = ButtonDefaults.glow(focusedGlow = Glow(elevationColor = Color.Black.copy(alpha = 0.8f), elevation = 14.dp)),
        colors = ButtonDefaults.colors(
            containerColor = if (prominent) Color.White else Color.White.copy(alpha = 0.2f),
            contentColor = if (prominent) TvTokens.Ink else Color.White,
            focusedContainerColor = Color.White,
            focusedContentColor = TvTokens.Ink,
        ),
        contentPadding = PaddingValues(horizontal = 22.dp, vertical = 12.dp),
        content = content,
    )
}

/**
 * Items on as many lines as they need (a page's buttons in a long language, the chips of a selection): on a TV, Left and
 * Right keep to the line the remote is on. Each item takes [onAWrappedLine]. A page of the TV with a wrapped group uses
 * this one.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TvWrappedLines(
    modifier: Modifier = Modifier,
    horizontalArrangement: Arrangement.Horizontal = Arrangement.Start,
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    content: @Composable () -> Unit,
) {
    val television = isTelevision()
    val lines = remember(television) { if (television) WrappedLines() else null }
    FlowRow(modifier.keepsToItsLine(), horizontalArrangement = horizontalArrangement, verticalArrangement = verticalArrangement) {
        CompositionLocalProvider(LocalWrappedLines provides lines, content = content)
    }
}

/**
 * A secondary action of a title's page: a round button with its icon, its name written beneath it (TalkBack reads
 * the name once, from the button). A name longer than the slot widens it, up to [CircleActionLabelMax], rather than
 * breaking a word ("Bande-annonce" on one line, "YouTube" below it).
 */
@Composable
fun TvCircleAction(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Column(Modifier.widthIn(min = 84.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Button(
            onClick = onClick,
            modifier = modifier.semantics { contentDescription = label },
            shape = ButtonDefaults.shape(CircleShape),
            scale = ButtonDefaults.scale(focusedScale = 1.1f),
            glow = ButtonDefaults.glow(focusedGlow = Glow(elevationColor = Color.Black.copy(alpha = 0.8f), elevation = 14.dp)),
            colors = ButtonDefaults.colors(
                containerColor = Color.White.copy(alpha = 0.2f),
                contentColor = Color.White,
                focusedContainerColor = Color.White,
                focusedContentColor = TvTokens.Ink,
            ),
            contentPadding = PaddingValues(12.dp),
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp).drawnIcon(icon))
        }
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = Color.White.copy(alpha = 0.7f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            // Hidden from TalkBack (the button says it), still laid out for the tests.
            modifier = Modifier.widthIn(max = CircleActionLabelMax).testTag(CIRCLE_ACTION_LABEL_TAG).semantics { hideFromAccessibility() },
        )
    }
}

/** The widest a [TvCircleAction]'s name is written, each of its lines on one line in every language of the app. */
internal val CircleActionLabelMax = 128.dp

/** A [TvCircleAction]'s name beneath its button. */
internal const val CIRCLE_ACTION_LABEL_TAG = "circleActionLabel"

/**
 * Brings this block into view as a whole when something in it takes the focus, rather than only the focused child
 * (Compose for TV does the same for its carousel): a header with buttons is never left cut at the top.
 */
@Suppress("DEPRECATION")
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.bringIntoViewAsAWhole(): Modifier = composed {
    var bounds by remember { mutableStateOf(Rect.Zero) }
    this
        .onSizeChanged { bounds = Rect(Offset.Zero, Offset(it.width.toFloat(), it.height.toFloat())) }
        .bringIntoViewResponder(
            remember {
                object : androidx.compose.foundation.relocation.BringIntoViewResponder {
                    override fun calculateRectForParent(localRect: Rect): Rect = bounds
                    override suspend fun bringChildIntoView(localRect: () -> Rect?) {}
                }
            },
        )
}
