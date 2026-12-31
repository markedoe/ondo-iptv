package com.markedoe.ondo.player

import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.player.LiveRecovery.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

    /** It was three reconnections, all at once. */
    @Test
    fun theWaitsGrowAndEnd() {
        val reconnects = reconnects()
        val waits = generateSequence { reconnects.next() }.take(20).toList()
        assertEquals(listOf(1.0, 2.0, 4.0, 8.0, 16.0), waits)
        assertEquals(LiveReconnects.LIMIT, waits.size)
        assertNull("and none after", reconnects.next())
        reconnects.reset()
        assertEquals("Try Again: from nothing", 1.0, reconnects.next()!!, 0.0)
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

    /** The old rule forgot the tries a minute after the last one, whatever played: a dead channel reconnected for good. */
    @Test
    fun anEndedStreamIsOpenedAgainThenTheOtherAddressesAreTriedThenTheError() {
        val recovery = recovery()
        val waits = List(5) { recovery.ended(nextAddress = true) }
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L).map { Step.Reconnect(it) }, waits)
        // The server keeps closing it: the channel's other address (.ts or .m3u8, another version).
        assertEquals(Step.NextAddress, recovery.ended(nextAddress = true))
        recovery.addressChanged()
        // Which stops too: the channel is out of tries, whatever its addresses.
        assertEquals(Step.Error, recovery.ended(nextAddress = false))
        recovery.reset()
        assertEquals("another channel, or Try Again", Step.Reconnect(1_000), recovery.ended(nextAddress = false))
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
        repeat(5) { assertEquals(Step.Reconnect(1_000L shl it), recovery.failed(nextAddress = false)) }
        assertEquals(Step.Error, recovery.failed(nextAddress = false))
        recovery.reset()
        assertEquals("the channel zapped to has not played yet", Step.Error, recovery.failed(nextAddress = false))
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
        assertEquals(Step.Reconnect(1_000), recovery.ended(nextAddress = false))
    }
}
