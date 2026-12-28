package com.markedoe.ondo.ui

import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.ui.screens.HomeUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
}
