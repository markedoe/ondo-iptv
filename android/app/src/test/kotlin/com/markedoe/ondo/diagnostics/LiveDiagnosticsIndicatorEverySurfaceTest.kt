package com.markedoe.ondo.diagnostics

import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.MainActivity
import com.markedoe.ondo.OndoApplication
import com.markedoe.ondo.player.PlayRequest
import com.markedoe.ondo.player.PlayerActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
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

        live.turnOff()
        settle()
        assertEquals("$surface: none once it is off", 0, indicators())
    }

    companion object {
        private const val PHONE = "en-rUS-w411dp-h891dp-xxhdpi"
        private const val TV = "en-rUS-w960dp-h540dp-land-television-xhdpi"

        private val request = PlayRequest(title = "Film", urls = listOf("http://127.0.0.1:9/film.mp4"), isLive = false)

        private fun main(context: Context) = Intent(context, MainActivity::class.java)

        private fun player(context: Context) = PlayerActivity.intent(context, request)

        /** Every activity the viewer sees, on each kind of device. */
        val surfaces: Map<String, Pair<String, (Context) -> Intent>> = mapOf(
            "pages-phone" to (PHONE to ::main),
            "pages-tv" to (TV to ::main),
            "player-phone" to (PHONE to ::player),
            "player-tv" to (TV to ::player),
        )

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun names(): List<Array<Any>> = surfaces.keys.map { arrayOf<Any>(it) }
    }
}
