package com.markedoe.ondo.ui

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.StateRestorationTester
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
import java.time.Duration
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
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
 * Phones and tablets: a page the profile left open (a film's page, on screen or kept in a tab's saved pages) is never
 * reached from the next profile, a Kids one above all. Every way back to it is listed here: the page on screen at the
 * switch, each tab of the bar (each brings back its saved pages), and system Back from each tab. A new way back (a
 * new tab, a page that keeps its own stack) is added to this list. Nor after the system ended Ondo in the background and
 * another profile is chosen as it opens again, nor what a tab showed of the profile left while the new one's is worked out.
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

    /** The view model of a start of Ondo, on a device of its own: [active] was open last, [launch] opens without asking. */
    private fun process(active: Profile = me, launch: Profile? = null, held: HeldWork? = null): OndoViewModel {
        val store = AppStore(folder.newFolder())
        store.savePlaylists(listOf(Fixtures.playlist))
        store.saveSettings(AppSettings(activePlaylistId = Fixtures.PLAYLIST_ID, activeProfileId = active.id, launchProfileId = launch?.id))
        store.saveProfiles(listOf(me, kids))
        store.saveContent(Fixtures.PLAYLIST_ID, Fixtures.content.copy(fetchedAt = Fixtures.NOW))
        repository = OndoRepository(store, FakeHttp(emptyMap()), CoroutineScope(SupervisorJob() + Dispatchers.Main), mainProfileName = "Me", metadata = Fixtures.metadata(), now = { Fixtures.NOW })
        return OndoViewModel(repository, Labels(), computation = composeTestComputation.let { held?.over(it) ?: it }, minutes = flowOf(Fixtures.NOW))
    }

    /** What the view model works out waits, as on a slow device, while [on]. */
    private class HeldWork {
        @Volatile var on = false
        private val waiting = ConcurrentLinkedQueue<() -> Unit>()

        fun over(dispatcher: CoroutineDispatcher) = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                if (on) waiting.add { dispatcher.dispatch(context, block) } else dispatcher.dispatch(context, block)
            }
        }

        fun release() {
            on = false
            while (true) (waiting.poll() ?: return)()
        }
    }

    private fun start(held: HeldWork? = null) {
        val viewModel = process(launch = me, held = held)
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

    /**
     * Ondo ended by the system in the background with a film's page open, then opened again: its pages come back to the
     * profile they were left in, never to another one chosen at "Who's watching?". The switches are counted from 0 at
     * each launch: the first one of both launches has the same count.
     */
    @Test
    fun afterARestartAPageComesBackToItsOwnProfileOnly() {
        // Kids was open last; Me is chosen: the first switch of this launch.
        var viewModel = process(active = kids)
        val restarts = StateRestorationTester(compose)
        restarts.setContent {
            OndoTheme { CompositionLocalProvider(LocalCarouselAutoAdvance provides false) { OndoApp(viewModel) } }
        }
        fun choose(profile: Profile) {
            compose.waitUntil(10_000) { shown("whoIsWatching") }
            compose.runOnIdle { repository.switchProfile(profile.id) }
            compose.waitForIdle()
            assertEquals(profile.id, repository.state.value.activeProfile.id)
            assertEquals("the first switch of this launch", 1, repository.state.value.profileSwitches)
        }
        choose(me)
        compose.waitUntil(10_000) { shown("hero") }
        openFilm(Fixtures.northernLights.name)

        // A new process, the same profile opened by the same first switch: the page is back.
        viewModel = process(active = kids)
        restarts.emulateSavedInstanceStateRestore()
        choose(me)
        compose.waitUntil(10_000) { shown("detail") }

        // Another one, Kids chosen: its own Home.
        viewModel = process(active = me)
        restarts.emulateSavedInstanceStateRestore()
        choose(kids)
        compose.waitUntil(10_000) { shown("detail") || shown("hero") }
        assertFalse("the page of the profile left", shown("detail"))
        assertTrue("the Kids profile's Home", shown("hero"))
    }

    /**
     * While the new profile's tabs are worked out (a large catalogue takes a moment), none shows the profile left's,
     * kept from its last visit. Every tab is checked: a new one joins with [TopLevel].
     */
    @Test
    fun noTabShowsTheProfileLeftWhileTheNewOnesIsWorkedOut() {
        val held = HeldWork()
        start(held)
        fun page(tab: TopLevel) = when (tab) {
            TopLevel.HOME -> "home"
            TopLevel.MOVIES, TopLevel.SERIES -> "vod"
            TopLevel.LIVE -> "live"
            TopLevel.MY_LIST -> "myList"
        }
        for (top in TopLevel.entries) {
            tab(top)
            compose.waitUntil(10_000) { shown(page(top)) }
        }
        tab(TopLevel.HOME)

        // From here the clock moves with advance() only: a wheel keeps a frame scheduled.
        compose.mainClock.autoAdvance = false
        held.on = true
        compose.runOnUiThread { repository.switchProfile(kids.id) }
        advance()
        assertEquals(kids.id, repository.state.value.activeProfile.id)
        val left = mutableListOf<String>()
        for (top in TopLevel.entries) {
            compose.onNodeWithTag(top.tag).performClick()
            advance()
            if (shown(page(top))) left += top.name
        }
        assertTrue("these tabs show the profile left: $left", left.isEmpty())

        held.release()
        for (top in TopLevel.entries) {
            compose.onNodeWithTag(top.tag).performClick()
            val deadline = System.currentTimeMillis() + 15_000
            while (!shown(page(top))) {
                check(System.currentTimeMillis() < deadline) { "${top.name} never shows the new profile's" }
                Thread.sleep(20)
                advance()
            }
        }
    }

    /** The main thread's work and the pages' frames, for longer than a page's fade. */
    private fun advance() {
        repeat(10) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
            compose.mainClock.advanceTimeBy(50)
            compose.waitForIdle()
        }
    }
}
