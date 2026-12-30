package com.markedoe.ondo.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import com.markedoe.ondo.diagnostics.DiagEvent
import com.markedoe.ondo.diagnostics.DiagnosticsSink
import com.markedoe.ondo.diagnostics.Word

/**
 * How Media3 itself retries a request of a film or an episode (docs/PLAYBACK-RECOVERY.md). A refusal or "busy" (HTTP
 * 4xx, 5xx) is not asked again by Media3, which would repeat it within seconds on the account's one connection: the
 * error goes to recovery at once, which waits (the provider's `Retry-After` when it gives one) before it asks again. A
 * timeout or a cut connection keeps Media3's quick retries, [QUICK_RETRIES] of them, with the range it had reached.
 */
@OptIn(UnstableApi::class)
class StreamLoadErrorPolicy(
    /** Live diagnostics (docs/DIAGNOSTICS.md): each answer told, from the loading thread; nothing while it is off. */
    private val diagnostics: DiagnosticsSink = DiagnosticsSink.None,
) : DefaultLoadErrorHandlingPolicy(QUICK_RETRIES) {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val refused = refused(loadErrorInfo.exception)
        val delayMs = if (refused) C.TIME_UNSET else super.getRetryDelayMsFor(loadErrorInfo)
        if (diagnostics.isOn) {
            diagnostics.event(
                DiagEvent.POLICY_RETRY,
                "refused" to refused,
                "retry" to (delayMs != C.TIME_UNSET),
                "delayMs" to delayMs.takeIf { it != C.TIME_UNSET },
                "errorCount" to loadErrorInfo.errorCount,
                "dataType" to loadErrorInfo.mediaLoadData.dataType,
                "http" to generateSequence(loadErrorInfo.exception as Throwable) { it.cause }.take(6)
                    .filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode,
                "cause" to Word(loadErrorInfo.exception.javaClass.name),
            )
        }
        return delayMs
    }

    companion object {
        const val QUICK_RETRIES = 2

        /** An HTTP status that says no (4xx) or not now (5xx), anywhere in [error]'s causes. */
        fun refused(error: Throwable): Boolean =
            generateSequence(error) { it.cause }.take(6).any { it is HttpDataSource.InvalidResponseCodeException && it.responseCode >= 400 }
    }
}
