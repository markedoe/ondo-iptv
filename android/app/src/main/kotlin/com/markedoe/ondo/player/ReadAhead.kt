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
import com.markedoe.ondo.core.playback.ReadAheadRules.Pressure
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
 * One per player screen, for its players one after the other. Never a channel nor an HLS playlist.
 */
@OptIn(UnstableApi::class)
internal class ReadAhead(
    private val store: ReserveStore,
    /** Tests shorten every wait by this. */
    private val timeScale: Double = 1.0,
    private val connect: (DataSpec) -> FilmStream,
) {
    /** Bytes received from the network: whether the provider answers. */
    @Volatile var received: (Int) -> Unit = {}

    /** Bytes the player took: whether it has what it needs. */
    @Volatile var delivered: (Int) -> Unit = {}

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()

    // All below under [lock].
    private var film: Uri? = null
    private var spec: DataSpec? = null
    private var owner: Source? = null

    /** Moves each time what was read is let go of: what a request made before brings is dropped. */
    private var generation = 0

    /** The next opening starts from nothing: a film opened again after a failure must not find what made it fail. */
    private var stale = false
    private var closed = false
    private var suspended = false
    private var detachedAt = 0L

    private val pieces = ArrayDeque<Held>()

    /**
     * What a player reads before it plays: the film's first bytes and its index, often at the end. Kept aside, for a new
     * player to open the film again without leaving the reserve.
     */
    private val openings = mutableListOf<List<Held>>()

    /** A player opens the film again, whose source is not in question; [readSince] tells when it plays on. */
    private var openingsTotal = UNKNOWN
    private var again = false
    private var readSince = 0L
    private var wanted = 0L
    private var end = 0L
    private var total = UNKNOWN
    private var ended = false
    private var answerUri: Uri? = null
    private var answerHeaders: Map<String, List<String>> = emptyMap()

    private var stream: FilmStream? = null

    /** The generation [stream] was asked in; [GONE] once it is over. */
    private var streamGeneration = 0
    private var abortedStream: FilmStream? = null
    private var sinceConnected = 0L

    /** The server gave this film from the middle: it can be taken up where it was. */
    private var resumes = false

    /** The player waits for the server's answer itself: it is told whatever it is. */
    private var asked = false
    private var failure: IOException? = null

    /** Why there is no connection, until the next one works. */
    private var fault: IOException? = null
    private var retryAt = 0L

    /** Tries in a row that failed or brought next to nothing, and those of the second kind alone. */
    private var attempt = 0
    private var fruitless = 0

    /** The server refused (401, 403…): it is asked once more when the reserve runs low. */
    private var refused = false
    private var refusedAt = 0L
    private var lastTry = false

    /** The memory this film may take; [UNKNOWN] until its first piece. */
    private var room = UNKNOWN
    private var allocated = 0
    private val free = ArrayDeque<ReservePiece>()
    private var checkAt = 0L
    private var shortSince = 0L
    private var severeAt = 0L

    /** [room] was lowered in this film, and the device was last short at [calmSince]. */
    private var lowered = false
    private var calmSince = 0L
    private var mayGrow = true
    private var metered = false

    private var filmRate: Long? = null
    private var bufferBytes: Long? = null
    private var nextRead = 0L

    private var receivedBytes = 0L
    private var readingMs = 0L

    /** When the server last sent something, while more is waited for; 0 when nothing is. */
    private var readingSince = 0L

    /** The connections the provider cut in this film. */
    private var cuts = 0

    /** How much was ahead when the connection was let go of, the reserve full: none opens before a third of it is left. */
    private var restFrom = 0L
    private var requests = 0
    private var hiddenCuts = 0
    private var shownCuts = 0
    private var lastWaitMs = 0L
    private var cutAt = 0L
    private var cutShown = false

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
        /** Connections asked for. */
        val requests: Int,
        val hiddenCuts: Int,
        val shownCuts: Int,
        /** How long the last cut lasted that the viewer did not see. */
        val lastWaitMs: Long,
        val receivedBytes: Long,
        /** Spent waiting for bytes on a connection that works. */
        val readingMs: Long,
        val connected: Boolean,
        val complete: Boolean,
        val filmBytesPerSecond: Long?,
    )

    /**
     * What plays from now on: a film's address, or null for what has no reserve. The one before is let go of. The same film
     * starts from nothing, unless its source is not in question ([keep]: a new player for a decoder that got stuck).
     */
    fun film(address: Uri?, keep: Boolean = false) = lock.withLock {
        // rtmp:, udp:…: whoever opened them before still says what it makes of them.
        val http = address?.takeIf { it.scheme.equals("http", true) || it.scheme.equals("https", true) }
        if (http != film) {
            film = http
            drop()
            // A shortage of memory during the one before says nothing of this one.
            room = UNKNOWN
            cuts = 0
            resumes = false
            requests = 0
            hiddenCuts = 0
            shownCuts = 0
            lastWaitMs = 0
            receivedBytes = 0
            readingMs = 0
            filmRate = null
            bufferBytes = null
        }
        if (keep) openAgain() else stale = true
    }

    /** The film is about to be opened again for the player's sake, not its source's: what was read serves again. */
    fun openAgain() = lock.withLock {
        again = true
        readSince = 0
    }

    /** The player lets its connection go: this one goes too, with all that it brought and the memory it was in. */
    fun forget() = lock.withLock { drop() }

    /** Another film opens elsewhere in the app: this one lets go of its connection, and asks again if it plays on. */
    private fun giveWay() = lock.withLock { if (stream != null) drop() }

    /**
     * Behind the app (what plays in a small window is not): the connection and the memory go, and nothing is asked, by the
     * player either, until the viewer is back. The film then goes on from where the player had read.
     */
    fun suspend(behind: Boolean) = lock.withLock {
        suspended = behind
        if (behind) giveBack()
        changed.signalAll()
    }

    /** The network is back: no need to wait any longer. */
    fun retryNow() = lock.withLock {
        if (retryAt != NEVER && !refused) retryAt = 0
        changed.signalAll()
    }

    /** Android asks for memory (up to Android 13; since, [check] sees it): half of it goes as the film plays it, or all of it [atOnce]. */
    fun shrink(atOnce: Boolean) = lock.withLock {
        if (atOnce) giveBack() else halve()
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
            memoryBytes = allocated.toLong() * ReservePiece.SIZE,
            requests = requests,
            hiddenCuts = hiddenCuts,
            shownCuts = shownCuts,
            lastWaitMs = lastWaitMs,
            receivedBytes = receivedBytes,
            readingMs = readingMs + if (readingSince > 0) now() - readingSince else 0,
            connected = stream != null && streamGeneration == generation && fault == null,
            complete = ended,
            filmBytesPerSecond = filmRate,
        )
    }

    /** The screen closes: the connection and the memory go. */
    fun close() = lock.withLock {
        closed = true
        drop()
    }

    /** Media3's source: the film from the reserve, anything else from [direct]. */
    fun factory(direct: DataSource.Factory): DataSource.Factory = DataSource.Factory { Source(direct.createDataSource()) }

    // The player's side.

    private inner class Source(private val direct: DataSource) : DataSource {
        private var position = 0L
        private var last: Held? = null
        private var reserved = false

        /** What it reads instead of the reserve, under [lock]. */
        var opening: List<Held>? = null
        var spec: DataSpec? = null

        override fun addTransferListener(transferListener: TransferListener) = direct.addTransferListener(transferListener)

        override fun open(dataSpec: DataSpec): Long {
            reserved = lock.withLock { !closed && film == dataSpec.uri && dataSpec.length == C.LENGTH_UNSET.toLong() }
            if (!reserved) return direct.open(dataSpec)
            position = dataSpec.position
            last = null
            return answered { openAt(this, dataSpec) }
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (!reserved) return direct.read(buffer, offset, length)
            if (length == 0) return 0
            while (true) {
                val from = answered { held(this, position, last) } ?: return C.RESULT_END_OF_INPUT
                last = from
                val at = (position - from.start).toInt()
                val count = minOf(length, from.size - at)
                val error = runCatching { from.piece.read(at, buffer, offset, count) }.exceptionOrNull()
                // Let go of meanwhile (the app left the screen): it is read again once it is back.
                if (!played(this, from, position + count)) continue
                if (error != null) throw error.asIo()
                position += count
                delivered(count)
                return count
            }
        }

        override fun getUri(): Uri? = if (reserved) lock.withLock { answerUri } else direct.uri

        override fun getResponseHeaders(): Map<String, List<String>> = if (reserved) lock.withLock { answerHeaders } else direct.responseHeaders

        override fun close() {
            if (!reserved) return direct.close()
            reserved = false
            last = null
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
        source.spec = dataSpec
        source.opening = if (again && !stale && spec != null && !asked && total != UNKNOWN && position !in start..end) {
            openings.firstOrNull { position >= it.first().start && position < it.last().end }
        } else {
            null
        }
        if (source.opening != null) {
            owner = source
            changed.signalAll()
            return total - position
        }
        // Told of a failure, the player opens the film as it sees fit, sometimes from its start: that is a new request.
        val told = fault != null && cutShown && position != end
        val kept = !stale && spec != null && position in start..end && !told
        val connected = stream != null && streamGeneration == generation && fault == null && !asked
        val first = spec == null
        owner = source
        spec = dataSpec
        if (kept && (position < end || ended || connected)) {
            wanted = position
            asked = false
            failure = null
            trim()
        } else {
            // At the end of what is there, after a cut: the same request the thread was about to make, or is making.
            if (!(kept && position == end)) {
                val aside = if (!stale && !first) setAside() else emptyList()
                reset(position)
                openings += aside
            }
            wanted = position
            asked = true
            failure = null
            retryAt = 0
            if (worker == null) {
                worker = try {
                    thread(name = "Ondo:ReadAhead", isDaemon = true) { work() }
                } catch (error: OutOfMemoryError) {
                    asked = false
                    throw error.asIo()
                }
            }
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
        val until = now() + scaled(OPENING_MS)
        while (true) {
            if (owner !== source || closed) throw IOException("The reserve is gone")
            val opening = source.opening
            if (opening != null) {
                val there = opening in openings
                if (there) opening.firstOrNull { position < it.end && position >= it.start }?.let { return it }
                if (position == total) return null
                if (position < end && position >= (pieces.firstOrNull()?.start ?: end)) {
                    // It is in the reserve itself.
                    openAt(source, checkNotNull(source.spec).at(position))
                    continue
                }
                // It read a little further than the player before, and leaves for the place it plays; or it stays.
                val left = until - now()
                if (there && left > 0) {
                    changed.await(left, TimeUnit.MILLISECONDS)
                } else {
                    again = false
                    openAt(source, checkNotNull(source.spec).at(position))
                }
                continue
            }
            if (position < end) {
                last?.takeIf { it.generation == generation && position < it.end && position >= it.start }?.let { return it }
                return pieces.firstOrNull { position < it.end && position >= it.start } ?: throw IOException("The reserve is gone")
            }
            if (ended) return null
            fault?.takeUnless { suspended }?.let {
                // All is played: from here on the player asks, at its own times, and shows what it must.
                retryAt = NEVER
                refused = false
                if (cutAt > 0 && !cutShown) shownCuts++
                cutShown = true
                throw it
            }
            // The thread may be resting, or have no room but behind the picture: this is a reserve run out.
            trim()
            changed.signalAll()
            changed.await()
        }
    }

    /** What was just read is the film's only if it was not let go of meanwhile: false, it is to be read again. */
    private fun played(source: Source, from: Held, position: Long): Boolean = lock.withLock {
        if (owner !== source) throw IOException("The reserve is gone")
        source.opening?.let { return it in openings }
        if (from.generation != generation) return false
        if (again) {
            readSince += position - wanted
            if (readSince > OPENING_PIECES * ReservePiece.SIZE) again = false
        }
        wanted = position
        if (trim() || (refused && !lastTry && isLow())) changed.signalAll()
        true
    }

    // Under the lock.

    /** Nothing is left, and what reads now is told so: only a new opening starts again. */
    private fun drop() {
        owner = null
        spec = null
        stale = false
        reset()
    }

    /** Another place in the film, asked for by the player. */
    private fun reset(position: Long = 0) {
        wanted = position
        total = UNKNOWN
        fault = null
        failure = null
        asked = false
        attempt = 0
        fruitless = 0
        refused = false
        lastTry = false
        retryAt = 0
        cutAt = 0
        letGo()
        ended = false
    }

    /** The memory and the connection go; the player still has its place in the film, where it will be asked again. */
    private fun giveBack() {
        // All of it was there and played: that is still its end.
        val over = ended && wanted == end
        letGo()
        ended = over
    }

    private fun letGo() {
        generation++
        pieces.forEach { free.addLast(it.piece) }
        pieces.clear()
        dropOpenings()
        end = wanted
        nextRead = 0
        restFrom = 0
        abort()
        changed.signalAll()
    }

    private fun dropOpenings() {
        openings.forEach { opening -> opening.forEach { free.addLast(it.piece) } }
        openings.clear()
    }

    /** Before the player leaves for another place: the little it read here is kept, with what was already. */
    private fun setAside(): List<List<Held>> {
        val read = pieces.takeWhile { it.start < wanted }
        if (canSetAside(read)) {
            openings += read
            openingsTotal = total
            repeat(read.size) { pieces.removeFirst() }
        }
        return openings.toList().also { openings.clear() }
    }

    /** Short, not there yet, and small beside the reserve. */
    private fun canSetAside(read: List<Held>): Boolean = read.size in 1..OPENING_PIECES && total != UNKNOWN &&
        openings.none { it.first().start <= read.first().start && it.last().end > read.first().start } &&
        openings.sumOf { it.size } + read.size <= if (room == UNKNOWN) MAX_OPENING_PIECES else minOf(MAX_OPENING_PIECES, limit() / 8)

    /** Pieces the player is done with go back, but for the film's first; true when one did. */
    private fun trim(): Boolean {
        val keep = ReadAheadRules.behindBytes(limit().toLong() * ReservePiece.SIZE, bufferBytes, filmRate)
        var went = false
        while (pieces.size > 1 && pieces.first().end <= wanted - keep) {
            val gone = pieces.removeFirst()
            if (gone.start == 0L && canSetAside(listOf(gone))) {
                openings += listOf(gone)
                openingsTotal = total
            } else {
                free.addLast(gone.piece)
            }
            went = true
        }
        return went
    }

    private fun halve() {
        if (room == UNKNOWN) return
        lower(minOf(room, allocated.toLong() * ReservePiece.SIZE) / 2)
        trim()
    }

    private fun lower(bytes: Long) {
        room = bytes
        lowered = true
        calmSince = now()
    }

    /** What is furthest ahead goes at once: the film is asked again from there when there is room. */
    private fun cutShort() {
        val most = limit()
        if (pieces.size <= most) return
        while (pieces.size > most && pieces.last().start > wanted) free.addLast(pieces.removeLast().piece)
        end = pieces.last().end
        ended = false
        abandon()
        abort()
    }

    /** The pieces the reserve may have; never none: a few carry the film as it comes. */
    private fun limit(): Int = maxOf((room / ReservePiece.SIZE).toInt(), LEAST_PIECES)

    private fun aheadSeconds(): Long? = filmRate?.let { (end - wanted) / it }

    private fun isLow(): Boolean = aheadSeconds()?.let { it < LOW_SECONDS } ?: (end - wanted < LOW_BYTES)

    /** No room for more, or enough on a network that counts what it carries. */
    private fun isFull(): Boolean {
        if (metered && (aheadSeconds()?.let { it >= ReadAheadRules.METERED_SECONDS } ?: (end - wanted >= METERED_BYTES))) return true
        if (room == UNKNOWN || (pieces.lastOrNull()?.size ?: ReservePiece.SIZE) < ReservePiece.SIZE) return false
        if (pieces.size < LEAST_PIECES) return false
        return pieces.size + openings.sumOf { it.size } >= limit() || (free.isEmpty() && !mayGrow)
    }

    /**
     * The reserve is full: whether its connection is better closed than read as slowly as the film plays. Only with a
     * provider that cut twice already (it limits the time of a connection, or how slowly it is read) and gave the film from
     * the middle, and when the reserve then lasts a while: fewer connections in all, and none cut.
     */
    private fun letsGo(): Boolean {
        val rate = filmRate ?: return false
        return resumes && cuts >= CUTS_TO_LEARN && (end - wanted) * 2 / 3 / rate >= scaled(WORTH_CLOSING_MS) / 1_000.0
    }

    /**
     * Ends the request under way, from a thread of its own: closing a connection may wait, and Android forbids it on the
     * screen's thread.
     */
    private fun abort() {
        val current = stream?.takeIf { it !== abortedStream } ?: return
        abortedStream = current
        // Without a thread to spare, the reading one closes it at its next step.
        runCatching { thread(name = "Ondo:ReadAheadStop", isDaemon = true) { runCatching { current.abort() } } }
    }

    private fun now(): Long = System.nanoTime() / 1_000_000 + 1

    private fun scaled(ms: Long): Long = if (ms == NEVER) NEVER else (ms * timeScale).toLong()

    private fun Throwable.asIo(): IOException = this as? IOException ?: IOException(this)

    // The thread that reads ahead.

    /** [generation]: what it is for; null for what is not of one place in the film. */
    private sealed class Step(open val generation: Int? = null) {
        class Ask(val spec: DataSpec, override val generation: Int) : Step()

        class Read(val held: Held, override val generation: Int) : Step()

        class NewPiece(override val generation: Int) : Step()

        object Hang : Step()

        object Free : Step()

        object Check : Step()

        object End : Step()
    }

    private fun work() {
        try {
            val scratch = ByteArray(READ_BYTES)
            while (true) {
                val step = lock.withLock(::next)
                if (step === Step.End) return
                try {
                    take(step, scratch)
                } catch (error: Throwable) {
                    // Whatever it is (a header the system refuses, no memory left), it is the player's to know, never the
                    // end of the app.
                    lock.withLock {
                        doneReading()
                        if (step.generation == generation) {
                            abandon()
                            failed(error.asIo())
                        }
                    }
                }
            }
        } catch (_: Throwable) {
            // Not even the room to read: the films this screen opens from here on have no reserve.
        } finally {
            runCatching(::hang)
            lock.withLock {
                closed = true
                drop()
                worker = null
            }
            runCatching(::release)
        }
    }

    private fun take(step: Step, scratch: ByteArray) {
        when (step) {
            is Step.Ask -> ask(step, scratch)
            is Step.Read -> read(step, scratch)
            is Step.NewPiece -> newPiece(step.generation)
            Step.Hang -> hang()
            Step.Free -> release()
            Step.Check -> check()
            Step.End -> Unit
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
                asked && current == null && spec != null && !suspended -> return Step.Ask(spec.at(end), generation)
                hasExcess() -> return Step.Free
                spec == null || suspended -> idle()
                owner == null && current != null -> {
                    val leaves = detachedAt + scaled(GRACE_MS) - now
                    if (leaves <= 0) return Step.Hang
                    await(leaves)
                }
                // Never while the player waits for bytes on their way.
                (now >= checkAt || room == UNKNOWN) && (current == null || end > wanted) -> return Step.Check
                ended && current != null -> return Step.Hang
                ended || owner == null -> idle()
                current == null -> when {
                    isFull() && !trim() -> idle()
                    restFrom > 0 && end - wanted > restFrom / 3 -> idle()
                    refused && !lastTry && isLow() && now >= refusedAt + scaled(REFUSED_MS) -> {
                        lastTry = true
                        return Step.Ask(spec.at(end), generation)
                    }
                    retryAt == NEVER -> idle()
                    now < retryAt -> await(retryAt - now)
                    else -> return Step.Ask(spec.at(end), generation)
                }
                now < nextRead -> await(nextRead - now)
                isFull() -> when {
                    trim() -> Unit
                    letsGo() -> {
                        restFrom = end - wanted
                        return Step.Hang
                    }
                    else -> idle()
                }
                else -> {
                    val last = pieces.lastOrNull()
                    return if (last != null && last.size < ReservePiece.SIZE) Step.Read(last, generation) else Step.NewPiece(generation)
                }
            }
        }
    }

    /** Until something changes; while it holds memory, the device is looked at now and then all the same. */
    private fun idle() = if (allocated > 0) await(scaled(IDLE_MS)) else changed.await()

    private fun await(ms: Long) {
        changed.await(ms.coerceIn(1, IDLE_MS), TimeUnit.MILLISECONDS)
    }

    private fun DataSpec.at(position: Long): DataSpec = buildUpon().setPosition(position).build()

    /** What the device says of itself, [otherwise] when it refuses to: the film goes on, with a small reserve. */
    private inline fun <T> told(otherwise: T, ask: () -> T): T = runCatching(ask).getOrDefault(otherwise)

    /** The device as it is now: its memory, whoever took it, and its network. */
    private fun check() {
        lock.withLock { checkAt = now() + scaled(CHECK_MS) }
        val pressure = told(Pressure.SHORT) { store.pressure() }
        val counts = told(false) { store.isMetered() }
        measure()
        lock.withLock {
            val now = now()
            metered = counts
            mayGrow = pressure == Pressure.NONE
            if (pressure != Pressure.NONE) calmSince = now
            when (pressure) {
                Pressure.NONE -> shortSince = 0
                Pressure.SHORT -> if (shortSince == 0L) {
                    shortSince = now
                } else if (now - shortSince > scaled(SHORT_MS)) {
                    shortSince = now
                    halve()
                }
                // What was given back takes a moment to be seen.
                Pressure.SEVERE -> if (pieces.size > LEAST_PIECES && now - severeAt > scaled(SEVERE_MS)) {
                    severeAt = now
                    halve()
                    cutShort()
                }
            }
        }
    }

    /** What this film may take: at its start, and once more a minute after a shortage. */
    private fun measure() {
        val held = lock.withLock {
            if (room != UNKNOWN && !(lowered && now() - calmSince > scaled(CALM_MS))) return
            allocated.toLong() * ReservePiece.SIZE
        }
        val bytes = told(0L) { store.memoryBytes(held) }
        lock.withLock {
            room = maxOf(room, bytes)
            lowered = false
        }
    }

    /** Memory to give back: beyond what the film may take, or all of it when none is open or the app is behind. */
    private fun hasExcess(): Boolean = free.isNotEmpty() && (spec == null || suspended || closed || allocated > limit())

    private fun release() {
        while (true) {
            val gone = lock.withLock {
                if (!hasExcess()) {
                    // The next film finds out by itself what the device has.
                    if (allocated == 0) room = UNKNOWN
                    return
                }
                allocated--
                free.removeLast()
            }
            gone.release()
        }
    }

    /** One more piece at the end of the reserve. */
    private fun newPiece(generation: Int) {
        val kept = lock.withLock { free.removeLastOrNull() }
        // The player waits for these bytes: the device is measured after them, its memory asked for then.
        val urgent = kept == null && lock.withLock { pieces.isEmpty() && openings.sumOf { it.count { held -> held.piece is HeapPiece } } < LEAST_PIECES }
        if (kept == null && !urgent) measure()
        val piece = kept ?: (if (room > 0 && !urgent) store.piece() else null) ?: if (lock.withLock { pieces.size < LEAST_PIECES }) HeapPiece() else null
        lock.withLock {
            when {
                // The device has nothing more to give: what there is now is the size.
                piece == null -> lower(allocated.toLong() * ReservePiece.SIZE)
                generation != this.generation -> free.addLast(piece)
                else -> pieces.addLast(Held(piece, end, generation))
            }
            if (piece != null && kept == null) allocated++
        }
    }

    /** Asks the server from the end of what is there. */
    private fun ask(step: Step.Ask, scratch: ByteArray) {
        val request = connect(step.spec)
        // Never two at once: neither this film's last request nor that of a screen left open behind, which gives way.
        while (!CONNECTION.tryAcquire()) {
            holder?.takeIf { it !== this }?.giveWay()
            if (CONNECTION.tryAcquire(WAIT_MS, TimeUnit.MILLISECONDS)) break
            if (lock.withLock { closed || suspended || generation != step.generation }) return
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
                // The film from its start, up to there: bytes that come all the same.
                request.skip(scratch) { received(it) }
                placed = true
            }
            lock.withLock { answeredBy(opened, placed, step) }
        } catch (error: Throwable) {
            lock.withLock {
                abandon()
                if (generation == step.generation) failed(error.asIo())
            }
        }
    }

    private fun answeredBy(opened: FilmStream.Opened, placed: Boolean, step: Step.Ask) {
        if (generation != step.generation) return
        if (asked && placed) {
            // Asked by the player, or since: it takes what the server gives, as without a reserve.
            total = opened.total
            if (openingsTotal != total) dropOpenings()
            answerUri = opened.uri
            answerHeaders = opened.headers
        } else if (asked) {
            // Asked for since: once more, with what comes before passed over.
            return abandon()
        } else if (!opened.ranged || opened.total == UNKNOWN || opened.total != total) {
            // The film cannot be taken up where it was: the player asks for it itself, once the rest is played.
            if (cutAt == 0L) cutFrom()
            if (fault == null) fault = IOException("The film cannot be taken up at ${step.spec.position}")
            retryAt = NEVER
            refused = false
            abandon()
            changed.signalAll()
            return
        }
        if (step.spec.position > 0 && opened.ranged) resumes = true
        if (cutAt > 0 && !cutShown) {
            hiddenCuts++
            lastWaitMs = now() - cutAt
        }
        asked = false
        cutAt = 0
        fault = null
        // The player may have been told meanwhile: this connection answers for it, and the next ones are the thread's.
        retryAt = 0
        refused = false
        lastTry = false
        ended = total != UNKNOWN && end >= total
        changed.signalAll()
    }

    /** The connection is over: [next] closes it. */
    private fun abandon() {
        streamGeneration = GONE
    }

    private fun failed(error: IOException) {
        fault = error
        if (cutAt == 0L) cutFrom()
        changed.signalAll()
        if (asked) {
            // The player's own request: its answer is the player's, and so is the next try.
            asked = false
            cutShown = true
            failure = error
            retryAt = NEVER
            return
        }
        // Told already, the player is the one to ask.
        if (retryAt == NEVER && !refused) return
        val answer = generateSequence<Throwable>(error) { it.cause }.take(6).filterIsInstance<InvalidResponseCodeException>().firstOrNull()
        val asksToWait = answer?.headerFields?.entries?.firstOrNull { "Retry-After".equals(it.key, ignoreCase = true) }?.value?.firstOrNull()
        attempt++
        refusedAt = now()
        refused = answer != null && ReadAheadRules.isRefusal(answer.responseCode)
        val delay = ReadAheadRules.retryDelayMs(attempt, answer?.responseCode, PlaybackRecovery.retryAfter(asksToWait), Math.random())
        retryAt = if (delay == NEVER) NEVER else now() + scaled(delay)
    }

    private fun cut(error: IOException) {
        abandon()
        cuts++
        if (cutAt == 0L) cutFrom()
        fault = error
        if (sinceConnected >= ReadAheadRules.worthBytes(filmRate)) {
            attempt = 0
            fruitless = 0
        } else {
            attempt++
            fruitless++
        }
        // It answers, and gives next to nothing each time: the player says so once the rest is played.
        retryAt = if (fruitless >= ReadAheadRules.MAX_FRUITLESS) NEVER else now() + scaled(ReadAheadRules.retryDelayMs(attempt, null, null))
        changed.signalAll()
    }

    private fun cutFrom() {
        cutAt = now()
        cutShown = false
    }

    private fun read(step: Step.Read, scratch: ByteArray) {
        val request = stream ?: return
        lock.withLock { readingSince = now() }
        val count = try {
            request.read(scratch, minOf(scratch.size, ReservePiece.SIZE - step.held.size))
        } catch (error: Throwable) {
            lock.withLock {
                doneReading()
                if (generation == step.generation && streamGeneration == generation) cut(error.asIo()) else abandon()
            }
            return
        }
        lock.withLock {
            doneReading()
            if (count > 0) receivedBytes += count
            if (generation != step.generation || streamGeneration != generation) return
            if (count < 0) {
                if (total == UNKNOWN || end >= total) {
                    ended = true
                    abandon()
                    changed.signalAll()
                } else if (sinceConnected >= PART_BYTES) {
                    // All it had promised, a part of the film: the next one is asked for as if nothing had happened.
                    abandon()
                    attempt = 0
                    fruitless = 0
                    retryAt = 0
                } else {
                    cut(IOException("The server gave the film up to $end only"))
                }
                return
            }
        }
        received(count)
        step.held.piece.write(step.held.size, scratch, count)
        lock.withLock {
            // Also when its piece went while it was written.
            if (generation != step.generation || pieces.lastOrNull() !== step.held) return
            step.held.size += count
            end += count
            sinceConnected += count
            pace(count)
            changed.signalAll()
        }
    }

    private fun pace(count: Int) {
        val rate = filmRate ?: return
        // Its connections last a limited time: each is worth all it can bring.
        if (cuts >= CUTS_TO_LEARN || (end - wanted) / rate < ReadAheadRules.FREE_SPEED_SECONDS) return
        nextRead = maxOf(nextRead, now()) + count * 1_000L / (rate * ReadAheadRules.FASTER)
    }

    private fun doneReading() {
        if (readingSince > 0) readingMs += now() - readingSince
        readingSince = 0
    }

    /** Closes the connection. */
    private fun hang() {
        val gone = lock.withLock { stream } ?: return
        runCatching(gone::close)
        lock.withLock {
            stream = null
            abortedStream = null
            changed.signalAll()
        }
        holder = null
        CONNECTION.release()
    }

    private companion object {
        /** One request at a time in the whole app, whatever screen asks: many accounts allow one connection. */
        val CONNECTION = Semaphore(1)

        /** Whose it is. */
        @Volatile var holder: ReadAhead? = null

        const val UNKNOWN = -1L
        const val GONE = -1
        const val READ_BYTES = 64 * 1024

        /** The pieces the reserve has whatever the memory: the one read, the one written, one between. */
        const val LEAST_PIECES = 3
        const val WAIT_MS = 50L

        /** The player closes its source at each jump and opens it again at once: the connection waits this long for it. */
        const val GRACE_MS = 5_000L
        const val CUTS_TO_LEARN = 2

        /** A player that opens the film again reads as much as the one before, or stays there after this long. */
        const val OPENING_MS = 1_000L
        const val OPENING_PIECES = 2
        const val MAX_OPENING_PIECES = 4

        /** An answer that gives this much of the film and ends as it said is a part of it, not a cut. */
        const val PART_BYTES = 1024 * 1024L
        const val REFUSED_MS = 3_000L
        const val WORTH_CLOSING_MS = 60_000L
        const val SILENT_MS = 10_000L

        /** Little is left: a server that refused is asked one last time. */
        const val LOW_SECONDS = 10
        const val LOW_BYTES = 8 * 1024 * 1024L

        /** While the film's rate is not known. */
        const val METERED_BYTES = 16 * 1024 * 1024L

        const val CHECK_MS = 1_000L
        const val IDLE_MS = 5_000L

        /** Short of memory for this long, the device gets half of the reserve back. */
        const val SHORT_MS = 10_000L
        const val SEVERE_MS = 5_000L
        const val CALM_MS = 60_000L
    }
}
