package com.markedoe.ondo.ui

import com.markedoe.ondo.ui.screens.HomeUiState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.transformLatest

/**
 * What Home still waits for before it is whole, when nothing was kept from a last start to show meanwhile (a first
 * launch, a playlist just added on another device): a TV keeps the carousel's place and says which step it is at,
 * rather than a bare wheel.
 */
enum class HomeStep {
    /** The saved catalogue is being read from the device. */
    READING,

    /** No catalogue on the device: the playlist is being downloaded. */
    DOWNLOADING,

    /** The catalogue is there: its movies and series are being sorted into rows. */
    SORTING,

    /** The rows are there: the carousel's titles are being picked (what the device kept of them read). */
    FINISHING,
    ;

    /** Its place among the steps a start goes through, from 1 ([COUNT] of them: reading or downloading is the first). */
    val number: Int
        get() = when (this) {
            READING, DOWNLOADING -> 1
            SORTING -> 2
            FINISHING -> 3
        }

    companion object {
        /** How many steps a start goes through. */
        const val COUNT = 3
    }
}

/** Whose Home it is: a playlist's, for a profile. */
data class HomeOwner(val playlistId: String?, val profileId: String)

/**
 * Home as it is on screen ([shown], made for [shownFor]), waiting for its catalogue ([HomeUiState.pending]), once that
 * catalogue came and before its rows are worked out: the same Home at the step "sorting". Null when there is nothing
 * more to say (no Home on screen, none waiting, its carousel there), and when the Home on screen is another profile's
 * or another playlist's than [owner]: its rows are never shown again under the Home being worked out.
 */
fun atSortingStep(shown: HomeUiState?, shownFor: HomeOwner?, owner: HomeOwner): HomeUiState? {
    if (shown == null || shownFor != owner) return null
    if (shown.pending == null || shown.pending == HomeStep.SORTING || shown.hero.isNotEmpty()) return null
    return shown.copy(pending = HomeStep.SORTING)
}

/**
 * [this] (null: nothing going on), said only once something has gone on for [afterMs]: work over in a moment is never
 * said (words that flash by tell nothing). Only the change from nothing to something waits: whatever the values that
 * follow each other meanwhile (a count going up every moment, short steps one after the other), the latest is said
 * [afterMs] after the first, every later change at once, and the end at once. Nothing is remembered from one
 * collection to the next.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun <T : Any> StateFlow<T?>.saidAfter(afterMs: Long): Flow<T?> {
    val values = this
    return values.map { it != null }.distinctUntilChanged()
        .transformLatest<Boolean, T?> { something ->
            if (!something) {
                emit(null)
            } else {
                delay(afterMs)
                // Until nothing goes on any more: the end is said by the branch above, which takes this one's place.
                emitAll(values.filterNotNull())
            }
        }
        .distinctUntilChanged()
}

/** What Ondo does in the background while its screens stay in use, shown on a TV's top bar. */
enum class BackgroundWork {
    /** The playlist is downloaded for the first time (nothing of it on the device). */
    DOWNLOADING_PLAYLIST,

    /** The playlist is downloaded again, the catalogue kept on screen meanwhile. */
    UPDATING_PLAYLIST,

    /** The saved catalogue is read from the device, Home kept from the last start on screen meanwhile. */
    READING_PLAYLIST,

    /** The catalogue's movies and series are grouped and sorted into Home's rows and the tabs. */
    SORTING_TITLES,

    /** The TV guide is read from the device or downloaded. */
    LOADING_GUIDE,

    /** Details and pictures of titles are fetched ahead of their pages. */
    FETCHING_DETAILS,
}

/**
 * The background work to tell the viewer about now ([work]), with how far it is when it counts ([done] of [total];
 * [total] 0: no count).
 */
data class BackgroundActivity(val work: BackgroundWork, val done: Int = 0, val total: Int = 0) {
    companion object {
        /**
         * The one activity shown of all that run, the one the viewer waits for most first: the playlist's download or
         * read, then its sorting, then the guide, then the details fetched ahead. Null: nothing runs, or no playlist yet
         * (the welcome screen and the form to add one say it themselves).
         *
         * [ready]: the saved playlists are read; [noPlaylist]: there is none; [loading]: the playlist is being
         * downloaded; [restoring]: its saved catalogue is being read; [noCatalogue]: none is on screen yet; [sorting]:
         * the catalogue is being grouped or Home worked out for it; [guideLoading]: the guide is being read or
         * downloaded; [fetching]: the titles fetched ahead so far and how many there are (0 of 0: not counted), null when
         * none is.
         */
        fun of(
            ready: Boolean,
            noPlaylist: Boolean,
            loading: Boolean,
            restoring: Boolean,
            noCatalogue: Boolean,
            sorting: Boolean,
            guideLoading: Boolean,
            fetching: Pair<Int, Int>?,
        ): BackgroundActivity? = when {
            !ready || noPlaylist -> null
            loading && noCatalogue -> BackgroundActivity(BackgroundWork.DOWNLOADING_PLAYLIST)
            loading -> BackgroundActivity(BackgroundWork.UPDATING_PLAYLIST)
            restoring -> BackgroundActivity(BackgroundWork.READING_PLAYLIST)
            sorting -> BackgroundActivity(BackgroundWork.SORTING_TITLES)
            guideLoading -> BackgroundActivity(BackgroundWork.LOADING_GUIDE)
            fetching != null -> BackgroundActivity(BackgroundWork.FETCHING_DETAILS, fetching.first, fetching.second)
            else -> null
        }
    }
}
