package com.markedoe.ondo.player

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.markedoe.ondo.R
import com.markedoe.ondo.core.playback.AlternateSource
import com.markedoe.ondo.ui.tv.OndoTvTheme
import com.markedoe.ondo.ui.tv.TvActionButton
import java.util.Date

/** How far from the bottom the question shows on a phone while the controls do: above the time bar and its buttons. */
internal val QuestionAboveControls = 130.dp

/** How far from the top recovery's line shows on a phone while the controls do: below the title. */
internal val LineBelowTitle = 70.dp

/** More, Back to the previous version: what it returns to, and the way back. */
class PreviousVersion(val label: String, val onBack: () -> Unit)

/** A source's name where it is offered: another language is always said. */
@Composable
internal fun PlaySource.offeredLabel(): String =
    if (kind == AlternateSource.Kind.LANGUAGE) stringResource(R.string.version_other_language, label) else label

/**
 * What recovery is doing, in a small line at the top: it takes no key and no focus, and nothing stops for it. A screen
 * reader says it as it changes.
 */
@Composable
fun RecoveryPill(notice: RecoveryNotice, modifier: Modifier = Modifier) {
    val text = when (notice) {
        is RecoveryNotice.Reconnecting -> stringResource(R.string.reconnecting_attempt, notice.attempt, notice.of)
        RecoveryNotice.WaitingForNetwork -> stringResource(R.string.waiting_for_network)
        is RecoveryNotice.Busy -> stringResource(R.string.provider_busy_retry, notice.seconds)
        RecoveryNotice.SlowSource -> stringResource(R.string.slow_source_waiting)
        RecoveryNotice.WithoutSound -> stringResource(R.string.playing_without_sound)
    }
    Text(
        text,
        color = Color.White,
        style = MaterialTheme.typography.labelLarge,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            // Said, never reached: the remote's focus stays where it is, on a TV above all.
            .focusProperties { canFocus = false }
            .background(Color.Black.copy(alpha = 0.7f), RoundedCornerShape(50))
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .semantics { liveRegion = LiveRegionMode.Polite }
            .testTag("recoveryPill"),
    )
}

/**
 * The question about another source, over the video, which goes on: Switch, or Keep trying. On a TV, Keep trying has
 * the focus (OK pressed on a picture that froze must not change the source), the arrows move between the two and Back
 * keeps trying (the activity's keys). [slow]: the source answers, too slowly.
 */
@Composable
fun SwitchPromptCard(
    source: PlaySource,
    television: Boolean,
    onSwitch: () -> Unit,
    onKeepTrying: () -> Unit,
    modifier: Modifier = Modifier,
    slow: Boolean = false,
) =
    QuestionCard(
        stringResource(if (slow) R.string.slow_source_switch_prompt else R.string.switch_source_prompt, source.offeredLabel()),
        action = stringResource(R.string.switch_source),
        actionTag = "switchAccept",
        television = television,
        onAction = onSwitch,
        onKeepTrying = onKeepTrying,
        modifier = modifier,
    )

/** The same question about a source too slow, when there is no other one to offer: Try Again (it opens again), or Keep trying. */
@Composable
fun SlowSourceCard(television: Boolean, onTryAgain: () -> Unit, onKeepTrying: () -> Unit, modifier: Modifier = Modifier) =
    QuestionCard(
        stringResource(R.string.slow_source_prompt),
        action = stringResource(R.string.try_again),
        actionTag = "slowTryAgain",
        television = television,
        onAction = onTryAgain,
        onKeepTrying = onKeepTrying,
        modifier = modifier,
    )

/**
 * The place another version of the film was left at, offered once this one's length is known to be the same
 * (docs/VERSIONS.md): Resume there, or Not now. The film plays on meanwhile, and the offer goes by itself. On a TV,
 * Resume has the focus and Back says Not now.
 */
@Composable
fun ResumeOfferCard(positionMs: Long, television: Boolean, onResume: () -> Unit, onNotNow: () -> Unit, modifier: Modifier = Modifier) =
    QuestionCard(
        stringResource(R.string.resume_offer, time(positionMs, LocalConfiguration.current.locales[0])),
        action = stringResource(R.string.resume),
        actionTag = "resumeAccept",
        television = television,
        onAction = onResume,
        onKeepTrying = onNotNow,
        modifier = modifier,
        decline = stringResource(R.string.not_now),
        declineTag = "resumeNotNow",
        tag = "resumeOffer",
        actionFirst = true,
    )

