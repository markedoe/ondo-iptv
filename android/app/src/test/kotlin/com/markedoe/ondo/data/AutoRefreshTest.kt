package com.markedoe.ondo.data

import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.core.net.HttpClient
import com.markedoe.ondo.core.net.HttpException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Back in Ondo, the playlist in use is downloaded again once older than the viewer's choice; never with "only when I ask". */
class AutoRefreshTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val folder = TemporaryFolder()

    private val list = "http://provider.example.com/list.m3u"
    private val catalogue = """
        #EXTM3U
        #EXTINF:5400 group-title="Movies | Drama",Quiet Water (2021)
        http://provider.example.com/quiet.mp4
    """.trimIndent()

    private class Http(val body: String) : HttpClient {
        val requested = mutableListOf<String>()
        override suspend fun get(url: String, headers: Map<String, String>): ByteArray {
            requested += url
            if (url.endsWith("list.m3u")) return body.encodeToByteArray()
            throw HttpException.BadStatus(404)
        }
    }

    private var time = 1_760_000_000_000L

    private fun TestScope.device(http: Http) =
        OndoRepository(AppStore(folder.newFolder("tv")), http, backgroundScope, now = { time }, io = StandardTestDispatcher(testScheduler))

    @Test
    fun thePlaylistIsDownloadedAgainOnceOlderThanTheChoice() = runTest {
        val http = Http(catalogue)
        val tv = device(http)
        tv.bootstrap()
        tv.state.first { it.isReady }
        tv.addPlaylist("Home", list)
        tv.state.first { it.content.movies.isNotEmpty() && !it.isLoading }
        fun downloads() = http.requested.count { it == list }
        assertEquals(1, downloads())

        time += 2 * OndoRepository.HOUR_MS
        tv.refreshIfStale()
        assertEquals("a day not passed: kept", 1, downloads())

        time += 23 * OndoRepository.HOUR_MS
        tv.refreshIfStale()
        tv.state.first { !it.isLoading && it.content.fetchedAt == time }
        assertEquals("a day later: downloaded again", 2, downloads())

        tv.setAutoRefreshHours(0)
        time += 200 * OndoRepository.HOUR_MS
        tv.refreshIfStale()
        assertEquals("only when asked", 2, downloads())
    }

    /**
     * A catalogue due for a refresh is not downloaded while something plays (it was: seven requests to the provider and
     * the whole catalogue parsed under the stream), nor in the half minute after; it is once that has passed. A refresh
     * the viewer asks for never waits.
     */
    @Test
    fun aDueRefreshWaitsForThePlayerAndStartsHalfAMinuteAfterIt() = runTest {
        val http = Http(catalogue)
        val tv = device(http)
        tv.bootstrap()
        tv.state.first { it.isReady }
        tv.addPlaylist("Home", list)
        tv.state.first { it.content.movies.isNotEmpty() && !it.isLoading }
        fun downloads() = http.requested.count { it == list }
        assertEquals(1, downloads())

        time += 25 * OndoRepository.HOUR_MS
        tv.playbackStarted("film")
        tv.refreshIfStale()
        testScheduler.runCurrent()
        assertEquals("nothing under the player", 1, downloads())
        assertTrue(tv.holdsRefresh)
        testScheduler.advanceTimeBy(10 * 60_000)
        testScheduler.runCurrent()
        assertEquals("however long it plays", 1, downloads())

        tv.playbackEnded()
        testScheduler.advanceTimeBy(OndoRepository.REFRESH_AFTER_PLAYBACK_MS - 1_000)
        testScheduler.runCurrent()
        assertEquals("not at once", 1, downloads())
        // Asked again as the app comes back in front: still one download, at the same moment.
        tv.refreshIfStale()
        testScheduler.advanceTimeBy(1_000)
        testScheduler.runCurrent()
        tv.state.first { !it.isLoading && it.content.fetchedAt == time }
        assertEquals("half a minute after playback ended", 2, downloads())
        assertFalse(tv.holdsRefresh)

        // The viewer's own refresh starts under the player.
        tv.playbackStarted("film")
        tv.refresh()
        testScheduler.runCurrent()
        tv.state.first { !it.isLoading }
        assertEquals(3, downloads())
        tv.playbackEnded()
    }

    /** Another title started before the half minute is over keeps the refresh waiting. */
    @Test
    fun aRefreshPutOffStaysPutOffWhenAnotherTitleStarts() = runTest {
        val http = Http(catalogue)
        val tv = device(http)
        tv.bootstrap()
        tv.state.first { it.isReady }
        tv.addPlaylist("Home", list)
        tv.state.first { it.content.movies.isNotEmpty() && !it.isLoading }
        time += 25 * OndoRepository.HOUR_MS
        tv.playbackStarted("first")
        tv.refreshIfStale()
        tv.playbackEnded()
        testScheduler.advanceTimeBy(10_000)
        tv.playbackStarted("second")
        testScheduler.advanceTimeBy(5 * 60_000)
        testScheduler.runCurrent()
        assertEquals(1, http.requested.count { it == list })
        assertTrue(tv.holdsRefresh)
        tv.playbackEnded()
        testScheduler.advanceTimeBy(OndoRepository.REFRESH_AFTER_PLAYBACK_MS)
        testScheduler.runCurrent()
        tv.state.first { !it.isLoading && it.content.fetchedAt == time }
        assertEquals(2, http.requested.count { it == list })
    }

    /** A channel holds nothing: its catalogue and its guide refresh under it as they always did. */
    @Test
    fun aChannelPlayingHoldsNoRefresh() = runTest {
        val http = Http(catalogue)
        val tv = device(http)
        tv.bootstrap()
        tv.state.first { it.isReady }
        tv.addPlaylist("Home", list)
        tv.state.first { it.content.movies.isNotEmpty() && !it.isLoading }
        time += 25 * OndoRepository.HOUR_MS
        tv.playbackStarted(null)
        tv.refreshIfStale()
        testScheduler.runCurrent()
        tv.state.first { !it.isLoading && it.content.fetchedAt == time }
        assertEquals(2, http.requested.count { it == list })
        assertFalse(tv.holdsRefresh)
        tv.playbackEnded()
    }
}
