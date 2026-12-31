package com.markedoe.ondo.ui

import androidx.lifecycle.viewModelScope
import com.markedoe.ondo.Fixtures
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.ReleasedLately
import com.markedoe.ondo.core.library.CarouselMemory
import com.markedoe.ondo.core.library.RecentReleases
import com.markedoe.ondo.core.model.Movie
import com.markedoe.ondo.core.model.Profile
import com.markedoe.ondo.data.AppSettings
import com.markedoe.ondo.data.AppStore
import com.markedoe.ondo.data.FakeHttp
import com.markedoe.ondo.data.ItemKind
import com.markedoe.ondo.data.OndoRepository
import com.markedoe.ondo.data.WatchEntry
import com.markedoe.ondo.data.identity
import com.markedoe.ondo.ui.model.ShowcaseItem
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Home's carousel from one day to the next in the view model: when it changes, what it remembers and for whom. */
@OptIn(ExperimentalCoroutinesApi::class)
class CarouselDaysTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val folder = TemporaryFolder()

    private val content = Fixtures.content.copy(
        movies = (1..60).map { Movie(id = "n$it", name = "New Film $it", categoryId = Fixtures.drama.id, year = 2025, streamUrl = "http://example.com/movie/$it.mp4") },
        series = emptyList(),
    )
    private val kids = Profile(id = "22222222-2222-2222-2222-222222222222", name = "Kids", isKids = true)
    private val file get() = folder.root.resolve("carousel-library.json")

    /** The device's clock (every minute of the app's), and the time since it started, which setting the clock leaves alone. */
    private val minutes = MutableStateFlow(Fixtures.NOW)
    private var elapsed = 1_000L

    private fun passes(time: Long) {
        elapsed += time
        minutes.value += time
    }

    private fun TestScope.repository(): OndoRepository {
        val store = AppStore(folder.root)
        store.savePlaylists(listOf(Fixtures.playlist))
        store.saveSettings(AppSettings(activePlaylistId = Fixtures.PLAYLIST_ID, launchProfileId = Profile.DEFAULT_ID))
        store.saveProfiles(listOf(Profile.main("Me"), kids))
        if (store.loadContent(Fixtures.PLAYLIST_ID) == null) store.saveContent(Fixtures.PLAYLIST_ID, content)
        return OndoRepository(
            store, FakeHttp(emptyMap()), backgroundScope, io = StandardTestDispatcher(testScheduler), matching = Dispatchers.Unconfined, mainProfileName = "Me",
            metadata = ReleasedLately { content },
        )
    }

    /** Ondo started on what the last start kept: each different carousel Home showed, in their order. */
    private inner class Ondo(private val scope: TestScope, val repository: OndoRepository) {
        val pictures = mutableListOf<String>()
        val model = OndoViewModel(
            repository, Labels(), clock = { minutes.value }, computation = main, minutes = minutes, keepPicture = { pictures += it }, elapsed = { elapsed },
        ).also { models += it }
        val carousels = mutableListOf<List<String>>()
        private var screen: Job? = null

        fun titles() = model.home.value?.hero.orEmpty().map { it.item.identity }
        fun pages() = model.home.value!!.hero
        fun memory() = AppStore(folder.root).loadCarousel("library")
        private fun kept() = AppStore(folder.root).loadHomeSnapshot(Fixtures.PLAYLIST_ID)

        fun showsHome() {
            carousels.clear()
            screen = scope.backgroundScope.launch {
                model.home.collect { home -> home?.hero?.map { it.item.identity }?.takeIf { it.isNotEmpty() && it != carousels.lastOrNull() }?.let(carousels::add) }
            }
        }

        fun leavesHome() {
            screen?.cancel()
            scope.advanceTimeBy(6_000)
        }

        /** Home worked out whole, its carousel the day's and kept with the next one. */
        fun settles(day: String) = scope.settleUntil("the carousel of $day") {
            titles().size == 15 && memory()?.plans?.singleOrNull()?.let { it.day == RecentReleases.epochDay(day) && it.ids.take(15) == titles() } == true &&
                kept()?.let { it.day == day && it.nextHero.isNotEmpty() } == true
        }

        fun looksAt(pages: Int) {
            val before = memory()!!.shown.count { it.days > 0 }
            pages().take(pages).forEach(model::carouselSeen)
            scope.settleUntil("what was seen is kept") { memory()!!.shown.count { it.days > 0 } >= minOf(pages, 15) && (pages == 0 || memory()!!.shown.count { it.days > 0 } >= before) }
        }

        fun ends() = model.viewModelScope.cancel()
    }

    private val main = StandardTestDispatcher()
    private val models = mutableListOf<OndoViewModel>()

    private fun days(test: suspend TestScope.() -> Unit) {
        Dispatchers.setMain(main)
        try {
            runTest(main) { test() }
        } finally {
            models.forEach { it.viewModelScope.cancel() }
            Dispatchers.resetMain()
        }
    }

    private fun TestScope.start() = Ondo(this, repository())

    private fun dayOf(time: Long) = SelectionRows.day(time)

    private fun TestScope.settleUntil(what: String, done: () -> Boolean) {
        repeat(1_000) {
            if (done()) return
            repeat(20) { testScheduler.runCurrent() }
            Thread.sleep(5)
        }
        throw AssertionError("never: $what")
    }

    /**
     * The carousel of a day stays while Home is on screen, past midnight too, and what is seen of it then is still that
     * day's; it is another once Home is back, and then the same all that day. Each profile has its own, gone with it.
     */
    @Test
    fun theCarouselChangesOnceHomeIsBackOnAnotherDay() = days {
        val ondo = start()
        ondo.showsHome()
        ondo.settles(dayOf(Fixtures.NOW))
        val evening = ondo.titles()
        ondo.looksAt(3)
        assertEquals(evening.take(3).toSet(), ondo.memory()!!.shown.filter { it.days > 0 }.map { it.id }.toSet())
        assertTrue("its release too", ondo.memory()!!.shown.filter { it.days > 0 }.all { it.released != null })
        val written = file.lastModified() to file.length()
        ondo.looksAt(3)
        assertEquals("the next day's picture, once", 1, ondo.pictures.size)

        passes(DAY)
        settleUntil("the next day on Home") { ondo.model.home.value?.now == minutes.value }
        ondo.looksAt(3)
        assertEquals("nothing moves under the viewer at midnight", evening, ondo.titles())
        repeat(20) { testScheduler.runCurrent() }
        assertEquals("an evening past midnight is one day", written, file.lastModified() to file.length())

        ondo.leavesHome()
        ondo.showsHome()
        ondo.settles(dayOf(minutes.value))
        val morning = ondo.titles()
        assertOtherTitles(evening, morning)
        ondo.model.toggleMyList(ondo.pages().first().item)
        passes(3_600_000L)
        settleUntil("worked out again") { ondo.model.home.value?.let { it.now == minutes.value && it.hero.first().inMyList } == true }
        assertEquals("the same all day", morning, ondo.titles())

        // Another profile: nothing of the first one's.
        val repository = ondo.repository
        repository.switchProfile(kids.id)
        settleUntil("the other profile's") { AppStore(folder.root).loadCarousel(kids.libraryDocumentName)?.plans?.isNotEmpty() == true }
        assertTrue("it has seen nothing", repository.carouselMemory(kids.id).shown.all { it.days == 0 })
        repository.deleteProfile(kids.id)
        settleUntil("gone with the profile") { AppStore(folder.root).loadCarousel(kids.libraryDocumentName) == null }
        repository.updateCarousel(kids.id) { it.seeing("movie:late", null, false, 1) }
        repeat(20) { testScheduler.runCurrent() }
        assertNull("never written again", AppStore(folder.root).loadCarousel(kids.libraryDocumentName))
        assertEquals("the first one's still there", 3, ondo.memory()!!.shown.count { it.days > 0 })
    }

    private fun assertOtherTitles(before: List<String>, now: List<String>) {
        assertEquals(15, now.size)
        assertTrue("other first titles", now.take(3).none { it in before })
        assertTrue("two thirds are others", now.count { it !in before } >= 10)
    }

    /**
     * Whatever was looked at the day before (nothing, one page, three), Ondo opens on other titles the next day, killed
     * meanwhile or not; and the carousel shown at once is the one that stays once the catalogue is read.
     */
    @Test
    fun eachDayOpensOnOtherTitlesWhichStay() = days {
        var ondo = start()
        ondo.showsHome()
        ondo.settles(dayOf(Fixtures.NOW))
        for ((pages, killed) in listOf(0 to true, 1 to true, 3 to true, 0 to false, 1 to false, 3 to false)) {
            val before = ondo.titles()
            ondo.looksAt(pages)
            repeat(50) { testScheduler.runCurrent() }
            ondo.leavesHome()
            passes(DAY)
            if (killed) {
                ondo.ends()
                ondo = start()
            }
            ondo.showsHome()
            ondo.settles(dayOf(minutes.value))
            assertOtherTitles(before, ondo.titles())
            if (killed) {
                assertTrue("Home kept was shown", ondo.model.savedHomesShown.get() > 0)
                assertEquals("$pages seen: the carousel first shown is the day's", listOf(ondo.titles()), ondo.carousels.toList())
            }
        }
    }

    /** A title of the carousel prepared for the next day, started before: it is in neither carousel of that day. */
    @Test
    fun aTitleStartedSinceLeavesTheCarouselPrepared() = days {
        var ondo = start()
        ondo.showsHome()
        ondo.settles(dayOf(Fixtures.NOW))
        val next = AppStore(folder.root).loadHomeSnapshot(Fixtures.PLAYLIST_ID)!!.nextHero
        ondo.ends()
        repeat(20) { testScheduler.runCurrent() }
        val started = next[1].title.movie!!
        val entry = WatchEntry(Fixtures.PLAYLIST_ID, ItemKind.MOVIE, started.id, title = started.name, position = 600.0, duration = 6_000.0, lastWatchedAt = minutes.value)
        AppStore(folder.root).saveLibrary(AppStore(folder.root).loadLibrary().recordStart(entry))
        passes(DAY)
        ondo = start()
        ondo.showsHome()
        ondo.settles(dayOf(minutes.value))
        assertTrue("Home kept was shown", ondo.model.savedHomesShown.get() > 0)
        val left = next.map { ShowcaseItem.MovieItem(it.title.movie!!).identity } - ShowcaseItem.MovieItem(started).identity
        assertEquals("at once", left, ondo.carousels.first())
        assertEquals("another one only after them", left, ondo.titles().take(14))
        assertFalse(ShowcaseItem.MovieItem(started).identity in ondo.titles())
    }

    /** Back from a film after midnight: the new day's carousel, opening on the title that was on screen. */
    @Test
    fun backFromAFilmPastMidnightTheTitleOnScreenStays() = days {
        val ondo = start()
        ondo.showsHome()
        ondo.settles(dayOf(Fixtures.NOW))
        val evening = ondo.titles()
        ondo.model.carouselShown(ondo.pages()[4])
        ondo.repository.playerOpened()
        ondo.leavesHome()
        passes(DAY)
        ondo.repository.playerClosed()
        ondo.showsHome()
        ondo.settles(dayOf(minutes.value))
        assertEquals("it stays, first", evening[4], ondo.titles().first())
        assertTrue("the others are the new day's", ondo.titles().drop(1).take(9).none { it in evening })
        // The next day, no film meanwhile: nothing is held.
        val before = ondo.titles()
        ondo.leavesHome()
        passes(DAY)
        ondo.showsHome()
        ondo.settles(dayOf(minutes.value))
        assertOtherTitles(before, ondo.titles())
    }

    /**
     * Started before the time came from the network, the clock years behind: the last day's carousel, nothing chosen under
     * the wrong date; the day's own as soon as the clock is right. Set forward by mistake then back: nothing is lost.
     */
    @Test
    fun aClockSetAfterTheStartChoosesTheDaysCarousel() = days {
        var ondo = start()
        ondo.showsHome()
        ondo.settles(dayOf(Fixtures.NOW))
        val first = ondo.titles()
        val memory = ondo.memory()
        ondo.ends()

        val right = Fixtures.NOW + DAY
        minutes.value = 86_400_000L * 365
        elapsed = 5_000L
        ondo = start()
        ondo.showsHome()
        settleUntil("worked out") { ondo.model.homeComputations.get() > 0 && ondo.titles().isNotEmpty() }
        repeat(50) { testScheduler.runCurrent() }
        assertEquals("the last day's", listOf(first), ondo.carousels.toList())
        assertEquals("nothing chosen nor lost", memory, ondo.memory())
        minutes.value = right
        elapsed += 60_000L
        ondo.settles(dayOf(right))
        val second = ondo.titles()
        assertOtherTitles(first, second)

        // A clock years ahead: no release is recent then. Right again, today's carousel and what was seen are still there.
        ondo.looksAt(3)
        val seen = ondo.memory()!!.shown.toSet()
        minutes.value = right + 900 * DAY
        elapsed += 60_000L
        settleUntil("far ahead") { ondo.model.home.value?.now == minutes.value }
        minutes.value = right + 120_000L
        elapsed += 60_000L
        ondo.settles(dayOf(right))
        assertEquals(second, ondo.titles())
        assertEquals(seen, ondo.memory()!!.shown.toSet())
    }

    /** The memory at its largest stays a small document, read and written in a moment. */
    @Test
    fun theDocumentStaysSmall() {
        var memory = CarouselMemory()
        for (day in 0 until 40L) {
            val titles = (0 until 15).map { "movie:a film with a rather long title ${day * 15 + it}|2025" }
            memory = titles.fold(memory.planning(Fixtures.PLAYLIST_ID, 20_000L + day, titles)) { seen, title -> seen.seeing(title, 20_000L, false, 20_000L + day) }
        }
        assertEquals(CarouselMemory.LIMIT, memory.shown.size)
        val store = AppStore(folder.root)
        store.saveCarousel("library", memory)
        assertEquals(memory, store.loadCarousel("library"))
        assertTrue("${file.length()} bytes", file.length() in 1..80_000)
        file.writeText("{")
        assertNull("one that cannot be read is made again", store.loadCarousel("library"))
        assertFalse(file.exists())
    }

    private companion object {
        val DAY: Long = TimeUnit.DAYS.toMillis(1)
    }
}
