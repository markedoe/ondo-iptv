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
import com.markedoe.ondo.data.OndoRepository
import java.net.InetAddress
import java.net.ServerSocket
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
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

    /**
     * Paused for half an hour, the refreshes run again: the buffer goes to them, whole, and Play opens the film again where
     * it was.
     */
    @Test
    fun aLongPauseGivesTheBuffersMemoryToTheRefreshes() {
        val start = 600_000L
        val controller = Robolectric.buildActivity(PlayerActivity::class.java, PlayerActivity.intent(app, request.copy(startPositionMs = start))).setup()
        val activity = controller.get()
        val player = playerOf(activity)
        val allocator = activity.bufferRoom.allocator
        List(100) { allocator.allocate() }.forEach(allocator::release)
        player.pause()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(OndoRepository.IDLE_PLAYER_MS - 5_000))
        assertEquals("a shorter pause keeps it", Player.STATE_BUFFERING, player.playbackState)
        assertTrue(allocator.unusedBytesAllocated > 0)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10_000))
        assertFalse("the refreshes run", app.repository.playerOpenNow.value)
        assertEquals(Player.STATE_IDLE, player.playbackState)
        assertEquals(0, allocator.unusedBytesAllocated + allocator.totalBytesAllocated)
        assertEquals("where it was", start, player.currentPosition)

        player.play()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("opened again", Player.STATE_BUFFERING, player.playbackState)
        assertEquals(start, player.currentPosition)
        assertTrue("the refreshes stop", app.repository.playerOpenNow.value)
        assertSame("its room serves again", allocator, activity.bufferRoom.allocator)
        controller.pause().stop().destroy()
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

    /** The next film may open before this screen is destroyed: its buffer goes as it leaves, not two at once. */
    @Test
    fun closingGivesTheBuffersMemoryBackBeforeTheScreenIsDestroyed() {
        val controller = Robolectric.buildActivity(PlayerActivity::class.java, PlayerActivity.intent(app, request)).setup()
        val allocator = controller.get().bufferRoom.allocator
        List(100) { allocator.allocate() }.forEach(allocator::release)
        assertTrue("kept for the next opening", allocator.unusedBytesAllocated > 0)
        controller.get().finish()
        controller.pause()
        assertEquals(0, allocator.unusedBytesAllocated)
        controller.stop().destroy()
    }

    /** A player whose decoder hangs keeps its blocks after its release: the next one, whatever asked for it, has its own room. */
    @Test
    fun aPlayerThatKeepsItsBlocksTakesNoRoomFromTheNext() {
        val controller = Robolectric.buildActivity(PlayerActivity::class.java, PlayerActivity.intent(app, request)).setup()
        val activity = controller.get()
        val ways = mapOf<String, () -> Unit>(
            "a new player for the same film" to { activity.rebuildPlayer() },
            "another title" to { activity.switchTo(request) },
        )
        for ((way, change) in ways) {
            val room = activity.bufferRoom
            repeat(100) { room.allocator.allocate() }
            change()
            assertNotSame(way, room, activity.bufferRoom)
            assertEquals(way, 0, activity.bufferRoom.allocator.totalBytesAllocated)
            val shared = activity.bufferRoom
            change()
            assertSame("$way, the blocks given back: the same room", shared, activity.bufferRoom)
        }
        controller.pause().stop().destroy()
    }
}
