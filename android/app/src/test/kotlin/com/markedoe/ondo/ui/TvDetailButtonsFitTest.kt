package com.markedoe.ondo.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.markedoe.ondo.Fixtures
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.ui.screens.DetailActions
import com.markedoe.ondo.ui.screens.WatchProgress
import com.markedoe.ondo.ui.theme.OndoTheme
import com.markedoe.ondo.ui.tv.CIRCLE_ACTION_LABEL_TAG
import com.markedoe.ondo.ui.tv.TelevisionFrame
import com.markedoe.ondo.ui.tv.TvMovieDetailScreen
import com.markedoe.ondo.ui.tv.TvSeriesDetailScreen
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A title's buttons on a TV, all of them there (Resume, From Start, Watched, My List, Collection, Trailer), are on one
 * line in each language of the app, their words whole.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
class TvDetailButtonsFitTest(private val language: String) {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun languages(): List<Array<Any>> = listOf("en", "fr", "es", "pt", "zh-rCN", "ar", "hi").map { arrayOf<Any>(it) }
    }

    @get:Rule val compose = createComposeRule()

    private val started = WatchProgress(0.4f, minutesLeft = 40, finished = false)

    private fun assertOneLine(what: String, tags: List<String>) {
        compose.waitForIdle()
        val play = compose.onNodeWithTag("detailPlay").getUnclippedBoundsInRoot()
        for (tag in tags) {
            val button = compose.onNodeWithTag(tag).getUnclippedBoundsInRoot()
            assertTrue("$language, $what: $tag on Play's line", button.top < play.bottom && button.bottom > play.top)
            assertTrue("$language, $what: $tag on screen, from ${button.left} to ${button.right}", button.left >= 0.dp && button.right <= 960.dp)
        }
        for (node in compose.onAllNodesWithTag(CIRCLE_ACTION_LABEL_TAG, useUnmergedTree = true).fetchSemanticsNodes()) {
            val layouts = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
            val label = layouts.single()
            assertFalse("$language, $what: \"${label.layoutInput.text}\" cut", label.isLineEllipsized(label.lineCount - 1) || label.hasVisualOverflow)
        }
    }

    @Test
    fun aMoviesButtonsAreOnOneLine() {
        RuntimeEnvironment.setQualifiers("+$language")
        var watched by mutableStateOf(false)
        val state = UiMappers.movieDetail(Fixtures.state(), Fixtures.glassCity).copy(progress = started, trailer = "dQw4w9WgXcQ")
        compose.setContent { OndoTheme { TelevisionFrame { TvMovieDetailScreen(state.copy(watched = watched), DetailActions()) } } }
        val buttons = listOf("detailFromStart", "detailWatched", "detailMyList", "detailCollection", "detailTrailer")
        assertOneLine("not watched", buttons)
        watched = true
        assertOneLine("watched", buttons)
    }

    @Test
    fun aSeriesButtonsAreOnOneLine() {
        RuntimeEnvironment.setQualifiers("+$language")
        val state = UiMappers.seriesDetail(Fixtures.state(), Fixtures.harborLights, null, null).copy(nextProgress = started, trailer = "dQw4w9WgXcQ")
        compose.setContent { OndoTheme { TelevisionFrame { TvSeriesDetailScreen(state, DetailActions()) } } }
        assertOneLine("a series", listOf("detailWatched", "detailMyList", "detailCollection", "detailTrailer"))
    }
}
