package com.markedoe.ondo.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.markedoe.ondo.R
import com.markedoe.ondo.diagnostics.LiveDiagnostics
import com.markedoe.ondo.diagnostics.ReportAnswer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The player's "Report a playback problem", in a build with diagnostics only: one press sends the last minutes of
 * playback and goes on live ([LiveDiagnostics.report]); during a session it marks the moment. The player goes on as it
 * was. To be removed once the playback problem is found: docs/DIAGNOSTICS.md lists its places. Main thread.
 */
class PlaybackReport(
    private val diagnostics: LiveDiagnostics,
    private val scope: CoroutineScope,
    /** Where the player is at the press: the marker's fields. */
    private val moment: () -> Array<Pair<String, Any?>>,
) {
    /** What to say of the last press, for a moment: a text and the session's code. */
    var said by mutableStateOf<Pair<Int, String?>?>(null)
        private set
    private var saying: Job? = null

    val press: () -> Unit = {
        val fields = moment()
        saying?.cancel()
        said = if (diagnostics.session.value == null) R.string.report_playback_sending to null else null
        saying = scope.launch {
            val answer = diagnostics.report(*fields)
            val code = diagnostics.session.value?.code
            said = when {
                answer == ReportAnswer.LATER || code == null -> R.string.report_playback_later to null
                answer == ReportAnswer.SENT -> R.string.report_playback_sent to code
                else -> R.string.report_playback_marked to code
            }
            delay(SAID_MS)
            said = null
        }
    }

    private companion object {
        const val SAID_MS = 6_000L
    }
}

/** What a press does, for the player's controls, its question and its error; null in an ordinary build: no button. */
val LocalPlaybackReport = staticCompositionLocalOf<(() -> Unit)?> { null }

/** Over an error, the button beside [content] (Try Again): over a channel, Up and Down change the channel. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WithPlaybackReport(content: @Composable () -> Unit) {
    val press = LocalPlaybackReport.current
    if (press == null) {
        content()
    } else {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)) {
            content()
            OutlinedButton(onClick = press, modifier = Modifier.padding(top = 16.dp).testTag("reportPlayback")) {
                Text(stringResource(R.string.report_playback), color = Color.White)
            }
        }
    }
}

/** What became of the press, in a line that takes no key and no focus. */
@Composable
fun PlaybackReportLine(report: PlaybackReport, modifier: Modifier = Modifier) {
    val (text, code) = report.said ?: return
    Text(
        if (code == null) stringResource(text) else stringResource(text, code),
        color = Color.White,
        style = MaterialTheme.typography.titleMedium,
        textAlign = TextAlign.Center,
        modifier = modifier
            .focusProperties { canFocus = false }
            .background(Color.Black.copy(alpha = 0.85f), RoundedCornerShape(16.dp))
            .padding(horizontal = 20.dp, vertical = 10.dp)
            .semantics { liveRegion = LiveRegionMode.Polite }
            .testTag("reportPlaybackSaid"),
    )
}
