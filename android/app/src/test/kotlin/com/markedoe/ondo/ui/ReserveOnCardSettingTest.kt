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

/** Settings, Player: the films' reserve on external storage, turned on only through its warning, which names it, and only with one. */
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

    private fun tv(state: SettingsUiState, asked: MutableList<String?>) {
        show { TvSettingsScreen(state, SettingsActions(onReserveStorage = { asked += it })) }
        compose.onNodeWithTag(TvSettingsSection.PLAYER.tag).requestFocus()
        settle()
        press(Key.DirectionRight)
        press(Key.DirectionDown)
        assertEquals("vodBufferRow", focusedTag())
        press(Key.DirectionDown)
        assertEquals("reserveOnCardSwitch", focusedTag())
    }

    /** By the name Android gives it, and its free space. */
    private val card = CardStorage(CardStorage.State.READY, "0000-0001", "Example card", 58_000_000_000)
    private val label = "Example card (58 GB free)"

    private fun says(text: Int, vararg with: Any) =
        compose.onAllNodesWithText(compose.activity.getString(text, *with)).fetchSemanticsNodes().isNotEmpty()

    private fun warns() = compose.onAllNodesWithText("wears out with writing", substring = true).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun itIsTurnedOnOnlyThroughItsWarning() {
        val asked = ArrayList<String?>()
        tv(SettingsUiState(cardStorage = card), asked)
        assertTrue("the short warning", says(R.string.reserve_on_card_ready, label))
        press(Key.DirectionCenter)
        assertTrue("the storage used is named", says(R.string.reserve_on_card_text, label))
        assertEquals("confirmCancel", focusedTag())
        press(Key.DirectionCenter)
        assertEquals("Cancel", emptyList<String?>(), asked)
        assertEquals("the remote is back on it", "reserveOnCardSwitch", focusedTag())
        press(Key.DirectionCenter)
        press(Key.DirectionRight)
        assertEquals("confirmOk", focusedTag())
        press(Key.DirectionCenter)
        assertEquals(listOf(card.id), asked)
        assertEquals("reserveOnCardSwitch", focusedTag())
        press(Key.DirectionDown)
        assertEquals("audioLanguageRow", focusedTag())
    }

    /** A TV gives the hint three lines: in no language is the end of one cut. */
    @Test
    fun theLongestHintFits() {
        for (language in listOf("en", "fr", "es", "pt", "zh-CN", "ar", "hi")) {
            val texts = compose.activity.createConfigurationContext(android.content.res.Configuration(compose.activity.resources.configuration).apply { setLocale(java.util.Locale.forLanguageTag(language)) })
            val hint = texts.getString(R.string.reserve_on_card_gone)
            assertTrue("$language: ${hint.length}", hint.length <= 140)
        }
    }

    /** Another storage takes its place while the warning is read: the one named in it is the one kept. */
    @Test
    fun theStorageOfTheWarningIsTheOneKept() {
        val asked = ArrayList<String?>()
        var state by mutableStateOf(SettingsUiState(cardStorage = card))
        show { TvSettingsScreen(state, SettingsActions(onReserveStorage = { asked += it })) }
        compose.onNodeWithTag(TvSettingsSection.PLAYER.tag).requestFocus()
        settle()
        press(Key.DirectionRight)
        press(Key.DirectionDown)
        press(Key.DirectionDown)
        assertEquals("reserveOnCardSwitch", focusedTag())
        press(Key.DirectionCenter)
        assertTrue("before", says(R.string.reserve_on_card_text, label))
        state = SettingsUiState(cardStorage = CardStorage(CardStorage.State.READY, "0000-0002", "Example drive", 9_000_000_000))
        settle()
        assertTrue(says(R.string.reserve_on_card_text, label))
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
        assertEquals(listOf(card.id), asked)
    }

    @Test
    fun itIsTurnedOffAtOnceEvenWithoutACard() {
        val asked = ArrayList<String?>()
        tv(SettingsUiState(reserveStorage = card.id, cardStorage = CardStorage(CardStorage.State.GONE)), asked)
        assertTrue("said in Settings", says(R.string.reserve_on_card_gone))
        press(Key.DirectionCenter)
        assertEquals(listOf(null), asked)
        assertTrue(!warns())
    }

    @Test
    fun withoutACardItIsNotTurnedOn() {
        val asked = ArrayList<String?>()
        var state by mutableStateOf(SettingsUiState(cardStorage = CardStorage(CardStorage.State.NONE)))
        show { TvSettingsScreen(state, SettingsActions(onReserveStorage = { asked += it })) }
        compose.onNodeWithTag(TvSettingsSection.PLAYER.tag).requestFocus()
        settle()
        for ((storage, text) in listOf(
            CardStorage(CardStorage.State.NONE) to compose.activity.getString(R.string.reserve_on_card_none),
            card.copy(state = CardStorage.State.NO_ROOM, freeBytes = 1_000_000_000) to compose.activity.getString(R.string.reserve_on_card_no_room, "Example card (1.0 GB free)"),
            null to compose.activity.getString(R.string.reserve_on_card_hint),
        )) {
            state = SettingsUiState(cardStorage = storage)
            settle()
            assertTrue("$storage", compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty())
            compose.onNodeWithTag("reserveOnCardSwitch").requestFocus()
            settle()
            press(Key.DirectionCenter)
            assertTrue("$storage", !warns())
        }
        assertEquals(emptyList<String?>(), asked)
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun onAPhoneToo() {
        val asked = ArrayList<String?>()
        var state by mutableStateOf(SettingsUiState(cardStorage = card))
        compose.setContent { OndoTheme { SettingsScreen(state, SettingsActions(onReserveStorage = { asked += it })) } }
        compose.onNodeWithTag("settingsList").performScrollToNode(hasTestTag("reserveOnCardSwitch"))
        compose.onNodeWithTag("reserveOnCardSwitch").performClick()
        compose.onNodeWithTag("confirmCancel").performClick()
        assertEquals(emptyList<String?>(), asked)
        compose.onNodeWithTag("reserveOnCardSwitch").performClick()
        compose.onNodeWithTag("confirmOk").performClick()
        assertEquals(listOf(card.id), asked)
        state = SettingsUiState(reserveStorage = card.id, cardStorage = card)
        compose.waitForIdle()
        compose.onNodeWithTag("reserveOnCardSwitch").performClick()
        assertEquals("nothing asked to turn it off", listOf(card.id, null), asked)
        state = SettingsUiState(cardStorage = CardStorage(CardStorage.State.NONE))
        compose.waitForIdle()
        compose.onNodeWithTag("reserveOnCardSwitch").assertIsNotEnabled()
    }
}
