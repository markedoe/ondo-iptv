package com.markedoe.ondo.player

import android.os.Debug
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.upstream.DefaultAllocator
import com.markedoe.ondo.core.playback.PlaybackBuffer
import com.markedoe.ondo.diagnostics.DiagEvent
import com.markedoe.ondo.diagnostics.DiagnosticsSink

/** The app's memory (the Java heap) and Android's own count of its collections since the app started; null where it has none. */
class HeapReading(val usedBytes: Long, val maxBytes: Long, val collections: Long? = null, val blocking: Long? = null, val blockingMs: Long? = null) {
    companion object {
        fun now(): HeapReading {
            val runtime = Runtime.getRuntime()
            return read(::count) { runtime.totalMemory() - runtime.freeMemory() to runtime.maxMemory() }
        }

        /** The counts first: a collection ending meanwhile is then seen by the next reading, never counted with the memory from before it. */
        internal fun read(count: (String) -> Long?, memory: () -> Pair<Long, Long>): HeapReading {
            val (collections, blocking, blockingMs) = listOf("gc-count", "blocking-gc-count", "blocking-gc-time").map(count)
            val (used, max) = memory()
            return HeapReading(used, max, collections, blocking, blockingMs)
        }

        private fun count(name: String): Long? = runCatching { Debug.getRuntimeStat("art.gc.$name")?.toLongOrNull() }.getOrNull()
    }
}

/** A collection the app waited for: the whole app stopped, what plays too, about [stoppedMs]. */
class BlockingCollection(val stoppedMs: Long, val beforeBytes: Long, val afterBytes: Long)

/**
 * The memory the player's buffer may take ([PlaybackBuffer.targetBytes]), and its blocks, for every player of the screen
 * one after the other. Media3's own allocator gives its blocks back to the app's memory each time a player stops: a film
 * opened again after a cut of its provider left the whole buffer to collect. Here they are kept for the next opening.
 *
 * [limitBytes] is chosen as playback starts, then again after each collection, the only time the memory in use is known
 * without what is no longer used: more when the rest of the app shrank, less when it grew, once two collections in a row
 * say so (one alone may have left much behind). A memory that stays calm says nothing: a buffer full below what the memory
 * could give then tries a little more ([tryMore]), whose blocks bring the collection that tells.
 */
@OptIn(UnstableApi::class)
class BufferRoom(private val read: () -> HeapReading = HeapReading::now) {
    val allocator = DefaultAllocator(/* trimOnReset = */ false, C.DEFAULT_BUFFER_SEGMENT_SIZE)

    /** The bytes the buffer may hold now. Written on the main thread, read on the player's. */
    @Volatile
    var limitBytes: Int = PlaybackBuffer.MIN_TARGET_BYTES
        private set

    private var last: HeapReading? = null

    /** A lower limit the last collection asked for: it needs the next one to agree. */
    private var lower: Int? = null

    /** Looks in a row without a collection, and how many are waited for before more is tried. */
    private var calm = 0
    private var patience = PATIENCE

    /** The limit before more was tried; null while it is one a collection, or the opening, gave. */
    private var triedFrom: Int? = null

    /** The screen closes: the blocks its player gives back go. */
    @Volatile
    private var closed = false

    private val heldBytes: Long get() = allocator.totalBytesAllocated.toLong() + allocator.unusedBytesAllocated

    /** Before a player is built: the first time from the memory as it is, then as last measured. */
    fun open(): HeapReading {
        val now = read()
        if (last == null) {
            last = now
            set(PlaybackBuffer.targetBytes(now.maxBytes, now.usedBytes - heldBytes))
        }
        return now
    }

    /** Twice a second: the room after a collection, and what is known of one that stopped the app. */
    fun sample(): BlockingCollection? {
        val before = last ?: return null
        val now = read()
        last = now
        if (closed) {
            allocator.trim()
        } else if (now.collections != null && now.collections != before.collections) {
            measured(PlaybackBuffer.targetBytes(now.maxBytes, now.usedBytes - heldBytes))
        } else {
            tryMore(now)
        }
        val stoppedMs = (now.blockingMs ?: return null) - (before.blockingMs ?: return null)
        return if (now.blocking != before.blocking) BlockingCollection(stoppedMs, before.usedBytes, now.usedBytes) else null
    }

