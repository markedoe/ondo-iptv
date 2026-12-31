package com.markedoe.ondo.player

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.core.playback.AlternateSource
import com.markedoe.ondo.ui.theme.OndoTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * On a TV, the question about another source and the notice of a change are for the remote: Switch has the focus, the
 * arrows reach Keep trying, the notice names both versions and its Back to the previous version takes OK once the
 * remote is on it; the error screen lists the other sources under Try Again. Recovery's line takes no focus.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
class SourceSwitchViewsTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val hd = PlaySource("hd", "HD · French", listOf("http://example.com/hd.mkv"), AlternateSource.Kind.QUALITY)
    private val english = PlaySource("en", "HD · English", listOf("http://example.com/en.mkv"), AlternateSource.Kind.LANGUAGE)
    private val started = PlaySource("fhd", "Full HD · French", listOf("http://example.com/fhd.mkv"))

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) {
        var inputModes: InputModeManager? = null
        compose.setContent {
            inputModes = LocalInputModeManager.current
            OndoTheme { content() }
        }
        compose.runOnIdle { inputModes?.requestInputMode(InputMode.Keyboard) }
        compose.waitForIdle()
    }

    private fun press(key: Key) {
        compose.onRoot().performKeyInput { pressKey(key) }
        compose.waitForIdle()
    }

    @Test
    fun theQuestionNamesTheSourceAndTheRemoteAnswersIt() {
        var switched = 0
        var kept = 0
        show { SwitchPromptCard(hd, television = true, onSwitch = { switched++ }, onKeepTrying = { kept++ }) }
        compose.onNodeWithTag("switchPromptText").assertTextContains("HD · French", substring = true)
        // OK pressed on a picture that froze, as the question appears, must not change the source: it keeps trying.
        compose.onNodeWithTag("switchKeepTrying").assertIsFocused()
        press(Key.DirectionCenter)
        assertEquals(1, kept)
        assertEquals("no switch by an OK meant for the player", 0, switched)
        press(Key.DirectionLeft)
        compose.onNodeWithTag("switchAccept").assertIsFocused()
        press(Key.DirectionCenter)
        assertEquals(1, switched)
    }

    /** Before the fix Switch was solid white with the focus on Keep trying: it looked like the one OK would press. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun onlyTheFocusedButtonIsWhite() {
        show { SwitchPromptCard(hd, television = true, onSwitch = {}, onKeepTrying = {}) }
        compose.onNodeWithTag("switchKeepTrying").assertIsFocused()
        assertWhite("switchKeepTrying", other = "switchAccept")
        press(Key.DirectionLeft)
        compose.onNodeWithTag("switchAccept").assertIsFocused()
        assertWhite("switchAccept", other = "switchKeepTrying")
    }

    private fun assertWhite(focused: String, other: String) {
        val seen = brightness(focused) to brightness(other)
        assertTrue("$focused is white and $other is not: $seen", seen.first > 0.9f && seen.second < 0.6f)
    }

    /** One answer under the other on a TV too, in a card too narrow for both: the remote still reaches each. */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theRemoteReachesBothAnswersOneUnderTheOther() {
        var switched = 0
        var kept = 0
        show {
            Box(Modifier.fillMaxSize()) {
                SwitchPromptCard(hd, television = true, onSwitch = { switched++ }, onKeepTrying = { kept++ }, modifier = Modifier.width(220.dp))
            }
        }
        fun bounds(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInWindow
        assertStacked(Triple(bounds("switchPrompt"), bounds("switchAccept"), bounds("switchKeepTrying")))
        compose.onNodeWithTag("switchKeepTrying").assertIsFocused()
        press(Key.DirectionUp)
        compose.onNodeWithTag("switchAccept").assertIsFocused()
        press(Key.DirectionCenter)
        assertEquals(1, switched)
        press(Key.DirectionDown)
        compose.onNodeWithTag("switchKeepTrying").assertIsFocused()
        press(Key.DirectionCenter)
        assertEquals(1, kept)
    }

    /** How bright the button [tag] is beside its text, 0 to 1, drawn as the screen is. */
    private fun brightness(tag: String): Float {
        val bounds = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInWindow
        return compose.runOnIdle {
            val screen = compose.activity.window.decorView
            val picture = Bitmap.createBitmap(screen.width, screen.height, Bitmap.Config.ARGB_8888)
            screen.draw(Canvas(picture))
            val density = compose.activity.resources.displayMetrics.density
            Color.luminance(picture.getPixel((bounds.left + 10 * density).toInt(), bounds.center.y.toInt()))
        }
    }

    /** A slow source answers: the question does not say it is not responding. */
    @Test
    fun aSlowSourceIsSaidToBeSlow() {
        show { SwitchPromptCard(hd, television = true, onSwitch = {}, onKeepTrying = {}, slow = true) }
        compose.onNodeWithTag("switchPromptText").assertTextContains("This source is too slow. Switch to HD · French?")
    }

    private fun answersAt(fontScale: Float): Triple<Rect, Rect, Rect> {
        show {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale)) {
                Box(Modifier.fillMaxSize().padding(24.dp)) { SwitchPromptCard(hd, television = false, onSwitch = {}, onKeepTrying = {}) }
            }
        }
        fun bounds(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInWindow
        return Triple(bounds("switchPrompt"), bounds("switchAccept"), bounds("switchKeepTrying"))
    }

    /** The answers one under the other, both whole in the card: side by side, the second one's text was cut in slices. */
    private fun assertStacked(answers: Triple<Rect, Rect, Rect>) {
        val (card, first, second) = answers
        assertTrue("stacked: $answers", second.top >= first.bottom)
        for (button in listOf(first, second)) assertTrue("within the card: $answers", button.left >= card.left && button.right <= card.right)
    }

    @Test
    @Config(qualifiers = "en-rUS-w360dp-h640dp-xxhdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun onAPhoneTheAnswersAreSideBySideWhereTheyFit() {
        val (_, first, second) = answersAt(1f)
        assertEquals(first.top, second.top, 1f)
        assertTrue(second.left > first.right)
    }

    @Test
    @Config(qualifiers = "en-rUS-w360dp-h640dp-xxhdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun onAPhoneALargeTextStacksTheAnswers() = assertStacked(answersAt(2f))

    @Test
    @Config(qualifiers = "fr-rFR-w320dp-h640dp-xxhdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun onASmallPhoneFrenchStacksTheAnswers() = assertStacked(answersAt(1.3f))

    @Test
    @Config(qualifiers = "es-rES-w320dp-h640dp-xxhdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun onASmallPhoneSpanishStacksTheAnswers() = assertStacked(answersAt(1.3f))

    @Test
    @Config(qualifiers = "pt-rBR-w320dp-h640dp-xxhdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun onASmallPhonePortugueseStacksTheAnswers() = assertStacked(answersAt(1.3f))

    @Test
    fun anotherLanguageIsSaidInTheQuestion() {
        show { SwitchPromptCard(english, television = true, onSwitch = {}, onKeepTrying = {}) }
        compose.onNodeWithTag("switchPromptText").assertTextContains("HD · English (another language)", substring = true)
    }

    @Test
    fun theNoticeNamesBothVersionsAndTheRemoteReachesBack() {
        var back = 0
        var focused by mutableStateOf(false)
        val change = SourceSwitch(0, "Full HD · French", "HD · French", SourceSwitch.Reason.NOT_RESPONDING)
        show { SwitchNoticeCard(change, television = true, focused = focused, onBack = { back++ }) }
        compose.onNodeWithTag("switchNoticeText").assertTextContains("Full HD · French", substring = true).assertTextContains("HD · French", substring = true)
        // A second OK after "Switch" must not undo it: the button has no focus until the remote goes up to it.
        compose.onNodeWithTag("switchBack").assertIsNotFocused()
        press(Key.DirectionCenter)
        assertEquals(0, back)
        compose.runOnIdle { focused = true }
        compose.waitForIdle()
        compose.onNodeWithTag("switchBack").assertIsFocused()
        press(Key.DirectionCenter)
        assertEquals(1, back)
    }

    @Test
    fun theErrorScreenListsTheOtherSourcesUnderTryAgain() {
        val chosen = mutableListOf<PlaySource>()
        var back = 0
        show {
            // As on the error screen: Try Again has the focus, the sources come under it.
            val tryAgain = remember { FocusRequester() }
            LaunchedEffect(Unit) { tryAgain.requestFocus() }
            Column {
                Button(onClick = {}, modifier = Modifier.focusRequester(tryAgain).testTag("tryAgain")) { Text("Try Again") }
                SourceChoices(listOf(hd, english, started), previous = started, onChoose = { chosen += it }, onBack = { back++ })
            }
        }
        compose.onNodeWithTag("errorBack").assertTextContains("Back to the previous version")
        compose.onNodeWithTag("errorSwitch-0").assertTextContains("Switch to HD · French")
        compose.onNodeWithTag("errorSwitch-1").assertTextContains("Switch to HD · English (another language)")
        compose.onNodeWithTag("errorSwitch-2").assertDoesNotExist()
        compose.onNodeWithTag("tryAgain").assertIsFocused()
        press(Key.DirectionDown)
        compose.onNodeWithTag("errorBack").assertIsFocused()
        press(Key.DirectionDown)
        compose.onNodeWithTag("errorSwitch-0").assertIsFocused()
        press(Key.DirectionCenter)
        assertEquals(listOf(hd), chosen)
        assertEquals(0, back)
    }

    @Test
    fun recoverysLineSaysWhatHappensAndTakesNoFocus() {
        var notice by mutableStateOf<RecoveryNotice?>(null)
        show {
            // As in the player: a control has the remote's focus when the line shows, and under it.
            val control = remember { FocusRequester() }
            LaunchedEffect(Unit) { control.requestFocus() }
            Column {
                notice?.let { RecoveryPill(it) }
                Button(onClick = {}, modifier = Modifier.focusRequester(control).testTag("control")) { Text("Pause") }
            }
        }
        compose.onNodeWithTag("control").assertIsFocused()
        compose.runOnIdle { notice = RecoveryNotice.Reconnecting(2, 4) }
        // Not merely unfocused: it has no focus to give or take (no Focused property at all), and the control keeps its own.
        compose.onNodeWithTag("recoveryPill").assertTextContains("Reconnecting… 2/4").assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Focused))
        compose.onNodeWithTag("control").assertIsFocused()
        // The remote does not reach it either: Up from the control under it goes nowhere.
        press(Key.DirectionUp)
        compose.onNodeWithTag("control").assertIsFocused()
        compose.runOnIdle { notice = RecoveryNotice.WaitingForNetwork }
        compose.onNodeWithTag("recoveryPill").assertTextContains("Waiting for the network…")
        compose.runOnIdle { notice = RecoveryNotice.Busy(12) }
        compose.onNodeWithTag("recoveryPill").assertTextContains("The provider is busy. Trying again in 12 s")
        compose.runOnIdle { notice = RecoveryNotice.SlowSource }
        compose.onNodeWithTag("recoveryPill").assertTextContains("Slow source: waiting for the video…")
        compose.onNodeWithTag("control").assertIsFocused()
    }
}
