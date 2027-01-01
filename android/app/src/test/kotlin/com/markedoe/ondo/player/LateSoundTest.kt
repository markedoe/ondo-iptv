package com.markedoe.ondo.player

import android.content.Context
import android.media.AudioDeviceInfo
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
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
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ApplicationProvider
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.OndoApplication
import com.markedoe.ondo.diagnostics.DiagEvent
import com.markedoe.ondo.diagnostics.DiagnosticsSink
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

/**
 * Films whose sound starts late, or has a hole, played by the real player, its real audio renderer and audio sink, over
 * an audio output that plays in the test's time. Made for this test with ffmpeg (a test pattern at 23.976, a tone):
 * `sound-late.*` from 10 s (E-AC-3 5.1, DTS, TrueHD, PCM), `sound-hole.mkv` without sound from 2 to 12 s, `sound-whole.mkv`.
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

    /** An amplifier that takes everything as it is. */
    private class Amplifier(val sounds: MutableList<Sound>, val calls: MutableList<String>) : AudioOutputProvider {
        private var pcmFrameBytes = 0

        override fun getFormatSupport(formatConfig: AudioOutputProvider.FormatConfig): AudioOutputProvider.FormatSupport =
            AudioOutputProvider.FormatSupport.Builder().setFormatSupportLevel(AudioOutputProvider.FORMAT_SUPPORTED_DIRECTLY).build()

        override fun getOutputConfig(formatConfig: AudioOutputProvider.FormatConfig): AudioOutputProvider.OutputConfig {
            val format = formatConfig.format
            val pcm = format.sampleMimeType == MimeTypes.AUDIO_RAW
            pcmFrameBytes = if (pcm) 2 * format.channelCount else 0
            return AudioOutputProvider.OutputConfig.Builder()
                .setEncoding(if (pcm) format.pcmEncoding else MimeTypes.getEncoding(requireNotNull(format.sampleMimeType), format.codecs))
                .setSampleRate(format.sampleRate).setChannelMask(12).setBufferSize(64_000).build()
        }

        override fun getAudioOutput(config: AudioOutputProvider.OutputConfig): AudioOutput = Output(config, pcmFrameBytes, sounds, calls)
        override fun addListener(listener: AudioOutputProvider.Listener) = Unit
        override fun removeListener(listener: AudioOutputProvider.Listener) = Unit
        override fun release() = Unit
    }

    /** A picture: its time, and when it showed (or was thrown away, [late]). */
    private class Picture(val timeUs: Long, val atMs: Long, val late: Boolean)

    /** Shows each picture when it is due, and throws away those over 30 ms late, as Media3's. */
    private class Screen(val pictures: MutableList<Picture>, val turns: MutableList<Pair<Long, Long>>) : BaseRenderer(C.TRACK_TYPE_VIDEO) {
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
                if (!first && (state != STATE_STARTED || next > positionUs)) return
                order.remove(next)
                pictures += Picture(next - streamOffsetUs, now, !first && positionUs - next > 30_000)
                first = false
            }
        }
    }

    private class Told(val fields: Map<String, Any?>)

    private val opened = mutableListOf<AutoCloseable>()

    @After
    fun close() = opened.asReversed().forEach(AutoCloseable::close)

    private inner class Playing(name: String, media3Alone: Boolean = false, film: Boolean = true) {
        val sounds: MutableList<Sound> = Collections.synchronizedList(mutableListOf())
        val calls: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val pictures: MutableList<Picture> = Collections.synchronizedList(mutableListOf())
        val turns: MutableList<Pair<Long, Long>> = Collections.synchronizedList(mutableListOf())
        val told: MutableList<Told> = Collections.synchronizedList(mutableListOf())
        val states = mutableListOf<Int>()
        private val late = LateSound {
            object : DiagnosticsSink {
                override val isOn = true
                override fun event(type: DiagEvent, vararg fields: Pair<String, Any?>) {
                    assertEquals(DiagEvent.AUDIO_GAP, type)
                    told += Told(fields.toMap())
                }
            }
        }.also { it.film = film }
        private val context: Context = ApplicationProvider.getApplicationContext()
        private fun sink(): AudioSink = DefaultAudioSink.Builder(context).setAudioOutputProvider(Amplifier(sounds, calls)).build()
        private val factory: DefaultRenderersFactory = if (media3Alone) {
            object : DefaultRenderersFactory(context) {
                override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParams: Boolean) = sink()
                override fun buildVideoRenderers(context: Context, mode: Int, selector: MediaCodecSelector, fallback: Boolean, handler: Handler, listener: VideoRendererEventListener, joiningMs: Long, out: ArrayList<Renderer>) {
                    out += Screen(pictures, turns)
                }
            }
        } else {
            object : PlayerRenderersFactory(context, SubtitleShift(), late) {
                override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParams: Boolean) = sink()
                override fun buildVideoRenderers(context: Context, mode: Int, selector: MediaCodecSelector, fallback: Boolean, handler: Handler, listener: VideoRendererEventListener, joiningMs: Long, out: ArrayList<Renderer>) {
                    out += Screen(pictures, turns)
                }
            }
        }
        val player: ExoPlayer = ExoPlayer.Builder(context, factory).build().also { opened += AutoCloseable(it::release) }

        init {
            val bytes = requireNotNull(LateSoundTest::class.java.getResourceAsStream("/media/$name")).readBytes()
            player.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    states += playbackState
                }
            })
            player.setMediaSource(ProgressiveMediaSource.Factory(DataSource.Factory { ByteArrayDataSource(bytes) }).createMediaSource(MediaItem.fromUri(Uri.parse("file:///$name"))))
        }

        fun run(ms: Long) = until("$ms ms", SystemClock.elapsedRealtime() + ms) { false }

        fun until(what: String, endMs: Long = Long.MAX_VALUE, holds: () -> Boolean) {
            val limit = System.currentTimeMillis() + 60_000
            while (!holds() && SystemClock.elapsedRealtime() < endMs) {
                assertNull("$what: ${player.playerError?.cause}", player.playerError)
                assertTrue("never: $what, at ${player.currentPosition}, ${player.playbackState}, ${sounds.size} sounds, ${pictures.size} pictures", System.currentTimeMillis() < limit)
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(5))
                // The player's turn at this time is over before the next.
                shadowOf(player.playbackLooper).idle()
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

        val dropped get() = pictures.count(Picture::late)

        /** The longest step of the player's clock from a turn to the next, beyond the time that went by. */
        fun jumpMs(speed: Float = 1f) = turns.zipWithNext { a, b -> (b.second - a.second) / 1_000 - ((b.first - a.first) * speed).toLong() }.max()

        /** How far each sound was heard from the picture of its time, at the most. */
        fun apartMs(): Long {
            val shown = pictures.sortedBy(Picture::timeUs)
            return sounds.filter { it.heardAtMs >= 0 }.maxOf { sound ->
                val timeUs = sound.timeUs - OFFSET_US
                val before = shown.last { it.timeUs <= timeUs + 1_000 || it === shown.first() }
                // Between two pictures, the clock is somewhere in them.
                abs(sound.heardAtMs - before.atMs - (timeUs - before.timeUs) / 1_000)
            }
        }
    }

    private fun assertRunsAndIsInSync(name: String, playing: Playing) {
        assertEquals("$name: pictures thrown away", 0, playing.dropped)
        assertTrue("$name: the clock jumped ${playing.jumpMs()} ms", playing.jumpMs() <= 20)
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
        for (name in listOf("sound-late.mkv", "sound-late.mp4", "sound-late-dts.mkv", "sound-late-truehd.mkv", "sound-late-pcm.mkv")) {
            val playing = Playing(name).whole()
            assertRunsAndIsInSync(name, playing)
            assertEquals("$name: never waits once it plays", listOf(Player.STATE_BUFFERING, Player.STATE_READY, Player.STATE_ENDED), playing.states)
            val told = playing.told.single().fields
            assertTrue("$name: $told", told["lateMs"] as Long in 9_950..10_000 && told["atStart"] == true && told["silence"] == true)
            assertEquals(name, told["lateMs"], told["silentMs"])
        }
    }

    @Test
    fun aHoleInTheMiddleIsSilence() {
        val playing = Playing("sound-hole.mkv").whole()
        assertRunsAndIsInSync("hole", playing)
        assertEquals(listOf(Player.STATE_BUFFERING, Player.STATE_READY, Player.STATE_ENDED), playing.states)
        val told = playing.told.single().fields
        assertTrue("$told", told["lateMs"] as Long in 9_950..10_050 && told["atStart"] == false && told["silentMs"] as Long in 9_950..10_300)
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
        val playing = Playing("sound-late.mkv")
        val bytes = requireNotNull(javaClass.getResourceAsStream("/media/sound-late.mkv")).readBytes()
        playing.player.addMediaSource(ProgressiveMediaSource.Factory(DataSource.Factory { ByteArrayDataSource(bytes) }).createMediaSource(MediaItem.fromUri("file:///next.mkv")))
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
        assertTrue("$told", told["lateMs"] as Long in 9_950..10_000 && told["silence"] == false && told["silentMs"] == 0L)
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
