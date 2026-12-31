package com.markedoe.ondo.player

import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.diagnostics.DiagEvent
import com.markedoe.ondo.diagnostics.DiagnosticsSink
import com.markedoe.ondo.diagnostics.Word
import com.markedoe.ondo.player.LiveRecovery.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * What the player does when a live stream stops: its server closed it (ended), it failed, or the player fell behind the
 * stream's window. The reconnections are the Apple app's (`LiveReconnectsTests`): the same counts, waits and good stretch.
 */
class LiveRecoveryTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    private fun reconnects() = LiveReconnects { 1.0 }

    private fun recovery() = LiveRecovery(reconnects())

    /** Live diagnostics hears each decision; the decisions are the same without it. */
    @Test
    fun eachDecisionIsSaid() {
        val told = ArrayList<Map<String, String>>()
        val recovery = recovery()
        recovery.diagnostics = object : DiagnosticsSink {
            override val isOn: Boolean get() = true

            override fun event(type: DiagEvent, vararg fields: Pair<String, Any?>) {
                assertEquals(DiagEvent.LIVE_DECISION, type)
                told += fields.associate { (name, value) -> name to (if (value is Word) value.text else value.toString()) }
            }
        }
        recovery.moved(0)
        assertEquals(Step.Reconnect(0), recovery.ended(nextAddress = false))
        assertEquals(Step.NextAddress, recovery.failed(nextAddress = true))
        assertEquals(listOf("ended", "failed"), told.map { it["cause"] })
        assertEquals(listOf("Reconnect", "NextAddress"), told.map { it["step"] })
        assertEquals("0", told[0]["afterMs"])
        assertEquals("1", told[0]["count"])
    }

    /** It was three reconnections, all at once. The first still is: a short drop costs the viewer no wait. */
    @Test
    fun theWaitsGrowAndEnd() {
        val reconnects = reconnects()
        val waits = generateSequence { reconnects.next() }.take(20).toList()
        assertEquals(listOf(0.0, 1.0, 2.0, 4.0, 8.0), waits)
        assertEquals(LiveReconnects.LIMIT, waits.size)
        assertNull("and none after", reconnects.next())
        reconnects.reset()
        assertEquals("Try Again: from nothing", 0.0, reconnects.next()!!, 0.0)
    }

    /** A stream that opens and plays a few seconds each time (a clip) is no good stretch: the tries are kept. */
    @Test
    fun onlyAGoodStretchOfPlaybackForgetsTheTries() {
        val reconnects = reconnects()
        var now = 0.0
        fun plays(seconds: Double) {
            val end = now + seconds
            while (now < end) {
                reconnects.moved(now)
                now += 0.5
            }
        }
        repeat(3) {
            plays(5.0)
            reconnects.next()
        }
        assertEquals("opened and played each time: still counted", 3, reconnects.count)
        plays(40.0)
        now += LiveReconnects.GAP + 1
        plays(40.0)
        assertEquals("two stretches of 40 s with a stall between", 3, reconnects.count)
        plays(30.0)
        assertEquals("a minute in a row", 0, reconnects.count)
    }

    /** Before the fix the channel's other address waited for the five reconnections of the first. */
    @Test
    fun anAddressClosedTwiceGivesWayToTheNextWhichHasItsOwnReconnections() {
        val recovery = recovery()
        assertEquals(Step.Reconnect(0), recovery.ended(nextAddress = true))
        assertEquals("closed twice", Step.NextAddress, recovery.ended(nextAddress = true))
        recovery.addressChanged()
        val waits = List(5) { recovery.ended(nextAddress = false) }
        assertEquals(listOf(0L, 1_000L, 2_000L, 4_000L, 8_000L).map { Step.Reconnect(it) }, waits)
        assertEquals(Step.Error, recovery.ended(nextAddress = false))
        recovery.reset()
        assertEquals("another channel, or Try Again", Step.Reconnect(0), recovery.ended(nextAddress = false))
    }

    /** A dropped connection showed the error at once, whatever had played. */
    @Test
    fun aChannelThatPlayedReconnectsWhenItFailsAndOneThatNeverPlayedDoesNot() {
        val recovery = recovery()
        assertEquals("a channel that does not open says so at once", Step.Error, recovery.failed(nextAddress = false))
        assertEquals(Step.NextAddress, recovery.failed(nextAddress = true))
        recovery.moved(nowMs = 1_000)
        assertEquals("another address first, at once", Step.NextAddress, recovery.failed(nextAddress = true))
        recovery.addressChanged()
        for (wait in listOf(0L, 1_000L, 2_000L, 4_000L, 8_000L)) assertEquals(Step.Reconnect(wait), recovery.failed(nextAddress = false))
        assertEquals(Step.Error, recovery.failed(nextAddress = false))
        recovery.reset()
        assertEquals("the channel zapped to has not played yet", Step.Error, recovery.failed(nextAddress = false))
    }

    /** However many addresses, and whatever way they stop, playing a moment each time: the error comes. */
    @Test
    fun theWalkThroughTheAddressesEnds() {
        // The first addresses close, the last one fails, which leads back to the first.
        for (addresses in 1..8) {
            val recovery = recovery()
            var address = 0
            var openings = 0
            var now = 0L
            while (true) {
                now += 5_000
                recovery.moved(now)
                val next = address + 1 < addresses
                val step = if (next) recovery.ended(nextAddress = true) else recovery.failed(nextAddress = false)
                if (step == Step.Error) break
                openings++
                assertTrue("$addresses addresses: still walking", openings < 100)
                if (step == Step.NextAddress) address++ else if (!next) address = 0
            }
        }
    }

    /** Each opening could take a minute of the player's own retries: the error came after five and more. */
    @Test
    fun aMinuteWithoutAMovingPictureEndsIt() {
        val recovery = recovery()
        var now = 0L
        fun still(ms: Long, wantsToPlay: Boolean = true): Boolean {
            repeat((ms / 500).toInt()) {
                now += 500
                if (recovery.tooLong(now, wantsToPlay)) return true
            }
            return false
        }
        recovery.moved(now)
        assertFalse("nothing stopped: the player's own business", still(120_000))
        recovery.failed(nextAddress = false)
        assertFalse(still(50_000))
        recovery.failed(nextAddress = false)
        assertFalse("paused, or off the screen: not counted", still(120_000, wantsToPlay = false))
        assertTrue("the second opening does not start it again", still(11_000))
        assertFalse("said once", still(120_000))
        // The pictures moved: another stop has its own minute.
        recovery.failed(nextAddress = false)
        still(50_000)
        recovery.moved(now)
        assertFalse(still(120_000))
        recovery.ended(nextAddress = false)
        assertFalse(still(50_000))
        assertTrue(still(11_000))
    }

    /** A playlist whose numbering keeps jumping would send the player back to the live edge forever. */
    @Test
    fun fallingBehindTheWindowAgainAndAgainEndsInTheErrorOrTheNextAddress() {
        val recovery = recovery()
        repeat(3) { assertEquals(Step.BackToLiveEdge, recovery.behindWindow(1_000L + it, nextAddress = false)) }
        assertEquals(Step.Error, recovery.behindWindow(1_010, nextAddress = false))
        val other = recovery()
        repeat(3) { other.behindWindow(1_000L + it, nextAddress = true) }
        assertEquals(Step.NextAddress, other.behindWindow(1_010, nextAddress = true))
        // A stream that played a minute since counts afresh.
        assertEquals(Step.BackToLiveEdge, other.behindWindow(1_010 + 61_000, nextAddress = true))
    }

    /** The two do not count against each other: a stream that fell behind once may still be opened again. */
    @Test
    fun endingAndFallingBehindAreCountedApart() {
        val recovery = recovery()
        repeat(3) { recovery.behindWindow(1_000L + it, nextAddress = false) }
        assertEquals(Step.Reconnect(0), recovery.ended(nextAddress = false))
    }
}
