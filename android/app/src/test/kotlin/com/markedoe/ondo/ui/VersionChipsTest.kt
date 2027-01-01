package com.markedoe.ondo.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import com.markedoe.ondo.FiledTwice
import com.markedoe.ondo.Fixtures
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.core.library.PictureSupport
import com.markedoe.ondo.data.ItemKind
import com.markedoe.ondo.data.LibraryState
import com.markedoe.ondo.data.WatchEntry
import com.markedoe.ondo.ui.model.ShowcaseItem
import com.markedoe.ondo.ui.screens.DetailActions
import com.markedoe.ondo.ui.screens.MovieDetailScreen
import com.markedoe.ondo.ui.screens.MovieDetailUiState
import com.markedoe.ondo.ui.screens.VersionChip
import com.markedoe.ondo.ui.screens.WatchProgress
import com.markedoe.ondo.ui.theme.OndoTheme
import com.markedoe.ondo.ui.tv.TelevisionFrame
import com.markedoe.ondo.ui.tv.TvMovieDetailScreen
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A film's versions on its page: a badge each (two of the same tags are two), the one picked selected, a tap picks one. */
@RunWith(RobolectricTestRunner::class)
class VersionChipsTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val compose = createComposeRule()

    private val movie = Fixtures.glassCity
    private val state = MovieDetailUiState(
        item = ShowcaseItem.MovieItem(movie),
        versions = listOf(VersionChip(movie.id, "Standard"), VersionChip("dv", "4K Dolby Vision"), VersionChip("4k", "4K 1"), VersionChip("4k-2", "4K 2")),
        version = movie,
    )

    private fun selected(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Selected)

    @Test
    fun onAPhoneATapPicksAVersion() {
        val picked = mutableListOf<String>()
        compose.setContent { OndoTheme { MovieDetailScreen(state, DetailActions(onVersion = { picked += it })) } }
        // The page's list (the chips' row scrolls too).
        compose.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasTestTag("versions"))
        compose.onNodeWithText("Standard").assertExists()
        compose.onNodeWithText("4K 2").assertExists()
        // A screen reader hears what the row is: the film's versions.
        compose.onNodeWithContentDescription("Version: 4K Dolby Vision").assertExists()
        assertEquals(true, selected("version-${movie.id}"))
        compose.onNodeWithTag("version-dv").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(listOf("dv"), picked)
    }

    @Test
    @Config(qualifiers = "w960dp-h2400dp-television-xhdpi")
    fun onATvTheRemotePicksAVersion() {
        val picked = mutableListOf<String>()
        compose.setContent { OndoTheme { TelevisionFrame { TvMovieDetailScreen(state, DetailActions(onVersion = { picked += it })) } } }
        compose.onNodeWithTag("detail").performScrollToNode(hasTestTag("versions"))
        assertEquals(true, selected("version-${movie.id}"))
        compose.onNodeWithContentDescription("Version: 4K Dolby Vision").assertExists()
        compose.onNodeWithTag("version-4k-2").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(listOf("4k-2"), picked)
    }

    /**
     * One film a panel files under two categories, next to a 4K Dolby Vision version: the TV page shows two chips,
     * "Standard" and "4K Dolby Vision", and the remote on "Standard" plays its preferred stream (the first, else the one in
     * progress).
     */
    @Test
    @Config(qualifiers = "w960dp-h2400dp-television-xhdpi")
    fun aFilmFiledTwiceShowsTwoChipsOnATv() {
        val shape = FiledTwice
        // A screen without 4K or Dolby Vision, whatever another test left.
        UiMappers.pictureSupport = PictureSupport()
        val watching = WatchEntry(Fixtures.PLAYLIST_ID, ItemKind.MOVIE, shape.again.id, title = shape.again.name, lastWatchedAt = 1)
        val inProgress = LibraryState().recordStart(watching).updateProgress(watching.key, 600.0, 6_000.0, now = 2)
        val pages = listOf(LibraryState() to shape.first.id, inProgress to shape.again.id)
        val picked = mutableListOf<String>()
        var page by mutableStateOf(UiMappers.movieDetail(shape.state(), shape.again))
        compose.setContent { OndoTheme { TelevisionFrame { TvMovieDetailScreen(page, DetailActions(onVersion = { picked += it })) } } }
        try {
            for ((library, plays) in pages) {
                page = UiMappers.movieDetail(shape.state(library), shape.again)
                compose.waitForIdle()
                compose.onNodeWithTag("detail").performScrollToNode(hasTestTag("versions"))
                assertEquals(2, compose.onAllNodes(hasTestTagStartingWith("version-")).fetchSemanticsNodes().size)
                compose.onNodeWithText("Standard").assertExists()
                compose.onNodeWithText("4K Dolby Vision").assertExists()
                assertEquals(true, selected("version-${shape.first.id}"))
                picked.clear()
                compose.onNodeWithTag("version-${shape.first.id}").performSemanticsAction(SemanticsActions.OnClick)
                assertEquals(listOf(plays), picked)
            }
        } finally {
            UiMappers.forgetCatalogue()
        }
    }

    /**
     * What the versions are made of arrives while a TV page is open (another version's details, a measurement): a chip
     * that splits in two, before or after the one the remote is on, leaves the focus on that version's chip, and a split
     * after it does not move it.
     */
    @Test
    @Config(qualifiers = "w960dp-h2400dp-television-xhdpi")
    fun aChipSplittingElsewhereKeepsTheFocusOnTheSameVersion() {
        val plain = VersionChip("a", "Standard")
        val dv = VersionChip("b", "4K Dolby Vision")
        val vostfr = VersionChip("c", "Original, French subtitles")
        var page by mutableStateOf(state.copy(versions = listOf(plain, dv, vostfr), version = null))
        compose.setContent { OndoTheme { TelevisionFrame { TvMovieDetailScreen(page, DetailActions()) } } }
        compose.onNodeWithTag("detail").performScrollToNode(hasTestTag("versions"))
        compose.onNodeWithTag("version-b").performSemanticsAction(SemanticsActions.RequestFocus)
        compose.onNodeWithTag("version-b").assertIsFocused()
        fun left() = compose.onNodeWithTag("version-b").fetchSemanticsNode().boundsInRoot.left

        // A chip after it splits: it neither moves nor loses the focus.
        val before = left()
        page = page.copy(versions = listOf(plain, dv, vostfr.copy(label = "1080p · 2.0"), VersionChip("d", "4K · Original, French subtitles")))
        compose.waitForIdle()
        compose.onNodeWithTag("version-b").assertIsFocused()
        assertEquals(before, left())

        // A chip before it splits: the focus stays on the same version.
        page = page.copy(versions = listOf(plain.copy(label = "1080p · 5.1"), VersionChip("e", "4K · Atmos")) + page.versions.drop(1))
        compose.waitForIdle()
        compose.onNodeWithTag("version-b").assertIsFocused()
        assertEquals("4K Dolby Vision", compose.onNodeWithTag("version-b").fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text)?.joinToString())
    }

    /** The length that gives the version another one's place arrives while the page is open: Play says Resume, the remote stays on it. */
    @Test
    fun aPlaceThatArrivesKeepsTheFocusOnPlay() {
        var page by mutableStateOf(state)
        compose.setContent { OndoTheme { TelevisionFrame { TvMovieDetailScreen(page, DetailActions()) } } }
        compose.onNodeWithTag("detailPlay").performSemanticsAction(SemanticsActions.RequestFocus)
        compose.onNodeWithTag("detailPlay").assertIsFocused()
        page = page.copy(progress = WatchProgress(0.5f, 50, finished = false))
        compose.waitForIdle()
        compose.onNodeWithTag("detailPlay").assertIsFocused()
        compose.onNodeWithTag("detailFromStart").assertExists()
    }

    /** The same with the remote on a button after the one that appears ("From the start"): it stays on its button. */
    @Test
    fun aPlaceThatArrivesKeepsTheFocusOnALaterButton() {
        var page by mutableStateOf(state.copy(trailer = "abcdefghijk"))
        compose.setContent { OndoTheme { TelevisionFrame { TvMovieDetailScreen(page, DetailActions()) } } }
        for (tag in listOf("detailWatched", "detailMyList", "detailCollection", "detailTrailer")) {
            page = page.copy(progress = null)
            compose.waitForIdle()
            compose.onNodeWithTag("detailFromStart").assertDoesNotExist()
            compose.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.RequestFocus)
            compose.onNodeWithTag(tag).assertIsFocused()
            page = page.copy(progress = WatchProgress(0.5f, 50, finished = false))
            compose.waitForIdle()
            compose.onNodeWithTag("detailFromStart").assertExists()
            compose.onNodeWithTag(tag).assertIsFocused()
        }
    }

    /** The chips' keys: each its first stream's id, the same whatever the other chips do; a stream on two chips stays apart. */
    @Test
    fun chipKeysAreTheirFirstStreams() {
        val chips = listOf(VersionChip("a", "Standard"), VersionChip("b", "4K"), VersionChip("a", "Cinema copy (CAM)"))
        assertEquals(listOf("version:a", "version:b", "version:a#2"), com.markedoe.ondo.ui.screens.versionKeys(chips))
        assertEquals(listOf("version:x", "version:a", "version:b"), com.markedoe.ondo.ui.screens.versionKeys(listOf(VersionChip("x", "HD")) + chips.take(2)))
    }

    private fun hasTestTagStartingWith(prefix: String) = SemanticsMatcher("test tag starting with $prefix") { node ->
        node.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(prefix) == true
    }
}
