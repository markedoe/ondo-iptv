package com.markedoe.ondo.ui.tv

import android.content.res.Configuration
import android.os.SystemClock
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.ripple.RippleAlpha
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RippleConfiguration
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.LocalPinnableContainer
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlin.math.round
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.launch
import com.markedoe.ondo.diagnostics.Diag
import com.markedoe.ondo.diagnostics.DiagEvent
import com.markedoe.ondo.diagnostics.Word

/**
 * Android TV and Google TV: the remote's five-way pad moves a visible focus from item to item (Google's TV app
 * quality, TV-DP), and nothing sits in the 5 % the screen may crop (overscan, TV-OV).
 */
@Composable
fun isTelevision(): Boolean = LocalConfiguration.current.isTelevision

val Configuration.isTelevision: Boolean
    get() = uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION

/**
 * Where a focused item comes to rest, in whole pixels, for every way a TV page scrolls below. Items are placed at whole
 * pixels: one asked to rest between two of them (a third of a page kept within the 5 % margins: 291.6) never gets there.
 * Compose forgives half a pixel to an item alone, but a text field asks twice, for itself and for its caret, and the
 * caret's request, never at its own place while the field is at the field's, kept the scroll going: the page went one
 * pixel up and down without end as long as the remote stayed on the field.
 */
private fun wholePixels(place: Float): Float = round(place)

/**
 * How a row or a list scrolls to the focused item on a TV: its leading edge to 30 % of the way, as the TV's own
 * screens do (the default of Compose on a device with the Leanback feature, made explicit), never to the very edge
 * where its frame would be cut.
 */
@ExperimentalFoundationApi
val TvScrolling: BringIntoViewSpec = object : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        val pivot = wholePixels(0.3f * containerSize)
        // An item taller than the rest of the way from the pivot is aligned with the end instead (when it fits).
        val target = if (size <= containerSize && containerSize - pivot < size) containerSize - size else pivot
        return offset - target
    }
}

/**
 * How a row of cards scrolls on a TV: only once the focused card comes near an edge, and then just enough to show it
 * with the start of the next one beside it (an eighth of the row). Along the cards on screen, only the focus moves;
 * a row that slid at every press, the focus staying in place, made the cards jump under it.
 */
@ExperimentalFoundationApi
val TvRowScrolling: BringIntoViewSpec = object : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        val margin = wholePixels(containerSize / 8)
        val trailing = offset + size - (containerSize - margin)
        return when {
            // Wider than the space between the margins: its leading edge at the margin.
            size > containerSize - 2 * margin -> offset - margin
            offset < margin -> offset - margin
            trailing > 0 -> trailing
            else -> 0f
        }
    }
}

/** [content]'s rows scroll as [TvRowScrolling] says on a TV, where the pages scroll as [TvScrolling] says; elsewhere, as they are. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TvRow(content: @Composable () -> Unit) {
    val spec = LocalBringIntoViewSpec.current
    if (spec === TvScrolling || spec is TvPinnedScrolling || spec is TvPageTopScrolling) {
        CompositionLocalProvider(LocalBringIntoViewSpec provides TvRowScrolling, content = content)
    } else {
        content()
    }
}

/**
 * On a TV, the card with the focus in [row] stays whole on screen when the cards change places under it: back from a film
 * that moved to the front of "Continue watching", say. The row keeps its first card in place then, and the focused one
 * goes wherever its new place is, off screen too. It is scrolled as if the remote had just reached the card. The card a
 * page gives the focus back to ([FocusMemory.restore]) is brought on screen likewise, for it to take it. A row at its
 * start stays there: a card that comes first shows. [cards]: the cards' keys in the page's focus memory, in their order,
 * the first ones of the row. [awaited]: the remote waits for the row, gone with the card it was on, to come back
 * ([FocusMemory.awaiting]); false, it goes to the page's first item.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun KeepsFocusedCardWhole(row: LazyListState, awaited: Boolean = true, cards: () -> List<String>) {
    if (!isTelevision()) return
    val order = cards()
    val memory = LocalFocusMemory.current
    val seen = remember { SeenOrder(order) }
    if (seen.order != order) {
        seen.order = order
        Snapshot.withoutReadObservation {
            if (row.firstVisibleItemIndex == 0 && row.firstVisibleItemScrollOffset == 0) row.requestScrollToItem(0)
        }
    }
    // Before the cards themselves change (they are composed as the row is laid out): the card with the focus gone, the
    // remote goes on from beside it.
    SideEffect { if (awaited) memory?.row(row, order) }
    DisposableEffect(memory, row) { onDispose { memory?.rowLeft(row) } }
    val restoring = memory?.restore
    LaunchedEffect(order, restoring) {
        val index = order.indexOf(restoring ?: memory?.last ?: return@LaunchedEffect)
        if (index < 0) return@LaunchedEffect
        // Laid out in their new order.
        withFrameNanos { }
        // Other cards since (another season shown): their own scroll follows, this one would carry their row away.
        if (seen.order != order) return@LaunchedEffect
        val shown = row.layoutInfo
        val width = shown.viewportSize.width
        val card = shown.visibleItemsInfo.firstOrNull { it.index == index }
        if (card == null) {
            row.scrollToItem(index, -(width / 8 + shown.viewportStartOffset))
        } else {
            val distance = TvRowScrolling.calculateScrollDistance((card.offset - shown.viewportStartOffset).toFloat(), card.size.toFloat(), width.toFloat())
            if (distance != 0f) row.scrollBy(distance)
        }
    }
}

/**
 * A page of rows ([KeepsFocusedCardWhole]) whose rows come and go (Home, the Movies and Series tabs, as the catalogue is
 * refreshed): the row of the card the focus goes back to is brought into view for it to take it, and the page says what
 * [FocusEntry] needs while that row is not there. [rows]: each row's place in [list] and its cards' keys, in their order;
 * asked for only when needed. [shown]: what changes when they do. [busy]: the catalogue is being read or fetched.
 */
@Composable
fun KeepsFocusInItsRow(list: LazyListState, shown: Any?, busy: Boolean, rows: () -> List<Pair<Int, List<String>>>) {
    if (!isTelevision()) return
    val memory = LocalFocusMemory.current ?: return
    val now by rememberUpdatedState(rows)
    val working by rememberUpdatedState(busy)
    DisposableEffect(memory) {
        val page = FocusMemory.Rows(busy = { working }, all = { now().map { it.second } })
        memory.page = page
        onDispose { if (memory.page === page) memory.page = null }
    }
    val restoring = memory.restore
    LaunchedEffect(restoring, shown) {
        if (restoring == null) return@LaunchedEffect
        val index = now().firstOrNull { memory.expectedIn(it.second) }?.first ?: return@LaunchedEffect
        withFrameNanos { }
        if (memory.restore != restoring || index >= list.layoutInfo.totalItemsCount) return@LaunchedEffect
        if (list.layoutInfo.visibleItemsInfo.none { it.index == index }) list.scrollToItem(index)
    }
}

