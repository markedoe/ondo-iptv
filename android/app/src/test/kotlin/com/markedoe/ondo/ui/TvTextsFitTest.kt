package com.markedoe.ondo.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ApplicationProvider
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.R
import com.markedoe.ondo.appLabels
import com.markedoe.ondo.core.library.TmdbRating
import com.markedoe.ondo.core.model.Profile
import com.markedoe.ondo.core.model.Series
import com.markedoe.ondo.data.OndoState
import com.markedoe.ondo.ui.components.HeroPage
import com.markedoe.ondo.ui.model.ShowcaseItem
import com.markedoe.ondo.ui.screens.ProfileEditScreen
import com.markedoe.ondo.ui.screens.ProfilesActions
import com.markedoe.ondo.ui.screens.ProfilesScreen
import com.markedoe.ondo.ui.screens.HomeActions
import com.markedoe.ondo.ui.screens.HomeUiState
import com.markedoe.ondo.ui.theme.OndoTheme
import com.markedoe.ondo.ui.tv.TelevisionFrame
import com.markedoe.ondo.ui.tv.TvHomeScreen
import com.markedoe.ondo.ui.tv.TvNavigationFrame
import com.markedoe.ondo.ui.tv.TvPlaylistStatus
import java.time.LocalDate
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
 * The one-line texts of a TV's Home are whole in each language of the app: what runs in the background, in the room the
 * top bar's tabs leave, and a featured title's facts as far as its rating, a new episode's longest ones.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
class TvTextsFitTest(private val language: String) {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun languages(): List<Array<Any>> = listOf("en", "fr", "es", "pt", "zh-rCN", "ar", "hi").map { arrayOf<Any>(it) }
    }

    @get:Rule val compose = createComposeRule()

    private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun string(@StringRes id: Int) = context.getString(id)

    private fun layoutOf(tag: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
        return results.single()
    }

    @Test
    fun theBackgroundActivityIsWholeInTheBar() {
        RuntimeEnvironment.setQualifiers("+$language")
        val now = 1_760_000_000_000L
        var activity by mutableStateOf(BackgroundActivity(BackgroundWork.SORTING_TITLES))
        compose.setContent {
            OndoTheme {
                TelevisionFrame {
                    TvNavigationFrame(
                        TopLevel.HOME, showBar = true, onSelect = {}, onSearch = {}, onSettings = {}, profile = Profile.main("Me"),
                        playlist = TvPlaylistStatus("Example Playlist", updatedAt = now - 59 * 60_000L, now = now), activity = { activity },
                    ) { Box(Modifier.fillMaxSize()) }
                }
            }
        }
        for (step in BackgroundWork.entries.map { BackgroundActivity(it) } + BackgroundActivity(BackgroundWork.FETCHING_DETAILS, done = 888, total = 999)) {
            activity = step
            compose.waitForIdle()
            val line = layoutOf("backgroundActivity")
            assertFalse("$language, ${step.work}: \"${line.layoutInput.text}\" cut in ${line.size.width} px", line.isLineEllipsized(0))
        }
    }

    @Test
    fun aNewEpisodesRatingIsWholeInTheFeaturedTitlesFacts() {
        RuntimeEnvironment.setQualifiers("+$language")
        val locale = context.resources.configuration.locales[0]
        val labels = appLabels(string(R.string.kind_movie), string(R.string.kind_series), string(R.string.hero_new_episode), locale)
        val series = Series(id = "1", name = "Example Series", categoryId = "s-drama", rating = 8.1, year = 2024, genre = "Science-Fiction & Fantastique")
        val item = ShowcaseItem.SeriesItem(series)
        val votes = TmdbRating(8.8, 28_888)
        val state = OndoState(tmdbRatings = mapOf(item.key to votes))
        val meta = UiMappers.heroMeta(item, state, labels, LocalDate.of(2025, 12, 28).toEpochDay())
        val rating = UiMappers.ratingFact(8.1, votes, locale, counted = false).orEmpty()
        assertTrue("both ratings are in the facts: $meta", rating.isNotEmpty() && rating in meta)
        val home = HomeUiState(playlistName = "Example Playlist", hero = listOf(HeroPage(item, meta = meta, inMyList = false, resumable = false)), hasVod = true)
        compose.setContent { OndoTheme { TelevisionFrame { TvHomeScreen(home, HomeActions(), autoAdvance = false) } } }
        compose.waitForIdle()
        val line = layoutOf("heroMeta")
        val shown = line.getLineEnd(0, visibleEnd = true)
        assertTrue("$language: \"${meta.take(shown)}\" shown of \"$meta\"", shown >= meta.indexOf(rating) + rating.length)
    }

    @Test
    fun theTileThatAddsAProfileIsWhole() {
        RuntimeEnvironment.setQualifiers("+$language")
        val me = Profile.main("Me")
        compose.setContent { OndoTheme { TelevisionFrame { ProfilesScreen(listOf(me), me, launchProfileId = null, whoIsWatching = false, actions = ProfilesActions()) } } }
        compose.waitForIdle()
        val label = layoutOf("addProfileLabel")
        val cut = (0 until label.lineCount).any(label::isLineEllipsized) || label.didOverflowHeight
        assertFalse("$language: \"${label.layoutInput.text}\" cut on ${label.lineCount} lines", cut)
    }

    /** The page of a new profile keeps its title whole on the name field and on the colours below it, down and back up. */
    @Test
    fun aNewProfilesTitleStaysWholeOnTheFirstFields() {
        RuntimeEnvironment.setQualifiers("+$language")
        var inputModes: InputModeManager? = null
        compose.setContent {
            inputModes = LocalInputModeManager.current
            OndoTheme { TelevisionFrame { ProfileEditScreen(null, canDelete = false, onSave = { _, _, _, _, _, _ -> }, onDelete = {}, onBack = {}) } }
        }
        compose.runOnIdle { inputModes?.requestInputMode(InputMode.Keyboard) }
        fun top(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().positionInRoot.y
        // The PIN is further down the page: the way back up is a scroll too.
        for (field in listOf("profileName", "profileColor-0", "profileName", "profilePin", "profileName")) {
            compose.onNodeWithTag(field).requestFocus()
            compose.waitForIdle()
            if (field != "profilePin") assertTrue("$language, on $field: the title at ${top("profileTitle")}, the page at ${top("profileEdit")}", top("profileTitle") >= top("profileEdit"))
        }
    }
}
