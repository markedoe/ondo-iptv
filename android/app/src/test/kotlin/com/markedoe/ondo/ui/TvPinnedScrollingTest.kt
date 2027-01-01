package com.markedoe.ondo.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.ui.tv.TvPinnedScrolling
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** How the rows under a TV's header scroll to the focused card (lengths in pixels). */
@OptIn(ExperimentalFoundationApi::class)
class TvPinnedScrollingTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    private val spec = TvPinnedScrolling(lead = 104f)

    @Test
    fun aCardAtTheLeadStaysWhereItIs() {
        // Moving along its row moves only the focus.
        assertEquals(0f, spec.calculateScrollDistance(offset = 104f, size = 336f, containerSize = 646f), 0f)
    }

    /**
     * A scroll asks again at every frame, and stops at the first 0: while the card comes up from below, or down from above,
     * it is told the same place all along, though it shows whole well before.
     */
    @Test
    fun aScrollOnItsWayIsNeverToldToStopShortOfTheLead() {
        for (offset in listOf(640f, 400f, 296f, 272f, 180f, 106f, 104f, 60f, -40f)) {
            val distance = spec.calculateScrollDistance(offset, size = 336f, containerSize = 646f)
            assertEquals("from $offset", 104f, offset - distance, 0.01f)
        }
    }

    /** The first row, whole with the list at its top: the list goes back there from anywhere; the next row, to the lead. */
    @Test
    fun aRowWholeWithTheListAtItsTopKeepsItThere() {
        var down: Float? = 0f
        val home = TvPinnedScrolling(lead = 100f, edge = 54f, firstEnd = { 480f }) { down }
        assertEquals(0f, home.calculateScrollDistance(offset = 132f, size = 270f, containerSize = 620f), 0f)
        down = 90f
        assertEquals(-90f, home.calculateScrollDistance(offset = 42f, size = 270f, containerSize = 620f), 0f)
        // The second row, on its way up: not at the top's place, always the lead.
        for (scrolled in listOf(0f, 200f, 420f)) {
            down = scrolled
            assertEquals(670f - scrolled - 100f, home.calculateScrollDistance(offset = 670f - scrolled, size = 270f, containerSize = 620f), 0.01f)
        }
    }

    /**
     * A list that stops short of the screen's bottom, its first row where the page opens it: the card, grown, ends inside
     * the list, though within its edge. Up brings it back to that place, not up to the lead as the rows below.
     */
    @Test
    fun theFirstRowUnderAHeaderRestsWhereThePageOpenedIt() {
        var down: Float? = 14f
        val tab = TvPinnedScrolling(lead = 112f, edge = 17.76f, firstEnd = { 596f }, firstEdge = 0f) { down }
        // At the top, the card's place is 112; grown (17.76 past its end), it ends at 573.76 of 578.
        assertEquals(-14f, tab.calculateScrollDistance(offset = 98f, size = 444f, containerSize = 578f), 0.01f)
        down = 0f
        assertEquals(0f, tab.calculateScrollDistance(offset = 112f, size = 444f, containerSize = 578f), 0f)
        // The row below still keeps the edge, its place (98.48) on a whole pixel.
        assertEquals(700f - 98f, tab.calculateScrollDistance(offset = 700f, size = 444f, containerSize = 578f), 0.01f)
    }

    /** On a tall window a short second row shows whole with the list at its top too: it has its one place all the same. */
    @Test
    fun aSecondRowWholeWithTheListAtItsTopStillGoesToTheLead() {
        var down: Float? = 0f
        val home = TvPinnedScrolling(lead = 100f, edge = 54f, firstEnd = { 420f }) { down }
        // Down from the first row, the list at its top; then Up from the third, how far down the list is not known.
        assertEquals(560f - 100f, home.calculateScrollDistance(offset = 560f, size = 270f, containerSize = 980f), 0f)
        down = null
        assertEquals(-200f - 100f, home.calculateScrollDistance(offset = -200f, size = 270f, containerSize = 980f), 0f)
        // The first row still keeps the list at its top.
        down = 460f
        assertEquals(-460f, home.calculateScrollDistance(offset = 132f - 460f, size = 270f, containerSize = 980f), 0f)
    }

    @Test
    fun aCardOutOfViewLandsAtTheLead() {
        // The next row, below the bottom: its card comes up to the lead.
        assertEquals(500f - 104f, spec.calculateScrollDistance(offset = 500f, size = 336f, containerSize = 646f), 0f)
        // A row above, under the header: its card comes down to the lead.
        assertEquals(-40f - 104f, spec.calculateScrollDistance(offset = -40f, size = 336f, containerSize = 646f), 0f)
        // Above the lead, though on screen: to the lead too.
        assertEquals(60f - 104f, spec.calculateScrollDistance(offset = 60f, size = 336f, containerSize = 646f), 0f)
    }

    @Test
    fun aCardTallerThanTheRoomBelowTheLeadEndsAtTheBottom() {
        // Its frame grown by the focus (4 % past either end, 24 px) still inside: its end at 646 - 24.
        assertEquals(300f - 22f, spec.calculateScrollDistance(offset = 300f, size = 600f, containerSize = 646f), 0.01f)
    }

    @Test
    fun aCardWhoseGrownFrameWouldPassTheBottomComesUpToTheLead() {
        // In its place it ends at 640 of 646, but grown by its focus (13.44 px below) it would be cut.
        assertEquals(304f - 104f, spec.calculateScrollDistance(offset = 304f, size = 336f, containerSize = 646f), 0.01f)
    }

    @Test
    fun aListToTheScreensBottomKeepsItsEdgeBelowTheFocusedCard() {
        // Home at 960 × 540 dp, xhdpi: rows 308 dp tall, a 222 dp poster, the 27 dp a TV may crop kept below it.
        val home = TvPinnedScrolling(lead = 100f, edge = 54f)
        // The first row under the frame: its poster would end 20 dp above the screen's bottom, then grow 9 dp: up to the lead.
        assertEquals(132f - 100f, home.calculateScrollDistance(offset = 132f, size = 444f, containerSize = 616f), 0.01f)
        // At the lead, it ends 36 dp up: its growth and the edge below it, it stays.
        assertEquals(0f, home.calculateScrollDistance(offset = 100f, size = 444f, containerSize = 616f), 0f)
        // No room for both: the card keeps clear of the edge, its top no higher than the list's top.
        assertEquals(100f - 42f, home.calculateScrollDistance(offset = 100f, size = 500f, containerSize = 616f), 0.01f)
    }
}
