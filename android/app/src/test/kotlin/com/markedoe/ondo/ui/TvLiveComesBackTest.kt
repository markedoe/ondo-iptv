package com.markedoe.ondo.ui

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.core.model.Channel
import com.markedoe.ondo.ui.model.ChannelRow
import com.markedoe.ondo.ui.screens.LiveActions
import com.markedoe.ondo.ui.screens.LiveScreen
import com.markedoe.ondo.ui.screens.LiveUiState
import com.markedoe.ondo.ui.theme.OndoTheme
import com.markedoe.ondo.ui.tv.FocusEntry
import com.markedoe.ondo.ui.tv.LocalFocusMemory
import com.markedoe.ondo.ui.tv.TelevisionFrame
import com.markedoe.ondo.ui.tv.TvNavigationFrame
import com.markedoe.ondo.ui.tv.rememberFocusMemory
import com.markedoe.ondo.ui.tv.tvSafeArea
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The Live TV tab opened again on a TV: the list where it was, the channel left shown large beside it, and the remote on
 * that same channel once it goes down from the bar; Back, which brings the list to its top, shows the first one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
class TvLiveComesBackTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val channels = (1..30).map {
        ChannelRow(Channel(id = "c$it", name = "Channel number $it.", categoryId = "news", streamUrl = "https://example.com/live/c$it.m3u8"), nowTitle = "Morning News", nowProgress = 0.3f, nextTitle = null)
    }

    private var tab by mutableStateOf(TopLevel.LIVE)

    private fun show() {
        var inputModes: InputModeManager? = null
        compose.setContent {
            inputModes = LocalInputModeManager.current
            val pages = rememberSaveableStateHolder()
            OndoTheme {
                TelevisionFrame {
                    TvNavigationFrame(tab, showBar = true, onSelect = { tab = it }, onSearch = {}, onSettings = {}) {
                        // Each tab's state is kept while another shows, as the app's navigation keeps it.
                        pages.SaveableStateProvider(tab.name) {
                            CompositionLocalProvider(LocalFocusMemory provides rememberFocusMemory()) {
                                FocusEntry(Modifier.tvSafeArea(tab = true)) {
                                    if (tab == TopLevel.LIVE) LiveScreen(LiveUiState(channels = channels), LiveActions()) else Box(Modifier)
                                }
                            }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.runOnIdle { inputModes?.requestInputMode(InputMode.Keyboard) }
        compose.mainClock.autoAdvance = false
        advance(1_000)
    }

    private fun advance(ms: Long) {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idle()
        compose.mainClock.advanceTimeBy(ms)
        compose.waitForIdle()
    }

    private fun press(key: Key, wait: Long = 400) {
        compose.onAllNodes(isFocused()).onLast().performKeyInput { pressKey(key) }
        advance(wait)
    }

    private fun focused(): String = compose.onAllNodes(isFocused()).fetchSemanticsNodes().lastOrNull()?.config?.let { config ->
        config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text } ?: config.getOrNull(SemanticsProperties.TestTag)
    }.orEmpty()

    private fun assertShownLarge(name: String, step: String) = assertTrue(
        "$step: $name beside the list",
        compose.onAllNodes(hasText(name, substring = true) and hasAnyAncestor(hasTestTag("focusedChannel")), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty(),
    )

    @Test
    fun theTabOpenedAgainShowsTheChannelLeftAndDownGoesToIt() {
        show()
        repeat(10) { press(Key.DirectionDown) }
        assertTrue("on the eleventh channel, not on ${focused()}", "Channel number 11." in focused())
        assertShownLarge("Channel number 11.", "going down")
        // To the bar with the list left where it is, on to the next tab, and back.
        compose.onNodeWithTag(TopLevel.LIVE.tag).requestFocus()
        advance(300)
        press(Key.DirectionRight, wait = 1_500)
        assertEquals(TopLevel.MY_LIST, tab)
        press(Key.DirectionLeft, wait = 1_500)
        assertEquals(TopLevel.LIVE, tab)
        assertShownLarge("Channel number 11.", "the tab opened again")
        press(Key.DirectionDown, wait = 1_000)
        assertTrue("Down goes to the channel shown, not to ${focused()}", "Channel number 11." in focused())
        assertShownLarge("Channel number 11.", "Down")
        // Back: the list at its top, and the channel shown with it.
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        advance(1_000)
        assertShownLarge("Channel number 1.", "Back")
    }
}
