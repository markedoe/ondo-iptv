package com.markedoe.ondo.player

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.markedoe.ondo.R
import com.markedoe.ondo.core.playback.SubtitleOffsets
import com.markedoe.ondo.ui.theme.OndoColors
import com.markedoe.ondo.ui.tv.TvTokens
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The offset of the subtitles playing ([offsetMs], positive: later) and the way to change it: Subtitles, Subtitle sync.
 * Null in the player's controls on a live channel. [onMove] is one step ([SubtitleOffsets.moved]), from the offset of that
 * moment: a held key's presses come faster than the controls are drawn.
 */
class SubtitleSync(val offsetMs: Int, val onMove: (later: Boolean, repeat: Int) -> Unit, val onReset: () -> Unit)

/** "0.5", "12.0": seconds, without a sign. */
private fun seconds(ms: Int, locale: Locale): String =
    NumberFormat.getNumberInstance(locale).apply { minimumFractionDigits = 1; maximumFractionDigits = 1 }.format(abs(ms) / 1_000.0)

/** "+0.5 s" (later), "−0.5 s" (earlier), "In sync". */
@Composable
internal fun subtitleSyncValue(offsetMs: Int): String {
    if (offsetMs == 0) return stringResource(R.string.subtitle_sync_in_sync)
    // The sign stays with the number, on its left, in a right-to-left language too.
    val number = "\u2066" + (if (offsetMs > 0) "+" else "\u2212") + seconds(offsetMs, LocalConfiguration.current.locales[0]) + "\u2069"
    return stringResource(R.string.subtitle_sync_seconds, number)
}

/** The same in words, for a screen reader and under the value: "Subtitles 0.5 s later". */
@Composable
internal fun subtitleSyncWords(offsetMs: Int): String {
    if (offsetMs == 0) return stringResource(R.string.subtitle_sync_in_sync)
    val number = stringResource(R.string.subtitle_sync_seconds, seconds(offsetMs, LocalConfiguration.current.locales[0]))
    return stringResource(if (offsetMs > 0) R.string.subtitle_sync_later_by else R.string.subtitle_sync_earlier_by, number)
}

private val PanelColor = Color.Black.copy(alpha = 0.78f)

/**
 * Subtitle sync on a TV: one small box at the top, the film going on: picture subtitles and those with a place
 * of their own cannot move out of the way at the bottom. Left makes them earlier, Right
 * later (faster while held), Down reaches Reset, Back goes back to the Subtitles panel. Earlier is on the left in every
 * language, as the progress bar's time.
 */
