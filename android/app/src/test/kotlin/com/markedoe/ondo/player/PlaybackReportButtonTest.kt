package com.markedoe.ondo.player

import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.core.view.children
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.OndoApplication
import com.markedoe.ondo.core.playback.AlternateSource
import com.markedoe.ondo.core.playback.RecoveryFault
import com.markedoe.ondo.diagnostics.ClaimAnswer
import com.markedoe.ondo.diagnostics.Diag
import com.markedoe.ondo.diagnostics.LiveDiagnostics
import com.markedoe.ondo.diagnostics.RelayAnswer
import com.markedoe.ondo.diagnostics.RelayClaim
import java.time.Duration
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * "Report a playback problem" is there in each state in which playback goes wrong ([states]: the player waits, opens
 * again in a loop, asks about another source, shows its error), for films, episodes and channels, on a TV with the
 * remote and on a phone; it changes nothing of what plays; and an ordinary build has it in none. A new state of the
 * player is added to [states].
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(application = OndoApplication::class)
class PlaybackReportButtonTest(private val name: String) {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val compose = createEmptyComposeRule()

    private enum class Shown { WAITING, LOOPING, QUESTION, ERROR }

    private val app: OndoApplication = ApplicationProvider.getApplicationContext()
    private val server = SilentServer()
    private var scenario: ActivityScenario<PlayerActivity>? = null
    private val batches = ArrayList<String>()

    private val television = name.startsWith("tv")
    private val kind = name.split(' ')[1]
    private val state = Shown.valueOf(name.split(' ')[2])

    private fun request(): PlayRequest {
        val url = "http://127.0.0.1:${server.port}/1.${if (kind == "channel") "ts" else "mp4"}"
        return when (kind) {
            // A channel of the list: the remote's Up and Down change the channel.
            "channel" -> PlayRequest(title = "World Report", urls = listOf(url), isLive = true, channelId = "c1")
            "episode" -> PlayRequest(title = "Copper Valley", subtitle = "S01E02", urls = listOf(url), isLive = false, progressKey = "p|SERIES|77|2")
            else -> PlayRequest(title = "Northern Lights", urls = listOf(url), isLive = false, progressKey = "p|MOVIE|7|")
        }
    }

    private fun open(diagnostics: Boolean) {
        RuntimeEnvironment.setQualifiers(if (television) "en-rUS-w960dp-h540dp-land-television-xhdpi" else "en-rUS-w411dp-h891dp-xxhdpi")
        if (diagnostics) {
            Diag.keepEarly(SystemClock::elapsedRealtime)
            app.liveDiagnosticsForTests = LiveDiagnostics(
                "https://relay.example.com", { _, _ -> RelayClaim(ClaimAnswer.UNREACHABLE) },
                { _, _, _, batch ->
                    batches += batch
                    RelayAnswer.SENT
                },
                clock = SystemClock::elapsedRealtime, dispatcher = Dispatchers.Main,
                openSession = { RelayClaim(ClaimAnswer.ACCEPTED, "ABCD2345", "token-example") },
            )
        } else {
            // As the app makes it without a relay's address.
            app.liveDiagnosticsForTests = LiveDiagnostics("", { _, _ -> RelayClaim(ClaimAnswer.UNREACHABLE) }, { _, _, _, _ -> RelayAnswer.FAILED }, clock = SystemClock::elapsedRealtime)
        }
        scenario = ActivityScenario.launch(PlayerActivity.intent(app, request()))
        settle()
        when (state) {
            Shown.WAITING -> showControls()
            Shown.LOOPING -> {
                activity { if (kind == "channel") repeat(2) { _ -> it.reopenLive() } else requireNotNull(it.recoveryForTests).error(RecoveryFault.CONNECTION) }
                settle()
                showControls()
            }
            Shown.QUESTION -> activity {
                val other = PlaySource("hd", "HD", listOf("http://127.0.0.1:${server.port}/2.mp4"), AlternateSource.Kind.QUALITY)
                it.askAboutAnotherSource(PlaySource("fhd", "Full HD", request().urls), listOf(other))
            }
            Shown.ERROR -> activity {
                if (kind == "channel") repeat(LiveReconnects.LIMIT + 1) { _ -> it.reopenLive() } else requireNotNull(it.recoveryForTests).error(RecoveryFault.HTTP_GONE)
            }
        }
        settle(100)
        val tag = when (state) {
            Shown.WAITING, Shown.LOOPING -> if (television) "tvPlayPause" else "phonePlayPause"
            Shown.QUESTION -> "switchPrompt"
            Shown.ERROR -> "tryAgain"
        }
        assertTrue("$tag shows", shown(tag))
        // On a phone the controls stay in reach under the question.
        if (!television && state == Shown.QUESTION) showControls()
    }

