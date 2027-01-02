package com.markedoe.ondo.player

import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.core.view.children
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.BaseRenderer
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.metadata.MetadataOutput
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ApplicationProvider
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.OndoApplication
import com.markedoe.ondo.core.playback.AlternateSource
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/**
 * From a film's bytes to the screen's mode: real films served by a local server, read ahead, taken apart by the player's
 * own extractors. Only the decoders and the screen are the test's.
 *
 * `media/film.mkv` is at 24 pictures a second; `media/rate-23976.mkv` and `media/rate-25.mkv` (6 s, 64×64, a test pattern
 * made for this test with ffmpeg) at theirs.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(application = OndoApplication::class, qualifiers = "w960dp-h540dp-land-television-xhdpi")
class FilmFrameRateChainTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    private val app: OndoApplication = ApplicationProvider.getApplicationContext()
    private val sdk = Build.VERSION.SDK_INT
    private val servers = ArrayList<FilmServer>()
    private var controller: ActivityController<PlayerActivity>? = null
    private val activity get() = controller!!.get()
    private val asked get() = activity.window.attributes.preferredDisplayModeId

    @Before
    fun anOlderTv() {
        OlderTv.android(30)
        OlderTv.screen(1)
    }

    @After
    fun close() {
        controller?.pause()?.stop()?.destroy()
        servers.forEach(FilmServer::close)
        OlderTv.android(sdk)
    }

    private fun served(file: String) = FilmServer(requireNotNull(javaClass.getResourceAsStream("/media/$file")).readBytes()).also { servers += it }

    /** Slow enough for the film's end, which the player asks for first, never to be there already. */
    private fun servedSlowly(file: String) = served(file).also { it.bytesPerMs = 100 }

    /** Reads its stream, always ready; the pictures' one says their format as a decoder does. */
    internal class Decoder(private val type: Int, private val told: (Format) -> Unit) : BaseRenderer(type) {
        override fun getName() = "Decoder$type"
        override fun supportsFormat(format: Format): Int =
            RendererCapabilities.create(if (MimeTypes.getTrackType(format.sampleMimeType) == type) C.FORMAT_HANDLED else C.FORMAT_UNSUPPORTED_TYPE)
        override fun isReady() = true
        override fun isEnded(): Boolean = hasReadStreamToEnd()
        override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
            val buffer = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL)
            while (!hasReadStreamToEnd()) {
                buffer.clear()
                val holder = formatHolder
                when (readSource(holder, buffer, if (known) 0 else SampleStream.FLAG_REQUIRE_FORMAT)) {
                    C.RESULT_FORMAT_READ -> {
                        known = true
                        told(holder.format!!)
                    }
                    C.RESULT_BUFFER_READ -> if (buffer.isEndOfStream || buffer.timeUs > positionUs + 500_000) return
                    else -> return
                }
            }
        }

        private var known = false

        override fun onStreamChanged(formats: Array<Format>, startPositionUs: Long, offsetUs: Long, mediaPeriodId: androidx.media3.exoplayer.source.MediaSource.MediaPeriodId) {
            known = false
        }
    }

    internal class Decoders : RenderersFactory {
        override fun createRenderers(
            eventHandler: Handler,
            videoRendererEventListener: VideoRendererEventListener,
            audioRendererEventListener: AudioRendererEventListener,
            textRendererOutput: TextOutput,
            metadataRendererOutput: MetadataOutput,
        ): Array<Renderer> {
            val pictures = VideoRendererEventListener.EventDispatcher(eventHandler, videoRendererEventListener)
            return arrayOf(Decoder(C.TRACK_TYPE_VIDEO) { pictures.inputFormatChanged(it, null) }, Decoder(C.TRACK_TYPE_AUDIO) {})
        }
    }

    private val player: ExoPlayer
        get() = generateSequence(listOf<View>(activity.window.decorView)) { level ->
            level.flatMap { (it as? ViewGroup)?.children?.toList().orEmpty() }.takeIf { it.isNotEmpty() }
        }.flatten().filterIsInstance<PlayerView>().first().player as ExoPlayer

    private fun after(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun eventually(what: String, holds: () -> Boolean) {
        val until = System.currentTimeMillis() + 15_000
        while (!holds()) {
            after(2)
            check(System.currentTimeMillis() < until) { "never: $what; asked $asked, state ${player.playbackState}, error ${player.playerError}" }
            Thread.sleep(5)
        }
    }

    private fun request(server: FilmServer, follows: Boolean = true) =
        PlayRequest(title = "Northern Lights", urls = listOf(server.address), isLive = false, matchFrameRate = follows)

    private fun open(request: PlayRequest) {
        controller = Robolectric.buildActivity(PlayerActivity::class.java, PlayerActivity.intent(app, request.copy(urls = emptyList(), matchFrameRate = false))).setup()
        activity.renderersForTests = Decoders()
        activity.switchTo(request)
    }

    private fun reader() = ReflectionHelpers.getField<PictureTimesReader?>(activity, "pictureTimes")

    private fun screenGoesTo(mode: Int) {
        assertFalse("waits for the screen", player.playWhenReady)
        OlderTv.screen(mode)
        after(FrameRateMatching.SETTLE_MS + 100)
        assertTrue("plays", player.playWhenReady)
    }

    /** What the film's rate is read from is what the player loads: the provider is asked for nothing more. */
    @Test
    fun aFilmReadAheadIsShownAtItsRateAndAskedForNoMoreThanWithoutIt() {
        val followed = servedSlowly("film.mkv")
        open(request(followed))
        eventually("the rate is known") { asked != 0 }
        assertEquals("24 Hz", 3, asked)
        assertTrue("read ahead", followed.heads.all { "Accept-Encoding: identity" in it })
        screenGoesTo(3)
        eventually("loaded") { player.totalBufferedDuration > 15_000 }

        val plain = servedSlowly("film.mkv")
        activity.switchTo(request(plain, follows = false))
        assertNull("the setting off: nothing is read", reader())
        assertEquals("nor asked", 0, asked)
        eventually("plays") { player.isPlaying && player.videoFormat != null }
        eventually("loaded") { player.totalBufferedDuration > 15_000 }
        assertEquals(0, asked)
        assertTrue(player.playWhenReady)
        assertEquals("the same requests", plain.starts.toList(), followed.starts.toList())
    }

    /** The version chosen instead has its own rate; the same one opened again has not. */
    @Test
    fun anotherSourceOfTheFilmHasItsOwnRate() {
        val slow = served("rate-23976.mkv")
        val other = served("rate-25.mkv")
        val request = request(slow)
        open(request)
        eventually("the rate is known") { asked != 0 }
        assertEquals("23.976 Hz", 4, asked)
        screenGoesTo(4)

        val opened = slow.starts.size
        activity.recoveryForTests!!.reopen(0)
        eventually("opened again") { slow.starts.size > opened && player.isPlaying }
        after(500)
        assertEquals(4, asked)
        assertTrue("the same source: no black screen", player.playWhenReady)

        val switching = ReflectionHelpers.getField<SourceSwitching>(activity, "switching")
        val chosen = PlaySource("b", "HD · French", listOf(other.address), AlternateSource.Kind.QUALITY)
        switching.known(PlaySource("a", "Full HD · French", request.urls), listOf(chosen))
        switching.choose(chosen)
        eventually("the other one's rate") { asked != 4 }
        assertEquals("50 Hz", 2, asked)
        screenGoesTo(2)
    }
}
