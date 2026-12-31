package com.markedoe.ondo.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.markedoe.ondo.Fixtures
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.core.library.TmdbRating
import com.markedoe.ondo.data.ItemKind
import com.markedoe.ondo.data.LibraryState
import com.markedoe.ondo.data.WatchEntry
import com.markedoe.ondo.ui.components.LocalCarouselAutoAdvance
import com.markedoe.ondo.ui.screens.HomeActions
import com.markedoe.ondo.ui.screens.HomeScreen
import com.markedoe.ondo.ui.screens.HomeUiState
import com.markedoe.ondo.ui.theme.OndoTheme
import com.markedoe.ondo.ui.tv.OndoTvTheme
import com.markedoe.ondo.ui.tv.TvHomeScreen
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Regression guard for the carousel, on every surface that shows it: it goes by release date (a movie's release, a
 * series' latest episode), not by the day the provider added a title. An old series with a new season is in; an old
 * series with nothing new, old films (however well rated or trending), a release to come and a hidden category are out;
 * the best weighted rating comes first, and the facts say when it came out (a series: "New episode"). The Apple apps have the same test (`CarouselReleasesEverySurfaceTests`). No carousel shows a title watched
 * ([noCarouselShowsATitleWatched]). A new screen that shows the carousel is added to [surfaces] here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
class CarouselReleasesEverySurfaceTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val votes = mapOf(
        "m-4" to TmdbRating(8.0, 4_000),
        "s-s1" to TmdbRating(7.9, 800),
        "s-s3" to TmdbRating(7.9, 800),
        "m-1" to TmdbRating(7.3, 12_345),
        "m-3" to TmdbRating(8.0, 50),
        "m-2" to TmdbRating(10.0, 10),
        // Old, or out of the window, or hidden, whatever their votes.
        "s-s2" to TmdbRating(9.5, 50_000),
        "m-5" to TmdbRating(9.5, 50_000),
        "m-7" to TmdbRating(9.0, 50_000),
        "m-6" to TmdbRating(9.0, 9_000),
        "m-8" to TmdbRating(9.0, 9_000),
    )

    private val home by lazy {
        val state = Fixtures.state().copy(tmdbRatings = votes)
        UiMappers.home(state, Labels("Movie", "Series", Locale.US), Fixtures.NOW, Fixtures.kept())
    }

    /** Home with a movie watched and a series watched to its last episode (`UiMappers.watchedKeys`). */
    private val watchedHome by lazy {
        fun entry(kind: ItemKind, itemId: String, episodeId: String? = null) =
            WatchEntry(Fixtures.PLAYLIST_ID, kind, itemId, episodeId, title = itemId, lastWatchedAt = 0)
        var library = LibraryState().markingWatched(entry(ItemKind.MOVIE, Fixtures.lastSignal.id), now = 1)
        Fixtures.harborLights.episodes.forEachIndexed { index, episode ->
            library = library.markingWatched(entry(ItemKind.SERIES, Fixtures.harborLights.id, episode.id), now = 2L + index)
        }
        UiMappers.home(Fixtures.state(library).copy(tmdbRatings = votes), Labels("Movie", "Series", Locale.US), Fixtures.NOW, Fixtures.kept())
    }

    /** Every screen that shows Home's carousel, with the tag of its frame. */
    private fun surfacesOf(home: HomeUiState): List<Pair<String, @Composable () -> Unit>> = listOf(
        "hero" to { OndoTheme { HomeScreen(home, HomeActions(), autoAdvance = false) } },
        "heroFrame" to { OndoTvTheme { TvHomeScreen(home, HomeActions(), autoAdvance = false) } },
    )

    private val surfaces: List<Pair<String, @Composable () -> Unit>> by lazy { surfacesOf(home) }

    private fun shows(title: String, frame: String): Boolean =
        compose.onAllNodes((hasText(title, substring = true) or hasContentDescription(title, substring = true)) and hasAnyAncestor(hasTestTag(frame)), useUnmergedTree = true)
            .fetchSemanticsNodes().isNotEmpty()

    @Test
    fun everyCarouselGoesByReleaseDate() {
        assertEquals(
            "the list every surface draws",
            listOf("Blue Horizon", "Glass City", "Harbor Lights", "Northern Lights", "Silent Harbor", "The Last Signal"),
            home.hero.map { it.item.title }.sorted(),
        )
        // The facts say when it came out, and why a series is there (its latest episode, not the year it started).
        assertEquals("Movie · 7 Oct · ★ 8.1 · TMDb 8.0", home.hero.first { it.item.title == "The Last Signal" }.meta)
        assertEquals("Series · New episode · 5 Oct · ★ 7.2 · TMDb 7.9 · Mystery", home.hero.first { it.item.title == "Blue Horizon" }.meta)
        // Which one comes first is the day's draw.
        val first = home.hero.first()
        val date = Regex("\\d+ [A-Z][a-z]{2}").find(first.meta)!!.value
        var shown by mutableIntStateOf(0)
        compose.setContent { CompositionLocalProvider(LocalCarouselAutoAdvance provides false) { surfaces[shown].second() } }
        for ((index, surface) in surfaces.withIndex()) {
            shown = index
            compose.waitForIdle()
            val frame = surface.first
            assertTrue("$frame: its first title", shows(first.item.title, frame))
            assertTrue("$frame: the day it came out", shows(date, frame))
            for (title in listOf("The Archive", "Summer in Lisbon", "The Long Road", "Midnight Orchard", "Late Show")) {
                assertTrue("$frame shows $title", !shows(title, frame))
            }
        }
    }

    /** No carousel shows a title watched; the others come forward. Apple: `testNoCarouselShowsATitleWatched`. */
    @Test
    fun noCarouselShowsATitleWatched() {
        assertEquals(listOf("Blue Horizon", "Glass City", "Northern Lights", "Silent Harbor"), watchedHome.hero.map { it.item.title }.sorted())
        val watchedSurfaces = surfacesOf(watchedHome)
        var shown by mutableIntStateOf(0)
        compose.setContent { CompositionLocalProvider(LocalCarouselAutoAdvance provides false) { watchedSurfaces[shown].second() } }
        for ((index, surface) in watchedSurfaces.withIndex()) {
            shown = index
            compose.waitForIdle()
            val frame = surface.first
            assertTrue("$frame: the next one first", shows(watchedHome.hero.first().item.title, frame))
            for (title in listOf("The Last Signal", "Harbor Lights")) assertFalse("$frame shows $title, watched", shows(title, frame))
        }
    }
}
