package com.markedoe.ondo.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.PlayerMessage
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererConfiguration
import androidx.media3.exoplayer.audio.AudioCapabilities
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.text.TextRenderer
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener

/**
 * How far the subtitles are moved, read by the player's text renderer at each of its turns: nothing is loaded or opened
 * again, and it holds for every subtitle track, text or picture, in the file or downloaded.
 */
@OptIn(UnstableApi::class)
class SubtitleShift {
    /** Positive: the subtitles show later. Written on the main thread, read on the playback one. */
    @Volatile
    var offsetUs = 0L
        private set

    /** The subtitles [ms] later from now on; [player] draws them again at once, paused too (it turns once a second then). */
    fun set(ms: Int, player: ExoPlayer?) {
        val us = ms * 1_000L
        if (us == offsetUs) return
        offsetUs = us
        // A message makes the player do a turn of work; there is nothing else in it.
        player?.createMessage(PlayerMessage.Target { _, _ -> })?.send()
    }
}

/** Media3's renderers, its text one moved by [shift], its audio one waiting in silence for a sound that is late ([LateSoundRenderer]), on a clock that holds ([SoundClock]). */
@OptIn(UnstableApi::class)
internal open class PlayerRenderersFactory(context: Context, private val shift: SubtitleShift, private val lateSound: LateSound) : DefaultRenderersFactory(context) {
    /**
     * Media3's own, built as its factory does with its own settings. Only those copied here: another setter called on this
     * factory for the picture (dynamic scheduling, late inputs dropped...) would be ignored, without a word.
     */
    override fun buildVideoRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        eventHandler: Handler,
        eventListener: VideoRendererEventListener,
        allowedVideoJoiningTimeMs: Long,
        out: ArrayList<Renderer>,
    ) {
        val builder = MediaCodecVideoRenderer.Builder(context)
            .setCodecAdapterFactory(codecAdapterFactory)
            .setMediaCodecSelector(mediaCodecSelector)
            .setAllowedJoiningTimeMs(allowedVideoJoiningTimeMs)
            .setEnableDecoderFallback(enableDecoderFallback)
            .setEventHandler(eventHandler)
            .setEventListener(eventListener)
            .setMaxDroppedFramesToNotify(MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY)
        out.add(WatchedVideoRenderer(builder, lateSound.picture))
    }

    /** Where the sound goes: Media3's own. */
    protected open fun soundOutputs(context: Context): AudioOutputProvider = AudioTrackAudioOutputProvider.Builder(context).build()

    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParams: Boolean): AudioSink {
        val outputs = soundOutputs(context)
        val sink = DefaultAudioSink.Builder(context)
            .setAudioOutputProvider(SoundClockProvider(outputs, lateSound.diagnostics))
            .setEnableFloatOutput(enableFloatOutput)
            .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
            .build()
        // Media3's sink tells them for its own outputs only, and its renderer sets the speakers of a decoder with them.
        return object : ForwardingAudioSink(sink) {
            override fun getAudioCapabilities(): AudioCapabilities? = (outputs as? AudioTrackAudioOutputProvider)?.audioCapabilities
        }
    }

    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>,
    ) {
        out.add(LateSoundRenderer(context, codecAdapterFactory, mediaCodecSelector, enableDecoderFallback, eventHandler, eventListener, audioSink, lateSound))
    }

    override fun buildTextRenderers(context: Context, output: TextOutput, outputLooper: Looper, extensionRendererMode: Int, out: ArrayList<Renderer>) {
        out.add(ShiftedTextRenderer.create(output, outputLooper, shift))
    }
}

/**
 * Media3's text renderer, told a position [SubtitleShift.offsetUs] before the video's: what it draws is what the stream
 * has for that time.
 *
 * - Subtitles earlier: it reads its stream further ahead, as far as the player has loaded it.
 * - Subtitles later: it reads less far, and the samples it already read are kept ([SubtitleSamples]) and given again
 *   when its time goes back, as it forgets those that are over.
 *
 * Playback thread.
 */
