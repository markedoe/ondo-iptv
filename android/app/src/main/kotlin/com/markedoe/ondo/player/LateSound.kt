package com.markedoe.ondo.player

import android.content.Context
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import com.markedoe.ondo.diagnostics.DiagEvent
import com.markedoe.ondo.diagnostics.DiagnosticsSink
import java.nio.ByteBuffer

/** What [LateSoundRenderer] is told and tells: set on the main thread, used on the playback one. */
internal class LateSound(private val diagnostics: () -> DiagnosticsSink = { DiagnosticsSink.None }) {
    /** What plays is a film's or an episode's own file: neither a channel, a replay, nor an HLS playlist. */
    @Volatile var film = false

    /**
     * The sound came [lateUs] after what it should have followed, at the beginning (of the film, or where it was moved
     * to) or in the middle. [silence]: the picture ran [silentUs] of it in silence; otherwise it was left to Media3, which jumps.
     */
    fun tell(lateUs: Long, atStart: Boolean, silence: Boolean, silentUs: Long) {
        val sink = diagnostics()
        if (sink.isOn) sink.event(DiagEvent.AUDIO_GAP, "lateMs" to lateUs / 1_000, "atStart" to atStart, "silence" to silence, "silentMs" to silentUs / 1_000)
    }
}

/**
 * Media3's audio renderer, for a film whose sound starts late or has a hole.
 *
 * The sound is the player's clock, and Media3 (1.11.1, and its main branch) sets that clock to the time of the sound it
 * is given, whatever the time was: a first sound stamped 10 s takes the film there at once, and the pictures of those
 * 10 s are thrown away. Here a sound that comes too soon is kept (not given to the output: nothing can be written there
 * as silence when it goes out as it is, Dolby or DTS), and this renderer counts the time itself until it is due. The
 * output then starts as it does for any film.
 *
 * Only for what goes wrong: a gap over [TOLERANCE_US], which Media3's output also takes for a break, in a film's own file,
 * Matroska or MP4. A transport stream's clock may jump, its picture with it: waiting would freeze it.
 *
 * Playback thread.
 */
