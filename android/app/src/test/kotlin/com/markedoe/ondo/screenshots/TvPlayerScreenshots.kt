package com.markedoe.ondo.screenshots

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.media3.common.MimeTypes
import com.github.takahirom.roborazzi.captureRoboImage
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.data.VideoScale
import com.markedoe.ondo.player.FakeTracksPlayer
import com.markedoe.ondo.player.LocalPlaybackReport
import com.markedoe.ondo.player.PlayerControls
import com.markedoe.ondo.player.PlayerInfo
import com.markedoe.ondo.player.SleepTimer
import com.markedoe.ondo.player.TvPlayerOverlay
import com.markedoe.ondo.ui.tv.OndoTvTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Reference screenshots of a film's controls on a TV over a plain picture: the remote on Play/Pause, on the longest name
 * of the row's middle and on its last button (a build with diagnostics has one more there, its name long).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rUS-w960dp-h540dp-land-television-xhdpi")
class TvPlayerScreenshots {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun capture(locale: String, name: String, on: String, report: Boolean) {
        var inputModes: InputModeManager? = null
        lateinit var controls: PlayerControls
        val film = FakeTracksPlayer(listOf(FakeTracksPlayer.audio("en", MimeTypes.AUDIO_E_AC3, channels = 6), FakeTracksPlayer.text("en")), initiallySelected = setOf(0, 1))
        film.pause()
        compose.setContent {
            inputModes = LocalInputModeManager.current
            val scope = rememberCoroutineScope()
            controls = remember { PlayerControls(scope, wallClock = { NOW }) }
            val sleep = remember { SleepTimer(scope, now = { NOW }) {} }
            CompositionLocalProvider(LocalPlaybackReport provides if (report) ({}) else null) {
                OndoTvTheme {
                    Box(Modifier.fillMaxSize().background(Color(0xFF3A4656))) {
                        TvPlayerOverlay(
                            film, controls, PlayerInfo("Northern Lights", "2025", live = false), statisticsShown = false, onToggleStatistics = {}, onReportProblem = {},
                            scale = VideoScale.FIT, onScale = {}, sleep = sleep,
                        )
                    }
                }
            }
        }
        compose.runOnIdle {
            inputModes?.requestInputMode(InputMode.Keyboard)
            controls.show()
        }
        compose.waitForIdle()
        repeat(PRESSES.getValue(on)) {
            compose.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
            compose.waitForIdle()
        }
        compose.onNodeWithTag(on).assertIsFocused()
        compose.onRoot().captureRoboImage("$BASELINES/tv/$locale/$name.png", BaselineOptions)
    }

    @Test
    fun onPlay() = capture("en-US", "player-play", "tvPlayPause", report = false)

    @Test
    fun onSkipForward() = capture("en-US", "player-skip-forward", "tvSkipForward", report = false)

    @Test
    fun onMore() = capture("en-US", "player-more", "tvMore", report = false)

    @Test
    fun onTheReport() = capture("en-US", "player-report", "reportPlayback", report = true)

    @Test
    @Config(qualifiers = "fr-rFR-w960dp-h540dp-land-television-xhdpi")
    fun onTheReportInFrench() = capture("fr-FR", "player-report", "reportPlayback", report = true)

    @Test
    @Config(qualifiers = "ar-w960dp-h540dp-land-television-xhdpi")
    fun onTheReportInArabic() = capture("ar", "player-report", "reportPlayback", report = true)

    private companion object {
        const val NOW = 1_760_000_000_000L

        /** Presses of Right from Play/Pause. */
        val PRESSES = mapOf("tvPlayPause" to 0, "tvSkipForward" to 1, "tvMore" to 5, "reportPlayback" to 6)
    }
}
