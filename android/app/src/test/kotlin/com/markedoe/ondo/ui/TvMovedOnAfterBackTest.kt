package com.markedoe.ondo.ui

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.ui.tv.FocusEntry
import com.markedoe.ondo.ui.tv.FocusMemory
import com.markedoe.ondo.ui.tv.LocalFocusMemory
import com.markedoe.ondo.ui.tv.focusMemory
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Back on a page whose card left is not on screen yet (its row still loading): it takes the focus as it shows, unless
 * the viewer has pressed a key meanwhile. The remote then stays where they took it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
class TvMovedOnAfterBackTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val memory = FocusMemory()
    private var cardShown by mutableStateOf(true)

    private fun advance(ms: Long = 1_000) {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idle()
        compose.mainClock.advanceTimeBy(ms)
        compose.waitForIdle()
    }

    private fun press(key: Key) {
        compose.onAllNodes(isFocused()).onLast().performKeyInput { pressKey(key) }
        advance()
    }

    private fun focus(tag: String) {
        compose.onNodeWithTag(tag).requestFocus()
        advance()
    }

    private fun showCard(shown: Boolean) {
        compose.runOnIdle { cardShown = shown }
        advance()
    }

    private fun focused(): String =
        compose.onAllNodes(isFocused()).fetchSemanticsNodes().lastOrNull()?.config?.getOrNull(SemanticsProperties.TestTag).orEmpty()

    /** The page left from "card", which is gone when the page is back, the remote on "first". */
    private fun backWithoutTheCard() {
        var inputModes: InputModeManager? = null
        compose.setContent {
            inputModes = LocalInputModeManager.current
            CompositionLocalProvider(LocalFocusMemory provides memory) {
                FocusEntry {
                    Column {
                        for (tag in listOf("first", "second")) Box(Modifier.focusMemory(tag).size(80.dp).testTag(tag).focusable())
                        if (cardShown) Box(Modifier.focusMemory("card").size(80.dp).testTag("card").focusable())
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.runOnIdle { inputModes?.requestInputMode(InputMode.Keyboard) }
        compose.mainClock.autoAdvance = false
        advance()
        focus("card")
        assertEquals("card", memory.last)
        // As a page opened over this one does: the focus goes elsewhere, which is no place the viewer chose.
        compose.runOnIdle { memory.leaving = true }
        focus("first")
        showCard(false)
        compose.runOnIdle { memory.cameBack() }
        advance()
        assertEquals("first", focused())
    }

    @Test
    fun theCardLeftTakesTheFocusAsItShows() {
        backWithoutTheCard()
        showCard(true)
        assertEquals("card", focused())
    }

    @Test
    fun aKeyPressedMeanwhileKeepsTheRemoteWhereItWent() {
        backWithoutTheCard()
        press(Key.DirectionDown)
        assertEquals("second", focused())
        assertEquals("nothing left to give the focus to, nor to scroll a row to", null, memory.restore)
        showCard(true)
        assertEquals("second", focused())
    }

    /** What the page itself hands the focus to is no return: a key pressed does not call it off. */
    @Test
    fun aHandOverSinceStillHappens() {
        backWithoutTheCard()
        compose.runOnIdle { memory.handTo("card") }
        press(Key.DirectionDown)
        assertEquals("second", focused())
        showCard(true)
        assertEquals("card", focused())
    }
}
