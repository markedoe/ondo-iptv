package com.markedoe.ondo.player

import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.OndoApplication
import com.markedoe.ondo.core.playback.AlternateSource
import com.markedoe.ondo.core.playback.RecoveryFault
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * On a phone the question about another source shows over the controls without closing them: the viewer may be in the
 * middle of a scrub. (A TV closes them for it: [TvPlayerRemoteTest].) The movie's server answers nothing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = OndoApplication::class, qualifiers = "w411dp-h891dp-xxhdpi")
class PhoneSourceQuestionTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val compose = createEmptyComposeRule()

    private val app: OndoApplication = ApplicationProvider.getApplicationContext()
    private val server = SilentServer()
    private lateinit var scenario: ActivityScenario<PlayerActivity>

    @Before
    fun open() {
        val movie = PlayRequest(title = "Northern Lights", urls = listOf("http://127.0.0.1:${server.port}/1.mp4"), isLive = false)
        scenario = ActivityScenario.launch(PlayerActivity.intent(app, movie))
        compose.waitForIdle()
    }

    @After
    fun close() {
        scenario.close()
        server.close()
    }

    private fun shown(tag: String): Boolean = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    /** A tap on the picture; the double tap's delay passes. */
    private fun tap() {
        compose.onNodeWithTag("phonePlayer").performTouchInput { click(center) }
        compose.mainClock.advanceTimeBy(600)
        compose.waitForIdle()
    }

    private fun ask() {
        val started = PlaySource("fhd", "Full HD · French", listOf("http://127.0.0.1:${server.port}/1.mp4"))
        val hd = PlaySource("hd", "HD · French", listOf("http://127.0.0.1:${server.port}/2.mp4"), AlternateSource.Kind.QUALITY)
        scenario.onActivity { it.askAboutAnotherSource(started, listOf(hd)) }
        compose.waitForIdle()
    }

    private fun bounds(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInWindow

    /** Before the fix the card covered the time bar and its buttons. */
    @Test
    fun theQuestionShowsOverTheControlsWhichStayInReach() {
        ask()
        assertTrue("the question shows", shown("switchPrompt"))
        val alone = bounds("switchPrompt")
        tap()
        assertTrue("the controls show", shown("playerMore"))
        assertTrue("and the question stays", shown("switchPrompt"))
        assertTrue("above the time and its buttons", bounds("switchPrompt").bottom <= bounds("phoneSeekBar").top)
        assertTrue("where it was without them", bounds("switchPrompt").bottom < alone.bottom)
        compose.onNodeWithTag("switchKeepTrying").performClick()
        compose.waitForIdle()
        assertFalse(shown("switchPrompt"))
        assertTrue("answered, the controls are still there", shown("playerMore"))
    }

    /** Before the fix the question showed on a locked screen, and a touch in a pocket could change the source. */
    @Test
    fun aLockedScreenShowsNoQuestionUntilItIsUnlocked() {
        tap()
        compose.onNodeWithTag("playerLock").performClick()
        compose.waitForIdle()
        ask()
        assertFalse("nothing to touch while locked", shown("switchPrompt"))
        tap()
        assertFalse(shown("switchPrompt"))
        compose.onNodeWithTag("playerUnlock").performClick()
        compose.waitForIdle()
        assertTrue("it shows once unlocked", shown("switchPrompt"))
    }

    /** Before the fix recovery's line covered the film's title while the controls showed. */
    @Test
    fun recoverysLineShowsBelowTheTitle() {
        scenario.onActivity { requireNotNull(it.recoveryForTests).error(RecoveryFault.CONNECTION) }
        compose.waitForIdle()
        val alone = bounds("recoveryPill")
        tap()
        assertTrue("the controls show", shown("playerMore"))
        assertTrue("below the title's line", bounds("recoveryPill").top >= bounds("playerMore").bottom)
        assertTrue(bounds("recoveryPill").top > alone.top)
    }
}
