package com.markedoe.ondo.ui

import androidx.lifecycle.viewModelScope
import com.markedoe.ondo.Fixtures
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.core.library.InMemoryMetadataStore
import com.markedoe.ondo.core.library.MetadataStore
import com.markedoe.ondo.core.library.TitleKeys
import com.markedoe.ondo.core.model.ContentType
import com.markedoe.ondo.core.model.MediaCategory
import com.markedoe.ondo.core.model.Movie
import com.markedoe.ondo.data.AppStore
import com.markedoe.ondo.data.FakeHttp
import com.markedoe.ondo.data.Favorite
import com.markedoe.ondo.data.ItemKind
import com.markedoe.ondo.data.LibraryState
import com.markedoe.ondo.data.NewTitles
import com.markedoe.ondo.data.OndoRepository
import com.markedoe.ondo.data.Showcase
import com.markedoe.ondo.data.pathFromStatics
import com.markedoe.ondo.data.pathTo
import com.markedoe.ondo.ui.model.ShowcaseItem
import com.markedoe.ondo.ui.screens.HomeUiState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * What a refresh and the player do to what the screens made of a catalogue: the same playlist again makes nothing again, a
 * changed one leaves nothing of the catalogue before it in memory, and none of this work runs under the player.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CatalogueReplacedTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val folder = TemporaryFolder()

    private val list = "http://provider.example.com/list.m3u"
    private val models = mutableListOf<OndoViewModel>()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        UiMappers.forgetCatalogue()
    }

    @After
    fun tearDown() {
        models.forEach { it.viewModelScope.cancel() }
        Dispatchers.resetMain()
        UiMappers.forgetCatalogue()
    }

    private fun playlist(films: Int, vararg more: String) = buildString {
        appendLine("#EXTM3U")
        appendLine("""#EXTINF:-1 group-title="News",News""")
        appendLine("http://provider.example.com/live/news.ts")
        for (film in List(films) { "Quiet Water $it" } + more) {
            appendLine("""#EXTINF:5400 group-title="Movies | Drama",$film (2021)""")
            appendLine("http://provider.example.com/movie/${film.replace(' ', '-')}.mp4")
        }
        appendLine("""#EXTINF:1400 group-title="Series | Drama",Harbor Lights S01E01""")
        appendLine("http://provider.example.com/series/1.mp4")
    }

    private fun TestScope.repository(answers: Map<String, String>, metadata: MetadataStore = InMemoryMetadataStore(), work: CoroutineDispatcher? = null): OndoRepository {
        val test = work ?: StandardTestDispatcher(testScheduler)
        return OndoRepository(AppStore(folder.root), FakeHttp(answers), backgroundScope, io = test, parsing = test, guideWork = test, guideFiles = test, matching = test, metadata = metadata)
    }

    private fun TestScope.viewModel(repository: OndoRepository, computation: CoroutineDispatcher = StandardTestDispatcher(testScheduler)) =
        OndoViewModel(repository, Labels(), computation = computation, minutes = flowOf(System.currentTimeMillis())).also { models += it }

    private fun TestScope.pass(ms: Long) {
        testScheduler.advanceTimeBy(ms)
        testScheduler.runCurrent()
    }

    private fun OndoViewModel.work() = listOf(
        "films grouped" to CatalogueTitles.filmGroupings.get(), "series grouped" to CatalogueTitles.seriesGroupings.get(), "awards matched" to MovieAwards.matches,
        "titles read" to TitleKeys.reads.toInt(), "Home" to homeComputations.get(), "Movies" to moviesComputations.get(), "Series" to seriesComputations.get(),
        "shelves" to UiMappers.shelvesMade.get(), "new titles" to NewTitles.made.get(),
    )

    @Test
    fun theSamePlaylistAgainMakesNothingAgainAndAChangedOneHoldsNothingOfTheOneBefore() = runTest {
        val answers = mutableMapOf(list to playlist(50))
        val repository = repository(answers)
        val viewModel = viewModel(repository)
        for (screen in listOf(viewModel.home, viewModel.movies, viewModel.series, viewModel.search, viewModel.posterScores, viewModel.live, viewModel.myList)) {
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { screen.collect {} }
        }
        testScheduler.runCurrent()
        repository.addPlaylist("Home", list)
        pass(60_000)
        val before = repository.state.value.content
        assertEquals(50, before.movies.size)
        assertNotNull(viewModel.home.value)

        val made = viewModel.work()
        repository.refresh()
        pass(60_000)
        assertSame("the same playlist", before, repository.state.value.content)
        // Home and the tabs say that it is updating, and when it was: from what they were made of, not anew.
        val names = setOf("Home", "Movies", "Series")
        assertEquals("made again for the same playlist", made.filter { it.first !in names }, viewModel.work().filter { it.first !in names })

        answers[list] = playlist(50, "Harbor Lights Film")
        repository.refresh()
        pass(60_000)
        assertNotSame(before, repository.state.value.content)
        assertEquals(51, viewModel.movies.value?.allCount)
        val types = listOf(
            UiMappers::class.java, UiMappers.SearchIndex::class.java, CategoryFilter::class.java, MovieAwards::class.java, CatalogueTitles::class.java,
            NewTitles::class.java, SelectionRows::class.java,
        )
        for ((what, target) in listOf("catalogue" to before, "movies" to before.movies)) {
            assertNull("the $what before the refresh, held by the repository", pathTo(target, from = repository))
            assertNull("the $what before the refresh, held by the screens", pathTo(target, from = viewModel))
            for (type in types) assertNull("the $what before the refresh, held by ${type.simpleName}", pathFromStatics(target, type))
        }
    }

    /** The player opens as a catalogue arrives: its titles, awards, Home and tabs wait for it to close, then come once. */
    @Test
    fun nothingIsMadeOfACatalogueUnderThePlayer() = runTest {
        repository(mapOf(list to playlist(50))).let { first ->
            first.bootstrap()
            testScheduler.runCurrent()
            first.addPlaylist("Home", list)
            testScheduler.runCurrent()
        }
        val repository = repository(mapOf(list to playlist(50)))
        val viewModel = viewModel(repository)
        repository.playerOpened()
        repository.playerPlaying(true)
        val made = viewModel.work()
        pass(3_600_000)
        assertEquals(50, repository.state.value.content.movies.size)
        assertEquals("made under the player", made, viewModel.work())

        repository.playerClosed()
        // Nor before a while: the return to the screen comes first.
        pass(OndoRepository.REFRESH_AFTER_PLAYBACK_MS - 1_000)
        assertEquals("made just after the player", made, viewModel.work())
        pass(60_000)
        assertEquals("the films grouped once", made.toMap().getValue("films grouped") + 1, CatalogueTitles.filmGroupings.get())
        assertTrue(MovieAwards.isPrepared(repository.state.value.content, repository.state.value.awards))
    }

    /** It opens while a large catalogue's titles are read, on other threads as in the app: the reading stops on the way. */
    @Test
    fun theTitlesBeingReadStopAsThePlayerOpens() = runTest {
        val repository = repository(mapOf(list to playlist(60_000)), work = Dispatchers.Default)
        val viewModel = viewModel(repository, Dispatchers.Default)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.home.collect {} }.let { home ->
            testScheduler.runCurrent()
            val before = CatalogueTitles.filmGroupings.get()
            // As soon as the catalogue is there: Home leaves the screen, the player opens.
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                repository.state.first { it.content.movies.isNotEmpty() }
                repository.playerOpened()
                // Without this its idle half hour could pass: the test's clock runs ahead of the other threads.
                repository.playerPlaying(true)
                home.cancel()
            }
            repository.addPlaylist("Home", list)
            assertEquals(60_000, repository.state.value.content.movies.size)
            repeat(20) { testScheduler.runCurrent(); Thread.sleep(100) }
            assertEquals("grouped under the player", before, CatalogueTitles.filmGroupings.get())
            assertNull(CatalogueTitles.filmsIfReady(repository.state.value.content.movies))
        }
    }

    /** Search's index, a text for each title, goes as the player opens; the versions stay. */
    @Test
    fun theSearchIndexGoesAsThePlayerOpens() = runTest {
        val repository = repository(mapOf(list to playlist(50)))
        val viewModel = viewModel(repository)
        val search = launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.search.collect {} }
        testScheduler.runCurrent()
        repository.addPlaylist("Home", list)
        pass(60_000)
        viewModel.setQuery("water")
        pass(5_000)
        assertTrue(viewModel.search.value.movies.isNotEmpty())
        val content = repository.state.value.content
        val index = UiMappers.SearchIndex.of(repository.state.value)
        search.cancel()
        repository.playerOpened()
        pass(1_000)
        assertNull(pathFromStatics(index, UiMappers.SearchIndex::class.java))
        assertNull("held by the screen under the player", pathTo(index, from = viewModel))
        assertNotNull(CatalogueTitles.filmsIfReady(content.movies))
        assertTrue("the results stay on the screen behind", viewModel.search.value.movies.isNotEmpty())
    }

    /** Home as a viewer finds it: whole behind the player, on the return, and as a refreshed catalogue takes its place. */
    @Test
    fun homeIsWholeOnTheReturnFromThePlayerAndUnderARefresh() = runTest {
        val answers = mutableMapOf(list to playlist(50))
        val metadata = InMemoryMetadataStore()
        val repository = repository(answers, metadata)
        repository.addPlaylist("Home", list)
        val content = repository.state.value.content
        metadata.save(Fixtures.released(content, System.currentTimeMillis()).values.toList())
        val viewModel = viewModel(repository)
        val homes = mutableListOf<HomeUiState?>()
        fun show() = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.home.collect { homes += it } }
        val shown = show()
        pass(60_000)
        assertTrue("a carousel", homes.last()?.hero?.isNotEmpty() == true)
        val carousel = homes.last()?.hero?.map { it.item.key }

        homes.clear()
        val film = content.movies.first()
        repository.playbackStarted("film")
        shown.cancel()
        repository.toggleFavorite(ItemKind.MOVIE, film.id, film.name, null)
        pass(3_600_000)
        repository.playerClosed()
        val before = viewModel.homeComputations.get()
        val shownAgain = show()
        pass(20_000)
        assertTrue("whole at once and since: ${homes.map { it?.hero?.size to it?.pending }}", homes.isNotEmpty() && homes.all { it != null && it.pending == null && it.hero.map { page -> page.item.key } == carousel })
        assertEquals("what changed meanwhile", listOf("m-" + film.id), homes.last()?.myList?.map { it.key })
        assertEquals("worked out once", before + 1, viewModel.homeComputations.get())
        pass(60_000)

        homes.clear()
        answers[list] = playlist(50, "Harbor Lights Film")
        repository.refresh()
        pass(60_000)
        assertNotSame(content, repository.state.value.content)
        assertTrue("whole under the refresh: ${homes.map { it?.hero?.size to it?.pending }}", homes.isNotEmpty() && homes.all { it != null && it.pending == null && it.hero.isNotEmpty() })
        assertEquals("with the new title", 51, repository.state.value.content.movies.size)
        shownAgain.cancel()
    }

    /** The viewer's progress and My List change the tabs' rows of their own, not the shelves nor the new titles. */
    @Test
    fun whatTheViewerDoesMakesNoShelfAgain() {
        val state = Fixtures.state()
        for (series in listOf(false, true)) UiMappers.vod(state, series, title = "", now = Fixtures.NOW)
        val shelves = UiMappers.shelvesMade.get()
        val rows = NewTitles.made.get()
        val film = state.content.movies.first()
        val other = state.copy(library = LibraryState(favorites = listOf(Favorite(Fixtures.PLAYLIST_ID, ItemKind.MOVIE, film.id, film.name, null, 1))))
        for (series in listOf(false, true)) UiMappers.vod(other, series, title = "", now = Fixtures.NOW)
        assertEquals(shelves, UiMappers.shelvesMade.get())
        assertEquals(rows, NewTitles.made.get())
        // A category hidden does.
        val category = film.categoryId
        val hidden = state.copy(library = LibraryState(hiddenCategories = setOf("${Fixtures.PLAYLIST_ID}|$category")))
        assertTrue(UiMappers.vod(hidden, false, title = "", now = Fixtures.NOW).rows.none { it.category.id == category })
        assertEquals(shelves + 1, UiMappers.shelvesMade.get())
    }

    /** The shelves made in one pass are those of the whole lists grouped by category, each film once, the carousel likewise. */
    @Test
    fun theShelvesAndTheCarouselAreThoseOfTheWholeLists() {
        val random = kotlin.random.Random(7)
        val categories = List(12) { MediaCategory("c$it", "Movies $it", ContentType.MOVIE) }
        val movies = List(3_000) {
            val film = random.nextInt(900)
            Movie(
                "m$it", "Quiet Water $film (${2015 + film % 12})" + if (random.nextBoolean()) " 4K" else "", categoryId = categories[random.nextInt(12)].id,
                streamUrl = "http://provider.example.com/movie/$it.mp4", year = 2015 + film % 12, addedAt = random.nextLong(1_000).takeIf { random.nextInt(9) > 0 },
            )
        }
        val content = Fixtures.content.copy(movies = movies, movieCategories = categories)
        val library = LibraryState(hiddenCategories = setOf("${Fixtures.PLAYLIST_ID}|c3"))
        for (grouped in listOf(true, false)) {
            val state = Fixtures.state(library, content).let { it.copy(settings = it.settings.copy(groupVersions = grouped)) }
            val films = UiMappers.films(state)
            assertEquals(grouped, films.isGrouped)
            val shown = movies.filter { it.categoryId != "c3" }
            val tab = UiMappers.vod(state, series = false, title = "", now = Fixtures.NOW)
            for (category in categories) {
                val expected = films.distinct(shown.filter { it.categoryId == category.id }).take(20).map { "m-" + it.id }
                assertEquals(category.id, expected, tab.rows.firstOrNull { it.category.id == category.id }?.items.orEmpty().map { it.key })
            }
            assertEquals(films.distinct(shown).size, tab.allCount)
            assertEquals(UiMappers.latest(films.distinct(shown), 20) { it.addedAt }.map { "m-" + it.id }, tab.all.map { it.key })

            val today = java.time.Instant.ofEpochMilli(Fixtures.NOW).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
            // The carousel looks only at the titles something dates: the same as looking at each.
            val kept = Fixtures.released(content).filterKeys { it.hashCode() % 3 == 0 }
            val dates = movies.filter { it.id.hashCode() % 7 == 0 }.associate { it.id to today.minusDays(it.id.length.toLong()).toString() }
            fun carousel(detailed: Set<String>?) = Showcase(
                content, library, Fixtures.PLAYLIST_ID, setOf("c3"), films = films, kept = kept, detailedMovies = detailed, detailedSeries = detailed?.let { emptySet() },
                providerRelease = { item -> (item as? ShowcaseItem.MovieItem)?.let { dates[it.movie.id] } },
            ).heroItems(Fixtures.NOW).map { it.key }
            assertTrue(carousel(null).isNotEmpty())
            assertEquals(carousel(null), carousel(dates.keys))
        }
    }
}
