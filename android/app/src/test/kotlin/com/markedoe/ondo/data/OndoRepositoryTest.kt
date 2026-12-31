package com.markedoe.ondo.data

import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.core.library.PlaceholderNames
import com.markedoe.ondo.core.model.EpgProgram
import com.markedoe.ondo.core.net.HttpClient
import com.markedoe.ondo.core.net.HttpException
import com.markedoe.ondo.core.sync.SyncPlaylist
import com.markedoe.ondo.core.sync.SyncSnapshot
import com.markedoe.ondo.ui.CategoryFilter
import com.markedoe.ondo.ui.MovieAwards
import com.markedoe.ondo.ui.UiMappers
import java.util.concurrent.LinkedBlockingDeque
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Serves fixed answers by URL; anything else is a 404. */
class FakeHttp(private val answers: Map<String, String>) : HttpClient {
    /** Guides are asked for on threads of their own: the list is read from the test's. */
    val requests: MutableList<Pair<String, Map<String, String>>> = java.util.Collections.synchronizedList(mutableListOf())

    override suspend fun get(url: String, headers: Map<String, String>): ByteArray {
        requests += url to headers
        return answers[url]?.encodeToByteArray() ?: throw HttpException.BadStatus(404)
    }
}

/** Playlists end to end: download, parse, persist, restore, library, playback requests. */
class OndoRepositoryTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val folder = TemporaryFolder()

    private val list = "http://provider.example.com/list.m3u"
    private val catalogue = """
        #EXTM3U
        #EXTINF:-1 tvg-id="news.test" group-title="News",Test News
        http://provider.example.com/news.m3u8
        #EXTINF:5400 group-title="Movies | Drama",Quiet Water (2021)
        http://provider.example.com/quiet.mp4
        #EXTINF:6000 group-title="Movies | Drama",Long Road (2020)
        http://provider.example.com/road.mp4
        #EXTINF:2700 group-title="Series | Drama",Harbor S01E01
        http://provider.example.com/h101.mp4
        #EXTINF:2700 group-title="Series | Drama",Harbor S01E02
        http://provider.example.com/h102.mp4
    """.trimIndent()

    private val clock = 1_760_000_000_000L

    /** Files are read and written on the test's dispatcher: nothing outlives the test (its folder is deleted). */
    private fun TestScope.repository(http: HttpClient = FakeHttp(mapOf(list to catalogue))) =
        OndoRepository(AppStore(folder.root), http, backgroundScope, now = { clock }, io = StandardTestDispatcher(testScheduler))

    // runTest skips virtual time, so waits on real work (files, parsing) must not use withTimeout / delay.
    private suspend fun OndoRepository.awaitState(condition: (OndoState) -> Boolean): OndoState = state.first(condition)

    /**
     * What is on disk once the pending saves ran. They are queued on the test's dispatcher (the repository's
     * `io`), so running every pending task writes them: no polling, no sleep.
     */
    private fun TestScope.disk(): AppStore {
        testScheduler.advanceUntilIdle()
        return AppStore(folder.root)
    }

    @Test
    fun addingAPlaylistLoadsSavesAndActivatesIt() = runTest {
        val repository = repository()
        repository.bootstrap()
        repository.awaitState { it.isReady }

        assertTrue(repository.addPlaylist("Home", list).isSuccess)
        val state = repository.state.value
        assertEquals("Home", state.activePlaylist?.name)
        assertEquals(listOf("Test News"), state.content.channels.map { it.name })
        assertEquals(setOf("Quiet Water", "Long Road"), state.content.movies.map { it.name }.toSet())
        assertEquals(listOf("Harbor"), state.content.series.map { it.name })
        assertFalse(state.isLoading)
        assertNull(state.error)
    }

    /**
     * A playlist added is on screen before its catalogue is written to the device (tens of megabytes on a large panel:
     * Home does not wait for the storage); the add still ends only once it is written.
     */
    @Test
    fun aPlaylistAddedShowsBeforeItsCatalogueIsWritten() = runTest {
        val repository = repository()
        repository.bootstrap()
        repository.awaitState { it.isReady }
        val adding = launch { assertTrue(repository.addPlaylist("Home", list).isSuccess) }
        val shown = repository.awaitState { !it.content.isEmpty }
        val file = folder.root.resolve("content-${shown.activePlaylistId}.json")
        assertFalse("written before it showed", file.exists())
        assertFalse("the add ended before its catalogue was written", adding.isCompleted)
        adding.join()
        assertTrue("written once added", file.isFile)
    }

    /** Back on Welcome while the demo loads cancels the add: the buttons must not stay disabled. */
    @Test
    fun aCancelledAddDoesNotLeaveTheAppLoading() = runTest {
        val silent = object : HttpClient {
            override suspend fun get(url: String, headers: Map<String, String>): ByteArray = awaitCancellation()
        }
        val repository = repository(silent)
        repository.bootstrap()
        repository.awaitState { it.isReady }
        val adding = launch { repository.addPlaylist("Home", list) }
        repository.awaitState { it.isLoading }
        adding.cancel()
        adding.join()
        assertFalse(repository.state.value.isLoading)
        assertTrue(repository.state.value.playlists.isEmpty())
    }

    /**
     * Runs the repository's work only when the test says so: the test acts between two of its steps. Nothing runs on
     * another thread, so a step is there or not, at once: a test never waits on a clock for one.
     */
    private class StepDispatcher : CoroutineDispatcher() {
        // Thread-safe: work the repository hands to the system's own threads (files) comes back here from them.
        private val tasks = LinkedBlockingDeque<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            tasks.addLast(block)
        }

        val queued: Int get() = tasks.size

        fun runNext() = requireNotNull(tasks.pollFirst()) { "no step is there" }.run()

        /** The step that came last first: two parses that end in the other order. */
        fun runLast() = requireNotNull(tasks.pollLast()) { "no step is there" }.run()

        fun runAll() {
            while (true) (tasks.pollFirst() ?: return).run()
        }
    }

    /**
     * A parse that ends before the step that asked for it lets go (a fast parse on a thread of its own can): the step
     * goes on with its result at once, and nothing comes back as a step of its own.
     */
    private object ParseEndsFirst : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) = block.run()
    }

    /** Runs the test's tasks (background ones included), the steps and the parses until [done]. */
    private fun TestScope.runSteps(io: StepDispatcher, parsing: StepDispatcher? = null, done: () -> Boolean) {
        repeat(1_000) {
            if (done()) return
            testScheduler.runCurrent()
            parsing?.runAll()
            io.runAll()
        }
        check(done()) { "the repository never got there" }
    }

    /**
     * A start reads its documents in one step off the main thread, and that step itself asks for the saved catalogue:
     * its read does not wait for the main thread, which draws the first screen meanwhile.
     */
    @Test
    fun aStartReadsItsDocumentsInOneStepAndTheCatalogueWithoutTheMainThread() = runTest {
        val seeded = AppStore(folder.root)
        seeded.savePlaylists(listOf(SavedPlaylist("p1", "Home", list, addedAt = clock)))
        seeded.saveSettings(AppSettings(activePlaylistId = "p1"))
        val news = com.markedoe.ondo.core.model.Channel(id = "c1", name = "Test News", categoryId = "live-1", streamUrl = "http://provider.example.com/news.m3u8")
        seeded.saveContent("p1", com.markedoe.ondo.core.model.PlaylistContent(channels = listOf(news), fetchedAt = clock))
        val io = StepDispatcher()
        val repository = OndoRepository(AppStore(folder.root), FakeHttp(emptyMap()), backgroundScope, now = { clock }, io = io, parsing = ParseEndsFirst)
        repository.bootstrap()
        testScheduler.runCurrent() // the start asks for its documents
        assertEquals("one step reads every document", 1, io.queued)
        io.runNext()
        // Nothing has run on the main thread since: the catalogue's read is asked for already.
        assertFalse("ready before the main thread ran", repository.state.value.isReady)
        assertEquals("the catalogue's read is asked for by the step that read the playlists", 1, io.queued)
        runSteps(io) { !repository.state.value.content.isEmpty }
        assertTrue(repository.state.value.isReady)
        assertEquals(listOf("Test News"), repository.state.value.content.channels.map { it.name })
    }

    /**
     * A playlist that arrives by sync while an added one is being shown and saved stays, in memory and on disk. The parse may end
     * after the download step let go ([parseEndsFirst] false: its result comes back as a step) or before (true: the step
     * goes on at once); on a real thread either happens.
     */
    private fun syncedWhileAdding(parseEndsFirst: Boolean) = runTest {
        val io = StepDispatcher()
        val parsing = if (parseEndsFirst) null else StepDispatcher()
        val other = "http://provider.example.com/other.m3u"
        val repository = OndoRepository(
            AppStore(folder.root), FakeHttp(mapOf(list to catalogue, other to catalogue)), backgroundScope, now = { clock }, io = io,
            parsing = parsing ?: ParseEndsFirst,
        )
        repository.bootstrap()
        runSteps(io) { repository.state.value.isReady }
        val adding = launch { repository.addPlaylist("Home", list) }
        testScheduler.runCurrent() // the add asks for its download
        io.runNext() // downloaded; the parse is handed over (or already done)
        parsing?.runNext() // parsed
        if (io.queued > 0) io.runNext() // the parse's result, back as a step of its own
        assertEquals("nothing else waits on the steps", 0, io.queued)
        testScheduler.runCurrent() // the add goes on: its catalogue is put in the app's words, shown, then saved on the writer
        val synced = SyncPlaylist(id = "from-phone", name = "Phone", kind = SyncPlaylist.M3U, url = other, addedAt = clock, updatedAt = clock)
        assertNotNull(repository.mergeSync(SyncSnapshot(device = "phone", playlists = listOf(synced)), "TV"))
        runSteps(io, parsing) { adding.isCompleted }
        assertEquals(setOf("Home", "Phone"), repository.state.value.playlists.map { it.name }.toSet())
        assertEquals("Home", repository.state.value.activePlaylist?.name)
        io.runAll()
        assertEquals(setOf("Home", "Phone"), AppStore(folder.root).loadPlaylists().map { it.name }.toSet())
    }

    @Test
    fun aPlaylistSyncedWhileAnotherIsAddedIsKept() = syncedWhileAdding(parseEndsFirst = false)

    @Test
    fun aPlaylistSyncedWhileAnotherIsAddedIsKeptWhenTheParseEndsFirst() = syncedWhileAdding(parseEndsFirst = true)

    /**
     * Two playlists added at once (a second tap on Save while the first loads): both stay, in memory and on disk,
     * whichever parse ends first.
     */
    private fun twoAddedAtOnce(secondParsedFirst: Boolean) = runTest {
        val io = StepDispatcher()
        val parsing = StepDispatcher()
        val other = "http://provider.example.com/other.m3u"
        val repository = OndoRepository(
            AppStore(folder.root), FakeHttp(mapOf(list to catalogue, other to catalogue)), backgroundScope, now = { clock }, io = io, parsing = parsing,
        )
        repository.bootstrap()
        runSteps(io) { repository.state.value.isReady }
        val first = launch { assertTrue(repository.addPlaylist("Home", list).isSuccess) }
        val second = launch { assertTrue(repository.addPlaylist("Office", other).isSuccess) }
        testScheduler.runCurrent() // both ask for their download
        assertEquals(2, io.queued)
        io.runNext()
        io.runNext() // both downloaded, both parses handed over
        assertEquals(2, parsing.queued)
        if (secondParsedFirst) parsing.runLast() else parsing.runNext()
        parsing.runNext() // both parsed: each continues on the steps' dispatcher
        assertEquals(2, io.queued)
        io.runNext()
        io.runNext() // each has its catalogue: shown, then saved on the writer
        runSteps(io, parsing) { first.isCompleted && second.isCompleted }
        assertEquals(setOf("Home", "Office"), repository.state.value.playlists.map { it.name }.toSet())
        io.runAll()
        assertEquals(setOf("Home", "Office"), AppStore(folder.root).loadPlaylists().map { it.name }.toSet())
    }

    @Test
    fun twoPlaylistsAddedAtOnceAreBothKept() = twoAddedAtOnce(secondParsedFirst = false)

    @Test
    fun twoPlaylistsAddedAtOnceAreBothKeptWhicheverParseEndsFirst() = twoAddedAtOnce(secondParsedFirst = true)

    /** A catalogue too large for the device's memory (an entry-level TV) is an error on screen, not a stop of the app. */
    @Test
    fun aCatalogueTooLargeForTheDeviceIsAnErrorNotAStop() = runTest {
        val tooLarge = object : HttpClient {
            override suspend fun get(url: String, headers: Map<String, String>): ByteArray = throw OutOfMemoryError("Failed to allocate")
        }
        val repository = repository(tooLarge)
        repository.bootstrap()
        repository.awaitState { it.isReady }
        assertTrue(repository.addPlaylist("Home", list).isFailure)
        assertTrue(repository.state.value.playlists.isEmpty())
        assertFalse(repository.state.value.isLoading)
    }

    /** A rating too large for a number ("1e999") must not keep the catalogue from being saved. */
    @Test
    fun anXtreamCatalogueWithARatingOutOfRangeIsSaved() = runTest {
        val panel = object : HttpClient {
            override suspend fun get(url: String, headers: Map<String, String>): ByteArray {
                if (!url.contains("/player_api.php")) throw HttpException.BadStatus(404)
                return when (Regex("[?&]action=([^&]+)").find(url)?.groupValues?.get(1)) {
                    null -> """{"user_info":{"username":"demo","auth":1,"status":"Active"},"server_info":{}}"""
                    "get_vod_streams" -> """[{"stream_id":1,"name":"Quiet Water","category_id":"1","rating":"1e999"},""" +
                        """{"stream_id":2,"name":"Long Road","category_id":"1","rating_5based":"${"9".repeat(400)}"}]"""
                    else -> "[]"
                }.encodeToByteArray()
            }
        }
        val repository = repository(panel)
        repository.bootstrap()
        repository.awaitState { it.isReady }
        assertTrue(repository.addPlaylist("Panel", "http://panel.example.com", "demo", "secret").isSuccess)
        val id = requireNotNull(repository.state.value.activePlaylistId)
        assertEquals(listOf("Quiet Water", "Long Road"), disk().loadContent(id)?.movies?.map { it.name })
    }

    /** The last error that stopped the app is read at start, for Settings → About. */
    @Test
    fun theLastCrashIsReadAtStart() = runTest {
        CrashLog.record(java.io.File(folder.root, CrashLog.FILE_NAME), "Ondo test", "main", IllegalStateException("broken"), at = clock - 60_000)
        val repository = repository()
        repository.bootstrap()
        val crash = requireNotNull(repository.awaitState { it.isReady }.lastCrash)
        assertEquals(clock - 60_000, crash.at)
        assertTrue(crash.report.contains("java.lang.IllegalStateException: broken"))
    }

    @Test
    fun aRestartRestoresPlaylistsCatalogueAndLibraryWithoutDownloading() = runTest {
        val first = repository()
        first.bootstrap()
        first.awaitState { it.isReady }
        first.addPlaylist("Home", list)
        val movie = first.state.value.content.movies.first()
        first.toggleFavorite(ItemKind.MOVIE, movie.id, movie.name, null)
        val request = first.playRequest(movie)!!
        first.recordProgress(request.progressKey!!, 600.0, 5_400.0)
        val saved = disk().loadLibrary()
        assertEquals(600.0, saved.history.first().position, 0.0)
        assertTrue(saved.isFavorite(first.state.value.activePlaylistId!!, ItemKind.MOVIE, movie.id))

        val offline = FakeHttp(emptyMap())
        val second = repository(offline)
        second.bootstrap()
        val restored = second.awaitState { it.isReady && it.content.movies.isNotEmpty() }
        assertEquals("Home", restored.activePlaylist?.name)
        assertTrue(restored.library.isFavorite(restored.activePlaylistId!!, ItemKind.MOVIE, movie.id))
        assertEquals(600.0, restored.library.continueWatching(restored.activePlaylistId!!).single().position, 0.0)
        assertTrue("the cached catalogue is fresh: no download", offline.requests.isEmpty())
    }

    /**
     * After the system killed the app in the background, it can recreate the player alone: the progress it
     * saves before the library is loaded must not replace the favourites and the history.
     */
    @Test
    fun progressSavedBeforeTheLibraryLoadsKeepsTheLibrary() = runTest {
        val favorite = Favorite("p1", ItemKind.MOVIE, "m1", "Quiet Water", addedAt = clock)
        val watched = WatchEntry("p1", ItemKind.MOVIE, "m2", title = "Long Road", position = 60.0, duration = 6_000.0, lastWatchedAt = clock)
        AppStore(folder.root).saveLibrary(LibraryState(favorites = listOf(favorite), history = listOf(watched)))

        val repository = repository() // nobody called bootstrap(): only the player exists
        repository.recordProgress(watched.key, 1_200.0, 6_000.0)

        val state = repository.awaitState { it.isReady }
        assertEquals(listOf(favorite), state.library.favorites)
        assertEquals(1_200.0, state.library.progress(watched.key)!!.position, 0.0)
        val saved = disk().loadLibrary()
        assertEquals(listOf(favorite), saved.favorites)
        assertEquals(1_200.0, saved.progress(watched.key)!!.position, 0.0)
    }

    /** The player, opened again alone, changes a setting before the settings are read: the settings are kept. */
    @Test
    fun aSettingChangedBeforeTheSettingsLoadKeepsTheSettings() = runTest {
        AppStore(folder.root).saveSettings(AppSettings(activePlaylistId = "p1", syncOnLocalNetwork = true, syncDeviceId = "d1", vodBuffer = 30))

        val repository = repository() // nobody called bootstrap(): only the player exists
        repository.setVideoScale(VideoScale.FILL)

        val settings = repository.awaitState { it.isReady }.settings
        assertEquals(AppSettings(activePlaylistId = "p1", syncOnLocalNetwork = true, syncDeviceId = "d1", vodBuffer = 30, videoScale = VideoScale.FILL), settings)
        assertEquals(settings, disk().loadSettings())
    }

    /** Up next: the episode after the one playing, none after the last, none for a movie. */
    @Test
    fun theNextEpisodeIsTheOneAfterThePlayingOne() = runTest {
        val repository = repository()
        repository.bootstrap()
        repository.awaitState { it.isReady }
        assertTrue(repository.addPlaylist("Home", list).isSuccess)
        val series = repository.state.value.content.series.single { it.name.startsWith("Harbor") }
        val (first, second) = series.episodes.sortedBy { it.number }
        val playing = requireNotNull(repository.playRequest(series, first))
        assertEquals(series.id to second.id, repository.nextEpisode(playing)?.let { (s, e) -> s.id to e.id })
        assertNull(repository.nextEpisode(requireNotNull(repository.playRequest(series, second))))
        assertNull(repository.nextEpisode(requireNotNull(repository.playRequest(repository.state.value.content.movies.first()))))
    }

    /** An XMLTV guide of [programmes]: channel id, start, end, title. */
    private fun guide(vararg programmes: EpgProgram): String {
        val time = java.time.format.DateTimeFormatter.ofPattern("yyyyMMddHHmmss Z").withZone(java.time.ZoneOffset.UTC)
        val channels = programmes.map { it.channelId }.distinct().joinToString("") { """<channel id="$it"><display-name>$it</display-name></channel>""" }
        val shows = programmes.joinToString("") { """<programme start="${time.format(java.time.Instant.ofEpochMilli(it.start))}" stop="${time.format(java.time.Instant.ofEpochMilli(it.end))}" channel="${it.channelId}"><title>${it.title}</title></programme>""" }
        return """<?xml version="1.0" encoding="UTF-8"?><tv>$channels$shows</tv>"""
    }

    /**
     * The guide is kept on the device: a launch within 6 hours shows it without downloading it again; an older one, or
     * Refresh, downloads it again; and when the download fails, the kept one is still shown.
     */
    @Test
    fun theGuideIsKeptOnTheDeviceForSixHours() = runTest {
        val guideUrl = "http://provider.example.com/guide.xml"
        val m3u = """
            #EXTM3U url-tvg="$guideUrl"
            #EXTINF:-1 tvg-id="news.test" group-title="News",Test News
            http://provider.example.com/news.m3u8
        """.trimIndent()
        // The clock, the answers and the requests are shared with the guide's own thread: thread-safe holders only.
        val time = java.util.concurrent.atomic.AtomicLong(clock)
        val answers = java.util.concurrent.ConcurrentHashMap<String, String>(
            mapOf(list to m3u, guideUrl to guide(EpgProgram("news.test", clock - 30 * 60_000, clock + 12 * 3_600_000, "Evening News"))),
        )
        val http = object : HttpClient {
            val guides: MutableList<Long> = java.util.Collections.synchronizedList(mutableListOf())
            override suspend fun get(url: String, headers: Map<String, String>): ByteArray {
                if (url == guideUrl) guides += time.get()
                return answers[url]?.encodeToByteArray() ?: throw HttpException.BadStatus(404)
            }
        }
        // Files, parsing and the guide's own work all on the test's scheduler: each step runs when the test runs it, no
        // thread of its own to wait for in real time.
        fun TestScope.launch(): OndoRepository {
            val test = StandardTestDispatcher(testScheduler)
            return OndoRepository(AppStore(folder.root), http, backgroundScope, now = { time.get() }, io = test, parsing = test, guideWork = test, guideFiles = test)
        }
        fun TestScope.until(what: String, done: () -> Boolean) {
            repeat(10_000) {
                if (done()) return
                testScheduler.runCurrent()
            }
            check(done()) { what }
        }
        fun TestScope.saved() {
            repeat(50) { testScheduler.runCurrent() }
            check(folder.root.listFiles().orEmpty().any { it.name.startsWith("guide-") && it.name.endsWith(".json") }) { "the guide was not saved" }
        }
        suspend fun OndoRepository.programme() = awaitState { it.guide != null }.let { state ->
            state.guide!!.programs(state.content.channels.single()).map { it.title }
        }

        val first = launch()
        first.bootstrap()
        first.awaitState { it.isReady }
        assertTrue(first.addPlaylist("Home", list).isSuccess)
        assertEquals(listOf("Evening News"), first.programme())
        assertEquals(1, http.guides.size)
        saved()

        // Launched again an hour later: the kept guide, nothing downloaded.
        time.addAndGet(3_600_000)
        val second = launch()
        second.bootstrap()
        assertEquals(listOf("Evening News"), second.programme())
        repeat(50) { testScheduler.runCurrent() }
        assertEquals(1, http.guides.size)

        // Seven hours after the download: downloaded again.
        time.addAndGet(6 * 3_600_000L)
        val third = launch()
        third.bootstrap()
        third.programme()
        assertEquals(2, http.guides.size)
        saved()

        // Refresh asks for it again, however recent.
        third.refresh()
        until("Refresh did not download the guide again") { http.guides.size >= 3 }
        repeat(50) { testScheduler.runCurrent() }
        assertEquals(3, http.guides.size)

        // Old again and out of reach: the kept guide is shown rather than none.
        answers.remove(guideUrl)
        time.addAndGet(7 * 3_600_000L)
        val fourth = launch()
        fourth.bootstrap()
        assertEquals(listOf("Evening News"), fourth.programme())
        until("the old guide was not asked for again") { http.guides.size >= 4 }
        assertEquals(4, http.guides.size)
    }

    /**
     * A channel with the provider's archive (catch-up): its programme on now starts over, a past one of the archive
     * replays, a live pause resumes where it stopped. A replay keeps its channel, goes in no history, and is no film
     * to resume. Without an archive, or outside it, nothing.
     */
    @Test
    fun aChannelWithAnArchiveRestartsReplaysAndResumesAPause() = runTest {
        val replayList = "http://provider.example.com/replay.m3u"
        val replayGuide = "http://provider.example.com/guide.xml"
        val airing = EpgProgram("news.test", clock - 30 * 60_000, clock + 30 * 60_000, "Evening News")
        val past = EpgProgram("news.test", clock - 3 * 3_600_000, clock - 2 * 3_600_000, "Morning Show")
        val old = EpgProgram("news.test", clock - 5 * 86_400_000L, clock - 5 * 86_400_000L + 3_600_000, "Old Show")
        val later = EpgProgram("news.test", clock + 30 * 60_000, clock + 90 * 60_000, "Late Show")
        val match = EpgProgram("sport.test", clock - 30 * 60_000, clock + 30 * 60_000, "Match")
        val m3u = """
            #EXTM3U url-tvg="$replayGuide"
            #EXTINF:-1 tvg-id="news.test" catchup="shift" catchup-days="3" group-title="News",Test News
            http://provider.example.com/news.m3u8
            #EXTINF:-1 tvg-id="sport.test" group-title="News",Test Sport
            http://provider.example.com/sport.m3u8
        """.trimIndent()
        val repository = repository(FakeHttp(mapOf(replayList to m3u, replayGuide to guide(airing, past, old, later, match))))
        repository.bootstrap()
        repository.awaitState { it.isReady }
        assertTrue(repository.addPlaylist("Home", replayList).isSuccess)
        repository.awaitState { it.guide != null }
        val news = repository.state.value.content.channels.single { it.name == "Test News" }
        val sport = repository.state.value.content.channels.single { it.name == "Test Sport" }
        val library = repository.state.value.library

        assertTrue(repository.canRestart(news.id))
        val restart = requireNotNull(repository.restartRequest(news.id))
        assertEquals("http://provider.example.com/news.m3u8?utc=${airing.start / 1000}&lutc=${clock / 1000}", restart.urls.first())
        assertEquals("Evening News", restart.title)
        assertFalse(restart.isLive)
        assertTrue(restart.isReplay)
        assertEquals(news.id, restart.channelId)
        assertEquals(airing.start, restart.replayStart)
        assertNull("no film to resume", restart.progressKey)
        assertEquals("catch-up", restart.kind)

        val replay = requireNotNull(repository.replayRequest(news, past))
        assertEquals("http://provider.example.com/news.m3u8?utc=${past.start / 1000}&lutc=${clock / 1000}", replay.urls.first())
        assertEquals(past.start, replay.replayStart)
        assertTrue(repository.canReplay(news, past))
        assertFalse("older than the archive", repository.canReplay(news, old))
        assertNull(repository.replayRequest(news, old))
        assertNull("not on yet", repository.replayRequest(news, later))

        val paused = requireNotNull(repository.pausedLiveRequest(news.id, clock - 60_000))
        assertEquals("http://provider.example.com/news.m3u8?utc=${(clock - 60_000) / 1000}&lutc=${clock / 1000}", paused.urls.first())
        assertEquals(clock - 60_000, paused.replayStart)
        assertEquals(news.id, paused.channelId)

        assertFalse(repository.canRestart(sport.id))
        assertNull(repository.restartRequest(sport.id))
        assertNull(repository.replayRequest(sport, match))
        assertNull(repository.pausedLiveRequest(sport.id, clock - 60_000))
        assertEquals("a replay goes in no history", library, repository.state.value.library)
    }

    /** An Xtream panel's archive is asked for in the panel's own time, not in UTC: else another programme plays. */
    @Test
    fun anXtreamReplayStartsInThePanelsTime() = runTest {
        val panel = "http://panel.example.com"
        fun api(action: String? = null) = "$panel/player_api.php?username=viewer&password=secret" + (action?.let { "&action=$it" } ?: "")
        val airing = EpgProgram("news.panel", clock - 30 * 60_000, clock + 30 * 60_000, "Evening News")
        val answers = mapOf(
            api() to """{"user_info":{"username":"viewer","auth":1,"status":"Active"},"server_info":{"url":"panel.example.com","timezone":"Europe/Paris"}}""",
            api("get_live_categories") to """[{"category_id":"1","category_name":"News"}]""",
            api("get_live_streams") to """[{"num":1,"name":"Panel News","stream_id":11,"category_id":"1","epg_channel_id":"news.panel","tv_archive":1,"tv_archive_duration":3}]""",
            api("get_vod_categories") to "[]",
            api("get_vod_streams") to "[]",
            api("get_series_categories") to "[]",
            api("get_series") to "[]",
            "$panel/xmltv.php?username=viewer&password=secret" to guide(airing),
        )
        val repository = repository(FakeHttp(answers))
        repository.bootstrap()
        repository.awaitState { it.isReady }
        assertTrue(repository.addPlaylist("Panel", panel, "viewer", "secret").isSuccess)
        repository.awaitState { it.guide != null }
        val channel = repository.state.value.content.channels.single()
        val restart = requireNotNull(repository.restartRequest(channel.id))
        // 08:23 UTC is 10:23 in Paris in October.
        assertEquals("$panel/timeshift/viewer/secret/60/2025-10-09:10-23/11.m3u8", restart.urls.first())
    }

    @Test
    fun aReminderIsScheduledThenCancelled() = runTest {
        val scheduler = RecordingScheduler()
        val repository = OndoRepository(AppStore(folder.root), FakeHttp(mapOf(list to catalogue)), backgroundScope, now = { clock }, io = StandardTestDispatcher(testScheduler), reminderScheduler = scheduler)
        repository.bootstrap()
        repository.awaitState { it.isReady }
        repository.addPlaylist("Home", list)
        val channel = repository.state.value.content.channels.first()
        val program = EpgProgram("test.news", clock + 3_600_000, clock + 7_200_000, "Evening News")
        repository.toggleReminder(channel, program)
        assertEquals(listOf("Evening News"), repository.state.value.library.reminders.map { it.title })
        assertEquals(listOf("schedule Evening News"), scheduler.calls)
        repository.toggleReminder(channel, program)
        assertTrue(repository.state.value.library.reminders.isEmpty())
        assertEquals(listOf("schedule Evening News", "cancel Evening News"), scheduler.calls)
    }

    private class RecordingScheduler : ReminderScheduler {
        val calls = mutableListOf<String>()

        override fun schedule(reminder: Reminder, now: Long) {
            calls += "schedule ${reminder.title}"
        }

        override fun cancel(reminder: Reminder) {
            calls += "cancel ${reminder.title}"
        }
    }

    /** An awards file made on [generated], with [films] films (the app keeps files of a thousand films or more). */
    private fun awardsJson(generated: String, films: Int = 1_000): String {
        val list = (0 until films).joinToString(",") { """{"titles":["Film $it"],"year":1990,"awards":[["golden-bear",1990,0]]}""" }
        return """{"generated":"$generated","awards":[{"id":"golden-bear","group":"berlin","names":{"en":"Golden Bear"}}],"films":[$list]}"""
    }

    @Test
    fun newerAwardsReplaceTheBundledOnesOnceAWeek() = runTest {
        val url = "https://example.com/awards.json"
        val saved = folder.root.resolve("cache/awards.json")
        val http = FakeHttp(mapOf(url to awardsJson("2099-01-01")))
        fun repository() = OndoRepository(
            AppStore(folder.root), http, backgroundScope, now = { clock }, io = StandardTestDispatcher(testScheduler),
            awardsSource = { awardsJson("2026-01-01", films = 1) }, awardsDownload = AwardsDownload(url, saved),
        )
        val first = repository()
        first.bootstrap()
        assertEquals("2099-01-01", first.awaitState { it.awards.generated == "2099-01-01" }.awards.generated)
        assertTrue("kept for the next launch", saved.exists())
        assertEquals(1, http.requests.size)

        // Next launch, the same week: the download is used, nothing is asked.
        val second = repository()
        second.bootstrap()
        assertEquals("2099-01-01", second.awaitState { it.awards.generated == "2099-01-01" }.awards.generated)
        assertEquals(1, http.requests.size)
    }

    @Test
    fun awardsAreNotDownloadedWhenTurnedOff() = runTest {
        val url = "https://example.com/awards.json"
        val http = FakeHttp(mapOf(url to awardsJson("2099-01-01")))
        AppStore(folder.root).saveSettings(AppSettings(updateAwards = false))
        val repository = OndoRepository(
            AppStore(folder.root), http, backgroundScope, now = { clock }, io = StandardTestDispatcher(testScheduler),
            awardsSource = { awardsJson("2026-01-01", films = 1) }, awardsDownload = AwardsDownload(url, folder.root.resolve("awards.json")),
        )
        repository.bootstrap()
        repository.awaitState { it.awards.generated == "2026-01-01" }
        testScheduler.advanceUntilIdle()
        assertTrue(http.requests.isEmpty())
    }

    @Test
    fun aFailedDownloadSavesNothingAndExplainsWhy() = runTest {
        val repository = repository(FakeHttp(emptyMap()))
        repository.bootstrap()
        repository.awaitState { it.isReady }
        val result = repository.addPlaylist("Broken", list)
        assertTrue(result.isFailure)
        val state = repository.state.value
        assertTrue(state.playlists.isEmpty())
        assertNotNull(state.error)
        repository.clearError()
        assertNull(repository.state.value.error)
    }

    @Test
    fun resumingAMovieStartsWhereItStopped() = runTest {
        val repository = repository()
        repository.bootstrap()
        repository.awaitState { it.isReady }
        repository.addPlaylist("Home", list)
        val movie = repository.state.value.content.movies.first { it.name == "Long Road" }
        val first = repository.playRequest(movie)!!
        assertEquals(0L, first.startPositionMs)
        assertEquals(listOf("http://provider.example.com/road.mp4"), first.urls.take(1))
        repository.recordProgress(first.progressKey!!, 1_200.0, 6_000.0)
        assertEquals(1_200_000L, repository.playRequest(movie)!!.startPositionMs)
        assertEquals(0L, repository.playRequest(movie, fromStart = true)!!.startPositionMs)
    }

    /** The player can be recreated alone after the process was killed: the request carries the buffer settings. */
    @Test
    fun playRequestsCarryTheBufferSettingsAndTheKind() = runTest {
        val repository = repository()
        repository.bootstrap()
        repository.awaitState { it.isReady }
        repository.addPlaylist("Home", list)
        repository.setLiveBuffer(3)
        repository.setVodBuffer(10)
        val content = repository.state.value.content
        val movie = repository.playRequest(content.movies.first { it.name == "Long Road" })!!
        assertEquals("film", movie.kind)
        assertEquals(10, movie.bufferSeconds)
        val channel = repository.playRequest(content.channels.single())!!
        assertEquals("live channel", channel.kind)
        assertEquals(3, channel.bufferSeconds)
        val series = content.series.single()
        val episode = repository.playRequest(series, repository.details(series).seasons.single().episodes.first())!!
        assertEquals("episode", episode.kind)
        assertEquals(10, episode.bufferSeconds)
        assertEquals(3, disk().loadSettings().liveBuffer)
    }

    @Test
    fun episodesHaveTheirOwnProgress() = runTest {
        val repository = repository()
        repository.bootstrap()
        repository.awaitState { it.isReady }
        repository.addPlaylist("Home", list)
        val series = repository.state.value.content.series.single()
        val details = repository.details(series)
        val (first, second) = details.seasons.single().episodes
        val request = repository.playRequest(series, first)!!
        repository.recordProgress(request.progressKey!!, 900.0, 2_700.0)
        assertEquals(900_000L, repository.playRequest(series, first)!!.startPositionMs)
        assertEquals(0L, repository.playRequest(series, second)!!.startPositionMs)
    }

    @Test
    fun deletingTheActivePlaylistSwitchesToAnother() = runTest {
        val other = "http://other.example.com/list.m3u"
        val repository = repository(FakeHttp(mapOf(list to catalogue, other to catalogue)))
        repository.bootstrap()
        repository.awaitState { it.isReady }
        repository.addPlaylist("First", list)
        repository.addPlaylist("Second", other)
        val second = repository.state.value.activePlaylistId!!
        repository.delete(second)
        val state = repository.awaitState { it.activePlaylist?.name == "First" }
        assertEquals(listOf("First"), state.playlists.map { it.name })
    }

    /**
     * The names the core gives in English show in the app's words, again when its language changes; the saved catalogue
     * keeps the core's, and a catalogue taken off the screen does not come back with another language.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun theCoresNamesShowInTheAppsWordsAndStayInEnglishOnDisk() = runTest {
        fun words(uncategorized: String, episode: String) = PlaceholderNames(uncategorized, "-", "- %1\$d", "- %1\$d", "- %1\$d", "- %1\$d", episode)
        val untitled = """
            #EXTM3U
            #EXTINF:-1,Test News
            http://provider.example.com/news.m3u8
            #EXTINF:2700 group-title="Series | Drama",Harbor S01E02
            http://provider.example.com/h102.mp4
        """.trimIndent()
        val repository = OndoRepository(
            AppStore(folder.root), FakeHttp(mapOf(list to untitled)), backgroundScope, now = { clock }, io = StandardTestDispatcher(testScheduler),
            placeholderNames = words("Non classé", "Épisode %1\$d"),
            parsing = StandardTestDispatcher(testScheduler),
        )
        repository.bootstrap()
        repository.awaitState { it.isReady }
        assertTrue(repository.addPlaylist("Home", list).isSuccess)
        val id = repository.state.value.activePlaylistId!!
        assertEquals(listOf("Non classé"), repository.state.value.content.liveCategories.map { it.name })
        assertEquals(listOf("Uncategorized"), disk().loadContent(id)?.liveCategories?.map { it.name })
        val harbor = repository.state.value.content.series.single()
        assertEquals("Épisode 2", repository.details(harbor).seasons.single().episodes.single().title)

        // Another app language: the catalogue on screen and a series' episodes follow, renamed off the main thread.
        repository.setPlaceholderNames(words("Sin categoría", "Episodio %1\$d"))
        val renamed = repository.awaitState { state -> state.content.liveCategories.map { it.name } == listOf("Sin categoría") }
        val again = renamed.content.series.single()
        assertEquals("Episodio 2", repository.details(again).seasons.single().episodes.single().title)

        repository.delete(id)
        repository.setPlaceholderNames(words("未分类", "第 %1\$d 集"))
        testScheduler.runCurrent() // the renaming, on the test's dispatcher
        assertTrue("a catalogue taken off the screen does not come back", repository.state.value.content.isEmpty)
    }

    /**
     * A catalogue taken off the screen is not kept: on a TV a large one is most of the memory the app has, and it would
     * stay while the next playlist's loads. Nothing the repository holds leads to it (asked of the repository's own
     * objects: a thread of the parsing pool may still point to its last result for a while, out of the app's hands).
     */
    @Test
    fun aCatalogueTakenOffTheScreenIsNotKept() = runTest {
        val repository = repository()
        repository.bootstrap()
        repository.awaitState { it.isReady }
        assertTrue(repository.addPlaylist("Home", list).isSuccess)
        val deleted = repository.state.value.content
        assertFalse(deleted.isEmpty)
        // What the screens build from it: Home's category filter, a detail page's index, Search, the awards.
        UiMappers.index(deleted)
        CategoryFilter.tags(deleted)
        UiMappers.SearchIndex.of(deleted, emptySet())
        MovieAwards.of(repository.state.value)

        repository.delete(repository.state.value.activePlaylistId!!)
        testScheduler.advanceUntilIdle()

        assertTrue(repository.state.value.content.isEmpty)
        assertNull("the deleted playlist's catalogue is still held", pathTo(deleted, from = repository))
        // The screens' indexes are kept in objects, which live as long as the app.
        listOf(UiMappers::class.java, UiMappers.SearchIndex::class.java, CategoryFilter::class.java, MovieAwards::class.java).forEach { type ->
            assertNull("the deleted playlist's catalogue is still held by ${type.simpleName}", pathFromStatics(deleted, type))
        }
    }

    /**
     * What was found in a catalogue (a genre's titles, its posters' facts, its titles' index) goes with it: a TV kept
     * open for days, refreshed every few hours, must not hold each catalogue it replaced.
     */
    @Test
    fun whatWasFoundInACatalogueDoesNotKeepItOnceReplaced() = runTest {
        var time = clock
        val answers = mutableMapOf(list to catalogue)
        val repository = OndoRepository(AppStore(folder.root), FakeHttp(answers), backgroundScope, now = { time }, io = StandardTestDispatcher(testScheduler))
        repository.bootstrap()
        repository.awaitState { it.isReady }
        assertTrue(repository.addPlaylist("Home", list).isSuccess)
        val refreshed = repository.state.value.content
        repository.genreTitles("Drama")
        repository.keptPosterFacts()

        time += 60_000
        // Another list: the same one again is the same catalogue, kept (HeldUnderThePlayerTest).
        answers[list] = catalogue.replace("Quiet Water", "Quieter Water")
        repository.refresh()
        repository.awaitState { it.fetchedAt == time && !it.isLoading }
        assertNotSame(refreshed, repository.state.value.content)
        assertNull("the catalogue before the refresh is still held", pathTo(refreshed, from = repository))
        assertNull("its titles are still held", pathTo(refreshed.movies, from = repository))

        val deleted = repository.state.value.content
        repository.genreTitles("Drama")
        repository.keptPosterFacts()
        repository.delete(repository.state.value.activePlaylistId!!)
        testScheduler.advanceUntilIdle()
        assertNull("the deleted playlist's catalogue is still held", pathTo(deleted, from = repository))
    }

    /** As [pathTo], from the static fields of [type] (an object's properties). */
    private fun pathFromStatics(target: Any, type: Class<*>): String? =
        type.declaredFields.filter { java.lang.reflect.Modifier.isStatic(it.modifiers) && !it.type.isPrimitive }.firstNotNullOfOrNull { field ->
            runCatching { field.isAccessible = true; field.get(null) }.getOrNull()?.let { value -> pathTo(target, from = value)?.let { "${type.simpleName}.${field.name}" + it.removePrefix("repository") } }
        }

    /** The fields leading from [from] to [target] ("repository.a.b"), or null when none does. */
    private fun pathTo(target: Any, from: Any): String? {
        val seen = java.util.IdentityHashMap<Any, Unit>()
        val queue = ArrayDeque(listOf(from to "repository"))
        while (queue.isNotEmpty()) {
            val (value, path) = queue.removeFirst()
            if (value === target) return path
            if (seen.put(value, Unit) != null || value is String || value is Number || value is Class<*>) continue
            val type = value.javaClass
            when {
                type.isArray -> if (type.componentType?.isPrimitive == false) (value as Array<*>).forEachIndexed { i, item -> item?.let { queue += it to "$path[$i]" } }
                value is Map<*, *> && type.name.startsWith("java.") -> value.entries.forEach { (k, v) -> k?.let { queue += it to "$path{key}" }; v?.let { queue += it to "$path{$k}" } }
                value is Iterable<*> && type.name.startsWith("java.") -> value.forEachIndexed { i, item -> item?.let { queue += it to "$path[$i]" } }
                else -> generateSequence(type) { it.superclass }.flatMap { it.declaredFields.asSequence() }
                    .filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) && !it.type.isPrimitive }
                    .forEach { field -> runCatching { field.isAccessible = true; field.get(value) }.getOrNull()?.let { queue += it to "$path.${field.name}" } }
            }
        }
        return null
    }

    @Test
    fun activatingAnotherPlaylistShowsItsCatalogueAndIsRemembered() = runTest {
        val other = "http://other.example.com/list.m3u"
        val news = "#EXTM3U\n#EXTINF:-1 group-title=\"News\",Other News\nhttp://other.example.com/news.m3u8\n"
        val repository = repository(FakeHttp(mapOf(list to catalogue, other to news)))
        repository.bootstrap()
        repository.awaitState { it.isReady }
        repository.addPlaylist("First", list)
        repository.addPlaylist("Second", other)
        val first = repository.state.value.playlists.first { it.name == "First" }

        repository.activate(first.id)
        val state = repository.awaitState { it.content.movies.isNotEmpty() }
        assertEquals("First", state.activePlaylist?.name)
        assertEquals(listOf("Test News"), state.content.channels.map { it.name })
        assertEquals(first.id, disk().loadSettings().activePlaylistId)
    }

    @Test
    fun settingsArePersisted() = runTest {
        val repository = repository()
        repository.bootstrap()
        repository.awaitState { it.isReady }
        repository.setShowAdultCategories(true)
        val saved = disk().loadSettings()
        assertTrue(saved.showAdultCategories)
    }

    @Test
    fun playlistNamesDefaultToTheHost() {
        assertEquals("provider.example.com", OndoRepository.hostName("http://www.provider.example.com/get.php"))
        assertEquals("Playlist", OndoRepository.hostName("not a url"))
    }

    /** At start, Home waits for the saved catalogue rather than calling the playlist empty (and the splash screen stays). */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aRestartIsRestoringUntilTheSavedCatalogueIsRead() = runTest {
        val first = repository()
        first.bootstrap()
        first.awaitState { it.isReady }
        first.addPlaylist("Home", list)
        assertFalse(first.state.value.isRestoring)
        disk()

        val second = repository(FakeHttp(emptyMap()))
        val seen = mutableListOf<OndoState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { second.state.collect { seen += it } }
        second.bootstrap()
        second.awaitState { it.content.movies.isNotEmpty() }
        val ready = seen.filter { it.isReady }
        assertTrue("restoring from the first ready state", ready.first().isRestoring)
        assertTrue("never ready, empty and quiet", ready.none { it.content.isEmpty && !it.isRestoring && !it.isLoading })
        assertFalse(second.state.value.isRestoring)
    }

    @Test
    fun aFirstLaunchHasNothingToRestore() = runTest {
        val repository = repository()
        repository.bootstrap()
        assertFalse(repository.awaitState { it.isReady }.isRestoring)
    }
}
