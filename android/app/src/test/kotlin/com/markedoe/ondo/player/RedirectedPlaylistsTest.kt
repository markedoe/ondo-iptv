package com.markedoe.ondo.player

import android.net.Uri
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.hls.DefaultHlsDataSourceFactory
import androidx.media3.exoplayer.hls.playlist.DefaultHlsPlaylistParserFactory
import androidx.media3.exoplayer.hls.playlist.DefaultHlsPlaylistTracker
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistTracker
import androidx.media3.exoplayer.source.MediaSourceEventListener
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.test.core.app.ApplicationProvider
import com.markedoe.ondo.HangGuard
import java.net.InetAddress
import java.net.ServerSocket
import java.time.Duration
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * A channel whose address redirects to one that holds for two requests, then answers 406: Media3's own playlist tracker,
 * with the player's data sources and a real server, goes on reloading without an error. Without the return to the
 * channel's address, every reload after the second is refused and the channel stops with its buffer.
 */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
class RedirectedPlaylistsTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val folder = TemporaryFolder()

    /** `/live/1.m3u8` leads to `/edge/<n>/1.m3u8`, a new one each time, which answers [holds] times, then 406. */
    private class Server(private val holds: Int) : AutoCloseable {
        private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val address = "http://127.0.0.1:${socket.localPort}/live/1.m3u8"

        /** What was asked, with the answer: "live 302", "edge1 200", "edge1 406". */
        val asked = java.util.Collections.synchronizedList(mutableListOf<String>())

        /** The channel's own address refuses too, from now on. */
        @Volatile var closed = false
        private var edges = 0
        private val served = HashMap<String, Int>()
        private var sequence = 100

        init {
            thread(isDaemon = true) {
                while (!socket.isClosed) {
                    val client = runCatching { socket.accept() }.getOrNull() ?: break
                    runCatching {
                        client.use {
                            val input = it.getInputStream().bufferedReader()
                            val path = input.readLine().split(' ')[1]
                            while (input.readLine().isNotEmpty()) Unit
                            it.getOutputStream().apply { write(answer(path).toByteArray()); flush() }
                        }
                    }
                }
            }
        }

        private fun answer(path: String): String {
            if (path.startsWith("/live/")) {
                asked += if (closed) "live 403" else "live 302"
                return if (closed) response("403 Forbidden") else response("302 Found", "Location: /edge/${++edges}/1.m3u8\r\n")
            }
            val edge = "edge" + path.split('/')[2]
            val count = (served[edge] ?: 0) + 1
            served[edge] = count
            if (count > holds) return response("406 Not Acceptable").also { asked += "$edge 406" }
            asked += "$edge 200"
            val first = sequence++
            return response("200 OK", "Content-Type: application/vnd.apple.mpegurl\r\n", "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:1\n#EXT-X-MEDIA-SEQUENCE:$first\n#EXTINF:1.0,\n$first.ts\n#EXTINF:1.0,\n${first + 1}.ts\n")
        }

        private fun response(status: String, headers: String = "", body: String = "") = "HTTP/1.1 $status\r\n${headers}Content-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"

        override fun close() = socket.close()
    }

    private val server = Server(holds = 2)
    private val errors = mutableListOf<String>()
    private val playlists = mutableListOf<HlsMediaPlaylist>()
    private val tracker by lazy {
        DefaultHlsPlaylistTracker(
            DefaultHlsDataSourceFactory(PlayerActivity.dataSources(folder.root, DefaultHttpDataSource.Factory())),
            DefaultLoadErrorHandlingPolicy(),
            DefaultHlsPlaylistParserFactory(),
            /* cmcdConfiguration = */ null,
            /* downloadExecutorSupplier = */ null,
        )
    }

    private fun start() {
        tracker.addListener(object : HlsPlaylistTracker.PlaylistEventListener {
            override fun onPlaylistChanged() = Unit
            override fun onPlaylistError(url: Uri, loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo, forceRetry: Boolean): Boolean {
                errors += loadErrorInfo.exception.toString()
                return false
            }
        })
        tracker.start(Uri.parse(server.address), MediaSourceEventListener.EventDispatcher(), { playlists += it }, DefaultBandwidthMeter.Builder(ApplicationProvider.getApplicationContext()).build())
    }

    /** The player's time goes on until [done]; the server answers in real time. */
    private fun until(what: String, done: () -> Boolean) {
        repeat(2_000) {
            if (done()) return
            Thread.sleep(2)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
        }
        throw AssertionError("$what: ${server.asked}, $errors")
    }

    @After
    fun close() {
        tracker.stop()
        server.close()
    }

    @Test
    fun aRefusedReloadAsksTheChannelsAddressAgainWithoutAnError() {
        start()
        until("seven playlists") { playlists.size >= 7 }
        assertEquals(emptyList<String>(), errors)
        // Each one goes on from the one before.
        assertEquals(playlists.map { it.mediaSequence }.sorted().distinct(), playlists.map { it.mediaSequence })
        // The new address is used in its turn: the channel's own is asked only when it must be.
        assertEquals(
            listOf("live 302", "edge1 200", "edge1 200", "edge1 406", "live 302", "edge2 200", "edge2 200", "edge2 406", "live 302", "edge3 200"),
            server.asked.take(10),
        )
        // The segments are asked where the playlist was found.
        assertTrue(playlists[2].baseUri, playlists[2].baseUri.endsWith("/edge/2/1.m3u8"))
    }

    /** The channel's address refuses too: the error is told, and each later try is one request. */
    @Test
    fun whenTheChannelRefusesTooTheErrorIsTold() {
        start()
        until("two playlists") { playlists.size >= 2 }
        server.closed = true
        until("errors") { errors.size >= 3 }
        assertEquals(listOf("edge1 406", "live 403", "live 403", "live 403"), server.asked.drop(3).take(4))
        // The channel answers again: it goes on by itself.
        server.closed = false
        until("a third playlist") { playlists.size >= 3 }
    }
}
