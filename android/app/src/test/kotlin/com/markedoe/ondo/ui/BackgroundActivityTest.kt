package com.markedoe.ondo.ui

import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.ui.screens.HomeUiState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * What a TV's top bar says Ondo does in the background ([BackgroundActivity.of]): one activity of all that run, the one
 * the viewer waits for most first, and nothing when nothing runs or before a playlist exists.
 */
class BackgroundActivityTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    private fun of(
        ready: Boolean = true,
        noPlaylist: Boolean = false,
        loading: Boolean = false,
        restoring: Boolean = false,
        noCatalogue: Boolean = false,
        sorting: Boolean = false,
        guideLoading: Boolean = false,
        fetching: Pair<Int, Int>? = null,
    ) = BackgroundActivity.of(ready, noPlaylist, loading, restoring, noCatalogue, sorting, guideLoading, fetching)

    @Test
    fun nothingRunsNothingSaid() {
        assertNull(of())
        assertNull("before the saved playlists are read", of(ready = false, restoring = true, loading = true, sorting = true))
        assertNull("no playlist yet: the welcome screen says it itself", of(noPlaylist = true, loading = true, noCatalogue = true))
    }

    @Test
    fun eachWorkHasItsOwnWords() {
        assertEquals(BackgroundWork.READING_PLAYLIST, of(restoring = true, noCatalogue = true)?.work)
        assertEquals("nothing of the playlist on the device", BackgroundWork.DOWNLOADING_PLAYLIST, of(loading = true, noCatalogue = true)?.work)
        assertEquals("its catalogue on screen meanwhile", BackgroundWork.UPDATING_PLAYLIST, of(loading = true)?.work)
        assertEquals(BackgroundWork.SORTING_TITLES, of(sorting = true)?.work)
        assertEquals(BackgroundWork.LOADING_GUIDE, of(guideLoading = true)?.work)
        assertEquals(BackgroundActivity(BackgroundWork.FETCHING_DETAILS, 12, 300), of(fetching = 12 to 300))
        assertEquals("details without a count", BackgroundActivity(BackgroundWork.FETCHING_DETAILS), of(fetching = 0 to 0))
    }

    /** Several at once: the playlist first, then its sorting, then the guide, then the details. */
    @Test
    fun theOneTheViewerWaitsForMostIsSaid() {
        assertEquals(BackgroundWork.UPDATING_PLAYLIST, of(loading = true, restoring = true, sorting = true, guideLoading = true, fetching = 1 to 2)?.work)
        assertEquals(BackgroundWork.READING_PLAYLIST, of(restoring = true, sorting = true, guideLoading = true, fetching = 1 to 2)?.work)
        assertEquals(BackgroundWork.SORTING_TITLES, of(sorting = true, guideLoading = true, fetching = 1 to 2)?.work)
        assertEquals(BackgroundWork.LOADING_GUIDE, of(guideLoading = true, fetching = 1 to 2)?.work)
    }

    /** The steps of a start without Home kept, in their order, three of them. */
    @Test
    fun theStepsOfAStartAreNumbered() {
        assertEquals(1, HomeStep.READING.number)
        assertEquals(1, HomeStep.DOWNLOADING.number)
        assertEquals(2, HomeStep.SORTING.number)
        assertEquals(3, HomeStep.FINISHING.number)
        assertEquals(HomeStep.entries.maxOf { it.number }, HomeStep.COUNT)
    }

    /**
     * The step "sorting" is said on the Home that waits on screen, for the profile and the playlist it was made for
     * only: a profile or a playlist changed while that Home waited never shows its rows again under the new one's steps.
     */
    @Test
    fun theSortingStepIsNeverSaidOnAnotherProfilesOrPlaylistsHome() {
        val mine = HomeOwner("playlist-a", "me")
        val waiting = HomeUiState(playlistName = "Example Playlist", isRestoring = true, pending = HomeStep.READING)
        assertEquals("the same Home, at the step sorting", waiting.copy(pending = HomeStep.SORTING), atSortingStep(waiting, mine, mine))
        assertEquals(HomeStep.SORTING, atSortingStep(waiting.copy(pending = HomeStep.DOWNLOADING), mine, mine)?.pending)
        assertNull("another profile's Home", atSortingStep(waiting, mine, HomeOwner("playlist-a", "kids")))
        assertNull("another playlist's Home", atSortingStep(waiting, mine, HomeOwner("playlist-b", "me")))
        assertNull("whose it was is not known", atSortingStep(waiting, null, mine))
        assertNull("no Home on screen", atSortingStep(null, mine, mine))
        assertNull("a Home that waits for nothing (the one kept from the last start)", atSortingStep(waiting.copy(pending = null), mine, mine))
        assertNull("said already", atSortingStep(waiting.copy(pending = HomeStep.SORTING), mine, mine))
    }

    private fun fetching(done: Int) = BackgroundActivity(BackgroundWork.FETCHING_DETAILS, done, 300)

    /**
     * A count that goes up every 100 ms (details fetched ahead), said after 300 ms: the wait is for the change from
     * nothing to something only, not for each new value. The line shows 300 ms after the first value, with the value of
     * that moment, then follows every change at once, and goes at once when the work ends. (Each new value used to
     * start the wait again: the line never showed.)
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aCountChangingFasterThanTheWaitIsSaidAfterTheWaitAndFollowed() = runTest {
        val now = MutableStateFlow<BackgroundActivity?>(null)
        val said = mutableListOf<Pair<Long, BackgroundActivity?>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { now.saidAfter(300).collect { said += currentTime to it } }
        runCurrent()
        assertEquals("nothing going on, nothing said", listOf<Pair<Long, BackgroundActivity?>>(0L to null), said)
        // A new value at 0, 100, 200, ... 900 ms.
        for (done in 1..10) {
            now.value = fetching(done)
            runCurrent()
            advanceTimeBy(100)
            runCurrent()
        }
        val shown = said.filter { it.second != null }
        assertTrue("the line showed: $said", shown.isNotEmpty())
        assertEquals("300 ms after the first value", 300L, shown.first().first)
        assertEquals("with the value of that moment", fetching(3), shown.first().second)
        assertEquals("then each change, when it came", (4..10).map { (it - 1) * 100L to fetching(it) }, shown.drop(1))
        // The work over: the line goes at once.
        now.value = null
        runCurrent()
        assertEquals(1_000L to null, said.last())
    }

    /** Short steps one after the other (reading, sorting, the guide), each under the wait: said once they have lasted it together. */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun shortStepsOneAfterTheOtherAreSaidOnceTheyLastTogether() = runTest {
        val now = MutableStateFlow<BackgroundActivity?>(null)
        val said = mutableListOf<Pair<Long, BackgroundActivity?>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { now.saidAfter(300).collect { said += currentTime to it } }
        val steps = listOf(BackgroundWork.READING_PLAYLIST, BackgroundWork.SORTING_TITLES, BackgroundWork.LOADING_GUIDE, BackgroundWork.FETCHING_DETAILS)
        for (work in steps) {
            now.value = BackgroundActivity(work)
            runCurrent()
            advanceTimeBy(150)
            runCurrent()
        }
        assertEquals(
            "the step under way 300 ms after the first, then each next one as it came",
            listOf(
                0L to null,
                300L to BackgroundActivity(BackgroundWork.SORTING_TITLES),
                300L to BackgroundActivity(BackgroundWork.LOADING_GUIDE),
                450L to BackgroundActivity(BackgroundWork.FETCHING_DETAILS),
            ),
            said.toList(),
        )
    }

    /** Work over before the wait is never said, and leaves nothing behind: the next one waits its own 300 ms. */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun workOverInAMomentIsNotSaidAndTheNextWaitsAgain() = runTest {
        val now = MutableStateFlow<BackgroundActivity?>(null)
        val said = mutableListOf<Pair<Long, BackgroundActivity?>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { now.saidAfter(300).collect { said += currentTime to it } }
        now.value = BackgroundActivity(BackgroundWork.LOADING_GUIDE)
        runCurrent()
        advanceTimeBy(200)
        now.value = null
        runCurrent()
        advanceTimeBy(1_000)
        runCurrent()
        assertTrue("over in 200 ms: never said: $said", said.all { it.second == null })
        // Said, ended, then work again: it waits again (nothing kept from the one before).
        now.value = BackgroundActivity(BackgroundWork.SORTING_TITLES)
        runCurrent()
        advanceTimeBy(400)
        runCurrent()
        now.value = null
        runCurrent()
        val from = currentTime
        now.value = BackgroundActivity(BackgroundWork.LOADING_GUIDE)
        runCurrent()
        advanceTimeBy(299)
        runCurrent()
        assertNull("not said before its own 300 ms: $said", said.last().second)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(from + 300 to BackgroundActivity(BackgroundWork.LOADING_GUIDE), said.last())
    }
}
