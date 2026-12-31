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

    /** Stuck with its buffer full: a seek, a new player, the next address, the error; within a minute, whatever it says. */
    @Test
    fun aStuckPlayerIsMovedThenRebuiltThenTheNextAddressThenTheError() {
        val recovery = recovery()
        assertEquals(Step.Nudge, recovery.stuck(nextAddress = true, seekable = true))
        // It plays a moment, not a minute: it goes on from there.
        for (second in 1..20) recovery.moved(second * 1_000L)
        assertEquals(Step.NewPlayer, recovery.stuck(nextAddress = true, seekable = true))
        assertEquals(Step.NextAddress(0), recovery.stuck(nextAddress = true, seekable = true))
        assertEquals(Step.Error, recovery.stuck(nextAddress = false, seekable = true))
        for (second in 100..170) recovery.moved(second * 1_000L)
        assertEquals("a minute of pictures: from the first step again", Step.Nudge, recovery.stuck(nextAddress = false, seekable = true))
        recovery.reset()
        assertEquals("nowhere to seek", Step.NewPlayer, recovery.stuck(nextAddress = false, seekable = false))
    }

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
        assertEquals(Step.NextAddress(1_000), recovery.failed(nextAddress = true))
        assertEquals(listOf("ended", "failed"), told.map { it["cause"] })
        assertEquals(listOf("Reconnect", "NextAddress"), told.map { it["step"] })
        assertEquals("the wait before another address too", listOf("0", "1000"), told.map { it["afterMs"] })
        // One address: its own reconnections; several: the channel's openings, all together.
        assertEquals(listOf("1" to "5", "2" to "10"), told.map { it["count"] to it["of"] })
    }

    /**
     * A connection limit: the first address opens and closes, the second is refused. Before the fix each change of
     * address forgot the count: every opening was at once, and the first address was left after one close.
     */
    @Test
    fun twoAddressesThatCloseAndFailInTurnWaitLongerEachTime() {
        val recovery = recovery()
        recovery.moved(nowMs = 0)
        val steps = generateSequence(0 to (null as Step?)) { (address, _) ->
            when (val step = if (address == 0) recovery.ended(nextAddress = true) else recovery.failed(nextAddress = false)) {
                is Step.NextAddress -> 1 to step
                is Step.Reconnect -> 0 to step
                else -> null
            }
        }.drop(1).take(100).map { it.second }.toList()
        assertEquals(
            listOf(
                Step.Reconnect(0), Step.NextAddress(1_000), Step.Reconnect(2_000),
                Step.Reconnect(4_000), Step.NextAddress(8_000), Step.Reconnect(8_000),
                Step.Reconnect(8_000), Step.NextAddress(8_000), Step.Reconnect(8_000),
                Step.Reconnect(8_000),
            ),
            steps,
        )
        assertEquals("the channel's openings", LiveReconnects.TOTAL, steps.size)
    }

    /** Both addresses refused: the channel's waits too, and the first is at once again after a minute of pictures. */
    @Test
    fun aMinuteOfPicturesForgetsTheOpeningsOfEveryAddress() {
        val recovery = recovery()
        recovery.moved(nowMs = 0)
        assertEquals(Step.NextAddress(0), recovery.failed(nextAddress = true))
        assertEquals(Step.Reconnect(1_000), recovery.failed(nextAddress = false))
        assertEquals(Step.NextAddress(2_000), recovery.failed(nextAddress = true))
        for (second in 0..61) recovery.moved(nowMs = 10_000 + second * 1_000L)
        assertEquals(Step.Reconnect(0), recovery.failed(nextAddress = false))
    }

    /** Each address of a channel that has shown nothing yet is tried at once: no provider was asked twice. */
    @Test
    fun aChannelJustChosenTriesItsAddressesWithoutAWait() {
        val recovery = recovery()
        repeat(12) { assertEquals(Step.NextAddress(0), recovery.failed(nextAddress = true)) }
        assertEquals(Step.Error, recovery.failed(nextAddress = false))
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
        assertEquals("closed twice", Step.NextAddress(1_000), recovery.ended(nextAddress = true))
        recovery.addressChanged()
        val waits = List(5) { recovery.ended(nextAddress = false) }
        assertEquals(listOf(2_000L, 4_000L, 8_000L, 8_000L, 8_000L).map { Step.Reconnect(it) }, waits)
        assertEquals(Step.Error, recovery.ended(nextAddress = false))
        recovery.reset()
        assertEquals("another channel, or Try Again", Step.Reconnect(0), recovery.ended(nextAddress = false))
    }

    /** A dropped connection showed the error at once, whatever had played. */
    @Test
    fun aChannelThatPlayedReconnectsWhenItFailsAndOneThatNeverPlayedDoesNot() {
        val recovery = recovery()
        assertEquals("a channel that does not open says so at once", Step.Error, recovery.failed(nextAddress = false))
        assertEquals(Step.NextAddress(0), recovery.failed(nextAddress = true))
        recovery.moved(nowMs = 1_000)
        assertEquals("another address first, at once", Step.NextAddress(0), recovery.failed(nextAddress = true))
        recovery.addressChanged()
        for (wait in listOf(1_000L, 2_000L, 4_000L, 8_000L, 8_000L)) assertEquals(Step.Reconnect(wait), recovery.failed(nextAddress = false))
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
                assertTrue("$addresses addresses: at most ten openings", openings <= LiveReconnects.TOTAL)
                if (step is Step.NextAddress) address++ else if (!next) address = 0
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
        assertEquals(Step.NextAddress(0), other.behindWindow(1_010, nextAddress = true))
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
