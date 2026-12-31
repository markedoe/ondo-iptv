package com.markedoe.ondo.ui.components

import com.markedoe.ondo.ui.tv.focusFrame
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.markedoe.ondo.R
import com.markedoe.ondo.diagnostics.CODE_DIGITS
import com.markedoe.ondo.diagnostics.ClaimAnswer
import com.markedoe.ondo.diagnostics.LiveDiagnostics
import com.markedoe.ondo.diagnostics.StopReason
import com.markedoe.ondo.diagnostics.asciiDigits
import com.markedoe.ondo.ui.tv.TvActionButton
import com.markedoe.ondo.ui.tv.TvSwitchRow
import com.markedoe.ondo.ui.tv.TvTextInput
import com.markedoe.ondo.ui.tv.isTelevision
import kotlinx.coroutines.launch

/** What to say once a code was tried, with whether it is good news. */
fun claimStatus(answer: ClaimAnswer?): Pair<Int, Boolean>? = when (answer) {
    ClaimAnswer.ACCEPTED -> R.string.live_diagnostics_accepted to true
    ClaimAnswer.REFUSED -> R.string.live_diagnostics_refused to false
    ClaimAnswer.TOO_MANY -> R.string.live_diagnostics_too_many to false
    ClaimAnswer.UNREACHABLE -> R.string.live_diagnostics_unreachable to false
    ClaimAnswer.INVALID_CODE -> R.string.live_diagnostics_code_digits to false
    null -> null
}

/** Why the last session ended, when it did not end by the viewer's hand. */
fun stopMessage(reason: StopReason?): Int? = when (reason) {
    StopReason.APP_LEFT -> R.string.live_diagnostics_stopped_left
    StopReason.SESSION_REFUSED -> R.string.live_diagnostics_stopped_refused
    StopReason.RELAY_FULL -> R.string.live_diagnostics_stopped_full
    StopReason.TURNED_OFF, StopReason.TIME_OVER, null -> null
}

/**
 * Settings → Diagnostics → Live diagnostics, on phones and TVs (docs/DIAGNOSTICS.md): the switch. Turned on, it asks
 * for a diagnostics code (six digits, on the number keys: the remote's or the screen's), which the relay checks: the
 * session starts only once it accepts it; otherwise it says why and stays off. While a session runs its code shows
 * large, to follow it with `tail.sh`. [asking] opens with the code asked (tests).
 */
