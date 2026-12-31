package com.markedoe.ondo.diagnostics

import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import coil3.EventListener
import coil3.decode.DataSource
import coil3.request.ImageRequest
import androidx.test.core.app.ApplicationProvider
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.core.net.HttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * What Live diagnostics measures of the app's speed (docs/DIAGNOSTICS.md): the summaries' figures, the bounded list kept
 * before a session, and nothing recorded in an ordinary build or while it is off.
 */
@RunWith(AndroidJUnit4::class)
class SpeedDiagnosticsTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    private var now = 10_000L

    /** Keeps what it is told, as it would be sent. */
    private class Told : DiagnosticsSink {
        val events = ArrayList<JsonObject>()
        override val isOn: Boolean get() = true

        override fun event(type: DiagEvent, vararg fields: Pair<String, Any?>) {
            events += DiagnosticsJson.event(DiagnosticsEvent(0, type, fields))
        }

        fun of(type: DiagEvent): List<JsonObject> = events.filter { it["type"]!!.jsonPrimitive.content == type.wire }
    }

    private fun JsonObject.number(name: String): Long = getValue(name).jsonPrimitive.long

    private fun JsonObject.word(name: String): String = getValue(name).jsonPrimitive.content

    private val sent = ArrayList<String>()

    private fun session() = DiagnosticsSession("ABCD2345", Anonymizer("salt"), { now }, Dispatchers.Unconfined, { batch ->
        sent += batch
        RelayAnswer.SENT
    })

    private fun sentBy(session: DiagnosticsSession): List<JsonObject> {
        sent.clear()
        runBlocking { session.flush() }
        return sent.flatMap { Json.parseToJsonElement(it).jsonObject["events"]!!.jsonArray }.map { it.jsonObject }
    }

    @Before
    fun ordinaryBuild() = Diag.forget()

    @After
    fun leaveNothing() = Diag.forget()

    @Test
    fun durationsAreSummedUpWithTheirPercentiles() {
        val durations = Durations()
        assertNull("nothing yet", durations.take())
        for (ms in 1L..100L) durations.add(ms)
        assertEquals(Durations.Summary(100, 50, 95, 100), durations.take())
        assertNull("starts again from nothing", durations.take())
        durations.add(7)
        assertEquals(Durations.Summary(1, 7, 7, 7), durations.take())
        // Past the limit, the longest is still told as it is.
        repeat(3) { durations.add(9_000) }
        assertEquals(Durations.Summary(3, 9_000, 9_000, 9_000), durations.take())
    }

    @Test
    fun whatIsKeptBeforeASessionIsBounded() {
        val early = EarlyEvents { now++ }
        repeat(500) { early.add(DiagEvent.REFRESH_END, arrayOf("n" to it)) }
        repeat(500) { early.add(DiagEvent.STARTUP, arrayOf("n" to it)) }
        val kept = early.take()
        assertEquals(EarlyEvents.LAUNCH + EarlyEvents.RECENT, kept.size)
        val refreshes = kept.filter { it.type == DiagEvent.REFRESH_END }.map { it.fields[0].second }
        assertEquals("the latest refreshes", (440 until 500).toList<Any?>(), refreshes)
        val launch = kept.filter { it.type == DiagEvent.STARTUP }.map { it.fields[0].second }
        assertEquals("the launch's first moments", (0 until 30).toList<Any?>(), launch)
        assertTrue("given once", early.take().isEmpty())
    }

    @Test
    fun aSessionBeginsWithTheLaunchThatCameBeforeIt() {
        Diag.keepEarly { now }
        Diag.launchMark("ready", 420, null)
        now += 60_000
        val session = session()
        Diag.begin(session)
        val events = sentBy(session)
        assertEquals(listOf("startup"), events.map { it.word("type") })
        assertEquals("before the session", -60_000L, events[0].number("t"))
        assertEquals(420L, events[0].number("sinceStartMs"))
        Diag.end(session)
        assertFalse(Diag.isOn)
        assertTrue("the next session's list goes on", Diag.keeps)
    }

    @Test
    fun anOrdinaryBuildRecordsNothing() {
        assertFalse(Diag.keeps)
        assertNull(RefreshRecord.start("playlist", "viewer", playing = false))
        Diag.launchMark("ready", 1, null)
        Diag.built("home", System.nanoTime() - 5_000_000_000L, atLaunch = true)
        Diag.stored("titles", System.nanoTime() - 5_000_000_000L, "read")
        Diag.metadataAsked(System.nanoTime(), failed = false)
        val request = ImageRequest.Builder(ApplicationProvider.getApplicationContext<android.content.Context>()).data("https://example.com/a.jpg").build()
        assertSame(EventListener.NONE, Diag.images.listeners.create(request))
        // Nothing of it was kept for a session.
        val session = session()
        Diag.begin(session)
        Diag.summaries(session)
        assertTrue(sentBy(session).isEmpty())
    }

    @Test
    fun offOnlyTheLaunchAndTheRefreshesAreKept() {
        Diag.keepEarly { now }
        Diag.built("home", System.nanoTime() - 1_000_000_000L, atLaunch = true)
        Diag.built("home", System.nanoTime() - 1_000_000_000L, atLaunch = false)
        Diag.stored("titles", System.nanoTime() - 1_000_000_000L, "read")
        PageWatch("Home") { now }.apply { opened(); checkStuck(); closed() }
        Diag.metadataAsked(System.nanoTime(), failed = false)
        RefreshRecord.start("playlist", "viewer", playing = false)!!.end("ok")
        val session = session()
        Diag.begin(session)
        Diag.summaries(session)
        assertEquals(listOf("rows.built", "refresh.start", "refresh.end"), sentBy(session).map { it.word("type") })
    }

    @Test
    fun onlySlowWorkIsSaid() {
        val session = session()
        Diag.begin(session)
        Diag.built("home", System.nanoTime(), atLaunch = true)
        Diag.stored("titles", System.nanoTime(), "read")
        assertTrue(sentBy(session).isEmpty())
        Diag.stored("titles", System.nanoTime() - 300_000_000L, "read")
        val slow = sentBy(session).single()
        assertEquals("titles", slow.word("query"))
        assertTrue(slow.number("ms") >= 300)
    }

    private fun ms(value: Long) = value * 1_000_000L

    private fun FrameStats.drawn(at: Long, took: Long) = frame(ms(at), ms(at + took), ms(took), ms(took / 2), 0)

    @Test
    fun framesAndKeysAreCountedPerScreen() {
        val told = Told()
        var screen = "Home"
        val stats = FrameStats(told, { screen }, refreshHz = 60f)
        repeat(18) { stats.drawn(at = 100L + it * 16, took = 10) }
        stats.drawn(at = 500, took = 50)
        stats.drawn(at = 600, took = 800)
        assertTrue("one summary, not one event per frame", told.events.isEmpty())
        // Another screen: what was counted is the first one's.
        screen = "Movies"
        stats.drawn(at = 2_000, took = 10)
        val home = told.of(DiagEvent.FRAMES).single()
        assertEquals("Home", home.word("screen"))
        assertEquals(20L, home.number("count"))
        assertEquals(10L, home.number("p50Ms"))
        assertEquals(50L, home.number("p95Ms"))
        assertEquals(800L, home.number("maxMs"))
        assertEquals(2L, home.number("slow"))
        assertEquals(1L, home.number("frozen"))
        stats.send()
        assertEquals("Movies", told.of(DiagEvent.FRAMES).last().word("screen"))
        val before = told.events.size
        stats.send()
        assertEquals("nothing moved: nothing said", before, told.events.size)
    }

    @Test
    fun aKeyIsTimedToTheFrameThatShowsIt() {
        val told = Told()
        val stats = FrameStats(told, { "Home" }, refreshHz = 60f)
        stats.key(KeyEvent.KEYCODE_DPAD_DOWN, pressedNanos = ms(1_000), handledNanos = ms(1_020))
        // Begun before the key was answered: not its frame.
        stats.drawn(at = 1_010, took = 16)
        stats.drawn(at = 1_030, took = 30)
        assertTrue(told.of(DiagEvent.KEY_SLOW).isEmpty())
        // Keys faster than the frames: the first waited longest.
        stats.key(KeyEvent.KEYCODE_DPAD_RIGHT, ms(2_000), ms(2_010))
        stats.key(KeyEvent.KEYCODE_DPAD_RIGHT, ms(2_050), ms(2_060))
        stats.drawn(at = 2_300, took = 20)
        val slow = told.of(DiagEvent.KEY_SLOW).single()
        assertEquals(320L, slow.number("ms"))
        assertEquals("right", slow.word("key"))
        // A key that changes nothing, then one that does.
        stats.key(KeyEvent.KEYCODE_DPAD_UP, ms(5_000), ms(5_001))
        stats.key(KeyEvent.KEYCODE_A, ms(6_000), ms(6_001))
        stats.drawn(at = 6_010, took = 10)
        stats.send()
        val keys = told.of(DiagEvent.KEYS).single()
        assertEquals(2L, keys.number("vertical"))
        assertEquals(2L, keys.number("horizontal"))
        assertEquals(1L, keys.number("other"))
        assertEquals(3L, keys.number("measured"))
        assertEquals(1L, keys.number("withoutFrame"))
        assertEquals(60L, keys.number("p50Ms"))
        assertEquals(320L, keys.number("maxMs"))
    }

    /** OK opened a film and Home drew nothing more: it was timed to Home's first frame after the film. */
    @Test
    fun aKeyWhoseScreenIsLeftBeforeItsFrameIsNotTimed() {
        val told = Told()
        val stats = FrameStats(told, { "Home" }, refreshHz = 60f)
        stats.key(KeyEvent.KEYCODE_DPAD_CENTER, ms(1_000), ms(1_010))
        stats.left()
        stats.drawn(at = 379_000, took = 20)
        assertTrue(told.of(DiagEvent.KEY_SLOW).isEmpty())
        stats.key(KeyEvent.KEYCODE_DPAD_DOWN, ms(380_000), ms(380_010))
        stats.drawn(at = 380_020, took = 20)
        stats.send()
        val keys = told.of(DiagEvent.KEYS).single()
        assertEquals("the keys of the screen are timed again", 1L, keys.number("measured"))
        assertEquals(40L, keys.number("maxMs"))
    }

    /** Up at the top of a page that stood still was timed to the next key's frame, 6 seconds later. */
    @Test
    fun aKeyThatChangesNothingIsNotTimedToAnotherThingsFrame() {
        val told = Told()
        val stats = FrameStats(told, { "Home" }, refreshHz = 60f)
        stats.key(KeyEvent.KEYCODE_DPAD_UP, ms(1_000), ms(1_004))
        stats.drawn(at = 7_470, took = 17)
        // Within the second, a late frame is still the key's.
        stats.key(KeyEvent.KEYCODE_DPAD_DOWN, ms(8_000), ms(8_010))
        stats.drawn(at = 8_900, took = 20)
        assertEquals(920L, told.of(DiagEvent.KEY_SLOW).single().number("ms"))
        stats.send()
        val keys = told.of(DiagEvent.KEYS).single()
        assertEquals(1L, keys.number("withoutFrame"))
        assertEquals(1L, keys.number("measured"))
        assertEquals(920L, keys.number("maxMs"))
    }

    /** Both activities say it: Home when the player covers it, the player when it is left. */
    @Test
    fun theActivitiesLetTheKeyGoAsTheyLeaveTheScreen() {
        for (name in listOf("MainActivity.kt", "player/PlayerActivity.kt")) {
            val source = java.io.File("src/main/kotlin/com/markedoe/ondo/$name").readText()
            val onStop = source.substringAfter("override fun onStop() {").substringBefore("\n    }")
            assertTrue(name, "uiRecorder?.left()" in onStop)
        }
    }

    @Test
    fun aStallSaysWhereTheMainThreadWas() {
        val stack = Array(40) { StackTraceElement(if (it % 2 == 0) "android.view.View" else "com.markedoe.ondo.ui.Screen", "step$it", "Screen.kt", it) }
        val lines = MainThreadWatch.lines(stack).map { it.text }
        assertEquals(14, lines.size)
        assertEquals("android.view.View.step0 0", lines[0])
        assertTrue("below the top, the app's own only", lines.drop(6).all { it.startsWith("com.markedoe.ondo.") })
        val told = Told()
        MainThreadWatch(told).stalled(900, listOf(stack, stack))
        val stall = told.events.single()
        assertEquals(900L, stall.number("ms"))
        assertEquals("nothing was masked", 14, stall["stacks"]!!.jsonArray[1].jsonArray.count { it.jsonPrimitive.content != DiagnosticsJson.REMOVED })
        assertTrue("fits in an event", stall.toString().length < 4_096)
    }

    @Test
    fun aPageSaysHowLongItLoaded() {
        val session = session()
        Diag.begin(session)
        val page = PageWatch("MovieDetail") { now }
        page.opened()
        page.enter(PageState.LOADING)
        page.drawn()
        now += 300
        page.leave(PageState.LOADING)
        now += 2_000
        page.closed()
        val events = sentBy(session)
        assertEquals(listOf("page.open", "page.state", "page.state", "page.close"), events.map { it.word("type") })
        assertEquals("CONTENT", events[2].word("to"))
        assertEquals(300L, events[2].number("sinceOpenMs"))
        assertEquals(2_300L, events[3].number("openMs"))
        assertEquals("MovieDetail", Diag.page)
    }

    @Test
    fun aRefreshCountsItsDownloadsAndEndsOnce() {
        val session = session()
        Diag.begin(session)
        val record = RefreshRecord.start("playlist", "viewer", playing = true)
        assertNotNull(record)
        val http = record!!.http(object : HttpClient {
            override suspend fun get(url: String, headers: Map<String, String>) = ByteArray(1_000)
        })
        runBlocking { repeat(3) { http.get("http://panel.example.com/get.php") } }
        record.step("load")
        record.end("ok")
        record.end("canceled")
        val events = sentBy(session)
        assertEquals(listOf("refresh.start", "refresh.end"), events.map { it.word("type") })
        assertEquals("ok", events[1].word("result"))
        assertEquals(3L, events[1].number("requests"))
        assertEquals(3_000L, events[1].number("bytes"))
        assertTrue("loadMs" in events[1])
    }

    @Test
    fun imagesAreCountedByWhereTheyCameFrom() {
        val told = Told()
        val images = ImageStats()
        images.loaded(DataSource.MEMORY_CACHE, 1)
        images.loaded(DataSource.DISK, 20)
        images.loaded(DataSource.NETWORK, 200)
        images.failed()
        images.send(told)
        images.send(told)
        val summary = told.events.single()
        assertEquals(listOf(1L, 1L, 1L, 1L, 0L), listOf("memory", "disk", "network", "failed", "canceled").map { summary.number(it) })
        assertEquals(20L, summary.number("p50Ms"))
        assertEquals(200L, summary.number("maxMs"))
    }
}
