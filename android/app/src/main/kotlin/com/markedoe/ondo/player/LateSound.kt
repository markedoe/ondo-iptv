package com.markedoe.ondo.player

import android.content.Context
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import com.markedoe.ondo.diagnostics.DiagEvent
import com.markedoe.ondo.diagnostics.DiagnosticsSink
import com.markedoe.ondo.diagnostics.Word
import java.nio.ByteBuffer

/** What [LateSoundRenderer] is told and tells: set on the main thread, used on the playback one. */
internal class LateSound(private val diagnostics: () -> DiagnosticsSink = { DiagnosticsSink.None }) {
    /** What plays is a film's or an episode's own file: neither a channel, a replay, nor an HLS playlist. */
    @Volatile var film = false

    /** Filled by the picture's renderer. */
    val picture = NextPicture()

    /** A sound is kept for its time. Playback thread, as what follows. */
    var isHeld = false
        set(value) {
            field = value
            noRoom = false
        }

    /** While a sound is kept: the memory is full and the picture still lacks what it needs. Waiting longer changes nothing. */
    var noRoom = false
        private set

    /**
     * The picture has nothing left to read while a sound is kept: when both have the same gap, one of each loaded past it
     * counts as minutes loaded, and loading would stop there for ever, before the decoder can give its next picture.
     */
    val isStarved: Boolean get() = isHeld && picture.lacksInput

    /** From the loading, which may not take more. The decoder may still have pictures to show. */
    fun tellNoRoom() {
        if (!picture.isReady) noRoom = true
    }

    enum class Did { WAITED, JUMPED, WAITED_AND_JUMPED, WRONG_TIME }

    /**
     * The sound came [lateUs] after what it should have followed, at the beginning (of the film, or where it was moved
     * to) or in the middle: the picture ran [silentUs] of it in silence, and [jumpedUs] were passed over. [wrong]: the
     * sound's time was, by the next ones' or by the film's end; it was not waited for.
     */
    fun tell(lateUs: Long, atStart: Boolean, silentUs: Long, jumpedUs: Long, wrong: Boolean = false) {
        val sink = diagnostics()
        if (!sink.isOn) return
        val did = when {
            wrong -> Did.WRONG_TIME
            jumpedUs <= 0 -> Did.WAITED
            silentUs > LateSoundRenderer.TOLERANCE_US -> Did.WAITED_AND_JUMPED
            else -> Did.JUMPED
        }
        sink.event(
            DiagEvent.AUDIO_GAP, "lateMs" to lateUs / 1_000, "atStart" to atStart, "did" to Word(did.name),
            "silentMs" to silentUs / 1_000, "jumpedMs" to jumpedUs / 1_000,
        )
    }
}

/** The picture the screen waits for, as its renderer knows it: the next one out of the decoder. Playback thread. */
@OptIn(UnstableApi::class)
internal class NextPicture {
    /** The picture's renderer; none until it plays something. */
    var renderer: Renderer? = null

    /** When the picture kept for its time is due; [UNKNOWN] while the decoder has none out. */
    var dueUs = UNKNOWN

    val isThere: Boolean get() = renderer?.let { it.state != Renderer.STATE_DISABLED } == true

    /** When the next picture shows: [UNKNOWN], or [NEVER] without a picture, or once it is over. */
    fun nextUs(): Long {
        val playing = renderer?.takeIf { it.state != Renderer.STATE_DISABLED && !it.isEnded } ?: return NEVER
        return if (playing.isReady) dueUs else UNKNOWN
    }

    /** All that was loaded of it is read, and it is not over. */
    val lacksInput: Boolean get() = renderer?.let { it.state != Renderer.STATE_DISABLED && !it.isEnded && it.stream?.isReady != true } == true

    /** While it is not, the player is stopped. */
    val isReady: Boolean get() = renderer?.isReady == true

    companion object {
        const val UNKNOWN = Long.MIN_VALUE
        const val NEVER = Long.MAX_VALUE
    }
}

/** Media3's video renderer, which says which picture it waits to show. */
@OptIn(UnstableApi::class)
internal class WatchedVideoRenderer(builder: Builder, private val picture: NextPicture) : MediaCodecVideoRenderer(builder) {
    override fun onEnabled(joining: Boolean, mayRenderStartOfStream: Boolean) {
        picture.renderer = this
        super.onEnabled(joining, mayRenderStartOfStream)
    }

