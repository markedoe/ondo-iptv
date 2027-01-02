package com.markedoe.ondo.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
import androidx.media3.datasource.TransferListener
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.core.playback.ReadAheadRules.Pressure
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The reserve of a film against a server that cuts, waits, refuses or drips, over real connections. One second of a real
 * film is 10 ms here: the server cuts every 300 ms, and is back after 10, 120 or 400.
 */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
class ReadAheadTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    private val server = FilmServer()
    private val store = TestStore()
    private val address: Uri = Uri.parse(server.address)
    private val connected = AtomicInteger()
    private val most = AtomicInteger()

    /** In place of the next connections. */
    @Volatile private var breaks: (() -> Throwable)? = null

    @Volatile private var agent = "Example/1"

    /** In place of what a connection gives. */
    @Volatile private var breaksReading: (() -> Throwable)? = null

    /** Counted from the app's side: a server sees the end of a connection a moment later. */
    private val ahead = ReadAhead(store, SCALE) { spec ->
        breaks?.let { throw it() }
        val stream = FilmConnection(spec, FilmIdentity(agent, mapOf("X-List" to "kept")))
        object : FilmStream by stream {
            override fun open(): FilmStream.Opened {
                most.accumulateAndGet(connected.incrementAndGet(), ::maxOf)
                return stream.open()
            }

            override fun read(buffer: ByteArray, most: Int): Int {
                breaksReading?.let { throw it() }
                return stream.read(buffer, most)
            }

            override fun close() {
                stream.close()
                connected.decrementAndGet()
            }
        }
    }

    @After
    fun end() {
        ahead.close()
        server.close()
        eventually("the memory is given back") { store.out.get() == 0 }
    }

    /** Never used by a film. */
    private object Nothing : DataSource {
        override fun open(dataSpec: DataSpec): Long = throw IOException("direct")

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = throw IOException("direct")

        override fun close() = Unit

        override fun getUri(): Uri? = null

        override fun addTransferListener(transferListener: TransferListener) = Unit
    }

    private fun opened(at: Long = 0, from: DataSource = ahead.factory { Nothing }.createDataSource()): DataSource =
        from.also { it.open(DataSpec.Builder().setUri(address).setPosition(at).build()) }

    /** Reads [count] bytes from [at] as a film of [bytesPerMs] plays them (0: at once); the longest wait of a read, in ms. */
    private fun plays(source: DataSource, at: Long, count: Long, bytesPerMs: Int = 0): Long {
        val buffer = ByteArray(16 * 1024)
        val began = System.nanoTime()
        var done = 0L
        var longest = 0L
        while (done < count) {
            val asked = System.nanoTime()
            val got = source.read(buffer, 0, minOf(buffer.size.toLong(), count - done).toInt())
            longest = maxOf(longest, (System.nanoTime() - asked) / 1_000_000)
            if (got == C.RESULT_END_OF_INPUT) fail("The film ends at ${at + done}")
            for (i in 0 until got) if (buffer[i] != FilmServer.byteAt(at + done + i)) fail("Another byte at ${at + done + i}")
            done += got
            if (bytesPerMs > 0) {
                val due = done / bytesPerMs - (System.nanoTime() - began) / 1_000_000
                if (due > 0) Thread.sleep(due)
            }
        }
        return longest
    }

    private fun state() = checkNotNull(ahead.playing(null, 0))

    private fun eventually(what: String, within: Long = 5_000, holds: () -> Boolean) {
        val until = System.currentTimeMillis() + within
        while (!holds()) {
            if (System.currentTimeMillis() > until) fail(what)
            Thread.sleep(5)
        }
    }

    private fun cutsEvery300(awayMs: Long) {
        server.lifeMs = 300
        server.awayMs = awayMs
        server.bytesPerMs = 40 * 1024
        ahead.film(address)
        val source = opened()
        // The reserve fills while the first connection lives.
        eventually("the reserve fills") { state().aheadBytes >= 8 * MB }
        plays(source, 0, server.length, bytesPerMs = 12 * 1024)
        assertEquals("the end of the film", C.RESULT_END_OF_INPUT, source.read(ByteArray(10), 0, 10))
        assertTrue("cut: ${server.starts}", server.starts.size >= 3)
        assertEquals("none reached the player", 0, state().shownCuts)
        assertTrue(state().hiddenCuts >= 2)
        assertEquals("one connection at a time", 1, most.get())
        assertEquals("each from where the last ended, never from the start", server.starts.sorted(), server.starts.toList())
        source.close()
    }

    @Test fun cutsWithAnImmediateReturnAreNotSeen() = cutsEvery300(10)

    @Test fun cutsOfTwelveSecondsAreNotSeen() = cutsEvery300(120)

    @Test fun cutsOfFortySecondsAreNotSeen() = cutsEvery300(400)

    @Test
    fun theFirstBytesDoNotWaitForTheReserve() {
        server.bytesPerMs = 64
        ahead.film(address)
        val source = opened()
        val asked = System.nanoTime()
        plays(source, 0, 1_000)
        assertTrue((System.nanoTime() - asked) / 1_000_000 < 1_000)
        assertEquals("what Media3 asks of its source", address, source.uri)
        assertEquals(listOf("${server.length}"), source.responseHeaders["Content-Length"])
        assertEquals("the playlist's own headers", true, server.heads.single().let { "X-List: kept" in it && "User-Agent: Example/1" in it })
        source.close()
    }

    @Test
    fun aJumpInTheReserveAsksNothingAndOneOutsideAsksAtOnce() {
        ahead.film(address)
        val source = opened()
        plays(source, 0, 3L * MB)
        eventually("the reserve fills") { state().aheadBytes >= 8 * MB }
        source.close()
        opened(at = 2L * MB, from = source)
        plays(source, 2L * MB, MB.toLong())
        source.close()
        opened(at = 6L * MB, from = source)
        plays(source, 6L * MB, MB.toLong())
        assertEquals(listOf(0L), server.starts.toList())
        source.close()
        opened(at = 20L * MB, from = source)
        plays(source, 20L * MB, MB.toLong())
        assertEquals(listOf(0L, 20L * MB), server.starts.toList())
        assertEquals("never two at once", 1, most.get())
        source.close()
    }

    /** Out of the reserve, two presses of Back lost minutes of it and waited for a provider slow to start again. */
    @Test
    fun twoStepsBackAskNothingAndKeepWhatIsAhead() {
        store.memory = 96L * MB
        server.length = 96L * MB
        ahead.film(address)
        val source = opened()
        // 512 KB a second; the player holds 20 s ahead of the picture, as its own buffer does.
        val second = 512L * 1024
        fun tick() = checkNotNull(ahead.playing(server.length * 1_000 / second, 20_000))
        for (megabyte in 0 until 50L) {
            plays(source, megabyte * MB, MB.toLong())
            tick()
        }
        eventually("minutes are ahead") { tick().aheadBytes >= 20L * MB }
        val end = 50L * MB + state().aheadBytes
        source.close()
        // The picture is at 50 MB less 20 s: two steps of 10 s before it, and the second the player opens early.
        val back = 50L * MB - 41 * second
        opened(at = back, from = source)
        assertEquals("nothing is asked", listOf(0L), server.starts.toList())
        assertTrue("what was ahead is still there", back + state().aheadBytes >= end)
        plays(source, back, 4L * MB)
        source.close()
    }

    /** All it has is behind the picture, and the device gives no more: what is behind makes room, or the film stops for good. */
    @Test
    fun aDeviceShortOfMemoryAtTheWrongMomentPlaysOn() {
        store.memory = 96L * MB
        server.length = 96L * MB
        server.bytesPerMs = 40 * 1024
        ahead.film(address)
        val source = opened()
        val second = 512L * 1024
        fun tick() = ahead.playing(server.length * 1_000 / second, 0)
        // The player takes everything as it comes: nothing is ahead.
        for (megabyte in 0 until 16L) {
            plays(source, megabyte * MB, MB.toLong())
            tick()
        }
        store.pressure = Pressure.SHORT
        val at = java.util.concurrent.atomic.AtomicLong(16)
        val player = thread(isDaemon = true) {
            runCatching {
                while (at.get() < 48) {
                    plays(source, at.get() * MB, MB.toLong())
                    tick()
                    at.incrementAndGet()
                }
            }
        }
        player.join(15_000)
        assertEquals("the film goes on", 48L, at.get())
        source.close()
    }

    @Test
    fun aJumpDuringACutIsServedFromTheReserveOrAsksAtOnce() {
        server.lifeMs = 100
        server.awayMs = 3_000
        server.bytesPerMs = 40 * 1024
        ahead.film(address)
        val source = opened()
        eventually("cut") { server.starts.size == 2 }
        val held = state().aheadBytes
        assertTrue("$held", held > 2 * MB)
        source.close()
        opened(at = held - MB, from = source)
        assertTrue("from the reserve", plays(source, held - MB, MB / 2L) < 1_000)
        source.close()
        // Outside: the request in the way is ended, the new one waits for the server alone.
        server.lifeMs = Long.MAX_VALUE
        opened(at = 20L * MB, from = source)
        plays(source, 20L * MB, MB.toLong())
        assertEquals(20L * MB, server.starts.last())
        source.close()
    }

    @Test
    fun aRefusalReachesThePlayerOnlyOnceTheReserveIsPlayed() {
        server.lifeMs = 100
        server.bytesPerMs = 40 * 1024
        ahead.film(address)
        val source = opened()
        server.refusal = "403 Forbidden"
        eventually("refused twice more, then rarely") { server.starts.size >= 3 }
        val held = state().aheadBytes
        plays(source, 0, held)
        val error = runCatching { source.read(ByteArray(10), 0, 10) }.exceptionOrNull()
        assertEquals("the server's own answer", 403, (error as InvalidResponseCodeException).responseCode)
        source.close()
        // From here on the player asks, and is told.
        val asked = server.starts.size
        val again = runCatching { opened(at = held, from = source) }.exceptionOrNull()
        assertEquals(403, (again as InvalidResponseCodeException).responseCode)
        Thread.sleep(200)
        assertEquals("one request for one asked", asked + 1, server.starts.size)
        server.refusal = null
        server.lifeMs = Long.MAX_VALUE
        opened(at = held, from = source)
        plays(source, held, MB.toLong())
        source.close()
    }

    @Test
    fun theFirstAnswerIsThePlayersWhateverItIs() {
        ahead.film(address)
        for (status in listOf(403, 404, 406, 503)) {
            server.refusal = "$status No\r\nRetry-After: 7"
            val error = runCatching { opened() }.exceptionOrNull() as InvalidResponseCodeException
            assertEquals(status, error.responseCode)
            assertEquals("7", error.headerFields.entries.first { it.key.equals("Retry-After", true) }.value.first())
        }
        assertEquals(4, server.starts.size)
    }

    @Test
    fun aServerWithoutRangesIsAskedAgainByThePlayerOnly() {
        server.ranges = false
        server.lifeMs = 60
        server.bytesPerMs = 40 * 1024
        ahead.film(address)
        val source = opened()
        eventually("cut, asked again") { server.starts.size == 2 }
        eventually("and let go of") { !state().connected }
        val held = state().aheadBytes
        plays(source, 0, held)
        assertTrue(runCatching { source.read(ByteArray(10), 0, 10) }.exceptionOrNull() is IOException)
        assertEquals(1, state().shownCuts)
        source.close()
        server.lifeMs = Long.MAX_VALUE
        // A file that cannot be sought is opened from its start: a new request, not what was read before.
        val asked = server.starts.size
        opened(from = source)
        assertEquals(asked + 1, server.starts.size)
        plays(source, 0, held)
        source.close()
        server.lifeMs = 60
        ahead.film(address)
        opened(from = source)
        eventually("cut again") { server.starts.size == asked + 3 && !state().connected }
        plays(source, 0, state().aheadBytes)
        assertTrue(runCatching { source.read(ByteArray(10), 0, 10) }.isFailure)
        source.close()
        server.lifeMs = Long.MAX_VALUE
        // The film from its start, passed over up to there, as Media3 does.
        opened(at = held, from = source)
        plays(source, held, MB.toLong())
        source.close()
    }

    @Test
    fun anotherLengthIsAnotherFile() {
        server.lifeMs = 60
        server.bytesPerMs = 40 * 1024
        ahead.film(address)
        val source = opened()
        server.length = 23L * MB
        eventually("cut, asked again, let go of") { server.starts.size == 2 && !state().connected }
        val held = state().aheadBytes
        plays(source, 0, held)
        assertTrue(runCatching { source.read(ByteArray(10), 0, 10) }.isFailure)
        source.close()
    }

    @Test
    fun aSilentServerIsLeftForAnotherConnection() {
        server.bytesPerMs = 40 * 1024
        ahead.film(address)
        val source = opened()
        plays(source, 0, MB.toLong())
        eventually("some ahead") { state().aheadBytes > 2 * MB }
        server.silent = true
        thread(isDaemon = true) {
            Thread.sleep(400)
            server.silent = false
        }
        // Twice a second in the app: the player's own watch.
        val held = state().aheadBytes
        eventually("asked again") { state().aheadBytes >= 0 && server.starts.size >= 2 }
        eventually("and goes on") { state().aheadBytes > held }
        plays(source, MB.toLong(), held)
        assertEquals(0, state().shownCuts)
        source.close()
    }

    @Test
    fun twoFilmsInARowNeverHoldTwoConnections() {
        server.bytesPerMs = 1024
        ahead.film(address)
        val first = opened()
        plays(first, 0, 100_000)
        val other = Uri.parse(server.address + "?other")
        ahead.film(other)
        assertTrue("the first is told", runCatching { plays(first, 100_000, 8L * MB) }.exceptionOrNull() is IOException)
        val second = ahead.factory { Nothing }.createDataSource()
        second.open(DataSpec(other))
        plays(second, 0, 100_000)
        assertEquals(2, server.starts.size)
        first.close()
        plays(second, 100_000, 100_000)
        second.close()
        // A channel next: nothing stays open.
        ahead.film(null)
        eventually("the memory goes") { store.out.get() == 0 }
        assertEquals("direct", runCatching { opened() }.exceptionOrNull()?.message)
    }

    @Test
    fun aScreenLeftBehindGivesItsConnectionToTheOneThatOpens() {
        ahead.film(address)
        val behind = opened()
        plays(behind, 0, 100_000)
        val front = ReadAhead(TestStore(), SCALE) { FilmConnection(it, FilmIdentity("Example/1", emptyMap())) }
        front.film(address)
        val source = front.factory { Nothing }.createDataSource()
        opened(from = source)
        plays(source, 0, 100_000)
        assertTrue("told once it reads again", runCatching { behind.read(ByteArray(10), 0, 10) }.exceptionOrNull() is IOException)
        source.close()
        behind.close()
        front.close()
    }

    @Test
    fun closingDuringACutAsksNothingMore() {
        server.lifeMs = 60
        server.refusal = null
        ahead.film(address)
        val source = opened()
        eventually("cut") { state().aheadBytes > 0 && server.starts.size >= 1 }
        server.refusal = "503 Busy"
        eventually("asked again") { server.starts.size >= 2 }
        source.close()
        ahead.close()
        val asked = server.starts.size
        Thread.sleep(300)
        assertTrue(server.starts.size <= asked + 1)
        assertEquals("direct", runCatching { opened() }.exceptionOrNull()?.message)
    }

    @Test
    fun aFilmOpenedAgainAfterAFailureStartsFromNothing() {
        ahead.film(address)
        val source = opened()
        plays(source, 0, MB.toLong())
        source.close()
        ahead.film(address)
        opened(from = source)
        plays(source, 0, MB.toLong())
        assertEquals("what was there may be what failed", listOf(0L, 0L), server.starts.toList())
        source.close()
    }

    @Test
    fun behindTheAppNothingIsAskedAgain() {
        server.lifeMs = 60
        server.bytesPerMs = 40 * 1024
        ahead.film(address)
        val source = opened()
        ahead.suspend(true)
        Thread.sleep(300)
        assertEquals(1, server.starts.size)
        ahead.suspend(false)
        eventually("asked again") { server.starts.size >= 2 }
        source.close()
    }

    @Test
    fun aProviderThatCutsIsReadInTurnsRatherThanCut() {
        server.length = 400L * MB
        store.memory = 48L * MB
        server.lifeMs = 60
        server.bytesPerMs = 200 * 1024
        ahead.film(address)
        val source = opened()
        // A film of 2 MB a second of the test's time: the reserve lasts longer than it is worth staying connected for.
        val rate = server.length * 1_000L / (2 * MB)
        eventually("cut twice") { state().requests >= 3 }
        server.lifeMs = Long.MAX_VALUE
        eventually("full, and let go of") {
            val now = checkNotNull(ahead.playing(rate, 0))
            now.aheadBytes > 30 * MB && !now.connected
        }
        val asked = server.starts.size
        val full = state().aheadBytes
        plays(source, 0, full / 2)
        Thread.sleep(50)
        assertEquals("half is left: nothing asked", asked, server.starts.size)
        plays(source, full / 2, full / 4)
        eventually("a quarter left: asked again") { server.starts.size == asked + 1 }
        eventually("and full again") { state().aheadBytes > 30 * MB }
        source.close()
    }

    @Test
    fun aProviderSlowerThanTheFilmForAWhileIsCoveredByTheReserveAndThenNamed() {
        val notes = mutableListOf<String>()
        val watch = ReadAheadWatch(com.markedoe.ondo.diagnostics.DiagnosticsSink.None, notes::add)
        fun moment(at: Long, received: Long, reading: Long, aheadMs: Long, hidden: Int = 0, connected: Boolean = true) = watch.sample(
            at,
            ReadAhead.State(aheadMs * 2_000, aheadMs, 0, 1, hidden, 0, 900, received, reading, connected, false, 2_000_000),
            0,
        )
        // Half of what the film needs, for minutes: read without a pause.
        for (second in 0L..120) moment(second * 1_000, second * 1_000_000, second * 1_000, 60_000 - second * 500)
        assertTrue("$notes", notes.first().startsWith("the provider is slower than the film: 8000 kbit/s received, 16000 kbit/s needed"))
        notes.clear()
        // Fast while it answers, away most of the time.
        for (second in 200L..320) moment(second * 1_000, 200_000_000 + second * 1_000_000, second * 50, 60_000 - (second - 200) * 500, connected = second % 4 == 0L)
        assertTrue("$notes", notes.single().startsWith("the provider's cuts outlast the reserve"))
    }

    /** A start and a jump empty the reserve by nature: that says nothing of the provider, unless it lasts. */
    @Test
    fun aReserveEmptiedByAJumpIsNotLow() {
        val notes = mutableListOf<String>()
        val watch = ReadAheadWatch(com.markedoe.ondo.diagnostics.DiagnosticsSink.None, notes::add)
        fun moment(second: Double, received: Double, reading: Double, ahead: Double, jumps: Int, hidden: Int = 0, connected: Boolean = true) = watch.sample(
            (second * 1_000).toLong(),
            ReadAhead.State(
                (ahead * 2_000_000).toLong(), (ahead * 1_000).toLong(), 0, 1, hidden, 0, 900, (received * 1_000_000).toLong(), (reading * 1_000).toLong(),
                connected, false, 2_000_000, jumps = jumps,
            ),
            0,
        )
        // A minute with the reserve full, then a jump out of it: half a second later it fills, five times faster than the film.
        for (i in 0..120) moment(i / 2.0, 100.0 + i, i / 20.0, 50.0, jumps = 1)
        for (i in 1..40) moment(60 + i / 2.0, 220.0 + i * 5, 6 + i / 2.0, (i - 2.0).coerceIn(0.0, 50.0), jumps = 2)
        assertEquals(emptyList<String>(), notes)
        // Another jump, and the provider gives half of what the film needs from then on: said, once it has had its time.
        for (i in 1..38) moment(80 + i / 2.0, 420.0 + i / 2.0, 26 + i / 2.0, 1.0, jumps = 3)
        assertEquals(emptyList<String>(), notes)
        for (i in 39..50) moment(80 + i / 2.0, 420.0 + i / 2.0, 26 + i / 2.0, 1.0, jumps = 3)
        assertTrue("$notes", notes.single().startsWith("the provider is slower than the film: 8000 kbit/s received"))
        notes.clear()
        // A jump, and a provider that is away most of the time.
        for (i in 1..50) moment(200 + i / 2.0, 500.0 + i, 60 + i / 20.0, 1.0, jumps = 4, connected = i % 4 == 0)
        assertTrue("$notes", notes.single().startsWith("the provider's cuts outlast the reserve"))
    }

    /** It answers all the time, fast enough, and was never away: whatever is left, no cut is to blame. */
    @Test
    fun noCutIsNamedWhereThereWasNone() {
        val notes = mutableListOf<String>()
        val watch = ReadAheadWatch(com.markedoe.ondo.diagnostics.DiagnosticsSink.None, notes::add)
        for (second in 0L..100) {
            watch.sample(
                second * 1_000,
                // The cuts of long before are not these.
                ReadAhead.State(0, if (second < 30) 30_000 else 2_000, 0, 1, 0, 3, 0, second * 2_400_000, second * 1_000, true, false, 2_000_000),
                0,
            )
        }
        assertEquals(emptyList<String>(), notes)
    }

    /** What the watch is told: a start, a jump in the reserve or out of it and a return to the app count, a cut does not. */
    @Test
    fun onlyTheViewersMovesCountAsJumps() {
        server.lifeBytes = 10L * MB
        ahead.film(address)
        val source = opened()
        eventually("cut, and read on") { state().requests >= 2 }
        plays(source, 0, 2L * MB)
        assertEquals("the start", 1, state().jumps)
        source.close()
        opened(at = 5L * MB, from = source)
        assertEquals("in the reserve", 2, state().jumps)
        source.close()
        opened(at = 20L * MB, from = source)
        assertEquals("out of it", 3, state().jumps)
        plays(source, 20L * MB, MB.toLong())
        ahead.suspend(true)
        ahead.suspend(false)
        plays(source, 21L * MB, MB.toLong())
        assertEquals("back in the app", 4, state().jumps)
        source.close()
    }

    @Test
    fun aSlowProviderIsPlayedFromTheReserveUntilItIsOver() {
        store.memory = 24L * MB
        ahead.film(address)
        val source = opened()
        eventually("full") { state().aheadBytes >= 20 * MB }
        source.close()
        ahead.film(null)
        eventually("gone") { store.out.get() == 0 }
        server.length = 40L * MB
        server.bytesPerMs = 100 * 1024
        ahead.film(address)
        opened(from = source)
        eventually("full") { state().aheadBytes >= 20 * MB }
        server.bytesPerMs = 6 * 1024
        assertTrue("half the film's speed, not seen", plays(source, 0, 30L * MB, bytesPerMs = 12 * 1024) < 500)
        source.close()
    }

    @Test
    fun theDevicesMemoryIsReadWrittenAndGivenBack() {
        val device = DeviceReserve(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        // Robolectric's shared memory reaches into Java's own classes, which some versions refuse.
        val works = runCatching { android.os.SharedMemory.create(null, 4_096).close() }.isSuccess
        org.junit.Assume.assumeTrue(works)
        val piece = checkNotNull(device.piece())
        piece.write(ReservePiece.SIZE - 3, byteArrayOf(1, 2, 3), 3)
        val back = ByteArray(3)
        piece.read(ReservePiece.SIZE - 3, back, 0, 3)
        assertEquals(listOf<Byte>(1, 2, 3), back.toList())
        piece.release()
        piece.release()
        assertTrue(runCatching { piece.read(0, back, 0, 1) }.exceptionOrNull() is IOException)
        assertNull(ahead.playing(1_000, 0))
    }

    /** Anything thrown on the reserve's thread would close the app. */
    @Test
    fun whateverGoesWrongIsAnErrorOfTheFilm() {
        ahead.film(address)
        val source = ahead.factory { Nothing }.createDataSource()
        val all = listOf({ IllegalArgumentException("a header") }, { ClassCastException("not http") }, { OutOfMemoryError("none") }, { StackOverflowError() })
        for (one in all) {
            breaks = one
            assertTrue("${one()}", runCatching { opened(from = source) }.exceptionOrNull() is IOException)
            source.close()
            breaks = null
            store.fails = one
            // Its own thread's memory does for the first pieces, or the film fails; neither ends the thread.
            runCatching { opened(from = source).also { plays(it, 0, 10L) } }.exceptionOrNull()?.let { assertTrue("$it", it is IOException) }
            source.close()
            store.fails = null
            ahead.film(address)
            opened(from = source)
            plays(source, 0, 3L * MB)
            breaksReading = one
            assertTrue("${one()}, once the reserve is played", runCatching { plays(source, 3L * MB, 20L * MB) }.exceptionOrNull() is IOException)
            breaksReading = null
            source.close()
            ahead.film(address)
        }
        opened(from = source)
        plays(source, 0, MB.toLong())
        source.close()
    }

    @Test
    fun aHeaderOrAnAddressTheSystemRefusesIsAnErrorOfTheFilm() {
        ahead.film(address)
        val source = ahead.factory { Nothing }.createDataSource()
        // Android refuses the first, Java the second.
        for (name in listOf("T\u00e9l\u00e9/1", "Example\n1")) {
            agent = name
            runCatching { opened(from = source) }.exceptionOrNull()?.let { assertTrue("$it", it is IOException) }
            source.close()
        }
        agent = "Example/1"
        opened(from = source)
        plays(source, 0, MB.toLong())
        source.close()
        for (odd in listOf("rtmp://example.com/film", "udp://239.0.0.1:1234", "ftp://example.com/film.mkv", "nothing")) {
            val request = DataSpec(Uri.parse(odd))
            val error = runCatching { FilmConnection(request, FilmIdentity("Example/1", emptyMap())).open() }.exceptionOrNull()
            assertTrue("$odd: $error", error is IOException)
            ahead.film(request.uri)
            assertEquals("whoever opened it before still does", "direct", runCatching { source.open(request) }.exceptionOrNull()?.message)
        }
        server.refusal = "302 Found\r\nLocation: rtmp://example.com/film"
        ahead.film(address)
        assertTrue(runCatching { opened(from = source) }.exceptionOrNull() is IOException)
    }

    /** The connection was closed on purpose, and the server gives the film from its start only: told, never frozen. */
    @Test
    fun aReserveReadInTurnsThatCannotBeTakenUpIsAnError() {
        for (change in listOf({ server.ranges = false }, { server.length -= MB })) {
            server.ranges = true
            server.length = 400L * MB
            store.memory = 48L * MB
            server.lifeMs = 60
            ahead.film(null)
            ahead.film(address)
            val source = opened()
            val rate = server.length * 1_000L / (2 * MB)
            eventually("cut twice") { state().requests >= 3 }
            server.lifeMs = Long.MAX_VALUE
            eventually("full, and let go of") { checkNotNull(ahead.playing(rate, 0)).run { aheadBytes > 30 * MB && !connected } }
            change()
            assertTrue("told", runCatching { plays(source, 0, 100L * MB) }.exceptionOrNull() is IOException)
            source.close()
        }
    }

    @Test
    fun aStopAServerWithoutRangesCannotEndIsAnError() {
        for (stop in listOf({ ahead.suspend(true) }, { ahead.shrink(atOnce = true) })) {
            server.ranges = false
            server.bytesPerMs = 10 * 1024
            ahead.film(address)
            val source = opened()
            plays(source, 0, 100_000)
            stop()
            eventually("the connection goes") { connected.get() == 0 || server.starts.size > 1 }
            ahead.suspend(false)
            assertTrue("told", runCatching { plays(source, 100_000, 20L * MB) }.exceptionOrNull() is IOException)
            source.close()
            opened(at = 100_000, from = source)
            plays(source, 100_000, 100_000)
            source.close()
        }
    }

    @Test
    fun behindTheAppTheConnectionAndTheMemoryGoAndThePlayerAsksNothing() {
        server.bytesPerMs = 10 * 1024
        ahead.film(address)
        val source = opened()
        plays(source, 0, 3L * MB)
        ahead.suspend(true)
        eventually("closed, seen from the server") { connected.get() == 0 && server.open.get() == 0 }
        eventually("all of the memory") { store.out.get() == 0 }
        val sent = server.sent
        source.close()
        var opened = false
        val player = thread {
            opened(at = 5L * MB, from = source)
            opened = true
        }
        Thread.sleep(200)
        assertEquals("the player's requests included", 1, server.starts.size)
        assertEquals(sent, server.sent)
        assertTrue(!opened)
        ahead.suspend(false)
        player.join(5_000)
        assertTrue(opened)
        plays(source, 5L * MB, MB.toLong())
        assertEquals(listOf(0L, 5L * MB), server.starts.toList())
        source.close()
    }

    /** Back in the app: the film goes on from the byte the player had read, without its being told. */
    @Test
    fun aFilmGoesOnAfterItsMemoryWent() {
        ahead.film(address)
        val source = opened()
        plays(source, 0, 3L * MB)
        ahead.shrink(atOnce = true)
        plays(source, 3L * MB, MB.toLong())
        ahead.suspend(true)
        eventually("all of the memory") { store.out.get() == 0 }
        ahead.suspend(false)
        plays(source, 4L * MB, server.length - 4 * MB)
        assertEquals(C.RESULT_END_OF_INPUT, source.read(ByteArray(10), 0, 10))
        // At its end, nothing is asked again for what is over.
        val asked = server.starts.size
        ahead.suspend(true)
        ahead.suspend(false)
        assertEquals(C.RESULT_END_OF_INPUT, source.read(ByteArray(10), 0, 10))
        assertEquals(asked, server.starts.size)
        source.close()
    }

    /** Between two films nothing is held, and one shortage does not follow the viewer into the next episode. */
    @Test
    fun oneShortageIsNotTheNextFilms() {
        ahead.film(address)
        val source = opened()
        eventually("full") { state().memoryBytes >= 14L * MB }
        store.pressure = Pressure.SEVERE
        eventually("Android closes apps: given back at once") { state().memoryBytes <= 6L * MB }
        plays(source, 0, 10L * MB)
        store.pressure = Pressure.NONE
        source.close()
        ahead.film(Uri.parse(server.address + "?next"))
        source.open(DataSpec(Uri.parse(server.address + "?next")))
        eventually("measured again") { state().memoryBytes >= 14L * MB }
        source.close()
        ahead.forget()
        eventually("a film closed holds nothing") { store.out.get() == 0 }
    }

    @Test
    fun aShortageThatLastsIsGivenHalf() {
        ahead.film(address)
        val source = opened()
        eventually("full") { state().memoryBytes >= 14L * MB }
        store.pressure = Pressure.SHORT
        plays(source, 0, server.length, bytesPerMs = 24 * 1024)
        assertTrue("${state()}", state().memoryBytes <= 8L * MB)
        assertEquals(0, state().shownCuts)
        source.close()
    }

    @Test
    fun aNetworkThatCountsIsReadAMinuteAheadOnly() {
        store.metered = true
        store.memory = 48L * MB
        server.length = 400L * MB
        ahead.film(address)
        val source = opened()
        // 100 kB a second: a minute is 6 MB.
        val durationMs = server.length * 1_000L / 100_000
        ahead.playing(durationMs, 0)
        Thread.sleep(300)
        val held = checkNotNull(ahead.playing(durationMs, 0)).aheadBytes
        assertTrue("$held", held in 5L * MB..17L * MB)
        store.metered = false
        eventually("another network: as before") { state().aheadBytes > 30 * MB }
        source.close()
    }

    /** Refused for a while, then taken up again, unseen. */
    @Test
    fun aRefusalThatEndsIsNotSeen() {
        server.lifeMs = 100
        server.bytesPerMs = 40 * 1024
        ahead.film(address)
        val source = opened()
        server.refusal = "403 Forbidden"
        eventually("asked for longer than the first seconds") { server.starts.size >= 5 }
        val asked = server.starts.size
        Thread.sleep(150)
        assertTrue("rarely", server.starts.size <= asked + 1)
        server.refusal = null
        server.lifeMs = Long.MAX_VALUE
        val held = state().aheadBytes
        plays(source, 0, held, bytesPerMs = (held / 1_000).toInt())
        plays(source, held, server.length - held)
        assertEquals(0, state().shownCuts)
        source.close()
    }

    @Test
    fun connectionsThatBringNextToNothingAreNotAskedForWithoutEnd() {
        store.memory = 32L * MB
        server.lifeBytes = 8L * MB
        ahead.film(address)
        val source = opened()
        eventually("the first") { state().aheadBytes >= 8 * MB }
        server.lifeBytes = 1_000
        eventually("given up", within = 15_000) {
            val asked = server.starts.size
            Thread.sleep(400)
            asked == server.starts.size
        }
        assertTrue("${server.starts.size}", server.starts.size in 5..10)
        assertTrue("told once it is played", runCatching { plays(source, 0, 20L * MB) }.exceptionOrNull() is IOException)
        source.close()
    }

    @Test
    fun answersThatAreNotWhatWasAsked() {
        // The answer gives a part of the film: the rest is asked for.
        server.gives = 5L * MB
        ahead.film(address)
        val source = opened(at = MB.toLong())
        plays(source, MB.toLong(), server.length - MB)
        assertEquals(C.RESULT_END_OF_INPUT, source.read(ByteArray(10), 0, 10))
        source.close()
        // It starts earlier: what comes before is passed over for the player, and never taken for the film.
        server.gives = Long.MAX_VALUE
        server.startsEarlier = 1_000
        ahead.film(address)
        opened(at = 5L * MB, from = source)
        plays(source, 5L * MB, MB.toLong())
        source.close()
        server.lifeBytes = 6L * MB
        ahead.film(address)
        opened(from = source)
        assertTrue("another byte is never played", runCatching { plays(source, 0, 20L * MB) }.exceptionOrNull() is IOException)
        source.close()
    }

    @Test
    fun aPackedAnswerIsUnpacked() {
        server.length = 300_000
        server.packs = true
        ahead.film(address)
        val source = ahead.factory { Nothing }.createDataSource()
        assertEquals(C.LENGTH_UNSET.toLong(), source.open(DataSpec(address)))
        plays(source, 0, 300_000)
        assertEquals(C.RESULT_END_OF_INPUT, source.read(ByteArray(10), 0, 10))
        source.close()
    }

    /** The quiet watchdog counts what comes, a freeze is judged by what the player took. */
    @Test
    fun whatComesAndWhatThePlayerTakesAreCountedApart() {
        val received = java.util.concurrent.atomic.AtomicLong()
        val delivered = java.util.concurrent.atomic.AtomicLong()
        ahead.received = { received.addAndGet(it.toLong()) }
        ahead.delivered = { delivered.addAndGet(it.toLong()) }
        ahead.film(address)
        val source = opened()
        plays(source, 0, 100_000)
        eventually("full") { received.get() >= 14L * MB }
        assertEquals(100_000, delivered.get())
        source.close()
        server.ranges = false
        received.set(0)
        ahead.film(address)
        opened(at = 8L * MB, from = source)
        assertTrue("what is passed over comes too", received.get() >= 8L * MB)
        source.close()
    }

    /** A new player opens the film as the one before did (its start, its index at the end), then goes where it was. */
    @Test
    fun aNewPlayerOpensTheFilmFromTheReserve() {
        server.length = 60L * MB
        store.memory = 32L * MB
        val index = server.length - 200_000
        ahead.film(address)
        val first = opened()
        fun start(source: DataSource) {
            plays(source, 0, 50_000)
            source.close()
            opened(at = index, from = source)
            plays(source, index, 200_000)
            assertEquals(C.RESULT_END_OF_INPUT, source.read(ByteArray(10), 0, 10))
            source.close()
            opened(at = 20L * MB, from = source)
        }
        start(first)
        plays(first, 20L * MB, 4L * MB)
        eventually("full") { state().aheadBytes >= 20 * MB }
        val asked = server.starts.size
        assertEquals("start, index, place", 3, asked)
        first.close()
        ahead.film(address, keep = true)
        // Even while the provider is away.
        server.refusal = "503 Busy"
        val second = opened()
        start(second)
        plays(second, 20L * MB, 20L * MB)
        assertEquals(asked, server.starts.size)
        second.close()
        // One that plays from the film's start after all.
        server.refusal = null
        ahead.film(address, keep = true)
        val third = opened()
        plays(third, 0, 6L * MB)
        third.close()
        // Its source in question: from nothing.
        val before = server.starts.size
        ahead.film(address)
        start(opened())
        assertEquals(before + 3, server.starts.size)
    }

    /** The player is told as the reserve runs out, and opens again: the answer on its way then serves it, for good. */
    @Test
    fun anAnswerThatComesOnceThePlayerWasToldLeavesNothingBehind() {
        server.bytesPerMs = 40 * 1024
        server.lifeBytes = 3L * MB
        ahead.film(address)
        val source = opened()
        server.holds = true
        eventually("cut, asked again") { server.starts.size == 2 }
        server.lifeBytes = Long.MAX_VALUE
        plays(source, 0, 3L * MB)
        assertTrue("told", runCatching { source.read(ByteArray(10), 0, 10) }.exceptionOrNull() is IOException)
        source.close()
        server.holds = false
        eventually("answered") { state().connected }
        opened(at = 3L * MB, from = source)
        plays(source, 3L * MB, MB.toLong())
        ahead.suspend(true)
        eventually("closed") { connected.get() == 0 }
        ahead.suspend(false)
        var done = false
        val player = thread { runCatching { plays(source, 4L * MB, 2L * MB); done = true } }
        player.join(3_000)
        assertTrue("the film goes on", done)
        source.close()
    }

    /** The first bytes go to the player before the device is asked anything. */
    @Test
    fun nothingIsMeasuredBeforeTheFirstBytes() {
        for (at in listOf(0L, 9L * MB)) {
            var early = 0
            var came = 0L
            ahead.received = { came += it }
            store.onAsked = { if (came == 0L) early++ }
            ahead.film(null)
            eventually("nothing held") { store.out.get() == 0 }
            came = 0
            server.answerMs = 30
            ahead.film(address)
            val source = opened(at = at)
            plays(source, at, 1_000)
            assertEquals(0, early)
            eventually("and it is afterwards") { state().memoryBytes >= 14L * MB }
            source.close()
        }
    }

    /** A device that refuses to say what memory or network it has: the film plays, with the smallest reserve. */
    @Test
    fun aDeviceThatSaysNothingOfItselfPlaysTheFilm() {
        store.onAsked = { throw SecurityException("not told") }
        ahead.film(address)
        plays(opened(), 0, 9L * MB)
    }

    @Test
    fun aScreenLeftBehindIsNotWaitedFor() {
        val shortest = (1..5).minOf {
            ahead.film(address)
            plays(opened(), 0, 100_000)
            val front = ReadAhead(TestStore(), SCALE) { FilmConnection(it, FilmIdentity("Example/1", emptyMap())) }
            front.film(address)
            val source = front.factory { Nothing }.createDataSource()
            val asked = System.nanoTime()
            opened(from = source)
            ((System.nanoTime() - asked) / 1_000_000).also {
                source.close()
                front.close()
            }
        }
        assertTrue("$shortest ms", shortest < 40)
    }

    /** What was just given back takes a moment to show; and a shortage that is over is not for the whole film. */
    @Test
    fun aShortageIsAnsweredOnceAndForgottenAfterAMinute() {
        store.memory = 64L * MB
        server.length = 400L * MB
        ahead.film(address)
        val source = opened()
        eventually("full") { state().memoryBytes >= 60L * MB }
        store.pressure = Pressure.SEVERE
        eventually("half goes") { state().memoryBytes <= 32L * MB }
        // Five seconds are 50 ms here: read at once, once only.
        store.pressure = Pressure.NONE
        Thread.sleep(150)
        assertTrue("${state()}", state().memoryBytes in 28L * MB..32L * MB)
        plays(source, 0, 40L * MB, bytesPerMs = 50 * 1024)
        eventually("measured again after a minute") { state().memoryBytes >= 60L * MB }
        source.close()
    }

    /** The film's start was kept aside, and is in the reserve too: nothing to wait for between the two. */
    @Test
    fun aNewPlayerThatReadsPastTheKeptStartFindsTheRest() {
        // At the real pace: the wait that must not be is a second.
        val ahead = ReadAhead(store) { FilmConnection(it, FilmIdentity("Example/1", emptyMap())) }
        fun held() = checkNotNull(ahead.playing(null, 0)).aheadBytes
        store.memory = 32L * MB
        server.length = 60L * MB
        ahead.film(address)
        val source = opened(from = ahead.factory { Nothing }.createDataSource())
        plays(source, 0, 50_000)
        eventually("its first piece") { held() >= 3L * MB }
        source.close()
        opened(at = server.length - 100_000, from = source)
        plays(source, server.length - 100_000, 100_000)
        source.close()
        // The film from its first pieces: the reserve starts where what is kept ends.
        opened(at = 2L * MB, from = source)
        plays(source, 2L * MB, MB.toLong())
        eventually("full") { held() >= 20 * MB }
        source.close()
        val asked = server.starts.size
        ahead.film(address, keep = true)
        val again = opened(from = ahead.factory { Nothing }.createDataSource())
        val longest = plays(again, 0, 6L * MB)
        assertEquals(asked, server.starts.size)
        assertTrue("$longest ms", longest < 500)
        again.close()
        ahead.close()
    }

    private companion object {
        const val MB = 1024 * 1024
        const val SCALE = 0.01
    }
}
