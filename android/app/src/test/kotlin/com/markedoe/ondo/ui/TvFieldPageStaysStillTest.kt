package com.markedoe.ondo.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import com.markedoe.ondo.Fixtures
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.core.model.ContentType
import com.markedoe.ondo.ui.model.ShowcaseItem
import com.markedoe.ondo.ui.screens.CategoriesActions
import com.markedoe.ondo.ui.screens.PosterGridScreen
import com.markedoe.ondo.ui.screens.SearchScreen
import com.markedoe.ondo.ui.screens.SearchUiState
import com.markedoe.ondo.ui.theme.OndoTheme
import com.markedoe.ondo.ui.tv.TelevisionFrame
import com.markedoe.ondo.ui.tv.TvCategoriesScreen
import com.markedoe.ondo.ui.tv.TvPageTopScrolling
import com.markedoe.ondo.ui.tv.TvPinnedScrolling
import com.markedoe.ondo.ui.tv.TvRowPivotScrolling
import com.markedoe.ondo.ui.tv.TvRowScrolling
import com.markedoe.ondo.ui.tv.TvScrolling
import com.markedoe.ondo.ui.tv.tvSafeArea
import kotlin.math.round
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The focus and the top of the node [tag] (or of the focused one) at each frame of two seconds, once the page had a
 * second and a half to settle: one place only when the page stays still.
 */
internal fun ComposeTestRule.placesOnceSettled(tag: String? = null): Set<String> {
    repeat(90) { mainClock.advanceTimeByFrame() }
    return (1..120).mapTo(linkedSetOf()) {
        mainClock.advanceTimeByFrame()
        waitForIdle()
        val focused = onAllNodes(isFocused()).fetchSemanticsNodes().lastOrNull()
        val node = if (tag == null) focused else onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().singleOrNull()
        "${node?.positionInRoot?.y} (on ${focused?.config?.getOrNull(SemanticsProperties.TestTag)})"
    }
}

/**
 * A TV page does not move while the remote rests on a text field ([TvTextFieldsEverySurfaceTest] looks at every field):
 * Settings' Categories as the app shows it, its fields reached with the remote from above and from below, and the two
 * pages shared with phones whose field takes the remote too.
 */
@OptIn(ExperimentalFoundationApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en-rUS-w960dp-h540dp-land-television-xhdpi")
class TvFieldPageStaysStillTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val compose: AndroidComposeTestRule<*, ComponentActivity> = createAndroidComposeRule<ComponentActivity>()

    private fun start(content: @Composable () -> Unit) {
        var inputModes: InputModeManager? = null
        compose.setContent {
            inputModes = LocalInputModeManager.current
            // Within the margins, as the app's own frame places these pages.
            OndoTheme { TelevisionFrame { Box(Modifier.tvSafeArea()) { content() } } }
        }
        compose.waitForIdle()
        compose.runOnIdle { inputModes?.requestInputMode(InputMode.Keyboard) }
        compose.mainClock.autoAdvance = false
        repeat(60) { compose.mainClock.advanceTimeByFrame() }
    }

    private fun focusedTag() = compose.onAllNodes(isFocused()).fetchSemanticsNodes().lastOrNull()?.config?.getOrNull(SemanticsProperties.TestTag)

    private fun press(key: Key) {
        compose.onAllNodes(isFocused()).onLast().performKeyInput { pressKey(key) }
        repeat(30) { compose.mainClock.advanceTimeByFrame() }
    }

    private fun pressUntilOn(tag: String, key: Key) {
        repeat(30) { if (focusedTag() != tag) press(key) }
        assertEquals(tag, focusedTag())
    }

    private fun assertStill(moment: String) {
        val places = compose.placesOnceSettled()
        assertEquals("$moment: the page moves: $places", 1, places.size)
    }

    @Test
    fun categoriesStayStillWithTheRemoteOnTheWordToHide() {
        val state = CategoriesUiState(
            tags = (1..6).map { TagRow("T$it", "Language $it", 3, hidden = false) },
            styles = (1..4).map { StyleRow("style$it", 2, hidden = false) },
            words = listOf(WordRow("bollywood", 1)),
            categories = (1..20).map { CategoryToggle("c$it", "Category $it", 4, hidden = false, hiddenWith = null) },
        )
        start { TvCategoriesScreen(state, ContentType.MOVIE, "", CategoriesActions()) }
        pressUntilOn("wordToHide", Key.DirectionDown)
        assertStill("from above")
        press(Key.DirectionCenter)
        assertStill("typing")
        press(Key.Back)
        assertStill("the keyboard closed")
        pressUntilOn("category-c3", Key.DirectionDown)
        pressUntilOn("wordToHide", Key.DirectionUp)
        assertStill("from below")
        pressUntilOn("categoriesFilter", Key.DirectionUp)
        assertStill("the filter")
    }

    private val movies = (1..40).map { ShowcaseItem.MovieItem(Fixtures.glassCity.copy(id = "m$it")) }

    private fun assertStillAroundItsField() {
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.EditableText)).requestFocus()
        repeat(2) { compose.mainClock.advanceTimeByFrame() }
        compose.onAllNodes(isFocused()).onLast().assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.EditableText))
        assertStill("the remote on the field")
        press(Key.DirectionCenter)
        assertStill("typing")
        press(Key.Back)
        assertStill("the keyboard closed")
    }

    @Test
    fun theSearchSharedWithPhonesStaysStill() {
        start { SearchScreen(SearchUiState(query = "glass", movies = movies), {}, {}, {}) }
        assertStillAroundItsField()
    }

    @Test
    fun aGridAndItsFilterStayStill() {
        start { PosterGridScreen("Movies", movies, "", {}, {}, {}) }
        assertStillAroundItsField()
    }

    /** Wherever an item comes from and however tall the page is, the place a TV page scrolls it to is one it can reach. */
    @Test
    fun everyWayATvPageScrollsRestsOnAWholePixel() {
        val ways: Map<String, () -> BringIntoViewSpec> = mapOf(
            "TvScrolling" to { TvScrolling },
            "TvRowScrolling" to { TvRowScrolling },
            "TvPinnedScrolling" to { TvPinnedScrolling(lead = 104.4f, edge = 35.91f) },
            "TvRowPivotScrolling" to { TvRowPivotScrolling(lead = 18.62f) },
            "TvPageTopScrolling" to { TvPageTopScrolling(edge = 35.91f) { 400f } },
        )
        for ((name, way) in ways) for (page in listOf(972f, 1080f, 637f, 744f)) for (item in listOf(51f, 112f, 333f, 700f)) {
            var offset = 1_500f
            repeat(3) { offset -= way().calculateScrollDistance(offset, item, page) }
            assertTrue("$name: $item in $page rests at $offset", offset == round(offset))
        }
    }
}
