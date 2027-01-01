package com.markedoe.ondo.ui

import app.cash.turbine.test
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.core.library.InMemoryMetadataStore
import com.markedoe.ondo.core.library.TmdbRating
import com.markedoe.ondo.core.library.VersionWords
import com.markedoe.ondo.core.playback.AlternateSource
import com.markedoe.ondo.core.model.ContentType
import com.markedoe.ondo.core.model.MediaCategory
import com.markedoe.ondo.core.model.PlaylistContent
import com.markedoe.ondo.core.model.Series
import com.markedoe.ondo.core.net.HttpClient
import com.markedoe.ondo.core.net.HttpException
import com.markedoe.ondo.data.AppSettings
import com.markedoe.ondo.data.AppStore
import com.markedoe.ondo.data.FakeHttp
import com.markedoe.ondo.data.OndoRepository
import com.markedoe.ondo.data.PosterSort
import com.markedoe.ondo.data.SavedPlaylist
import com.markedoe.ondo.data.TmdbCheck
import com.markedoe.ondo.ui.components.HeroPage
import com.markedoe.ondo.ui.model.ShowcaseItem
import com.markedoe.ondo.ui.screens.HomeUiState
import com.markedoe.ondo.ui.screens.PlaylistForm
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A provider's server answering series details, once [gate] opens; it counts the requests and how many run at once. */
private class Panel(private val gate: CompletableDeferred<Unit>? = null) : HttpClient {
    val seriesRequests = mutableListOf<String>()
    var mostAtOnce = 0
    private var running = 0

