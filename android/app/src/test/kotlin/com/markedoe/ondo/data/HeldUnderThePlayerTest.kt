package com.markedoe.ondo.data

import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.core.model.EpgProgram
import com.markedoe.ondo.core.net.HttpClient
import com.markedoe.ondo.core.net.HttpException
import com.markedoe.ondo.core.sync.SyncKey
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Nothing is refreshed while the player is open (a film, a channel, paused included), whatever asked for it: playlist,
 * guide, TMDb's trending titles, awards; one running when it opens stops. Each runs once after it, not between two titles.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HeldUnderThePlayerTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val folder = TemporaryFolder()

    private val list = "http://provider.example.com/list.m3u"
    private val guideUrl = "http://provider.example.com/guide.xml"
    private val awardsUrl = "https://example.com/awards.json"
    private var time = 1_760_000_000_000L
    private val store by lazy { AppStore(folder.root) }

    private fun list(vararg films: String) = buildString {
        appendLine("""#EXTM3U url-tvg="$guideUrl"""")
        appendLine("""#EXTINF:-1 tvg-id="news.test" group-title="News",News""")
        appendLine("http://provider.example.com/live/news.ts")
        for (film in films) {
            appendLine("""#EXTINF:5400 group-title="Movies | Drama",$film (2021)""")
            appendLine("http://provider.example.com/movie/${film.hashCode()}.mp4")
        }
    }

    private fun guide(programme: EpgProgram): String {
        val format = DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(ZoneOffset.UTC)
        fun at(ms: Long) = format.format(Instant.ofEpochMilli(ms)) + " +0000"
        return """<tv><programme channel="${programme.channelId}" start="${at(programme.start)}" stop="${at(programme.end)}"><title>${programme.title}</title></programme></tv>"""
    }

    private inner class Http : HttpClient {
        val asked = mutableListOf<String>()
        var films = arrayOf("Quiet Water")

        /** The address whose answer waits, and what lets it come. */
        var slow: String? = null
        val answer = CompletableDeferred<Unit>()

        fun count(url: String) = asked.count { it.startsWith(url) }

        override suspend fun get(url: String, headers: Map<String, String>): ByteArray {
            asked += url
            if (url == slow) answer.await()
            return when {
                url == list -> list(*films).encodeToByteArray()
                url == guideUrl -> guide(EpgProgram("news.test", time - 1_800_000, time + 12 * 3_600_000, "Evening News")).encodeToByteArray()
                "/trending/" in url -> """{"results":[]}""".encodeToByteArray()
                else -> throw HttpException.BadStatus(404)
            }
        }
    }

    private fun TestScope.device(http: Http, awards: Boolean = false, playerFirst: Boolean = false): OndoRepository {
        val test = StandardTestDispatcher(testScheduler)
        return OndoRepository(
            store, http, backgroundScope, now = { time }, io = test, parsing = test, guideWork = test, guideFiles = test, matching = test,
            awardsDownload = if (awards) AwardsDownload(awardsUrl, folder.root.resolve("awards.json")) else null,
        ).also { it.bootstrap(); if (playerFirst) it.playerOpened(); testScheduler.runCurrent() }
    }

    private suspend fun TestScope.withPlaylist(http: Http): OndoRepository {
        val tv = device(http)
        tv.addPlaylist("Home", list)
        testScheduler.runCurrent()
        assertNotNull("a guide", tv.state.value.guide)
        return tv
    }

    private fun TestScope.pass(ms: Long) {
        testScheduler.advanceTimeBy(ms)
        testScheduler.runCurrent()
    }

    private val refreshes = listOf(list, guideUrl, awardsUrl, "https://api.themoviedb.org/3/trending")

    /** Every trigger, under a film and under a channel: nothing while the player is open, each once after it. */
    @Test
    fun whateverAsksNothingIsRefreshedUnderThePlayer() {
        val triggers = mapOf<String, Pair<Set<String>, suspend (OndoRepository) -> Unit>>(
            "the viewer" to (setOf(list, guideUrl) to { it.refresh() }),
            "a catalogue too old, back in front" to (setOf(list, guideUrl) to { time += 25 * OndoRepository.HOUR_MS; it.refreshIfStale() }),
            "both" to (setOf(list, guideUrl) to { time += 25 * OndoRepository.HOUR_MS; it.refreshIfStale(); it.refresh(); it.refreshIfStale() }),
            "the trending titles" to (setOf("https://api.themoviedb.org/3/trending") to { it.loadTrending(force = true) }),
        )
        for ((name, trigger) in triggers) for (key in listOf("film", null)) runTest {
            folder.root.listFiles()?.forEach { it.deleteRecursively() }
            store.saveSettings(AppSettings(serviceKeys = listOf(SyncKey(SyncKey.TMDB, "example-token", 1))))
            val http = Http()
            val tv = withPlaylist(http)
            val told = "$name, under ${key ?: "a channel"}"
            tv.playbackStarted(key)
            tv.playerPlaying(true)
            http.asked.clear()
            trigger.second(tv)
            pass(24 * OndoRepository.HOUR_MS)
            assertEquals("$told: asked while it plays", emptyList<String>(), http.asked.filter { url -> refreshes.any(url::startsWith) })
            assertTrue(told, tv.holdsRefresh)
            assertFalse("$told: the indicator", tv.state.value.isLoading || tv.guideLoading.value)
            assertEquals("$told: says that it waits", name in listOf("the viewer", "both"), tv.state.value.refreshWaits)

            // Behind the app, then another title, then closed.
            tv.playbackEnded()
            pass(OndoRepository.REFRESH_AFTER_PLAYBACK_MS * 2)
            tv.playbackStarted("another")
            pass(60_000)
            tv.playerClosed()
            pass(OndoRepository.REFRESH_AFTER_PLAYBACK_MS - 1_000)
            tv.playbackStarted("one more")
            pass(OndoRepository.REFRESH_AFTER_PLAYBACK_MS * 2)
            tv.playerClosed()
            pass(OndoRepository.REFRESH_AFTER_PLAYBACK_MS - 1_000)
            assertEquals("$told: asked between two titles, or at once after", 0, http.asked.count { url -> refreshes.any(url::startsWith) })
            pass(1_000)
            pass(24 * OndoRepository.HOUR_MS)
            for (url in refreshes) {
                val expected = if (url in trigger.first) 1 else 0
                // A catalogue downloaded again may ask for the trending titles too.
                if (url in trigger.first || !url.startsWith("https://api")) assertEquals("$told: $url", expected, http.count(url))
            }
            assertFalse(told, tv.holdsRefresh)
            assertFalse(told, tv.state.value.isLoading || tv.guideLoading.value || tv.state.value.refreshWaits)
        }
    }

    /** Ondo started by its player alone (Android's recents), its catalogue old and its awards due: all of it waits. */
    @Test
    fun aStartUnderThePlayerRefreshesNothing() = runTest {
        val first = Http()
        withPlaylist(first)
        time += 48 * OndoRepository.HOUR_MS
        val http = Http()
        val test = StandardTestDispatcher(testScheduler)
        val tv = OndoRepository(
            store, http, backgroundScope, now = { time }, io = test, parsing = test, guideWork = test, guideFiles = test, matching = test,
            awardsDownload = AwardsDownload(awardsUrl, folder.root.resolve("awards.json")),
        )
        tv.bootstrap()
        tv.playerOpened()
        pass(60_000)
        assertEquals(emptyList<String>(), http.asked)
        assertEquals("the saved catalogue all the same", 1, tv.state.value.content.movies.size)
        assertNull("its guide is not worked out under a film", tv.state.value.guide)
        // A channel: its current programme comes from the kept guide, nothing is downloaded.
        tv.playbackStarted(null)
        pass(OndoRepository.CHANNEL_GUIDE_DELAY_MS)
        assertNotNull(tv.state.value.guide)
        assertEquals(emptyList<String>(), http.asked)
        tv.playerClosed()
        pass(OndoRepository.REFRESH_AFTER_PLAYBACK_MS)
        pass(OndoRepository.HOUR_MS)
        for (url in listOf(list, guideUrl, awardsUrl)) assertEquals(url, 1, http.count(url))
    }

    /** A film started in the middle of a refresh, at each of its steps: it stops, nothing changed, and runs once after. */
    @Test
    fun aRefreshRunningStopsAsThePlayerOpens() {
        for (slow in listOf(list, guideUrl)) runTest {
            folder.root.listFiles()?.forEach { it.deleteRecursively() }
            val http = Http()
            val tv = withPlaylist(http)
            val id = requireNotNull(tv.state.value.activePlaylistId)
            val before = tv.state.value.content
            http.asked.clear()
            http.films = arrayOf("Quiet Water", "Harbor Lights")
            http.slow = slow
            tv.refresh()
            testScheduler.runCurrent()
            assertEquals("the $slow is being downloaded", 1, http.count(slow))
            tv.playerOpened()
            http.answer.complete(Unit)
            http.slow = null
            pass(60_000)
            assertFalse(slow, tv.state.value.isLoading || tv.guideLoading.value)
            assertTrue(slow, tv.holdsRefresh)
            val films = if (slow == list) 1 else 2
            assertEquals("the saved catalogue is whole", films, store.loadContent(id)?.movies?.size)
            assertNotNull("the saved guide is whole", store.loadGuide(id))
            assertEquals(films, tv.state.value.content.movies.size)
            if (slow == list) assertSame("the catalogue on screen", before, tv.state.value.content)

            tv.playbackStarted("film")
            tv.playerClosed()
            pass(OndoRepository.REFRESH_AFTER_PLAYBACK_MS)
            pass(OndoRepository.HOUR_MS)
            assertEquals("the refresh ran once more, whole", 2, tv.state.value.content.movies.size)
            assertEquals(2, store.loadContent(id)?.movies?.size)
            assertEquals("$slow: the playlist", if (slow == list) 2 else 1, http.count(list))
            assertEquals("$slow: the guide", if (slow == list) 1 else 2, http.count(guideUrl))
            assertFalse(tv.holdsRefresh)
        }
    }

    /** The catalogue is on screen and being written as a film starts: the one saved before stays whole, the new one is written after. */
    @Test
    fun aSaveStoppedByThePlayerIsMadeAfterIt() = runTest {
        val http = Http()
        val tv = withPlaylist(http)
        val id = requireNotNull(tv.state.value.activePlaylistId)
        val before = requireNotNull(store.loadContent(id))
        // Stopped at the first bytes, in the middle, at the end.
        for (allowed in listOf(0, 1, 2)) {
            var checks = 0
            val bigger = before.copy(movies = List(2_000) { before.movies.single().copy(id = "m$it") })
            runCatching { store.saveContent(id, bigger) { if (checks++ == allowed) throw kotlinx.coroutines.CancellationException("a film starts") } }
            assertEquals("stopped after $allowed pieces", before.movies, store.loadContent(id)?.movies)
            assertTrue("nothing half written is left", folder.root.listFiles().orEmpty().none { it.name.endsWith(".tmp") })
        }
    }

    /** The very same playlist downloaded again: the catalogue stays the same object, and is not written again. */
    @Test
    fun anUnchangedPlaylistKeepsItsCatalogue() = runTest {
        val http = Http()
        val tv = withPlaylist(http)
        val before = tv.state.value.content
        val writes = store.contentWrites.get()
        time += OndoRepository.HOUR_MS
        tv.refresh()
        pass(1_000)
        assertEquals(2, http.count(list))
        assertSame("the same catalogue", before, tv.state.value.content)
        assertEquals("updated now", time, tv.state.value.fetchedAt)
        assertEquals("written again", writes, store.contentWrites.get())
        // At the next start too: it is not due for a refresh.
        time += 23 * OndoRepository.HOUR_MS
        val again = Http()
        val next = device(again)
        pass(1_000)
        assertEquals(0, again.count(list))
        assertEquals(time - 23 * OndoRepository.HOUR_MS, next.state.value.fetchedAt)

        // One film more: only it is new.
        again.films = arrayOf("Quiet Water", "Harbor Lights")
        val shown = next.state.value.content
        next.refresh()
        pass(1_000)
        assertEquals(2, next.state.value.content.movies.size)
        assertSame(shown.movies.single(), next.state.value.content.movies.first())
        assertSame(shown.channels, next.state.value.content.channels)
        assertEquals(writes + 1, store.contentWrites.get())
    }

    /**
     * A player that failed, or that has played nothing for half an hour in a row, holds nothing any more: what waited runs, and
     * stops again as it plays again. A shorter pause holds, however many there are.
     */
    @Test
    fun aPlayerThatNoLongerPlaysLetsTheRefreshesGo() {
        val idle = OndoRepository.IDLE_PLAYER_MS
        val after = OndoRepository.REFRESH_AFTER_PLAYBACK_MS
        for (key in listOf("film", null)) runTest {
            folder.root.listFiles()?.forEach { it.deleteRecursively() }
            val http = Http()
            val tv = withPlaylist(http)
            http.asked.clear()
            tv.playbackStarted(key)
            tv.playerPlaying(true)
            tv.refresh()
            // It plays for hours, then with pauses.
            pass(5 * OndoRepository.HOUR_MS)
            repeat(3) {
                tv.playerPlaying(false)
                pass(idle - 1_000)
                tv.playerPlaying(true)
                pass(1_000)
            }
            assertEquals("under $key", 0, http.asked.size)

            // Paused for longer, the app left meanwhile: it runs, and the player playing again stops it.
            http.slow = list
            tv.playerPlaying(false)
            pass(60_000)
            tv.playbackEnded()
            pass(idle - 60_000 + after)
            assertEquals("paused for half an hour, $key", 1, http.count(list))
            assertTrue(tv.state.value.isLoading)
            tv.playerPlaying(true)
            assertFalse("stopped as it plays again", tv.state.value.isLoading)
            http.answer.complete(Unit)
            http.slow = null
            pass(OndoRepository.HOUR_MS)
            assertTrue(tv.holdsRefresh)
            assertEquals(1, http.count(list))

            // Then its source fails for good.
            tv.playerFailed()
            pass(after)
            assertEquals("failed, $key", 2, http.count(list))
            pass(60_000)
            assertFalse(tv.holdsRefresh)
            tv.playerClosed()
            pass(OndoRepository.HOUR_MS)
            assertEquals("once", 2, http.count(list))
        }
    }

    /** Opened and never played (a question left on screen): the half hour counts from there. */
    @Test
    fun aPlayerThatNeverPlayedLetsThemGoToo() = runTest {
        val http = Http()
        val tv = withPlaylist(http)
        http.asked.clear()
        tv.playerOpened()
        tv.refresh()
        pass(OndoRepository.IDLE_PLAYER_MS)
        assertEquals(0, http.count(list))
        pass(OndoRepository.REFRESH_AFTER_PLAYBACK_MS)
        assertEquals(1, http.count(list))
    }

    /** Held, or stopped and held again, for more than a day: it runs as soon as nothing plays. The count starts anew once it ran. */
    @Test
    fun aRefreshHeldForMoreThanADayRunsAtOnce() = runTest {
        val http = Http()
        val tv = withPlaylist(http)
        http.asked.clear()
        tv.playbackStarted("film")
        tv.refresh()
        time += 23 * OndoRepository.HOUR_MS
        http.slow = list
        tv.playerClosed()
        testScheduler.runCurrent()
        assertEquals("less than a day: not at once", 0, http.count(list))
        pass(OndoRepository.REFRESH_AFTER_PLAYBACK_MS)
        assertEquals(1, http.count(list))
        // Stopped by the next film: it has waited since the first one.
        tv.playbackStarted("another")
        http.answer.complete(Unit)
        http.slow = null
        time += 2 * OndoRepository.HOUR_MS
        tv.playerClosed()
        testScheduler.runCurrent()
        assertEquals("more than a day: at once", 2, http.count(list))
        pass(60_000)
        assertFalse(tv.holdsRefresh)

        tv.playbackStarted("a third")
        time += 25 * OndoRepository.HOUR_MS
        tv.refresh()
        tv.playerClosed()
        testScheduler.runCurrent()
        assertEquals("held for a moment only", 2, http.count(list))
        pass(OndoRepository.REFRESH_AFTER_PLAYBACK_MS)
        assertEquals(3, http.count(list))
    }

    /** The viewer refreshes just after a film: the work put off waits for that refresh, which another film still stops. */
    @Test
    fun aRefreshAskedJustAfterThePlayerIsNotReplacedByTheHeldWork() = runTest {
        store.saveSettings(AppSettings(serviceKeys = listOf(SyncKey(SyncKey.TMDB, "example-token", 1))))
        val http = Http()
        val tv = withPlaylist(http)
        tv.playbackStarted("film")
        tv.loadTrending(force = true)
        tv.playerClosed()
        http.asked.clear()
        http.slow = list
        tv.refresh()
        pass(OndoRepository.REFRESH_AFTER_PLAYBACK_MS * 2)
        assertEquals("nothing beside it", listOf(list), http.asked)
        assertTrue(tv.state.value.isLoading)

        http.films = arrayOf("Quiet Water", "Harbor Lights")
        tv.playbackStarted("another")
        tv.playerPlaying(true)
        assertFalse("still the one the player stops", tv.state.value.isLoading)
        http.answer.complete(Unit)
        http.slow = null
        pass(OndoRepository.HOUR_MS)
        assertEquals("nothing goes on under the film", 1, tv.state.value.content.movies.size)
        assertEquals(1, http.asked.size)
        tv.playerClosed()
        pass(OndoRepository.REFRESH_AFTER_PLAYBACK_MS)
        pass(60_000)
        assertEquals(2, tv.state.value.content.movies.size)
        assertFalse(tv.holdsRefresh)
    }

    /** Android destroys a player's screen after the next one opened: the new one still holds, and its playback goes on. */
    @Test
    fun aPlayerThatClosesLateDoesNotEndTheHoldOfTheNextOne() = runTest {
        val http = Http()
        val tv = withPlaylist(http)
        http.asked.clear()
        val first = Any()
        val second = Any()
        tv.playbackStarted("film", first)
        tv.playerPlaying(true, first)
        tv.refresh()
        tv.playbackStarted("another", second)
        tv.playerPlaying(true, second)
        tv.playerPlaying(false, first)
        tv.playbackEnded(first)
        tv.playerClosed(first)
        pass(OndoRepository.HOUR_MS)
        assertEquals(0, http.asked.size)
        assertTrue(tv.isPlaying)
        // A failure of the first, late too.
        tv.playerOpened(first)
        tv.playerFailed(first)
        pass(OndoRepository.HOUR_MS)
        assertEquals(0, http.asked.size)

        tv.playerClosed(second)
        assertFalse(tv.isPlaying)
        pass(OndoRepository.REFRESH_AFTER_PLAYBACK_MS)
        assertEquals(1, http.count(list))
    }

    /** Android stops the app between two films: the day a refresh has waited counts on from one start to the next. */
    @Test
    fun theDayCountsFromOneStartToTheNext() = runTest {
        val first = withPlaylist(Http())
        first.playbackStarted("film")
        first.refresh()
        pass(1_000)
        time += 25 * OndoRepository.HOUR_MS
        val http = Http()
        val tv = device(http, playerFirst = true)
        pass(1_000)
        assertTrue(tv.holdsRefresh)
        assertEquals(0, http.asked.size)
        tv.playerClosed()
        testScheduler.runCurrent()
        assertEquals("at once", 1, http.count(list))
        pass(60_000)
        assertFalse(tv.holdsRefresh)
        assertNull("nothing waits any more", store.loadHeldSince())
    }
}
