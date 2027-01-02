package com.markedoe.ondo.ui

import androidx.lifecycle.viewModelScope
import app.cash.turbine.test
import com.markedoe.ondo.Fixtures
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.core.library.SharedResume
import com.markedoe.ondo.core.model.ContentType
import com.markedoe.ondo.core.model.MediaCategory
import com.markedoe.ondo.core.model.MediaDetails
import com.markedoe.ondo.core.model.Movie
import com.markedoe.ondo.data.AppSettings
import com.markedoe.ondo.data.AppStore
import com.markedoe.ondo.data.FakeHttp
import com.markedoe.ondo.data.ItemKind
import com.markedoe.ondo.data.LibraryState
import com.markedoe.ondo.data.OndoRepository
import com.markedoe.ondo.data.OndoState
import com.markedoe.ondo.player.PlayRequest
import com.markedoe.ondo.ui.model.ShowcaseItem
import com.markedoe.ondo.data.WatchEntry
import com.markedoe.ondo.ui.screens.PlaylistForm
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * A film left in one version goes on in another of the same length, everywhere a version says Resume or starts: its page,
 * the page's Play and From start, a card's Play, a Continue watching card. Before, each version knew its own place only:
 * the 1080p one said Play after two minutes in 4K.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedResumeEverySurfaceTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val folder = TemporaryFolder()

    private val list = "http://provider.example.com/list.m3u"
    private val catalogue = """
        #EXTM3U
        #EXTINF:6000 group-title="Films",Copper Valley 4K (2024)
        http://provider.example.com/movie/uhd.mkv
        #EXTINF:6000 group-title="Films",Copper Valley 1080p (2024)
        http://provider.example.com/movie/hd.mkv
        #EXTINF:6000 group-title="Films",Copper Valley 720p (2024)
        http://provider.example.com/movie/small.mkv
    """.trimIndent()

    private val models = mutableListOf<OndoViewModel>()

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() {
        models.forEach { it.viewModelScope.cancel() }
        Dispatchers.resetMain()
        UiMappers.forgetCatalogue()
    }

    private suspend fun TestScope.opened(): Pair<OndoRepository, OndoViewModel> {
        val store = AppStore(folder.newFolder())
        store.saveSettings(AppSettings())
        var time = 1_760_000_000_000L
        val repository = OndoRepository(store, FakeHttp(mapOf(list to catalogue)), backgroundScope, now = { time += 1_000; time }, io = StandardTestDispatcher(testScheduler), matching = Dispatchers.Unconfined)
        val viewModel = readyViewModel(repository).also { models += it }
        viewModel.addPlaylist(PlaylistForm.M3u("Home", list, "")) {}
        UiMappers.films(viewModel.state.first { it.content.movies.size == 3 })
        return repository to viewModel
    }

    /** Plays [movie] until [position] of [length], as the player saves it; what was asked of the player. */
    private suspend fun OndoViewModel.watch(repository: OndoRepository, movie: Movie, position: Double, length: Double, fromStart: Boolean = false): Long {
        var started = -1L
        playRequests.test {
            playMovie(movie.id, fromStart)
            val request = awaitItem()
            started = request.startPositionMs
            repository.recordProgress(request.progressKey!!, position, length)
            cancelAndIgnoreRemainingEvents()
        }
        return started
    }

    private suspend fun OndoViewModel.startOf(play: OndoViewModel.() -> Unit): Long {
        var started = -1L
        playRequests.test {
            play()
            started = awaitItem().startPositionMs
            cancelAndIgnoreRemainingEvents()
        }
        return started
    }

    @Test
    fun everyPlaceThatResumesOrStartsAFilmGoesOnFromTheVersionWatchedLast() = runTest {
        val (repository, viewModel) = opened()
        val (uhd, hd) = viewModel.state.value.content.movies
        // The 1080p version's length known from an earlier look at it; then an hour in 4K.
        viewModel.watch(repository, hd, 5.0, 6_020.0)
        assertEquals(0L, viewModel.watch(repository, uhd, 3_600.0, 6_000.0))
        val before = viewModel.state.value.library.progress(WatchEntry(viewModel.state.value.activePlaylistId!!, ItemKind.MOVIE, uhd.id, title = "", lastWatchedAt = 0).key)!!
        val state = viewModel.state.value
        val card = UiMappers.home(state, Labels(), 1_760_000_100_000L).continueWatching.single()

        val places = linkedMapOf(
            "the page of the other version" to UiMappers.movieDetail(state, uhd, selected = hd.id).progress,
            "the page opened from the other version's card" to UiMappers.movieDetail(state, hd).progress,
        )
        assertEquals(emptyMap<String, Any>(), places.filterValues { it?.finished != false || it.fraction != 0.6f })
        val starts = linkedMapOf(
            "Play on a card" to viewModel.startOf { play(ShowcaseItem.MovieItem(hd)) },
            "the Continue watching card" to viewModel.startOf { resume(card.key) },
        )
        assertEquals("the version watched last, where it was", mapOf("Play on a card" to 3_600_000L, "the Continue watching card" to 3_600_000L), starts)
        // Starting a film dates it: the page's two buttons, each from the same library.
        assertEquals("the page's Play: ten seconds before", 3_590_000L, viewModel.startOf { playMovie(hd.id) })
        // The stream never started: asked again, from there, not from what this version had before.
        assertEquals("its own place now", 3_590_000L, viewModel.startOf { playMovie(hd.id) })
        assertEquals("From start", 0L, viewModel.startOf { playMovie(hd.id, fromStart = true) })

        // Nothing of the version left is changed by a start elsewhere.
        val after = viewModel.state.value.library.progress(before.key)!!
        assertEquals(before.position to before.duration, after.position to after.duration)
    }

    /** Watched on in the other version: the latest of the two. */
    @Test
    fun theLatestWins() = runTest {
        val (repository, viewModel) = opened()
        val (uhd, hd, small) = viewModel.state.value.content.movies
        viewModel.watch(repository, hd, 5.0, 6_020.0)
        viewModel.watch(repository, uhd, 600.0, 6_000.0)
        assertEquals(590_000L, viewModel.watch(repository, hd, 1_200.0, 6_020.0))
        // Another cut of the film, 4% shorter: it keeps its own place.
        assertEquals(0L, viewModel.watch(repository, small, 5.0, 5_760.0))
        assertEquals(0L, viewModel.startOf { playMovie(small.id) })
        assertEquals("the one watched last", 1_190_000L, viewModel.startOf { playMovie(uhd.id) })
    }

    /** A short look at another version, later: the one left far on keeps its place, on its page, when it starts and where it is kept. */
    @Test
    fun aShortLookAtAnotherVersionLeavesThePlace() = runTest {
        val (repository, viewModel) = opened()
        val (uhd, hd) = viewModel.state.value.content.movies
        viewModel.watch(repository, hd, 4_000.0, 6_020.0)
        assertEquals(0L, viewModel.watch(repository, uhd, 50.0, 6_000.0, fromStart = true))
        assertEquals(4_000f / 6_020f, UiMappers.movieDetail(viewModel.state.value, hd, selected = hd.id).progress?.fraction)
        assertEquals(4_000_000L, viewModel.startOf { playMovie(hd.id) })
        val kept = viewModel.state.value.library.history.single { it.itemId == hd.id }
        assertEquals(4_000.0 to 6_020.0, kept.position to kept.duration)
    }

    /** "Movies in progress": one card for the film, whatever its versions' lengths; removed, the film has none. */
    @Test
    fun removingTheCardRemovesTheFilm() = runTest {
        val (repository, viewModel) = opened()
        val (uhd, hd, small) = viewModel.state.value.content.movies
        viewModel.watch(repository, hd, 1_200.0, 6_020.0)
        viewModel.watch(repository, uhd, 600.0, 7_000.0)
        viewModel.watch(repository, small, 900.0, 5_760.0)
        fun cards() = UiMappers.home(viewModel.state.value, Labels(), 1_760_000_100_000L).continueWatching.map { it.key }
        val kept = cards().single()
        assertEquals(small.id, WatchEntry.ofKey(kept)!!.itemId)
        viewModel.removeFromContinueWatching(kept)
        viewModel.state.first { state -> state.library.history.none { it.isResumable } }
        assertEquals(emptyList<String>(), cards())
    }

    @Test
    fun anotherProfileHasItsOwnPlace() = runTest {
        val (repository, viewModel) = opened()
        val (uhd, hd) = viewModel.state.value.content.movies
        viewModel.watch(repository, hd, 5.0, 6_020.0)
        viewModel.watch(repository, uhd, 600.0, 6_000.0)
        val main = viewModel.state.value.activeProfile.id
        viewModel.addProfile("Second", 1, "star", isKids = false, pin = null)
        viewModel.switchProfile(viewModel.state.first { it.profiles.size == 2 }.profiles.single { it.id != main }.id)
        viewModel.state.first { it.activeProfile.id != main }
        assertNull(UiMappers.movieDetail(viewModel.state.value, hd).progress)
        assertEquals(0L, viewModel.startOf { playMovie(hd.id) })
    }

    // MARK: What a page reads

    private val dark = MediaCategory("m-uhd", "4K | Films", ContentType.MOVIE)
    private fun version(id: String, name: String, category: MediaCategory = Fixtures.drama) =
        Movie(id, name, categoryId = category.id, streamUrl = "http://example.com/movie/$id.mkv", year = 2024, tmdbId = 77)

    private val uhd = version("v-uhd", "Copper Valley 4K", dark)
    private val hd = version("v-hd", "Copper Valley 1080p")

    private fun watched(movie: Movie, position: Double, length: Double, at: Long, library: LibraryState = LibraryState()): LibraryState {
        val entry = WatchEntry(Fixtures.PLAYLIST_ID, ItemKind.MOVIE, movie.id, title = movie.name, lastWatchedAt = at)
        return library.recordStart(entry).updateProgress(entry.key, position, length, now = at)
    }

    private fun state(library: LibraryState, lengths: Map<Movie, Int> = emptyMap()): OndoState =
        Fixtures.state(library, Fixtures.content.copy(movies = listOf(uhd, hd), movieCategories = Fixtures.content.movieCategories + dark))
            .copy(movieDetails = lengths.map { (movie, seconds) -> movie.id to MediaDetails(movie.name, durationSeconds = seconds) }.toMap())

    /**
     * The film's three versions, in three categories of the provider (one a 4K one), all started, of three lengths: one card,
     * of the version watched last, on every surface with the row, with the provider's TMDb id or without.
     */
    @Test
    fun aFilmIsOneCardOfTheMoviesInProgress() {
        val categories = listOf("FR | Films", "FR | 4K", "FR | Drame").mapIndexed { i, name -> MediaCategory("m-$i", name, ContentType.MOVIE) }
        for (id in listOf(77, null)) {
            val versions = listOf("FR - Copper Valley", "FR - Copper Valley 4K DV", "|FR| Copper Valley (2024)").mapIndexed { i, name ->
                Movie("c-$i", name, categoryId = categories[i].id, streamUrl = "http://example.com/movie/c-$i.mkv", year = 2024, tmdbId = id)
            }
            val library = versions.foldIndexed(LibraryState()) { i, library, movie -> watched(movie, 600.0, 6_000.0 + 300 * i, 10L + i, library) }
            val state = Fixtures.state(library, Fixtures.content.copy(movies = versions, movieCategories = categories))
            val home = UiMappers.home(state, Labels(), Fixtures.NOW)
            val rows = mapOf(
                "Home" to home.continueWatching,
                "Movies" to UiMappers.vod(state, series = false, title = "").continueWatching,
                "Home kept for the next start" to HomeSnapshots.home(HomeSnapshots.of(home, state, Labels())!!, state, Fixtures.NOW).continueWatching,
            )
            val last = listOf(library.progress(WatchEntry(Fixtures.PLAYLIST_ID, ItemKind.MOVIE, "c-2", null, title = "", lastWatchedAt = 0).key)!!.key)
            assertEquals("TMDb id $id", rows.mapValues { last }, rows.mapValues { (_, row) -> row.map { it.key } })
            UiMappers.forgetCatalogue()
        }
    }

    /** A Home kept by an earlier version of the app, with a card per version: the film once, the version watched last. */
    @Test
    fun aKeptHomeWithACardPerVersionShowsTheFilmOnce() {
        val versions = List(2) { Movie("c-$it", "FR - Copper Valley" + if (it == 1) " 4K" else "", categoryId = "m-0", streamUrl = "http://example.com/movie/c-$it.mkv", year = 2024) }
        val library = versions.foldIndexed(LibraryState()) { i, library, movie -> watched(movie, 600.0, 6_000.0 + 300 * i, 10L + i, library) }
        val state = Fixtures.state(library, Fixtures.content.copy(movies = versions, movieCategories = emptyList()))
        val home = UiMappers.home(state, Labels(), Fixtures.NOW)
        // The card of each version, as when it was the only one started.
        val cards = versions.reversed().map { movie ->
            val alone = state.copy(library = library.copy(history = library.history.filter { it.itemId == movie.id }))
            UiMappers.home(alone, Labels(), Fixtures.NOW).continueWatching.single()
        }
        val kept = HomeSnapshots.of(home.copy(continueWatching = cards), state, Labels())!!
        assertEquals("the kept Home has both", 2, kept.continueWatching.size)
        assertEquals(listOf(cards.first().key), HomeSnapshots.home(kept, state, Fixtures.NOW).continueWatching.map { it.key })
    }

    /** Removed before the catalogue is grouped (Home kept from the last start): the film's other versions go once it is. */
    @Test
    fun removingTheCardBeforeTheGroupingRemovesTheFilm() = runTest {
        val (repository, viewModel) = opened()
        val (uhd, hd) = viewModel.state.value.content.movies
        viewModel.watch(repository, hd, 1_200.0, 6_020.0)
        viewModel.watch(repository, uhd, 600.0, 7_000.0)
        val card = viewModel.state.value.library.history.first { it.itemId == uhd.id && it.isResumable }.key
        UiMappers.forgetCatalogue()
        assertTrue("not grouped yet", !UiMappers.filmsIfReady(viewModel.state.value).isGrouped)
        viewModel.removeFromContinueWatching(card)
        viewModel.state.first { state -> state.library.history.none { it.isResumable } }
    }

    /** The same, another version watched between the long press and the grouping: it stays. */
    @Test
    fun aVersionWatchedAfterTheCardWasRemovedStays() = runTest {
        val (repository, ready) = opened()
        val (uhd, hd, small) = ready.state.value.content.movies
        for (movie in listOf(hd, small, uhd)) ready.watch(repository, movie, 600.0, 6_000.0)
        fun key(movie: Movie) = ready.state.value.library.history.first { it.itemId == movie.id }.key
        val card = key(uhd)
        val watched = key(hd)
        // The grouping waits for its thread.
        val viewModel = OndoViewModel(repository, Labels(), computation = StandardTestDispatcher(testScheduler), minutes = flowOf(1_760_000_000_000L)).also { models += it }
        viewModel.state.first { it.isReady }
        UiMappers.forgetCatalogue()
        viewModel.removeFromContinueWatching(card)
        repository.recordProgress(watched, 700.0, 6_000.0)
        viewModel.state.first { state -> state.library.history.none { it.itemId == small.id && it.isResumable } }
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(watched to 700.0), viewModel.state.value.library.history.filter { it.isResumable }.map { it.key to it.position })
    }

    /** The same, another version watched to the end meanwhile on another device, before the long press: its mark stays. */
    @Test
    fun aVersionWatchedToTheEndMeanwhileStaysWatched() = runTest {
        val (repository, ready) = opened()
        val (uhd, hd, small) = ready.state.value.content.movies
        for (movie in listOf(hd, small, uhd)) ready.watch(repository, movie, 600.0, 6_000.0)
        fun entry(movie: Movie) = repository.state.value.library.history.firstOrNull { it.itemId == movie.id }
        val before = requireNotNull(repository.syncSnapshot("phone"))
        // The grouping waits for its thread, held here.
        val held = TestCoroutineScheduler()
        val viewModel = OndoViewModel(repository, Labels(), computation = StandardTestDispatcher(held), minutes = flowOf(1_760_000_000_000L)).also { models += it }
        viewModel.state.first { it.isReady }
        UiMappers.forgetCatalogue()
        viewModel.removeFromContinueWatching(entry(uhd)!!.key)
        val watched = before.progress.single { it.item == hd.id }.let { it.copy(position = it.duration, watchedAt = it.watchedAt + 500) }
        repository.mergeSync(before.copy(device = "tv", progress = listOf(watched)), "phone")
        assertEquals("watched, before the long press", true, entry(hd)?.isFinished)
        held.advanceUntilIdle()
        viewModel.state.first { state -> state.library.history.none { it.itemId == small.id } }
        assertEquals("still watched", true, entry(hd)?.isFinished)
    }

    private fun place(state: OndoState) = UiMappers.movieDetail(state, hd, selected = hd.id).progress?.takeIf { !it.finished }?.fraction

    /** The provider's length of a version never played: nothing until it is read, Resume once it is. */
    @Test
    fun aLengthThatArrivesMakesThePageResume() {
        val library = watched(uhd, 3_000.0, 6_000.0, 5)
        assertNull("its length unknown", place(state(library)))
        assertEquals(0.5f, place(state(library, mapOf(hd to 6_059))))
        assertNull("61 seconds apart", place(state(library, mapOf(hd to 6_061))))
        assertNull("4% apart", place(state(library, mapOf(hd to 5_760))))
    }

    /**
     * Before, a version of unknown length said Play and started at its beginning, and nothing told that another one had been
     * left further on. The player now gets the other places, to offer one once it has read the length.
     */
    @Test
    fun aVersionOfUnknownLengthTakesTheOtherPlacesToThePlayer() = runTest {
        val (repository, viewModel) = opened()
        val (uhd, hd) = viewModel.state.value.content.movies
        suspend fun asked(movie: Movie, fromStart: Boolean = false): PlayRequest {
            var request: PlayRequest? = null
            viewModel.playRequests.test {
                viewModel.playMovie(movie.id, fromStart)
                request = awaitItem()
                cancelAndIgnoreRemainingEvents()
            }
            return request!!
        }
        assertNull("nothing watched", asked(hd).elsewhere)
        viewModel.watch(repository, uhd, 3_600.0, 6_000.0)
        assertNull("From start", asked(hd, fromStart = true).elsewhere)
        val request = asked(hd)
        assertEquals("never by itself", 0L, request.startPositionMs)
        assertEquals(3_590.0, SharedResume.offer(6_020.0, request.elsewhere!!))
        assertNull("another cut", SharedResume.offer(5_760.0, request.elsewhere!!))
        viewModel.watch(repository, hd, 5.0, 6_020.0)
        viewModel.watch(repository, uhd, 3_700.0, 6_000.0)
        val known = asked(hd)
        assertEquals("its length known: it starts there", 3_690_000L, known.startPositionMs)
        assertNull("and nothing more is offered", known.elsewhere)
    }

    @Test
    fun aWatchedFilmAndAHiddenVersionGiveNoPlace() {
        val lengths = mapOf(uhd to 6_000, hd to 6_000)
        val finished = state(watched(uhd, 5_990.0, 6_000.0, 5), lengths)
        assertNull("watched to its end", place(finished))
        assertEquals(true, UiMappers.movieDetail(finished, hd, selected = hd.id).watched)
        // Left halfway, then the other version watched to its end and marked unwatched: its own place comes back.
        val own = watched(uhd, 5_990.0, 6_000.0, 8, watched(hd, 600.0, 6_000.0, 5))
        val key = WatchEntry(Fixtures.PLAYLIST_ID, ItemKind.MOVIE, uhd.id, title = "", lastWatchedAt = 0).key
        assertEquals(0.1f, place(state(own.markingUnwatched(key, 9), lengths)))
        val library = watched(uhd, 3_000.0, 6_000.0, 5)
        assertEquals(0.5f, place(state(library, lengths)))
        assertNull("in a hidden category", place(state(library.copy(hiddenCategories = setOf("${Fixtures.PLAYLIST_ID}|${dark.id}")), lengths)))
    }
}