    override suspend fun get(url: String, headers: Map<String, String>): ByteArray {
        if ("get_series_info" !in url) throw HttpException.BadStatus(404)
        seriesRequests += url
        running++
        mostAtOnce = maxOf(mostAtOnce, running)
        try {
            gate?.await()
            yield()
        } finally {
            running--
        }
        return """{"info":{"name":"Show"},"episodes":{"1":[{"id":"101","episode_num":1,"title":"Pilot","container_extension":"mp4"}]}}""".encodeToByteArray()
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class OndoViewModelTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val folder = TemporaryFolder()

    private val list = "http://provider.example.com/list.m3u"
    private val catalogue = """
        #EXTM3U
        #EXTINF:-1 tvg-id="news.test" group-title="News",Test News
        http://provider.example.com/news.m3u8
        #EXTINF:6000 group-title="Movies | Drama",Long Road (2025)
        http://provider.example.com/road.mp4
        #EXTINF:2700 group-title="Series | Drama",Harbor (2025) S01E01
        http://provider.example.com/h101.mp4
    """.trimIndent()

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    /**
     * The view models of a test, every one: their work is stopped before the test's main dispatcher goes. One left running
     * kept a search debounce on a real timer, which fired into a later test after the main dispatcher was reset.
     */
    private val models = mutableListOf<OndoViewModel>()

    private fun track(model: OndoViewModel) = model.also { models += it }

    @After
    fun tearDown() {
        models.forEach { it.viewModelScope.cancel() }
        Dispatchers.resetMain()
    }

    /** Runs what is due now, the repository's work in [TestScope.backgroundScope] too (which advanceUntilIdle leaves). */
    private fun TestScope.settle() = repeat(20) { testScheduler.runCurrent() }

    /** Settles until [done], for work that also crosses real threads (the store's files): ten seconds at most. */
    private fun TestScope.settleUntil(done: () -> Boolean) {
        repeat(1_000) {
            if (done()) return
            settle()
            Thread.sleep(10)
        }
    }

    /** A view model of the playlist [list] not added yet, once the saved state is read ([readyViewModel]). */
    private suspend fun TestScope.viewModel(): OndoViewModel {
        val http = FakeHttp(mapOf(list to catalogue))
        val repository = OndoRepository(AppStore(folder.root), http, backgroundScope, io = StandardTestDispatcher(testScheduler), matching = Dispatchers.Unconfined)
        return track(readyViewModel(repository))
    }

    /** A provider's playlist of six series, saved earlier (restored without downloading). */
    private fun TestScope.providerViewModel(panel: Panel): OndoViewModel {
        val store = AppStore(folder.root)
        val shows = MediaCategory("s-shows", "Shows", ContentType.SERIES)
        store.savePlaylists(listOf(SavedPlaylist("x1", "Panel", "http://panel.example.com", username = "viewer", password = "example")))
        store.saveSettings(AppSettings(activePlaylistId = "x1"))
        store.saveContent(
            "x1",
            PlaylistContent(
                series = (1..6).map { Series(id = "$it", name = "Show $it", categoryId = shows.id, year = 2025, xtreamSeriesId = it) },
                seriesCategories = listOf(shows),
                fetchedAt = System.currentTimeMillis(),
            ),
        )
        val repository = OndoRepository(store, panel, backgroundScope, io = StandardTestDispatcher(testScheduler), matching = Dispatchers.Unconfined)
        return track(OndoViewModel(repository, Labels(), computation = Dispatchers.Unconfined, minutes = flowOf(1_760_000_000_000L)))
    }

    /**
     * A movie page without a backdrop that loads: with the viewer's TMDb token, TMDb's shows instead, found by title and
     * year (once a session); a provider's backdrop that fails gives way to it too.
     */
    @Test
    fun aTitleWithoutABackdropThatLoadsGetsTmdbsWithTheToken() = runTest {
        val searches = mutableListOf<String>()
        val http = object : HttpClient {
            override suspend fun get(url: String, headers: Map<String, String>): ByteArray = when {
                url == list -> catalogue
                url.startsWith("https://api.themoviedb.org/3/authentication?") -> """{"success":true}"""
                url.startsWith("https://api.themoviedb.org/3/search/movie?") -> {
                    searches += url
                    """{"results":[{"id":9,"title":"Long Road","release_date":"2025-03-01","backdrop_path":"/road.jpg"}]}"""
                }
                url.startsWith("https://api.themoviedb.org/3/movie/9?append_to_response=credits,videos,recommendations,images,translations&") ->
                    """{"id":9,"title":"Long Road","videos":{"results":[{"key":"roadTrailer","site":"YouTube","type":"Trailer","official":true,"iso_639_1":"en"}]}}"""
                else -> throw HttpException.BadStatus(404)
            }.encodeToByteArray()
        }
        val repository = OndoRepository(AppStore(folder.root), http, backgroundScope, io = StandardTestDispatcher(testScheduler), matching = Dispatchers.Unconfined)
        val viewModel = track(readyViewModel(repository))
        repository.addPlaylist("Home", list)
        val movie = viewModel.state.first { it.content.movies.isNotEmpty() }.content.movies.single()
        val item = ShowcaseItem.MovieItem(movie)

        // Without a token, nothing is asked of TMDb.
        viewModel.loadMovie(movie.id)
        settle()
        assertTrue(searches.isEmpty())
        assertNull(UiMappers.movieDetail(viewModel.state.value, movie).backdropUrl)

        assertEquals(TmdbCheck.ACCEPTED, repository.checkAndSaveTmdbToken("GOOD"))
        viewModel.loadMovie(movie.id)
        settleUntil {
            val detail = UiMappers.movieDetail(viewModel.state.value, movie)
            detail.backdropUrl != null && detail.trailer != null
        }
        val tmdb = "https://image.tmdb.org/t/p/w1280/road.jpg"
        assertEquals(tmdb, UiMappers.movieDetail(viewModel.state.value, movie).backdropUrl)
        // The provider gave no trailer: TMDb's.
        assertEquals("roadTrailer", UiMappers.movieDetail(viewModel.state.value, movie).trailer)
        // By title, once for all of it.
        assertEquals(1, searches.size)
        assertTrue("by title (${searches.first()})", searches.all { Regex("query=long(%20|\\+)road", RegexOption.IGNORE_CASE).containsMatchIn(it) })
        // Once a session.
        viewModel.loadMovie(movie.id)
        settle()
        assertEquals(1, searches.size)

        // TMDb's picture failing too leaves the blurred poster, and it is not asked for again.
        viewModel.backdropFailed(item, tmdb)
        settle()
        assertTrue(tmdb in viewModel.state.value.deadBackdrops)
        assertNull(UiMappers.movieDetail(viewModel.state.value, movie).backdropUrl)
        assertEquals(1, searches.size)
    }

    /**
     * A title's page with the viewer's TMDb token: the photos TMDb has of its cast, by the TMDb id the provider gave
     * (once a session), matched to the provider's names with accents and case ignored. Without a token, nothing is
     * asked; without it again, the photos go.
     */
    @Test
    fun aTitlesCastGetsTmdbsPhotosWithTheToken() = runTest {
        val credits = mutableListOf<String>()
        val http = object : HttpClient {
            override suspend fun get(url: String, headers: Map<String, String>): ByteArray = when {
                "get_series_info" in url -> """{"info":{"name":"Harbor","cast":"José Silva, Ana Lima","tmdb_id":"77"},"episodes":{"1":[{"id":"101","episode_num":1,"title":"Pilot","container_extension":"mp4"}]}}"""
                url.startsWith("https://api.themoviedb.org/3/authentication?") -> """{"success":true}"""
                url.startsWith("https://api.themoviedb.org/3/tv/77?append_to_response=aggregate_credits,videos,recommendations,images,translations&") -> {
                    credits += url
                    """{"id":77,"vote_average":8.1,"vote_count":4321,"aggregate_credits":{"cast":[{"id":1,"name":"Jose Silva","profile_path":"/jose.jpg"},""" +
                        """{"id":2,"name":"Ana Lima","profile_path":null},{"id":3,"name":"Ruth Ames","profile_path":"/ruth.jpg"}],"crew":[]}}"""
                }
                else -> throw HttpException.BadStatus(404)
            }.encodeToByteArray()
        }
        val store = AppStore(folder.root)
        val shows = MediaCategory("s-shows", "Shows", ContentType.SERIES)
        store.savePlaylists(listOf(SavedPlaylist("x1", "Panel", "http://panel.example.com", username = "viewer", password = "example")))
        store.saveSettings(AppSettings(activePlaylistId = "x1"))
        val harbor = Series(id = "1", name = "Harbor", categoryId = shows.id, year = 2025, cast = "José Silva, Ana Lima", xtreamSeriesId = 1)
        store.saveContent("x1", PlaylistContent(series = listOf(harbor), seriesCategories = listOf(shows), fetchedAt = System.currentTimeMillis()))
        val repository = OndoRepository(store, http, backgroundScope, io = StandardTestDispatcher(testScheduler), matching = Dispatchers.Unconfined)
        val viewModel = track(OndoViewModel(repository, Labels(), computation = Dispatchers.Unconfined, minutes = flowOf(1_760_000_000_000L)))
        val series = viewModel.state.first { it.content.series.isNotEmpty() }.content.series.single()
        fun faces() = UiMappers.seriesDetail(viewModel.state.value, series, null, null).faces

        viewModel.loadSeries(series.id)
        settle()
        assertTrue(credits.isEmpty())
        assertTrue(faces().isEmpty())

        assertEquals(TmdbCheck.ACCEPTED, repository.checkAndSaveTmdbToken("GOOD"))
        viewModel.loadSeries(series.id)
        settleUntil { faces().isNotEmpty() }
        assertEquals(mapOf("jose silva" to "https://image.tmdb.org/t/p/w185/jose.jpg", "ruth ames" to "https://image.tmdb.org/t/p/w185/ruth.jpg"), faces())
        // The same answer gives TMDb's rating with its votes.
        assertEquals(TmdbRating(8.1, 4321), UiMappers.seriesDetail(viewModel.state.value, series, null, null).votes)
        viewModel.loadSeries(series.id)
        settle()
        assertEquals("once a session", 1, credits.size)

        repository.removeTmdbToken()
        settle()
        assertTrue(faces().isEmpty())
        assertNull(UiMappers.seriesDetail(viewModel.state.value, series, null, null).votes)
    }

    /**
     * What TMDb said is kept on the device: at the next launch, the page shows the backdrop, the trailer, the rating and
     * the cast's photos without asking TMDb again, and the people of its credits are found by search and lead to it.
     */
    @Test
    fun theNextLaunchShowsWhatTmdbSaidWithoutAskingAgain() = runTest {
        val tmdbRequests = mutableListOf<String>()
        val http = object : HttpClient {
            override suspend fun get(url: String, headers: Map<String, String>): ByteArray = when {
                url == list -> catalogue
                url.startsWith("https://api.themoviedb.org/3/authentication?") -> """{"success":true}"""
                url.startsWith("https://api.themoviedb.org/3/search/person?") -> """{"results":[]}"""
                url.startsWith("https://api.themoviedb.org/3/search/movie?") -> {
                    tmdbRequests += url
                    """{"results":[{"id":9,"title":"Long Road","release_date":"2025-03-01","backdrop_path":"/road.jpg"}]}"""
                }
                url.startsWith("https://api.themoviedb.org/3/movie/9?append_to_response=credits,videos,recommendations,images,translations&") -> {
                    tmdbRequests += url
                    """{"id":9,"title":"Long Road","vote_average":7.4,"vote_count":321,""" +
                        """"credits":{"cast":[{"id":3,"name":"Ruth Ames","profile_path":"/ruth.jpg"}],"crew":[{"id":4,"name":"Kim Park","job":"Director"}]},""" +
                        """"videos":{"results":[{"key":"roadTrailer","site":"YouTube","type":"Trailer","iso_639_1":"en"}]}}"""
                }
                else -> throw HttpException.BadStatus(404)
            }.encodeToByteArray()
        }
        val kept = InMemoryMetadataStore()
        val first = OndoRepository(AppStore(folder.root), http, backgroundScope, io = StandardTestDispatcher(testScheduler), matching = Dispatchers.Unconfined, metadata = kept)
        val firstModel = track(readyViewModel(first))
        first.addPlaylist("Home", list)
        // The playlist fully read and saved (the next launch reads it from disk).
        val movie = firstModel.state.first { it.content.movies.isNotEmpty() && !it.isLoading }.content.movies.single()
        settle()
        assertEquals(TmdbCheck.ACCEPTED, first.checkAndSaveTmdbToken("GOOD"))
        firstModel.loadMovie(movie.id)
        settleUntil { UiMappers.movieDetail(firstModel.state.value, movie).trailer != null }
        assertEquals("by title, then the title's page (${tmdbRequests.size} asked)", 2, tmdbRequests.size)

        // The next launch: the same files, the same store.
        firstModel.viewModelScope.cancel()
        val next = OndoRepository(AppStore(folder.root), http, backgroundScope, io = StandardTestDispatcher(testScheduler), matching = Dispatchers.Unconfined, metadata = kept)
        val nextModel = track(OndoViewModel(next, Labels(), computation = Dispatchers.Unconfined, minutes = flowOf(1_760_000_000_000L)))
        next.bootstrap()
        nextModel.state.first { it.content.movies.isNotEmpty() && !it.isLoading && it.settings.tmdbToken != null }
        settle()
        nextModel.loadMovie(movie.id)
        settleUntil { UiMappers.movieDetail(nextModel.state.value, movie).trailer != null }
        val detail = UiMappers.movieDetail(nextModel.state.value, movie)
        assertEquals("https://image.tmdb.org/t/p/w1280/road.jpg", detail.backdropUrl)
        assertEquals("roadTrailer", detail.trailer)
        assertEquals(TmdbRating(7.4, 321), detail.votes)
        assertEquals(mapOf("ruth ames" to "https://image.tmdb.org/t/p/w185/ruth.jpg"), nextModel.state.value.tmdbFaces[ShowcaseItem.MovieItem(movie).key])
        assertEquals("TMDb was not asked again", 2, tmdbRequests.size)

        // Its credits name people the playlist's lists do not: search finds them, and their page lists the movie.
        assertEquals(listOf("Ruth Ames"), next.tmdbPeople("ruth"))
        assertEquals(listOf("m-" + movie.id), next.localWorks("Kim Park").map { it.id })
    }

    /** Search with the viewer's TMDb token: the people TMDb knows by the words typed join the playlist's own. */
    @Test
    fun searchAddsThePeopleTmdbKnows() = runTest {
        var peopleAsked = 0
        val http = object : HttpClient {
            override suspend fun get(url: String, headers: Map<String, String>): ByteArray = when {
                url == list -> catalogue
                url.startsWith("https://api.themoviedb.org/3/authentication?") -> """{"success":true}"""
                url.startsWith("https://api.themoviedb.org/3/search/person?") -> {
                    peopleAsked++
                    """{"results":[{"id":3,"name":"Anna Sample","known_for_department":"Acting","profile_path":"/anna.jpg","popularity":5.0}]}"""
                }
                else -> throw HttpException.BadStatus(404)
            }.encodeToByteArray()
        }
        val repository = OndoRepository(AppStore(folder.root), http, backgroundScope, io = StandardTestDispatcher(testScheduler), matching = Dispatchers.Unconfined)
        val viewModel = track(readyViewModel(repository))
        repository.addPlaylist("Home", list)
        viewModel.state.first { it.content.movies.isNotEmpty() }
        backgroundScope.launch { viewModel.search.collect {} }
        assertEquals(TmdbCheck.ACCEPTED, repository.checkAndSaveTmdbToken("GOOD"))
        viewModel.setQuery("Anna")
        // TMDb's people end the search (the titles found show before them; a state flow may skip that step here).
        val done = viewModel.search.first { it.query == "Anna" && it.people.isNotEmpty() && !it.searching }
        assertEquals(listOf("Anna Sample"), done.people)
        assertEquals("with TMDb's photo", "https://image.tmdb.org/t/p/w185/anna.jpg", done.photoOf("Anna Sample"))
        // The same search again: TMDb's answer is kept, it is not asked twice.
        assertEquals(listOf("Anna Sample"), repository.tmdbPeople("anna"))
        assertEquals(1, peopleAsked)
    }

    /** Settings' "Prepare new titles": while Ondo is open, TMDb is asked ahead about the new titles; nothing when off. */
    @Test
    fun prepareNewTitlesAsksTmdbAheadOnlyWhenOn() = runTest {
        val asked = mutableListOf<String>()
        val http = object : HttpClient {
            override suspend fun get(url: String, headers: Map<String, String>): ByteArray = when {
                // New whatever the year the test runs in.
                url == list -> catalogue.replace("(2025)", "(${java.time.Year.now().value})")
                url.startsWith("https://api.themoviedb.org/3/authentication?") -> """{"success":true}"""
                url.startsWith("https://api.themoviedb.org/3/trending") -> """{"results":[]}"""
                url.startsWith("https://api.themoviedb.org/3/") -> {
                    asked += url
                    """{"results":[]}"""
                }
                else -> throw HttpException.BadStatus(404)
            }.encodeToByteArray()
        }
        val repository = OndoRepository(AppStore(folder.root), http, backgroundScope, io = StandardTestDispatcher(testScheduler), matching = Dispatchers.Unconfined)
        val viewModel = track(readyViewModel(repository))
        repository.addPlaylist("Home", list)
        viewModel.state.first { it.content.movies.isNotEmpty() }
        assertEquals(TmdbCheck.ACCEPTED, repository.checkAndSaveTmdbToken("GOOD"))
        backgroundScope.launch { viewModel.prepareAhead() }
        testScheduler.advanceTimeBy(OndoViewModel.PREPARE_START_DELAY_MS * 2)
        testScheduler.runCurrent()
        assertTrue("off: nothing asked ahead, $asked", asked.isEmpty())
        repository.setPrepareAhead(true)
        testScheduler.advanceTimeBy(OndoViewModel.PREPARE_START_DELAY_MS * 2)
        testScheduler.runCurrent()
        assertTrue("on: the new titles asked ahead", asked.isNotEmpty())
    }

    /**
     * A grid sorted by rating: with the viewer's token, the TMDb ratings it lacks are asked in the background (each title
     * once, "not found" included) and the grid sorts by them; without a token nothing is asked.
     */
    @Test
    fun aGridSortedByRatingAsksTmdbForTheRatingsItLacks() = runTest {
        val films = """
            #EXTM3U
            #EXTINF:6000 group-title="Movies | Drama",Bright Side (2021)
            http://provider.example.com/bright.mp4
            #EXTINF:6000 group-title="Movies | Drama",Long Road (2020)
            http://provider.example.com/road.mp4
            #EXTINF:6000 group-title="Movies | Drama",Quiet Water (2019)
            http://provider.example.com/quiet.mp4
        """.trimIndent()
        val searched = mutableListOf<String>()
        val http = object : HttpClient {
            override suspend fun get(url: String, headers: Map<String, String>): ByteArray = when {
                url == list -> films
                url.startsWith("https://api.themoviedb.org/3/authentication?") -> """{"success":true}"""
                url.startsWith("https://api.themoviedb.org/3/trending") -> """{"results":[]}"""
                url.startsWith("https://api.themoviedb.org/3/search/movie?") -> {
                    searched += url
                    when {
                        url.contains("quiet", ignoreCase = true) -> """{"results":[{"id":11,"title":"Quiet Water","release_date":"2019-03-01"}]}"""
                        url.contains("long", ignoreCase = true) -> """{"results":[{"id":12,"title":"Long Road","release_date":"2020-03-01"}]}"""
                        else -> """{"results":[]}"""
                    }
                }
                url.startsWith("https://api.themoviedb.org/3/movie/11?") -> """{"id":11,"title":"Quiet Water","vote_average":8.4,"vote_count":9000}"""
                url.startsWith("https://api.themoviedb.org/3/movie/12?") -> """{"id":12,"title":"Long Road","vote_average":6.1,"vote_count":3000}"""
                else -> throw HttpException.BadStatus(404)
            }.encodeToByteArray()
        }
        val repository = OndoRepository(AppStore(folder.root), http, backgroundScope, io = StandardTestDispatcher(testScheduler), matching = Dispatchers.Unconfined)
        val viewModel = track(OndoViewModel(repository, Labels(), computation = Dispatchers.Unconfined, minutes = flowOf(1_760_000_000_000L)))
        repository.addPlaylist("Home", list)
        viewModel.state.first { it.content.movies.isNotEmpty() }
        suspend fun grid() = UiMappers.grid(viewModel.state.value, false, null, false, "", sort = PosterSort.RATING, kept = viewModel.keptPosterFacts()).map { it.title }
        suspend fun fill() {
            val job = launch { viewModel.fillRatingSort(UiMappers.grid(viewModel.state.value, false, null, false, "", sort = PosterSort.RATING)) }
            testScheduler.advanceTimeBy(10_000)
            testScheduler.runCurrent()
            assertTrue("the fill ended", job.isCompleted)
        }

        fill()
        assertTrue("no token: nothing asked, $searched", searched.isEmpty())
        assertEquals(0, viewModel.ratingSortVersion.value)

        assertEquals(TmdbCheck.ACCEPTED, repository.checkAndSaveTmdbToken("GOOD"))
        // Nothing known yet: the provider gives no rating, by title.
        assertEquals(listOf("Bright Side", "Long Road", "Quiet Water"), grid())
        fill()
        assertEquals("each title asked once: $searched", 3, searched.size)
        assertEquals("fewer than a batch: sorted again once, at the end", 1, viewModel.ratingSortVersion.value)
        assertEquals(listOf("Quiet Water", "Long Road", "Bright Side"), grid())
        // Back on the grid: every title has TMDb's answer (Bright Side's "not found" too), nothing is asked again.
        fill()
        assertEquals(3, searched.size)
        assertEquals(1, viewModel.ratingSortVersion.value)
    }

    @Test
    fun playOnASeriesShowsProgressAndASecondTapDoesNotPlayTwice() = runTest {
        val gate = CompletableDeferred<Unit>()
        val panel = Panel(gate)
        val viewModel = providerViewModel(panel)
        val item = ShowcaseItem.SeriesItem(viewModel.state.first { it.content.series.isNotEmpty() }.content.series.first())
        viewModel.playRequests.test {
            viewModel.play(item)
            assertEquals("its Play shows progress", item.key, viewModel.preparing.value)
            viewModel.play(item)
            gate.complete(Unit)
            assertEquals("http://panel.example.com/series/viewer/example/101.mp4", awaitItem().urls.first())
            assertEquals(null, viewModel.preparing.first { it == null })
            assertEquals(1, panel.seriesRequests.size)
            expectNoEvents()
        }
    }

    @Test
    fun homeFetchesAFewSeriesAheadOneAtATime() = runTest {
        val panel = Panel()
        val viewModel = providerViewModel(panel)
        val series = viewModel.state.first { it.content.series.isNotEmpty() }.content.series
        val home = HomeUiState("Panel", hero = series.map { HeroPage(ShowcaseItem.SeriesItem(it), "", inMyList = false, resumable = false) })
        viewModel.prefetchSeries(home)
        assertEquals(OndoViewModel.PREFETCH_LIMIT, panel.seriesRequests.size)
        assertEquals(1, panel.mostAtOnce)
        assertEquals(series.take(OndoViewModel.PREFETCH_LIMIT).map { it.id }.toSet(), viewModel.state.value.seriesDetails.keys)
        // Already known: not asked again.
        viewModel.prefetchSeries(home)
        assertEquals(OndoViewModel.PREFETCH_LIMIT, panel.seriesRequests.size)
    }

    /**
     * What the device kept is matched with the catalogue on the repository's own dispatcher, never on a thread of its
     * own: Home's flows read it, and that thread resumed them after the test, once its main dispatcher was reset
     * (`homeFetchesAFewSeriesAheadOneAtATime` failed so).
     */
    @Test
    fun keptFactsAreMatchedOnTheGivenDispatcher() = runTest {
        val dispatches = java.util.concurrent.atomic.AtomicInteger()
        val counting = object : kotlinx.coroutines.CoroutineDispatcher() {
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) {
                dispatches.incrementAndGet()
                block.run()
            }
        }
        val store = AppStore(folder.root)
        val shows = MediaCategory("s-shows", "Shows", ContentType.SERIES)
        store.savePlaylists(listOf(SavedPlaylist("x1", "Panel", "http://panel.example.com", username = "viewer", password = "example")))
        store.saveSettings(AppSettings(activePlaylistId = "x1"))
        store.saveContent("x1", PlaylistContent(series = listOf(Series(id = "1", name = "Show", categoryId = shows.id, year = 2025, xtreamSeriesId = 1)), seriesCategories = listOf(shows), fetchedAt = System.currentTimeMillis()))
        // A title kept of TMDb: with none, nothing is matched (see nothingKeptOfTmdbReadsNoTitleOfTheCatalogue).
        val kept = InMemoryMetadataStore()
        kept.save(
            listOf(
                com.markedoe.ondo.core.library.TitleMetadata(
                    key = requireNotNull(com.markedoe.ondo.core.library.MetadataKey.title(true, "Show", 2025)),
                    kind = com.markedoe.ondo.core.library.MetadataKey.kind(true), fetchedAt = 1L, releaseDate = "2025-01-01",
                ),
            ),
        )
        val repository = OndoRepository(store, Panel(), backgroundScope, io = StandardTestDispatcher(testScheduler), matching = counting, metadata = kept)
        val viewModel = track(OndoViewModel(repository, Labels(), computation = Dispatchers.Unconfined, minutes = flowOf(1_760_000_000_000L)))
        viewModel.state.first { it.content.series.isNotEmpty() }
        assertEquals("the kept title is matched with the catalogue's", setOf("s-1"), repository.keptPosterFacts().keys)
        assertTrue("matched on the given dispatcher", dispatches.get() > 0)
    }

