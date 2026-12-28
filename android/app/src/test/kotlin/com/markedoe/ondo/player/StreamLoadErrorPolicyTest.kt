package com.markedoe.ondo.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.core.playback.RecoveryFault
import java.io.IOException
import java.net.SocketTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A refusal or "busy" answer to a film's request is not repeated by Media3 within seconds (it was, four times, on the
 * account's one connection): it goes to recovery at once, with the wait the provider asks for. A timeout keeps Media3's
 * quick retries.
 */
@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class StreamLoadErrorPolicyTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    private val spec = DataSpec(Uri.parse("http://example.com/film.mkv"))

    private fun status(code: Int, headers: Map<String, List<String>> = emptyMap()) =
        HttpDataSource.InvalidResponseCodeException(code, null, null, headers, spec, ByteArray(0))

    private fun info(error: IOException, count: Int = 1) = LoadErrorHandlingPolicy.LoadErrorInfo(
        LoadEventInfo(1, spec, 0),
        MediaLoadData(C.DATA_TYPE_MEDIA),
        error,
        count,
    )

    @Test
    fun aRefusalIsNotAskedAgainByMedia3() {
        val policy = StreamLoadErrorPolicy()
        for (code in listOf(401, 403, 404, 429, 500, 503)) {
            assertEquals("HTTP $code", C.TIME_UNSET, policy.getRetryDelayMsFor(info(status(code))))
        }
        assertNotEquals("a timeout is", C.TIME_UNSET, policy.getRetryDelayMsFor(info(SocketTimeoutException())))
        assertEquals(StreamLoadErrorPolicy.QUICK_RETRIES, policy.getMinimumLoadableRetryCount(C.DATA_TYPE_MEDIA))
    }

    @Test
    fun anErrorIsToldToRecoveryWithTheWaitTheProviderAsksFor() {
        fun failure(cause: IOException, code: Int) = PlaybackException("failed", cause, code)
        val busy = PlayerActivity.recoveryFault(failure(status(429, mapOf("retry-after" to listOf("20"))), PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS))
        assertEquals(RecoveryFault.HTTP_BUSY to 20.0, busy)
        assertEquals(RecoveryFault.HTTP_REFUSED, PlayerActivity.recoveryFault(failure(status(403), PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)).first)
        assertEquals(RecoveryFault.HTTP_GONE, PlayerActivity.recoveryFault(failure(status(404), PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)).first)
        val timeout = PlayerActivity.recoveryFault(failure(SocketTimeoutException(), PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT))
        assertEquals(RecoveryFault.TIMEOUT, timeout.first)
        assertNull(timeout.second)
        assertEquals(RecoveryFault.CONNECTION, PlayerActivity.recoveryFault(failure(IOException(), PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)).first)
        assertEquals(RecoveryFault.DECODER, PlayerActivity.recoveryFault(failure(IOException(), PlaybackException.ERROR_CODE_DECODING_FAILED)).first)
        assertEquals(RecoveryFault.FORMAT, PlayerActivity.recoveryFault(failure(IOException(), PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED)).first)
    }
}
