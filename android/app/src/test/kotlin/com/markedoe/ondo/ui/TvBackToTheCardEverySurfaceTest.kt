package com.markedoe.ondo.ui

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import com.markedoe.ondo.Fixtures
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.UncaughtErrors
import com.markedoe.ondo.data.AppSettings
import com.markedoe.ondo.data.AppStore
import com.markedoe.ondo.data.FakeHttp
import com.markedoe.ondo.data.Favorite
import com.markedoe.ondo.data.ItemKind
import com.markedoe.ondo.data.LibraryState
import com.markedoe.ondo.data.OndoRepository
import com.markedoe.ondo.data.UserCollection
import com.markedoe.ondo.ui.components.LocalCarouselAutoAdvance
import com.markedoe.ondo.ui.theme.OndoTheme
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * On a TV, Back from a page lands on the card it was opened from, never on the top bar, wherever that card is: pressed
 * once the page is settled, and at once, as it still fades in (the page under it was then never taken down).
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
class TvBackToTheCardEverySurfaceTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard(limitSeconds = 240)

    @get:Rule val uncaught = UncaughtErrors()
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val folder = TemporaryFolder()

    /**
     * Every page that opens another from a card. A new one is added here. [tab]: the tab it is reached from; [page]: its
     * tag; [cards]: where its cards are; [opens]: the page a card opens.
     */
    private enum class Surface(val tab: String, val page: String, val cards: String, val opens: String = "detail") {
        HOME("tabHome", "home", "shelfNewMovies"),
        MOVIES("tabMovies", "vod", "vod"),
        SERIES("tabSeries", "vod", "vod"),
        MY_LIST("tabMyList", "myList", "myList"),
        MY_LIST_PEOPLE("tabMyList", "myList", "myList", opens = "person"),
        MY_LIST_COLLECTIONS("tabMyList", "myList", "myList", opens = "collection"),
        COLLECTION("tabMyList", "collection", "collection"),
        CATEGORY_GRID("tabMovies", "grid", "grid"),
        SEARCH("tabHome", "search", "searchMovies"),
    }

    private val titles = (Fixtures.content.movies.map { it.name } + Fixtures.content.series.map { it.name }).toSet()

    private var focusManager: FocusManager? = null

    private fun kept(id: String, name: String) = Favorite(Fixtures.PLAYLIST_ID, ItemKind.MOVIE, id, name, addedAt = Fixtures.NOW)

    private fun start() {
        val store = AppStore(folder.root)
        store.savePlaylists(listOf(Fixtures.playlist))
        store.saveSettings(AppSettings(activePlaylistId = Fixtures.PLAYLIST_ID))
        val movies = listOf(Fixtures.northernLights, Fixtures.glassCity, Fixtures.silentHarbor).map { kept(it.id, it.name) }
        store.saveLibrary(
            LibraryState(
                favorites = movies + Favorite.person("Ana Lima", null, Fixtures.NOW),
                collections = listOf(UserCollection("c1", "Weekend", movies)),
            ),
        )
        val content = Fixtures.content.copy(fetchedAt = Fixtures.NOW)
        store.saveContent(Fixtures.PLAYLIST_ID, content)
        val repository = OndoRepository(store, FakeHttp(emptyMap()), CoroutineScope(SupervisorJob() + Dispatchers.Main), metadata = Fixtures.metadata(content), now = { Fixtures.NOW })
        val viewModel = OndoViewModel(repository, Labels(), computation = composeTestComputation, minutes = flowOf(Fixtures.NOW))
        var inputModes: InputModeManager? = null
        compose.setContent {
            inputModes = LocalInputModeManager.current
            focusManager = LocalFocusManager.current
            OndoTheme { CompositionLocalProvider(LocalCarouselAutoAdvance provides false) { OndoApp(viewModel) } }
        }
        compose.waitUntil(10_000) { exists("home") }
        compose.runOnIdle { inputModes?.requestInputMode(InputMode.Keyboard) }
        compose.mainClock.autoAdvance = false
        settle()
    }

    /** The main thread's clock and Compose's keep pace with real time, as on a device (pages load in the background). */
    private fun settle(ms: Long = 300) {
        val deadline = System.currentTimeMillis() + ms
        do {
            Thread.sleep(20)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            compose.mainClock.advanceTimeBy(20)
            compose.waitForIdle()
            uncaught.check()
        } while (System.currentTimeMillis() < deadline)
    }

    private fun waitFor(what: String, step: Long = 60, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "timed out waiting for $what; the focus is on ${focused()}" }
            settle(step)
        }
    }

    private fun exists(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    private fun focusedNode(): SemanticsNode? = compose.onAllNodes(isFocused()).fetchSemanticsNodes().lastOrNull()

    private fun focusedTag(): String = focusedNode()?.config?.getOrNull(SemanticsProperties.TestTag).orEmpty()

    private fun focusedIn(tag: String) = compose.onAllNodes(isFocused() and hasAnyAncestor(hasTestTag(tag))).fetchSemanticsNodes().isNotEmpty()

    private fun focused(): String = focusedNode()?.let { node ->
        node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
            ?: node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ")
            ?: node.config.getOrNull(SemanticsProperties.TestTag).orEmpty()
    } ?: "nothing"

    private fun press(key: Key, wait: Long = 120) {
        val node = focusedNode()
        val direction = mapOf(Key.DirectionUp to FocusDirection.Up, Key.DirectionDown to FocusDirection.Down, Key.DirectionLeft to FocusDirection.Left, Key.DirectionRight to FocusDirection.Right)[key]
        if (node != null && direction != null && SemanticsProperties.EditableText in node.config) {
            compose.runOnIdle { focusManager?.moveFocus(direction) }
        } else {
            val target = if (node != null) compose.onAllNodes(isFocused()).onLast() else compose.onAllNodes(isRoot()).onLast()
            target.performKeyInput { pressKey(key) }
        }
        settle(wait)
    }

    private fun pressUntil(key: Key, max: Int = 20, done: () -> Boolean) {
        repeat(max) {
            if (done()) return
            press(key)
        }
        check(done()) { "never reached with $key; the focus is on ${focused()}" }
    }

    private fun back() = compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }

    private fun openTab(tab: String, page: String) {
        pressUntil(Key.DirectionUp, max = 40) { focusedTag().startsWith("tab") }
        pressUntil(Key.DirectionLeft) { focusedTag() == "tabHome" || focusedTag() == tab }
        pressUntil(Key.DirectionRight) { focusedTag() == tab }
        press(Key.DirectionCenter)
        waitFor(page) { exists(page) && !focusedTag().startsWith("tab") }
        settle(500)
    }

    /** One of My List's kinds, chosen. */
    private fun chooseKind(words: String) {
        compose.onAllNodes(hasText(words) and hasClickAction() and hasAnyAncestor(hasTestTag("myList"))).onFirst().requestFocus()
        settle()
        press(Key.DirectionCenter)
    }

    /** From a tab's page to [surface], the remote on one of its cards. */
    private fun reachACard(surface: Surface) {
        when (surface) {
            Surface.HOME -> openTab(surface.tab, "home")
            Surface.MOVIES, Surface.SERIES -> openTab(surface.tab, "vod")
            Surface.MY_LIST -> openTab(surface.tab, "myList")
            Surface.MY_LIST_PEOPLE -> {
                openTab(surface.tab, "myList")
                chooseKind("People")
                pressUntil(Key.DirectionDown) { focusedTag() == "keptPerson-Ana Lima" }
                return
            }
            Surface.MY_LIST_COLLECTIONS, Surface.COLLECTION -> {
                openTab(surface.tab, "myList")
                chooseKind("Collections")
                pressUntil(Key.DirectionDown) { focusedTag() == "collection-Weekend" }
                if (surface == Surface.MY_LIST_COLLECTIONS) return
                press(Key.DirectionCenter)
                waitFor("the collection") { exists("collection") && !exists("myList") }
                settle(500)
            }
            Surface.CATEGORY_GRID -> {
                openTab(surface.tab, "vod")
                pressUntil(Key.DirectionDown) { focusedIn("shelfAll") }
                pressUntil(Key.DirectionRight) { focusedTag() == "seeAllAll" || focusedIn("seeAllAll") }
                press(Key.DirectionCenter)
                waitFor("the grid") { exists("grid") && !exists("vod") }
                settle(500)
            }
            Surface.SEARCH -> {
                pressUntil(Key.DirectionUp, max = 40) { focusedTag().startsWith("tab") }
                pressUntil(Key.DirectionRight) { focusedTag() == "tabSearch" }
                press(Key.DirectionCenter)
                waitFor("Search's field") { focusedTag() == "searchField" }
                compose.onNodeWithTag("searchField").performTextInput("the")
                waitFor("the movies found") { exists("searchMovies") }
                settle(500)
            }
        }
        pressUntil(Key.DirectionDown) { focusedIn(surface.cards) && focused() in titles }
        // The next card, not the first: the one the viewer chose, which no page gives the focus to by itself.
        val first = focused()
        press(Key.DirectionRight)
        assertTrue("$surface: a second card after $first, not ${focused()}", focusedIn(surface.cards) && focused() in titles && focused() != first)
    }

    private fun assertBackOnTheCard(surface: Surface, quick: Boolean) {
        val how = "$surface, Back ${if (quick) "as the page fades in" else "once the page is settled"}"
        val card = focused()
        press(Key.DirectionCenter, wait = 20)
        waitFor("$how: the page of $card", step = 20) { exists(surface.opens) }
        if (!quick) settle(1_000)
        back()
        waitFor("$how: the page closed") { exists(surface.page) && !exists(surface.opens) }
        // Long enough for whatever takes the focus late.
        settle(1_000)
        assertEquals(how, card, focused())
        assertTrue("$how: on ${surface.page}'s own card", focusedIn(surface.page))
    }

    private fun backFromEach(surfaces: List<Surface>) {
        start()
        for (surface in surfaces) {
            reachACard(surface)
            assertBackOnTheCard(surface, quick = true)
            assertBackOnTheCard(surface, quick = false)
            // A page over a tab's: back to that tab, to go on from.
            if (surface.page != "home" && surface.page != "vod" && surface.page != "myList") {
                back()
                waitFor("$surface closed") { !exists(surface.page) }
                settle(500)
            }
        }
    }

    @Test
    fun fromTheTabs() = backFromEach(listOf(Surface.HOME, Surface.MOVIES, Surface.SERIES, Surface.MY_LIST))

    @Test
    fun fromMyListsOtherKindsAndTheOtherPages() = backFromEach(Surface.entries - setOf(Surface.HOME, Surface.MOVIES, Surface.SERIES, Surface.MY_LIST))

    /** Live TV's cards play a channel: the page opened from its choices is the guide. Back leaves the remote on a channel. */
    @Test
    fun fromLiveTv() {
        start()
        openTab("tabLive", "live")
        val channels = Fixtures.channels.map { it.name }
        fun onAChannel() = focusedIn("live") && channels.any { it in focused() }
        pressUntil(Key.DirectionDown) { onAChannel() }
        press(Key.DirectionDown)
        assertTrue("on a channel, not ${focused()}", onAChannel())
        val channel = channels.first { it in focused() }
        for (quick in listOf(true, false)) {
            compose.onNodeWithTag("openGuide").requestFocus()
            settle()
            press(Key.DirectionCenter, wait = 20)
            waitFor("the guide", step = 20) { exists("guide") }
            if (!quick) settle(1_000)
            back()
            waitFor("the guide closed") { exists("live") && !exists("guide") }
            settle(1_000)
            assertTrue("quick $quick: back on $channel, not on ${focused()}", focusedIn("live") && channel in focused())
        }
    }
}