@Composable
fun LiveDiagnosticsSettings(diagnostics: LiveDiagnostics, modifier: Modifier = Modifier, firstField: Modifier = Modifier, asking: Boolean = false) {
    val session by diagnostics.session.collectAsState()
    val stopped by diagnostics.lastStop.collectAsState()
    var askingCode by rememberSaveable { mutableStateOf(asking) }
    var code by remember { mutableStateOf("") }
    var answer by remember { mutableStateOf<ClaimAnswer?>(null) }
    var checking by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val television = isTelevision()
    val codeFocus = remember { FocusRequester() }
    val switchFocus = remember { FocusRequester() }
    // The switch was just pressed: the only time the code field takes the focus by itself.
    var justAsked by remember { mutableStateOf(false) }
    var focusInside by remember { mutableStateOf(false) }
    fun submit() {
        if (checking || code.length != CODE_DIGITS) return
        checking = true
        scope.launch {
            val result = diagnostics.turnOn(code)
            checking = false
            code = ""
            // Turned off while the relay was asked: nothing to say.
            if (!askingCode) return@launch
            answer = result
            // On a TV the code field and Start go once accepted: the remote is on the switch before; refused, on the code
            // to type again. Nowhere if the viewer left this part meanwhile.
            if (television && focusInside) {
                runCatching { (if (result == ClaimAnswer.ACCEPTED) switchFocus else codeFocus).requestFocus() }
            }
            if (result == ClaimAnswer.ACCEPTED) askingCode = false
        }
    }
    // Asked by the switch: the remote goes straight to the code. Not when this part shows again with the code still
    // asked (the remote moving down the parts of Settings).
    LaunchedEffect(justAsked) {
        if (!justAsked) return@LaunchedEffect
        runCatching { codeFocus.requestFocus() }
        justAsked = false
    }
    val title = stringResource(R.string.live_diagnostics)
    val onSwitch: (Boolean) -> Unit = { on ->
        answer = null
        if (on) {
            askingCode = true
            justAsked = true
        } else {
            askingCode = false
            code = ""
            diagnostics.turnOff()
        }
    }
    val switchedOn = session != null || askingCode
    // "Accepted" holds only while its session runs: once it ended, why it ended shows instead.
    val said = answer.takeUnless { it == ClaimAnswer.ACCEPTED && session == null }
    Column(modifier.widthIn(max = 900.dp).onFocusChanged { focusInside = it.hasFocus }, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(stringResource(R.string.live_diagnostics_hint), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val subtitle = stringResource(R.string.live_diagnostics_privacy)
        if (television) {
            TvSwitchRow(title, subtitle, switchedOn, onSwitch, firstField.focusRequester(switchFocus).testTag("liveDiagSwitch"))
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                    Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(
                    checked = switchedOn,
                    onCheckedChange = onSwitch,
                    modifier = firstField.padding(start = 12.dp).testTag("liveDiagSwitch").semantics { contentDescription = title }.focusFrame(CircleShape),
                )
            }
        }
        if (askingCode && session == null) {
            Text(stringResource(R.string.live_diagnostics_code_help), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val codeTag = Modifier.fillMaxWidth().focusRequester(codeFocus).testTag("liveDiagCodeField")
            val onCode: (String) -> Unit = {
                code = asciiDigits(it).take(CODE_DIGITS)
                answer = null
            }
            val label = stringResource(R.string.live_diagnostics_code)
            if (television) {
                TvTextInput(value = code, onValueChange = onCode, label = label, keyboardType = KeyboardType.NumberPassword, onImeAction = ::submit, moveOn = false, modifier = codeTag)
            } else {
                OutlinedTextField(
                    value = code,
                    onValueChange = onCode,
                    label = { Text(label) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done, autoCorrectEnabled = false),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    modifier = codeTag,
                )
            }
            val startTag = Modifier.testTag("liveDiagStart")
            // Still in the remote's reach while the relay is asked ([submit] asks once): a disabled button loses the focus.
            val canStart = code.length == CODE_DIGITS
            if (television) {
                TvActionButton(onClick = ::submit, enabled = canStart, modifier = startTag) { androidx.tv.material3.Text(stringResource(R.string.live_diagnostics_start)) }
            } else {
                Button(onClick = ::submit, enabled = canStart, modifier = startTag.focusFrame(CircleShape)) { Text(stringResource(R.string.live_diagnostics_start)) }
            }
        }
        if (checking) Text(stringResource(R.string.tmdb_checking), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        claimStatus(said)?.let { (text, good) ->
            Text(stringResource(text), style = MaterialTheme.typography.bodyMedium, color = tmdbStatusColor(good), modifier = Modifier.testTag("liveDiagStatus"))
        }
        session?.let { running ->
            Column(Modifier.testTag("liveDiagSession"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.live_diagnostics_session), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                Text(
                    running.code,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = if (television) 56.sp else 40.sp,
                    letterSpacing = 6.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.testTag("liveDiagCode"),
                )
                Text(stringResource(R.string.live_diagnostics_running), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (session == null && said == null) stopMessage(stopped)?.let {
            Text(stringResource(it), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("liveDiagStopped"))
        }
    }
}

/**
 * The small sign that Live diagnostics runs, on the player and over the app's pages: a red dot and "Diagnostics on".
 * Never hidden while a session runs; it takes no focus. [thin]: for the strip above everything on a TV's player.
 */
@Composable
fun LiveDiagnosticsIndicator(modifier: Modifier = Modifier, compact: Boolean = false, thin: Boolean = false) {
    val label = stringResource(R.string.live_diagnostics_on)
    Row(
        modifier
            .background(Color.Black.copy(alpha = 0.7f), RoundedCornerShape(50))
            .padding(horizontal = if (compact) 4.dp else 12.dp, vertical = if (thin) 2.dp else if (compact) 4.dp else 6.dp)
            .semantics { contentDescription = label }
            .testTag("liveDiagIndicator"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spacer(Modifier.size(10.dp).background(Color(0xFFFF453A), CircleShape))
        // In picture in picture, the dot alone.
        if (!compact) {
            Text(label, color = Color.White, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(start = 8.dp))
        }
    }
}
