package com.markedoe.ondo.ui

import androidx.lifecycle.viewModelScope
import com.markedoe.ondo.Fixtures
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.ReleasedLately
import com.markedoe.ondo.core.library.CarouselMemory
import com.markedoe.ondo.core.model.Movie
import com.markedoe.ondo.core.model.Profile
import com.markedoe.ondo.data.AppSettings
import com.markedoe.ondo.data.AppStore
import com.markedoe.ondo.data.FakeHttp
import com.markedoe.ondo.data.OndoRepository
import com.markedoe.ondo.data.identity
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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

    private fun TestScope.repository(): OndoRepository {
        val store = AppStore(folder.root)
        store.savePlaylists(listOf(Fixtures.playlist))
        store.saveSettings(AppSettings(activePlaylistId = Fixtures.PLAYLIST_ID, launchProfileId = Profile.DEFAULT_ID))
        store.saveProfiles(listOf(Profile.main("Me"), kids))
        store.saveContent(Fixtures.PLAYLIST_ID, content)
        return OndoRepository(
            store, FakeHttp(emptyMap()), backgroundScope, io = StandardTestDispatcher(testScheduler), matching = Dispatchers.Unconfined, mainProfileName = "Me",
            metadata = ReleasedLately { content },
        )
    }

    private fun TestScope.settleUntil(what: String, done: () -> Boolean) {
        repeat(1_000) {
            if (done()) return
            repeat(20) { testScheduler.runCurrent() }
            Thread.sleep(5)
        }
        throw AssertionError("never: $what")
    }

    /**
     * The carousel of a day stays while Home is on screen, past midnight too; it is another once Home is back, without the
     * titles seen, and then the same all that day. Each profile has its own, gone with it.
     */
    @Test
    fun theCarouselChangesOnceHomeIsBackOnAnotherDay() {
        val main = StandardTestDispatcher()
        Dispatchers.setMain(main)
        var model: OndoViewModel? = null
        try {
            runTest(main) {
                val repository = repository()
                val minutes = MutableStateFlow(Fixtures.NOW)
                val pictures = mutableListOf<String>()
                val viewModel = OndoViewModel(repository, Labels(), clock = { minutes.value }, computation = main, minutes = minutes, keepPicture = { pictures += it })
                model = viewModel
                fun titles() = viewModel.home.value?.hero.orEmpty().map { it.item.identity }
                fun memory() = AppStore(folder.root).loadCarousel("library")
                val onScreen = backgroundScope.launch { viewModel.home.collect {} }
                settleUntil("the first carousel") { titles().size == 15 && memory()?.plans?.isNotEmpty() == true }
                val evening = titles()
                val seen = viewModel.home.value!!.hero.take(3)
                seen.forEach(viewModel::carouselSeen)
                settleUntil("what was seen is kept") { memory()?.shown?.size == 3 }
                assertEquals(seen.map { it.item.identity }.toSet(), memory()!!.shown.map { it.id }.toSet())
                assertTrue("its release too", memory()!!.shown.all { it.released != null })
                val written = file.lastModified() to file.length()
                seen.forEach(viewModel::carouselSeen)
                assertEquals("the next day's picture, once", 1, pictures.size)

                minutes.value = Fixtures.NOW + DAY
                settleUntil("the next day on Home") { viewModel.home.value?.now == minutes.value }
                assertEquals("nothing moves under the viewer at midnight", evening, titles())
                assertEquals("nothing written again for what was already known", written, file.lastModified() to file.length())

                // Home left (a film), then back.
                onScreen.cancel()
                advanceTimeBy(6_000)
                backgroundScope.launch { viewModel.home.collect {} }
                settleUntil("another carousel") { titles().size == 15 && titles() != evening }
                val morning = titles()
                assertEquals(15, morning.size)
                assertTrue("the titles never seen first", morning.none { title -> seen.any { it.item.identity == title } })
                settleUntil("it is that day's") { memory()?.plans?.single()?.ids == morning }
                viewModel.toggleMyList(viewModel.home.value!!.hero.first().item)
                minutes.value += 3_600_000L
                settleUntil("worked out again") { viewModel.home.value?.let { it.now == minutes.value && it.hero.first().inMyList } == true }
                assertEquals("the same all day", morning, titles())

                // Another profile: nothing of the first one's.
                repository.switchProfile(kids.id)
                settleUntil("the other profile's") { AppStore(folder.root).loadCarousel(kids.libraryDocumentName)?.plans?.isNotEmpty() == true }
                assertTrue("it has seen nothing", repository.carouselMemory(kids.id).shown.isEmpty())
                repository.deleteProfile(kids.id)
                settleUntil("gone with the profile") { AppStore(folder.root).loadCarousel(kids.libraryDocumentName) == null }
                repository.updateCarousel(kids.id) { it.seeing("movie:late", null, false, 1) }
                repeat(20) { testScheduler.runCurrent() }
                assertNull("never written again", AppStore(folder.root).loadCarousel(kids.libraryDocumentName))
                assertEquals("the first one's still there", 3, memory()!!.shown.size)
            }
        } finally {
            model?.viewModelScope?.cancel()
            Dispatchers.resetMain()
        }
    }

    /** The memory at its largest stays a small document, read and written in a moment. */
    @Test
    fun theDocumentStaysSmall() {
        var memory = CarouselMemory()
        for (index in 0 until 600) memory = memory.seeing("movie:a film with a rather long title $index|2025", 20_000L, false, 20_000L + index / 20)
        val store = AppStore(folder.root)
        store.saveCarousel("library", memory)
        assertEquals(memory, store.loadCarousel("library"))
        assertTrue("${file.length()} bytes", file.length() in 1..64_000)
        file.writeText("{")
        assertNull("one that cannot be read is made again", store.loadCarousel("library"))
        assertFalse(file.exists())
    }

    private companion object {
        val DAY: Long = TimeUnit.DAYS.toMillis(1)
    }
}
