package com.markedoe.ondo.player

import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.core.view.children
import androidx.lifecycle.Lifecycle
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.SubtitleView
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.markedoe.ondo.Fixtures
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.OndoApplication
import com.markedoe.ondo.core.model.Profile
import com.markedoe.ondo.data.AppSettings
import com.markedoe.ondo.data.AppStore
import com.markedoe.ondo.data.SubtitleSize
import com.markedoe.ondo.data.VideoScale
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
 * The remote in the player on a live channel: CH+ goes to the next channel, a typed number to that channel, "last
 * channel" back to the one before, a number that matches nothing says so. The streams point nowhere (a closed local
 * port): changing channel works whether a stream plays or failed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = OndoApplication::class, qualifiers = "w960dp-h540dp-land-television-xhdpi")
class PlayerRemoteTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val compose = createEmptyComposeRule()

    private lateinit var scenario: ActivityScenario<PlayerActivity>
    private lateinit var app: OndoApplication

    @Before
    fun prepare() {
        app = ApplicationProvider.getApplicationContext()
        val store = AppStore(app.filesDir.resolve("ondo"))
        val content = Fixtures.content.copy(
            channels = Fixtures.content.channels.map { it.copy(streamUrl = "http://127.0.0.1:9/${it.id}.m3u8") },
            movies = Fixtures.content.movies.map { it.copy(streamUrl = "http://127.0.0.1:9/${it.id}.mp4") },
            series = Fixtures.content.series.map { series -> series.copy(episodes = series.episodes.map { it.copy(streamUrl = "http://127.0.0.1:9/${it.id}.mp4") }) },
            fetchedAt = System.currentTimeMillis(),
        )
        store.savePlaylists(listOf(Fixtures.playlist))
        store.saveSettings(AppSettings(activePlaylistId = Fixtures.PLAYLIST_ID))
        store.saveContent(Fixtures.PLAYLIST_ID, content)
        val repository = app.repository
        repository.bootstrap()
        // The saved catalogue is read on a background thread, then handed to the main one.
        val deadline = System.currentTimeMillis() + 10_000
        while (repository.state.value.content.channels.isEmpty() && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun launch(request: PlayRequest?) {
        scenario = ActivityScenario.launch(PlayerActivity.intent(app, requireNotNull(request)))
        compose.waitForIdle()
    }

    private fun launchChannel() = launch(app.repository.playRequest(app.repository.state.value.content.channels.first { it.id == "c1" }))

    @After
    fun close() = scenario.close()

    /** The player's Media3 view, inside the Compose screen. */
    private fun playerView(activity: PlayerActivity): PlayerView =
        generateSequence(listOf<View>(activity.window.decorView)) { level ->
            level.flatMap { (it as? ViewGroup)?.children?.toList().orEmpty() }.takeIf { it.isNotEmpty() }
        }.flatten().filterIsInstance<PlayerView>().first()

    private fun press(keyCode: Int) {
        scenario.onActivity { activity ->
            activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        }
        compose.waitForIdle()
    }

    private fun banner(text: String) = compose.onNodeWithTag("channelBanner").assertTextContains(text, substring = true)

    @Test
    fun channelKeysNumbersAndLastChannel() {
        launchChannel()
        press(KeyEvent.KEYCODE_CHANNEL_UP)
        banner("2  World Report")
        // A typed number: its figures on screen, the channel once the remote stops typing.
        press(KeyEvent.KEYCODE_4)
        compose.onNodeWithTag("typedNumber").assertTextContains("4")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ChannelNumberEntry.WAIT_MS + 100))
        compose.waitForIdle()
        banner("4  Cycling TV")
        press(KeyEvent.KEYCODE_LAST_CHANNEL)
        banner("World Report")
        press(KeyEvent.KEYCODE_9)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ChannelNumberEntry.WAIT_MS + 100))
        compose.waitForIdle()
        banner("No channel 9")
    }

    /** Subtitle sync is kept for the film's stream: found again at its next play, not on another film, nor in an episode. */
    @Test
    fun theSubtitlesOffsetIsKeptForTheFilm() {
        val movies = app.repository.state.value.content.movies
        val film = requireNotNull(app.repository.playRequest(movies[0]))
        val other = requireNotNull(app.repository.playRequest(movies[1]))
        launch(film)
        scenario.onActivity { activity ->
            assertEquals(0, activity.subtitleOffsetMs)
            activity.moveSubtitles(700)
            // Another film starts before the offset is written: the first one still has it.
            activity.switchTo(other)
            assertEquals(0, activity.subtitleOffsetMs)
            activity.switchTo(film)
            assertEquals(700, activity.subtitleOffsetMs)
            // Opened again where it is (a decoder that no longer works): the same.
            activity.rebuildPlayer()
            assertEquals(700, activity.subtitleOffsetMs)
            activity.moveSubtitles(0)
            activity.switchTo(other)
            activity.switchTo(film)
            assertEquals(0, activity.subtitleOffsetMs)
        }
    }

    private fun switchProfile(id: String) {
        app.repository.switchProfile(id)
        compose.waitForIdle()
        assertEquals(id, app.repository.state.value.activeProfile.id)
    }

    private fun historyIn(profile: String): Set<String> {
        switchProfile(profile)
        return app.repository.state.value.library.history.mapTo(HashSet()) { it.itemId }
    }

    /** The channels zapped to while another profile is open stay with the profile the player was opened in. */
    @Test
    fun channelsZappedToStayWithTheProfileThePlayerWasOpenedIn() {
        val main = app.repository.state.value.activeProfile.id
        val sam = requireNotNull(app.repository.addProfile("Sam", 1, Profile.INITIAL, isKids = false, pin = null)).id
        launchChannel()
        switchProfile(sam)
        press(KeyEvent.KEYCODE_CHANNEL_UP)
        banner("2  World Report")
        assertEquals(emptySet<String>(), historyIn(sam))
        assertEquals(setOf("c1", "c2"), historyIn(main))
    }

    /**
     * Another profile starts a film while the player is open (picture in picture): the film is that profile's, what the
     * player still had to keep of the one it leaves goes to the first, and the channel before is no longer gone back to.
     */
    @Test
    fun aFilmAnotherProfileStartsInTheOpenPlayerIsItsOwn() {
        val main = app.repository.state.value.activeProfile.id
        val sam = requireNotNull(app.repository.addProfile("Sam", 1, Profile.INITIAL, isKids = false, pin = null)).id
        val movies = app.repository.state.value.content.movies
        launchChannel()
        press(KeyEvent.KEYCODE_CHANNEL_UP)
        val first = requireNotNull(app.repository.playRequest(movies[0]))
        scenario.onActivity {
            it.switchTo(first)
            it.moveSubtitles(700)
        }
        switchProfile(sam)
        val second = requireNotNull(app.repository.playRequest(movies[1]))
        scenario.onActivity { InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, PlayerActivity.intent(app, second)) }
        // The banner of the channel zapped to is gone by now.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
        compose.waitForIdle()
        press(KeyEvent.KEYCODE_LAST_CHANNEL)
        compose.onNodeWithTag("channelBanner").assertDoesNotExist()
        assertEquals(setOf(movies[1].id), historyIn(sam))
        assertEquals(0, app.repository.state.value.library.subtitleOffsets.size)
        assertEquals(setOf("c1", "c2", movies[0].id), historyIn(main))
        assertEquals(listOf(700), app.repository.state.value.library.subtitleOffsets.map { it.ms })
    }

    /** Holding CH+ changes channel once: each change builds a new player. */
    @Test
    fun aHeldChannelKeyChangesChannelOnce() {
        launchChannel()
        scenario.onActivity { activity ->
            val down = KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CHANNEL_UP, 0)
            activity.dispatchKeyEvent(down)
            (1..5).forEach { activity.dispatchKeyEvent(KeyEvent.changeTimeRepeat(down, it * 50L, it)) }
            activity.dispatchKeyEvent(KeyEvent(0L, 300L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_CHANNEL_UP, 0))
        }
        compose.waitForIdle()
        banner("2  World Report")
    }

    /** Recreated (the app stopped in the background, a setting changed): the channel zapped to stays. */
    @Test
    fun theChannelZappedToSurvivesARecreation() {
        launchChannel()
        press(KeyEvent.KEYCODE_CHANNEL_UP)
        banner("2  World Report")
        scenario.recreate()
        compose.waitForIdle()
        press(KeyEvent.KEYCODE_CHANNEL_UP)
        banner("3  Stadium One")
    }

    /** On a TV, leaving the player pauses the video and closes its system media controls (TV-NP); back, they return. */
    @Test
    fun leavingThePlayerOnATvClosesItsMediaControls() {
        launch(app.repository.playRequest(app.repository.state.value.content.movies.first()))
        scenario.onActivity { assertTrue(it.hasMediaSession) }
        scenario.moveToState(Lifecycle.State.CREATED)
        scenario.onActivity { assertFalse(it.hasMediaSession) }
        scenario.moveToState(Lifecycle.State.RESUMED)
        scenario.onActivity { assertTrue(it.hasMediaSession) }
    }

    /**
     * Covered only (onPause: the TV's picture or sound panel, the input picker, the assistant), the video plays on: the
     * viewer adjusts the very picture it shows, and a live channel keeps up with live. Out of sight (onStop), it pauses.
     */
    @Test
    fun onlyLeavingThePlayerPausesItNotAPanelOverIt() {
        launch(app.repository.playRequest(app.repository.state.value.content.movies.first()))
        scenario.onActivity { assertTrue("playing", playerView(it).player!!.playWhenReady) }
        scenario.moveToState(Lifecycle.State.STARTED)
        scenario.onActivity { assertTrue("still playing under a panel", playerView(it).player!!.playWhenReady) }
        scenario.moveToState(Lifecycle.State.RESUMED)
        scenario.onActivity { assertTrue("playing once it closes", playerView(it).player!!.playWhenReady) }
        scenario.moveToState(Lifecycle.State.CREATED)
        scenario.onActivity { assertFalse("paused out of sight", playerView(it).player!!.playWhenReady) }
    }

    /**
     * On a TV, More is one of the player's own buttons, drawn for the remote (Media3's controls are not used): the remote
     * moves to it from Play/Pause, OK opens its panel (TV-DP). No Close button for the focus to wander to: Back closes.
     */
    @Test
    fun onATvMoreIsAmongThePlayersButtons() {
        launch(app.repository.playRequest(app.repository.state.value.content.movies.first()))
        scenario.onActivity { assertFalse("Media3's controls are not used", playerView(it).useController) }
        press(KeyEvent.KEYCODE_INFO)
        compose.onNodeWithTag("tvPlayPause").assertIsFocused()
        // Play/Pause, 10 s forward, Subtitles, Audio, Speed, More.
        repeat(5) { press(KeyEvent.KEYCODE_DPAD_RIGHT) }
        compose.onNodeWithTag("tvMore").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNodeWithTag("tvAspect").assertIsFocused()
        // Aspect ratio, Subtitle size, Sleep timer, then Stream statistics.
        repeat(3) { press(KeyEvent.KEYCODE_DPAD_DOWN) }
        compose.onNodeWithTag("statisticsToggle").assertIsFocused()
        compose.onNodeWithTag("playerMore").assertDoesNotExist()
        compose.onNodeWithContentDescription("Close").assertDoesNotExist()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNodeWithTag("streamStatistics").assertExists()
    }

    /**
     * An episode: Down while it plays opens the controls on its Episodes row, the remote on the episode playing; Right
     * and OK play the next one. The episodes' server answers nothing: the player waits, without an error.
     */
    @Test
    fun onAnEpisodeDownShowsTheEpisodesAndOkPlaysTheNextOne() {
        SilentServer().use { server ->
            val repository = app.repository
            val series = repository.state.value.content.series.first { it.id == Fixtures.harborLights.id }
            val playing = series.episodes.first { it.season == 1 && it.number == 2 }
            val next = series.episodes.first { it.season == 1 && it.number == 3 }
            launch(repository.playRequest(series, playing.copy(streamUrl = "http://127.0.0.1:${server.port}/${playing.id}.mp4")))
            press(KeyEvent.KEYCODE_DPAD_DOWN)
            compose.onNodeWithTag("tvPlayerControls").assertExists()
            compose.onNodeWithTag("tvEpisodeRow").assertExists()
            compose.onNodeWithTag("episode-${playing.id}").assertIsFocused()
            press(KeyEvent.KEYCODE_DPAD_RIGHT)
            compose.onNodeWithTag("episode-${next.id}").assertIsFocused()
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            val key = com.markedoe.ondo.data.WatchEntry(Fixtures.PLAYLIST_ID, com.markedoe.ondo.data.ItemKind.SERIES, series.id, next.id, title = "", lastWatchedAt = 0).key
            assertTrue("the next episode plays", repository.state.value.library.progress(key) != null)
            compose.onNodeWithTag("tvEpisodeRow").assertDoesNotExist()
        }
    }

    /** A live channel keeps Down for the channel before, controls shown or not: no Episodes row. */
    @Test
    fun onAChannelDownHasNoEpisodes() {
        launchChannel()
        press(KeyEvent.KEYCODE_INFO)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithTag("tvEpisodeRow").assertDoesNotExist()
        compose.onNodeWithTag("tvEpisodes").assertDoesNotExist()
    }

    @Test
    fun onAMovieAnArrowShowsTheControlsAndBackHidesThemBeforeLeaving() {
        launch(app.repository.playRequest(app.repository.state.value.content.movies.first()))
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithTag("tvPlayerControls").assertExists()
        // The system's back (a remote's Back from Android 13): the controls first, then the player.
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        compose.onNodeWithTag("tvPlayerControls").assertDoesNotExist()
        scenario.onActivity {
            assertFalse("the player stays", it.isFinishing)
            it.onBackPressedDispatcher.onBackPressed()
            assertTrue("then Back leaves", it.isFinishing)
        }
    }

    private fun openMoreRow(row: Int) {
        press(KeyEvent.KEYCODE_INFO)
        repeat(5) { press(KeyEvent.KEYCODE_DPAD_RIGHT) }
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        repeat(row) { press(KeyEvent.KEYCODE_DPAD_DOWN) }
        press(KeyEvent.KEYCODE_DPAD_CENTER)
    }

    /** The aspect ratio chosen fills the screen at once, and the next film opens with it. */
    @Test
    fun theAspectRatioChosenStaysForTheNextFilm() {
        launch(app.repository.playRequest(app.repository.state.value.content.movies.first()))
        scenario.onActivity { assertEquals(AspectRatioFrameLayout.RESIZE_MODE_FIT, playerView(it).resizeMode) }
        openMoreRow(0)
        // Fit, Fill (crop), Stretch.
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        scenario.onActivity { assertEquals(AspectRatioFrameLayout.RESIZE_MODE_ZOOM, playerView(it).resizeMode) }
        assertEquals(VideoScale.FILL, app.repository.state.value.settings.videoScale)
        scenario.close()
        launch(app.repository.playRequest(app.repository.state.value.content.movies.last()))
        scenario.onActivity { assertEquals(AspectRatioFrameLayout.RESIZE_MODE_ZOOM, playerView(it).resizeMode) }
        openMoreRow(0)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        scenario.onActivity { assertEquals(AspectRatioFrameLayout.RESIZE_MODE_FILL, playerView(it).resizeMode) }
        assertEquals(VideoScale.STRETCH, app.repository.state.value.settings.videoScale)
    }

    /** The subtitle size chosen applies at once, and the next film opens with it. */
    @Test
    fun theSubtitleSizeChosenStaysForTheNextFilm() {
        launch(app.repository.playRequest(app.repository.state.value.content.movies.first()))
        scenario.onActivity { assertEquals(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION, it.subtitleFraction, 0.0001f) }
        openMoreRow(1)
        // Small, Normal (the one in use), Large, Extra large.
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(SubtitleSize.LARGE, app.repository.state.value.settings.subtitleSize)
        scenario.onActivity { assertEquals(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * 1.3f, it.subtitleFraction, 0.0001f) }
        scenario.close()
        launch(app.repository.playRequest(app.repository.state.value.content.movies.last()))
        scenario.onActivity { assertEquals(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * 1.3f, it.subtitleFraction, 0.0001f) }
    }

    /** The sleep timer pauses the film when its time is up. */
    @Test
    fun theSleepTimerPausesTheFilm() {
        launch(app.repository.playRequest(app.repository.state.value.content.movies.first()))
        openMoreRow(2)
        // Off, then 15 min.
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        scenario.onActivity { assertTrue("playing until then", playerView(it).player!!.playWhenReady) }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(14))
        compose.waitForIdle()
        scenario.onActivity { assertTrue("still playing a minute before", playerView(it).player!!.playWhenReady) }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(1).plusSeconds(1))
        compose.waitForIdle()
        scenario.onActivity { assertFalse("paused", playerView(it).player!!.playWhenReady) }
    }
}
