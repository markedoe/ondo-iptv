package com.markedoe.ondo.player

import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.BaseRenderer
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.source.SampleStream
import androidx.test.core.app.ApplicationProvider
import com.markedoe.ondo.HangGuard
import java.time.Duration
import java.util.Collections
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * Real films read by Media3 through the reserve. `media/film.mkv` and `media/film.mp4` (20 s, 192x108, made for this test
 * with ffmpeg): an H.264 test pattern, an AAC tone and ten subtitles, their index at the end.
 */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
class ReadAheadMediaTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    /** What the decoders were given: the kind of track, the sample's time and its bytes. */
    private data class Sample(val type: Int, val timeUs: Long, val hash: Int)

    private class Decoder(private val type: Int, private val given: MutableList<Sample>) : BaseRenderer(type) {
        /** Given the whole film: loaded, its last samples may still be on their way here. */
        @Volatile var finished = false

        override fun getName() = "Decoder$type"
        override fun supportsFormat(format: Format): Int {
            val track = if (format.sampleMimeType == MimeTypes.APPLICATION_MEDIA3_CUES) C.TRACK_TYPE_TEXT else MimeTypes.getTrackType(format.sampleMimeType)
            return RendererCapabilities.create(if (track == type) C.FORMAT_HANDLED else C.FORMAT_UNSUPPORTED_TYPE)
        }
        override fun isReady() = true
        override fun isEnded() = hasReadStreamToEnd()
        override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
            read()
            finished = hasReadStreamToEnd()
        }

        private fun read() {
            while (!hasReadStreamToEnd()) {
                val buffer = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL)
                when (readSource(formatHolder, buffer, 0)) {
                    C.RESULT_NOTHING_READ -> return
                    C.RESULT_BUFFER_READ -> if (!buffer.isEndOfStream) {
                        val bytes = buffer.data?.let { data -> data.flip(); ByteArray(data.remaining()).also(data::get) }
                        given += Sample(type, buffer.timeUs, bytes.contentHashCode())
                    }
                }
            }
        }
    }

    private val opened = mutableListOf<AutoCloseable>()

    @After
    fun close() = opened.asReversed().forEach(AutoCloseable::close)

    private fun film(name: String) = FilmServer(requireNotNull(javaClass.getResourceAsStream("/media/$name")).readBytes()).also(opened::add)

    private val direct = DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true)

    private var ids = 0

    private inner class Playing(server: FilmServer, reserve: Boolean) {
        val given: MutableList<Sample> = Collections.synchronizedList(mutableListOf())
        val ahead = ReadAhead(TestStore(), 0.01) { spec ->
            val id = "${ids++}"
            val stream = FilmConnection(spec, FilmIdentity("Example/1", mapOf("X-Id" to id)))
            object : FilmStream by stream {
                override fun abort() {
                    server.end(id)
                    stream.abort()
                }
            }
        }.also { opened += AutoCloseable(it::close) }
        private val address = Uri.parse(server.address)
        private val source: DataSource.Factory = if (reserve) ahead.factory(direct).also { ahead.film(address) } else direct
        private val decoders = listOf(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_AUDIO, C.TRACK_TYPE_TEXT).map { Decoder(it, given) }
        private val renderers = RenderersFactory { _: Handler, _, _, _, _ -> decoders.toTypedArray<Renderer>() }
        val player: ExoPlayer = ExoPlayer.Builder(ApplicationProvider.getApplicationContext(), renderers).build().also { opened += AutoCloseable(it::release) }

        init {
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setPreferredTextLanguage("und").setSelectUndeterminedTextLanguage(true).build()
            player.setMediaSource(ProgressiveMediaSource.Factory(source).createMediaSource(MediaItem.fromUri(address)))
        }

        fun until(what: String, holds: () -> Boolean) {
            val end = System.currentTimeMillis() + 20_000
            while (!holds()) {
                assertNull("$what: ${player.playerError?.cause}", player.playerError)
                assertTrue("never: $what", System.currentTimeMillis() < end)
                Thread.sleep(1)
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
            }
        }

        fun gave(what: (Sample) -> Boolean) = synchronized(given) { given.count(what) }

        fun whole(): List<Sample> {
            player.prepare()
            until("all read") { player.duration > 0 && !player.isLoading && given.isNotEmpty() && player.bufferedPosition >= player.duration - 100 }
            until("the subtitles") { gave { it.type == C.TRACK_TYPE_TEXT } >= 10 }
            until("all given") { decoders.all(Decoder::finished) }
            return synchronized(given) { given.sortedWith(compareBy(Sample::type, Sample::timeUs)) }
        }
    }

    @Test
    fun aRealFilmIsTheSameThroughCuts() {
        for (name in listOf("film.mkv", "film.mp4")) {
            val expected = Playing(film(name), reserve = false).whole()
            assertTrue(name, expected.count { it.type == C.TRACK_TYPE_VIDEO } == 480 && expected.count { it.type == C.TRACK_TYPE_AUDIO } > 800)
            val server = film(name)
            // Enough for a connection to be worth it, and a dozen for the film.
            server.lifeBytes = 30_000
            server.awayMs = 20
            val cut = Playing(server, reserve = true)
            assertEquals(name, expected, cut.whole())
            assertTrue("$name: ${server.starts}", server.starts.size > 8)
        }
    }

    /** From the request to the first picture given to the decoder, and after a jump, against the same server. */
    @Test
    fun aStartAndAJumpTakeNoLongerThanWithoutIt() {
        for (name in listOf("film.mkv", "film.mp4")) {
            // 2 MB a second, an answer after 60 ms; each player is closed before the next one.
            fun measure(reserve: Boolean): List<Long> {
                val server = film(name)
                server.answerMs = 60
                server.bytesPerMs = 2 * 1024
                val playing = Playing(server, reserve)
                var from = System.nanoTime()
                playing.player.prepare()
                playing.until("the first picture") { playing.gave { it.type == C.TRACK_TYPE_VIDEO } > 0 }
                val start = (System.nanoTime() - from) / 1_000
                val asked = server.starts.size
                playing.given.clear()
                playing.player.seekTo(16_000)
                from = System.nanoTime()
                playing.until("the picture there") { playing.gave { it.type == C.TRACK_TYPE_VIDEO && it.timeUs % 1_000_000_000_000 >= 14_000_000 } > 0 }
                val jump = (System.nanoTime() - from) / 1_000
                return listOf(start, asked.toLong(), jump, (server.starts.size - asked).toLong()).also {
                    close()
                    opened.clear()
                }
            }
            repeat(4) { measure(reserve = it % 2 == 0) }
            val without = mutableListOf<List<Long>>()
            val with = mutableListOf<List<Long>>()
            repeat(RUNS) { turn ->
                // Neither is always the one that comes second.
                val order = listOf(false, true).let { if (turn % 2 == 0) it else it.reversed() }
                for (reserve in order) (if (reserve) with else without) += measure(reserve)
            }
            for ((what, of) in listOf("start" to 0, "jump" to 2)) {
                val direct = without.map { it[of] }.sorted()
                val reserve = with.map { it[of] }.sorted()
                // What the same thing varies by from one run to the next, but for the two ends; 5 ms on a quiet machine.
                // 15 ms at least: the medians of two equal series differ by several on a busy machine.
                val noise = maxOf(15_000, direct[RUNS - 2] - direct[1])
                val requests = without.map { it[of + 1] }.max() to with.map { it[of + 1] }.max()
                val told = "$name $what: ${direct[RUNS / 2]} us without, ${reserve[RUNS / 2]} with, noise $noise, requests $requests"
                println(told)
                assertTrue(told, requests.second <= requests.first)
                assertTrue(told, reserve[RUNS / 2] <= direct[RUNS / 2] + noise)
            }
        }
    }

    private companion object {
        const val RUNS = 15
    }
}
