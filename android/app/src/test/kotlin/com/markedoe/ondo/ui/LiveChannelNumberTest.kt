package com.markedoe.ondo.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.text.TextLayoutResult
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.core.model.Channel
import com.markedoe.ondo.ui.model.ChannelRow
import com.markedoe.ondo.ui.screens.LiveActions
import com.markedoe.ondo.ui.screens.LiveScreen
import com.markedoe.ondo.ui.screens.LiveUiState
import com.markedoe.ondo.ui.theme.OndoTheme
import com.markedoe.ondo.ui.tv.TelevisionFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The channels' numbers in Live TV: whole and on one line however long, their column no wider when they are short. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
class LiveChannelNumberTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val compose = createComposeRule()

    private var numbers by mutableStateOf(listOf(1, 42, 999))

    private fun show() = compose.setContent {
        val rows = numbers.map { ChannelRow(Channel(id = "c$it", name = "Example Channel", number = it, categoryId = "news", streamUrl = "https://example.com/live/c$it.m3u8"), null, null, null) }
        OndoTheme { TelevisionFrame { LiveScreen(LiveUiState(channels = rows), LiveActions()) } }
    }

    private fun columns(): List<SemanticsNode> = compose.onAllNodesWithTag("channelNumber", useUnmergedTree = true).fetchSemanticsNodes()

    private fun assertWhole() {
        for (node in columns()) {
            val layout = mutableListOf<TextLayoutResult>().also { node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(it) }.single()
            val text = layout.layoutInput.text.text
            assertEquals("$text on one line", 1, layout.lineCount)
            assertTrue("$text whole: ${layout.getLineRight(0)} px in ${node.size.width}", layout.getLineRight(0) <= node.size.width)
        }
    }

    @Test
    fun aNumberIsOnOneLineHoweverLong() {
        show()
        compose.waitForIdle()
        assertWhole()
        val narrow = columns().map { it.size.width }.toSet()
        assertEquals("a list of short numbers keeps its column of 32 dp", setOf(64), narrow)
        for (longest in listOf(listOf(8604, 4444, 7), listOf(12345, 86044, 7), listOf(1234567))) {
            numbers = longest
            compose.waitForIdle()
            assertEquals(longest.size, columns().size)
            assertWhole()
            assertEquals("one column for the list", 1, columns().map { it.size.width }.toSet().size)
        }
    }
}
