package com.markedoe.ondo.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
import androidx.media3.datasource.TransferListener
import com.markedoe.ondo.core.playback.PlaybackRecovery
import com.markedoe.ondo.core.playback.ReadAheadRules
import com.markedoe.ondo.core.playback.ReadAheadRules.NEVER
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

/**
 * The reserve of a film, an episode or a replay (docs/READ-AHEAD.md): one thread holds the only connection to the
 * provider and reads ahead of the player, which reads from here. When the provider cuts, the thread asks again from the
 * byte it had reached while the film plays on; the player hears of a failure only once the reserve is played, with the
 * very error it would have had, and from then on asks by itself as it does without a reserve.
 *
 * One per player screen, for its players one after the other. Never a channel nor an HLS playlist: they go to [direct].
 */
@OptIn(UnstableApi::class)
internal class ReadAhead(
    private val store: ReserveStore,
    /** Tests shorten every wait by this. */
    private val timeScale: Double = 1.0,
    private val connect: (DataSpec) -> FilmStream,
) {
    /** Bytes received from the network, for the player's own watch over a film that stops. */
    @Volatile var received: (Int) -> Unit = {}

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()

    // All below under [lock].
    private var film: Uri? = null
    private var spec: DataSpec? = null
    private var owner: Source? = null

    /** Moves at each new place in the film: what a request made before brings is dropped. */
    private var generation = 0

    /** The next opening starts from nothing: a film opened again after a failure must not find what made it fail. */
    private var stale = false
    private var closed = false
    private var suspended = false
    private var detachedAt = 0L

    private val pieces = ArrayDeque<Held>()
    private var wanted = 0L
    private var end = 0L
    private var total = UNKNOWN
    private var ended = false
    private var answerUri: Uri? = null
    private var answerHeaders: Map<String, List<String>> = emptyMap()

    private var stream: FilmStream? = null

    /** The player waits for the server's answer itself: it is told whatever it is. */
    private var asked = false
    private var failure: IOException? = null

    /** Why there is no connection, until the next one works. */
    private var fault: IOException? = null
    private var retryAt = 0L
    private var attempt = 0
    private var aheadAtCut = 0L

    private var memoryRoom = UNKNOWN
    private var diskRoom = 0L
    private var diskUntil = 0L
    private var diskBroken = false
    private var memoryPieces = 0
    private var diskSlots = 0
    private val freeMemory = ArrayDeque<ReservePiece>()
    private val freeDisk = ArrayDeque<ReservePiece>()
    private var disk: ReserveStore.Disk? = null

    private var filmRate: Long? = null
    private var bufferBytes: Long? = null
    private var nextRead = 0L

    private var receivedBytes = 0L
    private var readingMs = 0L
    private var readingSince = 0L

    /** The connections the provider cut in this film. */
    private var cuts = 0

    /** How much was ahead when the connection was let go of, the reserve full: none opens before a third of it is left. */
    private var restFrom = 0L
    private var requests = 0
    private var hiddenCuts = 0
    private var shownCuts = 0
    private var writtenBytes = 0L
    private var lastWaitMs = 0L
    private var cutAt = 0L
    private var cutShown = false
    private var abortedStream: FilmStream? = null

    private var worker: Thread? = null

    private class Held(val piece: ReservePiece, val start: Long, val generation: Int) {
        @Volatile var size = 0
        val end: Long get() = start + size
    }

    /** What the reserve holds and did, for the diagnostics and the player's own report. */
    data class State(
        val aheadBytes: Long,
        /** Null until the film's rate is known. */
        val aheadMs: Long?,
        val memoryBytes: Long,
        val diskBytes: Long,
        /** Connections asked for. */
        val requests: Int,
        val hiddenCuts: Int,
        val shownCuts: Int,
        /** How long the last cut lasted that the viewer did not see. */
        val lastWaitMs: Long,
        /** Written to the disk for this film. */
        val writtenBytes: Long,
        val receivedBytes: Long,
        /** Spent waiting for bytes on a connection that works. */
        val readingMs: Long,
        val connected: Boolean,
        val complete: Boolean,
        val filmBytesPerSecond: Long?,
    )

    /** What plays from now on: a film's address, or null for what has no reserve. The one before is let go of. */
    fun film(address: Uri?) = lock.withLock {
        if (address != film) {
            film = address
            drop()
            cuts = 0
            requests = 0
            hiddenCuts = 0
            shownCuts = 0
            lastWaitMs = 0
            writtenBytes = 0
            receivedBytes = 0
            readingMs = 0
            diskUntil = 0
            filmRate = null
            bufferBytes = null
        }
        stale = true
    }

    /** The player lets its connection go before it opens the film again: this one goes too, with all that it brought. */
    fun forget() = lock.withLock { drop() }

    /** Another film opens elsewhere in the app: this one lets go of its connection, and asks again if it plays on. */
    private fun giveWay() = lock.withLock { if (stream != null) drop() }

    /** Behind the app nothing is asked again; what plays in a small window is not behind. */
    fun suspend(behind: Boolean) = lock.withLock {
        suspended = behind
        changed.signalAll()
    }

    /** The network is back: no need to wait any longer. */
    fun retryNow() = lock.withLock {
        if (retryAt != NEVER) retryAt = 0
        changed.signalAll()
    }

    /** Android asks for memory: half of it goes, as the film plays it; all of it [atOnce], behind the app. */
    fun shrink(atOnce: Boolean) = lock.withLock {
        if (atOnce) drop()
        if (memoryRoom > 0) memoryRoom /= 2
        trim()
        changed.signalAll()
    }

    /** Twice a second: [durationMs] of the whole film, and how far ahead of the picture the player itself holds. */
    fun playing(durationMs: Long?, bufferedMs: Long): State? = lock.withLock {
        if (film == null || spec == null) return null
        val before = filmRate
        filmRate = durationMs?.takeIf { it > 0 && total > 0 }?.let { total * 1_000 / it }?.takeIf { it > 0 }
        // Known at last: a full reserve may be worth more than its connection.
        if (before == null && filmRate != null) changed.signalAll()
        bufferBytes = filmRate?.let { it * bufferedMs / 1_000 }
        // A server that says nothing for long, mid-film: another connection does better than waiting for its time limit.
        if (readingSince > 0 && now() - readingSince > scaled(SILENT_MS) && end > wanted) abort()
        state()
    }

    private fun state(): State {
        val ahead = end - wanted
        return State(
            aheadBytes = ahead,
            aheadMs = filmRate?.let { ahead * 1_000 / it },
            memoryBytes = pieces.sumOf { if (it.piece.onDisk) 0L else it.size.toLong() },
            diskBytes = pieces.sumOf { if (it.piece.onDisk) it.size.toLong() else 0L },
            requests = requests,
            hiddenCuts = hiddenCuts,
            shownCuts = shownCuts,
            lastWaitMs = lastWaitMs,
            writtenBytes = writtenBytes,
            receivedBytes = receivedBytes,
            readingMs = readingMs + if (readingSince > 0) now() - readingSince else 0,
            connected = stream != null && fault == null,
            complete = ended,
            filmBytesPerSecond = filmRate,
        )
    }

    /** The screen closes: the connection, the memory and the file go. */
    fun close() = lock.withLock {
        closed = true
        drop()
    }

    /** Media3's source: the film from the reserve, anything else from [direct]. */
    fun factory(direct: DataSource.Factory): DataSource.Factory = DataSource.Factory { Source(direct.createDataSource()) }

    // The player's side.

    private inner class Source(private val direct: DataSource) : DataSource {
        private var position = 0L
        private var held: Held? = null
        private var reserved = false

        override fun addTransferListener(transferListener: TransferListener) = direct.addTransferListener(transferListener)

        override fun open(dataSpec: DataSpec): Long {
            reserved = lock.withLock { !closed && film == dataSpec.uri && dataSpec.length == C.LENGTH_UNSET.toLong() }
            if (!reserved) return direct.open(dataSpec)
            position = dataSpec.position
            held = null
            return answered { openAt(this, dataSpec) }
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (!reserved) return direct.read(buffer, offset, length)
            if (length == 0) return 0
            val from = answered { held(this, position, held) } ?: return C.RESULT_END_OF_INPUT
            held = from
            val at = (position - from.start).toInt()
            val count = minOf(length, from.size - at)
            try {
                from.piece.read(at, buffer, offset, count)
            } catch (error: IOException) {
                lost(from)
                throw error
            }
            played(this, from, position + count)
            position += count
            return count
        }

        override fun getUri(): Uri? = if (reserved) lock.withLock { answerUri } else direct.uri

        override fun getResponseHeaders(): Map<String, List<String>> = if (reserved) lock.withLock { answerHeaders } else direct.responseHeaders

        override fun close() {
            if (!reserved) return direct.close()
            reserved = false
            held = null
            lock.withLock {
                if (owner !== this) return
                owner = null
                detachedAt = now()
                changed.signalAll()
            }
        }
    }

    /** A wait of the player's thread: a jump or a stop interrupts it, which Media3 expects as this error. */
    private fun <T> answered(wait: () -> T): T = lock.withLock {
        try {
            wait()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException()
        }
    }

    private fun openAt(source: Source, dataSpec: DataSpec): Long {
        val position = dataSpec.position
        val start = pieces.firstOrNull()?.start ?: end
        // Told of a failure, the player opens the film as it sees fit, sometimes from its start: that is a new request.
        val told = fault != null && cutShown && position != end
        val kept = !stale && spec != null && position in start..end && !told
        owner = source
        spec = dataSpec
        if (kept && (position < end || ended || (stream != null && fault == null && !asked))) {
            wanted = position
            asked = false
            failure = null
            trim()
        } else {
            // At the end of what is there, after a cut: the same request the thread was about to make, or is making.
            if (!(kept && position == end)) reset(position)
            wanted = position
            asked = true
            failure = null
            retryAt = 0
            worker = worker ?: thread(name = "Ondo:ReadAhead", isDaemon = true) { work() }
        }
        stale = false
        changed.signalAll()
        while (asked && owner === source && !closed) changed.await()
        if (owner !== source || closed) throw IOException("Another opening took its place")
        failure?.let {
            failure = null
            throw it
        }
        return if (total == UNKNOWN) C.LENGTH_UNSET.toLong() else total - position
    }

    /** The piece that has the byte at [position], waited for; null at the end of the film. */
    private fun held(source: Source, position: Long, last: Held?): Held? {
        while (true) {
            if (owner !== source || closed) throw IOException("The reserve is gone")
            if (position < end) {
                last?.takeIf { position < it.end && position >= it.start }?.let { return it }
                return pieces.firstOrNull { position < it.end && position >= it.start } ?: throw IOException("The reserve is gone")
            }
            if (ended) return null
            fault?.let {
                // All is played: from here on the player asks, at its own times, and shows what it must.
                retryAt = NEVER
                if (cutAt > 0 && !cutShown) shownCuts++
                cutShown = true
                throw it
            }
            // The thread may be resting: this is a reserve run out.
            changed.signalAll()
            changed.await()
        }
    }

    /** What was just read is the film's only if nothing took its place meanwhile. */
    private fun played(source: Source, from: Held, position: Long) = lock.withLock {
        if (owner !== source || from.generation != generation) throw IOException("The reserve is gone")
        wanted = position
        if (trim()) changed.signalAll()
    }

    /** The disk no longer gives what it was given: the film is asked again from there, without the disk. */
    private fun lost(from: Held) = lock.withLock {
        if (from.piece.onDisk) diskBroken = true
        if (from.generation == generation) drop()
    }

    // Under the lock.

    /** Nothing is left, and what reads now is told so: only a new opening starts again. */
    private fun drop() {
        owner = null
        spec = null
        reset()
    }

    /** Another place in the film. */
    private fun reset(position: Long = 0) {
        generation++
        pieces.forEach { recycle(it.piece) }
        pieces.clear()
        wanted = position
        end = position
        total = UNKNOWN
        ended = false
        fault = null
        failure = null
        attempt = 0
        retryAt = 0
        cutAt = 0
        nextRead = 0
        restFrom = 0
        asked = false
        abort()
        changed.signalAll()
    }

    /** Pieces the player is done with go back; true when one did. */
    private fun trim(): Boolean {
        val keep = ReadAheadRules.behindBytes(capacity(), bufferBytes, filmRate)
        var went = false
        while (pieces.size > 1 && pieces.first().end <= wanted - keep) {
            recycle(pieces.removeFirst().piece)
            went = true
        }
        return went
    }

    private fun recycle(piece: ReservePiece) {
        (if (piece.onDisk) freeDisk else freeMemory).addLast(piece)
    }

    private fun capacity(): Long = memoryRoom.coerceAtLeast(0) + if (usesDisk()) diskRoom else 0

    private fun usesDisk() = !diskBroken && diskRoom > 0 && now() < diskUntil && writtenBytes < ReadAheadRules.MAX_WRITTEN_BYTES

    /**
     * Ends the request under way, from a thread of its own: closing a connection may wait, and Android forbids it on the
     * screen's thread.
     */
    private fun abort() {
        val current = stream?.takeIf { it !== abortedStream } ?: return
        abortedStream = current
        thread(name = "Ondo:ReadAheadStop", isDaemon = true) { current.abort() }
    }

    private fun now(): Long = System.nanoTime() / 1_000_000 + 1

    private fun scaled(ms: Long): Long = if (ms == NEVER) NEVER else (ms * timeScale).toLong()

    // The thread that reads ahead.

    private sealed interface Step {
        class Ask(val spec: DataSpec, val generation: Int) : Step

        class Read(val held: Held, val generation: Int) : Step

        class NewPiece(val generation: Int) : Step

        object Hang : Step

        object Free : Step

        object End : Step
    }

    /** The generation [stream] was asked in. */
    private var streamGeneration = 0
    private var sinceConnected = 0L

    private fun work() {
        val scratch = ByteArray(READ_BYTES)
        try {
            while (true) {
                when (val step = lock.withLock(::next)) {
                    is Step.Ask -> ask(step, scratch)
                    is Step.Read -> read(step, scratch)
                    is Step.NewPiece -> newPiece(step.generation)
                    Step.Hang -> hang()
                    Step.Free -> free()
                    Step.End -> return
                }
            }
        } finally {
            hang()
            lock.withLock {
                worker = null
                closed = true
                changed.signalAll()
            }
            free()
        }
    }

    private fun next(): Step {
        while (true) {
            val now = now()
            val current = stream
            val spec = spec
            when {
                closed -> return Step.End
                current != null && streamGeneration != generation -> return Step.Hang
                hasExcess() -> return Step.Free
                film == null || spec == null -> changed.await()
                owner == null && current != null -> {
                    val leaves = detachedAt + scaled(GRACE_MS) - now
                    if (leaves <= 0) return Step.Hang
                    await(leaves)
                }
                asked && current == null -> return Step.Ask(spec.at(end), generation)
                ended && current != null -> return Step.Hang
                ended || owner == null -> changed.await()
                current == null -> when {
                    suspended || retryAt == NEVER || isFull() || end - wanted > restFrom / 3 && restFrom > 0 -> changed.await()
                    now < retryAt -> await(retryAt - now)
                    else -> return Step.Ask(spec.at(end), generation)
                }
                else -> {
                    val last = pieces.lastOrNull()
                    when {
                        now < nextRead -> await(nextRead - now)
                        last != null && last.end == end && last.size < ReservePiece.SIZE && !(last.piece.onDisk && diskBroken) -> return Step.Read(last, generation)
                        !isFull() -> return Step.NewPiece(generation)
                        letsGo() -> {
                            restFrom = end - wanted
                            return Step.Hang
                        }
                        else -> changed.await()
                    }
                }
            }
        }
    }

    private fun await(ms: Long) {
        changed.await(ms.coerceAtLeast(1), TimeUnit.MILLISECONDS)
    }

    private fun DataSpec.at(position: Long): DataSpec = buildUpon().setPosition(position).build()

    /** No room for one more piece. */
    private fun isFull(): Boolean {
        if (memoryRoom == UNKNOWN) return false
        val last = pieces.lastOrNull()
        if (last != null && last.size < ReservePiece.SIZE && !(last.piece.onDisk && diskBroken)) return false
        val memory = pieces.count { !it.piece.onDisk }
        if (memory < memoryLimit()) return false
        return !(usesDisk() && pieces.count { it.piece.onDisk } < diskRoom / ReservePiece.SIZE)
    }

    /**
     * The reserve is full: whether its connection is better closed than read as slowly as the film plays. Only with a
     * provider that cut twice already (it limits the time of a connection, or how slowly it is read), and when the
     * reserve then lasts a while: fewer connections in all, and none cut. Any other keeps the one it has.
     */
    private fun letsGo(): Boolean {
        val rate = filmRate ?: return false
        return cuts >= CUTS_TO_LEARN && (end - wanted) * 2 / 3 / rate >= scaled(WORTH_CLOSING_MS) / 1_000.0
    }

    /** Never none: without memory outside the app's own a few pieces of its heap carry the film as it comes. */
    private fun memoryLimit(): Int = maxOf((memoryRoom / ReservePiece.SIZE).toInt(), LEAST_PIECES)

    private fun hasExcess(): Boolean =
        (freeMemory.isNotEmpty() && (film == null || memoryPieces > memoryLimit())) || (film == null && disk != null)

    /** Asks the server from the end of what is there. */
    private fun ask(step: Step.Ask, scratch: ByteArray) {
        val request = connect(step.spec)
        // Never two at once: neither this film's last request nor that of a screen left open behind, which gives way.
        while (!CONNECTION.tryAcquire(WAIT_MS, TimeUnit.MILLISECONDS)) {
            holder?.takeIf { it !== this }?.giveWay()
            if (lock.withLock { closed || generation != step.generation }) return
        }
        holder = this
        lock.withLock {
            stream = request
            streamGeneration = step.generation
            sinceConnected = 0
            restFrom = 0
            requests++
            if (closed || generation != step.generation) return
        }
        try {
            val opened = request.open()
            var placed = opened.ranged
            if (!placed && lock.withLock { asked && generation == step.generation }) {
                request.skip(scratch)
                placed = true
            }
            lock.withLock {
                if (generation != step.generation) return
                when {
                    // Asked by the player, or since: it takes what the server gives, as without a reserve.
                    asked && placed -> {
                        total = opened.total
                        answerUri = opened.uri
                        answerHeaders = opened.headers
                    }
                    // The film cannot be taken up where it was: the player asks for it itself, once the rest is played.
                    !opened.ranged || opened.total != total -> {
                        retryAt = NEVER
                        abandon()
                        return
                    }
                }
                if (cutAt > 0) {
                    if (!cutShown) {
                        hiddenCuts++
                        lastWaitMs = now() - cutAt
                    }
                    considerDisk()
                }
                asked = false
                cutAt = 0
                fault = null
                ended = total != UNKNOWN && end >= total
                changed.signalAll()
            }
        } catch (error: IOException) {
            lock.withLock {
                abandon()
                if (generation == step.generation) failed(error)
            }
        }
    }

    /** The connection is over: [next] closes it. */
    private fun abandon() {
        streamGeneration = GONE
    }

    private fun failed(error: IOException) {
        fault = error
        if (cutAt == 0L) cutFrom()
        if (asked) {
            // The player's own request: its answer is the player's, and so is the next try.
            asked = false
            cutShown = true
            failure = error
            retryAt = NEVER
            changed.signalAll()
            return
        }
        val refused = generateSequence<Throwable>(error) { it.cause }.take(6).filterIsInstance<InvalidResponseCodeException>().firstOrNull()
        val asksToWait = refused?.headerFields?.entries?.firstOrNull { "Retry-After".equals(it.key, ignoreCase = true) }?.value?.firstOrNull()
        attempt++
        val delay = ReadAheadRules.retryDelayMs(attempt, refused?.responseCode, PlaybackRecovery.retryAfter(asksToWait))
        if (retryAt != NEVER) retryAt = if (delay == NEVER) NEVER else now() + scaled(delay)
        changed.signalAll()
    }

    private fun cut(error: IOException) {
        abandon()
        cuts++
        if (cutAt == 0L) cutFrom()
        fault = error
        // A connection that gave next to nothing counts as a failed try.
        attempt = if (sinceConnected >= WORTH_BYTES) 0 else attempt + 1
        retryAt = now() + scaled(ReadAheadRules.retryDelayMs(attempt, null, null))
        changed.signalAll()
    }

    private fun cutFrom() {
        cutAt = now()
        cutShown = false
        aheadAtCut = end - wanted
    }

    private fun considerDisk() {
        if (diskBroken || memoryRoom == UNKNOWN) return
        if (!ReadAheadRules.memoryTooSmall(memoryRoom, aheadAtCut, end - wanted)) return
        diskUntil = now() + scaled(ReadAheadRules.DISK_LEASE_MS)
        // Its own file takes nothing off its room.
        diskRoom = maxOf(diskRoom, store.diskBytes())
    }

    private fun read(step: Step.Read, scratch: ByteArray) {
        val request = stream ?: return
        lock.withLock { readingSince = now() }
        val count = try {
            request.read(scratch, minOf(scratch.size, ReservePiece.SIZE - step.held.size))
        } catch (error: IOException) {
            lock.withLock {
                doneReading()
                if (generation == step.generation) cut(error) else abandon()
            }
            return
        }
        val before = lock.withLock {
            doneReading()
            if (count > 0) receivedBytes += count
            if (generation != step.generation) return
            if (count < 0) {
                ended = true
                abandon()
                changed.signalAll()
                return
            }
            now()
        }
        received(count)
        if (!write(step.held, scratch, count, before, step.generation)) spill(scratch, count, step.generation)
    }

    /** The bytes received that the disk did not take: they go to another piece, as soon as there is room. */
    private fun spill(scratch: ByteArray, count: Int, generation: Int) {
        while (true) {
            lock.withLock {
                while (!closed && this.generation == generation && isFull()) changed.await()
                if (closed || this.generation != generation) return
            }
            val held = newPiece(generation) ?: continue
            if (write(held, scratch, count, now(), generation)) return
        }
    }

    private fun write(held: Held, bytes: ByteArray, count: Int, before: Long, generation: Int): Boolean {
        val written = runCatching { held.piece.write(held.size, bytes, count) }
        lock.withLock {
            val now = now()
            if (held.piece.onDisk) {
                writtenBytes += count
                // Full, broken, or slower than a film can wait for: memory alone from here on.
                if (written.isFailure || now - before > scaled(SLOW_WRITE_MS)) diskBroken = true
            }
            if (this.generation != generation) return true
            if (written.isFailure) return false
            held.size += count
            end += count
            sinceConnected += count
            pace(count, now)
            changed.signalAll()
        }
        return true
    }

    private fun pace(count: Int, now: Long) {
        val rate = filmRate ?: return
        // Its connections last a limited time: each is worth all it can bring.
        if (cuts >= CUTS_TO_LEARN) return
        if ((end - wanted) / rate < ReadAheadRules.FREE_SPEED_SECONDS) return
        nextRead = maxOf(nextRead, now) + count * 1_000L / (rate * ReadAheadRules.FASTER)
    }

    private fun doneReading() {
        if (readingSince > 0) readingMs += now() - readingSince
        readingSince = 0
    }

    /** One more piece at the end of the reserve, in memory if it can be. */
    private fun newPiece(generation: Int): Held? {
        if (memoryRoom == UNKNOWN) {
            val room = store.memoryBytes()
            lock.withLock { memoryRoom = room }
        }
        val fromMemory = lock.withLock {
            if (pieces.count { !it.piece.onDisk } < memoryLimit()) freeMemory.removeFirstOrNull() else null
        }
        val piece = fromMemory ?: newMemory() ?: diskPiece()
        return lock.withLock {
            if (piece == null) {
                // The device has nothing more to give: what there is now is the size.
                memoryRoom = minOf(memoryRoom, pieces.count { !it.piece.onDisk }.toLong() * ReservePiece.SIZE)
                null
            } else if (generation != this.generation) {
                // Another place in the film since: it does not begin with this.
                recycle(piece)
                null
            } else {
                Held(piece, end, generation).also(pieces::addLast)
            }
        }
    }

    private fun newMemory(): ReservePiece? {
        val count = lock.withLock { pieces.count { !it.piece.onDisk } }
        if (lock.withLock { count >= memoryLimit() }) return null
        val piece = when {
            count < LEAST_PIECES && memoryRoom == 0L -> HeapPiece()
            count < LEAST_PIECES || store.mayGrow() -> store.memoryPiece() ?: if (count < LEAST_PIECES) HeapPiece() else null
            else -> null
        } ?: return null
        lock.withLock { memoryPieces++ }
        return piece
    }

    private fun diskPiece(): ReservePiece? {
        lock.withLock {
            if (!usesDisk()) return null
            freeDisk.removeFirstOrNull()?.let { return it }
            if (diskSlots >= diskRoom / ReservePiece.SIZE) return null
        }
        return try {
            val file = disk ?: store.openDisk().also { disk = it }
            file.piece(diskSlots).also { lock.withLock { diskSlots++ } }
        } catch (_: IOException) {
            lock.withLock { diskBroken = true }
            null
        }
    }

    /** Closes the connection. */
    private fun hang() {
        val gone = lock.withLock { stream } ?: return
        gone.close()
        lock.withLock {
            stream = null
            abortedStream = null
            changed.signalAll()
        }
        holder = null
        CONNECTION.release()
    }

    /** Gives back the memory in excess; all of it, and the file, when no film plays. */
    private fun free() {
        val gone = lock.withLock {
            buildList {
                while (freeMemory.isNotEmpty() && (closed || film == null || memoryPieces > memoryLimit())) {
                    add(freeMemory.removeLast())
                    memoryPieces--
                }
            }
        }
        gone.forEach(ReservePiece::release)
        if (lock.withLock { closed || film == null }) {
            disk?.let { runCatching(it::close) }
            disk = null
            lock.withLock {
                freeDisk.clear()
                diskSlots = 0
                diskRoom = 0
                memoryRoom = UNKNOWN
            }
        }
    }

    /** Memory of the app itself: only for the few pieces a film needs to go through. */
    private class HeapPiece : ReservePiece() {
        private val bytes = ByteArray(SIZE)

        override fun write(at: Int, bytes: ByteArray, count: Int) {
            bytes.copyInto(this.bytes, at, 0, count)
        }

        override fun read(at: Int, into: ByteArray, offset: Int, count: Int) {
            bytes.copyInto(into, offset, at, at + count)
        }

        override fun release() = Unit
    }

    private companion object {
        /** One request at a time in the whole app, whatever screen asks: many accounts allow one connection. */
        val CONNECTION = Semaphore(1)

        /** Whose it is. */
        @Volatile var holder: ReadAhead? = null

        const val UNKNOWN = -1L
        const val GONE = -1
        const val READ_BYTES = 64 * 1024
        const val WORTH_BYTES = 256 * 1024L

        /** The pieces the reserve has whatever the memory: the one read, the one written, one between. */
        const val LEAST_PIECES = 3
        const val WAIT_MS = 50L

        /** The player closes its source at each jump and opens it again at once: the connection waits this long for it. */
        const val GRACE_MS = 5_000L
        const val CUTS_TO_LEARN = 2
        const val WORTH_CLOSING_MS = 60_000L
        const val SILENT_MS = 10_000L
        const val SLOW_WRITE_MS = 1_500L
    }
}
