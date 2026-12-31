package com.markedoe.ondo.ui

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.ui.theme.OndoTheme
import com.markedoe.ondo.ui.tv.FocusEntry
import com.markedoe.ondo.ui.tv.LocalFocusMemory
import com.markedoe.ondo.ui.tv.TelevisionFrame
import com.markedoe.ondo.ui.tv.TvNavigationFrame
import com.markedoe.ondo.ui.tv.focusMemory
import com.markedoe.ondo.ui.tv.rememberFocusMemory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * On a TV, Back from a page to the card it was opened from, whatever the order things come in: what each page shows
 * arrives a chosen number of frames late, the page opened as well as the one under it. The page that closes used to take
 * the focus back when what it shows had just come, then left it on the top bar as it went.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
class TvBackAsAPageLoadsTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard(limitSeconds = 240)

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var pages: NavHostController

    /** Whether each page has what it shows, or is still loading it. */
    private var cardsShown by mutableStateOf(true)
    private var detailShown by mutableStateOf(false)

    @Composable
    private fun Page(content: @Composable () -> Unit) =
        CompositionLocalProvider(LocalFocusMemory provides rememberFocusMemory()) { FocusEntry(Modifier.fillMaxSize()) { content() } }

    @Composable
    private fun Item(tag: String, initial: Boolean = false) = Box(Modifier.focusMemory(tag, initial).size(80.dp).testTag(tag).focusable())

    private fun start(first: String = "cards") {
        var inputModes: InputModeManager? = null
        compose.setContent {
            inputModes = LocalInputModeManager.current
            pages = rememberNavController()
            val entry by pages.currentBackStackEntryAsState()
            OndoTheme {
                TelevisionFrame {
                    TvNavigationFrame(TopLevel.MOVIES, showBar = entry?.destination?.route != "detail", onSelect = {}, onSearch = {}, onSettings = {}) {
                        // The app's fade between pages (OndoApp).
                        NavHost(pages, first, enterTransition = { fadeIn(tween(220)) }, exitTransition = { fadeOut(tween(220)) }) {
                            composable("cards") {
                                Page {
                                    if (cardsShown) {
                                        Row(Modifier.padding(top = 200.dp)) {
                                            Item("first", initial = true)
                                            Item("card")
                                        }
                                    }
                                }
                            }
                            composable("tab") { Page { Item("other", initial = true) } }
                            composable("detail") { Page { if (detailShown) Item("play", initial = true) } }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.runOnIdle { inputModes?.requestInputMode(InputMode.Keyboard) }
        compose.mainClock.autoAdvance = false
        frames(40)
        if (first != "cards") return
        compose.onNodeWithTag("card").requestFocus()
        frames(10)
        assertEquals("card", focused())
    }

    private fun frames(count: Int) = repeat(count) {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idle()
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
    }

    private fun focused(): String =
        compose.onAllNodes(isFocused()).fetchSemanticsNodes().lastOrNull()?.config?.getOrNull(SemanticsProperties.TestTag).orEmpty()

    private fun set(what: () -> Unit) = compose.runOnUiThread { what() }

    /** The page opened, what it shows there [frames] later (null: not before Back). */
    private fun open(frames: Int?) {
        set {
            detailShown = false
            pages.navigate("detail")
        }
        if (frames == null) return
        frames(frames)
        set { detailShown = true }
    }

    /** Back, the cards there [late] frames after it. */
    private fun back(late: Int) {
        set {
            if (late > 0) cardsShown = false
            pages.popBackStack()
        }
        frames(late)
        set { cardsShown = true }
    }

    @Test
    fun theCardHasTheFocusWheneverEachPageHasWhatItShows() {
        start()
        // At once, within the fade, just after it (between two looks of the page at whether it has the focus), after one second.
        for (loads in listOf(0, 2, 10, 15, 17, 62)) for (pause in listOf(1, 4)) for (late in listOf(0, 2, 10, 62)) {
            open(loads)
            frames(pause)
            back(late)
            frames(50)
            assertEquals("the page's content after $loads frames, Back $pause later, the cards after $late", "card", focused())
        }
    }

    /** OK on a card while its own page still fades in, then Back: the page was never whole on screen before it was left. */
    @Test
    fun theCardHasTheFocusOnAPageLeftAsItFadedIn() {
        start(first = "tab")
        for (fade in listOf(3, 5, 8, 11)) for (pause in listOf(1, 4, 10, 40)) {
            set { pages.navigate("cards") }
            frames(fade)
            compose.onNodeWithTag("card").requestFocus()
            frames(1)
            open(0)
            frames(pause)
            back(0)
            frames(50)
            assertEquals("OK $fade frames after the page opened, Back $pause later", "card", focused())
            set { pages.popBackStack() }
            frames(40)
        }
    }

    /** What the page shows comes once it is closing. */
    @Test
    fun aPageThatClosesNeverTakesTheFocus() {
        start()
        for (after in listOf(1, 3, 8)) for (late in listOf(0, 2)) {
            open(null)
            frames(25)
            back(late)
            frames(after)
            set { detailShown = true }
            repeat(50) {
                frames(1)
                assertTrue("its content $after frames after Back, the cards after $late: the focus on the page that closes", focused() != "play")
            }
            assertEquals("its content $after frames after Back, the cards after $late", "card", focused())
        }
    }

    /** The viewer moves along the bar while the cards load: the remote stays there. */
    @Test
    fun aKeyPressedCallsTheReturnOff() {
        start()
        open(0)
        frames(62)
        set {
            cardsShown = false
            pages.popBackStack()
        }
        frames(20)
        compose.onNodeWithTag(TopLevel.MOVIES.tag).requestFocus()
        frames(2)
        compose.onAllNodes(isFocused()).onLast().performKeyInput { pressKey(Key.DirectionRight) }
        frames(2)
        val tab = focused()
        assertTrue("on the bar, not on $tab", tab.startsWith("tab") && tab != TopLevel.MOVIES.tag)
        set { cardsShown = true }
        frames(60)
        assertEquals(tab, focused())
    }
}
