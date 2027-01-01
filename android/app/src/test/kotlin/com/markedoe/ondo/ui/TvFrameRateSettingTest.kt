package com.markedoe.ondo.ui

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.runtime.Composable
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.ui.screens.SettingsActions
import com.markedoe.ondo.ui.screens.SettingsUiState
import com.markedoe.ondo.ui.theme.OndoTheme
import com.markedoe.ondo.ui.tv.TelevisionFrame
import com.markedoe.ondo.ui.tv.TvSettingsScreen
import com.markedoe.ondo.ui.tv.TvSettingsSection
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Settings, Player on a TV: the film's frame rate, reached and turned on with the remote, only where the app chooses the screen's mode. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rUS-w960dp-h540dp-land-television-xhdpi")
class TvFrameRateSettingTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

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

    private fun press(key: Key) {
        compose.onAllNodes(isFocused()).onLast().performKeyInput { pressKey(key) }
        settle()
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

    @Test
    fun itIsReachedAndTurnedOnWithTheRemote() {
        val asked = ArrayList<Boolean>()
        show { TvSettingsScreen(SettingsUiState(canMatchFrameRate = true), SettingsActions(onMatchFrameRate = asked::add)) }
        compose.onNodeWithTag(TvSettingsSection.PLAYER.tag).requestFocus()
        settle()
        press(Key.DirectionRight)
        assertEquals("liveBufferRow", focusedTag())
        press(Key.DirectionDown)
        assertEquals("vodBufferRow", focusedTag())
        press(Key.DirectionDown)
        assertEquals("matchFrameRateSwitch", focusedTag())
        press(Key.DirectionCenter)
        assertEquals("off at first", listOf(true), asked)
        press(Key.DirectionUp)
        assertEquals("vodBufferRow", focusedTag())
    }

    @Test
    fun itIsNotThereWhereAndroidHasItsOwn() {
        show { TvSettingsScreen(SettingsUiState(), SettingsActions()) }
        compose.onNodeWithTag(TvSettingsSection.PLAYER.tag).requestFocus()
        settle()
        assertTrue(compose.onAllNodesWithTag("vodBufferRow").fetchSemanticsNodes().isNotEmpty())
        assertTrue(compose.onAllNodesWithTag("matchFrameRateSwitch").fetchSemanticsNodes().isEmpty())
    }

    /** The profile's languages say that they choose the version played first, in a text the remote passes over. */
    @Test
    fun theLanguagesSayTheyChooseTheVersion() {
        show { TvSettingsScreen(SettingsUiState(), SettingsActions()) }
        compose.onNodeWithTag(TvSettingsSection.PLAYER.tag).requestFocus()
        settle()
        press(Key.DirectionRight)
        press(Key.DirectionDown)
        assertEquals("vodBufferRow", focusedTag())
        press(Key.DirectionDown)
        assertEquals("reserveOnCardSwitch", focusedTag())
        press(Key.DirectionDown)
        assertEquals("audioLanguageRow", focusedTag())
        compose.onNodeWithTag("trackLanguagesHint").assert(hasText("which version of a title plays first", substring = true)).assertIsDisplayed()
        press(Key.DirectionDown)
        assertEquals("subtitleLanguageRow", focusedTag())
        press(Key.DirectionUp)
        press(Key.DirectionUp)
        assertEquals("reserveOnCardSwitch", focusedTag())
    }
}
