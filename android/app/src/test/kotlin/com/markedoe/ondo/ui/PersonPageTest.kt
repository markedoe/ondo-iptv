package com.markedoe.ondo.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.markedoe.ondo.Fixtures
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.core.library.TmdbItem
import com.markedoe.ondo.core.library.TrendingMatch
import com.markedoe.ondo.core.model.MediaDetails
import com.markedoe.ondo.core.model.Movie
import com.markedoe.ondo.core.sync.SyncKey
import com.markedoe.ondo.data.AppSettings
import com.markedoe.ondo.ui.screens.PersonUiState
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A person's page shows each part of what is known as it comes: none waits for another. */
@RunWith(RobolectricTestRunner::class)
class PersonPageTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun match(movie: Movie, work: Int) = TrendingMatch.MovieMatch(movie, TmdbItem(work, TmdbItem.MediaType.MOVIE, movie.name))

    @Test
    fun whatIsKnownShowsWhileTheRestIsLookedFor() {
        val online = CompletableDeferred<List<TrendingMatch>?>()
        val kept = CompletableDeferred<List<TrendingMatch>>()
        val listed = CompletableDeferred<Set<String>>()
        val listReads = AtomicInteger()
        var state by mutableStateOf(
            Fixtures.state(settings = AppSettings(activePlaylistId = Fixtures.PLAYLIST_ID, serviceKeys = listOf(SyncKey(SyncKey.TMDB, "example-token", 1))))
                .copy(movieDetails = mapOf(Fixtures.northernLights.id to MediaDetails(title = "Northern Lights", cast = "Ann Example"))),
        )
        var page = PersonUiState()
        compose.setContent {
            page = personPage(
                state, "Ann Example",
                online = { online.await() },
                kept = { kept.await() },
                listed = { _, _ -> listReads.incrementAndGet(); listed.await() },
            )
        }
        fun shows(vararg titles: String) = compose.waitUntil(20_000) { (page.movies + page.series).map { it.title }.toSet() == titles.toSet() }

        shows("Northern Lights")
        assertTrue("still looking", page.searching)
        kept.complete(listOf(match(Fixtures.glassCity, 5)))
        shows("Northern Lights", "Glass City")
        assertTrue(page.searching)
        // Anything else of the app changes meanwhile: the series' list is not read again for it.
        compose.runOnIdle { state = state.copy(library = state.library.copy(hiddenWords = setOf("musicals"))) }
        listed.complete(setOf(Fixtures.theArchive.id))
        shows("Northern Lights", "Glass City", "The Archive")
        assertTrue("TMDb has not answered", page.searching)
        online.complete(listOf(match(Fixtures.glassCity, 5)))
        compose.waitUntil(20_000) { !page.searching }
        assertTrue(page.searchedOnline)
        assertEquals(1, listReads.get())
    }

    /** Without a token, nothing is "not in this playlist" before the device's own were looked through. */
    @Test
    fun nothingFoundIsSaidOnlyOnceAllWasLookedThrough() {
        val kept = CompletableDeferred<List<TrendingMatch>>()
        var page = PersonUiState()
        val seen = mutableListOf<PersonUiState>()
        compose.setContent {
            page = personPage(Fixtures.state(), "Nobody Known", online = { null }, kept = { kept.await() })
            seen += page
        }
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        assertTrue("said before it was looked for", seen.all { it.searching })
        kept.complete(emptyList())
        compose.waitUntil(20_000) { !page.searching }
        assertFalse(page.searchedOnline)
        assertTrue(page.movies.isEmpty() && page.series.isEmpty())
    }
}
