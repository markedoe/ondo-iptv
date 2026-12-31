package com.markedoe.ondo.player

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.core.view.children
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ApplicationProvider
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.OndoApplication
import java.net.InetAddress
import java.net.ServerSocket
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The player closing: stopped as soon as it leaves the screen, so that its decoders and its connection close on its own
 * thread and its release, which the main thread waits for, finds them closed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = OndoApplication::class, qualifiers = "w411dp-h891dp-xxhdpi")
class PlayerClosingTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    /** Takes the connection and never answers: the film stays opening. */
    private val server = ServerSocket(0, 5, InetAddress.getLoopbackAddress())
    private val app: OndoApplication = ApplicationProvider.getApplicationContext()
    private val request get() = PlayRequest(title = "Northern Lights", urls = listOf("http://127.0.0.1:${server.localPort}/film.mp4"), isLive = false)

    @After
    fun close() = server.close()

    private fun playerOf(activity: PlayerActivity): Player =
        generateSequence(listOf<View>(activity.window.decorView)) { level ->
            level.flatMap { (it as? ViewGroup)?.children?.toList().orEmpty() }.takeIf { it.isNotEmpty() }
        }.flatten().filterIsInstance<PlayerView>().first().player!!

    @Test
    fun closingStopsThePlayerBeforeItsReleaseWaitsForIt() {
        val controller = Robolectric.buildActivity(PlayerActivity::class.java, PlayerActivity.intent(app, request)).setup()
        val player = playerOf(controller.get())
        assertEquals("opening the film", Player.STATE_BUFFERING, player.playbackState)
        controller.get().finish()
        controller.pause()
        assertEquals("stopped as it leaves the screen", Player.STATE_IDLE, player.playbackState)
        controller.stop().destroy()
    }

    /**
     * Waiting for the network, however long, is playback: no refresh takes it back from the film. Paused, it counts the half
     * hour (`OndoRepository.IDLE_PLAYER_MS`).
     */
    @Test
    fun aFilmThatWaitsForTheNetworkHoldsTheRefreshesAPausedOneDoesNotForLong() {
        val controller = Robolectric.buildActivity(PlayerActivity::class.java, PlayerActivity.intent(app, request)).setup()
        val player = playerOf(controller.get())
        assertTrue(app.repository.playerOpenNow.value)
        assertTrue("waits", player.playWhenReady && player.playbackState != Player.STATE_ENDED)
        assertTrue("held as one that plays", !app.repository.countsIdlePlayer)
        player.pause()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("counts as paused", app.repository.countsIdlePlayer)
        player.play()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse("plays again", app.repository.countsIdlePlayer)
        controller.pause().stop().destroy()
        assertFalse(app.repository.playerOpenNow.value)
    }

    /** Something over the player (a system dialog) pauses the activity: the film stays opened. */
    @Test
    fun aPauseThatDoesNotCloseLeavesThePlayerOpened() {
        val controller = Robolectric.buildActivity(PlayerActivity::class.java, PlayerActivity.intent(app, request)).setup()
        val player = playerOf(controller.get())
        controller.pause()
        assertEquals("still opened", Player.STATE_BUFFERING, player.playbackState)
        controller.stop().destroy()
    }
}