@Composable
internal fun TvSubtitleSyncLine(sync: SubtitleSync, controls: PlayerControls, modifier: Modifier = Modifier) {
    val value = remember { FocusRequester() }
    val reset = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    var resetFocused by remember { mutableStateOf(false) }
    val words = subtitleSyncWords(sync.offsetMs)
    val title = stringResource(R.string.subtitle_sync)
    Column(
        modifier
            .padding(top = TvTokens.EdgeTop)
            .widthIn(max = 720.dp)
            // The remote stays on the line: Back closes it.
            .focusProperties { onExit = { if (controls.panel == PlayerPanel.SUBTITLE_SYNC) cancelFocusChange() } }
            .focusGroup()
            .background(PanelColor, RoundedCornerShape(18.dp))
            .padding(horizontal = 24.dp, vertical = 14.dp)
            .testTag("tvSubtitleSync"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Row(
                Modifier
                    .focusRequester(value)
                    .onFocusChanged { focused = it.isFocused }
                    .onKeyEvent { event ->
                        if (event.key != Key.DirectionLeft && event.key != Key.DirectionRight) return@onKeyEvent false
                        if (event.type == KeyEventType.KeyDown) {
                            sync.onMove(event.key == Key.DirectionRight, event.nativeKeyEvent.repeatCount)
                        }
                        true
                    }
                    .focusable()
                    .testTag("subtitleSyncValue")
                    .clearAndSetSemantics {
                        contentDescription = title
                        stateDescription = words
                        liveRegion = LiveRegionMode.Polite
                    }
                    .background(if (focused) Color.White else Color.White.copy(alpha = 0.14f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                val ink = if (focused) TvTokens.Ink else Color.White
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, contentDescription = null, tint = ink)
                Text(stringResource(R.string.subtitle_sync_earlier), color = ink, style = MaterialTheme.typography.titleMedium)
                Text(
                    subtitleSyncValue(sync.offsetMs),
                    color = ink,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.defaultMinSize(minWidth = 120.dp),
                )
                Text(stringResource(R.string.subtitle_sync_later), color = ink, style = MaterialTheme.typography.titleMedium)
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = ink)
            }
        }
        Text(stringResource(R.string.subtitle_sync_hint), color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
        Text(
            stringResource(R.string.subtitle_sync_reset),
            color = if (resetFocused) TvTokens.Ink else Color.White,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier
                .focusRequester(reset)
                .onFocusChanged { resetFocused = it.isFocused }
                .onKeyEvent { event ->
                    val presses = event.key == Key.DirectionCenter || event.key == Key.Enter || event.key == Key.NumPadEnter
                    if (!presses) return@onKeyEvent false
                    if (event.type == KeyEventType.KeyDown) sync.onReset()
                    true
                }
                .focusable()
                .semantics {
                    role = Role.Button
                    onClick { sync.onReset(); true }
                }
                .testTag("subtitleSyncReset")
                .background(if (resetFocused) Color.White else Color.White.copy(alpha = 0.14f), RoundedCornerShape(12.dp))
                .padding(horizontal = 16.dp, vertical = 8.dp),
        )
    }
    // After the line in the composition: it is there to take the focus.
    LaunchedEffect(Unit) { takeFocus(value) }
}

/**
 * Subtitle sync on a phone: the same box at the top, with a button on each side (held, it goes faster), Reset and
 * Done; the film goes on and its gestures still work (a double tap on the left plays the last line again).
 */
@Composable
internal fun PhoneSubtitleSyncLine(sync: SubtitleSync, controls: PlayerControls, modifier: Modifier = Modifier) {
    BackHandler { controls.hide() }
    val words = subtitleSyncWords(sync.offsetMs)
    Column(
        modifier
            .padding(12.dp)
            .widthIn(max = 560.dp)
            .background(PanelColor, RoundedCornerShape(18.dp))
            // Its own touches are not the video's (a tap there hides the controls).
            .pointerInput(Unit) { awaitEachGesture { awaitFirstDown(requireUnconsumed = false).consume() } }
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .testTag("phoneSubtitleSync"),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.subtitle_sync), color = Color.White, style = MaterialTheme.typography.titleSmall)
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HoldButton(stringResource(R.string.subtitle_sync_earlier), tag = "subtitleSyncEarlier") { repeat -> sync.onMove(false, repeat) }
                Text(
                    subtitleSyncValue(sync.offsetMs),
                    color = Color.White,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("subtitleSyncValue")
                        .clearAndSetSemantics {
                            contentDescription = words
                            liveRegion = LiveRegionMode.Polite
                            },
                )
                HoldButton(stringResource(R.string.subtitle_sync_later), tag = "subtitleSyncLater") { repeat -> sync.onMove(true, repeat) }
            }
        }
        Text(stringResource(R.string.subtitle_sync_hint), color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { sync.onReset() }, enabled = sync.offsetMs != 0, modifier = Modifier.testTag("subtitleSyncReset")) {
                Text(stringResource(R.string.subtitle_sync_reset), color = Color.White.copy(alpha = if (sync.offsetMs != 0) 1f else 0.5f))
            }
            TextButton(onClick = { controls.hide() }, modifier = Modifier.testTag("subtitleSyncDone")) {
                Text(stringResource(R.string.done), color = OndoColors.Accent)
            }
        }
    }
}

/** A button that acts when touched and again while the finger stays, [onStep] told how many times it repeated. */
@Composable
private fun HoldButton(label: String, tag: String, onStep: (Int) -> Unit) {
    val step by rememberUpdatedState(onStep)
    val scope = rememberCoroutineScope()
    Box(
        Modifier
            .testTag(tag)
            .semantics(mergeDescendants = true) {
                role = Role.Button
                onClick { step(0); true }
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown().consume()
                    step(0)
                    val holding = scope.launch {
                        delay(HOLD_AFTER_MS)
                        var repeat = 1
                        while (true) {
                            step(repeat++)
                            delay(HOLD_EVERY_MS)
                        }
                    }
                    waitForUpOrCancellation()
                    holding.cancel()
                }
            }
            .border(1.dp, Color.White.copy(alpha = 0.5f), RoundedCornerShape(24.dp))
            .defaultMinSize(minWidth = 96.dp, minHeight = 48.dp)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Color.White, style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
}

private const val HOLD_AFTER_MS = 400L
private const val HOLD_EVERY_MS = 80L