/** The order of a row's cards the last time it was composed ([KeepsFocusedCardWhole]). */
private class SeenOrder(var order: List<String>)

/**
 * How a page's rows scroll under a header pinned above them ([TvFocusHeader]): each row has one place, its focused card
 * [lead] pixels below the list's top (room for its row's name above it), wherever the remote comes from. The first one
 * keeps the list at its very top when it shows whole there, right below the header: [scrolled], how far down the list is
 * in pixels, null when not known, and [firstEnd], where the list's first item ends with the list at its top. Only the
 * first: on a tall window a short second row shows whole there too, and [scrolled] is known on the way down to it but
 * not on the way back up.
 *
 * The answer never depends on how much of the card shows now: a scroll asks again at every frame and stops at the first
 * 0, so "already whole in view: stay" left the row wherever it first showed whole, lower or higher with the frames'
 * pace, the row above it still half on screen. Its grown frame ([CARD_FOCUS_SCALE]) stays at least [edge] pixels above
 * the list's bottom. A list that runs to the screen's bottom keeps the 5 % a TV may crop as its [edge]: a focused card
 * never touches the screen's bottom. [firstEdge]: the first row's own, with the list at its top, where nothing scrolled it
 * as the page opened: a list that stops short of the screen's bottom needs none.
 */
@ExperimentalFoundationApi
class TvPinnedScrolling(
    private val lead: Float,
    private val edge: Float = 0f,
    private val firstEnd: () -> Float = { 0f },
    private val firstEdge: Float = edge,
    private val scrolled: () -> Float? = { null },
) : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        // Where the card's own end may come at most: its frame drawn grown around its middle stays above the edge.
        val end = containerSize - edge - size * CARD_FOCUS_SPILL
        val down = scrolled()
        if (down != null && offset + down < firstEnd() && offset + down + size <= end + edge - firstEdge) return if (down == 0f) 0f else -down
        return offset - wholePixels(lead.coerceAtMost((end - size).coerceAtLeast(0f)))
    }
}

/**
 * How a grid of posters scrolls under a header pinned above it ([TvFocusHeader]): by whole rows. The focused poster's
 * row always comes [lead] below the grid's top, its start the pivot, even when it already shows whole: the row above
 * it is then wholly gone, never left cut under the header, and the focused row is never left cut at the bottom (a
 * scroll stopped "just enough" leaves both).
 */
@ExperimentalFoundationApi
class TvRowPivotScrolling(private val lead: Float) : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = offset - wholePixels(lead)
}

/**
 * How a page scrolls that starts with words the remote does not stop on (a Home without a carousel: the playlist's name,
 * then the rows): an item that shows whole with the page at its very top, [edge] pixels clear of the screen's bottom,
 * brings the page there, so its first row never leaves those words cut under the top bar, as it is opened or on the way
 * back up; the others as [TvScrolling] says. [scrolled]: how far down the page is, in pixels; null when not known.
 */
@ExperimentalFoundationApi
class TvPageTopScrolling(private val edge: Float, private val scrolled: () -> Float?) : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        val down = scrolled()
        if (down != null && offset + down + size * (1 + CARD_FOCUS_SPILL) <= containerSize - edge) return if (down == 0f) 0f else -down
        return TvScrolling.calculateScrollDistance(offset, size, containerSize)
    }
}

/** [content]'s list scrolls as [TvPageTopScrolling] says on a TV; elsewhere, as it is. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TvPageTopList(edge: Dp, scrolled: () -> Float?, content: @Composable () -> Unit) {
    if (LocalBringIntoViewSpec.current !== TvScrolling) {
        content()
        return
    }
    val edgePixels = with(LocalDensity.current) { edge.toPx() }
    val down by rememberUpdatedState(scrolled)
    val spec = remember(edgePixels) { TvPageTopScrolling(edgePixels) { down() } }
    CompositionLocalProvider(LocalBringIntoViewSpec provides spec, content = content)
}

/**
 * [content]'s list scrolls as [TvPinnedScrolling] says on a TV, the focused card [lead] below its top and clear of
 * [edge] at its bottom ([scrolled]: how far down the list is, when known; [firstEnd]: where its first item ends;
 * [firstEdge]: the first row's [edge], the list at its top), or with [byRows] as [TvRowPivotScrolling]
 * says, the focused row's start at [lead]; elsewhere, as it is.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TvPinnedHeaderList(
    lead: Dp,
    byRows: Boolean = false,
    edge: Dp = 0.dp,
    firstEdge: Dp = edge,
    firstEnd: () -> Float = { 0f },
    scrolled: () -> Float? = { null },
    content: @Composable () -> Unit,
) {
    if (LocalBringIntoViewSpec.current !== TvScrolling) {
        content()
        return
    }
    val density = LocalDensity.current
    val pixels = with(density) { lead.toPx() }
    val edgePixels = with(density) { edge.toPx() }
    val firstEdgePixels = with(density) { firstEdge.toPx() }
    val down by rememberUpdatedState(scrolled)
    val end by rememberUpdatedState(firstEnd)
    val spec = remember(pixels, edgePixels, firstEdgePixels, byRows) {
        if (byRows) TvRowPivotScrolling(pixels) else TvPinnedScrolling(pixels, edgePixels, firstEnd = { end() }, firstEdge = firstEdgePixels) { down() }
    }
    CompositionLocalProvider(LocalBringIntoViewSpec provides spec, content = content)
}

/**
 * Keeps the lazy list's item this is called in composed and placed while it is scrolled out above the top. Under a
 * pinned header ([TvPinnedScrolling]) the first row's card lands where the items above it were (a grid's Sort button
 * and filter): kept, the remote's Up still reaches them instead of jumping to the top bar.
 */
@Composable
fun KeptForTheRemote() {
    val container = LocalPinnableContainer.current
    DisposableEffect(container) {
        val handle = container?.pin()
        onDispose { handle?.release() }
    }
}

/** How much a focused poster or row grows ([focusFrame]): its frame drawn larger than its place. */
const val FOCUS_GROW = 1.06f

/** How much a focused card grows (Compose for TV's card scale), around its middle: its frame drawn larger than its place. */
const val CARD_FOCUS_SCALE = 1.08f

/** How far a focused card's grown frame reaches past either end of its place, as a share of its length. */
const val CARD_FOCUS_SPILL = (CARD_FOCUS_SCALE - 1f) / 2f

/** The margins Google asks TV layouts to keep clear (5 % of a 960 × 540 dp screen). */
val TvSafeArea = PaddingValues(horizontal = 48.dp, vertical = 27.dp)

