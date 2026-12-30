package com.markedoe.ondo.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.markedoe.ondo.Fixtures
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.data.AppStore
import com.markedoe.ondo.data.FakeHttp
import com.markedoe.ondo.data.LaunchMarks
import com.markedoe.ondo.data.OndoRepository
import com.markedoe.ondo.ui.components.LocalCarouselAutoAdvance
import com.markedoe.ondo.ui.theme.OndoTheme
import java.util.Collections
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The first playlist added from Welcome: once it is in, Welcome gives way to Home, and leaving the form that way does
 * not stop the add. It ends with its catalogue saved, and its "add: catalogue saved" mark (read by the TV release
 * check) is written.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
class WelcomeAddTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()
    @get:Rule val compose = createComposeRule()
    @get:Rule val folder = TemporaryFolder()

    private val list = "http://provider.example.com/list.m3u"
    private val catalogue = """
        #EXTM3U
        #EXTINF:-1 group-title="News",Test News
        http://provider.example.com/news.m3u8
        #EXTINF:6000 group-title="Movies | Drama",Long Road (2025)
        http://provider.example.com/road.mp4
    """.trimIndent()

    private val marks: MutableList<String> = Collections.synchronizedList(mutableListOf())

    @After
    fun forgetMarks() {
        LaunchMarks.sink = null
    }

    @Test
    fun theFirstPlaylistAddedFromWelcomeEndsWithItsCatalogueSaved() {
        LaunchMarks.sink = { marks += it }
        val repository = OndoRepository(AppStore(folder.root), FakeHttp(mapOf(list to catalogue)), CoroutineScope(SupervisorJob() + Dispatchers.Main), metadata = Fixtures.metadata())
        val viewModel = OndoViewModel(repository, Labels(), computation = composeTestComputation, minutes = flowOf(Fixtures.NOW))
        compose.setContent {
            OndoTheme { CompositionLocalProvider(LocalCarouselAutoAdvance provides false) { OndoApp(viewModel) } }
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("addPlaylist").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("addPlaylist").performClick()
        compose.onNodeWithText("M3U link").performClick()
        compose.onNodeWithTag("urlField").performTextInput(list)
        compose.onNodeWithTag("savePlaylist").performClick()

        compose.waitUntil(10_000) { marks.any { it.startsWith("add: catalogue saved") } }
        // Home in place of Welcome.
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("home").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(1, repository.state.value.playlists.size)
        assertTrue("the add has ended", !viewModel.isAdding.value)
        assertTrue(AppStore(folder.root).loadContent(repository.state.value.playlists.single().id) != null)
    }
}
