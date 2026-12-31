package com.markedoe.ondo.ui

import com.markedoe.ondo.Fixtures
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.core.library.AwardsCatalogue
import com.markedoe.ondo.core.library.CarouselMemory
import com.markedoe.ondo.core.library.PictureSupport
import com.markedoe.ondo.core.library.RecentReleases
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
import com.markedoe.ondo.data.CarouselDay
import com.markedoe.ondo.data.Favorite
import com.markedoe.ondo.data.ItemKind
import com.markedoe.ondo.data.LibraryState
import com.markedoe.ondo.data.OndoState
import com.markedoe.ondo.data.WatchEntry
import com.markedoe.ondo.data.identity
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

    /** Today's carousel, chosen before any of its titles was started: they stay in it for the day. */
    private val today: CarouselDay by lazy {
        val chosen = UiMappers.home(state(library = LibraryState()), labels, Fixtures.NOW, Fixtures.released(content)).hero.map { it.item.identity }
        val day = requireNotNull(RecentReleases.epochDay(Fixtures.releasedDaysAgo(0)))
        CarouselDay(Fixtures.NOW, memory = CarouselMemory().planning(Fixtures.PLAYLIST_ID, day, chosen))
    }

    private fun seriesIds(items: List<ShowcaseItem>) = items.mapNotNull { (it as? ShowcaseItem.SeriesItem)?.series?.id }

    /** The series' ids on every surface that lists series. */
    private fun surfaces(state: OndoState): Map<String, List<String>> {
        val vod = UiMappers.vod(state, series = true, title = "", now = Fixtures.NOW)
        val home = UiMappers.home(state, labels, Fixtures.NOW, Fixtures.released(content), day = today)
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
        // Watched to its last episode in the version watched last: watched as a whole (its check mark, out of the carousel).
        val watched = finishing(LibraryState(), multi, 2)
        val keys = UiMappers.watchedKeys(state(library = watched))
        assertTrue(body.all { "s-${it.id}" in keys })
        assertTrue(UiMappers.seriesDetail(state(library = watched), multi, null, null, selected = multi.id).watched)
        // Another version's page shows its own episodes: not watched (its Mark as Watched offered, which marks only them).
        assertFalse(UiMappers.seriesDetail(state(library = watched), multi, null, null, selected = uhd.id).watched)
        assertFalse(UiMappers.home(state(library = watched), labels, Fixtures.NOW, Fixtures.released(content)).hero.any { (it.item as? ShowcaseItem.SeriesItem)?.series?.id in ids })
    }

    /** Every episode of [series] watched to its end, from [at] on, as its page's Mark as Watched leaves them. */
    private fun finishing(library: LibraryState, series: Series, at: Long): LibraryState = series.episodes.foldIndexed(library) { index, marked, episode ->
        marked.markingWatched(WatchEntry(Fixtures.PLAYLIST_ID, ItemKind.SERIES, series.id, episode.id, series.name, duration = 2_700.0, lastWatchedAt = 1), at + index)
    }

    /** What every surface says of the series: its cards' check marks, the multi version's page, the carousel, Continue Watching. */
    private data class Seen(val watched: List<Boolean>, val page: Boolean, val carousel: Int, val resumed: Map<String, List<String>>)

    private fun seen(state: OndoState): Seen {
        val keys = UiMappers.watchedKeys(state)
        val home = UiMappers.home(state, labels, Fixtures.NOW, Fixtures.released(content), day = today)
        val kept = requireNotNull(HomeSnapshots.of(home, state, labels))
        fun resumed(keys: List<String>) = keys.mapNotNull { key -> WatchEntry.ofKey(key)?.itemId }.filter { it in ids }
        return Seen(
            watched = body.map { "s-${it.id}" in keys },
            page = UiMappers.seriesDetail(state, multi, null, null, selected = multi.id).watched,
            carousel = seriesIds(home.hero.map { it.item }).count { it in ids },
            resumed = mapOf(
                "Home" to resumed(home.continueWatching.map { it.key }),
                "Series tab" to resumed(UiMappers.vod(state, series = true, title = "", now = Fixtures.NOW).continueWatching.map { it.key }),
                "saved Home" to resumed(HomeSnapshots.home(kept, state, Fixtures.NOW).continueWatching.map { it.key }),
            ),
        )
    }

    /**
     * A version watched to its end says nothing of another version (one ahead of it, or with more seasons): the series'
     * check mark and the carousel follow its version watched last, a page its own episodes, and an episode left halfway
     * keeps its Continue Watching card. Every surface made the series watched by its shortest version. The Apple apps have
     * the same test (`testAVersionWatchedDoesNotMakeAnotherWatched`).
     */
    @Test
    fun aVersionWatchedDoesNotMakeAnotherWatched() {
        // The VOSTFR version watched to its end, then the multi one started: the viewer is on the multi one.
        val on = seen(state(library = finishing(LibraryState(), vostfr, Fixtures.NOW - 120_000).recordStart(watching(multi, Fixtures.NOW - 60_000))))
        assertEquals("no check mark on any card", listOf(false, false, false), on.watched)
        assertFalse("the multi version's page", on.page)
        assertEquals("still in the carousel", 1, on.carousel)
        val started = state(library = LibraryState().recordStart(watching(multi, Fixtures.NOW - 60_000)))
        val chosen = UiMappers.home(started, labels, Fixtures.NOW, Fixtures.released(content)).hero.map { it.item }
        assertTrue("in progress by one version, no version is chosen for a new carousel", seriesIds(chosen).none { it in ids })
        on.resumed.forEach { (surface, found) -> assertEquals("$surface: its episode in progress", listOf(multi.id), found) }

        // The VOSTFR version watched to its end after: the series is watched, the multi version's episode in progress stays.
        val after = seen(state(library = finishing(LibraryState().recordStart(watching(multi, Fixtures.NOW - 120_000)), vostfr, Fixtures.NOW - 60_000)))
        assertEquals("watched as its version watched last", listOf(true, true, true), after.watched)
        assertFalse("the multi version's page: its own episodes", after.page)
        assertEquals(0, after.carousel)
        after.resumed.forEach { (surface, found) -> assertEquals("$surface: an episode left halfway keeps its card", listOf(multi.id), found) }
    }

    /**
     * The version watched last is taken among those the viewer can see, as the card opens one: a version of a hidden
     * category watched to its end after another one was started does not make the series watched.
     */
    @Test
    fun aVersionOfAHiddenCategoryDoesNotMakeTheSeriesWatched() {
        val library = finishing(LibraryState().recordStart(watching(multi, Fixtures.NOW - 120_000)), uhd, Fixtures.NOW - 60_000)
        assertEquals("seen, the 4K version watched last", listOf(true, true, true), seen(state(library = library)).watched)
        val hidden = seen(state(library = library.settingCategoryHidden(Fixtures.PLAYLIST_ID, uhdSeries.id, hidden = true)))
        // The hidden version's own card shows nowhere; the others' have the multi version's state.
        assertEquals("its category hidden: the multi version's state", listOf(false, false), listOf(hidden.watched[0], hidden.watched[2]))
        assertEquals("in the carousel", 1, hidden.carousel)
        assertEquals(multi.id, UiMappers.defaultSeriesVersion(state(library = library.settingCategoryHidden(Fixtures.PLAYLIST_ID, uhdSeries.id, hidden = true)), multi).id)
    }
}
