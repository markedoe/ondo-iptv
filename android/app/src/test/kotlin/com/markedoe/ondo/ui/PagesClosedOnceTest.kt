package com.markedoe.ondo.ui

import android.os.Looper
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import com.markedoe.ondo.Fixtures
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.core.net.HttpClient
import com.markedoe.ondo.core.net.HttpException
import com.markedoe.ondo.data.AppSettings
import com.markedoe.ondo.data.AppStore
import com.markedoe.ondo.data.OndoRepository
import com.markedoe.ondo.ui.components.LocalCarouselAutoAdvance
import com.markedoe.ondo.ui.theme.OndoTheme
import java.io.File
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A page closes once, and the right one: Back pressed twice quickly closes one page, not the one under it too; the Add a
 * playlist form closes once its playlist is added, the screen rotated meanwhile or not, and adds it once.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
class PagesClosedOnceTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val folder = TemporaryFolder()

    private val list = "http://provider.example.com/list.m3u"
    private val catalogue = """
        #EXTM3U
        #EXTINF:6000 group-title="Movies | Drama",Long Road (2025)
        http://provider.example.com/road.mp4
    """.trimIndent()

    /** The provider of [list] answers once this opens. */
    private val gate = CompletableDeferred<Unit>()
    private val provider = object : HttpClient {
        override suspend fun get(url: String, headers: Map<String, String>): ByteArray {
            if (url != list) throw HttpException.BadStatus(404)
            gate.await()
            return catalogue.encodeToByteArray()
        }
    }

    private lateinit var repository: OndoRepository
    private lateinit var viewModel: OndoViewModel

    /** The same content for each activity: the saved state of the one before a rotation is its own. */
    private val app: @Composable () -> Unit = {
        OndoTheme { CompositionLocalProvider(LocalCarouselAutoAdvance provides false) { OndoApp(viewModel) } }
    }

    private fun shown(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    /** Home, then Settings. */
    private fun openSettings() {
        val store = AppStore(folder.root)
        store.savePlaylists(listOf(Fixtures.playlist))
        store.saveSettings(AppSettings(activePlaylistId = Fixtures.PLAYLIST_ID))
        store.saveContent(Fixtures.PLAYLIST_ID, Fixtures.content.copy(fetchedAt = Fixtures.NOW))
        repository = OndoRepository(store, provider, CoroutineScope(SupervisorJob() + Dispatchers.Main), metadata = Fixtures.metadata(), now = { Fixtures.NOW })
        viewModel = OndoViewModel(repository, Labels(), computation = composeTestComputation, minutes = flowOf(Fixtures.NOW))
        compose.activityRule.scenario.onActivity { it.setContent(content = app) }
        compose.waitUntil(10_000) { shown("hero") }
        compose.onNodeWithContentDescription("Settings").performClick()
        compose.waitUntil(10_000) { shown("settings") }
        compose.waitForIdle()
    }

    /** With the clock stopped: the main thread's work and the pages' frames, until [condition]. */
    private fun waitFor(message: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 15_000
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { message }
            Thread.sleep(20)
            advance(20)
        }
    }

    private fun advance(ms: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        compose.mainClock.advanceTimeBy(ms)
        compose.waitForIdle()
    }

    @Test
    fun backPressedTwiceQuicklyClosesOnePage() {
        openSettings()
        compose.onNodeWithTag("settingsList").performScrollToNode(hasTestTag("rowOrderRow"))
        compose.onNodeWithTag("rowOrderRow").performClick()
        compose.waitUntil(10_000) { shown("rowOrder") && !shown("settings") }
        compose.waitForIdle()
        val back = requireNotNull(compose.onNodeWithContentDescription("Back").fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread {
            back()
            back()
        }
        repeat(20) { advance(50) }
        assertFalse("Row order is closed", shown("rowOrder"))
        assertTrue("Settings, under it, is still there", shown("settings"))
        assertFalse("not Home", shown("home"))
        // The page under it closes with a press of its own.
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitUntil(10_000) { shown("home") && !shown("settings") }
    }

    /** The on-screen Back of a page just opened closes it at the first press, its fade-in still running. */
    @Test
    fun backOnAPageJustOpenedClosesItWhileItFadesIn() {
        openSettings()
        compose.onNodeWithTag("settingsList").performScrollToNode(hasTestTag("rowOrderRow"))
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("rowOrderRow").performClick()
        val deadline = System.currentTimeMillis() + 15_000
        while (!shown("rowOrder")) {
            check(System.currentTimeMillis() < deadline) { "Row order never opened" }
            advance(16)
        }
        assertTrue("the page still fades in", shown("settings"))
        // The page's own button: Settings, still drawn, has one too.
        val back = requireNotNull(compose.onNode(hasContentDescription("Back") and hasAnyAncestor(hasTestTag("rowOrder"))).fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        compose.runOnUiThread { back() }
        repeat(20) { advance(50) }
        assertFalse("closed at the first press", shown("rowOrder"))
        assertTrue("Settings, under it", shown("settings"))
    }

    /** The system's Back key pressed twice quickly likewise; then once a page; on Home, it is the system's: it leaves Ondo. */
    @Test
    fun theBackKeyPressedTwiceQuicklyClosesOnePageAndLeavesOndoFromHome() {
        openSettings()
        compose.onNodeWithTag("settingsList").performScrollToNode(hasTestTag("rowOrderRow"))
        compose.onNodeWithTag("rowOrderRow").performClick()
        compose.waitUntil(10_000) { shown("rowOrder") && !shown("settings") }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        backKey()
        advance(60)
        backKey()
        repeat(20) { advance(50) }
        assertFalse("Row order is closed", shown("rowOrder"))
        assertTrue("Settings, under it, is still there", shown("settings"))
        backKey()
        repeat(20) { advance(50) }
        assertTrue("Home, with one more press", shown("home") && !shown("settings"))
        compose.activityRule.scenario.onActivity { assertFalse("Home leaves Back to the system", it.onBackPressedDispatcher.hasEnabledCallbacks()) }
    }

    private fun backKey() = compose.activityRule.scenario.onActivity {
        it.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
        it.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
    }

    /** Every page goes back through `leavePage`, which ignores a press while the page under the one closed comes back. */
    @Test
    fun everyPageGoesBackThroughTheSameHelper() {
        val source = File("src/main/kotlin/com/markedoe/ondo/ui/OndoApp.kt").readText()
        assertTrue(source.contains("fun NavHostController.leavePage()"))
        assertEquals("a page popped without leavePage()", emptyList<String>(), source.lines().filter { "navController.popBackStack()" in it || "navController.navigateUp()" in it })
    }

    @Test
    fun theFormClosesWhenThePhoneWasRotatedWhileItsPlaylistLoaded() {
        openSettings()
        compose.onNodeWithTag("settingsList").performScrollToNode(hasText("Add a Playlist"))
        compose.onNodeWithText("Add a Playlist").performClick()
        compose.waitUntil(10_000) { shown("addPlaylistScreen") && !shown("settings") }
        compose.onNodeWithText("M3U link").performClick()
        compose.onNodeWithTag("urlField").performTextInput(list)
        // From here the clock moves with waitFor only: the Add button's spinner keeps a frame scheduled.
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("savePlaylist").performScrollTo().performClick()
        waitFor("the add never started") { viewModel.isAdding.value }

        compose.activityRule.scenario.recreate()
        compose.activityRule.scenario.onActivity { it.setContent(content = app) }
        waitFor("the form is not back after the rotation") { shown("addPlaylistScreen") }
        assertTrue("the add goes on", viewModel.isAdding.value)

        gate.complete(Unit)
        waitFor("the playlist never came in") { repository.state.value.playlists.size > 1 && !viewModel.isAdding.value }
        waitFor("the form is still open") { !shown("addPlaylistScreen") }
        assertTrue("Settings, which it was opened from", shown("settings"))
        repeat(20) { advance(50) }
        assertTrue("and only the form closed", shown("settings"))
        assertEquals("added once", listOf(Fixtures.playlist.url, list), repository.state.value.playlists.map { it.url })
        assertFalse("no form left to close", viewModel.playlistAdded.value)
    }
}
