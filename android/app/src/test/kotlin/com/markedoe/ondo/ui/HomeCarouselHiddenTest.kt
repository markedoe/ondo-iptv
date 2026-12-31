package com.markedoe.ondo.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import android.os.Looper
import androidx.activity.ComponentActivity
import com.markedoe.ondo.ui.tv.FocusMemory
import androidx.compose.ui.test.hasText
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Modifier
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.markedoe.ondo.Fixtures
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.core.library.RowOrder
import com.markedoe.ondo.core.library.Selections
import com.markedoe.ondo.core.model.Movie
import com.markedoe.ondo.core.sync.SyncKey
import com.markedoe.ondo.core.sync.SyncRows
import com.markedoe.ondo.core.sync.SyncSelection
import com.markedoe.ondo.data.LibraryState
import com.markedoe.ondo.data.AppSettings
import com.markedoe.ondo.data.OndoState
import com.markedoe.ondo.ui.components.HeroPage
import com.markedoe.ondo.ui.model.ResumeItem
import com.markedoe.ondo.ui.model.ShowcaseItem
import com.markedoe.ondo.ui.screens.HomeActions
import com.markedoe.ondo.ui.screens.HomeScreen
import com.markedoe.ondo.ui.screens.HomeUiState
import com.markedoe.ondo.ui.theme.OndoTheme
import com.markedoe.ondo.ui.tv.FocusEntry
import com.markedoe.ondo.ui.tv.LocalFocusMemory
import com.markedoe.ondo.ui.tv.OndoTvTheme
import com.markedoe.ondo.ui.tv.TelevisionFrame
import com.markedoe.ondo.ui.tv.TvHomeScreen
import com.markedoe.ondo.ui.tv.TvNavigationFrame
import com.markedoe.ondo.ui.tv.rememberFocusMemory
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Home's carousel hidden in Settings → Row order (its switch first under Home, kept in Home's record as the key
 * [RowOrder.HOME_CAROUSEL]): no title is picked for it, Home starts at its first row on every Home as a Home without
 * featured titles does (no frame, no place kept for it), a TV's focus lands on the first card of the first row and Up
 * from there goes to the top bar, never to a ghost of the carousel; hidden or shown again from Settings, the focus
 * lands where Home starts (the first card, or Play), never on what is gone; shown again, the carousel is back at once. The Apple apps have the
 * same checks (`HomeCarouselHiddenTests`). A new Home goes in [surfaces].
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
class HomeCarouselHiddenTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val labels = Labels("Movie", "Series", Locale.US)

    private fun hiding(library: LibraryState = LibraryState(), at: Long = 1) =
        library.keepingRowOrder(SyncRows(SyncRows.HOME, order = library.rowOrder(SyncRows.HOME)?.order.orEmpty(), hidden = listOf(RowOrder.HOME_CAROUSEL), updatedAt = at))

    @Test
    fun homeHiddenPicksNoCarouselKeepsItsRowsAndShownAgainHasItBack() {
        val shown = UiMappers.home(Fixtures.state(), labels, Fixtures.NOW, Fixtures.kept())
        assertTrue("a carousel by default", shown.hero.isNotEmpty())
        assertFalse(shown.carouselHidden)
        val hiddenState = Fixtures.state(library = hiding())
        val hidden = UiMappers.home(hiddenState, labels, Fixtures.NOW, Fixtures.kept())
        assertTrue("no title picked", hidden.hero.isEmpty())
        assertTrue(hidden.carouselHidden)
        assertEquals("the rows as they were", shown.shownRows, hidden.shownRows)
        // No place kept for it on a TV, whatever Home still waits for.
        for (waiting in listOf(hidden.copy(isRestoring = true), hidden.copy(pending = HomeStep.FINISHING), hidden.copy(isLoading = true, updatedAt = null))) {
            assertFalse("no place kept: $waiting", waiting.awaitsCarousel)
        }
        // Settings → Row order: its switch off, not a row of Home.
        val settings = UiMappers.rowOrder(hiddenState)
        assertTrue(settings.carouselHidden)
        assertFalse(settings.home.any { it.key == RowOrder.HOME_CAROUSEL })
        assertFalse(UiMappers.rowOrder(Fixtures.state()).carouselHidden)
        // Shown again: the same carousel, at once.
        val again = Fixtures.state(library = hiddenState.library.keepingRowOrder(SyncRows(SyncRows.HOME, hidden = emptyList(), updatedAt = 2)))
        assertEquals(shown.hero.map { it.item.key }, UiMappers.home(again, labels, Fixtures.NOW, Fixtures.kept()).hero.map { it.item.key })
    }

    /** Prepare new titles asks neither the carousel's titles nor those whose release it needs while it is hidden. */
    @Test
    fun nothingIsPreparedForAHiddenCarousel() {
        val showcase = UiMappers.showcase(Fixtures.state(), Fixtures.kept())
        assertTrue("a carousel to leave out", showcase.heroItems(Fixtures.NOW).isNotEmpty())
        // Only the rows' titles: the new movies and series, and the trending ones.
        val forRows = (showcase.newReleases(Fixtures.NOW, 50) + showcase.trending()).distinctBy { it.key }.take(50).map { it.key }
        assertEquals(forRows, showcase.aheadTitles(Fixtures.NOW, 50, carousel = false).map { it.key })
        assertTrue("with the carousel, its titles too", showcase.aheadTitles(Fixtures.NOW, 50).map { it.key }.containsAll(showcase.heroItems(Fixtures.NOW).map { it.key }))
    }

    /** The carousel and every row hidden: Home says so, once its catalogue is read; one thing shown is enough for it not to. */
    @Test
    fun homeKnowsWhenEverythingIsHidden() {
        val rowKeys = UiMappers.rowOrder(Fixtures.state()).home.map { it.key }
        fun home(hidden: List<String>, restoring: Boolean = false) = UiMappers.home(
            Fixtures.state(library = LibraryState(rowOrders = listOf(SyncRows(SyncRows.HOME, hidden = hidden, updatedAt = 1)))).copy(isRestoring = restoring),
            labels, Fixtures.NOW, Fixtures.kept(),
        )
        val all = rowKeys + RowOrder.HOME_CAROUSEL
        assertTrue("everything", home(all).everythingHidden)
        assertTrue("a row left on with nothing in it changes nothing", home(all - RowOrder.MY_LIST).everythingHidden)
        assertFalse("not while the catalogue is read", home(all, restoring = true).everythingHidden)
        assertFalse("the carousel shown", home(rowKeys).everythingHidden)
        assertFalse("a row shown", home(all - RowOrder.HOME_NEW_MOVIES).everythingHidden)
        assertFalse("nothing hidden", home(emptyList()).everythingHidden)
    }

    /**
     * A row left on that fills by itself after Home is drawn is not Home hidden: Trending, asked of TMDb at each start,
     * and a selection, whose titles' details are read or fetched. Trending never fills without a token TMDb takes.
     */
    @Test
    fun aRowThatStillFillsIsNotEverythingHidden() {
        val selection = SyncSelection("4d3c2b1a-0000-4000-8000-000000000001", "Evening", tags = listOf(Selections.GENRE + "drama"), tabs = listOf(RowOrder.HOME), updatedAt = 1)
        val token = AppSettings(activePlaylistId = Fixtures.PLAYLIST_ID, serviceKeys = listOf(SyncKey(SyncKey.TMDB, "example-token", 1)))
        val rowKeys = UiMappers.rowOrder(Fixtures.state()).home.map { it.key } + RowOrder.HOME_CAROUSEL
        fun state(shown: String?, settings: AppSettings = token, selections: List<SyncSelection> = emptyList()) = Fixtures.state(
            library = LibraryState(rowOrders = listOf(SyncRows(SyncRows.HOME, hidden = rowKeys.filter { it != shown }, updatedAt = 1)), selections = selections),
            settings = settings,
        )
        fun hidden(state: OndoState): Boolean = UiMappers.home(state, labels, Fixtures.NOW).everythingHidden
        assertFalse("Trending to come", hidden(state(RowOrder.TRENDING)))
        assertTrue("Trending without a token", hidden(state(RowOrder.TRENDING, settings = AppSettings(activePlaylistId = Fixtures.PLAYLIST_ID))))
        assertTrue("Trending with a token refused", hidden(state(RowOrder.TRENDING).copy(tmdbRefused = true)))
        assertTrue("Trending hidden too", hidden(state(shown = null)))
        assertFalse("a selection to come", hidden(state(shown = null, selections = listOf(selection))))
        // Home kept from the last start, its catalogue read and not worked out yet: likewise.
        val waiting = state(RowOrder.TRENDING)
        val kept = requireNotNull(HomeSnapshots.of(UiMappers.home(waiting, labels, Fixtures.NOW), waiting, labels))
        assertFalse("kept from the last start", HomeSnapshots.home(kept, waiting, Fixtures.NOW).everythingHidden)
    }

    /**
     * A row left on that stays empty never leaves Home blank: once TMDb was asked for Trending, whatever came of it, and
     * once what a selection's titles are picked by is read, Home says there is nothing to show; not before, and never
     * that everything is hidden.
     */
    @Test
    fun aRowThatStaysEmptyIsSaidOnceItsWorkIsDone() {
        val token = AppSettings(activePlaylistId = Fixtures.PLAYLIST_ID, serviceKeys = listOf(SyncKey(SyncKey.TMDB, "example-token", 1)))
        val rowKeys = UiMappers.rowOrder(Fixtures.state()).home.map { it.key } + RowOrder.HOME_CAROUSEL
        fun state(shown: String?, tag: String? = null) = Fixtures.state(
            library = LibraryState(
                rowOrders = listOf(SyncRows(SyncRows.HOME, hidden = rowKeys.filter { it != shown }, updatedAt = 1)),
                selections = listOfNotNull(tag?.let { SyncSelection("4d3c2b1a-0000-4000-8000-000000000001", "Evening", tags = listOf(it), tabs = listOf(RowOrder.HOME), updatedAt = 1) }),
            ),
            settings = token,
        )
        fun check(what: String, home: HomeUiState, says: Boolean) {
            assertTrue("$what: no row", home.shownRows.isEmpty())
            assertEquals("$what: says there is nothing to show", says, home.nothingToShow)
            assertFalse("$what: not everything is hidden", home.everythingHidden)
        }
        val trending = state(RowOrder.TRENDING)
        check("TMDb not asked yet", UiMappers.home(trending, labels, Fixtures.NOW), says = false)
        check("TMDb asked for another playlist", UiMappers.home(trending.copy(trendingAskedFor = "another"), labels, Fixtures.NOW), says = false)
        check("TMDb asked", UiMappers.home(trending.copy(trendingAskedFor = trending.activePlaylistId), labels, Fixtures.NOW), says = true)
        // Channels only, their row hidden: TMDb is never asked, nothing is waited for.
        val channelsOnly = trending.copy(content = trending.content.copy(movies = emptyList(), series = emptyList(), movieCategories = emptyList(), seriesCategories = emptyList()))
        assertTrue("channels to show", channelsOnly.content.channels.isNotEmpty())
        check("channels only", UiMappers.home(channelsOnly, labels, Fixtures.NOW), says = true)
        val genre = state(shown = null, tag = Selections.GENRE + "no such genre")
        check("what the device kept not read yet", UiMappers.home(genre, labels, Fixtures.NOW, keptRead = false), says = false)
        check("a selection without titles", UiMappers.home(genre, labels, Fixtures.NOW), says = true)
        val award = state(shown = null, tag = Selections.AWARD + "no such award")
        check("the awards not read yet", UiMappers.home(award.copy(awardsPending = true), labels, Fixtures.NOW), says = false)
        check("a selection of awards without titles", UiMappers.home(award, labels, Fixtures.NOW), says = true)
    }

    // Every Home.

    /** How many times Row order was opened from Home. */
    private var rowOrderOpened = 0
    private val actions = HomeActions(onRowOrder = { rowOrderOpened++ })

    /** A Home and the tag of its first row. */
    private class Surface(val name: String, val content: @Composable (HomeUiState) -> Unit)

    /** Every Home of the Android app: a phone's or a tablet's, and a TV's. A new Home goes here. */
    private val surfaces = listOf(
        Surface("phone") { state -> OndoTheme { HomeScreen(state, actions, autoAdvance = false) } },
        Surface("tv") { state -> OndoTvTheme { TvHomeScreen(state, actions, autoAdvance = false) } },
    )

    private fun movie(id: String, name: String) = ShowcaseItem.MovieItem(
        Movie(id = id, name = name, categoryId = "m-drama", streamUrl = "https://example.com/movie/$id.mp4", year = 2024, addedAt = 1_700_000_000L),
    )

    private val movies = (1..8).map { movie("$it", "Example Film $it") }
    private val resume = movies.take(3).map { ResumeItem("resume:${it.key}", it.title, subtitle = "2024", imageUrl = null, progress = 0.4f, minutesLeft = 7, hasPage = true, showcase = it) }
    private val hero = listOf(HeroPage(movies[5], meta = "Movie · 2024", inMyList = false, resumable = false, plot = "A keeper counts the ships that never come."))
    private val rows = HomeUiState(playlistName = "Example Playlist", continueWatching = resume, newMovies = movies, hasVod = true, updatedAt = 1_760_000_000_000L)

    private fun top(tag: String): Dp = compose.onNodeWithTag(tag, useUnmergedTree = true).getUnclippedBoundsInRoot().top

    private fun count(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().size

    /**
     * On every Home ([surfaces]), the carousel hidden: no frame, no place kept for it (even while Home still waits for
     * its catalogue), and the first row where it is on a Home that has no carousel at all, higher than under one.
     */
    @Test
    fun everyHomeStartsAtItsFirstRowWithTheCarouselHidden() {
        val states = mapOf(
            "with the carousel" to rows.copy(hero = hero),
            "without one" to rows.copy(keptWithoutCarousel = true),
            "hidden" to rows.copy(carouselHidden = true),
            "hidden, Home still getting ready" to rows.copy(carouselHidden = true, isRestoring = true, pending = HomeStep.READING),
        )
        var surface by mutableIntStateOf(0)
        var state by mutableStateOf(rows)
        compose.setContent { surfaces[surface].content(state) }
        surfaces.forEachIndexed { index, each ->
            val tops = states.mapValues { (_, shown) ->
                compose.runOnIdle {
                    surface = index
                    state = shown
                }
                compose.waitForIdle()
                top("shelfResumeMovies")
            }
            for (hidden in listOf("hidden", "hidden, Home still getting ready")) {
                compose.runOnIdle { state = states.getValue(hidden) }
                compose.waitForIdle()
                assertEquals("${each.name}, $hidden: no carousel", 0, count("hero"))
                assertEquals("${each.name}, $hidden: no place kept for it", 0, count("heroPlaceholder"))
                assertTrue("${each.name}, $hidden: ${tops[hidden]} where it is without one (${tops["without one"]})", (tops.getValue(hidden) - tops.getValue("without one")).value in -1f..1f)
                assertTrue("${each.name}, $hidden: ${tops[hidden]} above the row under a carousel (${tops["with the carousel"]})", tops.getValue(hidden) < tops.getValue("with the carousel"))
            }
        }
    }

    /** The carousel and every row hidden, on every Home ([surfaces]): where to show them again, and the way there. */
    private val nothing = rows.copy(carouselHidden = true, order = emptyList())

    @Test
    fun everyHomeWithEverythingHiddenSaysWhereToShowItAgain() {
        var surface by mutableIntStateOf(0)
        var state by mutableStateOf(nothing)
        compose.setContent { surfaces[surface].content(state) }
        surfaces.forEachIndexed { index, each ->
            compose.runOnIdle {
                surface = index
                state = nothing
                rowOrderOpened = 0
            }
            compose.waitForIdle()
            compose.onNodeWithText("Everything on Home is hidden. Choose what to show in Settings, Row order.").assertIsDisplayed()
            // As OK on a remote or a tap: a TV's button takes no touch.
            compose.onNodeWithTag("openRowOrder").performSemanticsAction(SemanticsActions.OnClick)
            compose.runOnIdle { assertEquals("${each.name}: its button opens Row order", 1, rowOrderOpened) }
            for ((name, shown) in mapOf("a row shown" to rows.copy(carouselHidden = true), "the carousel shown" to nothing.copy(carouselHidden = false, hero = hero))) {
                compose.runOnIdle { state = shown }
                compose.waitForIdle()
                assertEquals("${each.name}, $name: no message", 0, count("everythingHidden"))
            }
        }
    }

    /** What is left on stays empty: every Home ([surfaces]) says so in its own words, with the same button; nothing meanwhile. */
    @Test
    fun everyHomeWhoseRowsStayEmptySaysSo() {
        var surface by mutableIntStateOf(0)
        var state by mutableStateOf(nothing)
        compose.setContent { surfaces[surface].content(state) }
        surfaces.forEachIndexed { index, each ->
            compose.runOnIdle {
                surface = index
                state = nothing.copy(rowsLeftOn = true, rowsToCome = true)
                rowOrderOpened = 0
            }
            compose.waitForIdle()
            assertEquals("${each.name}: nothing said while a row may fill", 0, count("everythingHidden"))
            compose.runOnIdle { state = nothing.copy(rowsLeftOn = true) }
            compose.waitForIdle()
            compose.onNodeWithText("Nothing to show on Home right now. Choose what to show in Settings, Row order.").assertIsDisplayed()
            compose.onNodeWithTag("openRowOrder").performSemanticsAction(SemanticsActions.OnClick)
            compose.runOnIdle { assertEquals("${each.name}: its button opens Row order", 1, rowOrderOpened) }
        }
    }

    // A TV's focus.

    private var homeState by mutableStateOf(rows)

    /** Home, or another page over it (Settings): Home's composition goes meanwhile, its saved state stays. */
    private var onHome by mutableStateOf(true)
    private var memory: FocusMemory? = null

    private fun show(initial: HomeUiState) {
        homeState = initial
        var inputModes: InputModeManager? = null
        compose.setContent {
            inputModes = LocalInputModeManager.current
            OndoTheme {
                TelevisionFrame {
                    TvNavigationFrame(TopLevel.HOME, showBar = true, onSelect = {}, onSearch = {}, onSettings = {}) {
                        CompositionLocalProvider(LocalFocusMemory provides rememberFocusMemory().also { memory = it }) {
                            val pages = rememberSaveableStateHolder()
                            FocusEntry {
                                if (onHome) pages.SaveableStateProvider("home") { TvHomeScreen(homeState, actions, autoAdvance = false) }
                                else Box(Modifier.fillMaxSize().testTag("settingsPage"))
                            }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.runOnIdle { inputModes?.requestInputMode(InputMode.Keyboard) }
        compose.mainClock.autoAdvance = false
        advance(1_500)
    }

    /**
     * Settings opened from the top bar (the focus on the bar, Home's memory keeping the item it had), [change] made
     * there, then Back: Home is drawn anew and its memory gives the focus back ([FocusMemory.cameBack]).
     */
    private fun throughSettings(change: HomeUiState) {
        press(Key.DirectionUp)
        assertTrue("on the top bar, not ${focusedTag()}", focusedIn("topBar"))
        val kept = requireNotNull(memory)
        compose.runOnIdle {
            kept.leaving = true
            onHome = false
        }
        advance(500)
        homeState = change
        advance(500)
        compose.runOnIdle { onHome = true }
        advance(100)
        compose.runOnIdle { kept.cameBack() }
        advance(1_500)
    }

    private fun advance(ms: Long) {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idle()
        compose.mainClock.advanceTimeBy(ms)
        compose.waitForIdle()
    }

    private fun press(key: Key) {
        compose.onAllNodes(isFocused()).onLast().performKeyInput { pressKey(key) }
        advance(500)
    }

    private fun focusedTag(): String =
        compose.onAllNodes(isFocused()).fetchSemanticsNodes().lastOrNull()?.config?.getOrNull(SemanticsProperties.TestTag).orEmpty()

    private fun focusedIn(tag: String) = compose.onAllNodes(isFocused() and hasAnyAncestor(hasTestTag(tag))).fetchSemanticsNodes().isNotEmpty()

    private fun firstCardFocused(shelf: String): Boolean = compose.onAllNodes(hasClickAction() and hasAnyAncestor(hasTestTag(shelf))).onFirst()
        .fetchSemanticsNode().config.getOrNull(SemanticsProperties.Focused) == true

    private fun playFocused(): Boolean =
        compose.onAllNodesWithTag("heroPlay").fetchSemanticsNodes().singleOrNull()?.config?.getOrNull(SemanticsProperties.Focused) == true

    /**
     * The carousel hidden, at a cold start too (the catalogue still read): Home's first focusable item is the first card
     * of its first row, below the top bar with the playlist's name above it, as on a Home without featured titles; Up
     * from it goes to the bar, not to a place for the carousel; Down comes back to that card.
     */
    @Test
    fun aTvFocusesTheFirstCardAndUpFromTheFirstRowReachesTheBar() {
        show(rows.copy(carouselHidden = true, isRestoring = true, pending = HomeStep.READING))
        assertEquals("no place kept for the carousel", 0, count("heroPlaceholder"))
        assertTrue("the focus on the first row, not ${focusedTag()}", focusedIn("shelfResumeMovies"))
        assertTrue("on its first card", firstCardFocused("shelfResumeMovies"))
        val shelfTop = top("shelfResumeMovies")
        assertTrue("below the top bar (84 dp): $shelfTop", shelfTop >= 84.dp)
        assertEquals("the playlist's name above the rows", 1, compose.onAllNodes(hasText("Example Playlist") and hasAnyAncestor(hasTestTag("home")), useUnmergedTree = true).fetchSemanticsNodes().size)
        // Home whole: nothing moves.
        homeState = rows.copy(carouselHidden = true)
        advance(1_000)
        assertTrue("the first row did not move: $shelfTop then ${top("shelfResumeMovies")}", (top("shelfResumeMovies") - shelfTop).value in -1f..1f)
        press(Key.DirectionUp)
        assertTrue("Up from the first row: the top bar, not ${focusedTag()}", focusedIn("topBar"))
        assertFalse("nothing of Home has the focus", focusedIn("home"))
        press(Key.DirectionDown)
        assertTrue("Down: back on the first row, not ${focusedTag()}", focusedIn("shelfResumeMovies"))
    }

    /** Home's header, the playlist's name and when it was updated, whole on screen below the top bar's band, [first] under it. */
    private fun assertHeaderWhole(step: String, first: String) {
        val bar = compose.onNodeWithTag("topBarBand", useUnmergedTree = true).getUnclippedBoundsInRoot().bottom
        val inHome = hasAnyAncestor(hasTestTag("home"))
        val name = compose.onNode(hasText("Example Playlist") and inHome, useUnmergedTree = true)
        val updated = compose.onNode(hasTestTag("lastUpdate") and inHome, useUnmergedTree = true)
        for ((what, node) in listOf("the playlist's name" to name, "when it was updated" to updated)) {
            val whole = node.getUnclippedBoundsInRoot()
            val seen = node.getBoundsInRoot()
            assertTrue("$step: $what at ${whole.top}, under the top bar's band ($bar)", whole.top >= bar - 0.5.dp)
            assertTrue("$step: $what cut, ${seen.top} to ${seen.bottom} of ${whole.top} to ${whole.bottom}", (seen.bottom - seen.top) >= (whole.bottom - whole.top) - 0.5.dp)
        }
        val under = updated.getUnclippedBoundsInRoot().bottom
        assertTrue("$step: $first at ${top(first)}, under the header ($under)", top(first) >= under)
    }

    /**
     * The carousel hidden, Home is at its very top as it opens and each time the remote is back on its first row (Down
     * then Up, from one row further too): the focus on a card never scrolls the header under the top bar.
     */
    @Test
    fun aTvShowsTheHeaderWholeAtTheStartAndBackOnTheFirstRow() {
        show(rows.copy(carouselHidden = true, newSeries = movies))
        assertTrue("on the first card, not ${focusedTag()}", firstCardFocused("shelfResumeMovies"))
        assertHeaderWhole("at the start", "shelfResumeMovies")
        press(Key.DirectionRight)
        assertHeaderWhole("along the first row", "shelfResumeMovies")
        for (rowsDown in 1..2) {
            repeat(rowsDown) { press(Key.DirectionDown) }
            advance(1_000)
            val reached = if (rowsDown == 1) "shelfNewMovies" else "shelfNewSeries"
            assertTrue("Down $rowsDown: on $reached, not ${focusedTag()}", focusedIn(reached))
            assertTrue("Down $rowsDown: $reached whole below the top bar, at ${top(reached)}", top(reached) >= 84.dp)
            repeat(rowsDown) { press(Key.DirectionUp) }
            advance(1_000)
            assertTrue("Up $rowsDown: back on the first row, not ${focusedTag()}", focusedIn("shelfResumeMovies"))
            assertHeaderWhole("Down then Up, $rowsDown", "shelfResumeMovies")
        }
    }

    /** Everything hidden: the same, the focus on the message's button; Down has nowhere to go, Up is the top bar. */
    @Test
    fun aTvShowsTheHeaderWholeWithEverythingHidden() {
        show(nothing)
        assertEquals("on the button", "openRowOrder", focusedTag())
        assertHeaderWhole("at the start", "everythingHidden")
        press(Key.DirectionDown)
        press(Key.DirectionUp)
        assertHeaderWhole("Down then Up", "everythingHidden")
        if (!focusedIn("topBar")) press(Key.DirectionUp)
        assertTrue("on the top bar, not ${focusedTag()}", focusedIn("topBar"))
        press(Key.DirectionDown)
        assertEquals("back on the button", "openRowOrder", focusedTag())
        assertHeaderWhole("back from the top bar", "everythingHidden")
    }

    /** Shown again while Home is on screen, the carousel is there at once, Play focused as Home opens at its top. */
    @Test
    fun shownAgainTheCarouselIsBackWithPlayFocused() {
        show(rows.copy(carouselHidden = true))
        assertTrue(focusedIn("shelfResumeMovies"))
        homeState = rows.copy(hero = hero)
        advance(1_500)
        assertEquals("the carousel back", 1, count("heroPlay"))
        assertEquals("no place kept: it is there", 0, count("heroPlaceholder"))
        assertTrue("Play has the focus, not ${focusedTag()}", playFocused())
    }

    /**
     * Play had the focus, then the carousel was hidden in Settings: back on Home, the focus is on the first card of the
     * first row, not lost on Play gone. Shown again in Settings with a card focused: back on Home, Play has it.
     */
    @Test
    fun hiddenThenShownThroughSettingsTheFocusLandsWhereHomeStarts() {
        show(rows.copy(hero = hero))
        assertTrue("Play has the focus, not ${focusedTag()}", playFocused())
        throughSettings(rows.copy(carouselHidden = true))
        assertEquals("the carousel hidden", 0, count("hero"))
        assertTrue("the focus on the first row, not ${focusedTag()}", focusedIn("shelfResumeMovies"))
        assertTrue("on its first card", firstCardFocused("shelfResumeMovies"))
        // The first card focused, the carousel shown again in Settings.
        press(Key.DirectionDown)
        press(Key.DirectionUp)
        assertTrue("back on the first row, not ${focusedTag()}", focusedIn("shelfResumeMovies"))
        throughSettings(rows.copy(hero = hero))
        assertEquals("the carousel back", 1, count("heroPlay"))
        assertTrue("Play has the focus, not ${focusedTag()}", playFocused())
    }

    /**
     * Everything hidden: the remote is on the message's button, OK opens Row order, Up reaches the bar and Down comes
     * back. A row shown again in Settings: back on Home, its first card has the focus; all hidden again, the button.
     */
    @Test
    fun withEverythingHiddenTheRemoteIsOnTheButtonThatOpensRowOrder() {
        show(nothing)
        assertEquals("the button has the focus", "openRowOrder", focusedTag())
        press(Key.DirectionCenter)
        assertEquals("OK opens Row order", 1, rowOrderOpened)
        press(Key.DirectionUp)
        assertTrue("Up: the top bar, not ${focusedTag()}", focusedIn("topBar"))
        press(Key.DirectionDown)
        assertEquals("Down: back on the button", "openRowOrder", focusedTag())
        throughSettings(rows.copy(carouselHidden = true))
        assertEquals("the message gone", 0, count("everythingHidden"))
        assertTrue("the focus on the first row, not ${focusedTag()}", focusedIn("shelfResumeMovies"))
        throughSettings(nothing)
        assertEquals("the button has the focus", "openRowOrder", focusedTag())
    }

    /**
     * The message coming or going while Home is on screen (a row filled by another device, or emptied) never takes the
     * focus from a viewer on the top bar, nor from the card they are on.
     */
    @Test
    fun theMessageComingOrGoingByItselfNeverMovesTheFocus() {
        val myListOnly = nothing.copy(order = listOf(RowOrder.MY_LIST))
        show(myListOnly)
        assertEquals("the message, My List left on and empty", "openRowOrder", focusedTag())
        press(Key.DirectionUp)
        assertTrue("on the top bar, not ${focusedTag()}", focusedIn("topBar"))
        homeState = myListOnly.copy(myList = movies)
        advance(1_500)
        assertEquals("My List is there", 0, count("everythingHidden"))
        assertTrue("still on the top bar, not ${focusedTag()}", focusedIn("topBar"))
        homeState = myListOnly
        advance(1_500)
        assertEquals("the message is back", 1, count("everythingHidden"))
        assertTrue("still on the top bar, not ${focusedTag()}", focusedIn("topBar"))
        // The rows arranged otherwise by sync, the viewer on the bar: likewise.
        homeState = rows.copy(carouselHidden = true, order = listOf(RowOrder.HOME_NEW_MOVIES))
        advance(1_500)
        assertTrue("still on the top bar, not ${focusedTag()}", focusedIn("topBar"))
    }

    /** Back on Home from a page that changed no row (a title added to My List from it), the focus is not moved either. */
    @Test
    fun aRowFilledFromAnotherPageDoesNotStartHomeAnew() {
        val myListOnly = nothing.copy(order = listOf(RowOrder.HOME_NEW_MOVIES, RowOrder.MY_LIST), newMovies = movies)
        show(myListOnly)
        press(Key.DirectionRight)
        val card = focusedDescription()
        assertTrue("on a card", card.isNotEmpty())
        assertNotEquals("not the first one, where Home starts", movies.first().title, card)
        throughSettings(myListOnly.copy(myList = movies.take(2)))
        assertEquals("the same card again", card, focusedDescription())
    }

    private fun focusedDescription(): String =
        compose.onAllNodes(isFocused()).fetchSemanticsNodes().lastOrNull()?.config?.getOrNull(SemanticsProperties.ContentDescription)?.joinToString().orEmpty()
}