/**
 * The whole app on a TV: Compose for TV's theme in Ondo's colours, the dark ground across the whole screen, and lists
 * scrolling the focused item to a third of the way ([TvScrolling]). The pages keep clear of the 5 % the screen may crop
 * themselves ([tvSafeArea]), so pictures can still run to the edges. Elsewhere, [content] as it is.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TelevisionFrame(content: @Composable () -> Unit) {
    if (!isTelevision()) {
        content()
        return
    }
    val heldOk = remember { HeldOk() }
    OndoTvTheme {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).dropsRestOfHeldOk(heldOk)) {
            // Material's text outside a surface takes the light colour of the dark ground (no scaffold around pages).
            CompositionLocalProvider(
                LocalBringIntoViewSpec provides TvScrolling,
                LocalContentColor provides MaterialTheme.colorScheme.onBackground,
                LocalKeyboardHandoff provides remember { KeyboardHandoff() },
                LocalHeldOk provides heldOk,
                content = content,
            )
        }
    }
}

/**
 * OK held on an item that leaves the page with its long press (a channel taken out of My List while My List is
 * shown): the rest of that press, OK repeated then let go, would reach the item that takes the focus next, as a click
 * or as a long press of its own. The long press [arm]s it, and the TV's frame drops OK from then until it is let go.
 * A new press of OK works as always.
 */
class HeldOk {
    internal var armed = false

    /** Only when the item leaves: the item that stays needs the rest of its press (its own key up). */
    fun arm() {
        armed = true
    }
}

/** The TV's [HeldOk]; none elsewhere. */
val LocalHeldOk = staticCompositionLocalOf<HeldOk?> { null }

private fun Modifier.dropsRestOfHeldOk(held: HeldOk): Modifier = onPreviewKeyEvent { event ->
    when {
        !held.armed || !event.isOk -> false
        // A new press: the held one ended where it could not be seen (a dialog's window).
        event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0 -> {
            held.armed = false
            false
        }
        else -> {
            if (event.type == KeyEventType.KeyUp) held.armed = false
            true
        }
    }
}

private val KeyEvent.isOk: Boolean
    get() = key == Key.DirectionCenter || key == Key.Enter || key == Key.NumPadEnter

/**
 * On a TV, keeps a page clear of the 5 % the screen may crop (TV-OV). A [tab] page runs up to the screen's top, under
 * the top bar, and keeps clear of it with its list's padding ([tvTopBarSpace]). Elsewhere, nothing.
 */
fun Modifier.tvSafeArea(tab: Boolean = false): Modifier = composed {
    if (!isTelevision()) return@composed this
    padding(
        // A tab's rows keep a gutter of their own (24 dp): their text then starts where Home's and the top bar's do.
        start = if (tab) TvTokens.ContentStart - 24.dp else TvTokens.EdgeEnd,
        top = if (tab) 0.dp else TvTokens.EdgeTop,
        end = TvTokens.EdgeEnd,
        bottom = TvTokens.EdgeTop,
    )
}

/**
 * The state layer Material components draw when they have the focus, strong enough to be seen from the sofa
 * (Material's own is 10 %), for every device: a keyboard or a remote moves the focus on phones and tablets too.
 */
private val FocusRipple = RippleConfiguration(
    rippleAlpha = RippleAlpha(draggedAlpha = 0.16f, focusedAlpha = 0.32f, hoveredAlpha = 0.08f, pressedAlpha = 0.10f),
)

@Composable
fun ProvideFocusRipple(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalRippleConfiguration provides FocusRipple, content = content)
}

/**
 * A frame around the focused item, slightly enlarged, for cards and rows that are not Material components. Put it
 * before the item's `clickable` (and before its `clip`): it follows the focus of what comes after it. Without
 * [frame], the item only grows (buttons that change colour with the focus).
 */
fun Modifier.focusFrame(shape: Shape = RoundedCornerShape(12.dp), grow: Float = FOCUS_GROW, frame: Boolean = true): Modifier = composed {
    var focused by remember { mutableStateOf(false) }
    this
        .onFocusChanged { focused = it.isFocused }
        .grownFrame(focused, shape, grow, frame)
}

/**
 * The same frame ([focusFrame]) drawn inside the item's `clickable`, put after it: it follows the focus [interaction]
 * reports. The item's place, the one a list scrolls into view, is then its place at rest, never its grown frame: the
 * next card along a row is asked in at the size its neighbour had at rest, and the rows never move under it (as the
 * TV cards scale inside their focus target).
 */
fun Modifier.focusFrame(interaction: InteractionSource, shape: Shape = RoundedCornerShape(12.dp), grow: Float = FOCUS_GROW): Modifier = composed {
    val focused by interaction.collectIsFocusedAsState()
    grownFrame(focused, shape, grow, frame = true)
}

private fun Modifier.grownFrame(focused: Boolean, shape: Shape, grow: Float, frame: Boolean): Modifier = composed {
    val scale by animateFloatAsState(if (focused) grow else 1f, label = "focusScale")
    val color = if (focused && frame) MaterialTheme.colorScheme.onBackground else Color.Transparent
    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .border(3.dp, color, shape)
}

/**
 * A line of items beside each other on a TV (a row of cards, a line of buttons or chips): Left and Right move along it
 * and stop at its ends. Without it, Compose takes them past an end to whatever reaches further that way anywhere on the
 * page, a line above or below or the top bar. [start] or [end] false: that way out leads somewhere (Settings' sections,
 * before its rows: on their left, on their right in Arabic). Elsewhere, nothing.
 */
fun Modifier.keepsToItsLine(start: Boolean = true, end: Boolean = true): Modifier = composed {
    if (!isTelevision()) return@composed this
    val leftToRight = LocalLayoutDirection.current == LayoutDirection.Ltr
    val kept = listOfNotNull(
        FocusDirection.Left.takeIf { if (leftToRight) start else end },
        FocusDirection.Right.takeIf { if (leftToRight) end else start },
    )
    focusProperties { onExit = { if (requestedFocusDirection in kept) cancelFocusChange() } }.focusGroup()
}

/**
 * Where the items of a wrapped group ([TvWrappedLines]) are, to know which end a line: the group is one container, whose
 * edge a short line does not reach. Looked at when the remote moves, never while the page is laid out or drawn.
 */
@Stable
internal class WrappedLines {
    private val items = HashMap<Any, LayoutCoordinates>()

    fun place(item: Any, at: LayoutCoordinates) {
        items[item] = at
    }

    fun leave(item: Any) {
        items.remove(item)
    }

    /** Nothing is beside [item] on its own line, on its left ([left]) or on its right. */
    fun isAnEnd(item: Any, left: Boolean): Boolean {
        val own = items[item]?.takeIf { it.isAttached } ?: return false
        val root = own.findRootCoordinates()
        fun place(at: LayoutCoordinates) = root.localBoundingBoxOf(at, clipBounds = false)
        val here = place(own)
        return items.none { (other, at) ->
            if (other == item || !at.isAttached) return@none false
            val there = place(at)
            there.top < here.bottom && there.bottom > here.top && if (left) there.center.x < here.center.x else there.center.x > here.center.x
        }
    }
}

