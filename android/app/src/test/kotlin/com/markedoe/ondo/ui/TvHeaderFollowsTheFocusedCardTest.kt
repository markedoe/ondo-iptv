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
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.core.library.RowOrder
import com.markedoe.ondo.core.model.ContentType
import com.markedoe.ondo.core.model.MediaCategory
import com.markedoe.ondo.core.model.Movie
import com.markedoe.ondo.core.model.Series
import com.markedoe.ondo.ui.components.HeroPage
import com.markedoe.ondo.ui.model.ShowcaseItem
import com.markedoe.ondo.ui.model.TitleHeader
import com.markedoe.ondo.ui.screens.CategoryRow
import com.markedoe.ondo.ui.screens.HomeActions
import com.markedoe.ondo.ui.screens.HomeUiState
import com.markedoe.ondo.ui.screens.VodActions
import com.markedoe.ondo.ui.screens.VodScreen
import com.markedoe.ondo.ui.screens.VodUiState
import com.markedoe.ondo.ui.theme.OndoTheme
import com.markedoe.ondo.ui.tv.LocalFocusMemory
import com.markedoe.ondo.ui.tv.LocalTitleHeaders
import com.markedoe.ondo.ui.tv.TelevisionFrame
import com.markedoe.ondo.ui.tv.TitleHeaders
import com.markedoe.ondo.ui.tv.TvHomeScreen
import com.markedoe.ondo.ui.tv.rememberFocusMemory
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A playlist refreshed while the remote goes down the rows: the header describes the card with the focus at every step,
 * though what is known of it is not worked out yet (every core is busy), and still does once the rows were replaced under
 * a card far down. On every page with a header over rows: Home, Movies, Series.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
class TvHeaderFollowsTheFocusedCardTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val words = listOf("Amber", "Birch", "Cedar", "Delta", "Ember", "Fjord", "Grove", "Heron", "Inlet", "Jasper", "Kelp", "Lagoon", "Maple", "Nectar")

    private fun titles(word: String, series: Boolean): List<ShowcaseItem> = listOf("Harbor", "Meadow", "Lantern").map { end ->
        val name = "$word $end"
        if (series) ShowcaseItem.SeriesItem(Series(id = name, name = name, categoryId = word, year = 2024))
        else ShowcaseItem.MovieItem(Movie(id = name, name = name, categoryId = word, streamUrl = "https://example.com/movie/1.mp4", year = 2024))
    }

    private val added = titles("Willow", series = false)

    /** Only the first card's header is worked out: the refresh keeps the others waiting. */
    private object BusyHeaders : TitleHeaders {
        override fun header(item: ShowcaseItem): Flow<TitleHeader> =
            if (item.title == "Amber Harbor") flowOf(TitleHeader(item)) else flow { awaitCancellation() }

        override suspend fun load(item: ShowcaseItem) = Unit
    }

    private fun advance(ms: Long) {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idle()
        compose.mainClock.advanceTimeBy(ms)
        compose.waitForIdle()
    }

    private fun focused() = compose.onAllNodes(isFocused()).onLast()

    private fun assertHeaderOfTheFocusedCard(step: String, header: String) {
        val card = focused().fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()
        val shown = compose.onAllNodes(hasTestTag("headerTitle") and hasAnyAncestor(hasTestTag(header)), useUnmergedTree = true).fetchSemanticsNodes()
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { text -> text.text } }
        assertEquals("$step: the header is the focused card's", listOf(card), shown)
    }

    /** [page] with its rows as they were, then ([refreshed]) with one more above and the first two gone. */
    @OptIn(ExperimentalTestApi::class)
    private fun check(header: String, page: @Composable (refreshed: Boolean) -> Unit) {
        var refreshed by mutableStateOf(false)
        var inputModes: InputModeManager? = null
        compose.setContent {
            inputModes = LocalInputModeManager.current
            OndoTheme {
                TelevisionFrame {
                    CompositionLocalProvider(LocalTitleHeaders provides BusyHeaders, LocalFocusMemory provides rememberFocusMemory()) { page(refreshed) }
                }
            }
        }
        compose.waitForIdle()
        compose.runOnIdle { inputModes?.requestInputMode(InputMode.Keyboard) }
        compose.mainClock.autoAdvance = false
        advance(500)
        compose.onNode(hasContentDescription("Amber Harbor") and hasClickAction()).requestFocus()
        advance(1_000)
        assertHeaderOfTheFocusedCard("the first row", header)
        repeat(10) { press ->
            focused().performKeyInput { pressKey(Key.DirectionDown) }
            advance(1_000)
            assertHeaderOfTheFocusedCard("Down ${press + 1}", header)
        }
        refreshed = true
        advance(1_000)
        assertHeaderOfTheFocusedCard("the rows replaced", header)
    }

    private fun tab(series: Boolean, refreshed: Boolean): VodUiState {
        val type = if (series) ContentType.SERIES else ContentType.MOVIE
        val rows = words.map { CategoryRow(MediaCategory(it, it, type), titles(it, series)) }.drop(if (refreshed) 2 else 0)
        val new = if (refreshed) titles("Willow", series) else emptyList()
        return VodUiState(title = "Titles", categories = rows.map { it.category }, rows = rows, newReleases = new, series = series)
    }

    @Test
    fun onMovies() = check("titleHeader") { VodScreen(tab(series = false, refreshed = it), VodActions()) }

    @Test
    fun onSeries() = check("titleHeader") { VodScreen(tab(series = true, refreshed = it), VodActions()) }

    @Test
    fun onHome() = check("heroFrame") { refreshed ->
        val rows = words.map { SelectionRow(it, it, emptyList(), emptyMap(), titles(it, series = false)) }.drop(if (refreshed) 2 else 0)
        val featured = HeroPage(titles("Quiet", series = false).first(), meta = "2024", inMyList = false, resumable = false)
        TvHomeScreen(
            HomeUiState(
                playlistName = "Example Playlist",
                hero = listOf(featured),
                hasVod = true,
                newMovies = if (refreshed) added else emptyList(),
                selections = rows.associateBy { it.key },
                order = listOf(RowOrder.HOME_NEW_MOVIES) + rows.map { it.key },
            ),
            HomeActions(),
            autoAdvance = false,
        )
    }
}