    /**
     * Nothing kept of TMDb (a first playlist, no token): the index of the catalogue's titles, which reads every one of
     * them, is not built to match nothing, at a start or as a playlist is added.
     */
    @Test
    fun nothingKeptOfTmdbReadsNoTitleOfTheCatalogue() = runTest {
        val store = AppStore(folder.root)
        val shows = MediaCategory("s-shows", "Shows", ContentType.SERIES)
        store.savePlaylists(listOf(SavedPlaylist("x1", "Panel", "http://panel.example.com", username = "viewer", password = "example")))
        store.saveSettings(AppSettings(activePlaylistId = "x1"))
        store.saveContent("x1", PlaylistContent(series = listOf(Series(id = "1", name = "Show", categoryId = shows.id, year = 2025, xtreamSeriesId = 1)), seriesCategories = listOf(shows), fetchedAt = System.currentTimeMillis()))
        val repository = OndoRepository(store, Panel(), backgroundScope, io = StandardTestDispatcher(testScheduler), matching = Dispatchers.Unconfined)
        val viewModel = track(OndoViewModel(repository, Labels(), computation = Dispatchers.Unconfined, minutes = flowOf(1_760_000_000_000L)))
        viewModel.state.first { it.content.series.isNotEmpty() }
        assertTrue("nothing kept", repository.keptPosterFacts().isEmpty())
        assertEquals("the index of the catalogue's titles was built", 0, repository.titleIndexBuilds.get())
    }