@OptIn(UnstableApi::class)
internal class LateSoundRenderer(
    context: Context,
    codecs: MediaCodecAdapter.Factory,
    selector: MediaCodecSelector,
    fallback: Boolean,
    handler: Handler?,
    listener: AudioRendererEventListener?,
    private val output: AudioSink,
    private val late: LateSound,
) : MediaCodecAudioRenderer(context, codecs, selector, fallback, handler, listener, output) {
    /** When the sound kept is due; [NONE] when none is. */
    private var dueUs = NONE

    /** While a sound is kept: the position at [sinceUs], and since when it runs ([NONE]: it does not). */
    private var baseUs = 0L
    private var sinceUs = NONE

    /** For [LateSound.tell]. */
    private var gapUs = 0L
    private var atStart = false

    /** The silence led here: the output, only just given its sound, still says an earlier time for a moment. */
    private var floorUs = NONE

    /** The last sound given to the output, and how long one lasts, from the two before it. */
    private var lastUs = NONE
    private var stepUs = UNKNOWN_STEP_US

    override fun processOutputBuffer(
        positionUs: Long,
        elapsedRealtimeUs: Long,
        codec: MediaCodecAdapter?,
        buffer: ByteBuffer?,
        bufferIndex: Int,
        bufferFlags: Int,
        sampleCount: Int,
        bufferPresentationTimeUs: Long,
        isDecodeOnlyBuffer: Boolean,
        isLastBuffer: Boolean,
        format: Format,
    ): Boolean {
        // The same sound again is one the output had no room for.
        if (!isDecodeOnlyBuffer && bufferPresentationTimeUs != lastUs) {
            if (dueUs != NONE) {
                if (nowUs() < dueUs) return false
                giveSound()
            } else {
                val first = lastUs == NONE
                val gapUs = bufferPresentationTimeUs - if (first) positionUs else lastUs + stepUs
                if (gapUs > TOLERANCE_US) {
                    if (fills(gapUs, format)) {
                        hold(positionUs, elapsedRealtimeUs, bufferPresentationTimeUs, gapUs, first)
                        return false
                    }
                    late.tell(gapUs, first, silence = false, silentUs = 0)
                } else if (!first && bufferPresentationTimeUs > lastUs) {
                    stepUs = bufferPresentationTimeUs - lastUs
                }
            }
            lastUs = bufferPresentationTimeUs
        }
        return super.processOutputBuffer(
            positionUs, elapsedRealtimeUs, codec, buffer, bufferIndex, bufferFlags, sampleCount, bufferPresentationTimeUs,
            isDecodeOnlyBuffer, isLastBuffer, format,
        )
    }

    private fun fills(gapUs: Long, format: Format): Boolean =
        late.film && gapUs <= LONGEST_US && !configuration.tunneling &&
            when (format.containerMimeType) {
                MimeTypes.VIDEO_MATROSKA, MimeTypes.VIDEO_WEBM, MimeTypes.VIDEO_MP4 -> true
                else -> false
            }

    /** In the middle, the output still plays what it has: at the pace of this clock, which takes over at once. */
    private fun hold(positionUs: Long, elapsedRealtimeUs: Long, untilUs: Long, gapUs: Long, first: Boolean) {
        dueUs = untilUs
        baseUs = positionUs
        this.gapUs = gapUs
        atStart = first
        sinceUs = if (state == STATE_STARTED) elapsedRealtimeUs else NONE
        floorUs = NONE
    }

    private fun giveSound() {
        floorUs = dueUs
        endSilence()
        // As after any wait: the output forgets the pace it measured, which the silence has made wrong.
        if (!atStart && state == STATE_STARTED) {
            output.pause()
            output.play()
        }
    }

    private fun endSilence() {
        late.tell(gapUs, atStart, silence = true, silentUs = (nowUs() - (dueUs - gapUs)).coerceAtLeast(0))
        dueUs = NONE
        sinceUs = NONE
    }

    private fun nowUs(): Long {
        if (sinceUs == NONE) return baseUs
        val playedUs = ((clock.elapsedRealtime() * 1_000 - sinceUs) * playbackParameters.speed.toDouble()).toLong()
        return (baseUs + playedUs.coerceAtLeast(0)).coerceAtMost(dueUs)
    }

    override fun getPositionUs(): Long {
        if (dueUs != NONE) return nowUs()
        val positionUs = super.getPositionUs()
        if (floorUs == NONE) return positionUs
        if (positionUs < floorUs) return floorUs
        floorUs = NONE
        return positionUs
    }

    /** The silence plays. */
    override fun isReady(): Boolean = dueUs != NONE || super.isReady()

    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
        if (sinceUs != NONE) {
            baseUs = nowUs()
            sinceUs = clock.elapsedRealtime() * 1_000
        }
        super.setPlaybackParameters(playbackParameters)
    }

    override fun onStarted() {
        super.onStarted()
        if (dueUs != NONE) sinceUs = clock.elapsedRealtime() * 1_000
    }

    override fun onStopped() {
        if (dueUs != NONE) {
            baseUs = nowUs()
            sinceUs = NONE
        }
        super.onStopped()
    }

    /** Opened, moved elsewhere, or another track chosen. */
    override fun onPositionReset(positionUs: Long, joining: Boolean, sampleStreamIsResetToKeyFrame: Boolean) {
        forget()
        super.onPositionReset(positionUs, joining, sampleStreamIsResetToKeyFrame)
    }

    override fun onDisabled() {
        forget()
        super.onDisabled()
    }

    private fun forget() {
        if (dueUs != NONE) endSilence()
        floorUs = NONE
        lastUs = NONE
        stepUs = UNKNOWN_STEP_US
    }

    companion object {
        /** What Media3's output takes for a break in the sound; under it, an ordinary offset, left as it is. */
        const val TOLERANCE_US = 200_000L

        /** Past this, times are damaged rather than a film silent. */
        const val LONGEST_US = 10 * 60_000_000L

        /** Longer than any one sound handed over: with one alone, no hole is seen that could be its own length. */
        private const val UNKNOWN_STEP_US = 2_000_000L

        private const val NONE = Long.MIN_VALUE
    }
}
