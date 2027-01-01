package com.markedoe.ondo.ui

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import com.markedoe.ondo.Fixtures
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.core.library.RowOrder
import com.markedoe.ondo.core.model.Channel
import com.markedoe.ondo.core.model.ContentType
import com.markedoe.ondo.core.model.EpgProgram
import com.markedoe.ondo.core.model.MediaCategory
import com.markedoe.ondo.core.model.Movie
import com.markedoe.ondo.ui.components.HeroPage
import com.markedoe.ondo.ui.model.ChannelRow
import com.markedoe.ondo.ui.model.PersonRow
import com.markedoe.ondo.ui.model.ResumeItem
import com.markedoe.ondo.ui.model.ShowcaseItem
import com.markedoe.ondo.ui.model.TitleHeader
import com.markedoe.ondo.ui.screens.BrowseKind
import com.markedoe.ondo.ui.screens.BrowseScreen
import com.markedoe.ondo.ui.screens.BrowseUiState
import com.markedoe.ondo.ui.screens.CategoryRow
import com.markedoe.ondo.ui.screens.CollectionActions
import com.markedoe.ondo.ui.screens.CollectionRow
import com.markedoe.ondo.ui.screens.CollectionScreen
import com.markedoe.ondo.ui.screens.CollectionUiState
import com.markedoe.ondo.ui.screens.DetailActions
import com.markedoe.ondo.ui.screens.GuideActions
import com.markedoe.ondo.ui.screens.GuideRow
import com.markedoe.ondo.ui.screens.GuideScreen
import com.markedoe.ondo.ui.screens.GuideUiState
import com.markedoe.ondo.ui.screens.HomeActions
import com.markedoe.ondo.ui.screens.HomeUiState
import com.markedoe.ondo.ui.screens.LiveActions
import com.markedoe.ondo.ui.screens.LiveScreen
import com.markedoe.ondo.ui.screens.LiveUiState
import com.markedoe.ondo.ui.screens.MyListActions
import com.markedoe.ondo.ui.screens.MyListKind
import com.markedoe.ondo.ui.screens.MyListScreen
import com.markedoe.ondo.ui.screens.MyListUiState
import com.markedoe.ondo.ui.screens.PersonScreen
import com.markedoe.ondo.ui.screens.PersonUiState
import com.markedoe.ondo.ui.screens.PlaylistSummary
import com.markedoe.ondo.ui.screens.PosterGridScreen
import com.markedoe.ondo.ui.screens.SearchUiState
import com.markedoe.ondo.ui.screens.SettingsActions
import com.markedoe.ondo.ui.screens.SettingsUiState
import com.markedoe.ondo.ui.screens.VodActions
import com.markedoe.ondo.ui.screens.VodScreen
import com.markedoe.ondo.ui.screens.VodUiState
import com.markedoe.ondo.ui.theme.OndoTheme
import com.markedoe.ondo.ui.tv.FocusEntry
import com.markedoe.ondo.ui.tv.LocalFocusMemory
import com.markedoe.ondo.ui.tv.LocalTitleHeaders
import com.markedoe.ondo.ui.tv.TelevisionFrame
import com.markedoe.ondo.ui.tv.TitleHeaders
import com.markedoe.ondo.ui.tv.TvHomeScreen
import com.markedoe.ondo.ui.tv.TvMovieDetailScreen
import com.markedoe.ondo.ui.tv.TvNavigationFrame
import com.markedoe.ondo.ui.tv.TvSearchScreen
import com.markedoe.ondo.ui.tv.TvSeriesDetailScreen
import com.markedoe.ondo.ui.tv.TvSettingsScreen
import com.markedoe.ondo.ui.tv.rememberFocusMemory
import com.markedoe.ondo.ui.tv.tvSafeArea
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.markedoe.ondo.core.library.Selections
import com.markedoe.ondo.core.model.Profile
import com.markedoe.ondo.ui.screens.ProfilesActions
import com.markedoe.ondo.ui.screens.ProfilesScreen
import com.markedoe.ondo.ui.screens.SelectionActions
import com.markedoe.ondo.ui.screens.SelectionUiState
import com.markedoe.ondo.ui.tv.TvActionButton
import com.markedoe.ondo.ui.tv.TvSelectionScreen
import com.markedoe.ondo.ui.tv.TvSettingsSection
import com.markedoe.ondo.ui.tv.TvWrappedLines
import com.markedoe.ondo.ui.tv.onAWrappedLine
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * On a TV, Left and Right move along the line the remote is on and stop at its ends, on every page: they never reach
 * another line, nor the top bar (Up does). Each page is walked down; at every stop, Right until it stops, then Left
 * until it stops, the focus staying on the line at each press. The rows are of unequal lengths and the grids' last lines
 * not full, where Compose alone goes on to whatever reaches further that way anywhere on the page. Settings is the one
 * page where a way out of a line leads somewhere: Left (Right in Arabic), to its sections. Every source file with a row or a grid a TV
 * shows is in [surfaces]: a new one is added there, with its walk here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
class TvLeftAndRightEverySurfaceTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @After
    fun forget() = UiMappers.forgetCatalogue()

    private fun movie(id: String, name: String) = ShowcaseItem.MovieItem(
        Movie(id = id, name = name, categoryId = "m-drama", streamUrl = "https://example.com/movie/$id.mp4", rating = 7.0, year = 2024, addedAt = 1_700_000_000L),
    )

    /** Not a multiple of any number of columns the grids have: their last line is not full. */
    private val movies = (1..13).map { movie("$it", "Example Film $it") }

    private val channels = (1..30).map {
        ChannelRow(Channel(id = "c$it", name = "Example Channel $it", categoryId = "news", streamUrl = "https://example.com/live/c$it.m3u8"), nowTitle = "Morning News", nowProgress = 0.3f, nextTitle = "Weather")
    }

    private val people = (1..8).map { PersonRow("Ann Example $it") }

    private object Headers : TitleHeaders {
        override fun header(item: ShowcaseItem): Flow<TitleHeader> = flowOf(TitleHeader(item, genres = listOf("Drama"), tmdbRating = "7.2"))

        override suspend fun load(item: ShowcaseItem) = Unit
    }

    /** [content] as the app shows it on a TV: under the top bar ([bar]), clear of the screen's edges ([margins], [tab]). */
    private fun show(tab: TopLevel = TopLevel.HOME, bar: Boolean = true, margins: Boolean = false, direction: LayoutDirection = LayoutDirection.Ltr, content: @Composable () -> Unit) {
        var inputModes: InputModeManager? = null
        compose.setContent {
            inputModes = LocalInputModeManager.current
            OndoTheme {
                TelevisionFrame {
                    TvNavigationFrame(tab, showBar = bar, onSelect = {}, onSearch = {}, onSettings = {}) {
                        CompositionLocalProvider(LocalFocusMemory provides rememberFocusMemory(), LocalTitleHeaders provides Headers, LocalLayoutDirection provides direction) {
                            FocusEntry(if (margins) Modifier.tvSafeArea(tab = bar) else Modifier) { content() }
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

    private fun press(key: Key) {
        compose.onAllNodes(isFocused()).onLast().performKeyInput { pressKey(key) }
        advance(600)
    }

    private fun focused(step: String): SemanticsNode =
        compose.onAllNodes(isFocused()).fetchSemanticsNodes().lastOrNull() ?: throw AssertionError("$step: nothing has the focus")

    private fun name(node: SemanticsNode): String = node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
        ?: node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }
        ?: node.config.getOrNull(SemanticsProperties.TestTag).orEmpty()

    private fun place(node: SemanticsNode): Rect {
        val coordinates = node.layoutInfo.coordinates
        return coordinates.findRootCoordinates().localBoundingBoxOf(coordinates, clipBounds = false)
    }

    private fun within(tag: String) = hasAnyAncestor(hasTestTag(tag))

    private fun focusedIn(rows: SemanticsMatcher) = compose.onAllNodes(isFocused() and rows).fetchSemanticsNodes().isNotEmpty()

    /** [key] until the focus no longer moves, on the same line at each press and never in the top bar. */
    private fun alongTheLine(key: Key, step: String) {
        repeat(MOST_ALONG_A_LINE) {
            val before = focused(step)
            val from = place(before)
            val was = name(before)
            press(key)
            val after = focused(step)
            assertTrue("$step, from $was: ${name(after)}, in the top bar", !focusedIn(within("topBar")))
            if (after.id == before.id) return
            val to = place(after)
            assertTrue("$step, from $was ($from): ${name(after)}, on another line ($to)", to.top < from.bottom && to.bottom > from.top)
        }
    }

    /** From where the focus is, [downs] times Down; at each stop, Right to the line's end and Left to its start. */
    private fun walk(page: String, downs: Int) {
        for (stop in 0..downs) {
            if (stop > 0) press(Key.DirectionDown)
            alongTheLine(Key.DirectionRight, "$page, $stop down, Right")
            alongTheLine(Key.DirectionLeft, "$page, $stop down, Left")
        }
    }

    private fun startOn(title: String, rows: String) {
        compose.onAllNodes(hasContentDescription(title) and within(rows)).onFirst().requestFocus()
        advance(1_000)
    }

    /** The files with a row or a grid a TV shows, and the pages walked here for each. */
    private val surfaces = mapOf(
        "ui/tv/TvHomeScreen.kt" to "Home",
        "ui/screens/VodScreens.kt" to "Movies, a category's grid",
        "ui/screens/LiveScreen.kt" to "Live TV",
        "ui/screens/MyListScreen.kt" to "My List, each kind",
        "ui/screens/BrowseScreen.kt" to "a genre's titles",
        "ui/screens/PersonScreen.kt" to "a person's page",
        "ui/screens/CollectionScreens.kt" to "a collection",
        "ui/tv/TvDetailScreens.kt" to "a movie's page, a series' page",
        "ui/tv/TvSearchScreen.kt" to "Search",
        "ui/tv/TvSelectionScreen.kt" to "a selection",
        "ui/screens/ProfileScreens.kt" to "the profiles",
    )

    /** Where rows are defined, a phone's own screens (a TV has its own of these), or the player (its own tests). */
    private val notAPage = setOf(
        "ui/components/Shelves.kt",
        "ui/tv/TvDesign.kt",
        "ui/screens/DetailScreens.kt",
        "ui/screens/HomeScreen.kt",
        "ui/screens/SearchScreen.kt",
        "player/TvEpisodeRow.kt",
    )

    @Test
    fun everySurfaceWithARowOrAGridIsWalked() {
        val root = File("src/main/kotlin/com/markedoe/ondo")
        val rows = Regex("""(?<![A-Za-z])(LazyRow|LazyVerticalGrid|LazyHorizontalGrid|tvShelf|Shelf|TvWrappedLines)\(""")
        val found = root.walkTopDown().filter { it.isFile && it.extension == "kt" && rows.containsMatchIn(it.readText()) }
            .map { it.relativeTo(root).invariantSeparatorsPath }.filter { it !in notAPage }.toSet()
        assertEquals("a surface with rows or a grid is added to `surfaces`, with its walk", surfaces.keys, found)
        val wrapped = File(root, "ui/tv").walkTopDown().filter { it.extension == "kt" && Regex("(?<![A-Za-z])FlowRow\\(").containsMatchIn(it.readText()) }.map { it.name }.toList()
        assertEquals("a wrapped group of the TV's pages is a TvWrappedLines", listOf("TvDesign.kt"), wrapped)
    }

    /** Nothing takes the focus beside the channels: Right and Left leave it where it is, at the top and further down. */
    @Test
    fun liveTv() {
        val categories = (1..3).map { MediaCategory("l-c$it", "Category $it", ContentType.LIVE) }
        show(TopLevel.LIVE, margins = true) { LiveScreen(LiveUiState(categories = categories, channels = channels), LiveActions()) }
        for (channel in listOf(1, 11)) {
            assertEquals("the channel the remote is on", true, name(focused("Live TV")).contains("Example Channel $channel"))
            val there = focused("Live TV").id
            for (key in listOf(Key.DirectionRight, Key.DirectionRight, Key.DirectionLeft)) {
                press(key)
                assertEquals("channel $channel: ${name(focused("Live TV"))} has the focus", there, focused("Live TV").id)
            }
            if (channel == 1) repeat(10) { press(Key.DirectionDown) }
        }
        repeat(11) { if (!focusedIn(within("liveChips"))) press(Key.DirectionUp) }
        assertTrue("Up reaches the choices", focusedIn(within("liveChips")))
        walk("Live TV's choices", downs = 0)
    }

    @Test
    fun theGuide() {
        val hour = 3_600_000L
        val start = Fixtures.NOW / hour * hour
        val rows = listOf(3, 8, 2, 8).mapIndexed { index, count ->
            val channel = channels[index].channel
            GuideRow(channel, (0 until count).map { EpgProgram(channel.id, start + it * hour, start + (it + 1) * hour, "Show $index-$it") })
        }
        val state = GuideUiState(rows = rows, total = rows.size, start = start, end = start + 8 * hour, now = start + 600_000, hasGuide = true)
        show(bar = false, margins = true) { GuideScreen(state, GuideActions()) }
        walk("the guide", downs = 3)
        compose.onNodeWithTag("reminders").requestFocus()
        advance(600)
        walk("the guide's own buttons", downs = 0)
    }

    private fun myList(kind: MyListKind) = show(TopLevel.MY_LIST, margins = true) {
        val state = MyListUiState(movies = movies, channels = channels.take(5), people = people, collections = (1..3).map { CollectionRow("k$it", "Example Collection $it", it) })
        MyListScreen(state, kind, MyListActions())
    }

    @Test
    fun myListsMovies() {
        myList(MyListKind.MOVIES)
        walk("My List's movies", downs = 5)
    }

    @Test
    fun myListsChannels() {
        myList(MyListKind.CHANNELS)
        walk("My List's channels", downs = 5)
    }

    @Test
    fun myListsPeople() {
        myList(MyListKind.PEOPLE)
        walk("My List's people", downs = 3)
    }

    @Test
    fun myListsCollections() {
        myList(MyListKind.COLLECTIONS)
        walk("My List's collections", downs = 4)
    }

    @Test
    fun home() {
        val state = HomeUiState(
            playlistName = "Example Playlist",
            hero = listOf(HeroPage(movies[0], meta = "Movie · 2024", inMyList = false, resumable = false)),
            continueWatching = movies.take(6).map { ResumeItem("resume:${it.key}", it.title, subtitle = "2024", imageUrl = null, progress = 0.4f, minutesLeft = 7) },
            newMovies = movies.take(2),
            trending = movies.take(7),
            channels = channels.take(3),
            hasVod = true,
        )
        show { TvHomeScreen(state, HomeActions(), autoAdvance = false) }
        // The carousel, then Continue watching, New movies, Trending and the channels: Left on a row's first card stays there.
        walk("Home", downs = 4)
    }

    @Test
    fun theMoviesTab() {
        val rows = listOf(2, 7, 1).mapIndexed { index, count ->
            CategoryRow(MediaCategory("m-c$index", "Category $index", ContentType.MOVIE), (1..count).map { movie("$index-$it", "Example Film $index-$it") })
        }
        show(TopLevel.MOVIES) { VodScreen(VodUiState(title = "Movies", categories = rows.map { it.category }, rows = rows), VodActions()) }
        walk("the Movies tab", downs = 3)
    }

    @Test
    fun aCategorysGrid() {
        show(TopLevel.MOVIES) { PosterGridScreen("Drama", movies, filter = "", onFilter = {}, onOpen = {}, onBack = {}) }
        walk("a category's grid", downs = 3)
        repeat(4) { if (!focusedIn(hasTestTag("sortChip"))) press(Key.DirectionUp) }
        walk("a category's sort chips", downs = 0)
    }

    @Test
    fun aGenresTitles() {
        show { BrowseScreen(BrowseUiState(BrowseKind.GENRE, "Mystery", movies = movies), onOpen = {}, onFestival = {}, onBack = {}) }
        walk("a genre's titles", downs = 3)
    }

    @Test
    fun aPersonsPage() {
        show(bar = false, margins = true) { PersonScreen(PersonUiState("Ann Example", movies = movies, searchedOnline = true), onOpen = {}, onBack = {}) }
        walk("a person's page", downs = 5)
    }

    @Test
    fun aCollection() {
        val state = CollectionUiState("k1", "Example Collection", movies = movies, channels = channels.take(2), people = people.take(3), canShare = true)
        show(bar = false, margins = true) { CollectionScreen(state, CollectionActions()) }
        walk("a collection", downs = 8)
    }

    @Test
    fun aMoviesPage() {
        val state = UiMappers.movieDetail(Fixtures.state(), Fixtures.glassCity).copy(similar = movies.take(4))
        show(bar = false) { TvMovieDetailScreen(state, DetailActions()) }
        walk("a movie's page", downs = 6)
    }

    /**
     * Up from any version's chip goes to Play (Resume), on a film's page and a series': from the last chip it went to the
     * trailer's button, the one nearest above it. The rest of the buttons stay within reach, Left and Right.
     */
    @Test
    fun upFromTheVersionsGoesToPlay() {
        fun chips(ids: List<String>) = ids.mapIndexed { i, id -> com.markedoe.ondo.ui.screens.VersionChip(id, "Example version number $i", plays = id, members = listOf(id)) }
        val chips = chips(listOf(Fixtures.glassCity.id, "v2", "v3", "v4"))
        val film = UiMappers.movieDetail(Fixtures.state(), Fixtures.glassCity).copy(trailer = "dQw4w9WgXcQ", versions = chips)
        val series = UiMappers.seriesDetail(Fixtures.state(), Fixtures.harborLights, null, null).let { it.copy(trailer = "dQw4w9WgXcQ", versions = chips(listOf(it.item.series.id, "v2", "v3", "v4"))) }
        val shown = androidx.compose.runtime.mutableStateOf(0)
        show(bar = false) { if (shown.value == 0) TvMovieDetailScreen(film, DetailActions()) else TvSeriesDetailScreen(series, DetailActions()) }
        for (page in 0..1) {
            shown.value = page
            advance(1_000)
            for (rights in 0..3) {
                repeat(6) { if (!focusedIn(hasTestTag("detailPlay"))) press(Key.DirectionUp) }
                repeat(3) { if (!focusedIn(within("versions"))) press(Key.DirectionDown) }
                repeat(rights) { press(Key.DirectionRight) }
                assertTrue("page $page, $rights to the right: ${name(focused("the chips"))}", focusedIn(within("versions")))
                press(Key.DirectionUp)
                assertTrue("page $page, Up from chip $rights: ${name(focused("the buttons"))}", focusedIn(hasTestTag("detailPlay")))
            }
            repeat(6) { press(Key.DirectionRight) }
            assertTrue("page $page, the trailer's button by Right", focusedIn(hasTestTag("detailTrailer")))
        }
    }

    /** Lines of unequal lengths in one group: the end of the short one does not lead to the long one's. */
    @Test
    fun aGroupOnSeveralLines() {
        show(bar = false) {
            TvWrappedLines(Modifier.padding(100.dp).width(500.dp)) {
                // Two short ones, a long line, three short ones, a short last one.
                listOf(150, 150, 400, 150, 150, 150, 100).forEachIndexed { index, width ->
                    TvActionButton(onClick = {}, modifier = Modifier.onAWrappedLine().width(width.dp).testTag("wrapped-$index")) {}
                }
            }
        }
        compose.onNodeWithTag("wrapped-0").requestFocus()
        advance(600)
        walk("a wrapped group", downs = 3)
        assertEquals("Down went through every line", "wrapped-6", name(focused("a wrapped group")))
        // Within a line, Left and Right move along it.
        compose.onNodeWithTag("wrapped-3").requestFocus()
        advance(600)
        press(Key.DirectionRight)
        assertEquals("wrapped-4", name(focused("a wrapped group")))
        press(Key.DirectionLeft)
        assertEquals("wrapped-3", name(focused("a wrapped group")))
    }

    @Test
    fun aSelection() {
        val choices = SelectionChoices(
            genres = listOf("action", "adventure", "animation", "comedy", "crime", "documentary", "drama", "family", "history", "horror", "mystery").map { Selections.GENRE + it to "Example genre $it" },
            decades = listOf(2020, 2010, 2000),
        )
        val state = SelectionUiState("s1", "Example Selection", emptyList(), false, listOf(RowOrder.MOVIES), choices)
        show(bar = false) { TvSelectionScreen(state, SelectionActions()) }
        walk("a selection", downs = 9)
    }

    @Test
    fun theProfiles() {
        val profiles = (1..9).map { Profile("p$it", "Example $it") }
        show(bar = false) { ProfilesScreen(profiles, profiles[0], launchProfileId = null, whoIsWatching = false, actions = ProfilesActions()) }
        walk("the profiles", downs = 3)
    }

    @Test
    fun aSeriesPage() {
        show(bar = false) { TvSeriesDetailScreen(UiMappers.seriesDetail(Fixtures.state(), Fixtures.harborLights, null, null), DetailActions()) }
        walk("a series' page", downs = 6)
    }

    @Test
    fun search() {
        val state = SearchUiState(query = "example", movies = movies.take(2), channels = channels.take(7), people = people.map { it.name })
        show(bar = false, margins = true) { TvSearchScreen(state, onQuery = {}, onOpen = {}, onPlayChannel = {}, onFilters = {}, onPerson = {}) }
        startOn("Example Film 1", "searchMovies")
        walk("Search", downs = 2)
    }

    /** Settings: Right stops at the end of a playlist's buttons; Left goes along them, then to the sections. */
    @Test
    fun settings() = settings(LayoutDirection.Ltr, toTheEnd = Key.DirectionRight, toTheSections = Key.DirectionLeft)

    /** In Arabic, the sections are on the right: the other way round. */
    @Test
    fun settingsFromRightToLeft() = settings(LayoutDirection.Rtl, toTheEnd = Key.DirectionLeft, toTheSections = Key.DirectionRight)

    private fun settings(direction: LayoutDirection, toTheEnd: Key, toTheSections: Key) {
        val playlists = listOf(PlaylistSummary("p1", "Example One", "example.com", active = true), PlaylistSummary("p2", "Example Two", "example.com", active = false))
        show(bar = false, direction = direction) { TvSettingsScreen(SettingsUiState(playlists = playlists, hasTmdbToken = true), SettingsActions()) }
        fun section() = focused("Settings").config.getOrNull(SemanticsProperties.TestTag)
        fun backToTheSections(from: String, expected: String) {
            repeat(MOST_ALONG_A_LINE) { if (focusedIn(within("settingsPane"))) press(toTheSections) }
            assertEquals("$from, back to the sections", expected, section())
        }
        press(toTheEnd)
        assertTrue("$toTheEnd goes into the part shown", focusedIn(within("settingsPane")))
        repeat(4) { stop ->
            if (stop > 0) press(Key.DirectionDown)
            alongTheLine(toTheEnd, "Settings, $stop down, to the end")
        }
        backToTheSections("a playlist's buttons", "settingsPlaylists")
        // TMDb's buttons, in the catalogue's part.
        repeat(TvSettingsSection.entries.size) { if (section() != "settingsCatalogue") press(Key.DirectionDown) }
        assertEquals("settingsCatalogue", section())
        press(toTheEnd)
        repeat(16) { if (!focusedIn(hasTestTag("tmdbRemove"))) press(Key.DirectionDown) }
        assertTrue("Down reaches TMDb's buttons", focusedIn(hasTestTag("tmdbRemove")))
        alongTheLine(toTheEnd, "Settings, TMDb's buttons, to the end")
        backToTheSections("TMDb's buttons", "settingsCatalogue")
    }

    private companion object {
        /** More than any line here has. */
        const val MOST_ALONG_A_LINE = 16
    }
}