    /**
     * A series page too large for the memory left: the HTTP client hands the OutOfMemoryError to its caller (it would
     * stop the app on OkHttp's thread). Fetching ahead, which Home starts by itself, gives up on that series.
     */
    @Test
    fun homeFetchingAheadSurvivesASeriesPageTooLargeForTheMemory() = runTest {
        val panel = object : HttpClient {
            override suspend fun get(url: String, headers: Map<String, String>): ByteArray = throw OutOfMemoryError("Failed to allocate")
        }
        val store = AppStore(folder.root)
        val shows = MediaCategory("s-shows", "Shows", ContentType.SERIES)
        store.savePlaylists(listOf(SavedPlaylist("x1", "Panel", "http://panel.example.com", username = "viewer", password = "example")))
        store.saveSettings(AppSettings(activePlaylistId = "x1"))
        store.saveContent("x1", PlaylistContent(series = listOf(Series(id = "1", name = "Show", categoryId = shows.id, year = 2025, xtreamSeriesId = 1)), seriesCategories = listOf(shows), fetchedAt = System.currentTimeMillis()))
        val repository = OndoRepository(store, panel, backgroundScope, io = StandardTestDispatcher(testScheduler), matching = Dispatchers.Unconfined)
        val viewModel = track(OndoViewModel(repository, Labels(), computation = Dispatchers.Unconfined, minutes = flowOf(1_760_000_000_000L)))
        val series = viewModel.state.first { it.content.series.isNotEmpty() }.content.series
        val home = HomeUiState("Panel", hero = series.map { HeroPage(ShowcaseItem.SeriesItem(it), "", inMyList = false, resumable = false) })
        viewModel.prefetchSeries(home)
        assertTrue(viewModel.state.value.seriesDetails.isEmpty())
    }