    @After
    fun close() {
        app.liveDiagnosticsForTests?.turnOff()
        scenario?.close()
        server.close()
        Diag.forget()
    }

    private fun activity(act: (PlayerActivity) -> Unit) {
        scenario!!.onActivity { act(it) }
    }

    private fun shown(tag: String): Boolean = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun settle(ms: Long = 50) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        compose.waitForIdle()
    }

    private fun press(keyCode: Int) {
        activity {
            it.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            it.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        }
        settle()
    }

    private fun showControls() {
        if (television) {
            press(KeyEvent.KEYCODE_INFO)
            return
        }
        compose.onNodeWithTag("phonePlayer").performTouchInput { click(androidx.compose.ui.geometry.Offset(width / 2f, height * 0.3f)) }
        compose.mainClock.advanceTimeBy(600)
        compose.waitForIdle()
    }

    private fun player(): Player {
        var found: Player? = null
        activity { activity ->
            found = generateSequence(listOf<View>(activity.window.decorView)) { level ->
                level.flatMap { (it as? ViewGroup)?.children?.toList().orEmpty() }.takeIf { it.isNotEmpty() }
            }.flatten().filterIsInstance<PlayerView>().first().player
        }
        return requireNotNull(found)
    }

    /** The button pressed as the viewer does: on a TV, last of the controls; at most two keys away on the question and the error. */
    private fun report() {
        if (!television) {
            val button = compose.onNodeWithTag("reportPlayback")
            if (state != Shown.ERROR) button.performScrollTo()
            button.performClick()
            settle()
            return
        }
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        if (state == Shown.WAITING || state == Shown.LOOPING) repeat(12) { _ -> press(KeyEvent.KEYCODE_DPAD_RIGHT) }
        // The question's buttons may take two lines.
        if (state == Shown.QUESTION && !compose.onNode(hasTestTag("reportPlayback") and isFocused()).isShown()) press(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithTag("reportPlayback").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.isShown() = runCatching { assertExists() }.isSuccess

    @Test
    fun oneSmallMoveAndAPressReportItAndNothingOfThePlaybackChanges() {
        open(diagnostics = true)
        val playing = player()
        // In a loop, the next opening may come meanwhile: by itself.
        fun now() = listOf(playing.playWhenReady, playing.currentMediaItem, playing.currentPosition, playing.playbackState.takeIf { state != Shown.LOOPING })
        val before = now()
        report()
        assertTrue("it says what it does", shown("reportPlaybackSaid"))
        assertTrue("the same player", playing === player())
        assertEquals("neither paused, moved nor opened again", before, now())
        for ((tag, of) in listOf("switchPrompt" to Shown.QUESTION, "tryAgain" to Shown.ERROR)) assertEquals(tag, state == of, shown(tag))
        settle(2_500)
        compose.onNodeWithTag("reportPlaybackSaid").assertTextContains("ABCD2345", substring = true)
        val sent = batches.joinToString("\n")
        val where = when (state) {
            Shown.WAITING, Shown.LOOPING -> "player"
            Shown.QUESTION -> "question"
            Shown.ERROR -> "error"
        }
        assertTrue(sent, sent.contains("\"type\":\"viewer.report\"") && sent.contains("\"shown\":\"$where\""))
        assertTrue("the press first", sent.indexOf("viewer.report") < sent.indexOf("session.start") && sent.indexOf("session.start") < sent.indexOf("stream.open"))
        assertTrue("what came before it", sent.contains("\"type\":\"player.created\""))
        settle(7_000)
        assertFalse("said for a moment", shown("reportPlaybackSaid"))
    }

    @Test
    fun anOrdinaryBuildHasNoSuchButton() {
        open(diagnostics = false)
        assertFalse(shown("reportPlayback"))
        assertFalse(shown("reportPlaybackSaid"))
        activity { assertFalse("and records nothing", it.diagnosticsAttached) }
    }

    companion object {
        /** Each device, kind and state; an error, a wait and a loop are the moments the button is for. */
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun states(): List<Array<Any>> = listOf("tv", "phone").flatMap { device ->
            listOf("film", "episode", "channel").flatMap { kind ->
                // A channel has no question: another address is tried by itself.
                listOf("WAITING", "LOOPING", "QUESTION", "ERROR").filter { kind != "channel" || it != "QUESTION" }.map { arrayOf<Any>("$device $kind $it") }
            }
        }
    }
}
