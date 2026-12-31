package com.markedoe.ondo.diagnostics

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.ui.components.LiveDiagnosticsSettings
import com.markedoe.ondo.ui.screens.SettingsActions
import com.markedoe.ondo.ui.screens.SettingsUiState
import com.markedoe.ondo.ui.theme.OndoTheme
import com.markedoe.ondo.ui.tv.TelevisionFrame
import com.markedoe.ondo.ui.tv.TvSettingsScreen
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.unit.dp
import com.markedoe.ondo.ui.tv.TvSettingsSection
import com.markedoe.ondo.ui.tv.TvTokens
import java.time.Duration
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Live diagnostics with the remote: the code field takes the focus when the switch is pressed, never as the remote
 * passes over the parts of Settings; an accepted code gives it to the switch, a refused one leaves it on the code. A
 * build without a relay has no Diagnostics part.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rUS-w960dp-h540dp-land-television-xhdpi")
class LiveDiagnosticsTvFocusTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun live(answer: ClaimAnswer, address: String = "https://relay.example.com") = LiveDiagnostics(
        address,
        { _, _ -> if (answer == ClaimAnswer.ACCEPTED) RelayClaim(answer, "ABCD2345", "token-example") else RelayClaim(answer) },
        { _, _, _, _ -> RelayAnswer.SENT },
        clock = { 0L },
        dispatcher = Dispatchers.Unconfined,
    )

    private fun settle(ms: Long = 300) {
        val deadline = System.currentTimeMillis() + ms
        do {
            Thread.sleep(20)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            compose.mainClock.advanceTimeBy(20)
            compose.waitForIdle()
        } while (System.currentTimeMillis() < deadline)
    }

    private fun focusedTag(): String =
        compose.onAllNodes(isFocused()).fetchSemanticsNodes().lastOrNull()?.config?.getOrNull(SemanticsProperties.TestTag).orEmpty()

    private fun exists(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    private fun press(key: Key) {
        compose.onAllNodes(isFocused()).onLast().performKeyInput { pressKey(key) }
        settle()
    }

    private fun waitForFocus(tag: String) {
        val deadline = System.currentTimeMillis() + 5_000
        while (focusedTag() != tag) {
            check(System.currentTimeMillis() < deadline) { "never on $tag; the focus is on '${focusedTag()}'" }
            settle(60)
        }
    }

    private fun show(content: @Composable () -> Unit) {
        var inputModes: InputModeManager? = null
        compose.setContent {
            inputModes = LocalInputModeManager.current
            OndoTheme { TelevisionFrame { content() } }
        }
        compose.waitForIdle()
        compose.runOnIdle { inputModes?.requestInputMode(InputMode.Keyboard) }
        compose.mainClock.autoAdvance = false
        settle(500)
    }

    /** The switch pressed, then a code typed on the TV's keyboard and sent with its action key. */
    private fun typeACode(live: LiveDiagnostics) {
        show { Column(Modifier.verticalScroll(rememberScrollState())) { LiveDiagnosticsSettings(live) } }
        compose.onNodeWithTag("liveDiagSwitch").requestFocus()
        settle()
        press(Key.DirectionCenter)
        waitForFocus("liveDiagCodeField")
        press(Key.DirectionCenter)
        compose.onAllNodes(isFocused()).onLast().performTextInput("123456")
        settle(100)
        compose.onAllNodes(isFocused()).onLast().performImeAction()
        settle()
    }

    @Test
    fun anAcceptedCodeGivesTheFocusToTheSwitch() {
        typeACode(live(ClaimAnswer.ACCEPTED))
        assertTrue(exists("liveDiagCode"))
        assertFalse(exists("liveDiagCodeField"))
        waitForFocus("liveDiagSwitch")
    }

    @Test
    fun aRefusedCodeLeavesTheFocusOnTheCode() {
        typeACode(live(ClaimAnswer.REFUSED))
        assertTrue(exists("liveDiagStatus"))
        waitForFocus("liveDiagCodeField")
    }

    @Test
    fun passingOverDiagnosticsWithACodeAskedKeepsTheFocusOnTheParts() {
        val live = live(ClaimAnswer.ACCEPTED)
        show { TvSettingsScreen(SettingsUiState(), SettingsActions(liveDiagnostics = live)) }
        compose.onNodeWithTag("settingsDiagnostics").requestFocus()
        settle()
        press(Key.DirectionRight)
        waitForFocus("liveDiagSwitch")
        press(Key.DirectionCenter)
        waitForFocus("liveDiagCodeField")
        // Back to the parts, up, then down over Diagnostics: its code is still asked, and does not take the focus.
        press(Key.DirectionLeft)
        waitForFocus("settingsDiagnostics")
        press(Key.DirectionUp)
        waitForFocus("settingsTips")
        press(Key.DirectionDown)
        settle(500)
        assertTrue("the code is still asked", exists("liveDiagCodeField"))
        assertEquals("settingsDiagnostics", focusedTag())
        press(Key.DirectionDown)
        assertEquals("settingsAbout", focusedTag())
    }

    /** With Diagnostics, the most parts there are: About, the last one, is whole on screen, clear of the 5 % a TV may crop. */
    @Test
    fun everyPartIsWholeOnScreen() {
        show { TvSettingsScreen(SettingsUiState(), SettingsActions(liveDiagnostics = live(ClaimAnswer.ACCEPTED))) }
        var above = 0.dp
        for (part in TvSettingsSection.entries) {
            compose.onNodeWithTag(part.tag).requestFocus()
            settle(100)
            val whole = compose.onNodeWithTag(part.tag).getUnclippedBoundsInRoot()
            assertTrue("${part.tag} from ${whole.top}, under the one above ending at $above", whole.top >= above)
            assertTrue("${part.tag} ends at ${whole.bottom}", whole.bottom <= 540.dp - TvTokens.EdgeTop)
            above = whole.bottom
        }
    }

    @Test
    fun aBuildWithoutARelayHasNoDiagnosticsPart() {
        show { TvSettingsScreen(SettingsUiState(), SettingsActions(liveDiagnostics = live(ClaimAnswer.ACCEPTED, address = ""))) }
        assertTrue(exists("settingsAbout"))
        assertFalse(exists("settingsDiagnostics"))
    }
}
