package com.markedoe.ondo.player

import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.core.view.children
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.OndoApplication
import com.markedoe.ondo.core.playback.AlternateSource
import com.markedoe.ondo.core.playback.RecoveryFault
import java.net.ServerSocket
import java.net.Socket
import java.time.Duration
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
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
import org.robolectric.shadows.ShadowSystemClock

/**
 * The player's controls on a TV, with the remote only (TV-DP): OK, the arrows and Back move through large buttons
 * drawn for the remote, the Subtitles and Audio panels open from them and close with Back, and the controls go away
 * by themselves while the video plays. The movie's server answers nothing: the player waits, without an error.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = OndoApplication::class, qualifiers = "w960dp-h540dp-land-television-xhdpi")
class TvPlayerRemoteTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val compose = createEmptyComposeRule()

    private lateinit var scenario: ActivityScenario<PlayerActivity>
    private val app: OndoApplication = ApplicationProvider.getApplicationContext()
    private val server = SilentServer()

    @Before
    fun open() {
        val movie = PlayRequest(title = "Northern Lights", subtitle = "2025", urls = listOf("http://127.0.0.1:${server.port}/1.mp4"), isLive = false)
        scenario = ActivityScenario.launch(PlayerActivity.intent(app, movie))
        compose.waitForIdle()
    }

    @After
    fun close() {
        scenario.close()
        server.close()
    }

    /** The player's Media3 view, inside the Compose screen. */
    private fun playerView(activity: PlayerActivity): PlayerView =
        generateSequence(listOf<View>(activity.window.decorView)) { level ->
            level.flatMap { (it as? ViewGroup)?.children?.toList().orEmpty() }.takeIf { it.isNotEmpty() }
        }.flatten().filterIsInstance<PlayerView>().first()

    private fun player(): Player {
        var found: Player? = null
        scenario.onActivity { found = playerView(it).player }
        return requireNotNull(found)
    }

    /** A key of the remote, as the system hands it to the player: down, then up. */
    private fun press(keyCode: Int) {
        scenario.onActivity { activity ->
            activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        }
        settle()
    }

    /** The main thread's tasks and the frames of [ms] milliseconds. */
    private fun settle(ms: Long = 50) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        compose.waitForIdle()
    }

    private fun back() {
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        settle()
    }

    private fun controlsShown(): Boolean = compose.onAllNodes(androidx.compose.ui.test.hasTestTag("tvPlayerControls")).fetchSemanticsNodes().isNotEmpty()

    private fun showControls() {
        press(KeyEvent.KEYCODE_INFO)
        assertTrue("the controls show", controlsShown())
    }

    @Test
    fun theControlsOpenOnPlayPauseAndTheRemoteReachesSubtitlesAndAudio() {
        showControls()
        compose.onNodeWithTag("tvPlayPause").assertIsFocused()
        // The stream has not answered yet: the player cannot seek in it, so no skip buttons until it can.
        compose.onNodeWithTag("tvSkipForward").assertDoesNotExist()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNodeWithTag("tvSubtitles").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNodeWithTag("tvTrackPanel").assertExists()
        // No subtitles in this stream: Off, ticked, has the focus.
        compose.onNodeWithTag("trackOff").assertIsFocused()
        back()
        compose.onNodeWithTag("tvTrackPanel").assertDoesNotExist()
        compose.onNodeWithTag("tvSubtitles").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNodeWithTag("tvAudio").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNodeWithTag("tvTrackPanel").assertExists()
        // No track known yet: the line saying so keeps the remote in the panel.
        compose.onNodeWithTag("tracksHint").assertIsFocused()
    }

    @Test
    fun backClosesThePanelThenTheControlsThenThePlayer() {
        showControls()
        repeat(2) { press(KeyEvent.KEYCODE_DPAD_RIGHT) }
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNodeWithTag("tvTrackPanel").assertExists()
        back()
        compose.onNodeWithTag("tvTrackPanel").assertDoesNotExist()
        assertTrue("the controls stay", controlsShown())
        back()
        assertFalse("then the controls hide", controlsShown())
        scenario.onActivity { assertFalse("the player stays", it.isFinishing) }
        back()
        scenario.onActivity { assertTrue("then Back leaves", it.isFinishing) }
    }

    @Test
    fun theControlsGoAwayByThemselvesWhilePlayingAndStayWhilePaused() {
        showControls()
        settle(PlayerControls.TIMEOUT_MS - 1_000)
        assertTrue("still shown before the timeout", controlsShown())
        // A key starts the wait again.
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        settle(PlayerControls.TIMEOUT_MS - 1_000)
        assertTrue("a key keeps them", controlsShown())
        settle(1_500)
        assertFalse("they go away", controlsShown())
        // Paused (OK with the controls hidden), they stay.
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertFalse(player().playWhenReady)
        settle(PlayerControls.TIMEOUT_MS * 2)
        assertTrue("paused, they stay", controlsShown())
    }

    @Test
    fun okWithTheControlsHiddenPausesAndResumesAndShowsTheControls() {
        assertFalse("no controls at the start", controlsShown())
        assertTrue(player().playWhenReady)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertFalse("OK pauses", player().playWhenReady)
        assertTrue("and shows the controls", controlsShown())
        // The key's release does not press the button that just took the focus.
        compose.onNodeWithTag("tvPlayPause").assertIsFocused()
        back()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertTrue("OK again resumes", player().playWhenReady)
        // With the controls shown, OK presses the focused button: Play/Pause.
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertFalse(player().playWhenReady)
        assertEquals(Player.STATE_BUFFERING, player().playbackState)
    }

    private fun promptShown(): Boolean = compose.onAllNodes(androidx.compose.ui.test.hasTestTag("switchPrompt")).fetchSemanticsNodes().isNotEmpty()

    /** Recovery puts the source playing in question: the title's other sources are known, the viewer is asked. */
    private fun askAboutAnotherSource() {
        val started = PlaySource("fhd", "Full HD · French", listOf("http://127.0.0.1:${server.port}/1.mp4"))
        val hd = PlaySource("hd", "HD · French", listOf("http://127.0.0.1:${server.port}/2.mp4"), AlternateSource.Kind.QUALITY)
        scenario.onActivity { it.askAboutAnotherSource(started, listOf(hd)) }
        settle(100)
    }

    /**
     * Before the fix the question about another source waited, hidden, while the controls were shown, and for good
     * while a panel was open. Now it shows as soon as it is due: the controls and their panel close, Keep trying has
     * the remote, a key does not bring the controls back over it, and Back answers it (Keep trying).
     */
    @Test
    fun theQuestionAboutAnotherSourceShowsOverAnOpenPanelWithTheFocusOnKeepTrying() {
        showControls()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNodeWithTag("tvTrackPanel").assertExists()
        askAboutAnotherSource()
        assertTrue("the question shows", promptShown())
        compose.onNodeWithTag("switchKeepTrying").assertIsFocused()
        compose.onNodeWithTag("tvTrackPanel").assertDoesNotExist()
        assertFalse("the controls closed for it", controlsShown())
        press(KeyEvent.KEYCODE_INFO)
        assertFalse("no controls over the question", controlsShown())
        compose.onNodeWithTag("switchKeepTrying").assertIsFocused()
        back()
        assertFalse("Back keeps trying", promptShown())
        scenario.onActivity { assertFalse("and the player stays", it.isFinishing) }
        showControls()
    }

    /** The sleep timer's time is up with the question on screen: the film pauses, the question goes, the controls show. */
    @Test
    fun theSleepTimerClosesTheQuestionAndPauses() {
        askAboutAnotherSource()
        assertTrue(promptShown())
        scenario.onActivity { it.sleepTimeUp() }
        settle(100)
        assertFalse("nobody is there to answer", promptShown())
        assertFalse("paused", player().playWhenReady)
        assertTrue("the controls show", controlsShown())
        compose.onNodeWithTag("tvPlayPause").assertIsFocused()
    }

    /**
     * Before the fix a slow source of a title with no other version left only the spinner. It is asked about too, over
     * the controls, Keep trying focused; Back keeps trying, and Try Again opens the source again.
     */
    @Test
    fun aSlowSourceWithNoOtherVersionIsAskedAbout() {
        val started = PlaySource("fhd", "Full HD · French", listOf("http://127.0.0.1:${server.port}/1.mp4"))
        fun ask() {
            scenario.onActivity { it.askAboutAnotherSource(started, emptyList(), slow = true) }
            settle(100)
        }
        showControls()
        ask()
        assertTrue("the question shows", promptShown())
        assertFalse("the controls closed for it", controlsShown())
        compose.onNodeWithTag("switchPromptText").assertTextContains("This source is too slow", substring = true)
        compose.onNodeWithTag("switchKeepTrying").assertIsFocused()
        press(KeyEvent.KEYCODE_INFO)
        assertFalse("no controls over the question", controlsShown())
        back()
        assertFalse("Back keeps trying", promptShown())
        scenario.onActivity { assertFalse("and the player stays", it.isFinishing) }
        ask()
        answerWith("slowTryAgain")
        assertFalse("Try Again answers it", promptShown())
        scenario.onActivity { assertFalse(it.isFinishing) }
    }

    /** The answer beside Keep trying, given as a TV's viewer does: the buttons there take the remote's keys, not a touch. */
    private fun answerWith(tag: String) {
        compose.onNodeWithTag("switchKeepTrying").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        compose.onNodeWithTag(tag).assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        settle(100)
    }

    /** From the remote's key to the change of source, through the player: Left goes to Switch, Right back, OK switches. */
    @Test
    fun theRemoteSwitchesToTheOtherSource() {
        askAboutAnotherSource()
        compose.onNodeWithTag("switchKeepTrying").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        compose.onNodeWithTag("switchAccept").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        answerWith("switchAccept")
        assertFalse("the question is answered", promptShown())
        compose.onNodeWithTag("switchNoticeText").assertTextContains("HD · French", substring = true)
        scenario.onActivity { assertFalse(it.isFinishing) }
    }

    /** The controls alone (no panel), shown when the question is due: the question shows, Keep trying focused. */
    @Test
    fun theQuestionAboutAnotherSourceShowsOverTheControls() {
        showControls()
        askAboutAnotherSource()
        assertTrue("the question shows", promptShown())
        assertFalse(controlsShown())
        compose.onNodeWithTag("switchKeepTrying").assertIsFocused()
        // OK on it keeps trying: the source stays, the question goes.
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertFalse(promptShown())
        scenario.onActivity { assertFalse(it.isFinishing) }
    }

    /**
     * Before the fix Play/Pause paused the film under the question with nothing on screen to say so, and rewind and
     * forward drew the time bar under the card. They do nothing now; a film paused before can still be played.
     */
    @Test
    fun playPauseAndSeekKeysDoNotActUnderTheQuestion() {
        askAboutAnotherSource()
        val at = player().currentPosition
        for (key in listOf(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_REWIND)) {
            press(key)
            assertTrue("still plays after key $key", player().playWhenReady)
            assertEquals(at, player().currentPosition)
            assertTrue("the question stays", promptShown())
            assertFalse(controlsShown())
            compose.onNodeWithTag("switchKeepTrying").assertIsFocused()
        }
        scenario.onActivity { playerView(it).player?.pause() }
        press(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        assertTrue("never trapped in a pause", player().playWhenReady)
        back()
        assertFalse("Back still answers", promptShown())
        press(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        assertFalse("and the key pauses again", player().playWhenReady)
    }

    /** Before the fix the new player always played: a film paused, by the viewer or the sleep timer, started by itself. */
    @Test
    fun aPausedFilmStaysPausedOnANewPlayerAndTryAgainPlays() {
        scenario.onActivity { it.rebuildPlayer() }
        settle()
        assertTrue("playing, it plays on", player().playWhenReady)
        scenario.onActivity {
            it.sleepTimeUp()
            it.rebuildPlayer()
        }
        settle()
        assertFalse("paused, it stays paused", player().playWhenReady)
        scenario.onActivity { it.askAboutAnotherSource(PlaySource("fhd", "Full HD", listOf("http://127.0.0.1:${server.port}/1.mp4")), emptyList(), slow = true) }
        settle(100)
        answerWith("slowTryAgain")
        assertTrue("Try Again plays", player().playWhenReady)
    }

    /** Up next would have OK play the next episode while the question has the remote: it hides, and is back after it. */
    @Test
    fun upNextHidesWhileTheQuestionIsUp() {
        // No time passes on the main thread meanwhile: the player's own check of Up next does not run.
        fun offer() {
            scenario.onActivity { it.showUpNext(UpNext("Northern Lights", "S1 E2", 12)) }
            compose.waitForIdle()
        }
        offer()
        compose.onNodeWithTag("upNext").assertExists()
        askAboutAnotherSource()
        offer()
        assertTrue(promptShown())
        compose.onNodeWithTag("upNext").assertDoesNotExist()
        back()
        offer()
        compose.onNodeWithTag("upNext").assertExists()
    }

    /** The subtitles passed under Up next and mixed with its words: they rise above it, and come back down with it. */
    @Test
    fun theSubtitlesRiseAboveUpNext() {
        fun coveredFrom(): Float? {
            var from: Float? = null
            scenario.onActivity { from = requireNotNull(it.raisedSubtitles).coveredFrom }
            return from
        }
        scenario.onActivity { it.showUpNext(UpNext("Northern Lights", "S1 E2", 12)) }
        compose.waitForIdle()
        var height = 0
        scenario.onActivity { height = playerView(it).height }
        val words = compose.onNodeWithTag("upNext").fetchSemanticsNode().boundsInRoot.top / height
        val from = requireNotNull(coveredFrom()) { "the subtitles stay under Up next" }
        assertTrue("from $from, the panel's words from $words", from <= words && from > 0.3f)
        // The question takes its place: the subtitles are not held up by a panel that is gone.
        askAboutAnotherSource()
        compose.onNodeWithTag("upNext").assertDoesNotExist()
        val after = coveredFrom()
        // The title and the progress may still show, as they do when the player opens: lower than the panel.
        assertTrue("once it is gone: from $after", after == null || after > from)
    }

    /** The film dripped twice, as the player's own samples would say it: the viewer is to be asked. */
    private fun drip(driver: RecoveryDriver) {
        driver.opened(0)
        var position = 0L
        var bytes = 0L
        var samples = 0
        while (!driver.asksSlow) {
            check(samples < 1_000) { "never slow" }
            // 5 s of pictures, 4 s without.
            if (samples++ % 18 < 10) position += 500
            bytes += 1_000
            ShadowSystemClock.advanceBy(Duration.ofMillis(500))
            driver.sample(position, bytes, wantsToPlay = true)
            if (!driver.isPlaying) driver.opened(position)
        }
    }

    /** A move within what the player holds keeps what is known of a slow source; outside it, or back, it starts again. */
    @Test
    fun aMoveInTheFilmKeepsASlowSourceSlowOnlyWithinTheBuffer() {
        scenario.onActivity { activity ->
            activity.lookUpSources = { null }
            val driver = requireNotNull(activity.recoveryForTests)
            val player = requireNotNull(playerView(activity).player)
            player.seekTo(40_000)
            drip(driver)
            activity.bufferedToMs = 60_000
            player.seekTo(50_000)
            assertTrue("within the buffer", driver.asksSlow)
            player.seekTo(90_000)
            assertFalse("past the buffer", driver.asksSlow)
            drip(driver)
            activity.bufferedToMs = 120_000
            player.seekTo(80_000)
            assertFalse("back", driver.asksSlow)
        }
    }

    /**
     * Before the fix a slow lookup of the other sources showed its question whatever had happened meanwhile: the sleep
     * timer paused the film, and the question came up on a film nobody watched.
     */
    @Test
    fun aLookupThatEndsAfterTheSleepTimerAsksNothing() {
        val started = PlaySource("fhd", "Full HD · French", listOf("http://127.0.0.1:${server.port}/1.mp4"))
        val hd = PlaySource("hd", "HD · French", listOf("http://127.0.0.1:${server.port}/2.mp4"), AlternateSource.Kind.QUALITY)
        for (sleeps in listOf(false, true)) {
            val found = CompletableDeferred<Pair<PlaySource, List<PlaySource>>?>()
            scenario.onActivity {
                it.switchTo(PlayRequest(title = "Northern Lights", urls = started.urls, isLive = false))
                it.lookUpSources = { found.await() }
                requireNotNull(it.recoveryForTests).error(RecoveryFault.HTTP_REFUSED)
            }
            settle()
            assertFalse("still looked up", promptShown())
            if (sleeps) scenario.onActivity { it.sleepTimeUp() }
            found.complete(started to listOf(hd))
            settle()
            assertEquals("asked, unless the sleep timer fired", !sleeps, promptShown())
        }
    }
}

/** A server that takes connections and never answers: the player waits for the stream, without an error. */
class SilentServer : AutoCloseable {
    private val socket = ServerSocket(0)
    private val clients = mutableListOf<Socket>()
    val port: Int get() = socket.localPort

    init {
        thread(isDaemon = true) {
            while (!socket.isClosed) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                synchronized(clients) { clients += client }
            }
        }
    }

    override fun close() {
        socket.close()
        synchronized(clients) { clients.forEach { runCatching { it.close() } } }
    }
}