    override fun onPositionReset(positionUs: Long, joining: Boolean, sampleStreamIsResetToKeyFrame: Boolean) {
        picture.dueUs = NextPicture.UNKNOWN
        super.onPositionReset(positionUs, joining, sampleStreamIsResetToKeyFrame)
    }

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
        val shown = super.processOutputBuffer(
            positionUs, elapsedRealtimeUs, codec, buffer, bufferIndex, bufferFlags, sampleCount, bufferPresentationTimeUs,
            isDecodeOnlyBuffer, isLastBuffer, format,
        )
        picture.dueUs = if (shown) NextPicture.UNKNOWN else bufferPresentationTimeUs
        return shown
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
 * It waits only while there is a picture to show. When the picture has the gap too (a badly cut film, whose times jump),
 * its next one is known from its decoder ([NextPicture]): the clock goes at once to the first of the two, as Media3's
 * would, rather than leave the last picture still. A decoder with nothing out is no such gap: it is late, and the clock
 * must not run away from it.
 *
 * A sound's time may also be wrong:
 * - one stamped far ahead, and the next ones where they should be, is played where it comes in the file (left out when it
 *   is the first): waiting for it would silence those;
 * - one due after the film's end is not waited for once there is no picture left: the film ends there, without it. With
 *   pictures still to come, it is the end that is wrong: the film goes on, and its sound comes.
 *
 * Only for what goes wrong: a gap over [TOLERANCE_US], which Media3's output also takes for a break, in a film's own file,
 * Matroska or MP4. A transport stream's clock may jump, its picture with it. And only as far as the player loads: the
 * film still waits for its next sound to be loaded, so a silence longer than the buffer is not helped.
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

    /** Of the sound kept: how late it is, whether it is the first, what was passed over, and the film's end when it is due after it. */
    private var gapUs = 0L
    private var atStart = false
    private var jumpedUs = 0L
    private var endUs = NONE

    /** The film ended before its sound: what is left of it is left out. */
    private var isOver = false

    /** Where this clock led: the output, only just given its sound, still says an earlier time for a moment. */
    private var floorUs = NONE

    /** The last sound given to the output, and how long one lasts, from the two before it. */
    private var lastUs = NONE
    private var stepUs = UNKNOWN_STEP_US

    /** The time the last one had in the file, when it was wrong: it was given the one it should have ([lastUs]). */
    private var wrongUs = NONE

