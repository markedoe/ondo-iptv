package com.markedoe.ondo.player

import android.os.Looper
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.OndoApplication
import com.markedoe.ondo.diagnostics.ClaimAnswer
import com.markedoe.ondo.diagnostics.Diag
import com.markedoe.ondo.diagnostics.DiagEvent
import com.markedoe.ondo.diagnostics.DiagnosticsSink
import com.markedoe.ondo.diagnostics.LiveDiagnostics
import com.markedoe.ondo.diagnostics.RelayAnswer
import com.markedoe.ondo.diagnostics.RelayClaim
import com.markedoe.ondo.diagnostics.Word
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Live diagnostics costs nothing in an ordinary build (docs/DIAGNOSTICS.md): the player makes no collector and registers
 * no listener; the recovery, the load error policy and the changes of source keep the sink that does nothing. In a build
 * with diagnostics the player is listened to, session or not.
 */
@RunWith(AndroidJUnit4::class)
@Config(application = OndoApplication::class, qualifiers = "w411dp-h891dp-xxhdpi")
class PlayerDiagnosticsTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    private val app: OndoApplication = ApplicationProvider.getApplicationContext()

    private val request = PlayRequest(title = "Film", urls = listOf("http://127.0.0.1:9/film.mp4"), isLive = false)

    @After
    fun leaveNothing() = Diag.forget()

    @Test
    fun anOrdinaryBuildAttachesNoCollectorOrListener() {
        val before = PlayerDiagnostics.made.get()
        val player = Robolectric.buildActivity(PlayerActivity::class.java, PlayerActivity.intent(app, request)).setup()
        assertFalse(player.get().diagnosticsAttached)
        assertEquals("no collector made", before, PlayerDiagnostics.made.get())
        assertSame(DiagnosticsSink.None, app.liveDiagnostics.sink)
        player.pause().stop().destroy()
    }

    /** Live diagnostics with a relay that answers here: nothing goes to the network. */
    private fun fakeRelay(): LiveDiagnostics {
        val live = LiveDiagnostics("https://relay.example.com", { _, _ -> RelayClaim(ClaimAnswer.ACCEPTED, "ABCD2345", "token-example") }, { _, _, _, _ -> RelayAnswer.SENT }, clock = { 0L }, dispatcher = Dispatchers.Unconfined)
        app.liveDiagnosticsForTests = live
        return live
    }

    @Test
    fun aBuildWithDiagnosticsListensToThePlayer() {
        Diag.keepEarly(SystemClock::elapsedRealtime)
        val live = fakeRelay()
        assertSame(live, app.liveDiagnostics)
        assertEquals(ClaimAnswer.ACCEPTED, runBlocking { live.turnOn("123456") })
        try {
            val before = PlayerDiagnostics.made.get()
            val player = Robolectric.buildActivity(PlayerActivity::class.java, PlayerActivity.intent(app, request)).setup()
            assertTrue(player.get().diagnosticsAttached)
            assertEquals(before + 1, PlayerDiagnostics.made.get())
            player.pause().stop().destroy()
        } finally {
            live.turnOff()
        }
        assertSame(DiagnosticsSink.None, live.sink)
    }

    /**
     * The stats line says the bytes really received: on a TV the estimate stayed at Media3's first guess (4300000) for a
     * whole film, whose one transfer never ends.
     */
    @Test
    fun theStatsLineSaysWhatWasReceivedAndNoGuess() {
        var now = 0L
        var bytes = 0L
        val sent = ArrayList<String>()
        val session = com.markedoe.ondo.diagnostics.DiagnosticsSession("ABCD2345", com.markedoe.ondo.diagnostics.Anonymizer("salt"), { now }, Dispatchers.Unconfined, { batch ->
            sent += batch
            RelayAnswer.SENT
        })
        val diagnostics = PlayerDiagnostics(session, received = { bytes }, clock = { now })
        val time = androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime(0, androidx.media3.common.Timeline.EMPTY, 0, null, 0, androidx.media3.common.Timeline.EMPTY, 0, null, 0, 0)
        fun line(): String {
            sent.clear()
            diagnostics.statsLine(androidx.media3.common.Player.STATE_READY, true, 0, 1_000, true)
            runBlocking { session.flush() }
            return sent.single()
        }
        // Media3's first guess, told before anything was measured.
        diagnostics.onBandwidthEstimate(time, 0, 0, 4_300_000)
        diagnostics.onIsLoadingChanged(time, true)
        now = 1_000
        bytes = 2_000_000
        line().let {
            assertTrue(it, it.contains("\"receivedBps\":16000000"))
            assertFalse(it, it.contains("bandwidthBps"))
            assertTrue(it, it.contains("\"loadingMs\":1000") && it.contains("\"loads\":1"))
        }
        // The buffer is full: it stops and starts again within the second, in one line.
        diagnostics.onIsLoadingChanged(time, false)
        now = 1_600
        diagnostics.onIsLoadingChanged(time, true)
        now = 1_800
        diagnostics.onIsLoadingChanged(time, false)
        now = 2_000
        diagnostics.onBandwidthEstimate(time, 3_000, 9_000_000, 24_000_000)
        line().let {
            assertTrue(it, it.contains("\"receivedBps\":0") && it.contains("\"loadingMs\":200") && it.contains("\"loads\":1"))
            assertTrue(it, it.contains("\"bandwidthBps\":24000000"))
        }
        // A film's reserve, and the card of a viewer who turned it on: what it did, and nothing that names it.
        val card = ReadAhead.State.Card(used = false, 0, 0, 0, null)
        val reserve = ReadAhead.State(0, 0, 40L shl 20, 1, 0, 0, 0, 0, 0, connected = true, complete = false, filmBytesPerSecond = null)
        for ((held, word) in listOf(
            null to "OFF", card to "WAITING", card.copy(used = true, bytes = 64L shl 20, writtenBytes = 128L shl 20, slowestWriteMs = 180) to "USED",
            card.copy(loss = ReadAhead.CardLoss.EJECTED) to "EJECTED",
        )) {
            diagnostics.reserve = reserve.copy(card = held)
            line().let {
                assertTrue(it, it.contains("\"card\":\"$word\""))
                assertEquals(it, held != null, it.contains("cardMb"))
                if (word == "USED") assertTrue(it, it.contains("\"cardMb\":64") && it.contains("\"cardWrittenMb\":128") && it.contains("\"cardSlowestWriteMs\":180"))
            }
        }
    }

    @Test
    fun aSessionThatEndsWhileThePlayerIsOpenLeavesItsPlaybackKeptForTheNext() {
        Diag.keepEarly(SystemClock::elapsedRealtime)
        val live = fakeRelay()
        assertEquals(ClaimAnswer.ACCEPTED, runBlocking { live.turnOn("123456") })
        val player = Robolectric.buildActivity(PlayerActivity::class.java, PlayerActivity.intent(app, request)).setup()
        assertEquals("the session has it all", 0, Diag.playback!!.size)
        live.turnOff()
        shadowOf(Looper.getMainLooper()).idle()
        player.get().liveRecovery.diagnostics.event(DiagEvent.LIVE_DECISION, "cause" to Word("ended"))
        assertTrue("kept in memory", Diag.playback!!.size > 0)
        assertSame("and sent nowhere", DiagnosticsSink.None, live.sink)
        player.pause().stop().destroy()
    }
}
