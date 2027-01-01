package com.markedoe.ondo.ui

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.R
import com.markedoe.ondo.player.CardStorage
import com.markedoe.ondo.ui.screens.SettingsActions
import com.markedoe.ondo.ui.screens.SettingsScreen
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

/** Settings, Player: the films' reserve on a memory card, turned on only through its warning, and only with a card. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rUS-w960dp-h540dp-land-television-xhdpi")
class ReserveOnCardSettingTest {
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

    private fun tv(state: SettingsUiState, asked: MutableList<Boolean>) {
        show { TvSettingsScreen(state, SettingsActions(onReserveOnCard = { asked += it })) }
        compose.onNodeWithTag(TvSettingsSection.PLAYER.tag).requestFocus()
        settle()
        press(Key.DirectionRight)
        press(Key.DirectionDown)
        assertEquals("vodBufferRow", focusedTag())
        press(Key.DirectionDown)
        assertEquals("reserveOnCardSwitch", focusedTag())
    }

    private fun says(text: Int) = compose.onAllNodesWithText(compose.activity.getString(text)).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun itIsTurnedOnOnlyThroughItsWarning() {
        val asked = ArrayList<Boolean>()
        tv(SettingsUiState(cardStorage = CardStorage.READY), asked)
        assertTrue("the short warning", says(R.string.reserve_on_card_hint))
        press(Key.DirectionCenter)
        assertTrue(says(R.string.reserve_on_card_text))
        assertEquals("confirmCancel", focusedTag())
        press(Key.DirectionCenter)
        assertEquals("Cancel", emptyList<Boolean>(), asked)
        assertEquals("the remote is back on it", "reserveOnCardSwitch", focusedTag())
        press(Key.DirectionCenter)
        press(Key.DirectionRight)
        assertEquals("confirmOk", focusedTag())
        press(Key.DirectionCenter)
        assertEquals(listOf(true), asked)
        assertEquals("reserveOnCardSwitch", focusedTag())
        press(Key.DirectionDown)
        assertEquals("audioLanguageRow", focusedTag())
    }

    @Test
    fun itIsTurnedOffAtOnceEvenWithoutACard() {
        val asked = ArrayList<Boolean>()
        tv(SettingsUiState(reserveOnCard = true, cardStorage = CardStorage.NONE), asked)
        assertTrue("said in Settings", says(R.string.reserve_on_card_none))
        press(Key.DirectionCenter)
        assertEquals(listOf(false), asked)
        assertTrue(!says(R.string.reserve_on_card_text))
    }

    @Test
    fun withoutACardItIsNotTurnedOn() {
        val asked = ArrayList<Boolean>()
        var state by mutableStateOf(SettingsUiState(cardStorage = CardStorage.NONE))
        show { TvSettingsScreen(state, SettingsActions(onReserveOnCard = { asked += it })) }
        compose.onNodeWithTag(TvSettingsSection.PLAYER.tag).requestFocus()
        settle()
        for ((storage, text) in listOf(CardStorage.NONE to R.string.reserve_on_card_none, CardStorage.NO_ROOM to R.string.reserve_on_card_no_room, null to R.string.reserve_on_card_hint)) {
            state = SettingsUiState(cardStorage = storage)
            settle()
            assertTrue("$storage", says(text))
            compose.onNodeWithTag("reserveOnCardSwitch").requestFocus()
            settle()
            press(Key.DirectionCenter)
            assertTrue("$storage", !says(R.string.reserve_on_card_text))
        }
        assertEquals(emptyList<Boolean>(), asked)
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun onAPhoneToo() {
        val asked = ArrayList<Boolean>()
        var state by mutableStateOf(SettingsUiState(cardStorage = CardStorage.READY))
        compose.setContent { OndoTheme { SettingsScreen(state, SettingsActions(onReserveOnCard = { asked += it })) } }
        compose.onNodeWithTag("settingsList").performScrollToNode(hasTestTag("reserveOnCardSwitch"))
        compose.onNodeWithTag("reserveOnCardSwitch").performClick()
        compose.onNodeWithTag("confirmCancel").performClick()
        assertEquals(emptyList<Boolean>(), asked)
        compose.onNodeWithTag("reserveOnCardSwitch").performClick()
        compose.onNodeWithTag("confirmOk").performClick()
        assertEquals(listOf(true), asked)
        state = SettingsUiState(reserveOnCard = true, cardStorage = CardStorage.READY)
        compose.waitForIdle()
        compose.onNodeWithTag("reserveOnCardSwitch").performClick()
        assertEquals("nothing asked to turn it off", listOf(true, false), asked)
        state = SettingsUiState(cardStorage = CardStorage.NONE)
        compose.waitForIdle()
        compose.onNodeWithTag("reserveOnCardSwitch").assertIsNotEnabled()
    }
}