/** The wrapped group an item is in, on a TV; null elsewhere. */
internal val LocalWrappedLines = staticCompositionLocalOf<WrappedLines?> { null }

/**
 * An item of [TvWrappedLines]: Left and Right stop at the two ends of its own line, rather than going from the end of a
 * short one to a longer one. Outside such a group, nothing.
 */
fun Modifier.onAWrappedLine(): Modifier = composed {
    val lines = LocalWrappedLines.current ?: return@composed this
    val item = remember { Any() }
    DisposableEffect(lines) { onDispose { lines.leave(item) } }
    onPlaced { lines.place(item, it) }.focusProperties {
        if (lines.isAnEnd(item, left = true)) left = FocusRequester.Cancel
        if (lines.isAnEnd(item, left = false)) right = FocusRequester.Cancel
    }
}

/** An item alone on its line on a TV (a channel of a list, with nothing to focus beside it): Left and Right do nothing. */
fun Modifier.aloneOnItsLine(): Modifier = composed {
    if (!isTelevision()) return@composed this
    focusProperties {
        left = FocusRequester.Cancel
        right = FocusRequester.Cancel
    }
}

/**
 * The item [key] of [grid] on a TV: Left and Right stop at the two ends of its line, a last line that is not full
 * included ([keepsToItsLine], for a grid, whose lines have no container of their own). Its place is read when the remote
 * moves, never as the grid scrolls.
 */
fun Modifier.keepsToItsLine(grid: LazyGridState, key: Any): Modifier = composed {
    if (!isTelevision()) return@composed this
    focusProperties {
        Snapshot.withoutReadObservation {
            val shown = grid.layoutInfo.visibleItemsInfo
            val own = shown.firstOrNull { it.key == key } ?: return@withoutReadObservation
            if (shown.none { it.row == own.row && it.column < own.column }) start = FocusRequester.Cancel
            if (shown.none { it.row == own.row && it.column > own.column }) end = FocusRequester.Cancel
        }
    }
}

/**
 * A single-line text field on a TV ([rememberTvTextField]): give it [readOnly] and [modifier]. Elsewhere, both leave
 * the field as it is. [editing]: its keyboard is open (OK pressed); [stop] closes it, the remote staying on the field.
 */
@Stable
class TvTextField internal constructor(private val television: Boolean) {
    var editing by mutableStateOf(false)
        private set
    val readOnly: Boolean get() = television && !editing
    var modifier: Modifier = Modifier
        internal set
    internal var onEdit: () -> Unit = {}
    internal var hide: () -> Unit = {}

    internal fun edit() {
        editing = true
        onEdit()
    }

    /** The keyboard closes; the field reads again until OK. */
    fun stop() {
        if (!editing) return
        editing = false
        hide()
    }

    internal fun left() {
        editing = false
    }
}

/**
 * A single-line text field on a TV: its keyboard opens when the viewer presses OK on it, not when the remote passes
 * over it (the keyboard would then take the remote's arrows until closed, empty). Until OK the field is read-only:
 * Compose's text fields open the keyboard as soon as they take the focus otherwise. Up and Down move on from the
 * field, and Left and Right too until OK, from whatever device they come (a phone used as the TV's remote sends its
 * arrows from a virtual device, which Compose keeps in a text field). Back closes the keyboard and leaves the remote on
 * the field, as does the keyboard closing by itself (its own Back key). [onEdit] runs each time typing starts (the
 * caret goes to the end, [TvTextInput]). Elsewhere, nothing changes.
 */
@Composable
fun rememberTvTextField(openOnFirstFocus: Boolean = false, onEdit: () -> Unit = {}): TvTextField {
    val television = isTelevision()
    val field = remember(television) { TvTextField(television) }
    if (!television) return field
    val currentOnEdit by rememberUpdatedState(onEdit)
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val handoff = LocalKeyboardHandoff.current
    // [openOnFirstFocus]: the first time the field has the remote on this page, it is ready to type, keyboard open
    // (Search). Not again when the viewer comes back to it from the results.
    var opened by rememberSaveable { mutableStateOf(false) }
    var showKeyboard by remember { mutableStateOf(false) }
    // A Back that closed the keyboard: its release is the field's too (not the page's).
    var backTaken by remember { mutableStateOf(false) }
    field.onEdit = { currentOnEdit() }
    field.hide = { keyboard?.hide() }
    LaunchedEffect(showKeyboard) {
        if (showKeyboard) {
            // Once the field is writable (the next frame).
            withFrameNanos { }
            keyboard?.show()
            showKeyboard = false
        }
    }
    // The keyboard closed by itself (Back on the TV's keyboard, which takes that key first): the field reads again, so
    // the next Back closes the page. Read outside the composition: the fields do not recompose as the keyboard moves.
    val ime = WindowInsets.ime
    val density = LocalDensity.current
    val editing = field.editing
    LaunchedEffect(editing) {
        if (!editing) return@LaunchedEffect
        snapshotFlow { ime.getBottom(density) > 0 }.dropWhile { !it }.first { !it }
        field.left()
    }
    field.modifier = Modifier
        .onFocusChanged {
            // On from the field before with its keyboard open (Next, [TvTextInput]): typing goes on here.
            if (it.isFocused) {
                if (handoff.take()) {
                    field.edit()
                } else if (openOnFirstFocus && !opened) {
                    opened = true
                    field.edit()
                    showKeyboard = true
                }
            } else {
                field.left()
            }
        }
        .onPreviewKeyEvent { event ->
            val down = event.type == KeyEventType.KeyDown
            when {
                event.key == Key.Back && down && field.editing -> {
                    field.stop()
                    backTaken = true
                    true
                }
                event.key == Key.Back && !down && backTaken -> {
                    backTaken = false
                    true
                }
                !down -> false
                event.key == Key.DirectionDown -> focusManager.moveFocus(FocusDirection.Down)
                event.key == Key.DirectionUp -> focusManager.moveFocus(FocusDirection.Up)
                // Until OK, Left and Right go to what is beside the field (a button, a secret's Show).
                !field.editing && event.key == Key.DirectionLeft -> focusManager.moveFocus(FocusDirection.Left)
                !field.editing && event.key == Key.DirectionRight -> focusManager.moveFocus(FocusDirection.Right)
                // OK: the field becomes writable and its keyboard opens (again, once closed). Enter too, the first time
                // only: then it is the keyboard's own action key (Done, Next), for the field.
                event.key == Key.DirectionCenter || (!field.editing && (event.key == Key.Enter || event.key == Key.NumPadEnter)) -> {
                    field.edit()
                    keyboard?.show()
                    true
                }
                else -> false
            }
        }
    return field
}