@OptIn(UnstableApi::class)
internal class ShiftedTextRenderer private constructor(
    private val text: Renderer,
    private val output: SteadyTextOutput,
    private val shift: SubtitleShift,
) : ForwardingRenderer(text) {
    private val samples = SubtitleSamples()

    /** The offset the text renderer's time has now. */
    private var appliedUs = 0L

    /** What the player adds to the stream's times. */
    private var streamOffsetUs = 0L

    /** Its time jumped: it reads all it needs in this turn, not one sample per turn. */
    private var catchUp = false

    override fun enable(
        configuration: RendererConfiguration,
        formats: Array<Format>,
        stream: SampleStream,
        positionUs: Long,
        joining: Boolean,
        mayRenderStartOfStream: Boolean,
        startPositionUs: Long,
        offsetUs: Long,
        mediaPeriodId: MediaSource.MediaPeriodId,
    ) {
        open(formats, stream, offsetUs)
        super.enable(configuration, formats, samples, positionUs, joining, mayRenderStartOfStream, startPositionUs, offsetUs, mediaPeriodId)
    }

    override fun replaceStream(formats: Array<Format>, stream: SampleStream, startPositionUs: Long, offsetUs: Long, mediaPeriodId: MediaSource.MediaPeriodId) {
        open(formats, stream, offsetUs)
        super.replaceStream(formats, samples, startPositionUs, offsetUs, mediaPeriodId)
    }

    private fun open(formats: Array<Format>, stream: SampleStream, offsetUs: Long) {
        // Subtitles read while loading are cues; captions in the picture (CEA-608) are read by a decoder with a memory.
        samples.open(stream, keeps = formats.firstOrNull()?.sampleMimeType == MimeTypes.APPLICATION_MEDIA3_CUES)
        streamOffsetUs = offsetUs
        appliedUs = shift.offsetUs
        catchUp = true
    }

    /** The player compares it with the stream it gave. */
    override fun getStream(): SampleStream? = samples.source

    override fun disable() {
        super.disable()
        samples.close()
    }

    override fun resetPosition(positionUs: Long, sampleStreamIsResetToKeyFrame: Boolean) {
        appliedUs = shift.offsetUs
        samples.sought(positionUs - streamOffsetUs)
        samples.giveAgain(positionUs - appliedUs - streamOffsetUs - LOOK_BACK_US)
        catchUp = true
        super.resetPosition(positionUs - appliedUs, sampleStreamIsResetToKeyFrame)
    }

    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
        val wantedUs = shift.offsetUs
        val goesBack = wantedUs > appliedUs
        if (wantedUs != appliedUs) catchUp = true
        appliedUs = wantedUs
        val timeUs = positionUs - appliedUs
        if (goesBack && samples.keeps) {
            // What it forgot is read again. It clears the screen first: the line on screen would blink at each step.
            output.hold()
            samples.giveAgain(timeUs - streamOffsetUs - LOOK_BACK_US)
            super.resetPosition(timeUs, true)
            read(timeUs, elapsedRealtimeUs)
            output.release()
        } else {
            read(timeUs, elapsedRealtimeUs)
        }
    }

    private fun read(timeUs: Long, elapsedRealtimeUs: Long) {
        var left = if (catchUp) MAX_READS else 1
        catchUp = false
        do {
            val before = samples.moves
            super.render(timeUs, elapsedRealtimeUs)
        } while (--left > 0 && samples.moves != before)
    }

    override fun getDurationToProgressUs(positionUs: Long, elapsedRealtimeUs: Long): Long =
        super.getDurationToProgressUs(positionUs - appliedUs, elapsedRealtimeUs)

    /**
     * The film ends with its picture and sound, whatever the subtitles have left (moved later, they have some). Not ready
     * is a stream that cannot be read: that is said as before.
     */
    override fun isEnded(): Boolean = super.isEnded() || super.isReady()

    companion object {
        /** A line shorter than this that is on screen at the time gone back to is found again. */
        private const val LOOK_BACK_US = 10_000_000L

        /** Samples read in one turn at most, after a jump. */
        private const val MAX_READS = 200

        fun create(output: TextOutput, looper: Looper, shift: SubtitleShift): ShiftedTextRenderer {
            val steady = SteadyTextOutput(output, Handler(looper))
            return ShiftedTextRenderer(TextRenderer(steady, looper), steady, shift)
        }
    }
}

/**
 * The text renderer's stream: [source], and the samples of the last minutes read from it, given again when the
 * renderer's time goes back over them. Times are the stream's own.
 */
@OptIn(UnstableApi::class)
internal class SubtitleSamples : SampleStream {
    private class Sample(val timeUs: Long, val data: ByteArray)

    var source: SampleStream? = null
        private set

    /** Whether samples are kept (subtitles as cues). */
    var keeps = false
        private set

    /** Counts the samples given or passed over. */
    var moves = 0L
        private set

    /** By time. */
    private val kept = ArrayDeque<Sample>()
    private var keptBytes = 0L
    private val again = ArrayDeque<Sample>()

    /** Up to here (excluded), everything the source has was seen, from the first sample kept. */
    private var seenToUs = Long.MIN_VALUE

    fun open(stream: SampleStream, keeps: Boolean) {
        close()
        source = stream
        this.keeps = keeps
    }

    fun close() {
        source = null
        kept.clear()
        keptBytes = 0
        again.clear()
        seenToUs = Long.MIN_VALUE
    }

