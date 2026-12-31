package com.markedoe.ondo.ui

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.core.library.RowOrder
import com.markedoe.ondo.core.model.Channel
import com.markedoe.ondo.core.model.ContentType
import com.markedoe.ondo.core.model.MediaCategory
import com.markedoe.ondo.core.model.Movie
import com.markedoe.ondo.ui.model.ChannelRow
import com.markedoe.ondo.ui.model.ResumeItem
import com.markedoe.ondo.ui.model.ShowcaseItem
import com.markedoe.ondo.ui.screens.CategoryRow
import com.markedoe.ondo.ui.screens.HomeActions
import com.markedoe.ondo.ui.screens.HomeUiState
import com.markedoe.ondo.ui.screens.VodActions
import com.markedoe.ondo.ui.screens.VodScreen
import com.markedoe.ondo.ui.screens.VodUiState
import com.markedoe.ondo.ui.theme.OndoTheme
import com.markedoe.ondo.ui.tv.LocalFocusMemory
import com.markedoe.ondo.ui.tv.TelevisionFrame
import com.markedoe.ondo.ui.tv.TvHomeScreen
import com.markedoe.ondo.ui.tv.TvNavigationFrame
import com.markedoe.ondo.ui.tv.rememberFocusMemory
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The card with the focus stays whole on screen when its row's cards change places under it (back from a film, first of
 * "Continue watching" since), in every row of Home and of the Movies and Series tabs.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
class TvFocusedCardStaysWholeTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun movie(id: String) = ShowcaseItem.MovieItem(
        Movie(id = id, name = "Example Film $id", categoryId = "m-drama", streamUrl = "https://example.com/movie/$id.mp4", year = 2024, addedAt = 1_700_000_000L),
    )

    private val movies = (1..12).map { movie("$it") }
    private val resumed = movies.map { ResumeItem("movie:${it.key}", it.title, subtitle = "2024", imageUrl = null, progress = 0.4f, minutesLeft = 7) }
    private val channels = (1..12).map {
        ChannelRow(Channel(id = "c$it", name = "Example Channel $it", categoryId = "news", streamUrl = "https://example.com/live/c$it.m3u8"), nowTitle = "Morning News", nowProgress = 0.3f, nextTitle = null)
    }
    private val drama = MediaCategory("m-drama", "Drama", ContentType.MOVIE)

    /** The card at [index] first, the others after it in their order: what watching it does to Continue watching. */
    private fun <T> List<T>.first(index: Int?): List<T> = if (index == null) this else listOf(get(index)) + filterIndexed { place, _ -> place != index }

    private fun selection(first: Int?) = SelectionRow("s1", "Example Selection", emptyList(), emptyMap(), movies.first(first))

    private fun home() = HomeUiState(playlistName = "Example Playlist", carouselHidden = true, hasVod = true)

    /** Each row alone on its page, its cards in their order, or with one of them moved first. */
    private val homeRows: Map<String, (Int?) -> HomeUiState> = mapOf(
        "shelfResumeMovies" to { first -> home().copy(continueWatching = resumed.first(first)) },
        "shelfResumeSeries" to { first -> home().copy(continueWatching = resumed.map { it.copy(isSeries = true) }.first(first)) },
        "shelfMyList" to { first -> home().copy(myList = movies.first(first)) },
        "shelfNewMovies" to { first -> home().copy(newMovies = movies.first(first)) },
        "shelfNewSeries" to { first -> home().copy(newSeries = movies.first(first)) },
        "shelfTrending" to { first -> home().copy(trending = movies.first(first)) },
        "shelfChannels" to { first -> home().copy(channels = channels.first(first)) },
        "shelfSelection-s1" to { first -> selection(first).let { home().copy(selections = mapOf(it.key to it), order = listOf(it.key)) } },
    )

    private val tabRows: Map<String, (Int?) -> VodUiState> = mapOf(
        "shelfAll" to { first -> VodUiState(title = "Movies", all = movies.first(first), order = listOf(RowOrder.ALL)) },
        "shelfResume" to { first -> VodUiState(title = "Movies", continueWatching = resumed.first(first)) },
        "shelfMyList" to { first -> VodUiState(title = "Movies", myList = movies.first(first)) },
        "shelfNew" to { first -> VodUiState(title = "Movies", newReleases = movies.first(first)) },
        "shelfTrending" to { first -> VodUiState(title = "Movies", trending = movies.first(first)) },
        "shelfAwards" to { first -> VodUiState(title = "Movies", awardWinners = movies.first(first)) },
        "shelfSelection-s1" to { first -> selection(first).let { VodUiState(title = "Movies", selections = mapOf(it.key to it), order = listOf(it.key)) } },
        "shelf:m-drama" to { first -> VodUiState(title = "Movies", categories = listOf(drama), rows = listOf(CategoryRow(drama, movies.first(first)))) },
    )

    private fun advance(ms: Long) {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idle()
        compose.mainClock.advanceTimeBy(ms)
        compose.waitForIdle()
    }

    private fun focused() = compose.onAllNodes(isFocused()).onLast()

    private fun name() = focused().fetchSemanticsNode().config.let { config ->
        config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString() ?: config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }
    }.orEmpty()

    private fun assertWhole(step: String) {
        val card = focused().getUnclippedBoundsInRoot()
        assertTrue("$step: ${name()} from ${card.left} to ${card.right}", card.left >= 0.dp && card.right <= 960.dp)
    }

    private fun <T> check(tab: TopLevel, page: String, rows: Map<String, (Int?) -> T>, content: @Composable (T) -> Unit) {
        var row by mutableStateOf(rows.keys.first())
        var first by mutableStateOf<Int?>(null)
        var inputModes: InputModeManager? = null
        compose.setContent {
            inputModes = LocalInputModeManager.current
            OndoTheme {
                TelevisionFrame {
                    TvNavigationFrame(tab, showBar = true, onSelect = {}, onSearch = {}, onSettings = {}) {
                        androidx.compose.runtime.key(row) {
                            CompositionLocalProvider(LocalFocusMemory provides rememberFocusMemory()) { content(rows.getValue(row)(first)) }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.runOnIdle { inputModes?.requestInputMode(InputMode.Keyboard) }
        compose.mainClock.autoAdvance = false
        for (tag in rows.keys) {
            compose.runOnUiThread {
                row = tag
                first = null
            }
            advance(1_000)
            compose.onAllNodes(hasClickAction() and hasAnyAncestor(hasTestTag(tag))).onFirst().requestFocus()
            advance(1_000)
            repeat(8) {
                focused().performKeyInput { pressKey(Key.DirectionRight) }
                advance(600)
            }
            val card = name()
            assertTrue("$page, $tag: a card has the focus", card.isNotEmpty())
            assertWhole("$page, $tag, on the ninth card")
            compose.runOnUiThread { first = 8 }
            advance(1_500)
            assertEquals("$page, $tag: the focus stays on its card", card, name())
            assertWhole("$page, $tag, the card now first")
            // From the row's start back to its ninth place.
            compose.runOnUiThread { first = null }
            advance(1_500)
            assertEquals("$page, $tag: the focus stays on its card", card, name())
            assertWhole("$page, $tag, the card ninth again")
        }
    }

    @Test
    fun everyRowOfHome() = check(TopLevel.HOME, "Home", homeRows) { TvHomeScreen(it, HomeActions(), autoAdvance = false) }

    @Test
    fun everyRowOfTheMoviesTab() = check(TopLevel.MOVIES, "Movies", tabRows) { VodScreen(it, VodActions()) }

    /** A new row is added above: Home's are all `tvShelf`s, whose order is asked for; the tabs' `Shelf`s give theirs. */
    @Test
    fun everyRowIsHere() {
        fun tags(file: String, call: Regex) = call.findAll(File("src/main/kotlin/com/markedoe/ondo/ui/$file").readText()).map { it.groupValues[1].replace("\${row.id}", "s1").replace("\${row.category.id}", "m-drama") }.toSet()
        assertEquals(homeRows.keys, tags("tv/TvHomeScreen.kt", Regex("tvShelf\\([^\n]*\"(shelf[^\"]*)\", order = ")))
        assertEquals(tabRows.keys, tags("screens/VodScreens.kt", Regex(" Shelf\\([^\n]*testTag\\(\"(shelf[^\"]*)\"\\)[^\n]*, order = ")))
        val shelves = Regex(" Shelf\\(").findAll(File("src/main/kotlin/com/markedoe/ondo/ui/screens/VodScreens.kt").readText()).count()
        assertEquals("a row of the tabs without its order", tabRows.size, shelves)
    }
}
