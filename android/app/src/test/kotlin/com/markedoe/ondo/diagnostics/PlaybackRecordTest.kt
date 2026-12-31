package com.markedoe.ondo.diagnostics

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.player.PlayRequest
import com.markedoe.ondo.player.PlayerDiagnostics
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The player's "Report a playback problem" (docs/DIAGNOSTICS.md): the last minutes of playback are kept in a bounded
 * list; a press opens a session without a code and sends the press, what was kept, then the rest live; a relay that
 * cannot take it is asked again and nothing kept is lost; during a session it is a marker.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class PlaybackRecordTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    private val url = "http://panel.example.com:8080/movie/diaguser/pw-example-31/7.mkv"

    /** A relay that answers here, and the batches it took. */
    private class Relay(var opens: ClaimAnswer = ClaimAnswer.ACCEPTED, var takes: RelayAnswer = RelayAnswer.SENT) {
        var asked = 0
        val batches = ArrayList<String>()

        fun open(): RelayClaim {
            asked++
            return if (opens == ClaimAnswer.ACCEPTED) RelayClaim(opens, "REPRT23$asked", "token-example") else RelayClaim(opens)
        }

        /** Everything sent but the memory line, which comes by itself. */
        val events: List<JsonObject>
            get() = batches.flatMap { Json.parseToJsonElement(it).jsonObject["events"]!!.jsonArray }.map { it.jsonObject }.filter { it.type != "memory" }
        val types: List<String> get() = events.map { it.type }

        private val JsonObject.type: String get() = getValue("type").jsonPrimitive.content
    }

    private fun TestScope.live(relay: Relay, dispatcher: CoroutineDispatcher = StandardTestDispatcher(testScheduler)) = LiveDiagnostics(
        "https://relay.example.com",
        claim = { _, _ -> RelayClaim(ClaimAnswer.ACCEPTED, "CODED234", "token-example") },
        send = { _, _, _, batch ->
            if (relay.takes == RelayAnswer.SENT) relay.batches += batch
            relay.takes
        },
        clock = { testScheduler.currentTime },
        dispatcher = dispatcher,
        openSession = { relay.open() },
    )

    private fun JsonObject.word(name: String): String? = get(name)?.jsonPrimitive?.content

    @Before
    fun ordinaryBuild() = Diag.forget()

    @After
    fun leaveNothing() = Diag.forget()

    @Test
    fun whatIsKeptIsBoundedInNumberAndInBytesAndTheNewestStay() {
        var now = 0L
        val record = PlaybackRecord({ now++ }, maxEvents = 50, maxBytes = 20_000)
        repeat(500) { record.event(DiagEvent.IS_PLAYING, "n" to it) }
        assertEquals(50, record.size)
        repeat(500) { record.event(DiagEvent.LOAD_ERROR, "causes" to List(20) { Word("java.net.SocketTimeoutException") }) }
        assertTrue("${record.bytes}", record.bytes <= 20_000)
        assertTrue("${record.size}", record.size in 1 until 50)
        // One event larger than all the room does not stay for ever, nor stop the next ones.
        record.event(DiagEvent.TRACKS, "text" to "x".repeat(100_000))
        record.event(DiagEvent.IS_PLAYING, "n" to 1)
        assertEquals(1, record.size)
        assertTrue(record.bytes < 20_000)
    }

    /** The worst it is for: a film that opens again every 2 seconds, each time with its errors, states and formats. */
    @Test
    fun fiveMinutesOfAFilmThatLoopsFit() {
        var now = 0L
        val record = PlaybackRecord({ now })
        val player = PlayerDiagnostics(record) { now }
        repeat(5 * 60) { second ->
            now = second * 1_000L
            player.statsLine(androidx.media3.common.Player.STATE_BUFFERING, true, 1_000, 1_000, true)
            if (second % 2 == 0) {
                player.opened(PlayRequest(title = "Quiet Harbor", urls = listOf(url), isLive = false), 0, url, 1_000)
                for (type in listOf(DiagEvent.PLAYER_CREATED, DiagEvent.PLAYER_STATE, DiagEvent.BUFFERING_START, DiagEvent.POLICY_RETRY, DiagEvent.RECOVERY_ERROR, DiagEvent.RECOVERY_DECISION, DiagEvent.RECOVERY_RETRY, DiagEvent.RECOVERY_STEP)) {
                    record.event(type, "phase" to Word("RECOVERING"), "attempt" to 2, "of" to 6, "positionMs" to 1_000L)
                }
                record.event(DiagEvent.LOAD_ERROR, "stream" to record.names.stream(url), "causes" to List(6) { Word("java.net.SocketTimeoutException") }, "http" to 503)
            }
            if (second % 10 == 0) record.event(DiagEvent.MEMORY, *DeviceFacts.memory())
        }
        assertEquals("nothing let go", 300 + 150 * 10 + 30, record.size)
        assertTrue("${record.bytes}", record.bytes <= PlaybackRecord.MAX_BYTES)
    }

    /** While a film plays, a second is one small line in a list: nothing is written in JSON, hashed or sent. */
    @Test
    fun keepingCostsAlmostNothing() {
        val record = PlaybackRecord({ 0 })
        val player = PlayerDiagnostics(record) { 0 }
        repeat(60) { player.statsLine(androidx.media3.common.Player.STATE_READY, true, 0, 1_000, true) }
        assertEquals("one line a second", 60, record.size)
        val start = System.nanoTime()
        repeat(100_000) { player.statsLine(androidx.media3.common.Player.STATE_READY, true, 0, 1_000, true) }
        val microseconds = (System.nanoTime() - start) / 1_000 / 100_000
        assertTrue("$microseconds µs a line", microseconds < 200)
        assertTrue(record.size <= PlaybackRecord.MAX_EVENTS && record.bytes <= PlaybackRecord.MAX_BYTES)
    }

    @Test
    fun aPressSendsThePressThenThePastThenThePresent() = runTest {
        val relay = Relay()
        val live = live(relay)
        Diag.keepEarly { testScheduler.currentTime }
        Diag.launchMark("ready", 400, null)
        val player = PlayerDiagnostics(Diag.playback!!) { testScheduler.currentTime }
        player.opened(PlayRequest(title = "Quiet Harbor", urls = listOf(url), isLive = false), 0, url, 0)
        // Hours into the film, what opened it is still known; more events than one batch holds.
        repeat(4_000) {
            advanceTimeBy(1_000)
            Diag.playback!!.event(DiagEvent.IS_PLAYING, "n" to it)
        }
        assertNull("nothing is sent before a press", live.session.value)
        assertEquals(ReportAnswer.SENT, live.report("positionMs" to 77_000L))
        assertEquals("REPRT231", live.session.value!!.code)
        assertEquals("nothing is kept twice", 0, Diag.playback!!.size)
        Diag.playback!!.event(DiagEvent.PLAYER_ERROR, "stream" to Diag.playback!!.names.stream(url))
        advanceTimeBy(DiagnosticsSession.BATCH_PERIOD_MS + 1)
        runCurrent()
        val events = relay.events
        assertEquals(listOf("viewer.report", "session.start", "startup", "stream.open"), relay.types.take(4))
        assertEquals("77000", events[0].word("positionMs"))
        assertEquals("Quiet Harbor", events[3].word("title"))
        val past = events.filter { it.word("type") == "player.isPlaying" }.map { it.getValue("n").jsonPrimitive.long }
        assertEquals("the latest, in order, none lost", (4_000L - PlaybackRecord.MAX_EVENTS until 4_000L).toList(), past)
        assertEquals("player.error", events.last().word("type"))
        assertTrue("the past is before the session", events[3].getValue("t").jsonPrimitive.long < 0)
        assertEquals("the same stream, before and after the press", events[3]["stream"], events.last()["stream"])
        for (secret in listOf("panel", "diaguser", "pw-example")) assertFalse(relay.batches.any { secret in it })
        live.turnOff()
    }

    @Test
    fun aReportNotTakenIsSentLaterWithAllThatWasKept() = runTest {
        for (refusal in listOf(ClaimAnswer.UNREACHABLE, ClaimAnswer.TOO_MANY)) {
            val relay = Relay(opens = refusal)
            val live = live(relay)
            Diag.keepEarly { testScheduler.currentTime }
            val record = Diag.playback!!
            record.event(DiagEvent.IS_PLAYING, "n" to 1)
            assertEquals(ReportAnswer.LATER, live.report("positionMs" to 1L))
            assertNull(live.session.value)
            record.event(DiagEvent.IS_PLAYING, "n" to 2)
            assertEquals(ReportAnswer.LATER, live.report("positionMs" to 2L))
            relay.opens = ClaimAnswer.ACCEPTED
            advanceTimeBy(70_000)
            runCurrent()
            assertNotNull("asked again by itself", live.session.value)
            assertEquals(listOf("viewer.report", "viewer.report", "session.start", "player.isPlaying", "player.isPlaying"), relay.types)
            val asked = relay.asked
            advanceTimeBy(5 * 60_000)
            assertEquals("and no more once it runs", asked, relay.asked)
            live.turnOff()
        }
    }

    /** The session is open but the network goes: the batches wait, in order. */
    @Test
    fun aReportWhoseBatchesFailIsNotSaidToBeSent() = runTest {
        val relay = Relay(takes = RelayAnswer.FAILED)
        val live = live(relay)
        Diag.keepEarly { testScheduler.currentTime }
        Diag.playback!!.event(DiagEvent.IS_PLAYING, "n" to 1)
        assertEquals(ReportAnswer.LATER, live.report())
        relay.takes = RelayAnswer.SENT
        advanceTimeBy(DiagnosticsSession.BATCH_PERIOD_MS + 1)
        runCurrent()
        assertEquals(listOf("viewer.report", "session.start", "player.isPlaying"), relay.types)
        live.turnOff()
    }

    @Test
    fun ondoLeavingTheScreenStopsTheTriesAndKeepsWhatIsThere() = runTest {
        val relay = Relay(opens = ClaimAnswer.UNREACHABLE)
        val live = live(relay)
        Diag.keepEarly { testScheduler.currentTime }
        Diag.playback!!.event(DiagEvent.IS_PLAYING, "n" to 1)
        live.report()
        live.appLeft()
        val asked = relay.asked
        relay.opens = ClaimAnswer.ACCEPTED
        advanceTimeBy(10 * 60_000)
        assertEquals("nothing is asked behind the app", asked, relay.asked)
        assertNull(live.session.value)
        assertEquals(ReportAnswer.SENT, live.report())
        assertEquals(listOf("viewer.report", "viewer.report", "session.start", "player.isPlaying"), relay.types)
        live.appLeft()
        assertNull("a report ends as Ondo leaves", live.session.value)
    }

    @Test
    fun duringASessionAPressIsAMarker() = runTest {
        val relay = Relay()
        val live = live(relay)
        Diag.keepEarly { testScheduler.currentTime }
        assertEquals(ClaimAnswer.ACCEPTED, live.turnOn("123456"))
        assertEquals(ReportAnswer.MARKED, live.report("positionMs" to 5L))
        assertEquals("the coded session goes on", "CODED234", live.session.value!!.code)
        assertEquals("no session of its own", 0, relay.asked)
        advanceTimeBy(LiveDiagnostics.REPORT_MS * 2)
        assertNotNull("nor its 30 minutes", live.session.value)
        assertEquals(listOf("session.start", "viewer.report"), relay.types)
        live.turnOff()
    }

    @Test
    fun aReportEndsAfter30MinutesAndTheNextOneIsAnotherSession() = runTest {
        val relay = Relay()
        val live = live(relay)
        Diag.keepEarly { testScheduler.currentTime }
        PlayerDiagnostics(Diag.playback!!) { testScheduler.currentTime }.opened(PlayRequest(title = "Quiet Harbor", urls = listOf(url), isLive = false), 0, url, 0)
        live.report()
        assertEquals("a second press marks", ReportAnswer.MARKED, live.report())
        advanceTimeBy(LiveDiagnostics.REPORT_MS)
        runCurrent()
        assertNull(live.session.value)
        assertNull("nothing to say in Settings", live.lastStop.value)
        Diag.playback!!.event(DiagEvent.IS_PLAYING, "n" to 1)
        assertEquals("kept again", 1, Diag.playback!!.size)
        relay.batches.clear()
        assertEquals(ReportAnswer.SENT, live.report())
        assertEquals("REPRT232", live.session.value!!.code)
        val again = relay.events.single { it.word("type") == "stream.open" }
        assertEquals("what plays is said again", "Quiet Harbor", again.word("title"))
        assertNull("without the other session's name for it", again["stream"])
        live.turnOff()
    }
}