    private fun measured(room: Int) {
        val known = triedFrom ?: limitBytes
        val asked = lower
        lower = null
        val next = when {
            room >= known + STEP_BYTES -> room
            room > known - STEP_BYTES -> known
            asked == null -> known.also { lower = room }
            else -> maxOf(asked, room)
        }
        // More was tried for nothing: the next time comes later, so that a memory really full is not collected for it.
        if (triedFrom != null) patience = if (next > known) PATIENCE else minOf(patience * 2, MOST_PATIENCE)
        triedFrom = null
        calm = 0
        if (next != limitBytes) set(next)
    }

    /**
     * No collection for a while and the buffer full at a limit chosen when the memory was: what the app gave up since is
     * not known, and a film that plays from its own blocks may bring no collection for long. A few megabytes more, in
     * steps, within what the memory has free: Android collects in the background as they are taken. Never asked for
     * outright, which would cost the film its processor time.
     */
    private fun tryMore(now: HeapReading) {
        calm += 1
        if (calm < patience || now.collections == null || limitBytes >= PlaybackBuffer.mostBytes(now.maxBytes)) return
        val from = triedFrom ?: limitBytes
        val full = allocator.totalBytesAllocated >= limitBytes - FEW_BYTES
        if (!full || limitBytes + STEP_BYTES > from + TRIED_BYTES || now.usedBytes + STEP_BYTES > now.maxBytes - now.maxBytes / 24) return
        triedFrom = from
        calm = patience - BETWEEN_STEPS
        set(limitBytes + STEP_BYTES)
    }

    private fun set(bytes: Int) {
        limitBytes = bytes
        // The blocks not in use beyond it go now, the others as the film plays them.
        allocator.setTargetBufferSize(bytes)
        allocator.trim()
    }

    /**
     * The room of the player built next, this one's just released: this room, unless blocks are still out. A player whose
     * decoder hangs keeps them for as long as it hangs: they would count against the next one, which could load nothing.
     */
    fun next(): BufferRoom {
        if (!closed && allocator.totalBytesAllocated <= FEW_BYTES) return this
        close()
        return BufferRoom(read)
    }

    /** The screen closes, its player stopped or released: no block is kept, nor those still to come back ([trimIfClosed]). */
    fun close() {
        closed = true
        allocator.setTargetBufferSize(0)
        allocator.trim()
    }

    /** The player stopped, on its own thread: what it gave back goes if the screen closes. */
    fun trimIfClosed() {
        if (closed) allocator.trim()
    }

    companion object {
        /** A change smaller than this is not worth one. */
        const val STEP_BYTES = 8 * 1024 * 1024

        /** Blocks still out after a release, too few to matter to the next player; a buffer this close to its limit is full. */
        const val FEW_BYTES = 1024 * 1024

        /** Tried at most without a collection: more than Android lets a memory grow between two. */
        const val TRIED_BYTES = 32 * 1024 * 1024

        /** Looks come twice a second: 10 s of calm before more is tried, 5 s between steps, 5 min at most when it brings nothing. */
        const val PATIENCE = 20
        const val BETWEEN_STEPS = 10
        const val MOST_PATIENCE = 600
    }
}

/** Live diagnostics: a collection that stopped the app while the player was open, with the memory before and after. */
@OptIn(UnstableApi::class)
internal object BufferDiagnostics {
    fun collected(diagnostics: DiagnosticsSink, player: ExoPlayer, collected: BlockingCollection, room: BufferRoom) {
        if (!diagnostics.isOn) return
        diagnostics.event(
            DiagEvent.MEMORY_BLOCKED, "stoppedMs" to collected.stoppedMs, "beforeMb" to collected.beforeBytes / MB, "afterMb" to collected.afterBytes / MB,
            "playing" to player.playWhenReady, "positionMs" to player.currentPosition, "aheadMs" to player.totalBufferedDuration,
            "bufferMb" to room.allocator.totalBytesAllocated / MB, "limitMb" to room.limitBytes / MB,
        )
    }

    private const val MB = 1024 * 1024
}