    @Test
    fun leavingHomeStopsFetchingAhead() = runTest {
        val gate = CompletableDeferred<Unit>()
        val panel = Panel(gate)
        val viewModel = providerViewModel(panel)
        val series = viewModel.state.first { it.content.series.isNotEmpty() }.content.series
        val home = HomeUiState("Panel", hero = series.map { HeroPage(ShowcaseItem.SeriesItem(it), "", inMyList = false, resumable = false) })
        val prefetch = launch { viewModel.prefetchSeries(home) }
        testScheduler.advanceUntilIdle()
        assertEquals(1, panel.seriesRequests.size)
        prefetch.cancel()
        gate.complete(Unit)
        testScheduler.advanceUntilIdle()
        assertEquals("no request after leaving", 1, panel.seriesRequests.size)
    }

    @Test
    fun theFirstPlaylistAddedBecomesActiveAndTheHomeFollows() = runTest {
        val viewModel = viewModel()
        viewModel.addPlaylist(PlaylistForm.M3u("Home", list, "")) {}
        val state = viewModel.state.first { it.content.movies.isNotEmpty() }
        assertEquals(list, state.activePlaylist?.url)
        viewModel.home.test {
            var home = awaitItem()
            while (home == null || home.newMovies.isEmpty()) home = awaitItem()
            assertEquals("Home", home.playlistName)
            assertEquals(listOf("Long Road"), home.newMovies.map { it.title })
            assertEquals(listOf("Harbor"), home.newSeries.map { it.title })
            cancelAndIgnoreRemainingEvents()
        }
    }

