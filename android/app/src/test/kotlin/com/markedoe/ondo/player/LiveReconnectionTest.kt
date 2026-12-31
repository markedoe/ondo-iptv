package com.markedoe.ondo.player

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.core.view.children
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
 * A live channel its server closes: its connection is closed during a wait that grows, a line says so, then it opens
 * again; after five times, the error, whose Try Again opens it at once. Zapping never waits. The server answers nothing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = OndoApplication::class, qualifiers = "w960dp-h540dp-land-television-xhdpi")
class LiveReconnectionTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val compose = createEmptyComposeRule()

    private val app: OndoApplication = ApplicationProvider.getApplicationContext()
    private val server = SilentServer()
    private lateinit var scenario: ActivityScenario<PlayerActivity>

    private fun channel(number: Int) =
        PlayRequest(title = "World Report $number", urls = listOf("http://127.0.0.1:${server.port}/$number.ts"), isLive = true)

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
    fun aClosedChannelWaitsThenOpensAgain() {
        assertEquals(Player.STATE_BUFFERING, player().playbackState)
        scenario.onActivity { it.reopenLive() }
        settle()
        assertEquals("the connection is closed during the wait", Player.STATE_IDLE, player().playbackState)
        compose.onNodeWithTag("recoveryPill").assertTextContains("1/5", substring = true)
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
            it.reopenLive()
            it.switchTo(channel(2))
        }
        assertEquals("the new channel opens at once", Player.STATE_BUFFERING, player().playbackState)
        settle(3_000)
        assertFalse("no line about the channel left", shown("recoveryPill"))
        assertEquals("http://127.0.0.1:${server.port}/2.ts", player().currentMediaItem?.localConfiguration?.uri.toString())
    }
}
