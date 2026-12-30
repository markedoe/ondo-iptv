package com.markedoe.ondo.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import com.markedoe.ondo.Fixtures
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.core.model.Profile
import com.markedoe.ondo.data.AppSettings
import com.markedoe.ondo.data.AppStore
import com.markedoe.ondo.data.FakeHttp
import com.markedoe.ondo.data.OndoRepository
import com.markedoe.ondo.ui.components.LocalCarouselAutoAdvance
import com.markedoe.ondo.ui.theme.OndoTheme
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
import org.robolectric.annotation.Config

/**
 * Phones and tablets: a page the profile left open (a film's page, on screen or kept in a tab's saved pages) is never
 * reached from the next profile, a Kids one above all. Every way back to it is listed here: the page on screen at the
 * switch, each tab of the bar (each brings back its saved pages), and system Back from each tab. A new way back (a
 * new tab, a page that keeps its own stack) is added to this list.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
class ProfileSwitchPagesTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val folder = TemporaryFolder()

    private val me = Profile.main("Me")
    private val kids = Profile(id = "22222222-2222-2222-2222-222222222222", name = "Kids", colorIndex = 4, symbol = "🦊", isKids = true)
    private lateinit var repository: OndoRepository

    private fun start() {
        val store = AppStore(folder.root)
        store.savePlaylists(listOf(Fixtures.playlist))
        store.saveSettings(AppSettings(activePlaylistId = Fixtures.PLAYLIST_ID, launchProfileId = me.id))
        store.saveProfiles(listOf(me, kids))
        store.saveContent(Fixtures.PLAYLIST_ID, Fixtures.content.copy(fetchedAt = System.currentTimeMillis()))
        repository = OndoRepository(store, FakeHttp(emptyMap()), CoroutineScope(SupervisorJob() + Dispatchers.Main), mainProfileName = "Me", metadata = Fixtures.metadata())
        val viewModel = OndoViewModel(repository, Labels(), computation = composeTestComputation, minutes = flowOf(Fixtures.NOW))
        compose.setContent {
            OndoTheme { CompositionLocalProvider(LocalCarouselAutoAdvance provides false) { OndoApp(viewModel) } }
        }
        compose.waitUntil(10_000) { shown("hero") }
    }

    private fun shown(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    /** The film's page, opened from Home. */
    private fun openFilm(title: String) {
        val home = compose.onNodeWithTag("home")
        home.performScrollToNode(hasContentDescription(title))
        fun index() = compose.onAllNodesWithContentDescription(title).fetchSemanticsNodes().indexOfFirst { it.boundsInRoot.height > 0f }
        var row = 0
        while (index() < 0) home.performScrollToIndex(++row)
        compose.onAllNodesWithContentDescription(title)[index()].performClick()
        compose.waitUntil(10_000) { shown("detail") }
        compose.waitForIdle()
    }

    private fun tab(tab: TopLevel) {
        compose.onNodeWithTag(tab.tag).performClick()
        compose.waitForIdle()
    }

    private fun back() {
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    @Test
    fun noPageOfTheProfileLeftIsReachedFromAKidsProfile() {
        start()
        // Me: a film's page open on Home, Home's pages kept by another tab's visit, then shown again.
        openFilm(Fixtures.northernLights.name)
        tab(TopLevel.MOVIES)
        tab(TopLevel.HOME)
        assertTrue("the film's page is back on Home", shown("detail"))

        compose.runOnIdle { repository.switchProfile(kids.id) }
        compose.waitForIdle()
        assertEquals(kids.id, repository.state.value.activeProfile.id)

        val ways = mutableListOf<Pair<String, Boolean>>()
        ways += "the page on screen at the switch" to shown("detail")
        for (top in TopLevel.entries) {
            tab(top)
            ways += "the ${top.name} tab" to shown("detail")
            // Back from a tab goes to Home (Back on Home itself closes the app).
            if (top != TopLevel.HOME) {
                back()
                ways += "Back from the ${top.name} tab" to shown("detail")
            }
        }
        val reached = ways.filter { it.second }.map { it.first }
        assertTrue("the previous profile's page is reached by: $reached", reached.isEmpty())
        // The Kids profile's own Home.
        tab(TopLevel.HOME)
        assertTrue(shown("hero"))
    }
}
