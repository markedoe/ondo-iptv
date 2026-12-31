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
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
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

    @get:Rule val folder = TemporaryFolder()

    private val server = Server()
    private val store = Store()
    private val address: Uri = Uri.parse(server.address)
    private val connected = AtomicInteger()
    private val most = AtomicInteger()

    /** Counted from the app's side: a server sees the end of a connection a moment later. */
    private val ahead = ReadAhead(store, SCALE) { spec ->
        val stream = FilmConnection(spec, FilmIdentity("Example/1", mapOf("X-List" to "kept")))
        object : FilmStream by stream {
            override fun open(): FilmStream.Opened {
                most.accumulateAndGet(connected.incrementAndGet(), ::maxOf)
                return stream.open()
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

    /** A film whose bytes say where they are, sent at [bytesPerMs] by connections that live [lifeMs]. */
    private class Server : AutoCloseable {
        private val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val address = "http://127.0.0.1:${socket.localPort}/film.mkv"

        @Volatile var length = 24L * MB

        @Volatile var lifeMs = Long.MAX_VALUE

        /** From a cut to the next answer; asked sooner, the server does not answer before. */
        @Volatile var awayMs = 0L

        @Volatile var bytesPerMs = 200 * 1024

        /** Answers instead of the film: a status and its headers. */
        @Volatile var refusal: String? = null

        @Volatile var ranges = true

        @Volatile var silent = false
        val starts: MutableList<Long> = java.util.Collections.synchronizedList(mutableListOf())
        val heads: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())

        @Volatile private var backAt = 0L

        init {
            thread(isDaemon = true) {
                while (!socket.isClosed) {
                    val client = runCatching { socket.accept() }.getOrNull() ?: break
                    thread(isDaemon = true) { runCatching { client.use(::serve) } }
                }
            }
        }

        private fun serve(client: Socket) {
            val input = client.getInputStream().bufferedReader()
            val head = generateSequence { input.readLine()?.takeIf(String::isNotEmpty) }.joinToString("\n")
            if (head.isEmpty()) return
            heads += head
            val from = Regex("Range: bytes=(\\d+)-").find(head)?.groupValues?.get(1)?.toLong() ?: 0
            starts += from
            run {
                Thread.sleep((backAt - System.currentTimeMillis()).coerceAtLeast(0))
                val out = client.getOutputStream()
                refusal?.let {
                    out.write("HTTP/1.1 $it\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    return
                }
                val first = if (ranges) from else 0
                val status = if (ranges && from > 0) "206 Partial Content\r\nContent-Range: bytes $first-${length - 1}/$length" else "200 OK"
                out.write("HTTP/1.1 $status\r\nContent-Length: ${length - first}\r\nConnection: close\r\n\r\n".toByteArray())
                val began = System.currentTimeMillis()
                var at = first
                var due = began.toDouble()
                val block = ByteArray(32 * 1024)
                while (at < length) {
                    while (silent) Thread.sleep(5)
                    val now = System.currentTimeMillis()
                    if (now - began > lifeMs) {
                        backAt = now + awayMs
                        return
                    }
                    val count = minOf(block.size.toLong(), length - at).toInt()
                    for (i in 0 until count) block[i] = byteAt(at + i)
                    out.write(block, 0, count)
                    at += count
                    due = maxOf(due, now - 20.0) + count.toDouble() / bytesPerMs
                    if (due > now + 1) Thread.sleep((due - now).toLong())
                }
            }
        }

        override fun close() = socket.close()
    }

    /** Memory of the test, and a real file; [diskFails] once that many bytes are written. */
    private inner class Store : ReserveStore {
        @Volatile var memory = 16L * MB
        @Volatile var disk = 0L
        @Volatile var diskFails = Long.MAX_VALUE
        val out = AtomicInteger()
        val diskWrites = AtomicInteger()

        override fun memoryBytes() = memory

        override fun mayGrow() = true

        override fun memoryPiece(): ReservePiece {
            out.incrementAndGet()
            return object : ReservePiece() {
                private var bytes: ByteArray? = ByteArray(SIZE)

                override fun write(at: Int, bytes: ByteArray, count: Int) {
                    bytes.copyInto(this.bytes ?: throw IOException(), at, 0, count)
                }

                override fun read(at: Int, into: ByteArray, offset: Int, count: Int) {
                    (bytes ?: throw IOException()).copyInto(into, offset, at, at + count)
                }

                override fun release() {
                    bytes = null
                    out.decrementAndGet()
                }
            }
        }

        override fun diskBytes() = disk

        override fun openDisk(): ReserveStore.Disk {
            val file = ReserveFile(folder.root)
            var written = 0L
            return object : ReserveStore.Disk {
                override fun piece(slot: Int): ReservePiece {
                    val piece = file.piece(slot)
                    return object : ReservePiece() {
                        override val onDisk get() = true

                        override fun write(at: Int, bytes: ByteArray, count: Int) {
                            written += count
                            if (written > diskFails) throw IOException("No space left on device")
                            diskWrites.incrementAndGet()
                            piece.write(at, bytes, count)
                        }

                        override fun read(at: Int, into: ByteArray, offset: Int, count: Int) = piece.read(at, into, offset, count)

                        override fun release() = piece.release()
                    }
                }

                override fun close() = file.close()
            }
        }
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
            for (i in 0 until got) if (buffer[i] != byteAt(at + done + i)) fail("Another byte at ${at + done + i}")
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
    fun aFullDiskChangesNothingForTheFilm() {
        server.lifeMs = 300
        server.awayMs = 100
        server.bytesPerMs = 40 * 1024
        store.memory = 0
        store.disk = 64L * MB
        store.diskFails = 3L * MB + 1_000
        ahead.film(address)
        val source = opened()
        plays(source, 0, server.length, bytesPerMs = 24 * 1024)
        assertTrue("the disk was used", store.diskWrites.get() > 0)
        assertTrue("then left alone", store.diskWrites.get() < 200)
        source.close()
    }

    @Test
    fun theDiskIsUsedOnlyOnceTheMemoryDidNotCoverACut() {
        store.disk = 64L * MB
        server.length = 40L * MB
        ahead.film(address)
        val source = opened()
        eventually("the memory is full") { state().memoryBytes >= 16L * MB }
        Thread.sleep(50)
        assertEquals(0L, state().diskBytes)
        assertEquals(0, store.diskWrites.get())
        // Cut for longer than the memory lasts.
        server.awayMs = 500
        server.lifeMs = 0
        var at = 0L
        while (server.starts.size < 2) {
            plays(source, at, MB / 4L)
            at += MB / 4
        }
        server.lifeMs = Long.MAX_VALUE
        val rest = state().aheadBytes - MB / 2
        plays(source, at, rest)
        at += rest
        eventually("the disk takes the rest") { state().diskBytes >= 4L * MB }
        assertEquals("its file has no name to be found by", 0, folder.root.listFiles()!!.size)
        plays(source, at, server.length - at)
        source.close()
        ahead.film(null)
        eventually("nothing left") { store.out.get() == 0 }
    }

    @Test
    fun aRefusalReachesThePlayerOnlyOnceTheReserveIsPlayed() {
        server.lifeMs = 100
        server.bytesPerMs = 40 * 1024
        ahead.film(address)
        val source = opened()
        server.refusal = "403 Forbidden"
        eventually("refused twice more, then left alone") { server.starts.size >= 3 }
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
        ahead.film(address)
        val source = opened()
        plays(source, 0, MB.toLong())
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
        val front = ReadAhead(Store(), SCALE) { FilmConnection(it, FilmIdentity("Example/1", emptyMap())) }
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
            ReadAhead.State(aheadMs * 2_000, aheadMs, 0, 0, 1, hidden, 0, 900, 0, received, reading, connected, false, 2_000_000),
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
    fun theFileOfTheReserveLeavesNothingBehind() {
        folder.root.resolve("reserve").writeText("left by an end of the app")
        val file = ReserveFile(folder.root)
        assertEquals(0, folder.root.listFiles()!!.size)
        val piece = file.piece(3)
        piece.write(100, ByteArray(500) { it.toByte() }, 500)
        val back = ByteArray(520)
        // A jump interrupts the thread that reads: the file must still be there for the next one.
        Thread.currentThread().interrupt()
        piece.read(150, back, 20, 300)
        assertTrue(Thread.interrupted())
        assertEquals(50.toByte(), back[20])
        piece.read(100, back, 0, 500)
        assertEquals(1.toByte(), back[1])
        file.close()
        assertTrue(runCatching { piece.read(100, back, 0, 10) }.exceptionOrNull() is IOException)
    }

    @Test
    fun theDevicesMemoryIsReadWrittenAndGivenBack() {
        val device = DeviceReserve(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        // Robolectric's shared memory reaches into Java's own classes, which some versions refuse.
        val works = runCatching { android.os.SharedMemory.create(null, 4_096).close() }.isSuccess
        org.junit.Assume.assumeTrue(works)
        val piece = checkNotNull(device.memoryPiece())
        piece.write(ReservePiece.SIZE - 3, byteArrayOf(1, 2, 3), 3)
        val back = ByteArray(3)
        piece.read(ReservePiece.SIZE - 3, back, 0, 3)
        assertEquals(listOf<Byte>(1, 2, 3), back.toList())
        piece.release()
        piece.release()
        assertTrue(runCatching { piece.read(0, back, 0, 1) }.exceptionOrNull() is IOException)
        assertFalse(piece.onDisk)
        assertNull(ahead.playing(1_000, 0))
    }

    private companion object {
        const val MB = 1024 * 1024
        const val SCALE = 0.01

        fun byteAt(position: Long): Byte = (position * 31 + position / 4_099).toByte()
    }
}
