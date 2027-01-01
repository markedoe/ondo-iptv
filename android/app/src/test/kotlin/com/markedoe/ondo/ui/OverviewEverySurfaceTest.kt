package com.markedoe.ondo.ui

import androidx.lifecycle.viewModelScope
import com.markedoe.ondo.Fixtures
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.core.library.InMemoryMetadataStore
import com.markedoe.ondo.core.library.TitleOverview
import com.markedoe.ondo.core.net.HttpClient
import com.markedoe.ondo.core.net.HttpException
import com.markedoe.ondo.data.AppStore
import com.markedoe.ondo.data.OndoRepository
import com.markedoe.ondo.data.OndoState
import com.markedoe.ondo.data.TmdbCheck
import com.markedoe.ondo.ui.model.ShowcaseItem
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * TMDb's overview in the app's language, on every screen that says what a title is about: its page, a TV's header (the
 * Movies and Series tabs, categories, selections, collections, a person's page), Home's carousel. All of them ask
 * [TitlePlots]; a new one is added here. Kept on the device, it shows at once, without a network too.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OverviewEverySurfaceTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val folder = TemporaryFolder()

    private val device = Locale.getDefault()
    private val models = mutableListOf<OndoViewModel>()

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() {
        models.forEach { it.viewModelScope.cancel() }
        Locale.setDefault(device)
        Dispatchers.resetMain()
    }

    private val film = Fixtures.glassCity.copy(plot = "The provider's words")
    private val show = Fixtures.harborLights.copy(plot = "The provider's words")

    /** What each screen says [film] or [show] is about, in French. */
    private val surfaces: Map<String, (OndoState) -> String?> = mapOf(
        "a film's page" to { state -> UiMappers.movieDetail(state, film, Locale.FRANCE).plot },
        "a series' page" to { state -> UiMappers.seriesDetail(state, show, null, null, Locale.FRANCE).plot },
        "a TV's header, a film" to { state -> UiMappers.titleHeader(state, ShowcaseItem.MovieItem(film), null, Locale.FRANCE).plot },
        "a TV's header, a series" to { state -> UiMappers.titleHeader(state, ShowcaseItem.SeriesItem(show), null, Locale.FRANCE).plot },
        "Home's carousel" to { state ->
            val home = UiMappers.home(state, Labels(locale = Locale.FRANCE), Fixtures.NOW, Fixtures.kept())
            assertTrue("the carousel has titles", home.hero.isNotEmpty())
            home.hero.map { it.plot }.distinct().single()
        },
    )

    private val state: OndoState = Fixtures.state().let { state ->
        state.copy(
            content = state.content.copy(
                movies = state.content.movies.map { if (it.id == film.id) film else it.copy(plot = "The provider's words") },
                series = state.content.series.map { if (it.id == show.id) show else it.copy(plot = "The provider's words") },
            ),
            movieDetails = emptyMap(),
            seriesDetails = emptyMap(),
        )
    }

    private fun OndoState.withOverview(overview: TitleOverview): OndoState =
        copy(tmdbOverviews = (content.movies.map { "m-" + it.id } + content.series.map { "s-" + it.id }).associateWith { overview })

    @Test
    fun everyScreenPrefersTheViewersLanguage() {
        for ((name, text) in surfaces) {
            assertEquals(name, "Un gardien.", text(state.withOverview(TitleOverview("fr-FR", "Un gardien."))))
            for (other in listOf(TitleOverview("fr-FR", "A keeper.", english = true), TitleOverview("fr-FR", ""), TitleOverview("es-ES", "Un farero."))) {
                assertTrue("$name keeps the provider's text (${other.language}, \"${other.text}\")", text(state.withOverview(other)) == "The provider's words")
            }
        }
    }

    /** No screen takes a title's text by itself, past the rule. */
    @Test
    fun noScreenReadsAPlotByItself() {
        val read = Regex("""\b(details\??|movie|series|info)\.plot\b""")
        val found = File("src/main/kotlin/com/markedoe/ondo/ui").walkTopDown().filter { it.extension == "kt" && it.name != "TitlePlots.kt" }.flatMap { file ->
            // A page's state made without the mappers (previews, tests) falls back on its own title's text.
            file.readLines().filter { read.containsMatchIn(it) && "val plot: String? = details?.plot ?: item." !in it && "val plot: String? = details?.plot ?: told." !in it }.map { "${file.name}: ${it.trim()}" }
        }.toList()
        // Whether the provider's details are worth asking for: nothing shown.
        assertEquals(listOf("OndoViewModel.kt"), found.map { it.substringBefore(':') }.distinct())
        assertEquals(found.toString(), 1, found.size)
    }

    private val list = "http://provider.example.com/list.m3u"

    private inner class Tmdb : HttpClient {
        val details = mutableListOf<String>()
        var online = true

        override suspend fun get(url: String, headers: Map<String, String>): ByteArray = when {
            url == list -> "#EXTM3U\n#EXTINF:6000 group-title=\"Movies | Drama\",Quiet Water (2021)\nhttp://provider.example.com/quiet.mp4\n"
            !online -> throw java.net.UnknownHostException("api.themoviedb.org")
            url.startsWith("https://api.themoviedb.org/3/authentication?") -> """{"success":true}"""
            url.startsWith("https://api.themoviedb.org/3/search/movie?") -> """{"results":[{"id":5,"title":"Quiet Water","release_date":"2021-04-01"}]}"""
            url.startsWith("https://api.themoviedb.org/3/movie/5?") -> {
                details += url
                """{"id":5,"title":"Quiet Water","release_date":"2021-04-01","translations":{"translations":[""" +
                    """{"iso_639_1":"en","iso_3166_1":"US","data":{"overview":"A keeper."}},{"iso_639_1":"fr","iso_3166_1":"FR","data":{"overview":"Un gardien."}}]}}"""
            }
            else -> throw HttpException.BadStatus(404)
        }.encodeToByteArray()
    }

    private fun TestScope.start(http: HttpClient, kept: InMemoryMetadataStore): Pair<OndoRepository, OndoViewModel> {
        val repository = OndoRepository(AppStore(folder.root), http, backgroundScope, io = StandardTestDispatcher(testScheduler), matching = Dispatchers.Unconfined, metadata = kept)
        val model = OndoViewModel(repository, Labels(), computation = Dispatchers.Unconfined, minutes = flowOf(1_760_000_000_000L)).also { models += it }
        return repository to model
    }

    /** For work that also crosses real threads (the store's files): ten seconds at most. */
    private fun TestScope.settleUntil(done: () -> Boolean) {
        repeat(1_000) {
            if (done()) return
            repeat(20) { testScheduler.runCurrent() }
            Thread.sleep(10)
        }
    }

    /**
     * Asked once in the app's language; at the next start, without a network, a page that opens has it before anything is
     * asked; in another language, it is asked again.
     */
    @Test
    fun keptForTheNextStartAndAskedAgainInAnotherLanguage() = runTest {
        Locale.setDefault(Locale.FRANCE)
        val http = Tmdb()
        val kept = InMemoryMetadataStore()
        val (repository, model) = start(http, kept)
        repository.bootstrap()
        model.state.first { it.isReady }
        repository.addPlaylist("Home", list)
        val movie = model.state.first { it.content.movies.isNotEmpty() && !it.isLoading }.content.movies.single()
        val item = ShowcaseItem.MovieItem(movie)
        assertEquals(TmdbCheck.ACCEPTED, repository.checkAndSaveTmdbToken("GOOD"))
        model.loadMovie(movie.id)
        settleUntil { model.state.value.tmdbOverviews.isNotEmpty() }
        assertEquals("Un gardien.", model.keptPlots().of(model.state.value, item, Locale.FRANCE))
        assertEquals("one request", 1, http.details.size)
        assertTrue(http.details.single(), "language=fr-FR" in http.details.single())
        settleUntil { kept.overviews(listOf("movie:5")).values.any { it.overview != null } }
        model.viewModelScope.cancel()

        http.online = false
        val (_, next) = start(http, kept).also { it.first.bootstrap() }
        next.state.first { it.content.movies.isNotEmpty() && it.settings.tmdbToken != null }
        assertTrue("nothing was asked or read yet", next.state.value.tmdbOverviews.isEmpty())
        assertEquals("Un gardien.", next.keptPlots().of(next.state.value, item, Locale.FRANCE))

        http.online = true
        next.loadMovie(movie.id)
        settleUntil { next.state.value.tmdbOverviews.isNotEmpty() }
        assertEquals("kept: not asked again", 1, http.details.size)
        Locale.setDefault(Locale.US)
        assertNull("no French text for an English reader", next.keptPlots().of(next.state.value, item, Locale.US))
        next.loadMovie(movie.id)
        settleUntil { next.state.value.tmdbOverviews["m-" + movie.id]?.language == "en-US" }
        assertEquals("A keeper.", next.keptPlots().of(next.state.value, item, Locale.US))
        assertEquals(2, http.details.size)
    }
}
