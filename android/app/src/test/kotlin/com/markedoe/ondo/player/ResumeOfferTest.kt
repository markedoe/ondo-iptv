package com.markedoe.ondo.player

import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.core.view.children
import androidx.lifecycle.Lifecycle
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.OndoApplication
import com.markedoe.ondo.core.library.SharedResume
import com.markedoe.ondo.core.playback.AlternateSource
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A version whose length was not known starts at its beginning; once the player has read its length, the place another
 * version of the same length was left at is offered (docs/VERSIONS.md). Before, nothing told of it. The film never moves
 * without the viewer's yes.
 */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = OndoApplication::class, qualifiers = "w960dp-h540dp-land-television-xhdpi")
class ResumeOfferTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val compose = createEmptyComposeRule()

    private val app: OndoApplication = ApplicationProvider.getApplicationContext()
    private val server = SilentServer()
    private var films: FilmServer? = null
    private lateinit var scenario: ActivityScenario<PlayerActivity>

    @After
    fun close() {
        scenario.close()
        server.close()
        films?.close()
    }

    /** Another version left an hour in, of 100 minutes. */
    private val hourElsewhere = SharedResume.Elsewhere(null, null, listOf(SharedResume.Watched(3_600.0, 6_000.0, 5, resumable = true)))

    private fun open(elsewhere: SharedResume.Elsewhere? = hourElsewhere) {
        val movie = PlayRequest(title = "Northern Lights", urls = listOf("http://127.0.0.1:${server.port}/1.mp4"), isLive = false, elsewhere = elsewhere)
        scenario = ActivityScenario.launch(PlayerActivity.intent(app, movie))
        compose.waitForIdle()
    }

    private fun settle(ms: Long = 100) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        compose.waitForIdle()
    }

    private fun lengthRead(seconds: Int, seekable: Boolean = true) {
        scenario.onActivity { it.offerResume(seconds * 1_000L, seekable) }
        settle()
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

    private fun press(keyCode: Int) {
        scenario.onActivity {
            it.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            it.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        }
        settle()
    }

    private fun shown(tag: String = "resumeOffer"): Boolean = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun theRemoteResumesWhereTheOtherVersionWasLeft() {
        open()
        press(KeyEvent.KEYCODE_INFO)
        assertTrue(shown("tvPlayerControls"))
        assertFalse("its length not read yet", shown())
        lengthRead(6_020)
        compose.onNodeWithTag("resumeOfferText").assertTextContains("59:50", substring = true)
        assertFalse("the controls closed for it", shown("tvPlayerControls"))
        assertEquals("nothing moved", 0L, player().currentPosition)
        compose.onNodeWithTag("resumeAccept").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNodeWithTag("resumeNotNow").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertFalse(shown())
        assertEquals(3_590_000L, player().currentPosition)
    }

    @Test
    fun backOrNoAnswerLeavesTheFilmWhereItIs() {
        open()
        lengthRead(6_020)
        assertTrue(shown())
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        settle()
        assertFalse("Back says Not now", shown())
        scenario.onActivity { assertFalse("and the player stays", it.isFinishing) }
        lengthRead(6_020)
        assertFalse("offered once", shown())
        assertEquals(0L, player().currentPosition)
        close()

        open()
        lengthRead(6_020)
        settle(19_000)
        assertTrue(shown())
        settle(2_000)
        assertFalse("it goes by itself", shown())
        assertEquals(0L, player().currentPosition)
    }

    /** Another cut, or nothing watched elsewhere: nothing is said. */
    @Test
    fun anotherLengthOffersNothing() {
        open()
        lengthRead(5_760)
        assertFalse(shown())
        close()
        open(elsewhere = null)
        lengthRead(6_000)
        assertFalse(shown())
    }

    /** A file without an index: a seek in it goes back to the beginning, so the place is not offered. */
    @Test
    fun aFilmThatCannotBeMovedOffersNothing() {
        open()
        lengthRead(6_020, seekable = false)
        assertFalse(shown())
    }

    /** Its 20 seconds are those it is on screen: the app behind, it waits for the viewer. */
    @Test
    fun itWaitsWhileItIsOutOfSight() {
        open()
        lengthRead(6_020)
        settle(5_000)
        scenario.moveToState(Lifecycle.State.STARTED)
        settle(60_000)
        scenario.moveToState(Lifecycle.State.RESUMED)
        settle(5_000)
        assertTrue("still offered", shown())
        settle(12_000)
        assertFalse(shown())
    }

    /** Put off while the film plays on past it, it would be a step back. */
    @Test
    fun itGoesOnceTheFilmIsPastIt() {
        open()
        lengthRead(6_020)
        scenario.onActivity { player().seekTo(3_000_000) }
        settle(1_000)
        assertTrue(shown())
        scenario.onActivity { player().seekTo(3_600_000) }
        settle(1_000)
        assertFalse(shown())
    }

    /** One question at a time: a source that stops comes first, and the offer waits for its answer. */
    @Test
    fun theQuestionAboutAnotherSourceTakesItsPlace() {
        open()
        lengthRead(6_020)
        val started = PlaySource("fhd", "Full HD", listOf("http://127.0.0.1:${server.port}/1.mp4"))
        val hd = PlaySource("hd", "HD", listOf("http://127.0.0.1:${server.port}/2.mp4"), AlternateSource.Kind.QUALITY)
        scenario.onActivity { it.askAboutAnotherSource(started, listOf(hd)) }
        settle()
        assertTrue(shown("switchPrompt"))
        assertFalse(shown())
        compose.onNodeWithTag("switchKeepTrying").assertIsFocused()
        settle(30_000)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertFalse(shown("switchPrompt"))
        assertTrue("offered once the question is answered", shown())
        compose.onNodeWithTag("resumeAccept").assertIsFocused()
    }

    /** The next title does not inherit it, nor does a player made again where the film was. */
    @Test
    fun itGoesWithTheFilm() {
        open()
        lengthRead(6_020)
        scenario.onActivity { it.switchTo(PlayRequest(title = "Copper Valley", urls = listOf("http://127.0.0.1:${server.port}/3.mp4"), isLive = false)) }
        settle()
        assertFalse(shown())
        lengthRead(6_020)
        assertFalse(shown())
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-xxhdpi")
    fun aTouchResumesOnAPhone() {
        open()
        lengthRead(6_020)
        compose.onNodeWithTag("resumeAccept").performClick()
        settle()
        assertFalse(shown())
        assertEquals(3_590_000L, player().currentPosition)
    }

    /** From the film's bytes: the player reads the length itself, and the offer shows. */
    @Test
    fun aRealFilmsLengthBringsTheOffer() {
        val film = FilmServer(requireNotNull(javaClass.getResourceAsStream("/media/film.mkv")).readBytes()).also { films = it }
        open(elsewhere = null)
        scenario.onActivity {
            it.renderersForTests = FilmFrameRateChainTest.Decoders()
            it.switchTo(
                PlayRequest(
                    title = "Northern Lights", urls = listOf(film.address), isLive = false,
                    elsewhere = SharedResume.Elsewhere(null, null, listOf(SharedResume.Watched(13.0, 20.0, 5, resumable = true))),
                ),
            )
        }
        val until = System.currentTimeMillis() + 15_000
        while (!shown()) {
            settle(2)
            check(System.currentTimeMillis() < until) { "never offered: state ${player().playbackState}, length ${player().duration}, error ${player().playerError}" }
            Thread.sleep(5)
        }
        compose.onNodeWithTag("resumeOfferText").assertTextContains("0:03", substring = true)
    }
}
