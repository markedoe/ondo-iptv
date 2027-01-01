package com.markedoe.ondo.ui

import androidx.lifecycle.viewModelScope
import app.cash.turbine.test
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.core.library.PictureSupport
import com.markedoe.ondo.core.library.VersionWords
import com.markedoe.ondo.core.playback.AlternateSource
import com.markedoe.ondo.core.playback.TrackPick
import com.markedoe.ondo.data.AppSettings
import com.markedoe.ondo.data.AppStore
import com.markedoe.ondo.data.FakeHttp
import com.markedoe.ondo.data.ItemKind
import com.markedoe.ondo.data.OndoRepository
import com.markedoe.ondo.player.PlaybackMatch
import com.markedoe.ondo.player.TitleData
import com.markedoe.ondo.ui.model.ShowcaseItem
import com.markedoe.ondo.ui.screens.PlaylistForm
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * A film and a series listed in German first, then in French: whatever picks a version by itself picks a French one for a
 * French viewer (the profile's language, else the app's). One test lists every such place, and [choosers] every file that
 * asks for one: a new one is added to both. Each picked the German one.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ViewerLanguageEverySurfaceTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val folder = TemporaryFolder()

    private val list = "http://provider.example.com/list.m3u"
    private val catalogue = """
        #EXTM3U
        #EXTINF:6000 group-title="Filme",DE - Copper Valley 720p (2024)
        http://provider.example.com/movie/de.mkv
        #EXTINF:6000 group-title="Films",FR - Copper Valley 1080p (2024)
        http://provider.example.com/movie/fr.mkv
        #EXTINF:6000 group-title="Films",FR - Copper Valley 4K DV (2024)
        http://provider.example.com/movie/fr-dv.mkv
        #EXTINF:2700 group-title="Serien",DE - Sand Harbor 1080p S01E01
        http://provider.example.com/series/de-101.mkv
        #EXTINF:2700 group-title="Serien",DE - Sand Harbor 1080p S01E02
        http://provider.example.com/series/de-102.mkv
        #EXTINF:2700 group-title="Series",FR - Sand Harbor S01E01
        http://provider.example.com/series/fr-101.mkv
        #EXTINF:2700 group-title="Series",FR - Sand Harbor S01E02
        http://provider.example.com/series/fr-102.mkv
        #EXTINF:6000 group-title="Films",Quiet Lantern VFF (2023)
        http://provider.example.com/movie/dub.mkv
        #EXTINF:6000 group-title="Films",Quiet Lantern VOSTFR (2023)
        http://provider.example.com/movie/subtitled.mkv
        #EXTINF:2700 group-title="Series",Glass Meadow VFF S01E01
        http://provider.example.com/series/dub-101.mkv
        #EXTINF:2700 group-title="Series",Glass Meadow VOSTFR S01E01
        http://provider.example.com/series/subtitled-101.mkv
    """.trimIndent()

    private val device = Locale.getDefault()
    private val models = mutableListOf<OndoViewModel>()

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() {
        models.forEach { it.viewModelScope.cancel() }
        Dispatchers.resetMain()
        Locale.setDefault(device)
        UiMappers.forgetCatalogue()
        UiMappers.pictureSupport = PictureSupport()
    }

    private suspend fun TestScope.opened(settings: AppSettings): Pair<OndoRepository, OndoViewModel> {
        val store = AppStore(folder.newFolder())
        store.saveSettings(settings)
        val repository = OndoRepository(store, FakeHttp(mapOf(list to catalogue)), backgroundScope, io = StandardTestDispatcher(testScheduler), matching = Dispatchers.Unconfined)
        val viewModel = readyViewModel(repository).also { models += it }
        viewModel.addPlaylist(PlaylistForm.M3u("Home", list, "")) {}
        val state = viewModel.state.first { it.content.movies.size == 5 && it.content.series.size == 4 }
        // The groups a page built: what is tapped on the main thread never builds them.
        UiMappers.films(state)
        UiMappers.shows(state)
        return repository to viewModel
    }

    /** What each place plays, shows or keeps, by the first address of its stream or its name. */
    private suspend fun TestScope.picked(settings: AppSettings): Map<String, String> {
        val (repository, viewModel) = opened(settings)
        val state = viewModel.state.value
        val film = state.content.movies.first()
        val series = state.content.series.first()
        fun address(id: String) = state.content.movies.first { it.id == id }.streamUrl.substringAfterLast('/')
        val picks = LinkedHashMap<String, String>()
        viewModel.playRequests.test {
            viewModel.play(ShowcaseItem.MovieItem(film))
            val request = awaitItem()
            picks["a film's card, the carousel: Play"] = request.urls.single().substringAfterLast('/')
            val report = PlaybackMatch.of(state, request, androidx.media3.common.Tracks.EMPTY, why = "test", switched = false).toMap()
            picks["the report of a playback"] = if (report["playsFirst"] == true) picks.values.first() else "another"
            viewModel.play(ShowcaseItem.SeriesItem(series))
            val episode = awaitItem()
            picks["a series' card, the carousel: Play"] = episode.urls.single().substringAfterLast('/')
            picks["the next episode"] = repository.nextEpisode(episode)?.second?.streamUrl?.substringAfterLast('/').orEmpty()
            cancelAndIgnoreRemainingEvents()
        }
        picks["a film's page"] = address(UiMappers.movieDetail(state, film).version!!.id)
        picks["a film's page opened from a French version's card"] = address(UiMappers.movieDetail(state, state.content.movies[2]).version!!.id)
        picks["a film's title data"] = address(TitleData.film(state, film, film.name).versions.single { it.first }.id)
        picks["a series' page"] = UiMappers.seriesDetail(state, series, null, null).item.series.name
        viewModel.toggleMyList(ShowcaseItem.MovieItem(film))
        viewModel.toggleMyList(ShowcaseItem.SeriesItem(series))
        val kept = viewModel.state.first { it.library.favorites.size == 2 }.library.favorites
        picks["My List: the film added"] = address(kept.single { it.kind == ItemKind.MOVIE }.itemId)
        picks["My List: the series added"] = state.content.series.first { show -> show.id == kept.single { it.kind == ItemKind.SERIES }.itemId }.name
        return picks
    }

    private fun assertFrench(picks: Map<String, String>) {
        assertEquals(10, picks.size)
        assertEquals("not the French version", emptyMap<String, String>(), picks.filterValues { !it.startsWith("fr", ignoreCase = true) })
    }

    @Test
    fun everyPlaceThatPicksAVersionPicksTheProfilesLanguage() = runTest { assertFrench(picked(AppSettings(preferredAudioLanguage = "fr"))) }

    @Test
    fun withoutALanguageInTheSettingsTheAppsCounts() = runTest {
        Locale.setDefault(Locale.FRENCH)
        assertFrench(picked(AppSettings()))
    }

    /**
     * What the [film]th film's and the [series]th series' cards play and their pages select, by the address of the stream.
     * Nothing is played: an episode played makes its series' version the one in progress.
     */
    private fun plays(viewModel: OndoViewModel, film: Int = 0, series: Int = 0): List<String> {
        val state = viewModel.state.value
        val movie = state.content.movies[film]
        val show = state.content.series[series]
        val played = listOf(UiMappers.defaultVersion(state, movie).streamUrl, UiMappers.defaultSeriesVersion(state, show).episodes.first().streamUrl)
        val pages = listOf(UiMappers.movieDetail(state, movie).version!!.streamUrl, UiMappers.seriesDetail(state, show, null, null).item.series.episodes.first().streamUrl)
        assertEquals("the pages select what the cards play", played, pages)
        return played.map { it.substringAfterLast('/') }
    }

    /** Each profile has its languages: the same film and series play another version once another profile opens, or sets its language. */
    @Test
    fun eachProfilesLanguagesChooseAtOnceWithoutGroupingAgain() = runTest {
        Locale.setDefault(Locale.ENGLISH)
        val (_, viewModel) = opened(AppSettings())
        viewModel.setAudioLanguage("fr")
        val groups = UiMappers.films(viewModel.state.value)
        val main = viewModel.state.value.activeProfile.id
        assertEquals(listOf("fr.mkv", "fr-101.mkv"), plays(viewModel))
        viewModel.addProfile("Second", 1, "star", isKids = false, pin = null)
        val second = viewModel.state.first { it.profiles.size == 2 }.profiles.single { it.id != main }.id
        viewModel.switchProfile(second)
        viewModel.state.first { it.activeProfile.id == second }
        viewModel.setAudioLanguage("de")
        assertEquals(listOf("de.mkv", "de-101.mkv"), plays(viewModel))
        viewModel.setAudioLanguage("fr")
        assertEquals("the setting changed", listOf("fr.mkv", "fr-101.mkv"), plays(viewModel))
        viewModel.setAudioLanguage("de")
        viewModel.switchProfile(main)
        viewModel.state.first { it.activeProfile.id == main }
        assertEquals("the first profile keeps its own", listOf("fr.mkv", "fr-101.mkv"), plays(viewModel))
        assertSame("the versions are grouped once for all the profiles", groups, UiMappers.films(viewModel.state.value))
    }

    /** English sound with French subtitles: the subtitled original, not the French dub; subtitles off: nothing is in English, no error. */
    @Test
    fun anotherSoundThanTheSubtitlesPlaysTheSubtitledOriginal() = runTest {
        Locale.setDefault(Locale.FRENCH)
        val (_, viewModel) = opened(AppSettings())
        assertEquals("automatic: the app's language", listOf("dub.mkv", "dub-101.mkv"), plays(viewModel, film = 3, series = 2))
        viewModel.setAudioLanguage("en")
        viewModel.setSubtitleLanguage("fr")
        assertEquals(listOf("subtitled.mkv", "subtitled-101.mkv"), plays(viewModel, film = 3, series = 2))
        viewModel.setSubtitleLanguage(null)
        assertEquals("still the original before a dub", listOf("subtitled.mkv", "subtitled-101.mkv"), plays(viewModel, film = 3, series = 2))
        viewModel.setAudioLanguage(null)
        assertEquals(listOf("dub.mkv", "dub-101.mkv"), plays(viewModel, film = 3, series = 2))
    }

    /** The sound picked in the player for this film and this series goes before the profile's, for them only. */
    @Test
    fun whatATitleRemembersGoesBeforeTheProfile() = runTest {
        val (repository, viewModel) = opened(AppSettings(preferredAudioLanguage = "fr"))
        val state = viewModel.state.value
        fun key(kind: ItemKind, id: String) = listOf("${state.activePlaylistId}|${kind.name}|$id")
        // Chosen while the French version played: its other versions take the choice.
        repository.rememberTracks(key(ItemKind.MOVIE, state.content.movies[1].id), audio = TrackPick("de"))
        repository.rememberTracks(key(ItemKind.SERIES, state.content.series[1].id), audio = TrackPick("de"))
        viewModel.state.first { it.library.titleTracks.size == 2 }
        assertEquals(listOf("de.mkv", "de-101.mkv"), plays(viewModel))
        assertEquals("another title", listOf("dub.mkv", "dub-101.mkv"), plays(viewModel, film = 3, series = 2))
    }

    @Test
    fun aChoiceOfTheViewerStaysFirst() = runTest {
        val (_, viewModel) = opened(AppSettings(preferredAudioLanguage = "fr"))
        val state = viewModel.state.value
        val german = state.content.movies.first()
        viewModel.chooseVersion(german.id)
        val after = viewModel.state.first { german.id in it.settings.chosenVersions }
        assertEquals(german.id, UiMappers.movieDetail(after, german).version?.id)
    }

    /** The sources the player asks about: another language is said to be one, not another picture of the same. */
    @Test
    fun anotherLanguageIsOfferedAsOne() = runTest {
        val (repository, viewModel) = opened(AppSettings(preferredAudioLanguage = "fr"))
        val state = viewModel.state.value
        val (german, french, dolby) = state.content.movies.take(3)
        val film = requireNotNull(repository.playRequest(french))
        val others = requireNotNull(repository.playSources(film, VersionWords()) { label, number -> "$label $number" }).second
        assertEquals(listOf(dolby.id to AlternateSource.Kind.QUALITY, german.id to AlternateSource.Kind.LANGUAGE), others.map { it.id to it.kind })
        val show = state.content.series[1]
        val episode = requireNotNull(repository.playRequest(show, show.episodes.first()))
        val twins = requireNotNull(repository.playSources(episode, VersionWords()) { label, number -> "$label $number" }).second
        assertEquals(listOf(AlternateSource.Kind.LANGUAGE), twins.map { it.kind })
    }

    /** Every file of the app that asks for the version played first: one more is one more place for the map above. */
    @Test
    fun everyFileThatPicksAVersionIsListed() {
        val root = File("src/main/kotlin/com/markedoe/ondo")
        val asks = Regex("(?<!fun )\\b(defaultVersion|defaultChoice|defaultSeriesVersion)\\(")
        val found = root.walkTopDown().filter { it.extension == "kt" && asks.containsMatchIn(it.readText()) }.map { it.name }.toSortedSet()
        assertEquals(choosers, found)
    }

    private val choosers = sortedSetOf("OndoViewModel.kt", "PlaybackMatch.kt", "TitleData.kt", "UiMappers.kt")
}
