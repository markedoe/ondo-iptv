package com.markedoe.ondo.diagnostics

import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.MainActivity
import com.markedoe.ondo.OndoApplication
import com.markedoe.ondo.player.ChannelBanner
import com.markedoe.ondo.player.PlayRequest
import com.markedoe.ondo.player.PlayerActivity
import com.markedoe.ondo.player.PlayerPanel
import java.time.Duration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * While Live diagnostics runs, "Diagnostics on" shows on every surface the viewer can see: the app's pages (one overlay
 * over all of them, MainActivity's) and the player, on a phone and on a TV; and nowhere once it is off. A new activity
 * the viewer sees is added to [surfaces].
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(application = OndoApplication::class)
class LiveDiagnosticsIndicatorEverySurfaceTest(private val surface: String) {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val compose = createEmptyComposeRule()

    private val app: OndoApplication = ApplicationProvider.getApplicationContext()
    private var scenario: ActivityScenario<*>? = null

    @After
    fun close() {
        app.liveDiagnosticsForTests?.turnOff()
        scenario?.close()
    }

    private fun indicators() = compose.onAllNodesWithTag("liveDiagIndicator", useUnmergedTree = true).fetchSemanticsNodes().size

    private fun settle() {
        repeat(10) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.waitForIdle()
        }
    }

    @Test
    fun showsWhileASessionRunsAndOnlyThen() {
        val (qualifiers, open) = surfaces.getValue(surface)
        RuntimeEnvironment.setQualifiers(qualifiers)
        // A relay that answers here: nothing goes to the network.
        val live = LiveDiagnostics("https://relay.example.com", { _, _ -> RelayClaim(ClaimAnswer.ACCEPTED, "ABCD2345", "token-example") }, { _, _, _, _ -> RelayAnswer.SENT }, clock = { 0L }, dispatcher = Dispatchers.Unconfined)
        app.liveDiagnosticsForTests = live
        assertEquals(ClaimAnswer.ACCEPTED, runBlocking { live.turnOn("123456") })

        scenario = ActivityScenario.launch<android.app.Activity>(open(app))
        compose.waitUntil(timeoutMillis = 15_000) { indicators() > 0 }
        assertEquals("$surface: one indicator", 1, indicators())

        if (surface.startsWith("player")) coversNothing()

        live.turnOff()
        settle()
        assertEquals("$surface: none once it is off", 0, indicators())
    }

    /**
     * The player's texts and buttons stay clear of it, and on a TV it stays within the 5 % a TV may crop: with the controls and
     * what recovery says, and on a TV with the statistics, each side panel and the subtitles' line (a phone's panels open over all).
     */
    private fun coversNothing() {
        val television = surface.contains("-tv")
        player { it.controls.show() }
        waitFor(if (television) "tvPlayerControls" else "phonePlayerControls")
        // The film's address answers nothing: recovery says so at the top.
        waitFor("recoveryPill")
        clear("the controls", listOf("recoveryPill"))
        player { it.controls.hide() }
        settle()
        clear("the film alone", listOf("recoveryPill"), least = 1)
        player { it.showBanner(ChannelBanner("104  " + "Harbor and Islands World Report ".repeat(6), "The Long Way Around ".repeat(12))) }
        waitFor("channelBanner")
        clear("a channel's banner")
        compose.waitUntil(timeoutMillis = 15_000) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
            compose.onAllNodesWithTag("channelBanner", useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
        }
        // The top corner, on the end side.
        val sign = compose.onNodeWithTag("liveDiagIndicator", useUnmergedTree = true).fetchSemanticsNode()
        val screen = sign.layoutInfo.coordinates.findRootCoordinates().size
        val fromTheEdge = if (surface.contains("rtl")) sign.boundsInWindow.left else screen.width - sign.boundsInWindow.right
        val density = app.resources.displayMetrics.density
        assertTrue("$surface: in the corner, ${sign.boundsInWindow}", fromTheEdge <= 60 * density && sign.boundsInWindow.top <= 90 * density)
        player { it.controls.show() }
        waitFor(if (television) "tvPlayerControls" else "phonePlayerControls")
        if (!television) return
        player { it.toggleStatistics() }
        waitFor("streamStatistics")
        clear("the statistics")
        player { it.controls.hide() }
        settle()
        clear("the statistics over the film alone", listOf("recoveryPill"))
        for (panel in PlayerPanel.entries) {
            player { it.controls.show(panel) }
            settle()
            clear(panel.name)
        }
    }

    private fun player(act: (PlayerActivity) -> Unit) = scenario!!.onActivity { act(it as PlayerActivity) }.let { }

    private fun waitFor(tag: String) = compose.waitUntil(timeoutMillis = 15_000) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
        compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }

    private fun clear(open: String, among: List<String> = emptyList(), least: Int = 3) {
        val sign = compose.onNodeWithTag("liveDiagIndicator", useUnmergedTree = true).fetchSemanticsNode()
        val bounds = sign.boundsInWindow
        val screen = sign.layoutInfo.coordinates.findRootCoordinates().size
        if (surface.contains("-tv")) {
            val density = app.resources.displayMetrics.density
            assertTrue(
                "$surface, $open: within the safe area, $bounds",
                bounds.left >= 48 * density && bounds.right <= screen.width - 48 * density && bounds.top >= 27 * density && bounds.bottom <= screen.height - 27 * density,
            )
        }
        val drawn = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text) or hasClickAction(), useUnmergedTree = true)
            .fetchSemanticsNodes().filter { node -> generateSequence(node) { it.parent }.none { it.config.getOrNull(SemanticsProperties.TestTag) == "liveDiagIndicator" } }
            // What takes the whole screen (the touches of the picture, the sheet's veil) draws nothing under it.
            .filter { it.size.width < screen.width || it.size.height < screen.height / 2 }
        assertTrue("$surface, $open: something is drawn", drawn.size >= least)
        for (tag in among) assertTrue("$surface, $open: $tag is there", drawn.any { it.config.getOrNull(SemanticsProperties.TestTag) == tag })
        val over = drawn.filter { it.boundsInWindow.overlaps(bounds) }.map { "${it.config.getOrNull(SemanticsProperties.Text)} ${it.config.getOrNull(SemanticsProperties.TestTag)} ${it.boundsInWindow}" }
        assertEquals("$surface, $open: $bounds over", emptyList<String>(), over)
    }

    companion object {
        private const val PHONE = "en-rUS-w411dp-h891dp-xxhdpi"
        private const val PHONE_LANDSCAPE = "en-rUS-w891dp-h411dp-land-xxhdpi"
        private const val TV = "en-rUS-w960dp-h540dp-land-television-xhdpi"

        private val request = PlayRequest(title = "A Long Night on the Northern Harbor and the Road Back to the Quiet Islands", subtitle = "Season 2, Episode 4 · The Long Way Around", urls = listOf("http://127.0.0.1:9/film.mp4"), isLive = false)

        private fun main(context: Context) = Intent(context, MainActivity::class.java)

        private fun player(context: Context) = PlayerActivity.intent(context, request)

        /** Every activity the viewer sees, on each kind of device. */
        val surfaces: Map<String, Pair<String, (Context) -> Intent>> = mapOf(
            "pages-phone" to (PHONE to ::main),
            "pages-tv" to (TV to ::main),
            "player-phone" to (PHONE to ::player),
            "player-phone-landscape" to (PHONE_LANDSCAPE to ::player),
            "player-phone-rtl" to (PHONE.replace("en-rUS", "ar-rEG-ldrtl") to ::player),
            "player-phone-landscape-rtl" to (PHONE_LANDSCAPE.replace("en-rUS", "ar-rEG-ldrtl") to ::player),
            "player-tv" to (TV to ::player),
            "player-tv-rtl" to (TV.replace("en-rUS", "ar-rEG-ldrtl") to ::player),
        )

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun names(): List<Array<Any>> = surfaces.keys.map { arrayOf<Any>(it) }
    }
}
