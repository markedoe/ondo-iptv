package com.markedoe.ondo.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy

/**
 * How Media3 itself retries a request of a film or an episode (docs/PLAYBACK-RECOVERY.md). A refusal or "busy" (HTTP
 * 4xx, 5xx) is not asked again by Media3, which would repeat it within seconds on the account's one connection: the
 * error goes to recovery at once, which waits (the provider's `Retry-After` when it gives one) before it asks again. A
 * timeout or a cut connection keeps Media3's quick retries, [QUICK_RETRIES] of them, with the range it had reached.
 */
@OptIn(UnstableApi::class)
class StreamLoadErrorPolicy : DefaultLoadErrorHandlingPolicy(QUICK_RETRIES) {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long =
        if (refused(loadErrorInfo.exception)) C.TIME_UNSET else super.getRetryDelayMsFor(loadErrorInfo)

    companion object {
        const val QUICK_RETRIES = 2

        /** An HTTP status that says no (4xx) or not now (5xx), anywhere in [error]'s causes. */
        fun refused(error: Throwable): Boolean =
            generateSequence(error) { it.cause }.take(6).any { it is HttpDataSource.InvalidResponseCodeException && it.responseCode >= 400 }
    }
}