/** The keyboard handed from a field to the next one by its Next key, for a moment (the focus moves after it). */
class KeyboardHandoff(private val clock: () -> Long = { SystemClock.uptimeMillis() }) {
    private var until = 0L

    fun give() {
        until = clock() + 1_000
    }

    fun take(): Boolean = (clock() < until).also { until = 0 }
}

val LocalKeyboardHandoff = staticCompositionLocalOf { KeyboardHandoff() }

/**
 * For the keyboard's action key of a single-line field: on a TV, moves the focus from the field to what is below it,
 * and tells whether it did. A phone used as the TV's remote sends its arrows from a virtual device, which Compose keeps
 * in a text field (it moves the focus out only for a physical D-pad): the action key is then the way on. Elsewhere,
 * false.
 */
@Composable
fun rememberLeaveField(): () -> Boolean {
    val television = isTelevision()
    val focusManager = LocalFocusManager.current
    return { television && focusManager.moveFocus(FocusDirection.Down) }
}

/**
 * On a TV, the focus enters [content] when nothing in it has the focus once it shows (a page without its own first
 * item, or one still loading): the remote's first press then moves from something on screen. That place is not one
 * the viewer chose: the page's first item still takes the focus when it shows (see [focusMemory]). Elsewhere,
 * [content] as it is.
 */
@Composable
fun FocusEntry(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    if (!isTelevision()) {
        Box(modifier) { content() }
        return
    }
    val requester = remember { FocusRequester() }
    var hasFocus by remember { mutableStateOf(false) }
    val mode = LocalInputModeManager.current.inputMode
    val memory = LocalFocusMemory.current
    val bar = LocalTvTopBar.current
    val currentBar by rememberUpdatedState(bar)
    // The page is back, and nothing pressed since: the remote is on the item the viewer left. Tied to what happens, not to
    // a time: it takes the focus as it shows, and each time something else took it (the page that closes, the top bar when
    // the item that had it leaves the screen), until the page is whole on screen with the focus in it, or a key is pressed.
    LaunchedEffect(memory, mode) {
        if (memory == null) return@LaunchedEffect
        snapshotFlow {
            when {
                memory.owed == null || memory.moved || !memory.takesFocus -> null
                hasFocus -> if (memory.resumed) SETTLED else null
                else -> memory.arrivals
            }
        }.collectLatest { arrival ->
            when (arrival) {
                null -> Unit
                SETTLED -> {
                    repeat(2) { withFrameNanos { } }
                    memory.settled()
                }
                else -> repeat(ARRIVAL_FRAMES) {
                    if (currentBar?.browsing == true || hasFocus || memory.focusLast()) return@collectLatest
                    withFrameNanos { }
                }
            }
        }
    }
    // Back, and that item not on the page any more: its first item.
    LaunchedEffect(memory?.returns) {
        if (memory == null || memory.returns == 0) return@LaunchedEffect
        repeat(RETURN_CHECKS) { check ->
            delay(RETURN_CHECK_MS)
            if (memory.moved || memory.away || currentBar?.browsing == true) return@LaunchedEffect
            if (hasFocus || memory.focusLast()) return@repeat
            // Its row is still to come: the remote waits for it.
            if (memory.waitsForRow()) return@LaunchedEffect
            if (check < RETURN_CHECKS - 1) return@repeat
            // That item is not on the page any more.
            if (runCatching { requester.requestFocus() }.getOrDefault(false)) memory.given()
        }
    }
    // Again when the item with the focus leaves the page with it ([FocusMemory.dropped]).
    LaunchedEffect(mode, memory?.drops) {
        // The page's own first item (or the one to come back to) takes it first; the content may still be loading.
        repeat(50) {
            // Never as the page leaves the screen, its content late: it took the focus back from the page under it, and left
            // it on the top bar as it went.
            if (memory != null) snapshotFlow { memory.takesFocus }.first { it }
            delay(100)
            if (memory?.takesFocus == false) return@repeat
            // A page opened as the remote moves along the top bar leaves the focus there (OK on its tab goes in).
            if (hasFocus || bar?.browsing == true) return@LaunchedEffect
            // Never on whatever comes first (Play) while the row of the card left is still to come.
            if (memory?.awaiting == true || memory?.waitsForRow() == true) return@LaunchedEffect
            if (runCatching { requester.requestFocus() }.getOrDefault(false)) {
                memory?.given()
                Diag.event(DiagEvent.FOCUS, "what" to Word("placed"), "screen" to Word(Diag.screen))
            }
        }
        if (!hasFocus) Diag.event(DiagEvent.FOCUS, "what" to Word("nowhere"), "screen" to Word(Diag.screen))
    }
    // The card with the focus went with its row (emptied as the catalogue is refreshed, the page itself loading again):
    // the remote waits on nothing, where OK does nothing, until the row is back.
    val awaiting = memory?.awaiting == true
    val place = remember { FocusRequester() }
    var placeHasFocus by remember { mutableStateOf(false) }
    LaunchedEffect(memory?.waits) {
        if (memory == null) return@LaunchedEffect
        var still = 0
        while (memory.awaiting) {
            withFrameNanos { }
            if (currentBar?.browsing == true) {
                memory.stopWaiting()
                return@LaunchedEffect
            }
            if (memory.awaiting && !hasFocus && memory.takesFocus) runCatching { place.requestFocus() }
            delay(WAIT_CHECK_MS)
            // The page is whole, and the row not in it: it is not coming back.
            still = if (memory.page?.busy?.invoke() == false) still + 1 else 0
            if (still >= WAIT_CHECKS && memory.awaiting) {
                memory.giveUpRow()
                still = 0
            }
        }
    }
    Box(
        modifier
            .onPreviewKeyEvent {
                if (it.type == KeyEventType.KeyDown) memory?.viewerMoved()
                false
            }
            .focusRequester(requester)
            .onFocusChanged { hasFocus = it.hasFocus }
            .focusGroup(),
    ) {
        content()
        if (memory != null && (awaiting || placeHasFocus)) {
            DisposableEffect(Unit) { onDispose { placeHasFocus = false } }
            Box(
                Modifier
                    .size(1.dp)
                    .focusRequester(place)
                    .onFocusChanged { placeHasFocus = it.isFocused }
                    // A key pressed there does nothing but put the remote on a card; Back is the page's.
                    .onPreviewKeyEvent { event ->
                        if (!memory.awaiting || event.key !in REMOTE_KEYS) return@onPreviewKeyEvent false
                        // Nothing on the page yet: Up still goes to the bar.
                        if (!memory.hasRows()) {
                            if (event.key != Key.DirectionUp) return@onPreviewKeyEvent true
                            memory.stopWaiting()
                            return@onPreviewKeyEvent false
                        }
                        if (event.type == KeyEventType.KeyDown) memory.giveUpRow()
                        true
                    }
                    .testTag(FOCUS_WAITS_TAG)
                    .focusable(),
            )
        }
    }
}