/**
 * A question and its two answers, side by side, or one under the other where they do not fit (a long language, a large
 * text). On a TV they are the pages' own buttons: only the one with the focus is white. On a phone the card scrolls when
 * the screen is too low for it, and is wider with a larger text.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuestionCard(
    text: String,
    action: String,
    actionTag: String,
    television: Boolean,
    onAction: () -> Unit,
    onKeepTrying: () -> Unit,
    modifier: Modifier,
    decline: String = stringResource(R.string.keep_trying),
    declineTag: String = "switchKeepTrying",
    tag: String = "switchPrompt",
    /** On a TV, [action] has the focus; else [decline], and the problem report shows beside them. */
    actionFirst: Boolean = false,
) {
    val keepFocus = remember { FocusRequester() }
    val width = if (television) 480.dp else 480.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.5f)
    Column(
        modifier
            .widthIn(max = width)
            .background(Color.Black.copy(alpha = 0.85f), RoundedCornerShape(16.dp))
            .then(if (television) Modifier else Modifier.verticalScroll(rememberScrollState()))
            .padding(16.dp)
            .testTag(tag),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text,
            color = Color.White,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("${tag}Text"),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (television) {
                OndoTvTheme {
                    TvActionButton(onClick = onAction, modifier = (if (actionFirst) Modifier.focusRequester(keepFocus) else Modifier).testTag(actionTag)) {
                        androidx.tv.material3.Text(action)
                    }
                    TvActionButton(onClick = onKeepTrying, modifier = (if (actionFirst) Modifier else Modifier.focusRequester(keepFocus)).testTag(declineTag)) {
                        androidx.tv.material3.Text(decline)
                    }
                    // On a TV no controls show under the question.
                    LocalPlaybackReport.current?.takeIf { !actionFirst }?.let { report ->
                        TvActionButton(onClick = report, modifier = Modifier.testTag("reportPlayback")) {
                            androidx.tv.material3.Text(stringResource(R.string.report_playback))
                        }
                    }
                }
            } else {
                Button(
                    onClick = onAction,
                    colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black),
                    modifier = Modifier.testTag(actionTag),
                ) { Text(action) }
                OutlinedButton(onClick = onKeepTrying, modifier = Modifier.testTag(declineTag)) {
                    Text(decline, color = Color.White)
                }
            }
        }
    }
    // After the buttons: effects start in this order, and a button that gets the focus before it listens for it is not
    // drawn white.
    if (television) LaunchedEffect(text) { takeFocus(keepFocus) }
}

/**
 * What the player switched from and to, a few seconds, with the way back. On a TV its button takes the focus once the
 * remote went up to it ([focused]): a second OK after "Switch" must not undo it.
 */
@Composable
fun SwitchNoticeCard(change: SourceSwitch, television: Boolean, focused: Boolean, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val backFocus = remember { FocusRequester() }
    if (television && focused) LaunchedEffect(change) { takeFocus(backFocus) }
    Column(
        modifier
            .widthIn(max = 520.dp)
            .background(Color.Black.copy(alpha = 0.85f), RoundedCornerShape(16.dp))
            .padding(16.dp)
            .testTag("switchNotice"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            stringResource(R.string.switched_from_to, change.from, change.to),
            color = Color.White,
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("switchNoticeText"),
        )
        // The previous version of a change back is the one just left: the same button returns to it.
        OutlinedButton(onClick = onBack, modifier = Modifier.focusRequester(backFocus).testTag("switchBack")) {
            // On a TV, the arrow says which key reaches it.
            Text((if (television && !focused) "▲  " else "") + stringResource(R.string.back_to_previous_version), color = Color.White)
        }
    }
}

/** Under Try Again: the title's other sources, each the viewer's to choose, and the way back to the previous one. */
@Composable
fun SourceChoices(alternates: List<PlaySource>, previous: PlaySource?, onChoose: (PlaySource) -> Unit, onBack: () -> Unit) {
    if (previous != null) {
        OutlinedButton(onClick = onBack, modifier = Modifier.padding(top = 8.dp).testTag("errorBack")) {
            Text(stringResource(R.string.back_to_previous_version), color = Color.White)
        }
    }
    alternates.filter { it.kind != null && it.id != previous?.id }.take(MAX_CHOICES).forEachIndexed { index, source ->
        OutlinedButton(onClick = { onChoose(source) }, modifier = Modifier.padding(top = 8.dp).testTag("errorSwitch-$index")) {
            Text(stringResource(R.string.switch_to_source, source.offeredLabel()), color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

private const val MAX_CHOICES = 3

/** With the statistics: what plays now, and every change of source of this playback (when, from, to, why). */
@Composable
fun SourceSwitchesPanel(playing: String, history: List<SourceSwitch>, modifier: Modifier = Modifier) {
    val clock = DateFormat.getTimeFormat(LocalContext.current)
    Column(
        modifier
            .widthIn(max = 360.dp)
            .background(Color.Black.copy(alpha = 0.7f), RoundedCornerShape(12.dp))
            .padding(12.dp)
            .testTag("sourceSwitches"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(stringResource(R.string.playing_version, playing), color = Color.White, style = MaterialTheme.typography.labelLarge)
        history.forEach { change ->
            val why = stringResource(if (change.reason == SourceSwitch.Reason.WENT_BACK) R.string.switch_reason_back else R.string.switch_reason_not_responding)
            Text(
                "${clock.format(Date(change.atMs))}  ${stringResource(R.string.switched_from_to, change.from, change.to)} · $why",
                color = Color.White.copy(alpha = 0.85f),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}