    /** The provider of [list], answering once [gate] opens; it counts the downloads asked. */
    private inner class SlowList(private val gate: CompletableDeferred<Unit>) : HttpClient {
        var downloads = 0

        override suspend fun get(url: String, headers: Map<String, String>): ByteArray {
            if (url != list) throw HttpException.BadStatus(404)
            downloads++
            gate.await()
            return catalogue.encodeToByteArray()
        }
    }

    /**
     * The form left (Back) while its playlist loads: the add stops. The provider answering later adds nothing, the
     * playlist in use stays, and the form's "added" step (which closed whatever page was on top) never runs.
     */
    @Test
    fun anAddLeftBeforeItLoadsAddsNothing() = runTest {
        val gate = CompletableDeferred<Unit>()
        val http = SlowList(gate)
        val repository = OndoRepository(AppStore(folder.root), http, backgroundScope, io = StandardTestDispatcher(testScheduler), matching = Dispatchers.Unconfined)
        val viewModel = track(readyViewModel(repository))
        var added = 0
        viewModel.addPlaylist(PlaylistForm.M3u("Home", list, "")) { added++ }
        settle()
        assertEquals(1, http.downloads)
        assertTrue(viewModel.isAdding.value)
        viewModel.cancelAddPlaylist()
        assertFalse(viewModel.isAdding.value)
        gate.complete(Unit)
        settle()
        testScheduler.advanceUntilIdle()
        settle()
        assertEquals(0, added)
        assertTrue(repository.state.value.playlists.isEmpty())
        assertNull(repository.state.value.activePlaylistId)
        assertFalse("its buttons come back", repository.state.value.isLoading)
    }

    /** The form left once its playlist is in (Welcome giving way to Home): the add is not stopped, onAdded runs. */
    @Test
    fun anAddLeftOnceItsPlaylistIsInEnds() = runTest {
        val repository = OndoRepository(AppStore(folder.root), FakeHttp(mapOf(list to catalogue)), backgroundScope, io = StandardTestDispatcher(testScheduler), matching = Dispatchers.Unconfined)
        val viewModel = track(readyViewModel(repository))
        var added = 0
        viewModel.addPlaylist(PlaylistForm.M3u("Home", list, "")) { added++ }
        settleUntil { repository.state.value.playlists.isNotEmpty() }
        viewModel.cancelAddPlaylist()
        settleUntil { added > 0 }
        assertEquals(1, added)
        assertEquals(1, repository.state.value.playlists.size)
        assertFalse(viewModel.isAdding.value)
    }

    /**
     * The form learns that its playlist is added from the view model, not from what Add was pressed with: the form made
     * again by a rotation meanwhile closes too. Left (closed), or opened anew, nothing is added from it yet.
     */
    @Test
    fun theFormOnScreenLearnsThatItsPlaylistIsAdded() = runTest {
        val gate = CompletableDeferred<Unit>()
        val repository = OndoRepository(AppStore(folder.root), SlowList(gate), backgroundScope, io = StandardTestDispatcher(testScheduler), matching = Dispatchers.Unconfined)
        val viewModel = track(readyViewModel(repository))
        viewModel.addPlaylist(PlaylistForm.M3u("Home", list, ""))
        settle()
        assertFalse("still loading", viewModel.playlistAdded.value)
        gate.complete(Unit)
        settleUntil { !viewModel.isAdding.value }
        assertTrue("added", viewModel.playlistAdded.value)
        viewModel.cancelAddPlaylist()
        assertFalse("its form closed", viewModel.playlistAdded.value)
        // Refused by the provider: the form stays, with its message.
        viewModel.addPlaylist(PlaylistForm.M3u("Other", "http://example.com/none.m3u", ""))
        settleUntil { !viewModel.isAdding.value }
        assertFalse("not added", viewModel.playlistAdded.value)
        assertEquals(1, repository.state.value.playlists.size)
    }

