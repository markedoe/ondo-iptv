package com.markedoe.ondo.diagnostics

import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.R
import com.markedoe.ondo.ui.components.LiveDiagnosticsSettings
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The switch asks for a code; a refused code says why and leaves it off; an accepted one starts the session. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
class LiveDiagnosticsSettingsTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val compose = createComposeRule()

    private fun live(answer: ClaimAnswer) = LiveDiagnostics(
        "https://relay.example.com",
        { _, _ -> if (answer == ClaimAnswer.ACCEPTED) RelayClaim(answer, "ABCD2345", "token-example") else RelayClaim(answer) },
        { _, _, _, _ -> RelayAnswer.SENT },
        clock = { 0L },
        dispatcher = Dispatchers.Unconfined,
    )

    private fun text(id: Int) = ApplicationProvider.getApplicationContext<android.content.Context>().getString(id)

    private fun typeACode(live: LiveDiagnostics) {
        compose.setContent { LiveDiagnosticsSettings(live) }
        compose.onNodeWithTag("liveDiagSwitch").assertIsOff().performClick()
        // Asked at once: the code field and its help.
        compose.onNodeWithTag("liveDiagCodeField").performTextInput("123456")
        compose.onNodeWithTag("liveDiagStart").performClick()
        compose.waitForIdle()
    }

    @Test
    fun aRefusedCodeLeavesItOff() {
        val live = live(ClaimAnswer.REFUSED)
        typeACode(live)
        compose.onNodeWithTag("liveDiagStatus").assertTextContains(text(R.string.live_diagnostics_refused))
        assertNull(live.session.value)
        compose.onNodeWithTag("liveDiagCodeField").assertExists()
    }

    @Test
    fun tooManyTriesSaysSo() {
        typeACode(live(ClaimAnswer.TOO_MANY))
        compose.onNodeWithTag("liveDiagStatus").assertTextContains(text(R.string.live_diagnostics_too_many))
    }

    @Test
    fun onceTheSessionEndedItNoLongerSaysOn() {
        val live = live(ClaimAnswer.ACCEPTED)
        typeACode(live)
        compose.onNodeWithTag("liveDiagStatus").assertTextContains(text(R.string.live_diagnostics_accepted))
        compose.runOnIdle { live.appLeft() }
        compose.waitForIdle()
        compose.onNodeWithTag("liveDiagStatus").assertDoesNotExist()
        compose.onNodeWithTag("liveDiagStopped").assertTextContains(text(R.string.live_diagnostics_stopped_left))
        compose.onNodeWithTag("liveDiagSwitch").assertIsOff()
    }

    @Test
    fun arabicDigitsAreTypedAsDigits() {
        compose.setContent { LiveDiagnosticsSettings(live(ClaimAnswer.ACCEPTED)) }
        compose.onNodeWithTag("liveDiagSwitch").performClick()
        compose.onNodeWithTag("liveDiagCodeField").performTextInput("\u0661\u0662\u0663\u0664\u0665\u0666")
        compose.onNodeWithTag("liveDiagCodeField").assertTextContains("123456")
    }

    @Test
    fun anAcceptedCodeStartsTheSession() {
        val live = live(ClaimAnswer.ACCEPTED)
        typeACode(live)
        compose.onNodeWithTag("liveDiagCode").assertTextContains("ABCD2345")
        compose.onNodeWithTag("liveDiagSwitch").assertIsOn()
        compose.onNodeWithTag("liveDiagCodeField").assertDoesNotExist()
        assertEquals("ABCD2345", live.session.value?.code)
        compose.onNodeWithTag("liveDiagSwitch").performClick()
        compose.waitForIdle()
        assertNull(live.session.value)
    }
}
