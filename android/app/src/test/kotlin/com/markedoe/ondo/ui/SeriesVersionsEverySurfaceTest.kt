package com.markedoe.ondo.ui

import com.markedoe.ondo.Fixtures
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.core.library.AwardsCatalogue
import com.markedoe.ondo.core.library.PictureSupport
import com.markedoe.ondo.core.library.RowOrder
import com.markedoe.ondo.core.library.Selections
import com.markedoe.ondo.core.library.TmdbItem
import com.markedoe.ondo.core.library.TrendingMatch
import com.markedoe.ondo.core.model.ContentType
import com.markedoe.ondo.core.model.Episode
import com.markedoe.ondo.core.model.MediaCategory
import com.markedoe.ondo.core.model.Profile
import com.markedoe.ondo.core.model.Series
import com.markedoe.ondo.core.sync.SyncSelection
import com.markedoe.ondo.data.AppSettings
import com.markedoe.ondo.data.Favorite
import com.markedoe.ondo.data.ItemKind
import com.markedoe.ondo.data.LibraryState
import com.markedoe.ondo.data.OndoState
import com.markedoe.ondo.data.WatchEntry
import com.markedoe.ondo.ui.model.ShowcaseItem
import com.markedoe.ondo.ui.screens.BrowseKind
import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * A series the playlist lists in several versions ("The Body MULTI VFF", "The Body 4K DOLBY VISION", "|FR| The Body
 * |VOSTFR|") is one card on every surface that lists series, its versions as chips on its page; its state comes from
 * its versions. One test lists every surface: a new screen listing series is added to it. Each was two or three cards
 * before series were grouped.
 */
class SeriesVersionsEverySurfaceTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    private val labels = Labels("Movie", "Series", Locale.US)
    private val uhdSeries = MediaCategory("s-4k", "4K | Series", ContentType.SERIES)

    private fun version(id: String, name: String, category: MediaCategory) = Series(
        id = id, name = name, categoryId = category.id, plot = "A fictional series used for tests.", rating = 7.9, year = 2025,
        genre = "Drama", cast = "Example Actor", addedAt = Fixtures.NOW / 1000 - 3_600,
        episodes = (1..3).map { n -> Episode("$id-1-$n", "Episode $n", 1, n, "http://example.com/series/$id/1/$n.mp4", durationSeconds = 2_700) },
    )

    private val multi = version("b1", "The Body MULTI VFF", Fixtures.seriesDrama)
    private val uhd = version("b2", "The Body 4K DOLBY VISION", uhdSeries)
    private val vostfr = version("b3", "|FR| The Body |VOSTFR|", Fixtures.seriesDrama)
    private val body = listOf(multi, uhd, vostfr)
    private val ids = body.mapTo(HashSet()) { it.id }

    private val content = Fixtures.content.copy(
        series = Fixtures.content.series + body,
        seriesCategories = Fixtures.content.seriesCategories + uhdSeries,
    )

    private fun watching(series: Series, at: Long) =
        WatchEntry(Fixtures.PLAYLIST_ID, ItemKind.SERIES, series.id, series.episodes.first().id, series.name, position = 600.0, duration = 2_700.0, lastWatchedAt = at)

    /** Every version in My List, in a collection and being watched: each surface still holds the series once. */
    private val library = body.fold(LibraryState().creatingCollection("c1", "Weekend", 1)) { library, show ->
        val favorite = Favorite(Fixtures.PLAYLIST_ID, ItemKind.SERIES, show.id, show.name, addedAt = 2)
        library.toggleFavorite(favorite).togglingInCollection("c1", favorite, 3).recordStart(watching(show, Fixtures.NOW - 60_000))
    }

    /** The series won an Emmy: every version's title matches it. */
    private val awards = AwardsCatalogue.parse(
        """
        {"seriesAwards":[{"id":"emmy-drama-series","group":"emmys","names":{"en":"Primetime Emmy Award for Outstanding Drama Series"}}],
         "series":[{"titles":["The Body"],"year":2025,"awards":[["emmy-drama-series",2025,1]]}]}
        """.trimIndent(),
    )

    /** Trending on TMDb, matched to two of its versions (a title once on TMDb, twice in the playlist). */
    private val trending = listOf(
        TrendingMatch.SeriesMatch(multi, TmdbItem(901, TmdbItem.MediaType.TV, "The Body", year = 2025)),
        TrendingMatch.SeriesMatch(uhd, TmdbItem(902, TmdbItem.MediaType.TV, "The Body", year = 2025)),
    )

    private val selection = SyncSelection("sv", "", listOf(Selections.decade(2020)), SyncSelection.ANY, listOf(RowOrder.SERIES), 1)

    private fun state(grouped: Boolean = true, chosen: List<String> = emptyList(), library: LibraryState = this.library): OndoState {
        val base = Fixtures.state(
            library.keepingSelection(selection), content,
            AppSettings(activePlaylistId = Fixtures.PLAYLIST_ID, groupVersions = grouped, chosenSeriesVersions = chosen),
        )
        return base.copy(seriesDetails = base.seriesDetails + body.associate { it.id to Fixtures.details(it) }, awards = awards, trending = trending)
    }

    private fun kids(state: OndoState): OndoState {
        val kids = Profile(id = "k", name = "Kids", isKids = true)
        return state.copy(profiles = listOf(Profile(id = Profile.DEFAULT_ID, name = "Me"), kids), settings = state.settings.copy(activeProfileId = kids.id))
    }

    private fun seriesIds(items: List<ShowcaseItem>) = items.mapNotNull { (it as? ShowcaseItem.SeriesItem)?.series?.id }

    /** The series' ids on every surface that lists series. */
    private fun surfaces(state: OndoState): Map<String, List<String>> {
        val vod = UiMappers.vod(state, series = true, title = "", now = Fixtures.NOW)
        val home = UiMappers.home(state, labels, Fixtures.NOW, Fixtures.released(content))
        val index = UiMappers.SearchIndex.of(state)
        fun resumed(keys: List<String>) = keys.mapNotNull { key -> WatchEntry.ofKey(key)?.itemId }
        return mapOf(
            "Series tab: Drama row" to seriesIds(vod.rows.firstOrNull { it.category.id == Fixtures.seriesDrama.id }?.items.orEmpty()),
            "Series tab: All" to seriesIds(vod.all),
            "Series tab: My List" to seriesIds(vod.myList),
            "Series tab: Continue Watching" to resumed(vod.continueWatching.map { it.key }),
            "Series tab: New" to seriesIds(vod.newReleases),
            "Series tab: trending" to seriesIds(vod.trending),
            "Series tab: award winners" to seriesIds(vod.awardWinners),
            "Series tab: selection row" to seriesIds(SelectionRows.titles(state, selection, RowOrder.SERIES, Fixtures.NOW, emptyMap(), 100)),
            "grid: every series" to seriesIds(UiMappers.grid(state, true, null, false, "")),
            "grid: My List" to seriesIds(UiMappers.grid(state, true, null, true, "")),
            "Home: carousel" to seriesIds(home.hero.map { it.item }),
            "Home: My List" to seriesIds(home.myList),
            "Home: new series" to seriesIds(home.newSeries),
            "Home: Continue Watching" to resumed(home.continueWatching.map { it.key }),
            "Home: trending" to seriesIds(home.trending),
            "recent releases asked" to seriesIds(UiMappers.showcase(state).releasesToAsk(Fixtures.NOW)),
            "search" to seriesIds(UiMappers.search(index, "body", state, Fixtures.NOW).series),
            "search by year" to seriesIds(UiMappers.search(index, "body", state, Fixtures.NOW, com.markedoe.ondo.ui.screens.SearchFilters(fromYear = 2025, toYear = 2025)).series),
            "My List page" to seriesIds(UiMappers.myList(state, Fixtures.NOW).series),
            "collection" to seriesIds(UiMappers.collection(state, "c1", Fixtures.NOW)?.series.orEmpty()),
            "year page" to seriesIds(UiMappers.browse(state, BrowseKind.YEAR, "2025").series),
            "genre page" to seriesIds(UiMappers.browse(state, BrowseKind.GENRE, "Drama").series),
            "award page" to seriesIds(UiMappers.browse(state, BrowseKind.AWARD, "emmy-drama-series").series),
            "festival page" to seriesIds(UiMappers.browse(state, BrowseKind.FESTIVAL, "emmys").series),
            "person page" to seriesIds(UiMappers.person(state, "Example Actor").series),
            "More like this (another series)" to seriesIds(UiMappers.seriesDetail(state, Fixtures.harborLights, null, null).similar),
            "Kids: Series tab All" to seriesIds(UiMappers.vod(kids(state), series = true, title = "", now = Fixtures.NOW).all),
            "Kids: Home new series" to seriesIds(UiMappers.home(kids(state), labels, Fixtures.NOW).newSeries),
        )
    }

    @After
    fun forget() {
        UiMappers.forgetCatalogue()
        UiMappers.pictureSupport = PictureSupport()
    }

    @Test
    fun aSeriesOfSeveralVersionsIsOneCardOnEverySurface() {
        val shown = surfaces(state())
        shown.forEach { (surface, found) ->
            val cards = found.filter { it in ids }
            // More like this lists the series once at most (by the closest titles); every other surface holds it.
            if (surface.startsWith("More like this")) assertTrue("$surface: ${cards.size} cards", cards.size <= 1)
            else assertEquals("$surface: one card for the series", 1, cards.size)
        }
        // The other series stay.
        assertEquals(Fixtures.content.series.size + 1, UiMappers.grid(state(), true, null, false, "").size)
    }

    @Test
    fun groupVersionsOffIsThePlaylistAsItIs() {
        val off = surfaces(state(grouped = false))
        assertEquals(3, off.getValue("grid: every series").count { it in ids })
        assertEquals(2, off.getValue("Series tab: Drama row").count { it in ids })
        assertEquals(3, off.getValue("search").count { it in ids })
    }

    @Test
    fun itsPageOffersItsVersionsAndShowsTheOnePicked() {
        val state = state(library = LibraryState())
        val page = UiMappers.seriesDetail(state, multi, null, null)
        assertEquals(listOf("b1", "b2", "b3"), page.versions.map { it.id })
        assertEquals("three chips, each its own words", 3, page.versions.map { it.label }.toSet().size)
        assertEquals("nothing watched or chosen: the first", multi.id, page.item.series.id)
        // A chip picked: the page shows that version, its seasons and episodes.
        val picked = UiMappers.seriesDetail(state, multi, null, null, selected = uhd.id)
        assertEquals(uhd.id, picked.item.series.id)
        assertEquals(uhd.episodes.map { it.id }, picked.seasons.flatMap { season -> season.episodes.map { it.id } })
        // Chosen last on this device: the page and the card open it, from any version's card.
        assertEquals(vostfr.id, UiMappers.seriesDetail(state(chosen = listOf(vostfr.id), library = LibraryState()), uhd, null, null).item.series.id)
        // Watched last: that version first, whatever was chosen.
        val watchingUhd = LibraryState().recordStart(watching(uhd, Fixtures.NOW))
        assertEquals(uhd.id, UiMappers.seriesDetail(state(chosen = listOf(vostfr.id), library = watchingUhd), multi, null, null).item.series.id)
        // The screen's best: 4K Dolby Vision on a screen that shows it.
        UiMappers.pictureSupport = PictureSupport(hdr = true, dolbyVision = true, uhd = true)
        assertEquals(uhd.id, UiMappers.defaultSeriesVersion(state, multi).id)
        // A series alone has no chip.
        assertTrue(UiMappers.seriesDetail(state, Fixtures.harborLights, null, null).versions.isEmpty())
    }

    /**
     * A version watched last that has no card left (its last episode finished, the others not) leaves Continue Watching
     * to the version still in progress: the series was gone from it.
     */
    @Test
    fun continueWatchingKeepsTheVersionStillInProgress() {
        val library = LibraryState()
            .recordStart(watching(uhd, Fixtures.NOW - 120_000))
            .markingWatched(WatchEntry(Fixtures.PLAYLIST_ID, ItemKind.SERIES, multi.id, multi.episodes.last().id, multi.name, duration = 2_700.0, lastWatchedAt = 1), Fixtures.NOW - 60_000)
        val cards = UiMappers.vod(state(library = library), series = true, title = "", now = Fixtures.NOW).continueWatching
        assertEquals(listOf(uhd.id), cards.mapNotNull { WatchEntry.ofKey(it.key)?.itemId }.filter { it in ids })
    }

    @Test
    fun itsStateComesFromItsVersions() {
        // In My List by one version: the card of another says so.
        val one = LibraryState().toggleFavorite(Favorite(Fixtures.PLAYLIST_ID, ItemKind.SERIES, uhd.id, uhd.name, addedAt = 1))
        val state = state(library = one)
        UiMappers.shows(state)
        assertTrue(UiMappers.isFavorite(state, ShowcaseItem.SeriesItem(multi)))
        assertTrue("s-${vostfr.id}" in UiMappers.myListKeys(state))
        // Watched to its last episode in one version: watched as a whole (its check mark, out of the carousel).
        val watched = multi.episodes.fold(LibraryState()) { library, episode ->
            library.markingWatched(WatchEntry(Fixtures.PLAYLIST_ID, ItemKind.SERIES, multi.id, episode.id, multi.name, duration = 2_700.0, lastWatchedAt = 1), 2)
        }
        val keys = UiMappers.watchedKeys(state(library = watched))
        assertTrue(body.all { "s-${it.id}" in keys })
        // Its page says so too, whichever version it shows (its Mark as Unwatched then unmarks every version).
        assertTrue(UiMappers.seriesDetail(state(library = watched), multi, null, null, selected = uhd.id).watched)
        assertFalse(UiMappers.home(state(library = watched), labels, Fixtures.NOW, Fixtures.released(content)).hero.any { (it.item as? ShowcaseItem.SeriesItem)?.series?.id in ids })
    }
}