/** Where the remote waits for the card it was on, its row gone for now ([FocusEntry]). */
const val FOCUS_WAITS_TAG = "focusWaits"

/** The keys that move the remote or choose. */
private val REMOTE_KEYS = setOf(Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight, Key.DirectionCenter, Key.Enter, Key.NumPadEnter)

/** How often the remote waiting for a row looks for it, and how many times on a page that is whole. */
private const val WAIT_CHECK_MS = 100L
private const val WAIT_CHECKS = 15

/** The page is back, whole, with the focus in it: nothing is left to give ([FocusEntry]). */
private const val SETTLED = -1

/** How many frames an item that just showed is given to take the focus: it can once it is laid out. */
private const val ARRIVAL_FRAMES = 10

/** How many times, and how often, a page that came back without its item looks whether the remote is on it ([FocusEntry]). */
private const val RETURN_CHECKS = 10
private const val RETURN_CHECK_MS = 50L

/**
 * Where the focus was on a page, kept across navigation: back from a detail page, the remote lands on the card it
 * left, not on the first one. [restore] is the key to give the focus back to, once.
 */
@Stable
class FocusMemory(key: String? = null, beside: List<String> = emptyList()) {
    var last: String? = key
        private set
    var restore: String? by mutableStateOf(key)
        private set

    /** Whether [last] is where the viewer moved to, rather than where the focus was put for them ([given]). */
    var chosen: Boolean = true
        private set

    fun focused(key: String) {
        // On the way back ([comingBack]), a place the viewer moves to counts already.
        if (leaving && !(coming && moved)) return
        last = key
        chosen = true
        // Something else took it while a row was awaited: the card of that row no longer does.
        if (awaiting && restore != key) restore = null
        awaiting = false
        if (key != stand) lost = null
        if (key != owed) owed = null
        // It has it back, whoever gave it: nothing is left to give later, as its row comes back on screen.
        if (restore == key) restore = null
        if (restore == null) entering = null
    }

    /** What the page of rows ([KeepsFocusInItsRow]) says of itself: whether more is coming, and its rows' keys. */
    internal class Rows(val busy: () -> Boolean, val all: () -> List<List<String>>)

    /** The page's rows; null while the page is not drawn (still loading), or has none. */
    internal var page: Rows? = null

    /** The item that has the focus now, on this page. */
    internal var holder: String? = null

    /** The rows on screen and their cards' keys ([KeepsFocusedCardWhole]). */
    private val rows = HashMap<Any, List<String>>()

    /** The row the viewer's card was last in, once the card is gone from it, or the row is gone: its order then. */
    private var around: List<String> = beside

    /** The card the viewer was on, gone from its row, the focus on the one beside it ([stand]): back, it has it again. */
    private var lost: String? = null
    private var stand: String? = null

    /** The card with the focus went with its row: the remote waits for the row to come back ([FocusEntry]). */
    internal var awaiting: Boolean by mutableStateOf(false)
        private set

    /** How many times it started to. */
    internal var waits: Int by mutableIntStateOf(0)
        private set

    /**
     * The cards of [row] are now [order]. The viewer's card gone from it (a film seen to its end, a refresh), the next one
     * still there stands for it, else the one before, else the one now in its place; it comes back to it if the title
     * does, until a key is pressed.
     */
    internal fun row(row: Any, order: List<String>) {
        val before = rows.put(row, order)
        if (before == order) return
        lost?.takeIf { it in order }?.let { back ->
            lost = null
            stand?.let { moveTo(it, back) }
            return
        }
        // The remote still on its way into the row (another season shown meanwhile): from the card it is on to where it enters
        // the row now.
        val wanted = entering?.invoke()?.takeIf { it in order }
        val key = holder?.takeIf { wanted != null && before != null && it in before } ?: restore ?: last?.takeIf { chosen } ?: return
        if (key in order || order.isEmpty()) return
        val old = before?.takeIf { key in it } ?: around.takeIf { key in it && it.any { card -> card in order } } ?: return
        val at = old.indexOf(key)
        val beside = wanted ?: old.drop(at + 1).firstOrNull { it in order } ?: old.take(at).lastOrNull { it in order } ?: order[at.coerceAtMost(order.lastIndex)]
        around = old
        if (lost == null) lost = key
        stand = beside
        moveTo(key, beside)
    }

    /** The place [from] is now [to]'s: the focus goes there when it was there, or was about to be. */
    private fun moveTo(from: String, to: String) {
        val had = holder == from
        if (restore == from || (!leaving && (had || awaiting))) {
            // The card with the focus is about to go: it is handed on whatever is pressed meanwhile.
            returning = if (had) null else to
            restore = to
        }
        if (owed == from) owed = to
        if (leaving || !had) last = to
    }

    /** [row] left the screen: its order is kept while the viewer's card was in it. */
    internal fun rowLeft(row: Any) {
        val order = rows.remove(row) ?: return
        if ((restore ?: last) in order) around = order
    }

    /** The row [key] is in, or was in when it went. Its See all card is not among the cards ([KeepsFocusedCardWhole]). */
    private fun rowOf(key: String): List<String>? =
        rows.values.firstOrNull { key in it } ?: around.takeIf { key in it } ?: listOf(key).takeIf { key.endsWith(SEE_ALL_KEY) }

    /** Whether the row of [cards] is the one of the item waiting for the focus. */
    internal fun expectedIn(cards: List<String>): Boolean {
        val key = restore ?: return false
        return key in cards || (key.endsWith(SEE_ALL_KEY) && cards.any { it.startsWith(key.removeSuffix(SEE_ALL_KEY) + ":") }) ||
            (key in around && around.any { it in cards })
    }

    /** The item waiting for the focus is a row's card, not on screen: the remote waits for it. False: no such item. */
    internal fun waitsForRow(): Boolean {
        val key = restore ?: return false
        around = rowOf(key) ?: return false
        if (!awaiting) waits++
        awaiting = true
        return true
    }

    /** The viewer went elsewhere (along the top bar) while a row was awaited. */
    internal fun stopWaiting() {
        awaiting = false
        restore = null
        owed = null
        lost = null
    }

    /** Whether the page has a card to go to. */
    internal fun hasRows(): Boolean = page?.all?.invoke().orEmpty().any { it.isNotEmpty() }

    /**
     * The awaited row is not coming, or the viewer pressed a key meanwhile: the first card of a row of the same kind, else
     * of the page's first row. No row at all: the page's first item.
     */
    internal fun giveUpRow() {
        val kind = (restore ?: last)?.substringBefore(':')
        val all = page?.all?.invoke().orEmpty().filter { it.isNotEmpty() }
        val row = all.firstOrNull { it.first().substringBefore(':') == kind } ?: all.firstOrNull()
        lost = null
        owed = null
        returning = null
        if (row == null) {
            restore = null
            awaiting = false
            chosen = false
            drops++
            return
        }
        around = row
        restore = row.first()
    }