    /** The form left once its playlist is in, the add still saving it: its end closes no form opened since. */
    @Test
    fun anAddEndingAfterItsFormWasLeftClosesNoOtherForm() = runTest {
        val repository = OndoRepository(AppStore(folder.root), FakeHttp(mapOf(list to catalogue)), backgroundScope, io = StandardTestDispatcher(testScheduler), matching = Dispatchers.Unconfined)
        val viewModel = track(readyViewModel(repository))
        var added = 0
        viewModel.addPlaylist(PlaylistForm.M3u("Home", list, "")) { added++ }
        settleUntil { repository.state.value.playlists.isNotEmpty() }
        viewModel.cancelAddPlaylist()
        settleUntil { added > 0 && !viewModel.isAdding.value }
        assertFalse(viewModel.playlistAdded.value)
    }

    /** A second Add while the first one loads (a second tap, a refresh ending meanwhile) adds the playlist once. */
    @Test
    fun aSecondAddWhileOneRunsAddsNothing() = runTest {
        val gate = CompletableDeferred<Unit>()
        val http = SlowList(gate)
        val repository = OndoRepository(AppStore(folder.root), http, backgroundScope, io = StandardTestDispatcher(testScheduler), matching = Dispatchers.Unconfined)
        val viewModel = track(readyViewModel(repository))
        var added = 0
        viewModel.addPlaylist(PlaylistForm.M3u("Home", list, "")) { added++ }
        settle()
        viewModel.addPlaylist(PlaylistForm.M3u("Home", list, "")) { added++ }
        settle()
        assertEquals("the second Add asks nothing", 1, http.downloads)
        gate.complete(Unit)
        settleUntil { added > 0 && !viewModel.isAdding.value }
        settle()
        assertEquals(1, added)
        assertEquals(1, repository.state.value.playlists.size)
        assertFalse(viewModel.isAdding.value)
        // Added and done: another Add works again.
        viewModel.addPlaylist(PlaylistForm.M3u("Other", list, "")) { added++ }
        settleUntil { added > 1 && !viewModel.isAdding.value }
        assertEquals(2, repository.state.value.playlists.size)
    }

