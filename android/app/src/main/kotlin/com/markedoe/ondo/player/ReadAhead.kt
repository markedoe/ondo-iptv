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
    private var jumps = 0
    private var hiddenCuts = 0
    private var shownCuts = 0
    private var lastWaitMs = 0L
    private var cutAt = 0L
    private var cutShown = false

    private var worker: Thread? = null

    // The card, when the viewer asked for it ([keepOnCard]); all of this stays as it is otherwise.
    private var card: ReserveCard? = null
    private var cardThread: Thread? = null

    /** The [cardRound] it serves: a card that no longer answers may hold it past its film. */
    private var cardThreadRound = 0

    /** Moves when the card's file must go: the film closes, the app is behind, the player rests. */
    private var cardRound = 0
    private var cardOpen = false
    private var cardLoss: CardLoss? = null

    /** The places of the file, each of a piece, taken in turn: a card is written in order. */
    private var slots = BooleanArray(0)
    private var nextSlot = 0

    /** The pieces that are on the card only, all ahead of the player; and whether one is on its way back. */
    private var onCard = 0
    private var loading = 0

    /** What was read past the card's pieces when the card was left: it joins the rest once those are read again. */
    private val later = mutableListOf<Held>()

    /** The server gives this film from the middle, or says it can: what a card loses is to be had again. */
    private var takesUp = false
    private var jumpedAt = 0L

    /** As [jumpedAt], but for the film's first opening, which is no jump. */
    private var soughtAt = 0L
    private var cardSince = 0L
    private var cardWritten = 0L
    private var slowestWriteMs = 0L

    /** Why the card was left: none there, no room on it, too slow, in error, taken out, or the device short of memory. */
    enum class CardLoss { ABSENT, FULL, SLOW, FAILED, EJECTED, MEMORY }

    /** [memory]: null while it is on the card only, in [slot]. */
    private class Held(@Volatile var memory: ReservePiece?, val start: Long, val generation: Int) {
        /** Counts its goings and comings: what was read of its memory meanwhile may be another piece's. */
        @Volatile var moves = 0
        var slot = NO_SLOT
        var checksum = 0L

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
        /** Null when the viewer did not ask for it. */
        val card: Card? = null,
        /** The times it started from little or nothing with no fault of the provider: the film's start, a jump, a return to the app. */
        val jumps: Int = 0,
    ) {
        data class Card(
            /** A file is open on it. */
            val used: Boolean,
            val bytes: Long,
            val writtenBytes: Long,
            /** The longest it took to write a piece. */
            val slowestWriteMs: Long,
            val loss: CardLoss?,
        )
    }

    /** What the next film may use once its memory is full; null, as at first: memory alone. */
    fun keepOnCard(card: ReserveCard?) = lock.withLock {
        if (card == null && this.card != null) loseCard(CardLoss.ABSENT)
        this.card = card
    }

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
            takesUp = false
            requests = 0
            hiddenCuts = 0
            shownCuts = 0
            lastWaitMs = 0
            receivedBytes = 0
            readingMs = 0
            filmRate = null
            bufferBytes = null
            cardWritten = 0
            slowestWriteMs = 0
            // Each film tries it again, unless it failed.
            if (cardLoss != CardLoss.FAILED) cardLoss = null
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
        if (behind) {
            cardRound++
            giveBack()
        }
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
        if (card != null) {
            leaveStuckCard()
            // What may go to the card depends on the buffer.
            changed.signalAll()
        }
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
            card = if (card == null) null else State.Card(cardOpen, onCard.toLong() * ReservePiece.SIZE, cardWritten, slowestWriteMs, cardLoss),
            jumps = jumps,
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
                val moves = from.moves
                // On its way to the card since: it is waited for again.
                val memory = from.memory ?: continue
                val at = (position - from.start).toInt()
                val count = minOf(length, from.size - at)
                val error = runCatching { memory.read(at, buffer, offset, count) }.exceptionOrNull()
                // Let go of meanwhile (the app left the screen): it is read again once it is back.
                if (!played(this, from, moves, position + count)) continue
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
        jumpedAt = now()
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
        if (!first) soughtAt = jumpedAt
        if (first || position != wanted) jumps++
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
        var waitedSince = 0L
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
                last?.takeIf { it.generation == generation && it.memory != null && position < it.end && position >= it.start }?.let { return it }
                val there = pieces.firstOrNull { position < it.end && position >= it.start } ?: throw IOException("The reserve is gone")
                if (there.memory != null) return there
                // On the card only: read back at once, or asked of the provider.
                val now = now()
                if (waitedSince == 0L) waitedSince = now
                val jumped = now - jumpedAt < scaled(CARD_JUMP_MS)
                val left = waitedSince + scaled(if (jumped) CARD_WAIT_MS else cardPatienceMs()) - now
                when {
                    left > 0 -> {
                        trim()
                        changed.signalAll()
                        changed.await(minOf(left, CARD_WAIT_MS), TimeUnit.MILLISECONDS)
                    }
                    // Busy with what it is given to write, as a rule: it serves again from here.
                    jumped -> leaveCard()
                    else -> loseCard(CardLoss.SLOW)
                }
                continue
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
    private fun played(source: Source, from: Held, moves: Int, position: Long): Boolean = lock.withLock {
        if (owner !== source) throw IOException("The reserve is gone")
        source.opening?.let { return it in openings }
        if (from.generation != generation || from.moves != moves) return false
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
        cardRound++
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
        jumps++
        letGo()
        ended = over
    }

    private fun letGo() {
        generation++
        pieces.forEach(::letGoOf)
        pieces.clear()
        dropLater()
        dropOpenings()
        end = wanted
        nextRead = 0
        restFrom = 0
        abort()
        changed.signalAll()
    }

    /** A piece that is no longer of the reserve: its memory, or its place on the card, serves another. */
    private fun letGoOf(held: Held) {
        held.memory?.let(free::addLast) ?: onCard--
        if (held.slot != NO_SLOT) slots[held.slot] = false
    }

    private fun dropLater() {
        later.forEach(::letGoOf)
        later.clear()
    }

    private fun dropOpenings() {
        openings.forEach { opening -> opening.forEach(::letGoOf) }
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
    private fun canSetAside(read: List<Held>): Boolean = read.size in 1..OPENING_PIECES && total != UNKNOWN && read.all { it.memory != null } &&
        openings.none { it.first().start <= read.first().start && it.last().end > read.first().start } &&
        openings.sumOf { it.size } + read.size <= if (room == UNKNOWN) MAX_OPENING_PIECES else minOf(MAX_OPENING_PIECES, limit() / 8)

    /** Pieces the player is done with go back, but for the film's first; true when one did. */
    private fun trim(): Boolean {
        var went = false
        // What the player jumped over on the card is not worth reading back.
        while (onCard > 0 && hasCardBehind()) {
            letGoOf(pieces.removeFirst())
            went = true
        }
        // With a card, its pieces need some of the memory to come back through.
        // What there is, not what was hoped for: a device short of memory gives no more, and what is behind must make room.
        val own = (memoryPieces() - openings.sumOf { it.size }).coerceAtLeast(0)
        val capacity = own.toLong() * ReservePiece.SIZE / if (onCard > 0) 2 else 1
        val keep = ReadAheadRules.behindBytes(capacity, bufferBytes, filmRate)
        while (pieces.size > 1 && pieces.first().end <= wanted - keep) {
            val gone = pieces.removeFirst()
            if (gone.start == 0L && canSetAside(listOf(gone))) {
                openings += listOf(gone)
                openingsTotal = total
            } else {
                letGoOf(gone)
            }
            went = true
        }
        return went
    }

    private fun halve() {
        if (room == UNKNOWN) return
        lower(minOf(room, allocated.toLong() * ReservePiece.SIZE) / 2)
        dropLater()
        if (onCard > 0 && limit() < CARD_LEAST_MEMORY) loseCard(CardLoss.MEMORY)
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
        if (inMemory() <= most) return
        while (inMemory() > most && pieces.last().start > wanted) letGoOf(pieces.removeLast())
        end = pieces.last().end
        ended = false
        abandon()
        abort()
    }

    /** The pieces the reserve may have; never none: a few carry the film as it comes. */
    private fun limit(): Int = maxOf((room / ReservePiece.SIZE).toInt(), LEAST_PIECES)

    private fun inMemory(): Int = pieces.size - onCard + loading + later.size

    private fun aheadSeconds(): Long? = filmRate?.let { (end - wanted) / it }

    private fun isLow(): Boolean = aheadSeconds()?.let { it < LOW_SECONDS } ?: (end - wanted < LOW_BYTES)

    /** No room for more, or enough on a network that counts what it carries. */
    private fun isFull(): Boolean {
        if (metered && (aheadSeconds()?.let { it >= ReadAheadRules.METERED_SECONDS } ?: (end - wanted >= METERED_BYTES))) return true
        if (room == UNKNOWN || (pieces.lastOrNull()?.size ?: ReservePiece.SIZE) < ReservePiece.SIZE) return false
        if (pieces.size < LEAST_PIECES) return false
        // Beyond the card's pieces, only those on their way to it: the others' memory is for the ones that come back.
        if (onCard > 0 && pieces.size - 1 - pieces.indexOfLast { it.memory == null } >= staging()) return true
        return inMemory() + openings.sumOf { it.size } >= limit() || (free.isEmpty() && !mayGrow)
    }

    /**
     * The reserve is full: whether its connection is better closed than read as slowly as the film plays. Only with a
     * provider that cut twice already (it limits the time of a connection, or how slowly it is read) and gave the film from
     * the middle, and when the reserve then lasts a while: fewer connections in all, and none cut.
     */
    private fun letsGo(): Boolean {
        val rate = filmRate ?: return false
        // The card makes room.
        if (toCard() != null) return false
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
            if (card != null && cardThread == null && toCard() != null) startCard()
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
        lock.withLock(::leaveStuckCard)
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
        val urgent = kept == null && lock.withLock { pieces.isEmpty() && openings.sumOf { it.count { held -> held.memory is HeapPiece } } < LEAST_PIECES }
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
                // Ended from here, when the card went with what came before: no failure of the provider.
                val ours = streamGeneration == step.generation
                abandon()
                if (ours && generation == step.generation) failed(error.asIo())
            }
        }
    }

    private fun answeredBy(opened: FilmStream.Opened, placed: Boolean, step: Step.Ask) {
        if (generation != step.generation) return
        takesUp = if (step.spec.position > 0) opened.ranged else takesUp || opened.resumable
        if (asked && placed) {
            // Asked by the player, or since: it takes what the server gives, as without a reserve.
            total = opened.total
            if (openingsTotal != total) dropOpenings()
            answerUri = opened.uri
            answerHeaders = opened.headers
        } else if (asked) {
            // Asked for since: once more, with what comes before passed over.
            return abandon()
        } else if (step.spec.position != end) {
            // Asked before the card went with what it held: once more, from there.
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
        // Only a full piece goes to the card.
        step.held.memory?.write(step.held.size, scratch, count)
        lock.withLock {
            // Also when its piece went while it was written.
            if (generation != step.generation || pieces.lastOrNull() !== step.held) return
            step.held.size += count
            end += count
            sinceConnected += count
            if (later.firstOrNull()?.start == end) {
                // What the card had is there again: the rest was never lost, and the film is asked for after it.
                pieces += later
                later.clear()
                end = pieces.last().end
                ended = total != UNKNOWN && end >= total
                retryAt = 0
                abandon()
            }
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

    // The card: a thread of its own, that nobody waits for but the player after a jump, and then for a moment only. The
    // pieces next to play are always in memory; those further ahead go to the card, in order, and come back in time.

    private sealed interface CardStep {
        /** The card takes this one. */
        class Write(val held: Held, val memory: ReservePiece, val slot: Int) : CardStep

        /** [memory]: where it goes back to, null when it is still to be had. */
        class Load(val held: Held, val memory: ReservePiece?) : CardStep

        object End : CardStep
    }

    private fun hasCardBehind(): Boolean {
        for (held in pieces) {
            if (held.end > wanted) return false
            if (held.memory == null) return true
        }
        return false
    }

    /** The pieces that stay in memory, from the first. */
    private fun front(): Int = memoryPieces() - openings.sumOf { it.size } - later.size - staging()

    /** The pieces on their way to the card; fewer where the memory is small, for those next to play. */
    private fun staging(): Int = minOf(CARD_STAGING, memoryPieces() / 4)

    /** What the memory comes to: what the film may take, or what it has when the device gives no more. */
    private fun memoryPieces(): Int = if (mayGrow) limit() else minOf(limit(), allocated)

    /** The next piece for the card: the first full one after those it has, or past the front; null when it can take none. */
    private fun toCard(): Held? {
        if (card == null || cardLoss != null || room == UNKNOWN || memoryPieces() < CARD_LEAST_MEMORY) return null
        // Still held by the film before, on a card that does not answer.
        if (cardThread != null && cardThreadRound != cardRound) return null
        // What a card loses is asked of the provider again, which must give it, and before what is in memory is played.
        if (!takesUp || total == UNKNOWN || !coversALoss()) return null
        if (cardOpen && slots[nextSlot]) return null
        // The memory comes first.
        if (onCard == 0 && (inMemory() + openings.sumOf { it.size } < memoryPieces() || pieces.last().size < ReservePiece.SIZE)) return null
        val at = if (onCard > 0) pieces.indexOfLast { it.memory == null } + 1 else front()
        return pieces.getOrNull(at)?.takeIf { it.size == ReservePiece.SIZE && it.start > wanted }
    }

    /** The memory ahead of the card's pieces and the player's own buffer last long enough to see that a card is stuck. */
    private fun coversALoss(): Boolean {
        val rate = filmRate ?: return true
        val ahead = (front() - pieces.takeWhile { it.end <= wanted }.size).toLong() * ReservePiece.SIZE
        return ahead + (bufferBytes ?: 0) >= rate * CARD_COVER_SECONDS
    }

    /**
     * How long a piece may take: half of what is left to play before the card's own pieces, so less and less. Just after a
     * jump little is left whatever the card does: an ordinary pause of it is no reason to leave it for the whole film.
     */
    private fun cardStuckMs(): Long {
        val rate = filmRate ?: return 2 * CARD_LEAST_STUCK_MS
        val first = pieces.firstOrNull { it.memory == null }?.start ?: end
        return ((first - wanted + (bufferBytes ?: 0)) * 500 / rate)
            .coerceIn(if (cardSince - soughtAt < scaled(CARD_SETTLE_MS)) 2 * CARD_LEAST_STUCK_MS else CARD_LEAST_STUCK_MS, CARD_STUCK_MS)
    }

    private fun leaveStuckCard() {
        if (cardSince > 0 && now() - cardSince > scaled(cardStuckMs())) loseCard(CardLoss.SLOW)
    }

    /** The next piece to read back. */
    private fun fromCard(): Held? {
        if (onCard == 0 || inMemory() + openings.sumOf { it.size } >= limit()) return null
        val at = pieces.indexOfFirst { it.memory == null }
        // A player that steps back keeps some behind: two ahead come first all the same.
        val ahead = at - pieces.count { it.end <= wanted }
        return pieces[at].takeIf { (at < front() || ahead < 2) && (free.isNotEmpty() || mayGrow || isCardAwaited()) }
    }

    private fun startCard() {
        val round = cardRound
        cardThreadRound = round
        cardThread = runCatching { thread(name = "Ondo:Card", isDaemon = true) { workOnCard(round) } }.getOrNull()
        if (cardThread == null) loseCard(CardLoss.MEMORY)
    }

    private fun workOnCard(round: Int) {
        var file: CardFile? = null
        try {
            val scratch = ByteArray(CARD_BYTES)
            val card = lock.withLock { card.takeUnless { isCardOver(round) } } ?: return
            file = card.open { lock.withLock { if (cardRound == round) loseCard(CardLoss.EJECTED) } }
            val places = ((file?.room ?: 0) / ReservePiece.SIZE).toInt()
            lock.withLock {
                if (isCardOver(round)) return
                if (file == null) loseCard(CardLoss.ABSENT) else if (places == 0) loseCard(CardLoss.FULL)
                slots = BooleanArray(places)
                nextSlot = 0
                cardOpen = places > 0
            }
            while (true) {
                when (val step = lock.withLock { nextOnCard(round) }) {
                    CardStep.End -> return
                    is CardStep.Write -> writeToCard(checkNotNull(file), step, round, scratch)
                    is CardStep.Load -> loadFromCard(checkNotNull(file), step, round, scratch)
                }
            }
        } catch (error: Throwable) {
            val why = if (error is CardGoneException) CardLoss.EJECTED else runCatching { file?.whyItFails() }.getOrNull() ?: CardLoss.FAILED
            lock.withLock { if (cardRound == round) loseCard(why) }
        } finally {
            runCatching { file?.close() }
            val last = lock.withLock {
                cardSince = 0
                // Nothing is on it: a film that closes, the app behind, and a card that is left see to it.
                cardOpen = false
                cardThread = null
                changed.signalAll()
                worker == null
            }
            if (last) runCatching(::release)
        }
    }

    private fun nextOnCard(round: Int): CardStep {
        while (true) {
            cardSince = 0
            if (isCardOver(round)) return CardStep.End
            fromCard()?.let { held ->
                val memory = free.removeLastOrNull()
                if (memory == null) allocated++
                loading = 1
                cardSince = now()
                return CardStep.Load(held, memory)
            }
            toCard()?.let { held ->
                cardSince = now()
                return CardStep.Write(held, checkNotNull(held.memory), nextSlot)
            }
            changed.await()
        }
    }

    private fun isCardOver(round: Int): Boolean = closed || cardRound != round || cardLoss != null

    /** Whether the player waits for a piece of the card, which comes before any writing. */
    private fun isCardAwaited(): Boolean = onCard > 0 && pieces.firstOrNull { it.end > wanted }?.memory == null

    private fun writeToCard(file: CardFile, step: CardStep.Write, round: Int, scratch: ByteArray) {
        val checksum = java.util.zip.CRC32()
        val began = now()
        fun isOff() = isCardOver(round) || step.held.generation != generation || isCardAwaited()
        for (at in 0 until ReservePiece.SIZE step CARD_BYTES) {
            if (lock.withLock(::isOff)) return
            val read = runCatching { step.memory.readBeside(at, scratch, CARD_BYTES) }
            // Given back meanwhile: no fault of the card.
            if (read.isFailure) return
            checksum.update(scratch, 0, CARD_BYTES)
            file.write(step.slot.toLong() * ReservePiece.SIZE + at, scratch, CARD_BYTES)
            lock.withLock { cardWritten += CARD_BYTES }
        }
        lock.withLock {
            slowestWriteMs = maxOf(slowestWriteMs, now() - began)
            val held = step.held
            if (isOff() || held.start <= wanted || held !in pieces) return
            held.slot = step.slot
            held.checksum = checksum.value
            // In this order: a reader takes the count first, so it never trusts memory that serves another piece.
            held.memory = null
            held.moves++
            slots[step.slot] = true
            nextSlot = (step.slot + 1) % slots.size
            onCard++
            free.addLast(step.memory)
            changed.signalAll()
        }
    }

    private fun loadFromCard(file: CardFile, step: CardStep.Load, round: Int, scratch: ByteArray) {
        val held = step.held
        var memory = step.memory
        var back = false
        try {
            if (memory == null) memory = store.piece()
            if (memory == null) return lock.withLock { if (isCardAwaited()) loseCard(CardLoss.MEMORY) else mayGrow = false }
            val checksum = java.util.zip.CRC32()
            for (at in 0 until ReservePiece.SIZE step CARD_BYTES) {
                if (lock.withLock { isCardOver(round) || held.generation != generation }) return
                file.read(held.slot.toLong() * ReservePiece.SIZE + at, scratch, CARD_BYTES)
                checksum.update(scratch, 0, CARD_BYTES)
                memory.write(at, scratch, CARD_BYTES)
            }
            if (checksum.value != held.checksum) throw IOException("The card gave something else back")
            back = true
        } finally {
            lock.withLock {
                loading = 0
                when {
                    memory == null -> allocated--
                    back && held.memory == null && held in pieces -> {
                        slots[held.slot] = false
                        held.slot = NO_SLOT
                        held.moves++
                        held.memory = memory
                        onCard--
                    }
                    else -> free.addLast(memory)
                }
                changed.signalAll()
            }
        }
    }

    /** How long the player waits for a piece of the card: as long as its own buffer covers it, then hardly. */
    private fun cardPatienceMs(): Long {
        val buffered = bufferBytes ?: return CARD_WAIT_MS
        return if (buffered >= (filmRate ?: 0) * CARD_LOW_SECONDS) CARD_STUCK_MS else CARD_LOW_WAIT_MS
    }

    /** The film goes on without the card. */
    private fun loseCard(why: CardLoss) {
        if (cardLoss != null) return
        cardLoss = why
        changed.signalAll()
        leaveCard()
    }

    /** What is in memory before the card's pieces stays, and what comes after them if it is worth one more request; the rest is asked for again. */
    private fun leaveCard() {
        val first = pieces.indexOfFirst { it.memory == null }
        if (first < 0) return
        dropLater()
        val lost = pieces.indexOfLast { it.memory == null } + 1 - first
        val after = pieces.size - first - lost
        // Pieces that follow one another: what is read again ends where these begin.
        if (after in lost..CARD_STAGING + 1 && pieces[first].start >= wanted && cardLoss != CardLoss.MEMORY) {
            repeat(after) { later.add(0, pieces.removeLast()) }
        }
        while (pieces.size > first) letGoOf(pieces.removeLast())
        end = pieces.lastOrNull()?.end ?: wanted
        if (end < wanted) {
            pieces.forEach(::letGoOf)
            pieces.clear()
            end = wanted
        }
        ended = false
        restFrom = 0
        nextRead = 0
        if (fault == null) retryAt = 0
        if (streamGeneration == generation) abandon()
        abort()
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
        const val NO_SLOT = -1

        /** The memory a card needs: the pieces next to play, those on their way to it ([CARD_STAGING]) and from it. */
        const val CARD_LEAST_MEMORY = 16
        const val CARD_STAGING = 6
        const val CARD_BYTES = 256 * 1024

        /** After a jump to a piece on the card, the provider is asked instead if it takes longer. */
        const val CARD_WAIT_MS = 500L
        const val CARD_JUMP_MS = 3_000L
        const val CARD_LOW_SECONDS = 5
        const val CARD_LOW_WAIT_MS = 100L
        const val CARD_STUCK_MS = 5_000L
        const val CARD_LEAST_STUCK_MS = 1_000L
        const val CARD_SETTLE_MS = 5_000L

        /** Less than this to play ahead of the card's pieces, and nothing goes to it: it would be found stuck too late. */
        const val CARD_COVER_SECONDS = 4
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