    /** The source was moved to [positionUs]: it gives what comes from there; what is kept before stays, if nothing is missing between. */
    fun sought(positionUs: Long) {
        again.clear()
        if (positionUs > seenToUs) kept.clear() else while (kept.isNotEmpty() && kept.last().timeUs >= positionUs) kept.removeLast()
        keptBytes = kept.sumOf { it.data.size.toLong() }
        seenToUs = positionUs
    }

    /** The samples kept from [fromUs] are given again before the source's next, with the one before: it may still show. */
    fun giveAgain(fromUs: Long) {
        again.clear()
        val first = kept.indexOfFirst { it.timeUs >= fromUs }.let { if (it < 0) kept.size else it }
        for (index in (first - 1).coerceAtLeast(0) until kept.size) again.addLast(kept[index])
    }

    override fun readData(formatHolder: FormatHolder, buffer: DecoderInputBuffer, readFlags: Int): Int {
        val peeks = readFlags and SampleStream.FLAG_PEEK != 0
        val withData = readFlags and SampleStream.FLAG_OMIT_SAMPLE_DATA == 0
        val next = if (readFlags and SampleStream.FLAG_REQUIRE_FORMAT != 0) null else again.firstOrNull()
        if (next != null) {
            buffer.setFlags(C.BUFFER_FLAG_KEY_FRAME)
            buffer.timeUs = next.timeUs
            if (withData) {
                buffer.ensureSpaceForWrite(next.data.size)
                buffer.data!!.put(next.data)
            }
            if (!peeks) {
                again.removeFirst()
                moves++
            }
            return C.RESULT_BUFFER_READ
        }
        val result = source?.readData(formatHolder, buffer, readFlags) ?: return C.RESULT_NOTHING_READ
        if (!keeps || result != C.RESULT_BUFFER_READ) return result
        if (buffer.isEndOfStream) {
            seenToUs = Long.MAX_VALUE
            return result
        }
        seenToUs = maxOf(seenToUs, buffer.timeUs)
        if (peeks || !withData) return result
        moves++
        val data = buffer.data ?: return result
        val copy = data.duplicate()
        copy.flip()
        val bytes = ByteArray(copy.remaining())
        copy.get(bytes)
        if (keep(Sample(buffer.timeUs, bytes))) return result
        // The source starts a little before where it was moved to: this one was given already, and would show twice.
        buffer.clear()
        return C.RESULT_NOTHING_READ
    }

    /** False when it is kept already. */
    private fun keep(sample: Sample): Boolean {
        var index = kept.size
        while (index > 0 && kept[index - 1].timeUs >= sample.timeUs) {
            index--
            if (kept[index].timeUs == sample.timeUs && kept[index].data.contentEquals(sample.data)) return false
        }
        while (index < kept.size && kept[index].timeUs == sample.timeUs) index++
        kept.add(index, sample)
        keptBytes += sample.data.size
        while (kept.size > 1 && (keptBytes > MAX_BYTES || kept.first().timeUs < sample.timeUs - KEEP_US)) keptBytes -= kept.removeFirst().data.size
        return true
    }

    override fun isReady(): Boolean = again.isNotEmpty() || source?.isReady == true

    override fun maybeThrowError() {
        source?.maybeThrowError()
    }

    override fun skipData(positionUs: Long): Int = source?.skipData(positionUs) ?: 0

    override fun getFlags(): Int = source?.flags ?: 0

    companion object {
        /** From the furthest sample read (a minute ahead at most) back to the furthest time shown (a minute behind). */
        const val KEEP_US = 150_000_000L

        /** Picture subtitles are heavy: the oldest go first. */
        const val MAX_BYTES = 8L * 1024 * 1024
    }
}

/**
 * [output], which can be held: what comes meanwhile is passed on at the end only, the last of it. The holding goes
 * through the renderer's own looper, in the order of what it sends there.
 */
@OptIn(UnstableApi::class)
internal class SteadyTextOutput(private val output: TextOutput, private val handler: Handler) : TextOutput {
    private var held = false
    private var last: CueGroup? = null

    fun hold() {
        handler.post { held = true }
    }

    fun release() {
        handler.post {
            held = false
            last?.let(::pass)
            last = null
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onCues(cues: List<Cue>) = Unit

    override fun onCues(cueGroup: CueGroup) {
        if (held) last = cueGroup else pass(cueGroup)
    }

    /** Both of Media3's calls, as its renderer makes them. */
    @Suppress("DEPRECATION")
    private fun pass(cueGroup: CueGroup) {
        output.onCues(cueGroup.cues)
        output.onCues(cueGroup)
    }
}
