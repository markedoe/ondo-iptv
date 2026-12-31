package com.markedoe.ondo.ui

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.platform.testTag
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
import com.markedoe.ondo.ui.components.HeroPage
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
import com.markedoe.ondo.ui.tv.FOCUS_WAITS_TAG
import com.markedoe.ondo.ui.tv.FocusEntry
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
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard(limitSeconds = 300)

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

    /**
     * The card at [index] first, the others after it in their order: what watching it does to Continue watching. [GONE]:
     * without the third card.
     */
    private fun <T> List<T>.first(index: Int?): List<T> = if (index == null) this else if (index == GONE) filterIndexed { place, _ -> place != 2 } else listOf(get(index)) + filterIndexed { place, _ -> place != index }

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

    private val hero = listOf(HeroPage(movie("99"), meta = "Movie · 2024", inMyList = false, resumable = false))

    /** A page's state, [refreshing] without its rows, [loading] not drawn at all, [open] false: another page over it. */
    private var refreshing by mutableStateOf(false)
    private var loading by mutableStateOf(false)
    private var open by mutableStateOf(true)

    /** [page] as the app shows a tab's: its place kept while it loads or another page is over it, the focus seen to. */
    private fun show(tab: TopLevel, page: @Composable () -> Unit) {
        var inputModes: InputModeManager? = null
        compose.setContent {
            inputModes = LocalInputModeManager.current
            OndoTheme {
                TelevisionFrame {
                    TvNavigationFrame(tab, showBar = true, onSelect = {}, onSearch = {}, onSettings = {}) {
                        val pages = rememberSaveableStateHolder()
                        if (open) {
                            pages.SaveableStateProvider("page") {
                                CompositionLocalProvider(LocalFocusMemory provides rememberFocusMemory()) {
                                    val kept = rememberSaveableStateHolder()
                                    FocusEntry { if (loading) Box(Modifier.fillMaxSize()) else kept.SaveableStateProvider("content") { page() } }
                                }
                            }
                        } else {
                            Box(Modifier.fillMaxSize().testTag("over").focusable())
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

    private fun focusedIn(tag: String) = compose.onAllNodes(isFocused() and hasAnyAncestor(hasTestTag(tag))).fetchSemanticsNodes().isNotEmpty()

    private fun focusedTag(): String = compose.onAllNodes(isFocused()).fetchSemanticsNodes().lastOrNull()?.config?.getOrNull(SemanticsProperties.TestTag).orEmpty()

    private fun change(ms: Long = 1_000, what: () -> Unit) {
        compose.runOnUiThread { what() }
        advance(ms)
    }

    private fun press(key: Key) {
        focused().performKeyInput { pressKey(key) }
        advance(600)
    }

    private fun onThirdCardOf(shelf: String) {
        compose.onAllNodes(hasClickAction() and hasAnyAncestor(hasTestTag(shelf))).onFirst().requestFocus()
        advance(1_000)
        repeat(2) { press(Key.DirectionRight) }
    }

    private fun assertOn(number: Int, shelf: String, step: String) {
        assertTrue("$shelf, $step: the focus in the row, not on ${name()} (${focusedTag()})", focusedIn(shelf))
        assertEquals("$shelf, $step", number, Regex("Example (?:Film|Channel) (\\d+)").find(name())?.groupValues?.get(1)?.toInt())
    }

    /**
     * The catalogue refreshed under the remote, in every row: its title gone, back again; every row gone, back again; the
     * page loading again; the page left, then opened again while it still loads; and opened again without the title. The
     * focus stays on the title, else on the one beside it, and meanwhile on nothing that does something (Play).
     */
    private fun <T> refreshed(tab: TopLevel, rows: Map<String, (Int?) -> T>, without: T, content: @Composable (T) -> Unit) {
        var row by mutableStateOf(rows.keys.first())
        var cards by mutableStateOf<Int?>(null)
        show(tab) { androidx.compose.runtime.key(row) { content(if (refreshing) without else rows.getValue(row)(cards)) } }
        fun assertWaits(step: String) = assertEquals("$row, $step: the remote waits on nothing", FOCUS_WAITS_TAG, focusedTag())
        for (tag in rows.keys) {
            change {
                row = tag
                cards = null
            }
            onThirdCardOf(tag)
            assertOn(3, tag, "to start with")
            change { cards = GONE }
            assertOn(4, tag, "its title gone")
            change { cards = null }
            assertOn(3, tag, "its title back")
            change { refreshing = true }
            assertWaits("the rows gone")
            change { refreshing = false }
            assertOn(3, tag, "the rows back")
            change(ms = 6_000) { loading = true }
            assertWaits("the page loading again")
            change { loading = false }
            assertOn(3, tag, "the page loaded again")
            change { open = false }
            change(ms = 6_000) {
                loading = true
                open = true
            }
            assertWaits("opened again, loading")
            change { loading = false }
            assertOn(3, tag, "opened again, loaded")
            change { open = false }
            change {
                cards = GONE
                open = true
            }
            assertOn(4, tag, "opened again without its title")
        }
    }

    private fun HomeUiState.withCarousel() = copy(carouselHidden = false, hero = this@TvFocusedCardStaysWholeTest.hero)

    @Test
    fun everyRowOfHomeRefreshed() = refreshed(TopLevel.HOME, homeRows, home().copy(isLoading = true)) { TvHomeScreen(it.withCarousel(), HomeActions(), autoAdvance = false) }

    @Test
    fun everyRowOfTheMoviesTabRefreshed() = refreshed(TopLevel.MOVIES, tabRows, VodUiState(title = "Movies", reading = true)) { VodScreen(it, VodActions()) }

    /** A row down the page, all of them gone then back: the page goes down to it again. */
    @Test
    fun aRowDownThePageComesBackIntoView() {
        val full = home().copy(continueWatching = resumed, myList = movies, newMovies = movies, newSeries = movies, trending = movies).withCarousel()
        show(TopLevel.HOME) { TvHomeScreen(if (refreshing) home().copy(isLoading = true).withCarousel() else full, HomeActions(), autoAdvance = false) }
        repeat(12) { if (!focusedIn("shelfTrending")) press(Key.DirectionDown) }
        // Down keeps to the first card of each row.
        assertOn(1, "shelfTrending", "reached with Down")
        repeat(2) { press(Key.DirectionRight) }
        assertOn(3, "shelfTrending", "to start with")
        change { refreshing = true }
        assertEquals(FOCUS_WAITS_TAG, focusedTag())
        change(ms = 2_000) { refreshing = false }
        assertOn(3, "shelfTrending", "the rows back")
    }

    /**
     * "Continue watching" emptied by a refresh with the remote on it: Right then OK never reach the carousel's buttons
     * (Play, My List). A key puts the remote on a card; so does the row not coming back.
     */
    @Test
    fun theCarouselsButtonsNeverTakeTheFocusOfARowThatWent() {
        val pressed = mutableListOf<String>()
        val opened = mutableListOf<String>()
        val actions = HomeActions(onPlay = { pressed += "play" }, onToggleMyList = { pressed += "my list" }, onOpen = { opened += it.title })
        val full = home().copy(continueWatching = resumed, newMovies = movies).withCarousel()
        var state by mutableStateOf(full)
        show(TopLevel.HOME) { TvHomeScreen(state, actions, autoAdvance = false) }
        onThirdCardOf("shelfResumeMovies")
        change { state = full.copy(continueWatching = emptyList(), isLoading = true) }
        assertEquals(FOCUS_WAITS_TAG, focusedTag())
        press(Key.DirectionRight)
        assertOn(1, "shelfNewMovies", "a key pressed while the row is gone")
        press(Key.DirectionCenter)
        assertEquals("OK opens the card it is on", listOf("Example Film 1"), opened)
        // Now the row never comes back, and no key is pressed.
        change { state = full }
        repeat(3) { if (!focusedIn("shelfResumeMovies")) press(Key.DirectionUp) }
        onThirdCardOf("shelfResumeMovies")
        change(ms = 4_000) { state = full.copy(continueWatching = emptyList()) }
        assertOn(1, "shelfNewMovies", "the row not coming back")
        assertEquals("nothing done by the carousel's buttons", emptyList<String>(), pressed)
    }

    /** A new row is added above: Home's are all `tvShelf`s, whose order is asked for; the tabs' `Shelf`s give theirs. */
    @Test
    fun everyRowIsHere() {
        fun tags(file: String, call: Regex) = call.findAll(File("src/main/kotlin/com/markedoe/ondo/ui/$file").readText()).map { it.groupValues[1].replace("\${row.id}", "s1").replace("\${row.category.id}", "m-drama") }.toSet()
        assertEquals(homeRows.keys, tags("tv/TvHomeScreen.kt", Regex("tvShelf\\([^\n]*\"(shelf[^\"]*)\", order = ")))
        assertEquals(tabRows.keys, tags("screens/VodScreens.kt", Regex(" Shelf\\([^\n]*testTag\\(\"(shelf[^\"]*)\"\\)[^\n]*, order = ")))
        val shelves = Regex(" Shelf\\(").findAll(File("src/main/kotlin/com/markedoe/ondo/ui/screens/VodScreens.kt").readText()).count()
        assertEquals("a row of the tabs without its order", tabRows.size, shelves)
    }

    private companion object {
        /** The third card of a row gone ([first]). */
        const val GONE = -1
    }
}
