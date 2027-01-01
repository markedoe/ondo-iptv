package com.markedoe.ondo.player

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.AudioDeviceInfo
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaCrypto
import android.media.MediaFormat
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.core.view.children
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.BaseRenderer
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.AudioTrackAudioOutput
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.Allocation
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ApplicationProvider
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.OndoApplication
import com.markedoe.ondo.diagnostics.DiagEvent
import com.markedoe.ondo.diagnostics.DiagnosticsSink
import com.markedoe.ondo.diagnostics.Word
import java.nio.ByteBuffer
import java.time.Duration
import java.util.Collections
import kotlin.math.abs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.MediaCodecInfoBuilder
import org.robolectric.shadows.ShadowMediaCodec
import org.robolectric.shadows.ShadowMediaCodecList

/**
 * Films whose sound starts late, or has a hole, played by the real player, its real audio renderer and audio sink, over
 * an audio output that plays in the test's time. Made for this test with ffmpeg (a test pattern at 23.976, a tone):
 * - `sound-late*` from 10 s (E-AC-3 5.1, AC-3, DTS, TrueHD, AAC, PCM), `long-late.mkv` from 73 s;
 * - `sound-hole.mkv` without sound from 2 to 12 s, `long-hole.mkv` from 3 to 73 s, `sound-whole.mkv` with all of it;
 * - `gap-both*`, whose times jump by 5 minutes at 4 s in the picture and the sound (one of them by 3 s more), `late-both.mkv`;
 * - `stray-*`, one sound stamped too far; `sound-past-end.mkv`, 8 s long, its sound stamped 504 s from 4 s on.
 */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
class LateSoundTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    /** A sound given to the output: its time, its bytes, and when it came out. */
    private class Sound(val timeUs: Long, val hash: Int, val startUs: Long) {
        var heardAtMs = -1L
    }

    /** An audio output with room for [ROOM_US], that takes [OPENING_MS] to open and then plays as time goes. */
    private class Output(private val config: AudioOutputProvider.OutputConfig, private val pcmFrameBytes: Int, val sounds: MutableList<Sound>, val calls: MutableList<String>) : AudioOutput {
        private var speed = PlaybackParameters.DEFAULT
        private var playing = false
        private var readyAtMs = Long.MAX_VALUE
        private var writtenFrames = 0L
        private var writtenUs = 0L
        private var playedUs = 0L
        private var tickMs = 0L
        private val pending = ArrayDeque<Sound>()

        private fun tick() {
            val now = SystemClock.elapsedRealtime()
            if (playing && writtenUs > 0) {
                if (readyAtMs == Long.MAX_VALUE) readyAtMs = now + OPENING_MS
                val from = maxOf(tickMs, readyAtMs)
                if (now > from) playedUs = minOf(writtenUs, playedUs + (now - from) * 1_000)
                while (pending.isNotEmpty() && now >= readyAtMs && pending.first().startUs <= playedUs) {
                    val sound = pending.removeFirst()
                    sound.heardAtMs = now - (playedUs - sound.startUs) / 1_000
                }
            }
            tickMs = now
        }

        private fun framesOf(buffer: ByteBuffer, units: Int): Int =
            if (pcmFrameBytes > 0) buffer.remaining() / pcmFrameBytes else units * framesIn(config.encoding)

        override fun play() {
            tick()
            playing = true
            calls += "play"
        }

        override fun pause() {
            tick()
            playing = false
            calls += "pause"
        }

        override fun write(buffer: ByteBuffer, encodedAccessUnitCount: Int, presentationTimeUs: Long): Boolean {
            tick()
            if (writtenUs - playedUs >= ROOM_US) return false
            val sound = Sound(presentationTimeUs, buffer.duplicate().let { copy -> ByteArray(copy.remaining()).also(copy::get).contentHashCode() }, writtenUs)
            writtenFrames += framesOf(buffer, encodedAccessUnitCount)
            writtenUs = Util.sampleCountToDurationUs(writtenFrames, config.sampleRate)
            buffer.position(buffer.limit())
            sounds += sound
            pending += sound
            return true
        }

        override fun getPositionUs(): Long {
            tick()
            return playedUs
        }

        override fun flush() = pending.clear()
        override fun stop() = Unit
        override fun release() = Unit
        override fun setVolume(volume: Float) = Unit
        override fun isOffloadedPlayback() = false
        override fun getAudioSessionId() = 1
        override fun getSampleRate() = config.sampleRate
        override fun getBufferSizeInFrames() = ROOM_US * config.sampleRate / 1_000_000
        override fun getPlaybackParameters() = speed
        override fun isStalled() = false
        override fun addListener(listener: AudioOutput.Listener) = Unit
        override fun removeListener(listener: AudioOutput.Listener) = Unit
        override fun setPlaybackParameters(playbackParams: PlaybackParameters) {
            speed = playbackParams
        }
        override fun setOffloadDelayPadding(delayInFrames: Int, paddingInFrames: Int) = Unit
        override fun setOffloadEndOfStream() = Unit
        override fun attachAuxEffect(effectId: Int) = Unit
        override fun setAuxEffectSendLevel(level: Float) = Unit
        override fun setPreferredDevice(preferredDevice: AudioDeviceInfo?) = Unit
    }

    /** An amplifier that takes everything as it is, or a screen that takes decoded sound only. [stale]: Media3's own output, over a device that still tells the count of before a jump. */
    private class Amplifier(val sounds: MutableList<Sound>, val calls: MutableList<String>, private val decoded: Boolean, private val stale: Boolean) : AudioOutputProvider {
        private var device: SoundDevice? = null

        /** The time of the sound the sink is given, which the device is not told. */
        var timeUs = 0L

        private fun kept(config: AudioOutputProvider.OutputConfig): AudioOutput {
            val given = mutableListOf<Sound>()
            val next = SoundDevice(
                staleUs = device?.heardUs ?: 0,
                written = { bytes, startUs -> Sound(timeUs, bytes.contentHashCode(), startUs).also { given += it; sounds += it } },
                heard = { startUs, atMs -> given.first { it.startUs == startUs }.heardAtMs = atMs },
            )
            device = next
            return AudioTrackAudioOutput(next, config, null, SoundTestClock)
        }

        private var pcmFrameBytes = 0

        override fun getFormatSupport(formatConfig: AudioOutputProvider.FormatConfig): AudioOutputProvider.FormatSupport =
            if (decoded && formatConfig.format.sampleMimeType != MimeTypes.AUDIO_RAW) {
                AudioOutputProvider.FormatSupport.UNSUPPORTED
            } else {
                AudioOutputProvider.FormatSupport.Builder().setFormatSupportLevel(AudioOutputProvider.FORMAT_SUPPORTED_DIRECTLY).build()
            }

        override fun getOutputConfig(formatConfig: AudioOutputProvider.FormatConfig): AudioOutputProvider.OutputConfig {
            val format = formatConfig.format
            val pcm = format.sampleMimeType == MimeTypes.AUDIO_RAW
            pcmFrameBytes = if (pcm) 2 * format.channelCount else 0
            return AudioOutputProvider.OutputConfig.Builder()
                .setEncoding(if (pcm) format.pcmEncoding else MimeTypes.getEncoding(requireNotNull(format.sampleMimeType), format.codecs))
                .setSampleRate(format.sampleRate).setChannelMask(12).setBufferSize(64_000).build()
        }

        override fun getAudioOutput(config: AudioOutputProvider.OutputConfig): AudioOutput = if (stale) kept(config) else Output(config, pcmFrameBytes, sounds, calls)
        override fun addListener(listener: AudioOutputProvider.Listener) = Unit
        override fun removeListener(listener: AudioOutputProvider.Listener) = Unit
        override fun release() = Unit
    }

    /** A picture: its time, and when it showed (or was thrown away, [late]). */
    private class Picture(val timeUs: Long, val atMs: Long, val late: Boolean)

    /** Shows each picture when it is due, and throws away those over 30 ms late, as Media3's. */
    private class Screen(val pictures: MutableList<Picture>, val turns: MutableList<Pair<Long, Long>>, private val next: NextPicture) : BaseRenderer(C.TRACK_TYPE_VIDEO) {
        private val buffer = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL)
        private var held = false
        private var first = true

        /** In the order of the file, a picture comes before the ones it is made from: here, in the order they show. */
        private val order = sortedSetOf<Long>()

        override fun getName() = "Screen"
        override fun supportsFormat(format: Format) =
            RendererCapabilities.create(if (MimeTypes.isVideo(format.sampleMimeType)) C.FORMAT_HANDLED else C.FORMAT_UNSUPPORTED_TYPE)
        override fun isReady() = order.size > REORDER || hasReadStreamToEnd()
        override fun isEnded() = hasReadStreamToEnd() && order.isEmpty()

        override fun onPositionReset(positionUs: Long, joining: Boolean, sampleStreamIsResetToKeyFrame: Boolean) {
            order.clear()
            first = true
            next.renderer = this
            next.dueUs = NextPicture.UNKNOWN
        }

        override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
            val now = SystemClock.elapsedRealtime()
            if (state == STATE_STARTED) turns += now to positionUs - streamOffsetUs
            while (true) {
                while (order.size <= REORDER && !hasReadStreamToEnd()) {
                    buffer.clear()
                    if (readSource(formatHolder, buffer, 0) != C.RESULT_BUFFER_READ) {
                        if (hasReadStreamToEnd() || !isSourceReady) break else continue
                    }
                    if (!buffer.isEndOfStream && buffer.timeUs >= lastResetPositionUs) order += buffer.timeUs
                }
                if (order.size <= REORDER && !hasReadStreamToEnd()) return
                val next = order.firstOrNull() ?: return
                this.next.dueUs = next
                if (!first && (state != STATE_STARTED || next > positionUs)) return
                order.remove(next)
                this.next.dueUs = NextPicture.UNKNOWN
                pictures += Picture(next - streamOffsetUs, now, !first && positionUs - next > 30_000)
                first = false
            }
        }
    }

    private class Told(val fields: Map<String, Any?>)

    private val opened = mutableListOf<AutoCloseable>()

    @After
    fun close() {
        opened.asReversed().forEach(AutoCloseable::close)
        ShadowMediaCodec.clearCodecs()
        ShadowMediaCodecList.reset()
    }

    /** A decoder for each kind, which gives as much sound as there is in what it takes, silent, and pictures as they come. */
    private fun decoders(mime: String, secure: Boolean, tunneling: Boolean): List<MediaCodecInfo> {
        val name = "decoder.$mime"
        val size = 256 * 1024
        val frames = if (mime == MimeTypes.AUDIO_AAC) 1_024 else 1_536
        var channels = 0
        ShadowMediaCodec.addDecoder(
            name,
            ShadowMediaCodec.CodecConfig(
                size, size,
                object : ShadowMediaCodec.CodecConfig.Codec {
                    override fun process(given: ByteBuffer, out: ByteBuffer) {
                        out.put(ByteArray(frames * 2 * channels))
                    }

                    override fun onConfigured(format: MediaFormat, surface: Surface?, crypto: MediaCrypto?, flags: Int) {
                        channels = if (MimeTypes.isAudio(mime)) format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 0
                    }
                },
            ),
        )
        val format = if (MimeTypes.isAudio(mime)) MediaFormat.createAudioFormat(mime, 48_000, 6) else MediaFormat.createVideoFormat(mime, 1_920, 1_080)
        val capabilities = MediaCodecInfoBuilder.CodecCapabilitiesBuilder.newBuilder().setMediaFormat(format)
            .setProfileLevels(arrayOf(CodecProfileLevel().apply { profile = CodecProfileLevel.AVCProfileHigh; level = CodecProfileLevel.AVCLevel51 }))
            .apply { if (!MimeTypes.isAudio(mime)) setColorFormats(intArrayOf(android.media.MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)) }
            .build()
        // Android's own loudness control looks for it there.
        ShadowMediaCodecList.reset()
        ShadowMediaCodecList.addCodec(MediaCodecInfoBuilder.newBuilder().setName(name).setCapabilities(capabilities).build())
        return listOf(MediaCodecInfo.newInstance(name, mime, mime, capabilities, false, true, false, false, false))
    }

    private inner class Playing(
        name: String,
        private val media3Alone: Boolean = false,
        film: Boolean = true,
        private val decoded: Boolean = false,
        private val decodedPicture: Boolean = false,
        /** What the file says it lasts, when it is wrong. */
        saysItLastsMs: Double? = null,
        /** The app's own buffer, asked after each sample rather than at each megabyte: a real film's is far more. */
        private val room: BufferRoom? = null,
        private val stale: Boolean = false,
        vararg next: String,
    ) {
        val sounds: MutableList<Sound> = Collections.synchronizedList(mutableListOf())
        val calls: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val pictures: MutableList<Picture> = Collections.synchronizedList(mutableListOf())
        val turns: MutableList<Pair<Long, Long>> = Collections.synchronizedList(mutableListOf())
        val told: MutableList<Told> = Collections.synchronizedList(mutableListOf())
        val clock: MutableList<Pair<DiagEvent, Map<String, Any?>>> = Collections.synchronizedList(mutableListOf())
        val states = mutableListOf<Int>()

        /** When it plays: its first picture shows before, as soon as it is loaded. */
        val startedAtMs get() = turns.first().first
        private val late = LateSound {
            object : DiagnosticsSink {
                override val isOn = true
                override fun event(type: DiagEvent, vararg fields: Pair<String, Any?>) {
                    when (type) {
                        DiagEvent.AUDIO_GAP -> told += Told(fields.toMap())
                        DiagEvent.AUDIO_CLOCK, DiagEvent.AUDIO_STALE_COUNT -> clock += type to fields.toMap()
                        else -> error("$type")
                    }
                }
            }
        }.also { it.film = film }
        private val context: Context = ApplicationProvider.getApplicationContext()
        private val amplifier = Amplifier(sounds, calls, decoded, stale)
        private fun timed(sink: AudioSink): AudioSink = object : ForwardingAudioSink(sink) {
            override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
                amplifier.timeUs = presentationTimeUs
                return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
            }
        }
        private val factory: DefaultRenderersFactory = if (media3Alone) {
            object : DefaultRenderersFactory(context) {
                override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParams: Boolean): AudioSink = timed(DefaultAudioSink.Builder(context).setAudioOutputProvider(amplifier).build())
                override fun buildVideoRenderers(context: Context, mode: Int, selector: MediaCodecSelector, fallback: Boolean, handler: Handler, listener: VideoRendererEventListener, joiningMs: Long, out: ArrayList<Renderer>) {
                    out += Screen(pictures, turns, late.picture)
                }
            }
        } else {
            object : PlayerRenderersFactory(context, SubtitleShift(), late) {
                override fun soundOutputs(context: Context): AudioOutputProvider = amplifier
                override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParams: Boolean) =
                    timed(super.buildAudioSink(context, enableFloatOutput, enableAudioOutputPlaybackParams))
                override fun buildVideoRenderers(context: Context, mode: Int, selector: MediaCodecSelector, fallback: Boolean, handler: Handler, listener: VideoRendererEventListener, joiningMs: Long, out: ArrayList<Renderer>) {
                    if (decodedPicture) super.buildVideoRenderers(context, mode, selector, fallback, handler, listener, joiningMs, out) else out += Screen(pictures, turns, late.picture)
                }
            }
        }
        val player: ExoPlayer = ExoPlayer.Builder(context, factory.setMediaCodecSelector(::decoders).forceDisableMediaCodecAsynchronousQueueing())
            .apply { if (stale) setClock(SoundTestClock) }
            .apply { if (room != null) setLoadControl(playerLoadControl(bufferSeconds = 0, isLive = false, room = room, lateSound = late.takeUnless { media3Alone }) {}) }
            .build().also { opened += AutoCloseable(it::release) }

        init {
            if (decodedPicture) {
                player.setVideoSurface(Surface(SurfaceTexture(0)).also { opened += AutoCloseable(it::release) })
                player.setVideoFrameMetadataListener { timeUs, releaseNs, _, _ -> pictures += Picture(timeUs, SystemClock.elapsedRealtime() + (releaseNs - Clock.DEFAULT.nanoTime()) / 1_000_000, late = false) }
            }
            player.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    states += playbackState
                }
            })
            for (file in listOf(name, *next)) {
                val bytes = requireNotNull(LateSoundTest::class.java.getResourceAsStream("/media/$file")).readBytes()
                // Matroska's Duration: its id, its length (8), a number of milliseconds.
                if (saysItLastsMs != null) ByteBuffer.wrap(bytes).putDouble(bytes.indices.first { bytes[it] == 0x44.toByte() && bytes[it + 1] == 0x89.toByte() && bytes[it + 2] == 0x88.toByte() } + 3, saysItLastsMs)
                val files = ProgressiveMediaSource.Factory(DataSource.Factory { ByteArrayDataSource(bytes) })
                if (room != null) files.setContinueLoadingCheckIntervalBytes(1)
                player.addMediaSource(files.createMediaSource(MediaItem.fromUri(Uri.parse("file:///$file"))))
            }
        }

        fun run(ms: Long) = until("$ms ms", SystemClock.elapsedRealtime() + ms) { false }

        fun until(what: String, endMs: Long = Long.MAX_VALUE, holds: () -> Boolean) {
            val limit = System.currentTimeMillis() + 60_000
            while (!holds() && SystemClock.elapsedRealtime() < endMs) {
                assertNull("$what: ${player.playerError?.cause}", player.playerError)
                assertTrue("never: $what, media3Alone $media3Alone, at ${player.currentPosition}, $states, loading ${player.isLoading}, next picture ${late.picture.dueUs}, ${sounds.size} sounds, ${pictures.size} pictures", System.currentTimeMillis() < limit)
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(5))
                // The player's turn at this time is over before the next.
                shadowOf(player.playbackLooper).idle()
                // The loading runs in real time, this clock does not.
                if (room != null && player.isLoading) Thread.sleep(1)
            }
        }

        /** Loaded, then from its start to its end. */
        fun whole() = apply {
            load()
            // Where the clock is when it is started.
            turns += SystemClock.elapsedRealtime() to 0L
            player.play()
            toTheEnd()
        }

        fun load(startMs: Long = 0) = apply {
            player.seekTo(startMs)
            player.prepare()
            until("loaded") { player.playbackState == Player.STATE_READY && !player.isLoading }
        }

        fun toTheEnd() = until("the end") { player.playbackState == Player.STATE_ENDED }

        val dropped get() = if (decodedPicture) requireNotNull(player.videoDecoderCounters).droppedBufferCount else pictures.count(Picture::late)

        /** The longest step of the player's clock from a turn to the next, beyond the time that went by. */
        fun jumpMs(speed: Float = 1f) = turns.zipWithNext { a, b -> (b.second - a.second) / 1_000 - ((b.first - a.first) * speed).toLong() }.max()

        /** How far each sound was heard from the picture of its time, at the most. */
        fun apartMs(): Long {
            val shown = pictures.toList()
            return sounds.filter { it.heardAtMs >= 0 }.maxOf { sound ->
                val timeUs = sound.timeUs - OFFSET_US
                val nearest = shown.minBy { abs(it.timeUs - timeUs) }
                abs(sound.heardAtMs - maxOf(nearest.atMs, startedAtMs) - (timeUs - nearest.timeUs) / 1_000)
            }
        }
    }

    private fun assertRunsAndIsInSync(name: String, playing: Playing) {
        assertEquals("$name: pictures thrown away", 0, playing.dropped)
        assertTrue("$name: the clock jumped ${playing.jumpMs()} ms, ${playing.turns.zipWithNext().maxBy { (a, b) -> b.second - a.second - (b.first - a.first) * 1_000 }}", playing.jumpMs() <= 20)
        assertTrue("$name: sound and picture ${playing.apartMs()} ms apart", playing.apartMs() <= 60)
    }

    /** The cause: when a newer Media3 no longer does it, this fails, and [LateSoundRenderer] can go. */
    @Test
    fun media3AloneJumpsToTheSound() {
        val late = Playing("sound-late.mkv", media3Alone = true).whole()
        assertTrue("${late.jumpMs()} ms", late.jumpMs() > 9_500)
        assertTrue("${late.dropped} pictures thrown away", late.dropped > 230)
        val hole = Playing("sound-hole.mkv", media3Alone = true).whole()
        assertTrue("${hole.jumpMs()} ms", hole.jumpMs() > 9_500)
        assertTrue("${hole.dropped} pictures thrown away", hole.dropped > 230)
    }

    @Test
    fun aFilmWhoseSoundStartsLatePlaysItsBeginningInSilence() {
        for (name in listOf("sound-late.mkv", "sound-late.mp4", "sound-late-ac3.mkv", "sound-late-dts.mkv", "sound-late-truehd.mkv", "sound-late-pcm.mkv")) {
            val playing = Playing(name).whole()
            assertRunsAndIsInSync(name, playing)
            assertEquals("$name: never waits once it plays", listOf(Player.STATE_BUFFERING, Player.STATE_READY, Player.STATE_ENDED), playing.states)
            val told = playing.told.single().fields
            assertTrue("$name: $told", told["lateMs"] as Long in 9_950..10_000 && told["atStart"] == true && told["did"] == Word("WAITED"))
            assertEquals(name, told["lateMs"], told["silentMs"])
        }
    }

    @Test
    fun aHoleInTheMiddleIsSilence() {
        val playing = Playing("sound-hole.mkv").whole()
        assertRunsAndIsInSync("hole", playing)
        assertEquals(listOf(Player.STATE_BUFFERING, Player.STATE_READY, Player.STATE_ENDED), playing.states)
        val told = playing.told.single().fields
        assertTrue("$told", told["lateMs"] as Long in 9_950..10_050 && told["did"] == Word("WAITED") && told["atStart"] == false && told["silentMs"] as Long in 9_950..10_300)
    }

    @Test
    fun aJumpIntoAPlaceWithoutSoundPlaysFromThere() {
        for (name in listOf("sound-late.mkv", "sound-hole.mkv")) {
            val playing = Playing(name).load()
            playing.player.play()
            playing.run(1_000)
            playing.player.seekTo(6_000)
            playing.turns.clear()
            playing.pictures.clear()
            playing.sounds.clear()
            playing.until("there") { playing.turns.isNotEmpty() }
            assertTrue("$name: ${playing.turns.first()}", abs(playing.turns.first().second - 6_000_000) < 20_000)
            playing.toTheEnd()
            assertRunsAndIsInSync(name, playing)
            // And back to where there is sound, or none.
            playing.player.seekTo(0)
            playing.turns.clear()
            playing.pictures.clear()
            playing.sounds.clear()
            playing.toTheEndAgain()
            assertRunsAndIsInSync(name, playing)
        }
    }

    /** A device that still tells the count of before the jump: where there is sound from the start, and where it waits for it. */
    @Test
    fun aJumpOnADeviceThatKeepsItsCountRunsToo() {
        fun jumped(name: String, toMs: Long, media3Alone: Boolean = false) = Playing(name, media3Alone, stale = true).load().apply {
            player.play()
            toTheEnd()
            player.seekTo(toMs)
            turns.clear()
            pictures.clear()
            sounds.clear()
            clock.clear()
            if (media3Alone) until("pictures thrown away") { dropped > 0 } else toTheEndAgain()
        }
        // The cause.
        jumped("sound-whole.mkv", 1_000, media3Alone = true)
        for ((name, toMs) in listOf("sound-whole.mkv" to 1_000L, "sound-hole.mkv" to 0L, "sound-hole.mkv" to 6_000L, "sound-late.mkv" to 5_000L)) {
            val playing = jumped(name, toMs)
            assertRunsAndIsInSync("$name from $toMs", playing)
            assertEquals("$name from $toMs: one output", 1, playing.clock.count { it.first == DiagEvent.AUDIO_CLOCK })
            val told = playing.clock.first { it.first == DiagEvent.AUDIO_CLOCK }.second
            assertEquals("$name from $toMs: $told", true, told["stale"])
            assertEquals("$name from $toMs: $told", told["beforeMs"], told["countMs"])
        }
    }

    private fun Playing.toTheEndAgain() {
        until("started again") { player.playbackState == Player.STATE_READY }
        toTheEnd()
    }

    @Test
    fun aPauseInTheSilenceStaysWhereItIs() {
        for (name in listOf("sound-late.mkv", "sound-hole.mkv")) {
            val playing = Playing(name).load()
            playing.player.play()
            playing.run(5_000)
            playing.player.pause()
            playing.run(50)
            val at = playing.player.currentPosition
            assertTrue("$name: $at", at in 4_700..5_100)
            playing.run(20_000)
            assertEquals(name, at, playing.player.currentPosition)
            assertEquals(name, Player.STATE_READY, playing.player.playbackState)
            val turns = playing.turns.size
            playing.player.play()
            playing.run(20)
            assertTrue(name, playing.turns[turns].second / 1_000 - at in 0..20)
            playing.toTheEnd()
            assertEquals(name, 0, playing.dropped)
            // The pictures after the pause only: one showed before it, its sound after.
            val resumedAt = playing.turns[turns].first
            playing.pictures.removeAll { it.atMs < resumedAt }
            playing.sounds.removeAll { it.heardAtMs < resumedAt }
            assertTrue("$name: ${playing.apartMs()}", playing.apartMs() <= 60)
        }
    }

    @Test
    fun theSpeedHoldsInTheSilence() {
        val playing = Playing("sound-late-pcm.mkv").load()
        playing.player.setPlaybackSpeed(2f)
        playing.player.play()
        playing.run(2_000)
        assertTrue("${playing.player.currentPosition}", playing.player.currentPosition in 3_900..4_100)
        playing.player.setPlaybackSpeed(1f)
        playing.run(1_000)
        assertTrue("${playing.player.currentPosition}", playing.player.currentPosition in 4_900..5_200)
        playing.player.setPlaybackSpeed(2f)
        playing.toTheEnd()
// The sound's own part is Media3's, which follows a changed speed to a picture or two.
        assertEquals(0, playing.pictures.count { it.late && it.timeUs < 10_200_000 })
        playing.turns.removeAll { it.second > 10_200_000 }
        assertTrue("${playing.jumpMs(2f)}", playing.jumpMs(2f) <= 20)
    }

    /** As the app does for a sound that never comes, and a choice in the Audio panel. */
    @Test
    fun theSoundTurnedOffAndOnInTheSilenceChangesNothing() {
        val playing = Playing("sound-late.mkv").load()
        fun sound(on: Boolean) {
            playing.player.trackSelectionParameters = playing.player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, !on).build()
        }
        playing.player.play()
        playing.run(3_000)
        sound(false)
        playing.run(2_000)
        assertTrue("${playing.player.currentPosition}", playing.player.currentPosition in 4_900..5_050)
        sound(true)
        playing.toTheEnd()
        assertTrue("${playing.jumpMs()}", playing.jumpMs() <= 20)
        assertEquals(0, playing.dropped)
        assertTrue("${playing.apartMs()}", playing.apartMs() <= 60)
        assertEquals("each silence is told", 2, playing.told.size)
    }

    /** The same film follows: each has its own silence, without a jump or a stop between them. */
    @Test
    fun theNextEpisodeHasItsOwnSilence() {
        val playing = Playing("sound-late.mkv", next = arrayOf("sound-late.mkv"))
        playing.load()
        playing.player.play()
        playing.until("the next") { playing.player.currentMediaItemIndex == 1 }
        playing.run(5_000)
        assertTrue("${playing.player.currentPosition}", playing.player.currentPosition in 4_800..5_200)
        playing.toTheEnd()
        assertEquals(0, playing.dropped)
        assertEquals(2, playing.told.size)
    }

    /** Byte for byte, at the same times, with the same calls to the output. */
    @Test
    fun anOrdinaryFilmIsUnchanged() {
        val media3 = Playing("sound-whole.mkv", media3Alone = true).whole()
        val ours = Playing("sound-whole.mkv").whole()
        assertTrue(media3.sounds.size > 400)
        assertEquals(media3.sounds.map { it.timeUs to it.hash }, ours.sounds.map { it.timeUs to it.hash })
        assertEquals(media3.calls, ours.calls)
        assertSameClock(media3, ours, 0L..13_500L)
        assertEquals(media3.pictures.map { it.timeUs }, ours.pictures.map { it.timeUs })
        for (playing in listOf(media3, ours)) assertTrue("the first picture shows before it plays", playing.pictures.first().atMs <= playing.turns.first().first)
        assertEquals(0, ours.dropped)
        assertEquals(0, ours.told.size)
    }

    /** How far the clock is behind the time gone by, once it runs: the same from end to end, but for when a turn falls. */
    private fun assertSameClock(media3: Playing, ours: Playing, ms: LongRange) {
        fun lags(playing: Playing) = playing.turns.filter { it.first - playing.turns.first().first in ms }
            .map { (at, position) -> at - playing.turns.first().first - position / 1_000 }
        val (theirs, own) = lags(media3) to lags(ours)
        assertTrue("$theirs $own", theirs.size > 200 && abs(theirs.min() - own.min()) <= 10 && abs(theirs.max() - own.max()) <= 10)
    }

    /** A channel, a replay or an HLS playlist: what Media3 does, told to live diagnostics. */
    @Test
    fun whatIsNotAFilmIsLeftToMedia3() {
        val media3 = Playing("sound-late.mkv", media3Alone = true).whole()
        val ours = Playing("sound-late.mkv", film = false).whole()
        assertSameClock(media3, ours, 200L..2_700L)
        val told = ours.told.single().fields
        assertTrue("$told", told["lateMs"] as Long in 9_950..10_000 && told["did"] == Word("JUMPED") && told["silentMs"] == 0L)
    }

    /** The same through a decoder, whose sound waits in it: the sound heard is what it gave. */
    @Test
    fun decodedSoundWaitsToo() {
        for (name in listOf("sound-late-aac.mkv", "sound-late.mov", "sound-late.mkv", "sound-hole.mkv")) {
            val media3 = Playing(name, media3Alone = true, decoded = true).whole()
            assertTrue("$name: ${media3.jumpMs()} ms", media3.jumpMs() > 9_500)
            val playing = Playing(name, decoded = true).whole()
            assertRunsAndIsInSync(name, playing)
            assertEquals(name, Word("WAITED"), playing.told.single().fields["did"])
            assertEquals("$name: all of it is heard", media3.sounds.size, playing.sounds.size)
        }
    }

    /** An MP4 with edit lists, and an MKV. */
    @Test
    fun anOrdinaryDecodedFilmIsUnchanged() {
        for (name in listOf("film.mp4", "film.mkv", "sound-whole.mkv")) {
            val media3 = Playing(name, media3Alone = true, decoded = true).whole()
            val ours = Playing(name, decoded = true).whole()
            assertTrue(name, media3.sounds.size > 400)
            assertEquals(name, media3.sounds.map { it.timeUs to it.hash }, ours.sounds.map { it.timeUs to it.hash })
            assertEquals(name, media3.calls, ours.calls)
            assertSameClock(media3, ours, 0L..13_500L)
            assertEquals(name, 0, ours.told.size)
        }
    }

    /** With Media3's own video renderer, which says itself what it waits to show. */
    @Test
    fun theRealPictureRendererSaysItsNextPicture() {
        for ((name, stillMs) in listOf("sound-late-ac3.mkv" to 200L, "gap-both.mkv" to 400L, "gap-both-sound-longer.mkv" to 400L, "late-both.mkv" to 200L)) {
            val playing = Playing(name, decoded = true, decodedPicture = true).whole()
            assertTrue("$name: ${playing.pictures.size} pictures", playing.pictures.size > 110)
            assertTrue("$name: ${playing.stillMs()} ms", playing.stillMs() < stillMs)
            assertEquals(name, 0, playing.dropped)
            assertTrue("$name: ${playing.apartMs()}", playing.apartMs() <= 60)
            assertEquals(name, 1, playing.told.size)
        }
    }

    /** One sound stamped 30 s or 5 min too far: played where it comes, like the others. */
    @Test
    fun aSoundWithAWrongTimeIsNotWaitedFor() {
        for (name in listOf("stray-30s.mkv", "stray-5min.mkv")) for (decoded in listOf(false, true)) {
            val playing = Playing(name, decoded = decoded).whole()
            assertRunsAndIsInSync("$name $decoded", playing)
            assertTrue("$name: ${playing.stillMs()} ms", playing.stillMs() < 200)
            assertEquals(name, 250, playing.sounds.size)
            val told = playing.told.single().fields
            assertTrue("$told", told["did"] == Word("WRONG_TIME") && (told["silentMs"] as Long) < 200)
        }
    }

    /** An 8 s film whose sound says 504 s after 4 s: it goes on to its end, ends there, and the next one comes. */
    @Test
    fun aFilmDoesNotRunPastItsEnd() {
        for (decoded in listOf(false, true)) {
            val playing = Playing("sound-past-end.mkv", decoded = decoded).whole()
            val lasted = playing.turns.last().first - playing.turns.first().first
            assertTrue("$lasted ms", lasted in 7_900..8_300)
            // Its last turns, where the clock goes back to the player's own.
            playing.turns.removeAll { it.second > 7_950_000 }
            assertRunsAndIsInSync("past the end", playing)
            assertEquals(192, playing.pictures.size)
            assertEquals(Word("WRONG_TIME"), playing.told.single().fields["did"])

            val followed = Playing("sound-past-end.mkv", decoded = decoded, next = arrayOf("sound-whole.mkv")).load()
            val startedAt = SystemClock.elapsedRealtime()
            followed.player.play()
            followed.until("the next") { followed.player.currentMediaItemIndex == 1 }
            assertTrue("${SystemClock.elapsedRealtime() - startedAt} ms", SystemClock.elapsedRealtime() - startedAt in 7_900..8_400)
            val before = followed.sounds.size
            followed.toTheEnd()
            assertEquals(0, followed.dropped)
            assertTrue("its sound is heard", followed.sounds.size - before > 300)
        }
    }

    /** A film that says it ends in the middle of a hole: its sound is heard all the same after it. */
    @Test
    fun anEndThatIsWrongDoesNotSilenceTheRest() {
        for ((name, saysMs) in listOf("sound-hole.mkv" to 8_000.0, "gap-both.mkv" to 100_000.0, "gap-both.mkv" to 6_000.0)) {
            val playing = Playing(name, saysItLastsMs = saysMs).whole()
            assertEquals("$name $saysMs", if (name == "sound-hole.mkv") 126 else 250, playing.sounds.size)
            assertTrue("$name $saysMs", playing.sounds.last().heardAtMs >= 0)
            assertEquals("$name $saysMs", 0, playing.dropped)
            assertTrue("$name $saysMs: ${playing.apartMs()}", playing.apartMs() <= 60)
            assertTrue("$name $saysMs: ${playing.stillMs()}", playing.stillMs() < 400)
        }
    }

    /** A hole of over a minute with its pictures is a damaged track's: on to the sound, as with Media3. */
    @Test
    fun theLongestSilences() {
        assertEquals(60_000_000L, LateSoundRenderer.LONGEST_HOLE_US)
        assertEquals(600_000_000L, LateSoundRenderer.LONGEST_START_US)
        val playing = Playing("long-hole.mkv").whole()
        val told = playing.told.single().fields
        assertTrue("$told", told["did"] == Word("JUMPED") && told["jumpedMs"] as Long > 69_000)
        val late = Playing("long-late.mkv").whole()
        assertEquals(0, late.dropped)
        assertEquals(Word("WAITED"), late.told.single().fields["did"])
    }

    /** The last picture never stays for long: how long at most from one to the next, in the time that goes by. */
    private fun Playing.stillMs() = pictures.zipWithNext { a, b -> b.atMs - maxOf(a.atMs, startedAtMs) }.max()

    /** Times that jump in the sound and the picture alike, by 5 minutes: nothing to wait for, as with Media3 alone. */
    @Test
    fun aGapInSoundAndPictureIsPassedOverAtOnce() {
        for (media3Alone in listOf(true, false)) {
            val playing = Playing("gap-both.mkv", media3Alone).whole()
            assertTrue("$media3Alone: ${playing.stillMs()} ms", playing.stillMs() < 400)
            assertEquals("$media3Alone", 0, playing.dropped)
            assertTrue("$media3Alone: ${playing.apartMs()}", playing.apartMs() <= 60)
            if (media3Alone) continue
            val told = playing.told.single().fields
            assertTrue("$told", told["lateMs"] as Long in 299_900..300_100 && told["jumpedMs"] as Long > 299_000 && told["did"] != Word("WAITED"))
        }
    }

    private fun room() = BufferRoom { HeapReading(usedBytes = 88L shl 20, maxBytes = 128L shl 20, collections = 1) }.also { it.open() }

    /**
     * One sound and one picture loaded past the gap count as 5 minutes loaded, and nothing more would be: the decoder
     * needs more to give its next picture, the clock waits for that picture, and the loading for the clock.
     */
    @Test
    fun loadingGoesOnPastAGapForThePictureToCome() {
        for (name in listOf("gap-both.mkv", "gap-both-sound-longer.mkv", "gap-both-picture-longer.mkv")) for (real in listOf(false, true)) {
            val playing = Playing(name, decoded = real, decodedPicture = real, room = room()).whole()
            assertEquals(name, 0, playing.dropped)
            assertEquals("$name: the sound is heard to its end", 250, playing.sounds.size)
            if ("picture-longer" in name) continue
            assertTrue("$name: ${playing.stillMs()} ms", playing.stillMs() < 400)
            assertTrue("$name: ${playing.apartMs()}", playing.apartMs() <= 60)
        }
    }

    /** After either, Media3 no longer says that it waits for more. */
    @Test
    fun aPauseOrAJumpBeforeAGapDoesNotStopThere() {
        val paused = Playing("gap-both.mkv", room = room()).load()
        paused.player.play()
        paused.until("the gap") { paused.player.currentPosition > 3_700 }
        repeat(60) {
            paused.player.pause()
            paused.run(5)
            paused.player.play()
            paused.run(5)
        }
        paused.toTheEnd()
        assertEquals(0, paused.dropped)
        for (startMs in listOf(3_500L, 3_850L, 3_960L)) {
            val playing = Playing("gap-both.mkv", room = room()).load()
            playing.player.play()
            playing.run(1_000)
            playing.player.seekTo(startMs)
            playing.until("there") { playing.player.playbackState == Player.STATE_READY }
            playing.toTheEnd()
            assertTrue("$startMs", playing.sounds.last().heardAtMs >= 0)
        }
    }

    /** With no memory left to load what the picture lacks, the film does not stay there: on to the sound. */
    @Test
    fun aFullMemoryInAGapGoesToTheSound() {
        for ((name, dueMs) in listOf("gap-both.mkv" to 304_000L, "gap-both-sound-longer.mkv" to 307_000L)) {
            val room = room()
            val playing = Playing(name, room = room).load()
            playing.player.play()
            playing.run(3_000)
            val filling = mutableListOf<Allocation>()
            while (!room.isFull) filling += room.allocator.allocate()
            playing.until("the sound") { playing.player.currentPosition >= dueMs }
            val told = playing.told.single().fields
            assertTrue("$name: $told", told["jumpedMs"] as Long > 299_000)
            // What the jump left behind is given back.
            filling.forEach(room.allocator::release)
            playing.toTheEnd()
            assertTrue(name, playing.sounds.last().heardAtMs >= 0)
        }
    }

    /** The picture comes back 3 s before the sound: on to it at once, then 3 s in silence, none thrown away. */
    @Test
    fun aLongerGapInTheSoundGoesToThePicture() {
        val playing = Playing("gap-both-sound-longer.mkv").whole()
        assertTrue("${playing.stillMs()} ms", playing.stillMs() < 400)
        assertEquals(0, playing.dropped)
        assertTrue("${playing.apartMs()}", playing.apartMs() <= 60)
        val told = playing.told.single().fields
        assertTrue("$told", told["did"] == Word("WAITED_AND_JUMPED") && told["silentMs"] as Long in 2_900..3_300)
    }

    /** The sound comes back 3 s before the picture: on to it, as with Media3, and the picture waits for its time. */
    @Test
    fun aLongerGapInThePictureGoesToTheSound() {
        val playing = Playing("gap-both-picture-longer.mkv").whole()
        assertTrue("${playing.stillMs()} ms", playing.stillMs() in 2_900..3_400)
        assertEquals(0, playing.dropped)
        assertTrue("${playing.apartMs()}", playing.sounds.last().heardAtMs >= 0)
    }

    /** The picture starts at 10 s and the sound at 13: the film starts at 10, its first 3 s in silence. */
    @Test
    fun aLateStartOfBothStartsWithThePicture() {
        val playing = Playing("late-both.mkv").whole()
        assertTrue("${playing.stillMs()} ms", playing.stillMs() < 200)
        assertEquals(0, playing.dropped)
        assertTrue("${playing.apartMs()}", playing.apartMs() <= 60)
        val told = playing.told.single().fields
        assertTrue("$told", told["jumpedMs"] as Long in 9_900..10_100 && told["silentMs"] as Long in 2_900..3_050)
    }

    /** Without a picture (turned off, or none in the file), silence would be all there is. */
    @Test
    fun withoutAPictureItGoesToTheSound() {
        val playing = Playing("sound-late.mkv")
        playing.player.trackSelectionParameters = playing.player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build()
        playing.load()
        playing.player.play()
        playing.run(500)
        assertTrue("${playing.player.currentPosition}", playing.player.currentPosition > 9_900)
    }

    /** An ordinary offset, under what Media3's output takes for a break: 145 ms here. */
    @Test
    fun aSmallOffsetIsLeftAsItIs() {
        fun from(media3Alone: Boolean) = Playing("sound-late.mkv", media3Alone).load(startMs = 9_850).apply {
            player.play()
            toTheEnd()
        }
        val (media3, ours) = from(true) to from(false)
        assertEquals(media3.sounds.map { it.timeUs to it.hash }, ours.sounds.map { it.timeUs to it.hash })
        assertSameClock(media3, ours, 100L..2_700L)
        assertEquals(0, ours.told.size)
    }

    /** Only a film's own file: never a channel, a replay or a playlist. */
    @Test
    @Config(application = OndoApplication::class, qualifiers = "w411dp-h891dp-xxhdpi")
    fun theAppAsksForItForFilmsOnly() {
        fun asked(request: PlayRequest): Boolean {
            val controller = Robolectric.buildActivity(PlayerActivity::class.java, PlayerActivity.intent(ApplicationProvider.getApplicationContext(), request)).setup()
            val views = ArrayDeque<View>(listOf(controller.get().window.decorView))
            var player: ExoPlayer? = null
            while (views.isNotEmpty() && player == null) {
                val view = views.removeFirst()
                if (view is PlayerView) player = view.player as? ExoPlayer
                if (view is ViewGroup) views += view.children
            }
            val exoPlayer = requireNotNull(player)
            assertTrue((0 until exoPlayer.rendererCount).any { exoPlayer.getRenderer(it) is LateSoundRenderer })
            return controller.get().lateSound.film.also { controller.pause().stop().destroy() }
        }
        fun request(file: String, live: Boolean = false) = PlayRequest(title = "Orbit", urls = listOf("http://127.0.0.1:9/$file"), isLive = live)
        assertTrue(asked(request("orbit.mkv")))
        assertFalse("a channel", asked(request("orbit.mkv", live = true)))
        assertFalse("a playlist", asked(request("orbit.m3u8")))
        assertFalse("a replay", asked(request("orbit.mkv").copy(channelId = "c-1", replayStart = 1_700_000_000_000)))
    }

    companion object {
        /** How much an amplifier takes ahead. */
        private const val ROOM_US = 250_000L
        private const val OPENING_MS = 30L

        /** The player's own offset for the first title. */
        private const val OFFSET_US = 1_000_000_000_000L

        /** Pictures kept to show them in order. */
        private const val REORDER = 4

        private fun framesIn(encoding: Int): Int = when (encoding) {
            C.ENCODING_E_AC3, C.ENCODING_AC3 -> 1_536
            C.ENCODING_DTS -> 512
            // Sixteen units of 40 in each sample of the file.
            C.ENCODING_DOLBY_TRUEHD -> 640
            else -> error("encoding $encoding")
        }
    }
}
