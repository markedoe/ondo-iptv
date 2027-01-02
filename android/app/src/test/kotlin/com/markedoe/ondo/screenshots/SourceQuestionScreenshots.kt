package com.markedoe.ondo.screenshots

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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
import com.markedoe.ondo.core.playback.AlternateSource
import com.markedoe.ondo.player.PlaySource
import com.markedoe.ondo.player.RecoveryNotice
import com.markedoe.ondo.player.RecoveryPill
import com.markedoe.ondo.player.ResumeOfferCard
import com.markedoe.ondo.player.SlowSourceCard
import com.markedoe.ondo.player.SourceSwitch
import com.markedoe.ondo.player.SwitchNoticeCard
import com.markedoe.ondo.player.SwitchPromptCard
import com.markedoe.ondo.ui.theme.OndoTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Reference screenshots of what the player says about a source: the question about another one (not responding, too
 * slow), the question about a slow one with no other to offer, the "Slow source" line the "Switched" notice and the
 * place of another version offered. On a TV
 * and on a phone, in English, French and Arabic (right to left), and on the phone with the text at 200 % too. Each is
 * where the player puts it, over a plain picture.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rUS-w800dp-h360dp-land-xhdpi")
class SourceQuestionScreenshots {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private enum class Scene(val file: String) {
        NOT_RESPONDING("question-not-responding"),
        SLOW_WITH_ANOTHER("question-slow-switch"),
        SLOW_ALONE("question-slow"),
        SLOW_LINE("slow-source-line"),
        SWITCHED("switched-notice"),
        RESUME("resume-offer"),
    }

    private val hd = PlaySource("hd", "HD · 1080p", listOf("http://example.com/hd.mkv"), AlternateSource.Kind.QUALITY)

    private fun capture(folder: String, television: Boolean, fontScale: Float = 1f, suffix: String = "") {
        var inputModes: InputModeManager? = null
        var scene by mutableStateOf(Scene.entries.first())
        compose.setContent {
            inputModes = LocalInputModeManager.current
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale)) {
                OndoTheme {
                    Box(Modifier.fillMaxSize().background(Color(0xFF3A4656)).padding(if (television) 24.dp else 0.dp)) {
                        key(scene) {
                            val question = Modifier.align(Alignment.BottomCenter).padding(24.dp)
                            when (scene) {
                                Scene.NOT_RESPONDING -> SwitchPromptCard(hd, television, onSwitch = {}, onKeepTrying = {}, modifier = question)
                                Scene.SLOW_WITH_ANOTHER -> SwitchPromptCard(hd, television, onSwitch = {}, onKeepTrying = {}, modifier = question, slow = true)
                                Scene.SLOW_ALONE -> SlowSourceCard(television, onTryAgain = {}, onKeepTrying = {}, modifier = question)
                                Scene.SLOW_LINE -> RecoveryPill(RecoveryNotice.SlowSource, Modifier.align(Alignment.TopCenter).padding(16.dp))
                                Scene.RESUME -> ResumeOfferCard(4_310_000, television, onResume = {}, onNotNow = {}, modifier = question)
                                Scene.SWITCHED -> SwitchNoticeCard(
                                    SourceSwitch(0, "4K · 2160p", hd.label, SourceSwitch.Reason.NOT_RESPONDING),
                                    television = television,
                                    focused = false,
                                    onBack = {},
                                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 64.dp, start = 16.dp, end = 16.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
        // A TV is moved through with the remote: the focus shows.
        if (television) compose.runOnIdle { inputModes?.requestInputMode(InputMode.Keyboard) }
        for (shown in Scene.entries) {
            compose.runOnIdle { scene = shown }
            compose.waitForIdle()
            compose.onRoot().captureRoboImage("$BASELINES/$folder/source-${shown.file}$suffix.png", BaselineOptions)
        }
    }

    @Test
    fun onAPhone() = capture("phone/en-US", television = false)

    @Test
    @Config(qualifiers = "fr-rFR-w800dp-h360dp-land-xhdpi")
    fun onAPhoneInFrench() = capture("phone/fr-FR", television = false)

    @Test
    @Config(qualifiers = "ar-w800dp-h360dp-land-xhdpi")
    fun onAPhoneInArabic() = capture("phone/ar", television = false)

    @Test
    fun onAPhoneAtLargeText() = capture("phone/en-US", television = false, fontScale = 2f, suffix = "-large-text")

    @Test
    @Config(qualifiers = "fr-rFR-w800dp-h360dp-land-xhdpi")
    fun onAPhoneInFrenchAtLargeText() = capture("phone/fr-FR", television = false, fontScale = 2f, suffix = "-large-text")

    @Test
    @Config(qualifiers = "ar-w800dp-h360dp-land-xhdpi")
    fun onAPhoneInArabicAtLargeText() = capture("phone/ar", television = false, fontScale = 2f, suffix = "-large-text")

    @Test
    @Config(qualifiers = "en-rUS-w960dp-h540dp-land-television-xhdpi")
    fun onATv() = capture("tv/en-US", television = true)

    @Test
    @Config(qualifiers = "fr-rFR-w960dp-h540dp-land-television-xhdpi")
    fun onATvInFrench() = capture("tv/fr-FR", television = true)

    @Test
    @Config(qualifiers = "ar-w960dp-h540dp-land-television-xhdpi")
    fun onATvInArabic() = capture("tv/ar", television = true)
}
