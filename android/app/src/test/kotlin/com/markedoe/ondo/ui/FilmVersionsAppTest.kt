package com.markedoe.ondo.ui

import com.markedoe.ondo.FiledTwice
import com.markedoe.ondo.Fixtures
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.core.library.FilmVersions
import com.markedoe.ondo.core.library.PictureSupport
import com.markedoe.ondo.core.library.TmdbItem
import com.markedoe.ondo.core.library.TrendingMatch
import com.markedoe.ondo.core.model.ContentType
import com.markedoe.ondo.core.model.MediaCategory
import com.markedoe.ondo.core.model.Movie
import com.markedoe.ondo.data.AppSettings
import com.markedoe.ondo.data.Favorite
import com.markedoe.ondo.data.ItemKind
import com.markedoe.ondo.data.LibraryState
import com.markedoe.ondo.data.OndoState
import com.markedoe.ondo.data.WatchEntry
import com.markedoe.ondo.ui.screens.BrowseKind
import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * A film the playlist lists several times (4K Dolby Vision, 4K, HD, VOSTFR) shows once in every list, in every
 * category one of its versions is in, with its versions on its page; its state comes from its versions; "Group
 * versions" off is the playlist as it is.
 */
class FilmVersionsAppTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    private val labels = Labels("Movie", "Series", Locale.US)
    private val uhdFilms = MediaCategory("m-4k", "4K | Films", ContentType.MOVIE)

    private fun version(id: String, name: String, category: MediaCategory, tmdb: Int?) =
        Movie(id, name, categoryId = category.id, streamUrl = "http://example.com/movie/$id.mkv", year = 2024, tmdbId = tmdb, addedAt = Fixtures.NOW / 1000)

    private val dv = version("g-dv", "Glass City 4K DV", uhdFilms, 77)
    private val uhd = version("g-4k", "Glass City 4K", uhdFilms, 77)
    private val vostfr = version("g-vostfr", "Glass City VOSTFR", Fixtures.sciFi, null)
    private val hd = Fixtures.glassCity.copy(tmdbId = 77)

    private val content = Fixtures.content.copy(
        movies = Fixtures.content.movies.map { if (it.id == hd.id) hd else it } + listOf(dv, uhd, vostfr),
        movieCategories = Fixtures.content.movieCategories + uhdFilms,
    )

    private fun state(library: LibraryState = LibraryState(), grouped: Boolean = true, hideWatched: Boolean = false, chosen: List<String> = emptyList()) =
        Fixtures.state(library, content, AppSettings(activePlaylistId = Fixtures.PLAYLIST_ID, groupVersions = grouped, hideWatchedMovies = hideWatched, chosenVersions = chosen))

    private val glass = setOf(hd.id, dv.id, uhd.id, vostfr.id)

    private fun count(items: List<String>) = items.count { it in glass }

    private fun lists(state: OndoState): Map<String, List<String>> {
        val vod = UiMappers.vod(state, series = false, title = "")
        val index = UiMappers.SearchIndex(state.content, UiMappers.hiddenCategoryIds(state), films = UiMappers.films(state))
        return mapOf(
            "grid" to UiMappers.grid(state, false, null, false, "").map { (it as com.markedoe.ondo.ui.model.ShowcaseItem.MovieItem).movie.id },
            "sci-fi row" to vod.rows.firstOrNull { it.category.id == Fixtures.sciFi.id }?.items.orEmpty().map { it.key.removePrefix("m-") },
            "4K row" to vod.rows.firstOrNull { it.category.id == uhdFilms.id }?.items.orEmpty().map { it.key.removePrefix("m-") },
            "year" to UiMappers.browse(state, BrowseKind.YEAR, "2024").movies.map { it.key.removePrefix("m-") },
            "search" to UiMappers.search(index, "glass", state, Fixtures.NOW).movies.map { it.key.removePrefix("m-") },
            "person" to UiMappers.person(state, "Ann Example", state.content.movies.filter { it.id in glass }.map { TrendingMatch.MovieMatch(it, TmdbItem(0, TmdbItem.MediaType.MOVIE, it.name)) })
                .movies.map { it.key.removePrefix("m-") },
            "new" to UiMappers.home(state, labels, Fixtures.NOW).newMovies.map { it.key.removePrefix("m-") },
        )
    }

    @After
    fun forget() {
        UiMappers.forgetCatalogue()
        UiMappers.pictureSupport = PictureSupport()
    }

    @Test
    fun aFilmShowsOnceInEveryListAndInEachCategoryOfItsVersions() {
        val grouped = lists(state())
        grouped.forEach { (list, ids) -> assertEquals("$list: the film once", 1, count(ids)) }
        assertEquals("the sci-fi row keeps the first version it lists", listOf(hd.id), grouped.getValue("sci-fi row").filter { it in glass })
        assertEquals("the 4K row too", listOf(dv.id), grouped.getValue("4K row").filter { it in glass })
        assertEquals("every other film stays", Fixtures.content.movies.size - 2, UiMappers.grid(state(), false, null, false, "").size - 1)
    }

    /** The store screenshot's search built its index without the versions and showed Sintel three times. */
    @Test
    fun searchAsTheAppBuildsItShowsAFilmOnce() {
        val found = UiMappers.search(UiMappers.SearchIndex.of(state()), "glass", state(), Fixtures.NOW).movies.map { it.key.removePrefix("m-") }
        assertEquals(1, count(found))
        val off = UiMappers.search(UiMappers.SearchIndex.of(state(grouped = false)), "glass", state(grouped = false), Fixtures.NOW).movies.map { it.key.removePrefix("m-") }
        assertEquals(4, count(off))
    }

    /** The screens asking at once when a catalogue arrives get one grouping, built once (a TV holds one in memory). */
    @Test
    fun everyScreenGetsTheSameGrouping() {
        val fresh = content.copy(movies = content.movies.toList(), fetchedAt = 42)
        val start = java.util.concurrent.CountDownLatch(1)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(8)
        try {
            val results = (1..8).map { pool.submit<com.markedoe.ondo.core.library.FilmVersions> { start.await(); UiMappers.films(fresh) } }
            start.countDown()
            val first = results.first().get()
            results.forEach { assertSame(first, it.get()) }
        } finally {
            pool.shutdown()
        }
    }

    /**
     * A series' Play (a tap, on the main thread) finds its episode without grouping the catalogue's films: it never waits
     * for a large catalogue's grouping being built.
     */
    @Test
    fun aSeriesPlaysWithoutWaitingForTheGrouping() {
        val fresh = Fixtures.state(content = content.copy(movies = content.movies.toList(), fetchedAt = 7))
        val series = Fixtures.harborLights
        val next = UiMappers.nextEpisode(fresh, series, fresh.seriesDetails.getValue(series.id))
        assertEquals(series.episodes.first().id, next?.first?.id)
        assertSame("nothing grouped on the way", com.markedoe.ondo.core.library.FilmVersions.NONE, UiMappers.filmsIfReady(fresh))
    }

    /** A version whose title differs from its film's card is found by its own words, and by its own year. */
    @Test
    fun aVersionIsFoundByItsOwnWords() {
        val heritage = version("g-heritage", "Glass City : Héritage", Fixtures.sciFi, 77).copy(year = 2024)
        val state = Fixtures.state(content = content.copy(movies = content.movies + heritage))
        assertEquals("grouped with the film", UiMappers.films(state).groupOf(hd), UiMappers.films(state).groupOf(heritage))
        val index = UiMappers.SearchIndex.of(state)
        assertEquals(listOf(heritage.id), UiMappers.search(index, "heritage", state, Fixtures.NOW).movies.map { it.key.removePrefix("m-") })
        val byYear = UiMappers.search(index, "glass", state, Fixtures.NOW, com.markedoe.ondo.ui.screens.SearchFilters(fromYear = 2024, toYear = 2024))
        assertEquals("one card for the film", 1, byYear.movies.count { it.key.removePrefix("m-") in glass + heritage.id })
    }

    /**
     * A film the provider lists once per language, each under its own title: the grouping by title keeps them apart, and
     * TMDb's credits say they are one, on a person's page.
     */
    @Test
    fun aPersonsPageShowsAFilmOnceWhateverTheLanguageOfItsTitle() {
        val english = version("l-en", "EN - The Hidden Shore", Fixtures.sciFi, null)
        val french = version("l-fr", "FR - Le Rivage caché", Fixtures.sciFi, null)
        val englishShow = Fixtures.harborLights.copy(id = "l-s-en", name = "EN - The Long Tide", cast = null)
        val frenchShow = Fixtures.harborLights.copy(id = "l-s-fr", name = "FR - La Longue Marée", cast = null)
        val listed = content.copy(movies = content.movies + listOf(english, french), series = content.series + listOf(englishShow, frenchShow))
        val works = listOf(french, english).map { TrendingMatch.MovieMatch(it, TmdbItem(41, TmdbItem.MediaType.MOVIE, it.name)) } +
            listOf(frenchShow, englishShow).map { TrendingMatch.SeriesMatch(it, TmdbItem(42, TmdbItem.MediaType.TV, it.name)) }
        fun page(grouped: Boolean, online: List<TrendingMatch>?, kept: List<TrendingMatch>) =
            UiMappers.person(Fixtures.state(content = listed, settings = AppSettings(activePlaylistId = Fixtures.PLAYLIST_ID, groupVersions = grouped)), "Ann Example", online, kept)
                .let { page -> page.movies.map { it.key } to page.series.map { it.key } }
        assertEquals("in the viewer's language", listOf("m-l-fr") to listOf("s-l-s-fr"), page(true, works, emptyList()))
        assertEquals("from what the device kept", listOf("m-l-fr") to listOf("s-l-s-fr"), page(true, null, works))
        val off = page(false, works, emptyList())
        assertEquals("Group versions off: the playlist as it is", setOf("m-l-fr", "m-l-en") to setOf("s-l-s-fr", "s-l-s-en"), off.first.toSet() to off.second.toSet())
    }

    @Test
    fun groupVersionsOffIsThePlaylistAsItIs() {
        val off = lists(state(grouped = false))
        assertEquals(4, count(off.getValue("grid")))
        assertEquals(2, count(off.getValue("sci-fi row")))
        assertEquals(2, count(off.getValue("4K row")))
        assertEquals(4, count(off.getValue("search")))
        assertTrue(UiMappers.movieDetail(state(grouped = false), hd).versions.isEmpty())
    }

    @Test
    fun aFilmIsWatchedWhenOneOfItsVersionsIsFinished() {
        val finished = WatchEntry(Fixtures.PLAYLIST_ID, ItemKind.MOVIE, vostfr.id, title = vostfr.name, lastWatchedAt = 1)
        val library = LibraryState().recordStart(finished).updateProgress(finished.key, 5_900.0, 6_000.0, now = 2)
        val hidden = lists(state(library, hideWatched = true))
        listOf("grid", "sci-fi row", "4K row", "year", "new").forEach { list -> assertEquals("$list leaves every version out", 0, count(hidden.getValue(list))) }
        assertEquals("search keeps it", 1, count(hidden.getValue("search")))
    }

    @Test
    fun aFilmIsInMyListWhenOneOfItsVersionsIs() {
        val library = LibraryState().toggleFavorite(Favorite(Fixtures.PLAYLIST_ID, ItemKind.MOVIE, uhd.id, uhd.name, addedAt = 3))
        val state = state(library)
        UiMappers.films(state)
        val keys = UiMappers.myListKeys(state)
        assertTrue(glass.all { "m-$it" in keys })
        assertTrue(UiMappers.isFavorite(state, com.markedoe.ondo.ui.model.ShowcaseItem.MovieItem(hd)))
        assertEquals(listOf(uhd.id), UiMappers.myList(state, Fixtures.NOW).movies.map { it.key.removePrefix("m-") }.filter { it in glass })
    }

    /** The page reads what its versions say of their languages once per state, for the version selected and the one that tells of the film. */
    @Test
    fun aFilmsPageReadsTheLanguagesOnce() {
        val state = state()
        val before = FilmVersions.rankings.get()
        UiMappers.movieDetail(state, hd)
        assertEquals(1, FilmVersions.rankings.get() - before)
    }

    @Test
    fun aFilmsPageShowsItsVersionsAndSelectsTheDefaultOne() {
        val page = UiMappers.movieDetail(state(), hd)
        assertEquals(listOf(hd.id, dv.id, uhd.id, vostfr.id), page.versions.map { it.id })
        assertEquals(listOf("Standard", "4K Dolby Vision", "4K", "Original, French subtitles"), page.versions.map { it.label })
        assertEquals("a screen that is not 4K: the unlabelled one before 4K", hd, page.version)
        UiMappers.pictureSupport = PictureSupport(uhd = true)
        assertEquals("a 4K screen without HDR: 4K, not Dolby Vision", uhd, UiMappers.movieDetail(state(), hd).version)
        UiMappers.pictureSupport = PictureSupport(hdr = true, dolbyVision = true, uhd = true)
        assertEquals("a Dolby Vision screen", dv, UiMappers.movieDetail(state(), hd).version)
        assertEquals("the one chosen last", vostfr, UiMappers.movieDetail(state(chosen = listOf(vostfr.id)), hd).version)
        val watching = WatchEntry(Fixtures.PLAYLIST_ID, ItemKind.MOVIE, hd.id, title = hd.name, lastWatchedAt = 1)
        val library = LibraryState().recordStart(watching).updateProgress(watching.key, 600.0, 6_000.0, now = 2)
        val resumed = UiMappers.movieDetail(state(library, chosen = listOf(vostfr.id)), dv)
        assertEquals("the one in progress first", hd, resumed.version)
        assertTrue(resumed.progress != null)
        assertEquals("picked on the page", vostfr, UiMappers.movieDetail(state(library), hd, selected = vostfr.id).version)
    }

    @Test
    fun continueWatchingSaysWhichVersionIsInProgress() {
        val watching = WatchEntry(Fixtures.PLAYLIST_ID, ItemKind.MOVIE, dv.id, title = dv.name, lastWatchedAt = 1)
        val library = LibraryState().recordStart(watching).updateProgress(watching.key, 600.0, 6_000.0, now = 2)
        val state = state(library)
        assertEquals("4K Dolby Vision", UiMappers.resume(library.progress(watching.key)!!, state).subtitle)
        assertFalse(UiMappers.resume(library.progress(watching.key)!!, state(library, grouped = false)).subtitle == "4K Dolby Vision")
    }

    /** The version in progress without a tag of its own (the plain stream) is named too, as its page names it. */
    @Test
    fun continueWatchingNamesAPlainVersionToo() {
        val watching = WatchEntry(Fixtures.PLAYLIST_ID, ItemKind.MOVIE, hd.id, title = hd.name, lastWatchedAt = 1)
        val library = LibraryState().recordStart(watching).updateProgress(watching.key, 600.0, 6_000.0, now = 2)
        assertEquals("Standard", UiMappers.resume(library.progress(watching.key)!!, state(library)).subtitle)
    }

    /** A panel listing a stream twice (the same id): one version, one badge (the page's rows need one key each). */
    @Test
    fun aStreamListedTwiceIsOneVersion() {
        val twice = Fixtures.state(content = content.copy(movies = content.movies + dv))
        assertEquals(4, UiMappers.movieDetail(twice, hd).versions.size)
    }

    /**
     * A panel files one film under two categories (a prefix, another letter case, the same tags and container) next to a
     * 4K Dolby Vision version: the TV's chips read "Standard · DRAME THRILLER", "4K Dolby Vision", "Standard ·
     * AJOUTÉS". One chip for the first two now, which plays the one in progress, else the one chosen last, else the
     * first, and keeps the other as its fallback.
     */
    @Test
    fun oneFilmFiledUnderTwoCategoriesIsOneChip() {
        val shape = FiledTwice
        val page = UiMappers.movieDetail(shape.state(), shape.again)
        assertEquals(listOf("Standard", "4K Dolby Vision"), page.versions.map { it.label })
        assertEquals(listOf(listOf(shape.first.id, shape.again.id), listOf(shape.uhd.id)), page.versions.map { it.members })
        assertEquals("the chip plays the first in catalogue order", shape.first.id, page.versions[0].plays)
        assertEquals("and so does Play", shape.first, page.version)
        assertEquals("the other is its fallback", listOf(shape.again), UiMappers.fallbacks(shape.state(), shape.first))
        assertEquals("the 4K one has none", emptyList<Movie>(), UiMappers.fallbacks(shape.state(), shape.uhd))

        // The second one in progress: it plays and resumes, the first is its fallback, Continue Watching names its chip.
        val watching = WatchEntry(Fixtures.PLAYLIST_ID, ItemKind.MOVIE, shape.again.id, title = shape.again.name, lastWatchedAt = 1)
        val library = LibraryState().recordStart(watching).updateProgress(watching.key, 600.0, 6_000.0, now = 2)
        val resumed = UiMappers.movieDetail(shape.state(library), shape.first)
        assertEquals(shape.again.id, resumed.versions[0].plays)
        assertEquals(shape.again, resumed.version)
        assertTrue(resumed.progress != null)
        assertEquals(listOf(shape.first), UiMappers.fallbacks(shape.state(library), shape.again))
        assertEquals("Standard", UiMappers.resume(library.progress(watching.key)!!, shape.state(library)).subtitle)

        // The second one chosen last: it plays.
        val chosen = UiMappers.movieDetail(shape.state(chosen = listOf(shape.again.id)), shape.first)
        assertEquals(shape.again.id, chosen.versions[0].plays)
        assertEquals(shape.again, chosen.version)
    }

    /** A film whose versions all play the same thing has no chips, and Continue Watching names no version. */
    @Test
    fun versionsThatPlayTheSameThingAloneShowNoChip() {
        val shape = FiledTwice
        val alone = Fixtures.state(content = shape.content.copy(movies = shape.content.movies - shape.uhd))
        assertTrue(UiMappers.movieDetail(alone, shape.first).versions.isEmpty())
        val watching = WatchEntry(Fixtures.PLAYLIST_ID, ItemKind.MOVIE, shape.again.id, title = shape.again.name, lastWatchedAt = 1)
        val library = LibraryState().recordStart(watching).updateProgress(watching.key, 600.0, 6_000.0, now = 2)
        val entry = library.progress(watching.key)!!
        assertFalse(UiMappers.resume(entry, Fixtures.state(library, alone.content)).subtitle == "Standard")
    }

    @Test
    fun aVersionInAHiddenCategoryIsNoBadge() {
        val adult = version("g-adult", "Glass City MULTI", Fixtures.adultMovies, 77)
        val withAdult = Fixtures.state(content = content.copy(movies = content.movies + adult))
        assertFalse(UiMappers.movieDetail(withAdult, hd).versions.any { it.id == adult.id })
    }

    /**
     * A film's page opened from the German version listed first, for a French viewer: its name, poster, genre and
     * description are the French version's, before and after its details are loaded, whichever chip is picked. They were
     * the German one's. The page stays the listed film's (its key, its place in My List, TMDb's data).
     */
    @Test
    fun aFilmsPageTellsOfTheVersionInTheViewersLanguage() {
        val german = Movie("c-de", "DE - Copper Valley: Das Tal", categoryId = "c", streamUrl = "http://example.com/movie/de.mkv", year = 2024, tmdbId = 78, plot = "Ein erfundener Film.", posterUrl = "http://example.com/de.jpg")
        val french = german.copy(id = "c-fr", name = "FR - Copper Valley", streamUrl = "http://example.com/movie/fr.mkv", plot = "Un film inventé.", posterUrl = "http://example.com/fr.jpg")
        fun details(title: String, genre: String, plot: String, poster: String) = com.markedoe.ondo.core.model.MediaDetails(title, plot = plot, genre = genre, posterUrl = poster)
        val before = Fixtures.state(content = content.copy(movies = listOf(german, french)), settings = AppSettings(activePlaylistId = Fixtures.PLAYLIST_ID, preferredAudioLanguage = "fr"))
            .copy(movieDetails = mapOf(german.id to details("Copper Valley", "Komödie", "Ein erfundener Film.", "http://example.com/de-big.jpg").copy(director = "Ann Example")))
        val after = before.copy(movieDetails = before.movieDetails + (french.id to details("Copper Valley", "Comédie", "Un film inventé.", "http://example.com/fr-big.jpg")))
        for (picked in listOf(null, german.id, french.id)) {
            val waiting = UiMappers.movieDetail(before, german, selected = picked)
            assertEquals(french.name, waiting.told.name)
            assertEquals(listOf(null, null, "Un film inventé.", "Ann Example"), listOf(waiting.details?.genre, waiting.details?.posterUrl, waiting.plot, waiting.details?.director))
            val page = UiMappers.movieDetail(after, german, selected = picked)
            assertEquals(listOf("Comédie", "http://example.com/fr-big.jpg", "Un film inventé.", "Ann Example"), listOf(page.details?.genre, page.details?.posterUrl, page.plot, page.details?.director))
            assertEquals("the page is still the listed film's", "m-c-de", page.item.key)
        }
        // A German viewer's page is as it was.
        val own = UiMappers.movieDetail(after.copy(settings = after.settings.copy(preferredAudioLanguage = "de")), german)
        assertEquals(listOf(german.name, "Komödie"), listOf(own.told.name, own.details?.genre))
    }
}
