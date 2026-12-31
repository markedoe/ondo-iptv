package com.markedoe.ondo.player

import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.core.view.children
import androidx.lifecycle.Lifecycle
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.OndoApplication
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A live channel its server closes: it opens again at once the first time, then after a wait that grows, its connection
 * closed meanwhile and a line saying so; after five times, or a minute without a picture, the error, whose Try Again
 * opens it at once. Zapping never waits, and nothing opens behind the app. The server answers nothing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = OndoApplication::class, qualifiers = "w960dp-h540dp-land-television-xhdpi")
class LiveReconnectionTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val compose = createEmptyComposeRule()

    private val app: OndoApplication = ApplicationProvider.getApplicationContext()
    private val server = SilentServer()
    private lateinit var scenario: ActivityScenario<PlayerActivity>

    private fun address(name: String) = "http://127.0.0.1:${server.port}/$name"

    private fun channel(number: Int) = PlayRequest(title = "World Report $number", urls = listOf(address("$number.ts")), isLive = true)

    /** A channel with a second address, which played, on screen. */
    private fun playTwoAddresses() = scenario.onActivity {
        it.switchTo(channel(3).copy(urls = listOf(address("3.m3u8"), address("3.ts"))))
        it.liveRecovery.moved(SystemClock.elapsedRealtime())
    }

    private fun fail() = scenario.onActivity {
        it.handleError(PlaybackException("connection lost", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
    }

    private fun opened(): String = player().currentMediaItem?.localConfiguration?.uri.toString()

    @Before
    fun open() {
        scenario = ActivityScenario.launch(PlayerActivity.intent(app, channel(1)))
        settle()
    }

    @After
    fun close() {
        scenario.close()
        server.close()
    }

    private fun settle(ms: Long = 50) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        compose.waitForIdle()
    }

    private fun player(): Player {
        var found: Player? = null
        scenario.onActivity { activity ->
            found = generateSequence(listOf<View>(activity.window.decorView)) { level ->
                level.flatMap { (it as? ViewGroup)?.children?.toList().orEmpty() }.takeIf { it.isNotEmpty() }
            }.flatten().filterIsInstance<PlayerView>().first().player
        }
        return requireNotNull(found)
    }

    private fun shown(tag: String): Boolean = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun aClosedChannelOpensAgainAtOnceThenWaits() {
        assertEquals(Player.STATE_BUFFERING, player().playbackState)
        val playing = player()
        scenario.onActivity {
            playing.stop()
            it.reopenLive()
        }
        assertEquals("a short drop: at once", Player.STATE_BUFFERING, player().playbackState)
        settle()
        assertFalse("nor a line for it", shown("recoveryPill"))
        scenario.onActivity { it.reopenLive() }
        settle()
        assertEquals("the connection is closed during the wait", Player.STATE_IDLE, player().playbackState)
        compose.onNodeWithTag("recoveryPill").assertTextContains("2/5", substring = true)
        settle(400)
        assertEquals("not opened at once", Player.STATE_IDLE, player().playbackState)
        // 1 s, times a jitter of at most 1.2.
        settle(1_000)
        assertEquals("opened again", Player.STATE_BUFFERING, player().playbackState)
        assertTrue(player().playWhenReady)
    }

    @Test
    fun aChannelThatKeepsClosingEndsOnTheErrorAndTryAgainOpensItAtOnce() {
        repeat(LiveReconnects.LIMIT) { scenario.onActivity { it.reopenLive() } }
        settle()
        assertFalse("no error yet", shown("tryAgain"))
        compose.onNodeWithTag("recoveryPill").assertTextContains("5/5", substring = true)
        scenario.onActivity { it.reopenLive() }
        settle()
        assertTrue(shown("tryAgain"))
        assertTrue(compose.onAllNodes(hasText("This channel keeps stopping", substring = true)).fetchSemanticsNodes().isNotEmpty())
        settle(30_000)
        assertEquals("nothing opens behind the error", Player.STATE_IDLE, player().playbackState)
        compose.onNodeWithTag("tryAgain").performClick()
        settle()
        assertEquals("at once", Player.STATE_BUFFERING, player().playbackState)
        assertTrue(player().playWhenReady)
    }

    @Test
    fun zappingDoesNotWaitAndTheChannelLeftIsNotOpenedAgain() {
        scenario.onActivity {
            repeat(2) { _ -> it.reopenLive() }
            it.switchTo(channel(2))
        }
        assertEquals("the new channel opens at once", Player.STATE_BUFFERING, player().playbackState)
        settle(3_000)
        assertFalse("no line about the channel left", shown("recoveryPill"))
        assertEquals(address("2.ts"), opened())
    }

    /** A channel that played and fails: its other address at once, then its first one again after a wait, and so on. */
    @Test
    fun aChannelThatFailsAfterItPlayedReconnectsFromItsFirstAddress() {
        playTwoAddresses()
        fail()
        assertEquals("the other address, at once", address("3.ts"), opened())
        fail()
        settle()
        assertEquals("then after a wait, the connection closed", Player.STATE_IDLE, player().playbackState)
        compose.onNodeWithTag("recoveryPill").assertTextContains("2/10", substring = true)
        assertFalse(shown("tryAgain"))
        settle(1_300)
        assertEquals(Player.STATE_BUFFERING, player().playbackState)
        assertEquals("the first one", address("3.m3u8"), opened())
        // Before the fix a change of address never waited.
        fail()
        settle(1_300)
        assertEquals("a longer wait before the other one", Player.STATE_IDLE, player().playbackState)
        settle(1_200)
        assertEquals(Player.STATE_BUFFERING, player().playbackState)
        assertEquals(address("3.ts"), opened())
    }

    /** Nothing opens behind the app; back on screen, the address that was waiting does. */
    @Test
    fun aWaitCutByLeavingGoesOnOnTheWayBack() {
        playTwoAddresses()
        repeat(2) { fail() }
        settle()
        scenario.moveToState(Lifecycle.State.CREATED)
        settle(30_000)
        assertEquals("nothing behind the app", Player.STATE_IDLE, player().playbackState)
        // Stopping meanwhile opens nothing either.
        fail()
        settle(30_000)
        assertEquals(Player.STATE_IDLE, player().playbackState)
        scenario.moveToState(Lifecycle.State.RESUMED)
        settle()
        assertEquals(Player.STATE_BUFFERING, player().playbackState)
        assertEquals(address("3.m3u8"), opened())
    }

    /** The other address, too, waits for the app to be back. */
    @Test
    fun theNextAddressIsNotOpenedBehindTheApp() {
        playTwoAddresses()
        scenario.moveToState(Lifecycle.State.CREATED)
        fail()
        settle()
        assertEquals(Player.STATE_IDLE, player().playbackState)
        scenario.moveToState(Lifecycle.State.RESUMED)
        settle()
        assertEquals(address("3.ts"), opened())
        assertEquals(Player.STATE_BUFFERING, player().playbackState)
    }

    /** Before the fix Play during the wait opened the address that had just failed, and the planned one never. */
    @Test
    fun playDuringTheWaitOpensTheAddressPlanned() {
        playTwoAddresses()
        repeat(2) { fail() }
        settle()
        assertEquals("the address that failed last", address("3.ts"), opened())
        scenario.onActivity { it.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY)) }
        assertEquals("the one planned, without the rest of the wait", address("3.m3u8"), opened())
        assertEquals(Player.STATE_BUFFERING, player().playbackState)
        settle(3_000)
        assertEquals("opened once", address("3.m3u8"), opened())
        assertTrue(player().playWhenReady)
    }

    /** A provider that takes the connection and sends nothing: the player's own time limits added up to minutes. */
    @Test
    fun aMinuteWithoutAPictureShowsTheError() {
        scenario.onActivity { it.reopenLive() }
        settle(50_000)
        assertFalse(shown("tryAgain"))
        settle(12_000)
        assertTrue("the error, though the opening has not failed", shown("tryAgain"))
        assertEquals("nothing stays open behind it", Player.STATE_IDLE, player().playbackState)
    }
}
