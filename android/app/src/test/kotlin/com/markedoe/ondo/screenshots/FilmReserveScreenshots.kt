package com.markedoe.ondo.screenshots

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.player.CardStorage
import com.markedoe.ondo.ui.screens.SettingsActions
import com.markedoe.ondo.ui.screens.SettingsUiState
import com.markedoe.ondo.ui.theme.OndoTheme
import com.markedoe.ondo.ui.tv.TelevisionFrame
import com.markedoe.ondo.ui.tv.TvSettingsScreen
import com.markedoe.ondo.ui.tv.TvSettingsSection
import java.time.Duration
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Reference screenshots of Settings, Player on a TV with the films' reserve on external storage, and of its warning: French
 * and Arabic (right to left), whose texts are among the longest.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "fr-rFR-w960dp-h540dp-land-television-xhdpi")
class FilmReserveScreenshots {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val storage = CardStorage(CardStorage.State.READY, "0000-0001", "Example SD 64", 58_300_000_000)
    private val off = SettingsUiState(cardStorage = storage)
    private val on = off.copy(reserveStorage = storage.id)
    private val gone = on.copy(cardStorage = CardStorage(CardStorage.State.GONE))

    private fun settle() {
        repeat(30) {
            Thread.sleep(10)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            compose.mainClock.advanceTimeBy(20)
            compose.waitForIdle()
        }
    }

    private fun press(key: Key) {
        compose.onAllNodes(isFocused()).onLast().performKeyInput { pressKey(key) }
        settle()
    }

    /** The whole screen, its dialog included. */
    @kotlin.OptIn(ExperimentalRoborazziApi::class)
    private fun take(path: String) = captureScreenRoboImage("$BASELINES/$path.png", BaselineOptions)

    private fun tv(path: String, state: SettingsUiState, warning: Boolean = false) {
        var inputModes: InputModeManager? = null
        compose.setContent {
            inputModes = LocalInputModeManager.current
            OndoTheme { TelevisionFrame { TvSettingsScreen(state, SettingsActions()) } }
        }
        compose.waitForIdle()
        compose.runOnIdle { inputModes?.requestInputMode(InputMode.Keyboard) }
        compose.mainClock.autoAdvance = false
        settle()
        compose.onNodeWithTag(TvSettingsSection.PLAYER.tag).requestFocus()
        settle()
        // To the right is the left in Arabic.
        press(if (path.startsWith("tv/ar")) Key.DirectionLeft else Key.DirectionRight)
        press(Key.DirectionDown)
        press(Key.DirectionDown)
        if (warning) press(Key.DirectionCenter)
        compose.onNodeWithTag(if (warning) "confirmCancel" else "reserveOnCardSwitch").assertIsFocused()
        take(path)
    }

    @Test
    fun off() = tv("tv/fr-FR/film-reserve-off", off)

    @Test
    fun gone() = tv("tv/fr-FR/film-reserve-gone", gone)

    @Test
    fun warning() = tv("tv/fr-FR/film-reserve-warning", off, warning = true)

    @Test
    @Config(qualifiers = "ar-w960dp-h540dp-land-television-xhdpi")
    fun arabic() = tv("tv/ar/film-reserve-warning", off, warning = true)
}
