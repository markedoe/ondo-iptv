package com.markedoe.ondo.player

import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.core.playback.AlternateSource
import com.markedoe.ondo.core.playback.PlaybackRecovery
import com.markedoe.ondo.core.playback.RecoveryFault
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * The recovery of a film or an episode on the player (docs/PLAYBACK-RECOVERY.md): a stall is caught and the film opens
 * again where it was; a film closed by its server far from the end is not over; the error on screen is tried again when
 * the network is back; the provider never sees two connections; no source is ever changed here.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RecoveryDriverTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    /** A player as the provider sees it: one connection, open or closed. */
    private class Player : RecoveryDriver.Host {
        var connected = true
        val opens = mutableListOf<Long>()
        var rebuilt = 0
        var prepared = 0
        var finished = 0
        var suspected = 0
        var expired = 0
        var onSuspect: () -> Unit = {}
        var onExpired: () -> Unit = {}
        var playedWell = 0
        val gaveUp = mutableListOf<RecoveryFault>()
        val closedAt = mutableListOf<Long>()
        var now: () -> Long = { 0 }
        var lastClose = Long.MIN_VALUE / 2
        var validated = false

        override fun hasNetwork() = validated

        override fun close() {
            if (connected) lastClose = now()
            connected = false
            closedAt += now()
        }

        /** The source let go of for a new player: null until there was one. */
        var sourceKept: Boolean? = null

        override fun closePlayer() {
            close()
            sourceKept = true
        }

        override fun open(positionMs: Long) {
            assertFalse("the old connection is closed before a new one opens", connected)
            assertTrue("and the provider had time to see it closed", now() - lastClose >= RecoveryDriver.GAP_MS)
            connected = true
            opens += positionMs
        }

        override fun prepareAgain() {
            prepared++
        }

        override fun rebuild(positionMs: Long) {
            rebuilt++
            open(positionMs)
        }

        override fun finished() {
            finished++
        }

        override fun gaveUp(fault: RecoveryFault) {
            gaveUp += fault
        }

        override fun sourceSuspect() {
            suspected++
            onSuspect()
        }

        override fun questionExpired() {
            expired++
            onExpired()
        }

        override fun playedWell() {
            playedWell++
        }

        var offline = false
        var failed = 0

        override fun isOffline() = offline

        override fun sourceFailed() {
            failed++
        }

        override fun note(text: String) = Unit
    }

    private fun TestScope.driver(player: Player): RecoveryDriver {
        player.now = { testScheduler.currentTime }
        return RecoveryDriver(backgroundScope, { testScheduler.currentTime }, player, PlaybackRecovery { 1.0 })
    }

    /** The bytes the player received so far. */
    private var received = 0L

    /** Plays (or not) for [ms], sampled twice a second as the player does; returns where the film is. */
    private fun TestScope.play(driver: RecoveryDriver, from: Long, ms: Long, moving: Boolean = true, receiving: Boolean = moving): Long {
        var position = from
        repeat((ms / 500).toInt()) {
            advanceTimeBy(500)
            runCurrent()
            if (moving) position += 500
            if (receiving) received += 1_000
            driver.sample(position, received, wantsToPlay = true)
        }
        return position
    }

    /** Before the fix nothing watched a film that stopped without an error: the spinner stayed for good. */
    @Test
    fun aFilmThatStopsWithoutAnErrorIsOpenedAgainWhereItWas() = runTest {
        val player = Player()
        val driver = driver(player)
        driver.opened(600_000)
        val reached = play(driver, 600_000, 20_000)
        assertEquals(620_000L, reached)
        assertTrue(player.opens.isEmpty())
        // No picture and no byte: caught after 12 s, the connection closed, then opened again a little before.
        play(driver, reached, 12_500, moving = false)
        assertFalse("closed first", player.connected)
        assertTrue(player.opens.isEmpty())
        assertEquals(RecoveryNotice.Reconnecting(1, 4), driver.notice)
        advanceTimeBy(600)
        runCurrent()
        assertEquals("where it was, never the start", listOf(618_000L), player.opens)
        // It plays again: the line goes.
        play(driver, 618_000, 2_000)
        assertNull(driver.notice)
        assertEquals("nothing was switched, nothing given up", 0, player.gaveUp.size)
    }

    /** The second stall of a playback is watched like the first, and so is a reconnection that never plays. */
    @Test
    fun everyOpeningIsWatchedUntilTheErrorShows() = runTest {
        val player = Player()
        val driver = driver(player)
        driver.opened(0)
        val reached = play(driver, 0, 10_000)
        play(driver, reached, 13_000, moving = false)
        // Four tries that never play, each watched; then the error.
        play(driver, reached, 200_000, moving = false)
        assertEquals("three reconnections and a new player", 4, player.opens.size)
        assertEquals(1, player.rebuilt)
        assertEquals(listOf(RecoveryFault.NOT_STARTED), player.gaveUp)
        assertTrue("the viewer may be asked about another source", player.suspected >= 1)
        assertNull(driver.notice)
        assertTrue(driver.gaveUp)
    }

    /** Before the fix a film whose server closed the connection at 40 % was marked watched and the player closed. */
    @Test
    fun aFilmClosedByItsServerFarFromTheEndIsNotFinished() = runTest {
        val player = Player()
        val driver = driver(player)
        driver.opened(0)
        play(driver, 2_390_000, 5_000)
        driver.ended(2_400_000, 6_000_000)
        assertEquals(0, player.finished)
        advanceTimeBy(1_100)
        runCurrent()
        assertEquals(listOf(2_398_000L), player.opens)
        // The real end.
        play(driver, 5_990_000, 2_000)
        driver.ended(5_995_000, 6_000_000)
        assertEquals(1, player.finished)
    }

    /** Before the fix the error screen waited for a key press for good. */
    @Test
    fun theErrorOnScreenIsTriedAgainWhenTheNetworkIsBack() = runTest {
        val player = Player()
        val driver = driver(player)
        driver.opened(0)
        play(driver, 0, 5_000)
        repeat(5) {
            driver.error(RecoveryFault.CONNECTION)
            advanceTimeBy(10_000)
            runCurrent()
        }
        assertEquals(listOf(RecoveryFault.CONNECTION), player.gaveUp)
        val opened = player.opens.size
        driver.network(false)
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals("nothing is tried without a network", opened, player.opens.size)
        driver.network(true)
        advanceTimeBy(RecoveryDriver.GAP_MS)
        runCurrent()
        assertEquals(opened + 1, player.opens.size)
        assertEquals("where the film was", 3_000L, player.opens.last())
    }

    /** A network cut spends no try and shows no error: the film waits, then goes on. */
    @Test
    fun withoutANetworkTheFilmWaitsAndGoesOn() = runTest {
        val player = Player()
        val driver = driver(player)
        driver.opened(0)
        play(driver, 0, 30_000)
        driver.network(false)
        driver.error(RecoveryFault.CONNECTION)
        assertEquals(RecoveryNotice.WaitingForNetwork, driver.notice)
        // Less than the ceiling of the wait ([aWaitForTheNetworkEnds]).
        advanceTimeBy(RecoveryDriver.NETWORK_CEILING_MS - 10_000)
        runCurrent()
        assertTrue(player.opens.isEmpty())
        assertTrue(player.gaveUp.isEmpty())
        driver.network(true)
        advanceTimeBy(RecoveryDriver.GAP_MS)
        runCurrent()
        assertEquals(listOf(28_000L), player.opens)
        assertEquals(0, player.suspected)
    }

    /** A busy provider is left alone for as long as it asks, counted down on screen. */
    @Test
    fun aBusyProviderIsGivenTheWaitItAsksFor() = runTest {
        val player = Player()
        val driver = driver(player)
        driver.opened(0)
        driver.error(RecoveryFault.HTTP_BUSY, retryAfter = 20.0)
        runCurrent()
        assertEquals(RecoveryNotice.Busy(20), driver.notice)
        advanceTimeBy(19_000)
        runCurrent()
        assertTrue("no request while it asked to wait", player.opens.isEmpty())
        assertEquals(RecoveryNotice.Busy(1), driver.notice)
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(1, player.opens.size)
    }

    /** A decoder that fell over prepares again on the same player, then gets a new one. */
    @Test
    fun aDecoderErrorPreparesAgainThenRebuildsThePlayer() = runTest {
        val player = Player()
        val driver = driver(player)
        driver.opened(0)
        driver.error(RecoveryFault.DECODER)
        runCurrent()
        assertEquals(1, player.prepared)
        assertTrue("the connection stays for a decoder", player.connected)
        driver.error(RecoveryFault.DECODER)
        advanceTimeBy(1_100)
        runCurrent()
        assertEquals(1, player.rebuilt)
        assertEquals("what was read may be what it cannot decode", null, player.sourceKept)
    }

    /** Stuck with its buffer full: its two steps even after reconnections, then the error; forgotten after a good minute. */
    @Test
    fun aStuckPlayerIsMovedThenRebuiltThenTheErrorShows() = runTest {
        val player = Player()
        val driver = driver(player)
        driver.opened(0)
        var at = play(driver, 0, 8_000)
        repeat(2) {
            driver.error(RecoveryFault.CONNECTION)
            advanceTimeBy(5_000)
            runCurrent()
        }
        assertEquals(2, player.opens.size)
        driver.error(RecoveryFault.STUCK)
        runCurrent()
        assertEquals("the same player first, its connection kept", 1, player.prepared)
        assertTrue(player.connected)
        at = play(driver, at, 10_000)
        driver.error(RecoveryFault.STUCK)
        advanceTimeBy(RecoveryDriver.GAP_MS)
        runCurrent()
        assertEquals(1, player.rebuilt)
        assertEquals("its source is good", true, player.sourceKept)
        at = play(driver, at, 70_000)
        driver.error(RecoveryFault.STUCK)
        runCurrent()
        assertEquals("a good minute: from the first step again", 2, player.prepared)
        driver.error(RecoveryFault.STUCK)
        advanceTimeBy(RecoveryDriver.GAP_MS)
        runCurrent()
        assertEquals(2, player.rebuilt)
        assertTrue(player.gaveUp.isEmpty())
        driver.error(RecoveryFault.STUCK)
        assertEquals(listOf(RecoveryFault.STUCK), player.gaveUp)
    }

    /** Try Again: the same source, where the film was, its tries from nothing. */
    @Test
    fun tryAgainOpensTheSameSourceWhereTheFilmWas() = runTest {
        val player = Player()
        val driver = driver(player)
        driver.opened(0)
        play(driver, 0, 8_000)
        driver.error(RecoveryFault.HTTP_GONE)
        assertTrue(driver.gaveUp)
        driver.reopen(driver.resumeMs)
        advanceTimeBy(RecoveryDriver.GAP_MS)
        runCurrent()
        assertEquals(listOf(6_000L), player.opens)
        assertFalse(driver.gaveUp)
    }

    /**
     * Before the fix the player kept its connection open behind the error: the provider counted it, and the next title
     * was refused. The error shows on a closed connection, and Try Again opens where the film was.
     */
    @Test
    fun nothingStaysOpenBehindTheError() = runTest {
        val player = Player()
        val driver = driver(player)
        driver.opened(0)
        play(driver, 0, 8_000)
        assertTrue(player.connected)
        driver.error(RecoveryFault.HTTP_GONE)
        assertEquals(listOf(RecoveryFault.HTTP_GONE), player.gaveUp)
        assertFalse("closed with the error", player.connected)
        advanceTimeBy(600_000)
        runCurrent()
        assertTrue(player.opens.isEmpty())
        assertEquals("where the film was", 6_000L, driver.resumeMs)
        driver.reopen(driver.resumeMs)
        advanceTimeBy(RecoveryDriver.GAP_MS)
        runCurrent()
        assertEquals(listOf(6_000L), player.opens)
    }

    /**
     * Before the fix a wait went on after the app left the screen and opened a connection with nobody watching, and the
     * network coming back did too. Nothing is opened until the app is back; then the opening that waited is done.
     */
    @Test
    fun nothingIsOpenedWhileTheAppIsNotOnScreen() = runTest {
        val player = Player()
        val driver = driver(player)
        driver.opened(0)
        play(driver, 0, 10_000)
        // A retry is waiting when the app leaves.
        driver.error(RecoveryFault.CONNECTION)
        assertFalse(player.connected)
        driver.suspend()
        advanceTimeBy(600_000)
        runCurrent()
        assertTrue("no connection behind the app", player.opens.isEmpty())
        // The network goes and comes back meanwhile: listened to, not acted on.
        driver.network(false)
        driver.network(true)
        driver.error(RecoveryFault.CONNECTION)
        driver.sample(8_000, received, wantsToPlay = true)
        advanceTimeBy(600_000)
        runCurrent()
        assertTrue(player.opens.isEmpty())
        assertTrue(player.gaveUp.isEmpty())
        // Back on screen: the film opens where it was, once.
        driver.resume()
        advanceTimeBy(RecoveryDriver.GAP_MS)
        runCurrent()
        assertEquals(listOf(8_000L), player.opens)
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(1, player.opens.size)
    }

    /** The network lost while the app was away is known when it is back: nothing is opened without it. */
    @Test
    fun theNetworkLostWhileAwayIsKnownOnTheWayBack() = runTest {
        val player = Player()
        val driver = driver(player)
        driver.opened(0)
        play(driver, 0, 10_000)
        driver.suspend()
        driver.network(false)
        driver.resume()
        driver.error(RecoveryFault.CONNECTION)
        assertEquals(RecoveryNotice.WaitingForNetwork, driver.notice)
        advanceTimeBy(60_000)
        runCurrent()
        assertTrue(player.opens.isEmpty())
        // An error on screen is not tried again behind the app when the network returns.
        driver.suspend()
        driver.network(true)
        advanceTimeBy(60_000)
        runCurrent()
        assertTrue(player.opens.isEmpty())
        driver.resume()
        advanceTimeBy(RecoveryDriver.GAP_MS)
        runCurrent()
        assertEquals(listOf(8_000L), player.opens)
    }

    /** The time the device slept between two samples is no stall: the film is not opened again for it. */
    @Test
    fun timeTheAppWasNotRunningIsNoStall() = runTest {
        val player = Player()
        val driver = driver(player)
        driver.opened(0)
        val reached = play(driver, 0, 10_000)
        advanceTimeBy(10 * 60_000)
        runCurrent()
        driver.sample(reached, received, wantsToPlay = true)
        play(driver, reached, 5_000, moving = false)
        assertTrue(player.opens.isEmpty())
        assertEquals(null, driver.notice)
        // Still watched from there on.
        play(driver, reached, 10_000, moving = false)
        assertEquals(RecoveryNotice.Reconnecting(1, 4), driver.notice)
    }

    /**
     * Before the fix a source that played well again stayed one that failed lately: nothing said it played well. It is
     * said once a minute played in a row, once per opening, never at its first picture nor after a short good run.
     */
    @Test
    fun aSourceIsSaidToPlayWellOnlyAfterAMinuteInARow() = runTest {
        val player = Player()
        val driver = driver(player)
        driver.opened(0)
        // The first picture, then a stall before the minute: still a source that failed.
        var reached = play(driver, 0, 20_000)
        assertEquals(0, player.playedWell)
        reached = play(driver, reached, 12_500, moving = false)
        advanceTimeBy(600)
        runCurrent()
        assertEquals(1, player.opens.size)
        reached = play(driver, player.opens.last(), 30_000)
        assertEquals("half a minute is not enough", 0, player.playedWell)
        reached = play(driver, reached, 32_000)
        assertEquals(1, player.playedWell)
        play(driver, reached, 120_000)
        assertEquals("once per opening", 1, player.playedWell)
        assertEquals(0, player.gaveUp.size)
    }

    /**
     * Before the fix a source that drips (the picture plays a second, then waits 20 s with the bytes trickling in,
     * again and again) was never caught: each wait was shorter than the stall bound and every second of picture started
     * the watch again, so the spinner turned for good and the viewer was never asked. Now the waits add up: opened
     * again once within 45 s, the viewer asked within 110 s; then the source plays on as it is, never given up for it.
     */
    @Test
    fun aSourceThatDripsIsOpenedAgainOnceThenAskedAbout() = runTest {
        val player = Player()
        val driver = driver(player)
        driver.opened(600_000)
        var position = play(driver, 600_000, 10_000)
        val start = testScheduler.currentTime
        var reconnectedAt: Long? = null
        var askedAt: Long? = null
        while (testScheduler.currentTime - start < 400_000) {
            repeat(40) {
                position = play(driver, position, 500, moving = false, receiving = true)
                val elapsed = testScheduler.currentTime - start
                if (reconnectedAt == null && player.opens.isNotEmpty()) reconnectedAt = elapsed
                if (askedAt == null && player.suspected > 0) askedAt = elapsed
            }
            position = play(driver, position, 1_000)
        }
        assertTrue("opened again at $reconnectedAt", (reconnectedAt ?: Long.MAX_VALUE) <= 45_000)
        assertTrue("asked at $askedAt", (askedAt ?: Long.MAX_VALUE) <= 110_000)
        assertEquals("opened again once only", 1, player.opens.size)
        assertEquals("never given up for a drip", 0, player.gaveUp.size)
        assertTrue(player.connected)
    }

    /** Plays a second and waits 20, [times] times over, bytes trickling in; stops once [done]. */
    private fun TestScope.drip(driver: RecoveryDriver, from: Long, times: Int, done: () -> Boolean = { false }): Long {
        var position = from
        repeat(times) {
            repeat(40) { if (!done()) position = play(driver, position, 500, moving = false, receiving = true) }
            if (!done()) position = play(driver, position, 1_000)
        }
        return position
    }

    /**
     * The question of a slow source lasts as long as its reason: a good minute closes it. Gone without an answer (the
     * sleep timer), it is asked again at the next evidence; answered Keep trying, it is not, and the waits are said.
     */
    @Test
    fun theQuestionOfASlowSourceExpiresComesBackAndTakesNoForAnAnswer() = runTest {
        val player = Player()
        val driver = driver(player)
        driver.opened(0)
        var position = drip(driver, play(driver, 0, 10_000), 10) { driver.asksSlow }
        assertTrue(driver.asksSlow)
        assertEquals(1, player.suspected)
        driver.questionWithdrawn()
        assertFalse(driver.asksSlow)
        // The picture moves before the next wait: added to the last one, it would be a stall, another reason to ask.
        position = play(driver, position, 2_000)
        position = drip(driver, position, 5) { driver.asksSlow }
        assertTrue("asked again", driver.asksSlow)
        assertEquals(2, player.suspected)
        // It plays well again: the question on screen closes.
        assertEquals(0, player.expired)
        position = play(driver, position, 65_000)
        assertEquals(1, player.expired)
        assertFalse(driver.asksSlow)
        // Slow once more: asked about once more, then kept.
        position = drip(driver, position, 10) { driver.asksSlow }
        assertTrue("watched again", driver.asksSlow)
        val asked = player.suspected
        driver.keepTrying()
        position = play(driver, position, 65_000)
        drip(driver, position, 10)
        assertFalse(driver.asksSlow)
        assertEquals("left alone", asked, player.suspected)
        play(driver, position, 1_000, moving = false, receiving = true)
        assertNull("a short stop is not said: the line would flash at each one", driver.notice)
        play(driver, position, 1_000, moving = false, receiving = true)
        assertEquals("its waits are said", RecoveryNotice.SlowSource, driver.notice)
        play(driver, position, 2_000)
        assertNull("until the picture moves", driver.notice)
    }

    /**
     * A question put by the sleep timer to one side, then a stall (the wait goes on) and more drips: two reasons to ask,
     * one question on screen. Answered Keep trying, the drips that follow ask nothing: before the fix they asked about
     * the next version, although the viewer had chosen to keep this one.
     */
    @Test
    fun aStallThenDripsAskOnceAndNotAgainOnceAnswered() = runTest {
        for (answers in listOf(false, true)) {
            val player = Player()
            val driver = driver(player)
            val switching = SourceSwitching(
                { 0 },
                object : SourceSwitching.Host {
                    override fun positionMs() = 0L

                    override fun play(source: PlaySource, positionMs: Long): Unit = error("nothing is switched")

                    override fun note(text: String) = Unit

                    override fun keptTrying() = driver.keepTrying()
                },
            )
            switching.known(
                PlaySource("fhd", "Full HD", listOf("http://example.com/fhd.mkv")),
                listOf("hd", "sd").map { PlaySource(it, it, listOf("http://example.com/$it.mkv"), AlternateSource.Kind.QUALITY) },
            )
            var questions = 0
            player.onSuspect = {
                val shown = switching.asks
                switching.offer(driver.asksSlow)
                if (switching.asks && !shown) questions++
            }
            player.onExpired = switching::withdraw
            driver.opened(0)
            var position = drip(driver, play(driver, 0, 10_000), 10) { switching.asks }
            assertEquals(1, questions)
            switching.withdraw()
            driver.questionWithdrawn()
            val opens = player.opens.size
            position = play(driver, position, 15_000, moving = false, receiving = true)
            assertEquals("half a minute still: opened again", opens + 1, player.opens.size)
            assertTrue("and asked about", switching.asks)
            assertEquals(2, questions)
            if (answers) switching.keepTrying()
            drip(driver, position, 10)
            assertEquals("one question, answered: $answers", 2, questions)
            assertEquals(!answers, switching.asks)
            assertEquals("the drips open nothing again", opens + 1, player.opens.size)
            driver.cancel()
        }
    }

    /** What a source does in each half second: true when the picture moves. */
    private class Behaviour(val name: String, val moves: (Int) -> Boolean)

    /**
     * Whatever the source does, with no other version to offer: the picture never stands still for more than 30 s with
     * only the spinner. A question, a line of recovery's or the error is on screen by then.
     */
    @Test
    fun neverOnlyTheSpinnerForMoreThanThirtySeconds() = runTest {
        val sources = listOf(
            Behaviour("never starts") { false },
            Behaviour("stops for good") { it < 20 },
            Behaviour("plays 1 s, waits 20 s") { it < 20 || it % 42 < 2 },
            Behaviour("plays 5 s, waits 4 s") { it < 20 || it % 18 < 10 },
            Behaviour("plays 5 s, waits 25 s") { it < 20 || it % 60 < 10 },
        )
        for (source in sources) for (receiving in listOf(true, false)) for (keeps in listOf(true, false)) for (event in listOf("none", "errors", "no network")) {
            val place = "${source.name}, receiving $receiving, keeps $keeps, $event"
            val player = Player()
            val driver = driver(player)
            val switching = SourceSwitching(
                { 0 },
                object : SourceSwitching.Host {
                    override fun positionMs() = 0L

                    override fun play(source: PlaySource, positionMs: Long): Unit = error("nothing to switch to")

                    override fun note(text: String) = Unit

                    override fun keptTrying() = driver.keepTrying()
                },
            )
            player.onSuspect = { if (!driver.gaveUp) switching.offer(driver.asksSlow) }
            player.onExpired = switching::withdraw
            driver.opened(0)
            var position = 0L
            var bare = 0L
            for (step in 0 until 1_600) {
                if (event == "no network" && step == 40) driver.network(false)
                if (event == "errors" && step % 90 == 89) driver.error(RecoveryFault.CONNECTION)
                val moving = source.moves(step) && driver.isPlaying
                position = play(driver, position, 500, moving = moving, receiving = receiving || moving)
                if (driver.gaveUp) break
                bare = if (moving || driver.notice != null || switching.asks) 0 else bare + 500
                assertTrue("only the spinner for $bare ms: $place", bare <= 30_000)
                if (keeps && switching.asks) switching.keepTrying()
            }
            driver.cancel()
        }
    }

    /**
     * Before the fix a source that played a minute, then stopped, again and again, was never asked about: each good
     * minute forgot the tries, and with them the question. The third fault within ten minutes asks.
     */
    @Test
    fun aSourceThatStopsEveryMinuteIsAskedAboutAtItsThirdFault() = runTest {
        val player = Player()
        val driver = driver(player)
        driver.opened(0)
        var position = 0L
        repeat(3) { cycle ->
            assertEquals("not asked before fault ${cycle + 1}", 0, player.suspected)
            position = play(driver, position, 65_000)
            // No picture and no byte: caught after 12 s; then opened again.
            position = play(driver, position, 12_500, moving = false)
            advanceTimeBy(1_100)
            runCurrent()
            assertEquals(cycle + 1, player.opens.size)
        }
        assertTrue("asked at the third fault", player.suspected > 0)
        assertTrue(driver.inQuestion)
        assertEquals(0, player.expired)
        // It plays well again: the question goes, though the three faults are not ten minutes old.
        play(driver, position, 65_000)
        assertEquals("the question goes after a good minute", 1, player.expired)
        assertFalse(driver.inQuestion)
        assertEquals("never given up: it plays between the faults", 0, player.gaveUp.size)
    }

    /**
     * Before the fix a network said lost and never said back (a callback missed, or out of order) kept "Waiting for
     * the network…" for good. A validated network goes on after a minute; without one the film goes on after three,
     * and the ladder reaches the question and the error.
     */
    @Test
    fun aWaitForTheNetworkEnds() = runTest {
        val player = Player()
        val driver = driver(player)
        driver.opened(0)
        play(driver, 0, 10_000)
        driver.network(false)
        player.validated = true
        driver.error(RecoveryFault.CONNECTION)
        assertEquals(RecoveryNotice.WaitingForNetwork, driver.notice)
        advanceTimeBy(RecoveryDriver.NETWORK_CHECK_MS - 1_000)
        runCurrent()
        assertTrue(player.opens.isEmpty())
        advanceTimeBy(1_000 + RecoveryDriver.GAP_MS)
        runCurrent()
        assertEquals("a validated network: on after a minute, where the film was", listOf(8_000L), player.opens)

        // No network the device knows of either: on after the ceiling, then each try is spent until the error.
        val other = Player()
        val stuck = driver(other)
        stuck.opened(0)
        play(stuck, 0, 10_000)
        stuck.network(false)
        stuck.error(RecoveryFault.CONNECTION)
        advanceTimeBy(RecoveryDriver.NETWORK_CHECK_MS + 1_000)
        runCurrent()
        assertTrue("no validated network: still waiting after a minute", other.opens.isEmpty())
        advanceTimeBy(RecoveryDriver.NETWORK_CEILING_MS - RecoveryDriver.NETWORK_CHECK_MS)
        runCurrent()
        assertEquals(1, other.opens.size)
        repeat(5) {
            stuck.error(RecoveryFault.CONNECTION)
            advanceTimeBy(20_000)
            runCurrent()
        }
        assertEquals(listOf(RecoveryFault.CONNECTION), other.gaveUp)
        assertTrue("asked about another source on the way", other.suspected > 0)
        // The network really back: the error on screen is tried again once, where the film was.
        val opened = other.opens.size
        stuck.network(true)
        advanceTimeBy(RecoveryDriver.GAP_MS)
        runCurrent()
        assertEquals(opened + 1, other.opens.size)
        assertEquals(8_000L, other.opens.last())
    }

    /** A source that gave up is remembered as failing, unless the network was the cause: before the fix it always was. */
    @Test
    fun nothingIsHeldAgainstTheSourceWhileOffline() = runTest {
        fun gaveUp(player: Player, before: (RecoveryDriver) -> Unit): Int {
            val driver = driver(player)
            driver.opened(0)
            before(driver)
            repeat(6) {
                driver.error(RecoveryFault.CONNECTION)
                advanceTimeBy(RecoveryDriver.NETWORK_CEILING_MS + 20_000)
                runCurrent()
            }
            assertEquals(listOf(RecoveryFault.CONNECTION), player.gaveUp)
            return player.failed
        }
        assertEquals("the source's own failure", 1, gaveUp(Player()) {})
        assertEquals("the network said lost", 0, gaveUp(Player()) { it.network(false) })
        assertEquals("no network at all, and nothing said it", 0, gaveUp(Player().apply { offline = true }) {})
        assertEquals("said lost, in fact there", 1, gaveUp(Player().apply { validated = true }) { it.network(false) })
        assertEquals("said back", 1, gaveUp(Player()) {
            it.network(false)
            it.network(true)
        })
    }
}
