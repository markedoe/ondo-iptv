package com.markedoe.ondo.player

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.OndoApplication
import com.markedoe.ondo.diagnostics.ClaimAnswer
import com.markedoe.ondo.diagnostics.DiagnosticsSink
import com.markedoe.ondo.diagnostics.LiveDiagnostics
import com.markedoe.ondo.diagnostics.RelayAnswer
import com.markedoe.ondo.diagnostics.RelayClaim
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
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
 * Live diagnostics costs nothing while it is off (docs/DIAGNOSTICS.md): the player makes no collector and registers no
 * listener; the recovery, the load error policy and the changes of source keep the sink that does nothing. On, the
 * player's listener is attached.
 */
@RunWith(AndroidJUnit4::class)
@Config(application = OndoApplication::class, qualifiers = "w411dp-h891dp-xxhdpi")
class PlayerDiagnosticsTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    private val app: OndoApplication = ApplicationProvider.getApplicationContext()

    private val request = PlayRequest(title = "Film", urls = listOf("http://127.0.0.1:9/film.mp4"), isLive = false)

    @Test
    fun offNoCollectorOrListenerIsAttached() {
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
    fun onThePlayersListenerIsAttached() {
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

    @Test
    fun aSessionThatEndsWhileThePlayerIsOpenLetsItGo() {
        val live = fakeRelay()
        assertEquals(ClaimAnswer.ACCEPTED, runBlocking { live.turnOn("123456") })
        val player = Robolectric.buildActivity(PlayerActivity::class.java, PlayerActivity.intent(app, request)).setup()
        assertTrue(player.get().diagnosticsAttached)
        live.turnOff()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse("nothing listens to the player any more", player.get().diagnosticsAttached)
        player.pause().stop().destroy()
    }
}
