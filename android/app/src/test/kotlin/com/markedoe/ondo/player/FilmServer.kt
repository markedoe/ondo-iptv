package com.markedoe.ondo.player

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/** [film], or one whose bytes say where they are, sent at [bytesPerMs] by connections that live [lifeMs]. */
internal class FilmServer(private val film: ByteArray? = null) : AutoCloseable {
    private val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    val address = "http://127.0.0.1:${socket.localPort}/film.mkv"

    @Volatile var length = film?.size?.toLong() ?: (24L * 1024 * 1024)

    @Volatile var lifeMs = Long.MAX_VALUE

    /** From a cut to the next answer; asked sooner, the server does not answer before. */
    @Volatile var awayMs = 0L

    @Volatile var bytesPerMs = 200 * 1024

    /** Answers instead of the film: a status and its headers. */
    @Volatile var refusal: String? = null

    @Volatile var ranges = true

    /** It says that it gives the film from any byte. */
    @Volatile var saysRanges = true

    @Volatile var silent = false

    /** The answers wait. */
    @Volatile var holds = false

    /** Before each answer. */
    @Volatile var answerMs = 0L

    /** Bytes each connection gives before it is cut, whatever the time. */
    @Volatile var lifeBytes = Long.MAX_VALUE

    /** How far before the byte asked for the answers start, and how much they give of the film. */
    @Volatile var startsEarlier = 0L
    @Volatile var gives = Long.MAX_VALUE

    /** Packed although it was asked not to be. */
    @Volatile var packs = false
    val open = java.util.concurrent.atomic.AtomicInteger()

    @Volatile var sent = 0L
    val starts: MutableList<Long> = java.util.Collections.synchronizedList(mutableListOf())
    val heads: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())

    @Volatile private var backAt = 0L
    private val sockets = java.util.concurrent.ConcurrentHashMap<String, Socket>()

    /**
     * Ends the connection of the request with this `X-Id` at once. Android's `HttpURLConnection.disconnect()` closes the
     * socket under a read that waits; Java's waits for that read, so a test of how long a jump takes ends it from here.
     */
    fun end(id: String) {
        sockets.remove(id)?.close()
    }

    init {
        thread(isDaemon = true) {
            while (!socket.isClosed) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { runCatching { client.use { open.incrementAndGet(); try { serve(it) } finally { open.decrementAndGet() } } } }
            }
        }
    }

    private fun serve(client: Socket) {
        val input = client.getInputStream().bufferedReader()
        val head = generateSequence { input.readLine()?.takeIf(String::isNotEmpty) }.joinToString("\n")
        if (head.isEmpty()) return
        heads += head
        Regex("X-Id: (\\S+)").find(head)?.let { sockets[it.groupValues[1]] = client }
        val from = Regex("Range: bytes=(\\d+)-").find(head)?.groupValues?.get(1)?.toLong() ?: 0
        starts += from
        run {
            Thread.sleep((backAt - System.currentTimeMillis()).coerceAtLeast(0) + answerMs)
            while (holds) Thread.sleep(2)
            val out = client.getOutputStream()
            refusal?.let {
                out.write("HTTP/1.1 $it\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                return
            }
            val first = if (ranges) from - startsEarlier.coerceAtMost(from) else 0
            val last = if (gives < length - first) first + gives else length
            val status = if (ranges && from > 0) "206 Partial Content\r\nContent-Range: bytes $first-${last - 1}/$length" else "200 OK"
            if (packs) {
                val whole = java.io.ByteArrayOutputStream()
                java.util.zip.GZIPOutputStream(whole).use { zip -> for (at in first until length) zip.write(byte(at).toInt()) }
                out.write("HTTP/1.1 200 OK\r\nContent-Encoding: gzip\r\nContent-Length: ${whole.size()}\r\nConnection: close\r\n\r\n".toByteArray())
                out.write(whole.toByteArray())
                return
            }
            val says = if (ranges && saysRanges) "Accept-Ranges: bytes\r\n" else ""
            out.write("HTTP/1.1 $status\r\n${says}Content-Length: ${last - first}\r\nConnection: close\r\n\r\n".toByteArray())
            val began = System.currentTimeMillis()
            var at = first
            var due = began.toDouble()
            val block = ByteArray(32 * 1024)
            while (at < last) {
                while (silent) Thread.sleep(5)
                val now = System.currentTimeMillis()
                if (now - began > lifeMs || at - first >= lifeBytes) {
                    backAt = now + awayMs
                    return
                }
                val count = minOf(block.size.toLong(), last - at, lifeBytes - (at - first)).toInt()
                for (i in 0 until count) block[i] = byte(at + i)
                out.write(block, 0, count)
                at += count
                sent += count
                due = maxOf(due, now - 20.0) + count.toDouble() / bytesPerMs
                if (due > now + 1) Thread.sleep((due - now).toLong())
            }
        }
    }

    private fun byte(position: Long): Byte = film?.get(position.toInt()) ?: byteAt(position)

    override fun close() = socket.close()

    companion object {
        fun byteAt(position: Long): Byte = (position * 31 + position / 4_099).toByte()
    }
}

/** Memory of the tests, in place of the device's; [out] is what is not given back. */
internal class TestStore : ReserveStore {
    @Volatile var memory = 16L * 1024 * 1024

    @Volatile var pressure = com.markedoe.ondo.core.playback.ReadAheadRules.Pressure.NONE

    @Volatile var metered = false

    /** No more than this many pieces. */
    @Volatile var most = Int.MAX_VALUE

    /** Given at each piece instead of one. */
    @Volatile var fails: (() -> Throwable)? = null
    val out = java.util.concurrent.atomic.AtomicInteger()

    /** Each question put to the device, before it is answered. */
    @Volatile var onAsked: () -> Unit = {}

    override fun memoryBytes(held: Long): Long {
        onAsked()
        return memory
    }

    override fun pressure() = pressure.also { onAsked() }

    override fun isMetered() = metered.also { onAsked() }

    override fun piece(): ReservePiece? {
        onAsked()
        fails?.let { throw it() }
        if (out.get() >= most) return null
        out.incrementAndGet()
        return object : ReservePiece() {
            private var bytes: ByteArray? = ByteArray(SIZE)

            override fun write(at: Int, bytes: ByteArray, count: Int) {
                bytes.copyInto(this.bytes ?: throw java.io.IOException(), at, 0, count)
            }

            override fun read(at: Int, into: ByteArray, offset: Int, count: Int) {
                (bytes ?: throw java.io.IOException()).copyInto(into, offset, at, at + count)
            }

            override fun release() {
                bytes = null
                out.decrementAndGet()
            }
        }
    }
}