    /**
     * The page is leaving (another page opens over it, its fade still showing it), or not shown: where the focus goes
     * on it meanwhile (the item that had it gone, the page coming back under the one closing) is no place the viewer
     * chose. The item they left stays [last], and gets the focus back when the page is shown again ([cameBack]).
     */
    internal var leaving: Boolean by mutableStateOf(false)

    /** Not on screen (another page over it, or Ondo in the background): it takes no focus back until it starts again. */
    internal var away: Boolean by mutableStateOf(false)

    /** Whole on screen, nothing over it nor closing over it. */
    internal var resumed: Boolean by mutableStateOf(false)

    /** Whether the page may take the focus: on screen, or coming back to it; never on its way out, whatever loads in it. */
    internal val takesFocus: Boolean get() = !away && (!leaving || coming)

    /** The item the viewer left, to have the focus until the page is whole again ([settled]) or a key is pressed. */
    internal var owed: String? by mutableStateOf(key)
        private set

    /** How many times the item [owed] showed ([attach]). */
    internal var arrivals: Int by mutableIntStateOf(0)
        private set

    internal fun settled() {
        owed = null
    }

    /** A key was pressed since the page came back: the remote stays where the viewer takes it. */
    internal var moved: Boolean by mutableStateOf(false)

    /** The [restore] a return set ([giveBack]), as opposed to one an item was handed ([handTo]). */
    private var returning: String? = null

    /** Which item the remote enters a row at, while it waits for that item to show ([enterAt]). */
    private var entering: (() -> String?)? = null

    /**
     * A key pressed on the page: the viewer goes on from where the remote is. The item left, not on screen yet, no longer
     * takes the focus when it shows; one handed the focus since ([handTo]) still does.
     */
    internal fun viewerMoved() {
        moved = true
        lost = null
        owed = null
        entering = null
        // Waiting for a row, the key puts the remote on a card itself ([FocusEntry]).
        if (awaiting) return
        if (returning != null && restore == returning) restore = null
        returning = null
    }

    /** On its way back, the page over it still fading out ([comingBack]). */
    internal var coming: Boolean by mutableStateOf(false)

    /** How many times the page came back with an item to give the focus back to ([FocusEntry] sees to it). */
    internal var returns: Int by mutableIntStateOf(0)
        private set

    /**
     * The page over this one closes, before its fade ends (Back pressed as that page faded in: this one was never taken
     * down): [last] takes the focus at once, as it does on a page built anew, rather than once the closing page takes the
     * focus away with it and the top bar gets it.
     */
    internal fun comingBack() {
        if (!leaving) return
        coming = true
        giveBack()
    }

    /** The page shown again without being built anew (Back from a page that opened over it): [last] takes the focus. */
    internal fun cameBack() {
        if (!leaving) return
        leaving = false
        val movedOn = coming && moved
        coming = false
        if (!movedOn) giveBack()
    }

    private fun giveBack() {
        val key = last?.takeIf { chosen } ?: return
        restore = key
        returning = key
        owed = key
        moved = false
        returns++
    }

    /** The focus to [last] now, while it is on screen and no other item waits for it ([handTo]); whether it took it. */
    internal fun focusLast(): Boolean {
        if (restore != null && restore != last) return false
        val took = runCatching { lastOnScreen()?.requestFocus() == true }.getOrDefault(false)
        if (took) restore = null
        return took
    }

    /**
     * [last] is no place the viewer chose: the focus was put there for them, or what had it left the page. The page's
     * first item may take the focus.
     */
    fun given() {
        chosen = false
    }

    /**
     * The focus enters a page that came back with the remote still on the top bar: to the item the viewer left, which the
     * page has kept on screen, when it still waits for it. It is waited for no longer, on screen or not.
     */
    fun comeBack(): Boolean {
        val key = restore ?: owed ?: return false
        restore = null
        owed = null
        return focusNow(key)
    }

    /** How many times the item with the focus left the page with it ([dropped]). */
    var drops: Int by mutableIntStateOf(0)
        private set

    /**
     * The item with the focus left the page while it had it (its title gone from the catalogue, its question
     * answered): the focus went to the drawer, or nowhere. The page's first item, or the page ([FocusEntry]), takes it
     * back.
     */
    fun dropped() {
        // On the way out of the page, or back to it: the item left stays the one to come back to, if it shows again.
        if (leaving) return
        // A row's card: the one beside it takes the focus ([row]), or the remote waits for the row, never on Play.
        if (chosen && !leaving && last?.let(::rowOf) != null) {
            if (restore == null) restore = last
            if (waitsForRow()) {
                Diag.event(DiagEvent.FOCUS, "what" to Word("lost"), "screen" to Word(Diag.screen))
                return
            }
        }
        chosen = false
        drops++
        Diag.event(DiagEvent.FOCUS, "what" to Word("lost"), "screen" to Word(Diag.screen))
    }

    fun restored() {
        restore = null
    }

    /** The page's first item ([focusMemory]'s initial), where the focus goes on a page entered from the top bar. */
    internal var first: String? = null

    /** Where the focus goes into the page from the top bar (OK on its tab): [last] while on screen, else [first]. */
    fun entry(): FocusRequester? = lastOnScreen() ?: first?.let { requesters[it] }

    /** The items on screen that keep a key, to give the focus back to [last] at once (down from the top bar). */
    private val requesters = HashMap<String, FocusRequester>()

    internal fun attach(key: String, requester: FocusRequester) {
        requesters[key] = requester
        if (key == owed) arrivals++
    }

    internal fun detach(key: String, requester: FocusRequester) {
        if (requesters[key] === requester) requesters.remove(key)
    }

    /** The item the viewer was last on, while it is on screen; null when the page should start from its first item. */
    fun lastOnScreen(): FocusRequester? = last?.takeIf { chosen }?.let { requesters[it] }

    /**
     * Gives the focus to the item [key] now, as when the page comes back to it: the item with the focus is about to
     * leave (a card taken away), and the remote goes on from beside it.
     */
    fun handTo(key: String) {
        returning = null
        entering = null
        lost = null
        awaiting = false
        restore = key
    }

    /**
     * The remote enters a row at the item [wanted] tells, not on screen yet: it takes the focus as it shows, unless a key is
     * pressed first ([viewerMoved]).
     */
    internal fun enterAt(key: String, wanted: () -> String?) {
        handTo(key)
        returning = key
        entering = wanted
    }

    /**
     * Gives the focus to the item [key] at once when it is on screen, and tells whether it did: unlike [handTo], nothing
     * is left to happen at the next frame, when the viewer may have pressed a key meanwhile.
     */
    fun focusNow(key: String): Boolean = requesters[key]?.let { runCatching { it.requestFocus() }.getOrDefault(false) } == true

