package com.markedoe.ondo.diagnostics

import android.content.Context
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.markedoe.ondo.BuildConfig
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.OndoApplication
import com.markedoe.ondo.ui.screens.SettingsActions
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Settings → Diagnostics → Live diagnostics (docs/DIAGNOSTICS.md): turned on with a six-digit code, which Ondo's relay
 * (its address built in) trades for a session and its token; a refused code leaves it off; the token lives in memory
 * only, nothing is written to the disk, and the session ends when Ondo leaves the screen. Batches hold 200 events at
 * most, a failed one is sent again, and the queue keeps the newest.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class LiveDiagnosticsTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    private val context: Context = ApplicationProvider.getApplicationContext()

    private val address = "https://relay.example.com"

    /** A relay that answers here: what was asked, and what was sent with which token. */
    private class Relay(var answer: ClaimAnswer = ClaimAnswer.ACCEPTED, var sendAnswer: RelayAnswer = RelayAnswer.SENT) {
        val claimed = mutableListOf<Pair<String, String>>()
        val batches = mutableListOf<String>()
        val tokens = mutableListOf<String>()

        suspend fun claim(address: String, code: String): RelayClaim {
            claimed += address to code
            return if (answer == ClaimAnswer.ACCEPTED) RelayClaim(answer, "SESS${claimed.size}AB", "token-example-${claimed.size}") else RelayClaim(answer)
        }

        suspend fun send(address: String, token: String, session: String, batch: String): RelayAnswer {
            if (sendAnswer == RelayAnswer.SENT) {
                batches += batch
                tokens += token
            }
            return sendAnswer
        }
    }

    private fun diagnostics(relay: Relay, clock: () -> Long = { 0 }, dispatcher: CoroutineDispatcher = Dispatchers.Unconfined) =
        LiveDiagnostics(address, relay::claim, relay::send, clock = clock, dispatcher = dispatcher)

    @Test
    @Config(application = OndoApplication::class)
    fun theRelaysAddressComesFromTheBuild() {
        val app = ApplicationProvider.getApplicationContext<OndoApplication>()
        // Not said on a failure: a build may have the real one.
        assertTrue(BuildConfig.DIAGNOSTICS_RELAY == app.liveDiagnostics.address)
        assertEquals(BuildConfig.DIAGNOSTICS_RELAY.isNotEmpty(), app.liveDiagnostics.isAvailable)
    }

    @Test
    fun aBuildWithoutARelayHasNoLiveDiagnostics() = runTest {
        val relay = Relay()
        val live = LiveDiagnostics("", relay::claim, relay::send, clock = { 0 }, dispatcher = Dispatchers.Unconfined)
        assertNull("left out of Settings", SettingsActions(liveDiagnostics = live).shownDiagnostics)
        assertEquals(ClaimAnswer.UNREACHABLE, live.turnOn("123456"))
        assertTrue("nothing asked", relay.claimed.isEmpty())
        assertNull("no session, so no dot", live.session.value)
        val withRelay = diagnostics(relay)
        assertSame(withRelay, SettingsActions(liveDiagnostics = withRelay).shownDiagnostics)
    }

    @Test
    fun offNothingIsCollected() {
        val live = diagnostics(Relay())
        assertSame(DiagnosticsSink.None, live.sink)
        assertFalse(live.sink.isOn)
        assertNull(live.session.value)
    }

    @Test
    fun aRefusedCodeLeavesItOff() = runTest {
        for (answer in listOf(ClaimAnswer.REFUSED, ClaimAnswer.TOO_MANY, ClaimAnswer.UNREACHABLE)) {
            val relay = Relay(answer)
            val live = diagnostics(relay)
            assertEquals(answer, live.turnOn("123456"))
            assertEquals(listOf(address to "123456"), relay.claimed)
            assertNull(live.session.value)
            assertSame(DiagnosticsSink.None, live.sink)
        }
    }

    @Test
    fun aCodeIsSixDigitsOrItIsNotEvenAsked() = runTest {
        val relay = Relay()
        val live = diagnostics(relay)
        for (typed in listOf("", "12345", "1234567", "12a456", "12 456")) {
            assertEquals(typed, ClaimAnswer.INVALID_CODE, live.turnOn(typed))
        }
        assertTrue(relay.claimed.isEmpty())
        assertEquals(ClaimAnswer.ACCEPTED, live.turnOn(" 654321 "))
        assertEquals(listOf(address to "654321"), relay.claimed)
    }

    @Test
    fun aClaimedCodeStartsTheSessionWithItsTokenInTheBatches() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val relay = Relay()
        val live = diagnostics(relay, clock = { testScheduler.currentTime }, dispatcher = dispatcher)
        assertEquals(ClaimAnswer.ACCEPTED, live.turnOn("123456"))
        val session = live.session.value!!
        assertEquals("the relay's session id is shown", "SESS1AB", session.code)
        assertSame(session, live.sink)
        advanceTimeBy(DiagnosticsSession.BATCH_PERIOD_MS + 1)
        runCurrent()
        assertTrue(relay.batches.any { it.contains("\"type\":\"session.start\"") })
        assertEquals(setOf("token-example-1"), relay.tokens.toSet())
        live.turnOff()
        assertNull(live.session.value)
        // A new activation needs a new code: the next one has its own session and token.
        assertEquals(ClaimAnswer.ACCEPTED, live.turnOn("222222"))
        assertEquals("SESS2AB", live.session.value!!.code)
        live.turnOff()
    }

    @Test
    @Config(application = OndoApplication::class)
    fun nothingIsWrittenAndNothingIsLeftOnceOndoLeaves() = runTest {
        val app = ApplicationProvider.getApplicationContext<OndoApplication>()
        val relay = Relay()
        app.liveDiagnosticsForTests = diagnostics(relay)
        assertEquals(ClaimAnswer.ACCEPTED, app.liveDiagnostics.turnOn("123456"))
        app.processEvent(Lifecycle.Event.ON_PAUSE)
        assertNotNull("a pause is no stop", app.liveDiagnostics.session.value)
        app.processEvent(Lifecycle.Event.ON_STOP)
        assertNull(app.liveDiagnostics.session.value)
        assertEquals(StopReason.APP_LEFT, app.liveDiagnostics.lastStop.value)
        assertTrue("no preference file of its own", prefsFiles().none { it.contains("diagnostic") })
        val disk = File(context.applicationInfo.dataDir).walkTopDown().filter { it.isFile }.map { it.readBytes().toString(Charsets.ISO_8859_1) }
        assertFalse("the token is on no file", disk.any { it.contains("token-example-1") })
    }

    private fun prefsFiles(): Set<String> =
        File(context.applicationInfo.dataDir, "shared_prefs").listFiles()?.map { it.name }?.toSet().orEmpty()

    @Test
    fun aCodeAnsweredAfterOndoLeftStartsNothing() = runTest {
        lateinit var live: LiveDiagnostics
        live = LiveDiagnostics(address, { _, _ ->
            live.appLeft()
            RelayClaim(ClaimAnswer.ACCEPTED, "ABCD2345", "token-example")
        }, { _, _, _, _ -> RelayAnswer.SENT }, clock = { 0L }, dispatcher = Dispatchers.Unconfined)
        assertEquals(ClaimAnswer.UNREACHABLE, live.turnOn("123456"))
        assertNull(live.session.value)
    }

    @Test
    fun theRelayEndingTheSessionEndsIt() = runTest {
        for ((answer, reason) in listOf(RelayAnswer.REFUSED to StopReason.SESSION_REFUSED, RelayAnswer.FULL to StopReason.RELAY_FULL)) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val relay = Relay()
            val live = diagnostics(relay, clock = { testScheduler.currentTime }, dispatcher = dispatcher)
            live.turnOn("123456")
            relay.sendAnswer = answer
            advanceTimeBy(DiagnosticsSession.BATCH_PERIOD_MS + 1)
            runCurrent()
            assertNull(live.session.value)
            assertEquals(reason, live.lastStop.value)
        }
    }

    @Test
    fun aSessionEndsAsSoonAsOndoLeavesTheScreen() = runTest {
        val live = diagnostics(Relay())
        live.turnOn("123456")
        val session = live.session.value!!
        live.appLeft()
        assertNull(live.session.value)
        assertFalse(session.isOn)
        assertEquals(StopReason.APP_LEFT, live.lastStop.value)
        assertSame(DiagnosticsSink.None, live.sink)
    }

    @Test
    fun batchesHold200EventsAtMostAndAFailedOneIsSentAgain() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val batches = mutableListOf<String>()
        var answer = RelayAnswer.FAILED
        val session = DiagnosticsSession("ABCD2345", Anonymizer("salt"), { testScheduler.currentTime }, dispatcher, { batch ->
            if (answer == RelayAnswer.SENT) batches += batch
            answer
        })
        repeat(450) { session.event(DiagEvent.STATS, "i" to it) }
        session.flush()
        assertTrue("nothing went", batches.isEmpty())
        answer = RelayAnswer.SENT
        session.flush()
        val sizes = batches.map { Json.parseToJsonElement(it).jsonObject["events"]!!.jsonArray.size }
        assertEquals(listOf(200, 200, 50), sizes)
        val firsts = batches.map { Json.parseToJsonElement(it).jsonObject["events"]!!.jsonArray.first().jsonObject["i"]!!.jsonPrimitive.int }
        assertEquals("in order, none lost", listOf(0, 200, 400), firsts)
        session.stop()
    }

    @Test
    fun theQueueKeepsTheNewestEvents() {
        val queue = DiagnosticsQueue(capacity = 3)
        fun event(t: Long) = DiagnosticsEvent(t, DiagEvent.STATS, emptyArray())
        repeat(5) { queue.offer(event(it.toLong())) }
        assertEquals(2, queue.dropped)
        assertEquals(listOf(2L, 3L, 4L), queue.drain(10).map { it.t })
        queue.offer(event(5))
        queue.putBack(listOf(event(100), event(101), event(102)))
        assertEquals("what goes back fits behind the newer ones", listOf(101L, 102L, 5L), queue.drain(10).map { it.t })
    }
}
