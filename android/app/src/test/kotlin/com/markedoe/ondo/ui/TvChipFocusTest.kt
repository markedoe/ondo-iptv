package com.markedoe.ondo.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.LayoutDirection
import com.markedoe.ondo.Fixtures
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.core.model.Episode
import com.markedoe.ondo.core.model.MediaDetails
import com.markedoe.ondo.core.model.Season
import com.markedoe.ondo.ui.model.ShowcaseItem
import com.markedoe.ondo.ui.screens.DetailActions
import com.markedoe.ondo.ui.screens.SeriesDetailUiState
import com.markedoe.ondo.ui.theme.OndoTheme
import com.markedoe.ondo.ui.tv.FocusEntry
import com.markedoe.ondo.ui.tv.LocalFocusMemory
import com.markedoe.ondo.ui.tv.TelevisionFrame
import com.markedoe.ondo.ui.tv.rememberFocusMemory
import com.markedoe.ondo.ui.tv.TvFocusRing
import com.markedoe.ondo.ui.tv.TvSeriesDetailScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * On a TV, the season the page shows (selected: a white chip) and the season the remote is on (focused: a white ring
 * around the chip, which grows) never look alike: as the remote moves along the season chips, the chip it is on has
 * the focus ring and no other does, and the selected season keeps its selection whether the remote is on it or not.
 * The other chip rows (versions, genres and year, Search's filters, the player's seasons) are the same [TvChip].
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
class TvChipFocusTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val compose = createComposeRule()

    private val series = Fixtures.harborLights

    private val state = SeriesDetailUiState(
        item = ShowcaseItem.SeriesItem(series),
        details = MediaDetails(title = series.name),
        seasons = (1..4).map { number ->
            Season(number, "Season $number", listOf(Episode("e$number", "Pilot", number, 1, "http://example.com/$number.mp4")))
        },
        selectedSeason = 3,
    )

    private fun chip(number: Int) = compose.onNodeWithTag("season-$number").fetchSemanticsNode().config

    private fun ring(number: Int) = chip(number).getOrNull(TvFocusRing) == true

    private fun selected(number: Int) = chip(number).getOrNull(SemanticsProperties.Selected) == true

    /** Whether the remote is on the chip (the focus is on its node or inside it). */
    private fun focused(number: Int) = compose.onAllNodes(
        isFocused() and (hasTestTag("season-$number") or hasAnyAncestor(hasTestTag("season-$number"))),
    ).fetchSemanticsNodes().isNotEmpty()

    /** The season the remote is on, as the screen shows it: its ring, on that chip alone, the third still selected. */
    private fun assertRemoteOn(number: Int) {
        assertEquals("the remote is on season $number", listOf(number), (1..4).filter(::focused))
        assertEquals("the ring is on season $number alone", listOf(number), (1..4).filter(::ring))
        assertEquals("season 3 stays selected", listOf(3), (1..4).filter(::selected))
    }

    private fun focusedTag() = compose.onAllNodes(isFocused()).fetchSemanticsNodes().lastOrNull()?.config?.getOrNull(SemanticsProperties.TestTag).orEmpty()

    private fun press(key: Key) {
        compose.onAllNodes(isFocused()).onLast().performKeyInput { pressKey(key) }
        compose.waitForIdle()
    }

    /**
     * Between the seasons and the episodes, the remote goes where the viewer means, not to what is nearest on screen: Down
     * from a late season to its first episode, or the one to go on with, even off screen; Up from the last episode to the
     * season shown, not to Mark season as watched.
     */
    @Test
    fun theRemoteGoesBetweenTheSeasonShownAndItsEpisodes() {
        val seasons = (1..6).map { number ->
            Season(number, "Season $number", (1..12).map { Episode("e$number-$it", "Part $it", number, it, "http://example.com/$number-$it.mp4") })
        }
        var shown by mutableStateOf(state.copy(seasons = seasons, selectedSeason = 1))
        var inputModes: InputModeManager? = null
        compose.setContent {
            inputModes = LocalInputModeManager.current
            OndoTheme {
                TelevisionFrame {
                    CompositionLocalProvider(LocalFocusMemory provides rememberFocusMemory()) {
                        FocusEntry { TvSeriesDetailScreen(shown, DetailActions(onSeason = { shown = shown.copy(selectedSeason = it) })) }
                    }
                }
            }
        }
        compose.runOnIdle { inputModes?.requestInputMode(InputMode.Keyboard) }
        compose.onNodeWithTag("season-1").requestFocus()
        compose.waitForIdle()
        repeat(4) { press(Key.DirectionRight) }
        press(Key.DirectionCenter)
        assertEquals("season-5", focusedTag())
        press(Key.DirectionDown)
        assertEquals("episodeCard-e5-1", focusedTag())
        repeat(11) { press(Key.DirectionRight) }
        assertEquals("episodeCard-e5-12", focusedTag())
        press(Key.DirectionUp)
        assertEquals("season-5", focusedTag())
        // The one to go on with, wherever the row is: at its end, then at its start.
        compose.runOnIdle { shown = shown.copy(next = seasons[4].episodes[1]) }
        press(Key.DirectionDown)
        assertEquals("episodeCard-e5-2", focusedTag())
        press(Key.DirectionUp)
        compose.runOnIdle { shown = shown.copy(next = seasons[4].episodes[9]) }
        press(Key.DirectionDown)
        assertEquals("episodeCard-e5-10", focusedTag())
    }

    /**
     * The episode to go on with wherever it is along its row, just past the edge of the screen too, where its card may be
     * prepared and not shown: Down leaves it whole on screen, never the focus on a card nobody sees.
     */
    @Test
    fun downShowsTheEpisodeToGoOnWithWhole() {
        val seasons = (1..11).map { season(it) }
        var shown by mutableStateOf(state.copy(seasons = seasons, selectedSeason = 1))
        open("season-1") { shown }
        for (number in 1..11) {
            // Another season each time: its row starts at its first episode.
            compose.runOnIdle { shown = shown.copy(selectedSeason = number, next = seasons[number - 1].episodes[number]) }
            compose.waitForIdle()
            press(Key.DirectionDown)
            val card = "episodeCard-e$number-${number + 1}"
            assertEquals(card, focusedTag())
            val node = compose.onNodeWithTag(card).fetchSemanticsNode()
            assertEquals("$card is whole on screen", node.size.width.toFloat(), node.boundsInRoot.width, 1f)
            press(Key.DirectionUp)
            assertEquals("season-$number", focusedTag())
        }
    }

    private fun season(number: Int, episodes: Int = 12) =
        Season(number, "Season $number", (1..episodes).map { Episode("e$number-$it", "Part $it", number, it, "http://example.com/$number-$it.mp4") })

    /** The series' page as the app shows it, [shown] read again when it changes, the remote on [start]. */
    private fun open(start: String, direction: LayoutDirection = LayoutDirection.Ltr, shown: () -> SeriesDetailUiState) {
        var inputModes: InputModeManager? = null
        compose.setContent {
            inputModes = LocalInputModeManager.current
            CompositionLocalProvider(LocalLayoutDirection provides direction) {
                OndoTheme {
                    TelevisionFrame {
                        CompositionLocalProvider(LocalFocusMemory provides rememberFocusMemory()) {
                            FocusEntry { TvSeriesDetailScreen(shown(), DetailActions()) }
                        }
                    }
                }
            }
        }
        compose.runOnIdle { inputModes?.requestInputMode(InputMode.Keyboard) }
        compose.onNodeWithTag(start).requestFocus()
        compose.waitForIdle()
    }

    /**
     * One season, so no seasons row, under a header that fills the screen: the episodes are below it. Down brings them in,
     * on the one to go on with, far along its row; the key never does nothing.
     */
    @Test
    @Config(qualifiers = LOW_SCREEN)
    fun downReachesTheEpisodesFromAHeaderThatFillsTheScreen() = underATallHeader(10)

    /** The same with the season not started: its first episode, on screen as soon as its row is. */
    @Test
    @Config(qualifiers = LOW_SCREEN)
    fun downReachesTheFirstEpisodeFromAHeaderThatFillsTheScreen() = underATallHeader(1)

    private fun underATallHeader(next: Int) {
        val only = season(1)
        val shown = state.copy(
            // Nothing under the episodes to go to instead.
            item = ShowcaseItem.SeriesItem(series.copy(genre = null, year = null, cast = null, director = null)),
            seasons = listOf(only),
            selectedSeason = 1,
            next = only.episodes[next - 1],
            plot = "A long story.\nIt goes on.\nAnd on.\nAnd on.",
        )
        open("detailPlay") { shown }
        assertEquals("the episodes are below the screen", 0, compose.onAllNodes(hasTestTag("episodes") and isDisplayedNode()).fetchSemanticsNodes().size)
        press(Key.DirectionDown)
        assertEquals("one press", "episodeCard-e1-$next", focusedTag())
        compose.onNodeWithTag("episodeCard-e1-$next").assertIsDisplayed()
        // Still there once everything settled, and the remote goes on from there.
        press(Key.DirectionRight)
        assertEquals("episodeCard-e1-${next + 1}", focusedTag())
    }

    /** Fifteen seasons, the first one shown, the remote at the last: Down, then Up, goes to the season shown, scrolled in. */
    @Test
    fun upReachesTheSeasonShownFarAlongItsRow() = farSeason(LayoutDirection.Ltr, Key.DirectionRight)

    /** The same from right to left. */
    @Test
    fun upReachesTheSeasonShownFromRightToLeft() = farSeason(LayoutDirection.Rtl, Key.DirectionLeft)

    private fun farSeason(direction: LayoutDirection, along: Key) {
        val seasons = (1..15).map { season(it) }
        var shown by mutableStateOf(state.copy(seasons = seasons, selectedSeason = 1))
        open("season-1", direction = direction) { shown }
        repeat(14) { press(along) }
        assertEquals("season-15", focusedTag())
        assertEquals("the season shown is off screen", 0, compose.onAllNodes(hasTestTag("season-1") and isDisplayedNode()).fetchSemanticsNodes().size)
        press(Key.DirectionDown)
        assertEquals("episodeCard-e1-1", focusedTag())
        press(Key.DirectionUp)
        assertEquals("season-1", focusedTag())
        compose.onNodeWithTag("season-1").assertIsDisplayed()
        // And back down to an episode far along its row.
        compose.runOnIdle { shown = shown.copy(next = seasons[0].episodes[9]) }
        press(Key.DirectionDown)
        assertEquals("episodeCard-e1-10", focusedTag())
        press(along)
        assertEquals("episodeCard-e1-11", focusedTag())
    }

    /** Presses [key] without letting the page draw what it leads to. */
    private fun pressBeforeTheNextFrame(key: Key) = compose.onAllNodes(isFocused()).onLast().performKeyInput { keyDown(key); keyUp(key) }

    /** A key pressed as the row still scrolls to its episode: the remote goes where that key says, and stays there. */
    @Test
    fun aKeyPressedAsTheRowScrollsCallsItOff() {
        val seasons = (1..6).map { season(it) }
        val shown = state.copy(seasons = seasons, selectedSeason = 1, next = seasons[0].episodes[9])
        open("season-1") { shown }
        compose.mainClock.autoAdvance = false
        pressBeforeTheNextFrame(Key.DirectionDown)
        val reached = focusedTag()
        assertTrue("on an episode, the row still to scroll: $reached", reached.startsWith("episodeCard-e1-") && reached != "episodeCard-e1-10")
        pressBeforeTheNextFrame(Key.DirectionUp)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals("season-1", focusedTag())
    }

    /** Another season shown as the row still scrolls: the remote goes to that season's own episode, not the same place in it. */
    @Test
    fun anotherSeasonShownAsTheRowScrollsStartsAtItsFirstEpisode() {
        val seasons = (1..6).map { season(it) }
        var shown by mutableStateOf(state.copy(seasons = seasons, selectedSeason = 1, next = seasons[0].episodes[9]))
        open("season-1") { shown }
        compose.mainClock.autoAdvance = false
        pressBeforeTheNextFrame(Key.DirectionDown)
        assertTrue("the row still to scroll", focusedTag().startsWith("episodeCard-e1-") && focusedTag() != "episodeCard-e1-10")
        shown = shown.copy(selectedSeason = 2)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals("episodeCard-e2-1", focusedTag())
    }

    /** The seasons gone with the one the remote was on (a playlist refreshed): it goes to Play, never on nothing. */
    @Test
    fun theSeasonsGoneTheRemoteGoesToPlay() {
        val seasons = (1..6).map { season(it) }
        var shown by mutableStateOf(state.copy(seasons = seasons, selectedSeason = 1, next = seasons[0].episodes[0]))
        open("season-3") { shown }
        compose.runOnIdle { shown = shown.copy(seasons = seasons.take(1)) }
        compose.waitForIdle()
        assertEquals("detailPlay", focusedTag())
    }

    private companion object {
        /** As a header of large text is on a TV: taller than the screen. */
        const val LOW_SCREEN = "w960dp-h300dp-land-television-xhdpi"
    }

    private fun isDisplayedNode() = SemanticsMatcher("is on screen") { !it.boundsInRoot.isEmpty }

    @Test
    fun theRemotesSeasonAndTheSelectedSeasonLookApart() {
        var inputModes: InputModeManager? = null
        compose.setContent {
            inputModes = LocalInputModeManager.current
            OndoTheme { TelevisionFrame { TvSeriesDetailScreen(state, DetailActions()) } }
        }
        compose.runOnIdle { inputModes?.requestInputMode(InputMode.Keyboard) }
        compose.onNodeWithTag("season-1").requestFocus()
        compose.waitForIdle()
        assertRemoteOn(1)
        for (number in 2..4) {
            compose.onAllNodes(isFocused()).onLast().performKeyInput { pressKey(Key.DirectionRight) }
            compose.waitForIdle()
            assertRemoteOn(number)
        }
        // Back on the selected season: both at once.
        compose.onAllNodes(isFocused()).onLast().performKeyInput { pressKey(Key.DirectionLeft) }
        compose.waitForIdle()
        assertRemoteOn(3)
        assertEquals(true, ring(3) && selected(3))
    }
}