    /** A key pressed: a hand-over still to happen ([handTo] of [key]) no longer does, the viewer has moved. */
    fun cancelHandTo(key: String) {
        if (restore == key) restore = null
    }

    /** [last], then the cards around it in its row: enough to find the one beside it on a page built anew. */
    private fun saved(): String {
        val key = last ?: return ""
        val row = rowOf(key).orEmpty()
        val at = row.indexOf(key)
        val near = if (at < 0) emptyList() else row.subList((at - SAVED_BESIDE).coerceAtLeast(0), (at + SAVED_BESIDE + 1).coerceAtMost(row.size))
        return (listOf(key) + near).joinToString(SEPARATOR)
    }

    companion object {
        private const val SEPARATOR = "\u001F"
        private const val SAVED_BESIDE = 5
        private const val SEE_ALL_KEY = ":seeAll"

        val Saver: Saver<FocusMemory, String> = Saver(
            save = { it.saved() },
            restore = { saved -> saved.split(SEPARATOR).let { FocusMemory(it.first().ifEmpty { null }, it.drop(1)) } },
        )
    }
}

/**
 * The focus memory of a page shown in [lifecycle]'s place (a screen of the navigation): it is [FocusMemory.leaving] from
 * the moment another page starts to replace it, whole on screen by then or still fading in, until it is back, and back,
 * the item the viewer left takes the focus again.
 */
@Composable
fun rememberFocusMemory(lifecycle: Lifecycle = LocalLifecycleOwner.current.lifecycle): FocusMemory {
    val memory = rememberSaveable(saver = FocusMemory.Saver) { FocusMemory() }
    // A remote's concern: a phone's page does not put the focus back on a card.
    if (!isTelevision()) return memory
    DisposableEffect(lifecycle, memory) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    memory.away = false
                    memory.comingBack()
                }
                Lifecycle.Event.ON_RESUME -> {
                    memory.cameBack()
                    memory.resumed = true
                }
                Lifecycle.Event.ON_PAUSE -> {
                    memory.resumed = false
                    memory.leaving = true
                }
                Lifecycle.Event.ON_STOP -> {
                    memory.away = true
                    memory.coming = false
                    // Left before it was ever whole on screen (OK on a card as the page faded in): it was not paused.
                    memory.leaving = true
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    return memory
}

/**
 * The viewer takes the card [key] of [row] away: the remote goes on before the card does, to the next one of its row, or
 * the one before; from the last one, its row going with it, to the row below, or above. Nothing is waited for
 * ([FocusMemory.awaiting]): the card is not coming back.
 */
fun FocusManager.handsOnFrom(key: String, row: List<String>, memory: FocusMemory?) {
    val index = row.indexOf(key)
    val neighbour = row.getOrNull(index + 1) ?: row.getOrNull(index - 1)
    if (neighbour != null) memory?.handTo(neighbour) else if (!moveFocus(FocusDirection.Down)) moveFocus(FocusDirection.Up)
}

/**
 * A line of items the remote enters with [direction] at the item [key] (a [focusMemory]'s), wherever it comes from, rather
 * than at the one nearest on screen. Its row knows its order ([KeepsFocusedCardWhole]). An item further along it: the nearest
 * one takes the focus, which brings the line on screen, and hands it on as the row brings that item in. The key is never
 * refused: the focus would go to another line, or nowhere.
 */
fun Modifier.entersAt(direction: FocusDirection, key: () -> String?): Modifier = composed {
    val memory = LocalFocusMemory.current
    if (!isTelevision() || memory == null) return@composed this
    val wanted by rememberUpdatedState(key)
    focusProperties {
        onEnter = {
            val item = if (requestedFocusDirection == direction) wanted() else null
            if (item != null && !memory.focusNow(item)) memory.enterAt(item) { wanted() }
        }
    }.focusGroup()
}

/** The page's focus memory; none outside a page that keeps one. */
val LocalFocusMemory = staticCompositionLocalOf<FocusMemory?> { null }

/**
 * Records this item as the page's last focus under [key], and takes the focus back when the page comes back to it.
 * On a TV, the page's first item ([initial]) takes the focus when there is nothing to come back to: no place yet, or
 * one the viewer did not choose ([FocusMemory.chosen]), as when the item with the focus leaves the page with it.
 */
fun Modifier.focusMemory(key: String, initial: Boolean = false): Modifier = composed {
    val memory = LocalFocusMemory.current
    val television = isTelevision()
    val requester = remember { FocusRequester() }
    val restoring = memory?.restore
    // Items take the focus in keyboard mode only (a remote, a keyboard): tried again when the mode changes.
    val mode = LocalInputModeManager.current.inputMode
    val bar = LocalTvTopBar.current
    LaunchedEffect(restoring, television, mode, memory?.drops) {
        val wanted = when {
            memory?.takesFocus == false -> false
            // The remote moving along the tabs stays on the bar while each page opens.
            bar?.browsing == true -> false
            // Still wanted when the effect runs: a key pressed since may have called the hand-over off.
            restoring != null -> restoring == key && memory.restore == key
            else -> television && initial && (memory?.last == null || !memory.chosen)
        }
        if (wanted && runCatching { requester.requestFocus() }.getOrDefault(false)) memory?.restored()
    }
    val focus = remember { HeldFocus() }
    SideEffect { focus.key = key }
    val scope = rememberCoroutineScope()
    // Gone with the focus, unless it was handed on just before ([FocusMemory.handTo]): it then went elsewhere already.
    DisposableEffect(memory) {
        onDispose {
            if (focus.held && memory?.last == focus.key) memory.dropped()
            if (memory != null && memory.holder == focus.key) memory.holder = null
        }
    }
    DisposableEffect(memory, key, initial) {
        if (initial) memory?.first = key
        memory?.attach(key, requester)
        onDispose { memory?.detach(key, requester) }
    }
    this
        .focusRequester(requester)
        .onFocusChanged {
            val change = ++focus.changes
            if (it.isFocused) {
                focus.held = true
                memory?.holder = key
                memory?.focused(key)
            } else if (focus.held) {
                // An item leaving the page loses the focus just before it goes: it still holds it until the next frame.
                scope.launch {
                    withFrameNanos {}
                    if (focus.changes == change) {
                        focus.held = false
                        if (memory != null && memory.holder == key) memory.holder = null
                    }
                }
            }
        }
}

/**
 * A dialog opened while OK is still held (a long press): the rest of that press, OK repeated then let go, is no click
 * on what the dialog focuses first. A new press of OK works as always.
 */
fun Modifier.newOkPressesOnly(): Modifier = composed {
    val press = remember { OkPress() }
    onPreviewKeyEvent { event ->
        if (event.isOk && event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) press.new = true
        event.isOk && !press.new
    }
}

private class OkPress {
    var new = false
}

/** Whether an item has the focus, as it leaves the page. */
private class HeldFocus {
    var held = false
    var changes = 0
    var key = ""
}
