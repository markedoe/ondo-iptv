package com.markedoe.ondo.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.markedoe.ondo.Fixtures
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.core.library.CarouselRotation
import com.markedoe.ondo.ui.components.CarouselPageSeen
import com.markedoe.ondo.ui.components.HeroPage
import com.markedoe.ondo.ui.model.ShowcaseItem
import com.markedoe.ondo.ui.screens.HomeActions
import com.markedoe.ondo.ui.screens.HomeScreen
import com.markedoe.ondo.ui.screens.HomeUiState
import com.markedoe.ondo.ui.theme.OndoTheme
import com.markedoe.ondo.ui.tv.OndoTvTheme
import com.markedoe.ondo.ui.tv.TvHomeScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A page of the carousel is seen after two seconds on screen, on every surface that shows it, Ondo in front. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
class CarouselPageSeenTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val compose = createComposeRule()

    private val pages = listOf(Fixtures.northernLights, Fixtures.glassCity).map { HeroPage(ShowcaseItem.MovieItem(it), meta = "Movie", inMyList = false, resumable = false) }
    private val home = HomeUiState(playlistName = "Home", hero = pages, hasVod = true)

    private class Owner : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }

    private fun seenOn(surface: @Composable (HomeActions) -> Unit) {
        val seen = mutableListOf<String>()
        val shown = mutableListOf<String>()
        val owner = Owner().apply { registry.currentState = Lifecycle.State.RESUMED }
        compose.mainClock.autoAdvance = false
        compose.setContent { CompositionLocalProvider(LocalLifecycleOwner provides owner) { surface(HomeActions(onCarouselSeen = { seen += it.item.title }, onCarouselShown = { shown += it.item.title })) } }
        compose.mainClock.advanceTimeBy(CarouselRotation.SEEN_MS / 2)
        assertEquals("not yet", emptyList<String>(), seen)
        assertEquals("on screen at once", listOf("Northern Lights"), shown)
        compose.mainClock.advanceTimeBy(CarouselRotation.SEEN_MS)
        assertEquals(listOf("Northern Lights"), seen)
        compose.mainClock.advanceTimeBy(CarouselRotation.SEEN_MS * 2)
        assertEquals("once while it stays", listOf("Northern Lights"), seen)
        // Ondo left for another app, and back for a moment.
        seen.clear()
        compose.runOnUiThread { owner.registry.currentState = Lifecycle.State.STARTED }
        compose.mainClock.advanceTimeBy(CarouselRotation.SEEN_MS * 3)
        assertEquals("not seen behind another app", emptyList<String>(), seen)
    }

    @Test
    fun onATelevision() = seenOn { actions -> OndoTvTheme { TvHomeScreen(home, actions, autoAdvance = false) } }

    @Test
    fun onAPhone() = seenOn { actions -> OndoTheme { HomeScreen(home, actions, autoAdvance = false) } }

    /** The rows with the focus on a TV: no page of the carousel shows, none is seen. */
    @Test
    fun noPageShownIsNoneSeen() {
        var page by mutableStateOf<HeroPage?>(null)
        fun show(next: HeroPage) {
            compose.runOnUiThread {
                page = next
                Snapshot.sendApplyNotifications()
            }
            compose.mainClock.advanceTimeByFrame()
        }
        val seen = mutableListOf<HeroPage>()
        compose.mainClock.autoAdvance = false
        compose.setContent { CarouselPageSeen(page) { seen += it } }
        compose.mainClock.advanceTimeBy(CarouselRotation.SEEN_MS * 2)
        assertTrue(seen.isEmpty())
        show(pages[0])
        compose.mainClock.advanceTimeBy(CarouselRotation.SEEN_MS / 2)
        show(pages[1])
        compose.mainClock.advanceTimeBy(CarouselRotation.SEEN_MS * 3 / 4)
        assertTrue("a page passed over is not seen", seen.isEmpty())
        compose.mainClock.advanceTimeBy(CarouselRotation.SEEN_MS)
        assertEquals(listOf(pages[1]), seen)
    }
}