    @Test
    fun searchWaitsForTypingToPause() = runTest {
        val viewModel = viewModel()
        viewModel.addPlaylist(PlaylistForm.M3u("Home", list, "")) {}
        viewModel.state.first { it.content.movies.isNotEmpty() }
        viewModel.search.test {
            assertTrue(awaitItem().movies.isEmpty())
            viewModel.setQuery("lo")
            viewModel.setQuery("long r")
            val result = awaitItem()
            assertEquals("long r", result.query)
            assertEquals(listOf("Long Road"), result.movies.map { it.title })
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun playingAMovieSendsAPlayRequest() = runTest {
        val viewModel = viewModel()
        viewModel.addPlaylist(PlaylistForm.M3u("Home", list, "")) {}
        val movie = viewModel.state.first { it.content.movies.isNotEmpty() }.content.movies.single()
        viewModel.playRequests.test {
            viewModel.playMovie(movie.id)
            val request = awaitItem()
            assertEquals("Long Road", request.title)
            assertEquals(false, request.isLive)
            assertEquals("http://provider.example.com/road.mp4", request.urls.first())
        }
    }

    /**
     * One film a panel files under two categories (a prefix, another letter case) next to a 4K Dolby Vision version: its
     * page's "Standard" chip plays its first stream, and that stream only. The other one and the 4K version are never
     * played by themselves (the other stream once followed as a fallback address): they are the sources the player asks
     * the viewer about when the film stops, the same version first, and asking changes nothing the viewer chose
     * (docs/PLAYBACK-RECOVERY.md). The progress stays the first one's.
     */
    @Test
    fun theStandardChipPlaysItsStreamOnlyAndTheOthersAreAskedAbout() = runTest {
        val filedTwice = """
            #EXTM3U
            #EXTINF:6000 group-title="|FR| DRAME | THRILLER",|FR| COPPER VALLÉE (2024)
            http://provider.example.com/movie/cv-801.mkv
            #EXTINF:6000 group-title="|FR| FILMS 4K",|FR| Copper Vallée 4K DV (2024)
            http://provider.example.com/movie/cv-802.mkv
            #EXTINF:6000 group-title="|FR| AJOUTÉS",|FR| Copper Vallee (2024)
            http://provider.example.com/movie/cv-803.mkv
        """.trimIndent()
        val repository = OndoRepository(AppStore(folder.root), FakeHttp(mapOf(list to filedTwice)), backgroundScope, io = StandardTestDispatcher(testScheduler), matching = Dispatchers.Unconfined)
        val viewModel = track(readyViewModel(repository))
        viewModel.addPlaylist(PlaylistForm.M3u("Home", list, "")) {}
        val state = viewModel.state.first { it.content.movies.size == 3 }
        try {
            UiMappers.films(state)
            val (first, _, again) = state.content.movies
            val page = UiMappers.movieDetail(state, again)
            assertEquals(listOf("Standard", "4K Dolby Vision"), page.versions.map { it.label })
            val standard = page.versions.first()
            assertEquals(first.id, standard.plays)
            viewModel.playRequests.test {
                // The grouping the film's page built (Play, on the main thread, never builds one).
                UiMappers.films(viewModel.state.value)
                viewModel.playMovie(standard.plays)
                val request = awaitItem()
                assertEquals("its own address only: no other source without the viewer's yes", listOf("http://provider.example.com/movie/cv-801.mkv"), request.urls)
                assertTrue(request.progressKey!!.contains(first.id))
                val chosenBefore = repository.state.value.settings.chosenVersions
                val (playing, others) = requireNotNull(repository.playSources(request, VersionWords()) { label, number -> "$label (stream $number)" })
                assertEquals(first.id, playing.id)
                assertEquals("Standard (stream 1)", playing.label)
                assertEquals(null, playing.kind)
                assertEquals(listOf(again.id, state.content.movies[1].id), others.map { it.id })
                assertEquals(listOf("Standard (stream 2)", "4K Dolby Vision"), others.map { it.label })
                assertEquals(listOf(AlternateSource.Kind.SAME_VERSION, AlternateSource.Kind.QUALITY), others.map { it.kind })
                assertEquals(listOf(listOf("http://provider.example.com/movie/cv-803.mkv"), listOf("http://provider.example.com/movie/cv-802.mkv")), others.map { it.urls })
                assertEquals("asking chooses nothing", chosenBefore, repository.state.value.settings.chosenVersions)
                // A source that gave up lately is asked about last, never left out; still nothing is chosen.
                repository.sourceFailed(request, again.id)
                testScheduler.runCurrent()
                val later = requireNotNull(repository.playSources(request, VersionWords()) { label, number -> "$label (stream $number)" }).second
                assertEquals(listOf(state.content.movies[1].id, again.id), later.map { it.id })
                assertEquals(chosenBefore, repository.state.value.settings.chosenVersions)
                // Played well again (a minute in a row): asked about in its own place again. Before the fix it stayed
                // last for half an hour.
                repository.sourceRecovered(request, again.id)
                testScheduler.runCurrent()
                val recovered = requireNotNull(repository.playSources(request, VersionWords()) { label, number -> "$label (stream $number)" }).second
                assertEquals(listOf(again.id, state.content.movies[1].id), recovered.map { it.id })
                assertEquals(chosenBefore, repository.state.value.settings.chosenVersions)
                cancelAndIgnoreRemainingEvents()
            }
        } finally {
            UiMappers.forgetCatalogue()
        }
    }

    /** A Live TV category chosen on one playlist does not follow the viewer to another one, nor outlive its category. */
    @Test
    fun aLiveCategoryChosenOnOnePlaylistDoesNotFollowToTheNext() = runTest {
        val other = "http://other.example.com/list.m3u"
        val otherList = "#EXTM3U\n#EXTINF:-1 group-title=\"News\",Other News\nhttp://other.example.com/news.m3u8\n" +
            "#EXTINF:-1 group-title=\"Sport\",Other Sport\nhttp://other.example.com/sport.m3u8\n"
        val repository = OndoRepository(AppStore(folder.root), FakeHttp(mapOf(list to catalogue, other to otherList)), backgroundScope, io = StandardTestDispatcher(testScheduler), matching = Dispatchers.Unconfined)
        val viewModel = track(readyViewModel(repository))
        assertTrue(repository.addPlaylist("Home", list).isSuccess)
        val home = viewModel.state.value.activePlaylistId
        val news = viewModel.state.value.content.liveCategories.single { it.name == "News" }.id
        viewModel.setLiveFilter(LiveFilter(categoryId = news))
        assertEquals(news, viewModel.live.first { it?.selectedCategoryId == news }?.selectedCategoryId)

        assertTrue(repository.addPlaylist("Other", other).isSuccess)
        val shown = viewModel.live.first { it != null && viewModel.state.value.activePlaylistId != home && it.channels.size + it.categories.size > 0 }!!
        assertEquals("all channels, as on a playlist just opened", null, shown.selectedCategoryId)
        assertEquals(2, shown.channels.size)
        // A category that is gone (hidden, or another playlist's): all channels, none selected.
        val gone = UiMappers.live(viewModel.state.value, "gone", favoritesOnly = false, now = 0)
        assertEquals(null, gone.selectedCategoryId)
        assertEquals(2, gone.channels.size)
    }

    /**
     * Mark as Watched, then Mark as Unwatched, on the page of one version of a series: only that version's episodes. They
     * also unmarked every other version's, whose history was erased though that version was never acted on.
     */
    @Test
    fun markingAVersionOfASeriesUnwatchedLeavesTheOtherVersions() = runTest {
        val body = """
            #EXTM3U
            #EXTINF:2700 group-title="Series | Drama",The Body MULTI VFF (2025) S01E01
            http://provider.example.com/b1-101.mp4
            #EXTINF:2700 group-title="Series | Drama",The Body MULTI VFF (2025) S01E02
            http://provider.example.com/b1-102.mp4
            #EXTINF:2700 group-title="Series | 4K",The Body 4K DOLBY VISION (2025) S01E01
            http://provider.example.com/b2-101.mkv
        """.trimIndent()
        val repository = OndoRepository(AppStore(folder.root), FakeHttp(mapOf(list to body)), backgroundScope, io = StandardTestDispatcher(testScheduler), matching = Dispatchers.Unconfined)
        val viewModel = track(readyViewModel(repository))
        repository.addPlaylist("Home", list)
        val shows = viewModel.state.first { it.content.series.size == 2 }.content.series
        val multi = shows.single { it.name.startsWith("The Body MULTI") }
        val uhd = shows.single { it.name.startsWith("The Body 4K") }
        assertEquals("one series of two versions", 2, UiMappers.shows(viewModel.state.value).versions(multi).size)
        viewModel.loadSeries(multi.id)
        viewModel.loadSeries(uhd.id)
        settleUntil { viewModel.state.value.seriesDetails.keys.containsAll(listOf(multi.id, uhd.id)) }

        fun finished(series: Series) = viewModel.state.value.library.history.filter { it.itemId == series.id && it.isFinished }.mapNotNull { it.episodeId }.toSet()
        viewModel.setSeriesWatched(uhd.id, true)
        settle()
        assertEquals(uhd.episodes.map { it.id }.toSet(), finished(uhd))
        viewModel.setSeriesWatched(multi.id, true)
        settle()
        assertEquals(multi.episodes.map { it.id }.toSet(), finished(multi))
        viewModel.setSeriesWatched(multi.id, false)
        settle()
        assertTrue("the version unmarked", finished(multi).isEmpty())
        assertEquals("the other version's episodes stay watched", uhd.episodes.map { it.id }.toSet(), finished(uhd))
    }
}