    private val peekedFormat = FormatHolder()
    private val peeked = DecoderInputBuffer.newNoDataInstance()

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
        if (!isDecodeOnlyBuffer && bufferPresentationTimeUs != lastUs && bufferPresentationTimeUs != wrongUs) {
            wrongUs = NONE
            if (dueUs == NONE) {
                val first = lastUs == NONE
                val gapUs = bufferPresentationTimeUs - if (first) positionUs else lastUs + stepUs
                // Several sounds at once: how long they last is not known.
                if (gapUs > TOLERANCE_US && sampleCount == 1) {
                    if (fills(format)) {
                        if (isOver && bufferPresentationTimeUs > filmEndUs() + TOLERANCE_US && isPictureOver()) return skip(codec, bufferIndex)
                        hold(positionUs, elapsedRealtimeUs, bufferPresentationTimeUs, gapUs, first)
                    } else {
                        late.tell(gapUs, first, silentUs = 0, jumpedUs = gapUs)
                    }
                } else if (!first && bufferPresentationTimeUs > lastUs) {
                    stepUs = bufferPresentationTimeUs - lastUs
                }
            }
            if (dueUs != NONE) {
                if (isStray()) {
                    val rightUs = lastUs + stepUs
                    stopWaiting()
                    if (atStart || stepUs == UNKNOWN_STEP_US) return skip(codec, bufferIndex)
                    wrongUs = bufferPresentationTimeUs
                    lastUs = rightUs
                } else if (endUs != NONE && nowUs() >= endUs && isPictureOver()) {
                    stopWaiting()
                    isOver = true
                    // What follows is the next film's.
                    lastUs = floorUs
                    return skip(codec, bufferIndex)
                } else {
                    if (nowUs() < dueUs) passOver()
                    if (nowUs() < dueUs) return false
                    giveSound()
                }
            }
            if (wrongUs != bufferPresentationTimeUs) lastUs = bufferPresentationTimeUs
            isOver = false
        }
        return super.processOutputBuffer(
            positionUs, elapsedRealtimeUs, codec, buffer, bufferIndex, bufferFlags, sampleCount,
            if (bufferPresentationTimeUs == wrongUs) lastUs else bufferPresentationTimeUs,
            isDecodeOnlyBuffer, isLastBuffer, format,
        )
    }

    private fun fills(format: Format): Boolean =
        late.film && !configuration.tunneling &&
            when (format.containerMimeType) {
                MimeTypes.VIDEO_MATROSKA, MimeTypes.VIDEO_WEBM, MimeTypes.VIDEO_MP4, MimeTypes.VIDEO_QUICK_TIME -> true
                else -> false
            }

    /** Of the film the sound is read from; none when it does not say. */
    private fun filmEndUs(): Long = streamEndPositionUs.let { if (it == C.TIME_UNSET) NextPicture.NEVER - TOLERANCE_US else streamOffsetUs + it }

    private fun isPictureOver(): Boolean = late.picture.nextUs() == NextPicture.NEVER

    /** In the middle, the output still plays what it has: at the pace of this clock, which takes over at once. */
    private fun hold(positionUs: Long, elapsedRealtimeUs: Long, untilUs: Long, gapUs: Long, first: Boolean) {
        dueUs = untilUs
        late.isHeld = true
        baseUs = positionUs
        sinceUs = if (state == STATE_STARTED) elapsedRealtimeUs else NONE
        this.gapUs = gapUs
        atStart = first
        jumpedUs = 0
        floorUs = NONE
        // A film already past the end it says says it wrong.
        val filmEndUs = filmEndUs()
        endUs = if (late.picture.isThere && untilUs > filmEndUs + TOLERANCE_US && positionUs < filmEndUs) filmEndUs else NONE
    }

    /** The next sound in the file comes well before the one kept: that one's time is wrong. */
    private fun isStray(): Boolean {
        val source = stream ?: return false
        peeked.clear()
        return when (source.readData(peekedFormat, peeked, SampleStream.FLAG_PEEK or SampleStream.FLAG_OMIT_SAMPLE_DATA)) {
            C.RESULT_BUFFER_READ -> !peeked.isEndOfStream && peeked.timeUs + streamOffsetUs < dueUs - TOLERANCE_US
            // Said once: as if the renderer had read it itself.
            C.RESULT_FORMAT_READ -> {
                onInputFormatChanged(peekedFormat)
                false
            }
            else -> false
        }
    }

    /** Nothing to hear and nothing new to see, or for too long: on to the next picture, or to the sound when it comes first. */
    private fun passOver() {
        val now = nowUs()
        // Past the end the film says, with pictures still to come, that end is wrong.
        val soundUs = if (endUs == NONE || now >= endUs) dueUs else endUs
        val nextUs = late.picture.nextUs()
        val toUs = when {
            // The player is stopped, this clock with it, and nothing more will be loaded as things are.
            late.noRoom -> soundUs
            // The sound before the hole is not over.
            sinceUs == NONE || now < dueUs - gapUs || nextUs == NextPicture.UNKNOWN -> return
            nextUs - now > STILL_US -> minOf(nextUs, soundUs)
            soundUs == dueUs && dueUs - now > (if (atStart) LONGEST_START_US else LONGEST_HOLE_US) -> dueUs
            else -> return
        }
        baseUs = toUs
        if (sinceUs != NONE) sinceUs = clock.elapsedRealtime() * 1_000
        jumpedUs += toUs - now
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

    private fun stopWaiting() {
        floorUs = nowUs()
        endSilence(wrong = true)
    }

    private fun skip(codec: MediaCodecAdapter?, bufferIndex: Int): Boolean {
        codec?.releaseOutputBuffer(bufferIndex, false)
        decoderCounters.skippedOutputBufferCount += 1
        output.handleDiscontinuity()
        return true
    }

    private fun endSilence(wrong: Boolean = false) {
        late.tell(gapUs, atStart, silentUs = (nowUs() - (dueUs - gapUs) - jumpedUs).coerceAtLeast(0), jumpedUs = jumpedUs, wrong = wrong)
        dueUs = NONE
        sinceUs = NONE
        late.isHeld = false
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
        isOver = false
        wrongUs = NONE
        lastUs = NONE
        stepUs = UNKNOWN_STEP_US
    }

    companion object {
        /** What Media3's output takes for a break in the sound; under it, an ordinary offset, left as it is. */
        const val TOLERANCE_US = 200_000L

        /** A picture that stays longer than this is a gap in the film's times, not its pace. */
        const val STILL_US = 1_000_000L

        /**
         * The longest silence waited for before a film's first sound (a commentary that starts late, a silent opening), and
         * in the middle of it. There, silences are written as sound: a track that stops for long is a damaged one, whose
         * sound a viewer misses more than the pictures, and its times are then the likeliest to be wrong too. Past them,
         * the film goes to the sound as it does with Media3.
         */
        const val LONGEST_START_US = 10 * 60_000_000L
        const val LONGEST_HOLE_US = 60_000_000L

        /** Longer than any one sound handed over: with one alone, no hole is seen that could be its own length. */
        private const val UNKNOWN_STEP_US = 2_000_000L

        private const val NONE = Long.MIN_VALUE
    }
}
