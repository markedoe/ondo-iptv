package com.markedoe.ondo.ui

import androidx.lifecycle.viewModelScope
import com.markedoe.ondo.Fixtures
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.core.library.CarouselMemory
import com.markedoe.ondo.core.library.RecentReleases
import com.markedoe.ondo.data.CarouselDay
import com.markedoe.ondo.data.identity
import com.markedoe.ondo.endAndJoin
import com.markedoe.ondo.core.library.RowOrder
import com.markedoe.ondo.core.model.Channel
import com.markedoe.ondo.core.model.Profile
import com.markedoe.ondo.core.model.Series
import com.markedoe.ondo.core.net.HttpClient
import com.markedoe.ondo.core.net.HttpException
import com.markedoe.ondo.core.sync.SyncKey
import com.markedoe.ondo.core.sync.SyncRows
import com.markedoe.ondo.data.AppSettings
import com.markedoe.ondo.data.AppStore
import com.markedoe.ondo.data.Favorite
import com.markedoe.ondo.data.FakeHttp
import com.markedoe.ondo.data.HomeSnapshot
import com.markedoe.ondo.data.ItemKind
import com.markedoe.ondo.data.LibraryState
import com.markedoe.ondo.data.OndoRepository
import com.markedoe.ondo.data.OndoState
import com.markedoe.ondo.data.PosterSort
import com.markedoe.ondo.data.SavedPlaylist
import com.markedoe.ondo.data.WatchEntry
import com.markedoe.ondo.player.PlayRequest
import com.markedoe.ondo.ui.components.HeroPage
import com.markedoe.ondo.ui.model.ChannelRow
import com.markedoe.ondo.ui.model.ShowcaseItem
import com.markedoe.ondo.ui.screens.HomeUiState
import java.util.Collections
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Home kept for the next start ([HomeSnapshots]): shown at a cold start only for the same playlist and profile and
 * nothing else Home is made of changed; never another profile's titles in progress or My List; a title it shows that is
 * no longer in the catalogue plays nothing.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HomeSnapshotTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val folder = TemporaryFolder()

    private val labels = Labels(locale = Locale.ENGLISH)
    private val me = Profile.main("Me")
    private val kids = Profile(id = "22222222-2222-2222-2222-222222222222", name = "Kids", isKids = true)
    private val other = SavedPlaylist(id = "p2", name = "Other", url = "http://example.com/other.m3u", addedAt = Fixtures.NOW)

    /** Two films in progress and one in My List: the main profile's. */
    private val mine = LibraryState(
        history = listOf(Fixtures.northernLights, Fixtures.glassCity).mapIndexed { index, movie ->
            WatchEntry(Fixtures.PLAYLIST_ID, ItemKind.MOVIE, movie.id, title = movie.name, position = 600.0, duration = 6_000.0, lastWatchedAt = Fixtures.NOW - 1_000L - index)
        },
        favorites = listOf(Favorite(Fixtures.PLAYLIST_ID, ItemKind.MOVIE, Fixtures.lastSignal.id, Fixtures.lastSignal.name, addedAt = Fixtures.NOW - 5_000L)),
    )

    private val state: OndoState = Fixtures.state(library = mine).copy(profiles = listOf(me, kids), playlists = listOf(Fixtures.playlist, other))

    /** Today's carousel, chosen before the films in progress were started: they stay in it for the day. */
    private val today = CarouselDay(
        Fixtures.NOW,
        memory = CarouselMemory().planning(
            Fixtures.PLAYLIST_ID, requireNotNull(RecentReleases.epochDay(Fixtures.releasedDaysAgo(0))),
            UiMappers.home(state.copy(library = LibraryState()), labels, Fixtures.NOW, Fixtures.kept()).hero.map { it.item.identity },
        ),
    )

    private fun snapshotOf(state: OndoState): HomeSnapshot {
        var next = emptyList<HeroPage>()
        val home = UiMappers.home(state, labels, Fixtures.NOW, Fixtures.kept(), day = today) { next = it }
        return requireNotNull(HomeSnapshots.of(home, state, labels, nextHero = next))
    }

    @Test
    fun theSameStateMatchesAndDrawsTheSameHome() {
        val home = UiMappers.home(state, labels, Fixtures.NOW, Fixtures.kept())
        assertTrue("a carousel to keep", home.hero.isNotEmpty())
        assertTrue("titles in progress to keep", home.continueWatching.isNotEmpty())
        val snapshot = requireNotNull(HomeSnapshots.of(home, state, labels)) { "a playlist in use: a Home to keep" }
        assertTrue(HomeSnapshots.matches(snapshot, state, labels))
        val drawn = HomeSnapshots.home(snapshot, state.copy(isRestoring = true), Fixtures.NOW)
        assertEquals(home.hero.map { it.item.key }, drawn.hero.map { it.item.key })
        assertEquals(home.hero.map { it.meta }, drawn.hero.map { it.meta })
        assertEquals(home.continueWatching.map { it.key }, drawn.continueWatching.map { it.key })
        assertEquals(home.myList.map { it.key }, drawn.myList.map { it.key })
        assertEquals(home.newMovies.map { it.key }, drawn.newMovies.map { it.key })
        assertEquals(home.newSeries.map { it.key }, drawn.newSeries.map { it.key })
        assertEquals(home.shownRows, drawn.shownRows)
        assertEquals(home.channels.map { it.channel.id }, drawn.channels.map { it.channel.id })
        assertTrue("drawn while the catalogue is read", drawn.isRestoring)
    }

    @Test
    fun keptAndReadBackAsItWas() {
        val snapshot = snapshotOf(state)
        val store = AppStore(folder.root)
        store.saveHomeSnapshot(snapshot)
        assertEquals(snapshot, store.loadHomeSnapshot(Fixtures.PLAYLIST_ID))
        assertNull("another playlist's", store.loadHomeSnapshot(other.id))
        store.deleteHomeSnapshot(Fixtures.PLAYLIST_ID)
        assertNull("gone with its playlist", store.loadHomeSnapshot(Fixtures.PLAYLIST_ID))
    }

    /**
     * Home's carousel hidden (Settings → Row order): Home kept with it is not shown, Home kept while it is hidden has none
     * and keeps no place for one, and shown again Home kept without it is not shown either. A Home kept with a carousel
     * drawn for a profile that hides it shows none.
     */
    @Test
    fun theCarouselHiddenOrShownAgainChangesWhichHomeKeptIsShown() {
        val withCarousel = snapshotOf(state)
        assertTrue(withCarousel.hero.isNotEmpty())
        val hidden = state.copy(library = mine.keepingRowOrder(SyncRows(SyncRows.HOME, hidden = listOf("carousel"), updatedAt = Fixtures.NOW)))
        assertFalse("its fingerprint changes", HomeSnapshots.fingerprint(state, labels) == HomeSnapshots.fingerprint(hidden, labels))
        assertFalse("Home kept with the carousel is not shown", HomeSnapshots.matches(withCarousel, hidden, labels))
        assertTrue("nor drawn with it", HomeSnapshots.home(withCarousel, hidden.copy(isRestoring = true), Fixtures.NOW).hero.isEmpty())
        val keptHidden = snapshotOf(hidden)
        assertTrue("kept without it", keptHidden.hero.isEmpty())
        assertTrue(HomeSnapshots.matches(keptHidden, hidden, labels))
        val drawn = HomeSnapshots.home(keptHidden, hidden.copy(isRestoring = true), Fixtures.NOW)
        assertTrue(drawn.carouselHidden)
        assertNull("waits for no carousel", drawn.pending)
        assertFalse("no place kept for it", drawn.awaitsCarousel)
        assertEquals(UiMappers.home(hidden, labels, Fixtures.NOW, Fixtures.kept()).shownRows, drawn.shownRows)
        val shownAgain = hidden.copy(library = hidden.library.keepingRowOrder(SyncRows(SyncRows.HOME, hidden = emptyList(), updatedAt = Fixtures.NOW + 1)))
        assertFalse("shown again: Home kept without it is not shown", HomeSnapshots.matches(keptHidden, shownAgain, labels))
    }

    /** Each change that makes Home another one: the kept one is not shown. */
    @Test
    fun anotherProfilePlaylistHiddenCategoryLanguageOrRowOrderLeavesItUnused() {
        val snapshot = snapshotOf(state)
        val changes = mapOf(
            "another profile" to state.copy(settings = state.settings.copy(activeProfileId = kids.id), library = LibraryState()),
            "another profile with the same lists" to state.copy(settings = state.settings.copy(activeProfileId = kids.id)),
            "another playlist" to state.copy(settings = state.settings.copy(activePlaylistId = other.id)),
            "a category hidden" to state.copy(library = mine.copy(hiddenCategories = setOf("${Fixtures.PLAYLIST_ID}|${Fixtures.drama.id}"))),
            "a language hidden" to state.copy(library = mine.copy(hiddenTags = setOf("FR"))),
            "a word hidden" to state.copy(library = mine.copy(hiddenWords = setOf("harbor"))),
            "the rows' order" to state.copy(library = mine.keepingRowOrder(SyncRows("home", order = listOf("newMovies"), updatedAt = Fixtures.NOW))),
            "adult categories shown" to state.copy(settings = state.settings.copy(showAdultCategories = true)),
        )
        for ((change, changed) in changes) {
            assertFalse("$change: Home kept is not shown", HomeSnapshots.matches(snapshot, changed, labels))
        }
        assertFalse("another language of the app", HomeSnapshots.matches(snapshot, state, Labels(locale = Locale.FRENCH)))
        assertTrue("the same again", HomeSnapshots.matches(snapshot, state.copy(), labels))
    }

    /**
     * Kept on a day, still shown the next while the catalogue is read, with that day's carousel, prepared ahead; the
     * selections' rows are a new pick each day, which Home worked out anew brings; the first start of a day never waits
     * on a wheel.
     */
    @Test
    fun homeKeptOnADayIsStillShownTheNext() {
        val snapshot = snapshotOf(state)
        assertEquals(SelectionRows.day(Fixtures.NOW), snapshot.day)
        assertTrue("whatever the day", HomeSnapshots.matches(snapshot, state, labels))
        val drawn = HomeSnapshots.home(snapshot, state.copy(isRestoring = true), Fixtures.NOW + DAY)
        assertTrue("its carousel the next day", drawn.hero.isNotEmpty())
        assertEquals("prepared for it", snapshot.nextHero.map { it.title.movie?.id ?: it.title.series?.id }, drawn.hero.map { (it.item as? ShowcaseItem.MovieItem)?.movie?.id ?: (it.item as ShowcaseItem.SeriesItem).series.id })
        assertFalse("without the films in progress", drawn.hero.any { it.item.title in listOf("Northern Lights", "Glass City") })
        assertEquals("kept by a version that prepared none: the day before's", snapshot.hero.size, HomeSnapshots.home(snapshot.copy(nextHero = emptyList()), state.copy(isRestoring = true), Fixtures.NOW + DAY).hero.size)
        assertNull("it waits for nothing", drawn.pending)
        assertFalse("no place kept for a carousel: it is there", drawn.awaitsCarousel)
    }

    /**
     * A playlist whose titles were not released lately has no carousel: its Home is kept all the same, and drawn at the
     * next start with its rows and no place kept for a carousel (nothing moves when Home is worked out anew).
     */
    @Test
    fun homeWithoutACarouselIsKeptAndDrawnWithoutItsPlace() {
        val later = Fixtures.NOW + 400 * DAY
        val home = UiMappers.home(state, labels, later, Fixtures.kept())
        assertTrue("no title released lately: no carousel", home.hero.isEmpty())
        assertTrue("rows all the same", home.shownRows.isNotEmpty())
        val snapshot = requireNotNull(HomeSnapshots.of(home, state, labels))
        val drawn = HomeSnapshots.home(snapshot, state.copy(isRestoring = true, content = com.markedoe.ondo.core.model.PlaylistContent()), later)
        assertEquals(home.shownRows, drawn.shownRows)
        assertTrue("kept without a carousel", drawn.keptWithoutCarousel)
        assertFalse("no place kept for one while the catalogue is read", drawn.awaitsCarousel)
        // Without Home kept, the same start keeps the carousel's place and says what it waits for.
        val bare = UiMappers.home(state.copy(isRestoring = true, content = com.markedoe.ondo.core.model.PlaylistContent()), labels, later)
        assertTrue("nothing kept: the carousel's place, with its step", bare.awaitsCarousel)
    }

    /** Every title of the kept carousel watched since: its place stays (a step shown) until Home is worked out anew. */
    @Test
    fun aKeptCarouselWatchedWholeKeepsItsPlace() {
        val whole = snapshotOf(state)
        val film = whole.hero.first { it.title.movie?.name == "Glass City" }
        val movie = requireNotNull(film.title.movie)
        val snapshot = whole.copy(hero = listOf(film))
        val library = mine.markingWatched(WatchEntry(Fixtures.PLAYLIST_ID, ItemKind.MOVIE, movie.id, title = movie.name, lastWatchedAt = 0), now = Fixtures.NOW)
        val restoring = state.copy(library = library, isRestoring = true, content = com.markedoe.ondo.core.model.PlaylistContent(), seriesDetails = emptyMap())
        val drawn = HomeSnapshots.home(snapshot, restoring, Fixtures.NOW)
        assertTrue("its only title watched: no carousel", drawn.hero.isEmpty())
        assertFalse("it had one: another is coming", drawn.keptWithoutCarousel)
        assertEquals("the place of the carousel to come, the catalogue being read", HomeStep.READING, drawn.pending)
        assertTrue(drawn.awaitsCarousel)
        assertEquals("the catalogue read, its carousel being picked", HomeStep.FINISHING, HomeSnapshots.home(snapshot, restoring.copy(isRestoring = false), Fixtures.NOW).pending)
    }

    /**
     * What the profile watched or changed since Home was kept (in the player, on a title's page, Home not on screen):
     * Home kept is still shown, its lists as the library has them now: a film watched further shows where it is now, one
     * taken out of Continue watching or finished is gone, My List and the carousel's mark as they are now. Nothing shows
     * that the library no longer holds.
     */
    @Test
    fun theProfilesListsShowAsTheyAreNow() {
        val snapshot = snapshotOf(state)
        val northern = mine.history.first { it.itemId == Fixtures.northernLights.id }
        val now = mine.copy(
            history = listOf(
                northern.copy(position = 3_000.0, lastWatchedAt = Fixtures.NOW),
                // Glass City watched to its end: out of Continue watching.
                mine.history.first { it.itemId == Fixtures.glassCity.id }.let { it.copy(position = it.duration, lastWatchedAt = Fixtures.NOW - 10L) },
            ),
            favorites = emptyList(),
        )
        val changed = state.copy(library = now)
        assertTrue("the profile's lists are not what Home kept is for", HomeSnapshots.matches(snapshot, changed, labels))
        val drawn = HomeSnapshots.home(snapshot, changed.copy(isRestoring = true), Fixtures.NOW)
        assertEquals("only the film still in progress", listOf(northern.key), drawn.continueWatching.map { it.key })
        assertEquals("where it is now", 0.5f, drawn.continueWatching.single().progress, 0.001f)
        assertEquals("as many minutes left as now", 50, drawn.continueWatching.single().minutesLeft)
        assertTrue("My List as it is now: empty", drawn.myList.isEmpty())
        assertTrue("no carousel title marked as in My List", drawn.hero.none { it.inMyList })
        val shown = now.continueWatching(Fixtures.PLAYLIST_ID).map { it.key }.toSet()
        assertTrue("every card shown is in the library now", drawn.continueWatching.all { it.key in shown })
    }

    /**
     * A title watched since Home was kept (a movie, a series to its last episode) leaves the kept carousel as it is shown,
     * as it leaves the one worked out ([UiMappers.home]); one only in progress stays.
     */
    @Test
    fun theKeptCarouselLeavesOutWhatWasWatchedSince() {
        val snapshot = snapshotOf(state)
        val kept = snapshot.hero.mapNotNull { it.title.movie?.name ?: it.title.series?.name }
        assertTrue("Glass City" in kept && "Harbor Lights" in kept && "Northern Lights" in kept)
        var library = mine.markingWatched(WatchEntry(Fixtures.PLAYLIST_ID, ItemKind.MOVIE, Fixtures.glassCity.id, title = "Glass City", lastWatchedAt = 0), now = Fixtures.NOW)
        Fixtures.harborLights.episodes.forEachIndexed { index, episode ->
            library = library.markingWatched(WatchEntry(Fixtures.PLAYLIST_ID, ItemKind.SERIES, Fixtures.harborLights.id, episode.id, title = "Harbor Lights", lastWatchedAt = 0), now = Fixtures.NOW + 1 + index)
        }
        val changed = state.copy(library = library)
        assertTrue(HomeSnapshots.matches(snapshot, changed, labels))
        // While the catalogue is read: no seasons fetched, the series' own episodes as it was kept.
        val restoring = changed.copy(isRestoring = true, content = com.markedoe.ondo.core.model.PlaylistContent(), seriesDetails = emptyMap())
        val drawn = HomeSnapshots.home(snapshot, restoring, Fixtures.NOW).hero.map { it.item.title }
        assertEquals(kept - "Glass City" - "Harbor Lights", drawn)
        assertTrue("in progress, it stays", "Northern Lights" in drawn)
        assertEquals("as Home worked out anew", UiMappers.home(changed, labels, Fixtures.NOW, Fixtures.kept(), day = today).hero.map { it.item.title }, drawn)
    }

    /**
     * A series the playlist has in two versions, one watched to its end and the other in progress since: as on the rest of
     * the app, the version watched last says whether it is watched, so the kept carousel still shows it; not once the
     * version watched to its end is the last one again.
     */
    @Test
    fun theKeptCarouselKeepsASeriesInProgressInItsOtherVersion() {
        val first = Fixtures.harborLights
        val second = "${first.id}-4k"
        val snapshot = snapshotOf(state).let { kept ->
            kept.copy(hero = kept.hero.map { page -> if (page.title.series?.id == first.id) page.copy(title = page.title.copy(ids = listOf(first.id, second))) else page })
        }
        assertTrue("the series is in the carousel, in two versions", snapshot.hero.any { it.title.ids == listOf(first.id, second) })
        fun watchedToItsEnd(library: LibraryState, from: Long) = first.episodes.foldIndexed(library) { index, kept, episode ->
            kept.markingWatched(WatchEntry(Fixtures.PLAYLIST_ID, ItemKind.SERIES, first.id, episode.id, title = first.name, lastWatchedAt = 0), now = from + index)
        }
        fun carousel(library: LibraryState): List<String> {
            val restoring = state.copy(library = library, isRestoring = true, content = com.markedoe.ondo.core.model.PlaylistContent(), seriesDetails = emptyMap())
            return HomeSnapshots.home(snapshot, restoring, Fixtures.NOW).hero.map { it.item.title }
        }
        val inProgress = WatchEntry(Fixtures.PLAYLIST_ID, ItemKind.SERIES, second, "$second-1", title = first.name, position = 600.0, duration = 2_700.0, lastWatchedAt = Fixtures.NOW + 1_000)
        val finishedThenOther = watchedToItsEnd(mine, Fixtures.NOW).let { it.copy(history = it.history + inProgress) }
        assertTrue("in progress in its other version, it stays", first.name in carousel(finishedThenOther))
        val otherThenFinished = watchedToItsEnd(mine.copy(history = mine.history + inProgress), Fixtures.NOW + 2_000)
        assertFalse("watched to its end last, it leaves", first.name in carousel(otherThenFinished))

        // Its card in Continue watching stays both times, as on the live Home: an episode is left halfway.
        val card = HomeSnapshot.Resume(
            inProgress.key, first.name, "", null, 0.2f, 35, isSeries = true, hasPage = true,
            showcase = HomeSnapshot.Title(series = first.copy(id = second), ids = listOf(first.id, second)), entryKey = inProgress.key, entryResumable = true,
        )
        for ((name, library) in mapOf("in progress last" to finishedThenOther, "finished last" to otherThenFinished)) {
            val drawn = HomeSnapshots.home(snapshot.copy(continueWatching = listOf(card)), state.copy(library = library, isRestoring = true), Fixtures.NOW)
            assertEquals("$name: its episode left halfway", listOf(inProgress.key), drawn.continueWatching.map { it.key })
        }
    }

    // The view model, on a store as the app keeps it.

    /** Set by [start]: the catalogue is read only once a first Home was shown. */
    @Volatile private var firstHome: CountDownLatch? = null

    private fun store(launchProfile: String): AppStore {
        val store = AppStore(folder.root.resolve("app"), open = { file ->
            if (file.name.startsWith("content-")) firstHome?.await(15, TimeUnit.SECONDS)
            file.inputStream()
        })
        store.savePlaylists(listOf(Fixtures.playlist))
        store.saveSettings(AppSettings(activePlaylistId = Fixtures.PLAYLIST_ID, launchProfileId = launchProfile))
        store.saveProfiles(listOf(me, kids))
        if (store.loadContent(Fixtures.PLAYLIST_ID) == null) {
            store.saveContent(Fixtures.PLAYLIST_ID, Fixtures.content.copy(fetchedAt = System.currentTimeMillis()))
            store.saveLibrary(mine)
        }
        return store
    }

    /** What one start showed: each Home, and how many of them were the one kept. */
    private class Start(val homes: List<HomeUiState>, val savedHomesShown: Int, val requests: List<PlayRequest>, val computations: Int = 0)

    /**
     * Ondo started on [store]: a repository and a view model, Home watched as the screen does, until Home was worked out
     * with its carousel and kept for the next start; then [act] on the view model.
     */
    private fun start(
        store: AppStore,
        now: Long = Fixtures.NOW,
        carousel: Boolean = true,
        /** Whether Home is waited to be kept before [act] (twenty seconds at most). */
        kept: Boolean = true,
        /** After [act], off the main thread: free to wait for what the view model does next. */
        after: (OndoViewModel) -> Unit = {},
        http: HttpClient = FakeHttp(emptyMap()),
        /** Each Home as the screen gets it, on the main thread. */
        shown: (HomeUiState) -> Unit = {},
        /**
         * A start that shows the Home kept: on a fast machine the catalogue may be read before that Home is drawn, which
         * then has no reason to show; so its read waits for a first Home, kept or not.
         */
        onHomeKept: Boolean = false,
        act: (OndoViewModel) -> Unit = {},
    ): Start {
        firstHome = if (onHomeKept) CountDownLatch(1) else null
        val executor = Executors.newSingleThreadExecutor { Thread(it, "main").apply { isDaemon = true } }
        val main = executor.asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val watching = CoroutineScope(SupervisorJob() + main)
        var model: OndoViewModel? = null
        var failure: Throwable? = null
        try {
            val repository = OndoRepository(store, http, scope, mainProfileName = "Me", metadata = Fixtures.metadata())
            val viewModel = runBlocking(main) { OndoViewModel(repository, labels, minutes = flowOf(now)) }
            model = viewModel
            val homes = Collections.synchronizedList(mutableListOf<HomeUiState>())
            val requests = Collections.synchronizedList(mutableListOf<PlayRequest>())
            watching.launch {
                viewModel.home.collect { home ->
                    if (home != null) {
                        homes += home
                        firstHome?.countDown()
                        shown(home)
                    }
                }
            }
            watching.launch { viewModel.playRequests.collect { requests += it } }
            val file = folder.root.resolve("app/home-${Fixtures.PLAYLIST_ID}.json")
            val deadline = System.currentTimeMillis() + 20_000
            while (System.currentTimeMillis() < deadline) {
                val state = viewModel.state.value
                val worked = viewModel.homeComputations.get() > 0 && !state.isRestoring && state.content.movies.isNotEmpty() &&
                    homes.lastOrNull()?.let { if (carousel) it.hero.isNotEmpty() else it.pending == null && !it.keptWithoutCarousel } == true
                if (worked && (file.isFile || !kept)) break
                Thread.sleep(20)
            }
            Thread.sleep(300)
            runBlocking(main) { act(viewModel) }
            Thread.sleep(300)
            after(viewModel)
            return Start(homes.toList(), viewModel.savedHomesShown.get(), requests.toList(), viewModel.homeComputations.get())
        } catch (e: Throwable) {
            failure = e
            throw e
        } finally {
            firstHome?.countDown()
            watching.cancel()
            model?.let { runBlocking(main) { it.viewModelScope.cancel() } }
            scope.cancel()
            // All of it over before the main dispatcher goes: what was under way on another thread ends on this one.
            try {
                endAndJoin(*listOfNotNull(model?.viewModelScope, scope, watching).toTypedArray(), earlier = failure)
            } finally {
                Dispatchers.resetMain()
                main.close()
                executor.shutdownNow()
            }
        }
    }

    /** Waits until [condition] holds, five seconds at most. */
    private fun waitUntil(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (!condition() && System.currentTimeMillis() < deadline) Thread.sleep(20)
    }

    /**
     * The carousel hidden in the view model: Home worked out without it at once (no place kept, Home shown) and kept so;
     * the next start shows that Home kept, never a carousel nor its place; shown again, the carousel is back at once.
     */
    @Test
    fun theCarouselHiddenIsKeptForTheNextStartAndShownAgainComesBackAtOnce() {
        val appStore = { AppStore(folder.root.resolve("app")) }
        var hiddenHome: HomeUiState? = null
        var shown = false
        start(store(launchProfile = me.id), act = { it.setHomeCarouselShown(false) }, after = { viewModel ->
            waitUntil { viewModel.home.value?.carouselHidden == true && appStore().loadHomeSnapshot(Fixtures.PLAYLIST_ID)?.hero?.isEmpty() == true }
            hiddenHome = viewModel.home.value
            shown = viewModel.homeShown
            waitUntil { RowOrder.carouselHidden(appStore().loadLibrary().rowOrder(SyncRows.HOME)?.hidden) }
        })
        val home = requireNotNull(hiddenHome)
        assertTrue("worked out without the carousel", home.carouselHidden && home.hero.isEmpty() && !home.awaitsCarousel)
        assertTrue("Home is shown (the splash goes)", shown)
        assertTrue("kept without it", appStore().loadHomeSnapshot(Fixtures.PLAYLIST_ID)?.hero?.isEmpty() == true)

        var back: HomeUiState? = null
        val again = start(store(launchProfile = me.id), carousel = false, onHomeKept = true, act = { it.setHomeCarouselShown(true) }, after = { viewModel ->
            waitUntil { viewModel.home.value?.hero?.isNotEmpty() == true }
            back = viewModel.home.value
        })
        assertTrue("Home kept is shown at the next start", again.savedHomesShown > 0)
        for (each in again.homes.filter { it.carouselHidden }) {
            assertTrue("no carousel nor its place while hidden", each.hero.isEmpty() && !each.awaitsCarousel)
        }
        assertTrue("shown again: the carousel is back at once", back?.hero?.isNotEmpty() == true)
    }

    /**
     * The first start of another day opens on that day's carousel, prepared the day before, and stays on its first title
     * once Home is worked out anew; every later start of that day shows the same carousel.
     */
    @Test
    fun theFirstStartOfADayOpensOnItsOwnCarousel() {
        fun keys(home: HomeUiState) = home.hero.map { it.item.key }
        val first = start(store(launchProfile = me.id))
        val kept = requireNotNull(AppStore(folder.root.resolve("app")).loadHomeSnapshot(Fixtures.PLAYLIST_ID))
        val next = keys(HomeSnapshots.home(kept, state.copy(isRestoring = true), Fixtures.NOW + DAY))
        assertTrue(next.isNotEmpty())
        assertFalse("other titles, or in another order", next == keys(first.homes.last()))
        val tomorrow = start(store(launchProfile = me.id), now = Fixtures.NOW + DAY, onHomeKept = true)
        assertTrue(tomorrow.savedHomesShown > 0)
        assertEquals("opens on that day's", next, keys(tomorrow.homes.first { it.hero.isNotEmpty() }))
        assertEquals("the title on screen stays", next.first(), keys(tomorrow.homes.last()).first())
        val again = start(store(launchProfile = me.id), now = Fixtures.NOW + DAY + 3_600_000L, onHomeKept = true)
        for (home in again.homes.filter { it.hero.isNotEmpty() }) assertEquals("the same all day", keys(tomorrow.homes.last()), keys(home))
    }

    /**
     * Home kept by the main profile, the next start opening the Kids profile: none of the main profile's titles in
     * progress or of its My List shows, not even while the catalogue is read. The same start on the main profile shows
     * the kept Home (the check that it is kept and used).
     */
    @Test
    fun continueWatchingNeverShowsAnotherProfiles() {
        val first = start(store(launchProfile = me.id))
        assertEquals("nothing kept before the first start", 0, first.savedHomesShown)
        val mineKeys = first.homes.last().continueWatching.map { it.key }.toSet()
        assertTrue("the main profile's titles in progress on its Home", mineKeys.isNotEmpty())
        val kept = requireNotNull(AppStore(folder.root.resolve("app")).loadHomeSnapshot(Fixtures.PLAYLIST_ID)) { "Home kept after the first start" }
        assertEquals("kept for the main profile", me.id, kept.profileId)

        val again = start(store(launchProfile = me.id), onHomeKept = true)
        assertTrue("the main profile's next start shows Home kept", again.savedHomesShown > 0)
        val firstWithHero = again.homes.first { it.hero.isNotEmpty() }
        assertEquals("Home kept: its carousel and the main profile's titles in progress", mineKeys, firstWithHero.continueWatching.map { it.key }.toSet())

        val kidsStart = start(store(launchProfile = kids.id))
        assertEquals("Home kept by another profile is not shown", 0, kidsStart.savedHomesShown)
        for (home in kidsStart.homes) {
            assertTrue("no title in progress of the main profile: ${home.continueWatching.map { it.key }}", home.continueWatching.none { it.key in mineKeys })
            assertTrue("nothing of the main profile's My List: ${home.myList.map { it.key }}", home.myList.none { it.key == "m-" + Fixtures.lastSignal.id })
        }
    }

    /**
     * Watched in the player after Home was kept (Home not on screen, so not kept again): the next start still shows Home
     * kept at once, its cards as the library has them now (the film watched further where it is now), none it no longer holds.
     */
    @Test
    fun watchingAfterHomeWasKeptStillShowsItAtTheNextStart() {
        start(store(launchProfile = me.id))
        val store = store(launchProfile = me.id)
        val northern = mine.history.first { it.itemId == Fixtures.northernLights.id }
        val watched = mine.copy(
            history = mine.history.map { if (it.key == northern.key) it.copy(position = 3_000.0, lastWatchedAt = Fixtures.NOW) else it } +
                WatchEntry(Fixtures.PLAYLIST_ID, ItemKind.MOVIE, Fixtures.longRoad.id, title = Fixtures.longRoad.name, position = 120.0, duration = 6_000.0, lastWatchedAt = Fixtures.NOW + 1L),
        )
        store.saveLibrary(watched)
        val again = start(store, onHomeKept = true)
        assertTrue("Home kept is shown", again.savedHomesShown > 0)
        val inLibrary = watched.continueWatching(Fixtures.PLAYLIST_ID).map { it.key }.toSet()
        for (home in again.homes) {
            assertTrue("every card is in the library now: ${home.continueWatching.map { it.key }}", home.continueWatching.all { it.key in inLibrary })
        }
        val first = again.homes.first { it.hero.isNotEmpty() }
        assertEquals("the film watched further, where it is now", 0.5f, first.continueWatching.first { it.key == northern.key }.progress, 0.001f)
    }

    /**
     * Home kept equal to Home worked out anew (the same titles; what the device kept of TMDb read once, never again): no
     * new state reaches the screen, yet once the catalogue is read Home is worked out whole and Home kept is retired: a
     * later change works Home out, Home kept is not shown again.
     */
    @Test
    fun homeKeptIsRetiredOnceTheCatalogueIsReadThoughNothingChanged() {
        start(store(launchProfile = me.id))
        var whole = 0L
        var shownBefore = 0
        var computedBefore = 0
        val again = start(store(launchProfile = me.id), onHomeKept = true) { viewModel ->
            whole = viewModel.workedOutWhole.get()
            shownBefore = viewModel.savedHomesShown.get()
            computedBefore = viewModel.homeComputations.get()
            viewModel.setPosterSort(PosterSort.NAME)
        }
        assertTrue("Home kept was shown", shownBefore > 0)
        assertTrue("Home worked out whole once the catalogue was read", whole != 0L)
        assertTrue("a later change works Home out: $computedBefore then ${again.computations}", again.computations > computedBefore)
        assertEquals("Home kept not shown again", shownBefore, again.savedHomesShown)
    }

    /** A series or a channel Home kept from the last start shows, no longer in the catalogue: Play plays nothing. */
    @Test
    fun aTitleNoLongerInTheCataloguePlaysNothing() {
        start(store(launchProfile = me.id))
        val gone = Series(id = "gone", name = "Gone Series", categoryId = Fixtures.seriesDrama.id, xtreamSeriesId = 404)
        val goneChannel = Channel(id = "gone", name = "Gone Channel", categoryId = Fixtures.news.id, streamUrl = "http://example.com/live/gone.m3u8")
        val started = start(store(launchProfile = me.id)) { viewModel ->
            viewModel.play(ShowcaseItem.SeriesItem(gone))
            viewModel.playChannel(ChannelRow(goneChannel, null, null, null))
            assertNull("no series made ready", viewModel.preparing.value)
        }
        assertTrue("nothing played: ${started.requests}", started.requests.isEmpty())
        // A channel of the catalogue still plays.
        val channel = Fixtures.content.channels.first()
        val playing = start(store(launchProfile = me.id)) { viewModel -> viewModel.playChannel(ChannelRow(channel, null, null, null)) }
        assertEquals("the catalogue's channel plays", 1, playing.requests.size)
    }

    /**
     * Ondo started again on the Home kept at the start before, its saved catalogue read only once the test lets it: [act]
     * on the view model while Home kept is shown and the catalogue is read; the play requests once it is read.
     */
    private fun whileTheCatalogueIsRead(
        now: Long = Fixtures.NOW,
        keptAt: Long = Fixtures.NOW,
        carousel: Boolean = true,
        /** Once the catalogue is read and nothing runs in the background any more (ten seconds at most). */
        after: (OndoViewModel) -> Unit = {},
        act: (OndoViewModel) -> Unit,
    ): List<PlayRequest> {
        start(store(launchProfile = me.id), now = keptAt, carousel = carousel)
        // That first start is over (its scopes ended, [start]): what is counted from here is the second start's only.
        secondStartFrom = CatalogueTitles.filmGroupings.get() + CatalogueTitles.filmGroupingsRestored.get()
        val gate = CountDownLatch(1)
        val gated = AppStore(folder.root.resolve("app"), open = { file ->
            if (file.name.startsWith("content-")) gate.await(20, TimeUnit.SECONDS)
            file.inputStream()
        })
        val executor = Executors.newSingleThreadExecutor { Thread(it, "main").apply { isDaemon = true } }
        val main = executor.asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val watching = CoroutineScope(SupervisorJob() + main)
        var model: OndoViewModel? = null
        var failure: Throwable? = null
        try {
            val repository = OndoRepository(gated, FakeHttp(emptyMap()), scope, mainProfileName = "Me", metadata = Fixtures.metadata())
            val viewModel = runBlocking(main) { OndoViewModel(repository, labels, minutes = flowOf(now)) }
            model = viewModel
            val requests = Collections.synchronizedList(mutableListOf<PlayRequest>())
            watching.launch { viewModel.home.collect {} }
            watching.launch { viewModel.activity.collect {} }
            watching.launch { viewModel.playRequests.collect { requests += it } }
            val shown = System.currentTimeMillis() + 10_000
            while ((viewModel.savedHomesShown.get() == 0 || viewModel.home.value == null || viewModel.activity.value == null) && System.currentTimeMillis() < shown) Thread.sleep(20)
            assertTrue("Home kept is shown", viewModel.savedHomesShown.get() > 0)
            assertTrue("the catalogue is being read", viewModel.state.value.isRestoring)
            runBlocking(main) { act(viewModel) }
            Thread.sleep(300)
            assertTrue("nothing plays before the catalogue is read: $requests", requests.isEmpty())
            gate.countDown()
            val read = System.currentTimeMillis() + 10_000
            while ((viewModel.state.value.isRestoring || viewModel.state.value.content.isEmpty) && System.currentTimeMillis() < read) Thread.sleep(20)
            Thread.sleep(500)
            val idle = System.currentTimeMillis() + 10_000
            while (viewModel.activity.value != null && System.currentTimeMillis() < idle) Thread.sleep(20)
            after(viewModel)
            return requests.toList()
        } catch (e: Throwable) {
            failure = e
            throw e
        } finally {
            gate.countDown()
            watching.cancel()
            model?.let { runBlocking(main) { it.viewModelScope.cancel() } }
            scope.cancel()
            // All of it over before the main dispatcher goes: what was under way on another thread ends on this one.
            try {
                endAndJoin(*listOfNotNull(model?.viewModelScope, scope, watching).toTypedArray(), earlier = failure)
            } finally {
                Dispatchers.resetMain()
                main.close()
            }
        }
    }

    /** A channel chosen on Home kept from the last start, before the catalogue is read: it plays once it is. */
    @Test
    fun aPlayChosenOnHomeKeptPlaysOnceTheCatalogueIsRead() {
        val channel = Fixtures.content.channels.first()
        val requests = whileTheCatalogueIsRead { it.playChannel(ChannelRow(channel, null, null, null)) }
        assertEquals("played once, after the catalogue was read", 1, requests.size)
    }

    /** The same, Home left before the catalogue is read (another page, Ondo in the background): nothing plays. */
    @Test
    fun aPlayChosenOnHomeKeptIsDroppedWhenHomeIsLeft() {
        val channel = Fixtures.content.channels.first()
        val requests = whileTheCatalogueIsRead { viewModel ->
            viewModel.playChannel(ChannelRow(channel, null, null, null))
            viewModel.cancelHeldPlay()
        }
        assertTrue("nothing played: $requests", requests.isEmpty())
    }

    /**
     * The catalogues grouped (by reading their titles or from groups kept) when the second start of
     * [whileTheCatalogueIsRead] began, the first one over: the counters are the app's, shared by every view model, and
     * the first start groups its catalogue as often as its catalogue is replaced.
     */
    private var secondStartFrom = 0

    /**
     * The first start of a day (a TV is opened once an evening): Home kept the day before is on screen, its carousel and
     * its rows, while the saved catalogue is still being read. It waits for nothing: no catalogue, no grouping of its
     * films, no network. Before, Home of another day was left unused, and the start showed a wheel until the whole
     * catalogue was read and sorted.
     */
    @Test
    fun theFirstStartOfADayShowsHomeKeptBeforeTheCatalogueIsRead() {
        var shown: HomeUiState? = null
        var groupings = 0
        var said: BackgroundActivity? = null
        var saidOnceRead: BackgroundActivity? = BackgroundActivity(BackgroundWork.READING_PLAYLIST)
        var groupedOnceRead = 0
        whileTheCatalogueIsRead(
            now = Fixtures.NOW + DAY,
            after = {
                saidOnceRead = it.activity.value
                groupedOnceRead = CatalogueTitles.filmGroupings.get() + CatalogueTitles.filmGroupingsRestored.get()
            },
        ) { viewModel ->
            shown = viewModel.home.value
            said = viewModel.activity.value
            groupings = CatalogueTitles.filmGroupings.get() + CatalogueTitles.filmGroupingsRestored.get()
        }
        // What goes on behind Home kept is said on the top bar, and no longer once it is over.
        assertEquals("the catalogue's read is said while Home kept shows", BackgroundWork.READING_PLAYLIST, said?.work)
        assertNull("nothing said once the catalogue is read and sorted", saidOnceRead)
        val home = requireNotNull(shown) { "Home on screen while the catalogue is read" }
        assertTrue("its carousel", home.hero.isNotEmpty())
        assertTrue("its rows", home.shownRows.isNotEmpty())
        assertTrue("drawn while the catalogue is read", home.isRestoring)
        assertNull("it waits for nothing", home.pending)
        // Counted from the second start's beginning: Home kept showed before any catalogue was grouped, by any path.
        assertEquals("no catalogue grouped before Home kept showed", secondStartFrom, groupings)
        // The count does see this start's grouping: it moved once the catalogue was read (so the zero above is not empty).
        assertTrue("the catalogue grouped once read: $secondStartFrom then $groupedOnceRead", groupedOnceRead > secondStartFrom)
    }

    /**
     * A playlist without a carousel (no title released lately): its Home is kept too, and the next start shows its rows
     * while the catalogue is read, with no place kept for a carousel. Before, such a playlist kept nothing, and every
     * start showed a wheel.
     */
    @Test
    fun aPlaylistWithoutACarouselShowsItsRowsAtTheNextStart() {
        val later = Fixtures.NOW + 400 * DAY
        var shown: HomeUiState? = null
        whileTheCatalogueIsRead(now = later, keptAt = later, carousel = false) { viewModel -> shown = viewModel.home.value }
        val home = requireNotNull(shown) { "Home on screen while the catalogue is read" }
        assertTrue("no carousel", home.hero.isEmpty())
        assertTrue("kept without one", home.keptWithoutCarousel)
        assertTrue("its rows", home.shownRows.isNotEmpty())
        assertFalse("no place kept for a carousel", home.awaitsCarousel)
    }

    /** TMDb as a test answers it: nothing found for any title ([answers]), or out of reach. Every address asked is kept. */
    private class Tmdb(private val answers: Boolean) : HttpClient {
        val asked: MutableList<String> = Collections.synchronizedList(mutableListOf())

        override suspend fun get(url: String, headers: Map<String, String>): ByteArray {
            if (!url.startsWith("https://api.themoviedb.org/")) throw HttpException.BadStatus(404)
            asked += url.substringBefore('?')
            if (!answers) throw java.net.UnknownHostException("api.themoviedb.org")
            // A title's search finds nothing: an answer, kept as "not found". Anything else: no such page.
            if (url.startsWith("https://api.themoviedb.org/3/search/")) return """{"results":[]}""".encodeToByteArray()
            throw HttpException.BadStatus(404)
        }

        fun searches() = asked.count { it.startsWith("https://api.themoviedb.org/3/search/") }
    }

    /** A store with a TMDb token and a movie of the year [at], which TMDb was never asked about: its release is asked. */
    private fun storeWithATitleToAsk(at: Long): AppStore {
        val store = store(launchProfile = me.id)
        store.saveSettings(
            AppSettings(activePlaylistId = Fixtures.PLAYLIST_ID, launchProfileId = me.id, serviceKeys = listOf(SyncKey(SyncKey.TMDB, "example-token", 1))),
        )
        val year = java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneOffset.UTC).year
        val first = Fixtures.content.movies.first()
        val recent = first.copy(id = "recent", name = "Example Recent Film", streamUrl = "https://example.com/movie/recent.mp4", year = year, addedAt = at / 1000 - 86_400)
        store.saveContent(Fixtures.PLAYLIST_ID, Fixtures.content.copy(movies = Fixtures.content.movies + recent, fetchedAt = System.currentTimeMillis()))
        return store
    }

    private val keptHome get() = folder.root.resolve("app/home-${Fixtures.PLAYLIST_ID}.json")

    /**
     * With a TMDb token, a Home without a carousel is not kept while the release dates that could bring one are still
     * to be asked: kept then, a start after a kill would show its rows with no place for a carousel, and the carousel
     * would push them down as it came. Once TMDb answered for each title asked (here: not found), it is kept.
     */
    @Test
    fun homeWithoutACarouselIsKeptOnlyOnceItsReleaseDatesWereAsked() {
        val later = Fixtures.NOW + 400 * DAY
        val tmdb = Tmdb(answers = true)
        var keptBefore = true
        var wholeBefore: HomeUiState? = null
        start(
            storeWithATitleToAsk(later), now = later, carousel = false, kept = false, http = tmdb,
            after = { viewModel ->
                val asking = viewModel.viewModelScope.launch { viewModel.fillCarouselReleases() }
                val deadline = System.currentTimeMillis() + 15_000
                while (!keptHome.isFile && System.currentTimeMillis() < deadline) Thread.sleep(20)
                asking.cancel()
            },
        ) { viewModel ->
            wholeBefore = viewModel.home.value
            keptBefore = keptHome.isFile
        }
        val whole = requireNotNull(wholeBefore) { "Home worked out" }
        assertTrue("no carousel: ${whole.hero.size}", whole.hero.isEmpty())
        assertNull("whole", whole.pending)
        assertFalse("not kept while its release dates are still to be asked", keptBefore)
        assertTrue("TMDb was asked: ${tmdb.asked}", tmdb.searches() > 0)
        assertTrue("kept once TMDb answered", keptHome.isFile)
        assertTrue("without a carousel", requireNotNull(AppStore(folder.root.resolve("app")).loadHomeSnapshot(Fixtures.PLAYLIST_ID)).hero.isEmpty())
    }

    /**
     * The release dates asked each time Ondo is back on screen (from the player too): the titles' keys in the store, read
     * from their names, are read off the main thread, and once per title.
     */
    @Test
    fun theKeysOfTheReleasesToAskAreReadOnceAndNeverOnTheMainThread() {
        val later = Fixtures.NOW + 400 * DAY
        val tmdb = Tmdb(answers = true)
        val threads = Collections.synchronizedList(mutableListOf<String>())
        var readFirst = 0
        start(
            storeWithATitleToAsk(later), now = later, carousel = false, kept = false, http = tmdb,
            after = { viewModel ->
                viewModel.onKeysRead = { threads += Thread.currentThread().name }
                val first = viewModel.viewModelScope.launch { viewModel.fillCarouselReleases() }
                waitUntil { tmdb.searches() > 0 }
                first.cancel()
                readFirst = threads.size
                // Back on screen: asked again from the start.
                val again = viewModel.viewModelScope.launch { viewModel.fillCarouselReleases() }
                Thread.sleep(OndoViewModel.CAROUSEL_FILL_DELAY_MS + 1_000)
                again.cancel()
            },
        )
        assertTrue("the titles' keys were read: $readFirst", readFirst > 0)
        assertEquals("read on the main thread", emptyList<String>(), threads.filter { it.startsWith("main") })
        assertEquals("read again for the same titles", readFirst, threads.size)
    }

    /**
     * Once TMDb answered for the catalogue's releases, coming back on screen (from a channel, a film) looks for them no
     * more: neither the catalogue's titles nor the store are gone through again.
     */
    @Test
    fun theReleasesOnceAnsweredAreNotLookedForAgainOnEachReturn() {
        val later = Fixtures.NOW + 400 * DAY
        var rounds = 0
        start(
            storeWithATitleToAsk(later), now = later, carousel = false, kept = false, http = Tmdb(answers = true),
            after = { viewModel ->
                val first = viewModel.viewModelScope.launch { viewModel.fillCarouselReleases() }
                waitUntil { keptHome.isFile }
                first.cancel()
                repeat(2) {
                    val again = viewModel.viewModelScope.launch { viewModel.fillCarouselReleases() }
                    Thread.sleep(OndoViewModel.CAROUSEL_FILL_DELAY_MS + 500)
                    again.cancel()
                }
                rounds = viewModel.carouselRounds.get()
            },
        )
        assertEquals("rounds over the catalogue", 1, rounds)
    }

    /**
     * TMDb out of reach while the release dates are asked: nothing was answered, a carousel may still come at a later
     * try, and the Home without one is not kept (asking, failing, then keeping it all the same would be the same early
     * keep).
     */
    @Test
    fun homeWithoutACarouselIsNotKeptWhenTmdbDidNotAnswer() {
        val later = Fixtures.NOW + 400 * DAY
        val tmdb = Tmdb(answers = false)
        start(
            storeWithATitleToAsk(later), now = later, carousel = false, kept = false, http = tmdb,
            after = { viewModel ->
                val asking = viewModel.viewModelScope.launch { viewModel.fillCarouselReleases() }
                // Until every title was asked: no request for two seconds (fifteen at most).
                val deadline = System.currentTimeMillis() + 15_000
                var asked = -1
                var since = System.currentTimeMillis()
                while (System.currentTimeMillis() < deadline) {
                    val now = tmdb.asked.size
                    if (now != asked) {
                        asked = now
                        since = System.currentTimeMillis()
                    } else if (asked > 0 && System.currentTimeMillis() - since > 2_000) break
                    Thread.sleep(50)
                }
                asking.cancel()
            },
        )
        assertTrue("TMDb was asked: ${tmdb.asked}", tmdb.asked.isNotEmpty())
        assertFalse("not kept: its release dates are still unknown", keptHome.isFile)
    }

    /**
     * Nothing kept from a last start: every Home shown before the carousel keeps its place and says which step it is at,
     * from the catalogue's read to the carousel's pick; the rows worked out before the carousel no longer take its place
     * away (they did: the rows came up, then down again when the carousel showed). The catalogue is read only once the
     * screen has the Home that waits for it: read before Home was first looked at, it leaves no step to say, the first
     * Home shown being whole.
     */
    @Test
    fun withoutHomeKeptEveryHomeBeforeTheCarouselKeepsItsPlace() {
        store(launchProfile = me.id)
        val waiting = CountDownLatch(1)
        val gated = AppStore(folder.root.resolve("app"), open = { file ->
            if (file.name.startsWith("content-")) waiting.await(15, TimeUnit.SECONDS)
            file.inputStream()
        })
        val first = start(gated, shown = { if (it.pending == HomeStep.READING) waiting.countDown() })
        assertEquals("nothing kept before the first start", 0, first.savedHomesShown)
        val before = first.homes.takeWhile { it.hero.isEmpty() }
        for (home in before) {
            assertTrue("the carousel's place kept at ${home.pending} (restoring ${home.isRestoring}, rows ${home.shownRows})", home.awaitsCarousel)
            assertTrue("a step to say, not a bare wheel", home.pending != null)
        }
        // Homes are sampled from a conflated flow, so a quick later step may be skipped; the steps seen never go back.
        val steps = before.mapNotNull { it.pending }
        assertEquals("the steps come in order: $steps", steps.sortedBy { it.ordinal }, steps)
        assertEquals("a step said before the carousel, from the catalogue's read: $steps", HomeStep.READING, steps.firstOrNull())
        val whole = first.homes.last()
        assertTrue("then its carousel", whole.hero.isNotEmpty())
        assertNull("Home whole waits for nothing", whole.pending)
    }

    private companion object {
        const val DAY = 86_400_000L
    }
}
