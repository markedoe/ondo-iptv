package com.markedoe.ondo.screenshots

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.player.PhoneSubtitleSyncLine
import com.markedoe.ondo.player.PlayerControls
import com.markedoe.ondo.player.PlayerPanel
import com.markedoe.ondo.player.SubtitleSync
import com.markedoe.ondo.player.TvSubtitleSyncLine
import com.markedoe.ondo.ui.theme.OndoTheme
import com.markedoe.ondo.ui.tv.OndoTvTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Reference screenshots of Subtitle sync over a plain picture with a subtitle, on a TV and on a phone: English, French
 * and Arabic (right to left), and the phone upright and with the text at 200 %.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rUS-w800dp-h360dp-land-xhdpi")
class SubtitleSyncScreenshots {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun capture(folder: String, television: Boolean, offsetMs: Int = 500, fontScale: Float = 1f, suffix: String = "") {
        var inputModes: InputModeManager? = null
        val sync = SubtitleSync(offsetMs, onMove = { _, _ -> }, onReset = {})
        compose.setContent {
            inputModes = LocalInputModeManager.current
            val scope = rememberCoroutineScope()
            val controls = remember { PlayerControls(scope).apply { open(PlayerPanel.SUBTITLE_SYNC) } }
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                OndoTheme {
                    Box(Modifier.fillMaxSize().background(Color(0xFF3A4656))) {
                        Text("Where were you last night?", color = Color.White, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 32.dp))
                        if (television) OndoTvTheme { TvSubtitleSyncLine(sync, controls, Modifier.align(Alignment.TopCenter)) }
                        else PhoneSubtitleSyncLine(sync, controls, Modifier.align(Alignment.TopCenter))
                    }
                }
            }
        }
        // A TV is moved through with the remote: the focus shows.
        if (television) compose.runOnIdle { inputModes?.requestInputMode(InputMode.Keyboard) }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("$BASELINES/$folder/subtitle-sync$suffix.png", BaselineOptions)
    }

    @Test
    fun onAPhone() = capture("phone/en-US", television = false)

    @Test
    fun onAPhoneInSync() = capture("phone/en-US", television = false, offsetMs = 0, suffix = "-in-sync")

    @Test
    fun onAPhoneAtLargeText() = capture("phone/en-US", television = false, fontScale = 2f, suffix = "-large-text")

    @Test
    @Config(qualifiers = "fr-rFR-w411dp-h891dp-port-xhdpi")
    fun onAPhoneUprightInFrench() = capture("phone/fr-FR", television = false, offsetMs = -1_500)

    @Test
    @Config(qualifiers = "ar-w800dp-h360dp-land-xhdpi")
    fun onAPhoneInArabic() = capture("phone/ar", television = false)

    @Test
    @Config(qualifiers = "en-rUS-w960dp-h540dp-land-television-xhdpi")
    fun onATv() = capture("tv/en-US", television = true)

    @Test
    @Config(qualifiers = "fr-rFR-w960dp-h540dp-land-television-xhdpi")
    fun onATvInFrench() = capture("tv/fr-FR", television = true, offsetMs = -1_500)

    @Test
    @Config(qualifiers = "ar-w960dp-h540dp-land-television-xhdpi")
    fun onATvInArabic() = capture("tv/ar", television = true)
}
