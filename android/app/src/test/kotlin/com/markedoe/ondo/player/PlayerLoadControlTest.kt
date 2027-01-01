package com.markedoe.ondo.player

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.markedoe.ondo.HangGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The player's buffer stops growing at the bytes the app's memory holds, whatever length is chosen in Settings: a 4K
 * film fills Media3's own 144 MB in seconds, more than a TV gives the app.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class PlayerLoadControlTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    private val playerId = PlayerId("test")
    private val timeline = SinglePeriodTimeline(7_200_000_000, true, false, false, null, MediaItem.fromUri("https://example.com/film.mkv"))
    /** A TV that gives the app 128 MB, 88 of them in use: 18 MB for the buffer. */
    private var heap = HeapReading(usedBytes = 88 * MB, maxBytes = 128 * MB, collections = 1)
    private fun room() = BufferRoom { heap }.also { it.open() }
    private val targetBytes = room().limitBytes

    private fun parameters(bufferedMs: Long) = LoadControl.Parameters(
        playerId, timeline, MediaSource.MediaPeriodId(timeline.getUidOfPeriod(0)), 0, bufferedMs * 1_000, 1f, true, false, C.TIME_UNSET, C.TIME_UNSET,
    )

    /** The buffer filled up to [bytes], as the player's loading does. */
    private fun LoadControl.filledWith(bytes: Int) = apply {
        onPrepared(playerId)
        onTracksSelected(parameters(0), TrackGroupArray.EMPTY, emptyArray())
        val allocator = getAllocator(playerId)
        repeat((bytes + allocator.individualAllocationLength - 1) / allocator.individualAllocationLength) { allocator.allocate() }
    }

    @Test
    fun aChosenLengthStopsLoadingAtTheMemoryLimit() {
        assertEquals((88 * MB).let { 128 * MB - it - 128 * MB / 6 }.toInt(), targetBytes)
        val control = playerLoadControl(bufferSeconds = 10, isLive = false, room = room()) {}
        assertTrue("under the limit, loading goes on", control.filledWith(targetBytes / 2).shouldContinueLoading(parameters(3_000)))
        val full = playerLoadControl(bufferSeconds = 10, isLive = false, room = room()) {}.filledWith(targetBytes)
        assertFalse("at the limit, loading waits, even under 15 s", full.shouldContinueLoading(parameters(3_000)))
        assertTrue("and the picture starts without the 10 s, which would not fit", full.shouldStartPlayback(parameters(3_000)))
    }

    /** Nothing waits for its time: minutes loaded are enough, as ever. */
    @Test
    fun minutesLoadedAreEnough() {
        val control = playerLoadControl(bufferSeconds = 0, isLive = false, room = room(), lateSound = LateSound()) {}.filledWith(targetBytes / 2)
        assertFalse(control.shouldContinueLoading(parameters(300_000)))
    }

    @Test
    fun automaticStopsLoadingAtTheMemoryLimit() {
        val full = playerLoadControl(bufferSeconds = 0, isLive = false, room = room()) {}.filledWith(targetBytes)
        assertFalse(full.shouldContinueLoading(parameters(3_000)))
        assertTrue(full.shouldStartPlayback(parameters(500)))
    }

    /** The memory is measured after a collection only; the buffer then keeps to what is left, both ways. */
    @Test
    fun theBufferFollowsTheMemoryLeft() {
        heap = HeapReading(usedBytes = 200 * MB, maxBytes = 384 * MB, collections = 10)
        val room = room()
        assertEquals("half of the 184 MB left", 92 * MB, room.limitBytes.toLong())
        val control = playerLoadControl(bufferSeconds = 0, isLive = false, room = room) {}.filledWith((60 * MB).toInt())
        assertTrue(control.shouldContinueLoading(parameters(8_000)))

        heap = HeapReading(usedBytes = 370 * MB, maxBytes = 384 * MB, collections = 10)
        room.sample()
        assertEquals("not collected yet: nothing is known", 92 * MB, room.limitBytes.toLong())

        // 340 MB in use, 60 of them the buffer's own: 104 MB left without it.
        heap = HeapReading(usedBytes = 340 * MB, maxBytes = 384 * MB, collections = 11)
        room.sample()
        assertEquals("one collection may have left much behind", 92 * MB, room.limitBytes.toLong())
        heap = HeapReading(usedBytes = 341 * MB, maxBytes = 384 * MB, collections = 12)
        room.sample()
        assertEquals("two agree", 40 * MB, room.limitBytes.toLong())
        assertFalse("no more is loaded", control.shouldContinueLoading(parameters(8_000)))
        assertTrue("what there is plays", control.shouldStartPlayback(parameters(500)))

        heap = HeapReading(usedBytes = 240 * MB, maxBytes = 384 * MB, collections = 13)
        room.sample()
        assertEquals("the rest of the app shrank", 102 * MB, room.limitBytes.toLong())
        assertTrue(control.shouldContinueLoading(parameters(8_000)))

        for (collection in 14L..17L) {
            heap = HeapReading(usedBytes = if (collection % 2 == 0L) 383 * MB else 240 * MB, maxBytes = 384 * MB, collections = collection)
            room.sample()
            assertEquals("they do not agree", 102 * MB, room.limitBytes.toLong())
        }
        for (collection in 18L..19L) {
            heap = HeapReading(usedBytes = 383 * MB + 60 * MB, maxBytes = 384 * MB, collections = collection)
            room.sample()
        }
        assertEquals("4 s of a 65 Mb/s film whatever is left", 32 * MB, room.limitBytes.toLong())
    }

    /**
     * A film opened just after the app, its memory nearly full of what is no longer used: the buffer starts at its least
     * and has its full size at the first look (twice a second) after the collection that frees the rest, whether that one
     * came before the first look or after one that freed little.
     */
    @Test
    fun aFilmOpenedWithTheMemoryFullGetsItsWholeBufferOnceItIsCollected() {
        for (collectionsBefore in listOf(emptyList(), listOf(345 * MB), listOf(345 * MB, 350 * MB), listOf(200 * MB))) {
            heap = HeapReading(usedBytes = 352 * MB, maxBytes = 384 * MB, collections = 10)
            val room = room()
            assertEquals(32 * MB, room.limitBytes.toLong())
            val control = playerLoadControl(bufferSeconds = 0, isLive = false, room = room) {}.filledWith((32 * MB).toInt())
            assertFalse(control.shouldContinueLoading(parameters(4_000)))

            for ((index, used) in collectionsBefore.withIndex()) {
                heap = HeapReading(usedBytes = used, maxBytes = 384 * MB, collections = 11L + index)
                // One look for the first ones, two collections between looks for the last.
                if (index == 0) room.sample()
            }
            heap = HeapReading(usedBytes = 165 * MB, maxBytes = 384 * MB, collections = 14)
            room.sample()
            assertEquals("after $collectionsBefore", 120 * MB, room.limitBytes.toLong())
            assertTrue(control.shouldContinueLoading(parameters(4_000)))
        }
    }

    /** A collection that ends while the memory is read is seen by the next look, not missed. */
    @Test
    fun aCollectionDuringAReadingIsSeenByTheNext() {
        var collections = 10L
        var used = 352 * MB
        fun look() = HeapReading.read({ if (it == "gc-count") collections else 0 }) {
            val memory = used to 384 * MB
            collections = 11
            used = 165 * MB
            memory
        }
        val room = BufferRoom { look() }.also { it.open() }
        assertEquals(32 * MB, room.limitBytes.toLong())
        room.sample()
        assertEquals("half of the 219 MB left", 219 * MB / 2, room.limitBytes.toLong())
    }

    /**
     * The memory freed without a collection to tell it, and a film that plays from its own blocks: after 10 s the buffer
     * takes a little more, whose blocks bring the collection. A memory really full gives nothing: it is tried less and less.
     */
    @Test
    fun aCalmMemoryIsLookedIntoByTakingALittleMore() {
        fun film(rest: () -> Long): Triple<List<Int>, BufferRoom, () -> Long> {
            var collections = 10L
            var garbage = 300 * MB - rest()
            var fresh = 0L
            lateinit var room: BufferRoom
            var held = 0L
            room = BufferRoom {
                val now = room.allocator.totalBytesAllocated.toLong()
                fresh += maxOf(0, now - held)
                held = now
                // Android collects once 16 MB were taken since the last time.
                if (fresh >= 16 * MB) {
                    collections += 1
                    fresh = 0
                    garbage = 0
                }
                HeapReading(usedBytes = rest() + garbage + now, maxBytes = 384 * MB, collections = collections)
            }.also { room = it }
            room.open()
            val limits = ArrayList<Int>()
            // The film's first seconds, and their collection, come before the app frees what it held.
            fresh = -(room.limitBytes.toLong())
            repeat(1_200) {
                while (room.allocator.totalBytesAllocated < room.limitBytes) room.allocator.allocate()
                room.sample()
                limits += (room.limitBytes / MB).toInt()
            }
            return Triple(limits, room) { collections }
        }
        val (freed, _, _) = film { 133 * MB }
        assertEquals("the opening's", 32, freed[0])
        assertTrue("nothing for 10 s", freed.take(18).all { it == 32 })
        val whole = freed.indexOf(120)
        assertTrue("its whole size within 20 s of calm: ${whole / 2.0} s", whole in 20..40)

        val (full, _, collected) = film { 300 * MB }
        assertTrue("within what the memory has", full.max() <= 64)
        assertEquals("the size known to fit, most of the time", 32, full.sorted()[full.size / 2])
        assertTrue("tried ${collected() - 10} times in 10 minutes", collected() - 10 in 1..8)
    }

    /** A room of 384 MB of memory at its best, 120 MB, its blocks taken by the film. */
    private class Filled(val room: BufferRoom, val blocks: ArrayDeque<androidx.media3.exoplayer.upstream.Allocation>) {
        /** The film plays: its blocks go back until [bytes] are left. */
        fun playedDownTo(bytes: Long) {
            while (room.allocator.totalBytesAllocated > bytes) room.allocator.release(blocks.removeFirst())
        }
    }

    private fun filled(room: BufferRoom): Filled {
        val control = playerLoadControl(bufferSeconds = 0, isLive = false, room = room) {}
        control.onPrepared(playerId)
        // Media3 sets the allocator's own target here, to its largest buffer.
        control.onTracksSelected(parameters(0), TrackGroupArray.EMPTY, emptyArray())
        val blocks = ArrayDeque<androidx.media3.exoplayer.upstream.Allocation>()
        while (room.allocator.totalBytesAllocated < room.limitBytes) blocks += room.allocator.allocate()
        return Filled(room, blocks)
    }

    /** A lower limit gives its memory back: the blocks the film returns are not kept, though Media3 would. */
    @Test
    fun aLowerLimitGivesItsBlocksBackAsTheFilmPlays() {
        heap = HeapReading(usedBytes = 100 * MB, maxBytes = 384 * MB, collections = 10)
        val film = filled(room())
        assertEquals(120 * MB, film.room.limitBytes.toLong())
        for (collection in 11L..12L) {
            heap = HeapReading(usedBytes = 383 * MB + 120 * MB, maxBytes = 384 * MB, collections = collection)
            film.room.sample()
        }
        assertEquals(32 * MB, film.room.limitBytes.toLong())
        film.playedDownTo(80 * MB)
        film.room.sample()
        assertEquals("over the limit: none is kept", 0, film.room.allocator.unusedBytesAllocated)
        film.playedDownTo(32 * MB)
        film.room.sample()
        assertEquals(0, film.room.allocator.unusedBytesAllocated)
        film.playedDownTo(20 * MB)
        film.room.sample()
        assertEquals("the film's own, used again", 12 * MB, film.room.allocator.unusedBytesAllocated.toLong())

        // A segment of 9 MB over the limit, as a film in pieces loads them: its blocks serve the next one.
        while (film.room.allocator.totalBytesAllocated < 41 * MB) film.blocks += film.room.allocator.allocate()
        film.playedDownTo(20 * MB)
        film.room.sample()
        assertEquals("over once: not dropped all along", 21 * MB, film.room.allocator.unusedBytesAllocated.toLong())
    }

    /** More was tried and the collection says no: what was tried goes back. */
    @Test
    fun aTryForNothingGivesItsBlocksBack() {
        heap = HeapReading(usedBytes = 320 * MB, maxBytes = 384 * MB, collections = 10)
        val room = room()
        val film = filled(room)
        repeat(BufferRoom.PATIENCE) { room.sample() }
        assertEquals("tried", 40 * MB, room.limitBytes.toLong())
        while (room.allocator.totalBytesAllocated < room.limitBytes) film.blocks += room.allocator.allocate()
        heap = HeapReading(usedBytes = 360 * MB, maxBytes = 384 * MB, collections = 11)
        room.sample()
        assertEquals("for nothing", 32 * MB, room.limitBytes.toLong())
        film.playedDownTo(32 * MB)
        room.sample()
        assertEquals(0, room.allocator.unusedBytesAllocated)
    }

    /** A twelfth of the memory stays free, 16 MB at least, and a small memory is never tried; a full one is said, once. */
    @Test
    fun moreIsNeverTriedInAMemoryNearlyFull() {
        heap = HeapReading(usedBytes = 345 * MB, maxBytes = 384 * MB, collections = 10)
        val room = room()
        filled(room)
        repeat(200) { room.sample() }
        assertEquals("345 and 8 would leave less than 32 MB", 32 * MB, room.limitBytes.toLong())
        assertEquals(345 * MB, room.takeFull()?.usedBytes)
        repeat(200) { room.sample() }
        assertNull("once", room.takeFull())
        heap = HeapReading(usedBytes = 370 * MB, maxBytes = 384 * MB, collections = 11)
        repeat(200) { room.sample() }
        assertEquals("again after a collection", 370 * MB, room.takeFull()?.usedBytes)

        heap = HeapReading(usedBytes = 160 * MB, maxBytes = 192 * MB, collections = 10)
        val small = room()
        val limit = small.limitBytes
        filled(small)
        repeat(200) { small.sample() }
        assertEquals("a small memory", limit, small.limitBytes)
        assertNull(small.takeFull())
    }

    /** Only a full buffer waits for more: one that fills, or empties in a cut, has other needs. */
    @Test
    fun onlyAFullBufferCountsTheCalm() {
        heap = HeapReading(usedBytes = 320 * MB, maxBytes = 384 * MB, collections = 10)
        val room = room()
        val film = filled(room)
        film.playedDownTo(20 * MB)
        repeat(200) { room.sample() }
        while (room.allocator.totalBytesAllocated < room.limitBytes) film.blocks += room.allocator.allocate()
        repeat(BufferRoom.PATIENCE - 1) { room.sample() }
        assertEquals(32 * MB, room.limitBytes.toLong())
        room.sample()
        assertEquals(40 * MB, room.limitBytes.toLong())
    }

    /** Two collections far apart do not confirm each other: each may have come at a bad moment. */
    @Test
    fun twoCollectionsFarApartDoNotLowerTheBuffer() {
        heap = HeapReading(usedBytes = 100 * MB, maxBytes = 384 * MB, collections = 10)
        val room = room()
        heap = HeapReading(usedBytes = 330 * MB, maxBytes = 384 * MB, collections = 11)
        repeat(BufferRoom.TOGETHER + 1) { room.sample() }
        heap = HeapReading(usedBytes = 330 * MB, maxBytes = 384 * MB, collections = 12)
        room.sample()
        assertEquals(120 * MB, room.limitBytes.toLong())
        heap = HeapReading(usedBytes = 330 * MB, maxBytes = 384 * MB, collections = 13)
        room.sample()
        assertEquals("two together do", 32 * MB, room.limitBytes.toLong())
    }

    /** A new room after a player that hangs waits as long as the one before had learned to. */
    @Test
    fun aNewRoomKeepsWhatTriesForNothingTaught() {
        heap = HeapReading(usedBytes = 320 * MB, maxBytes = 384 * MB, collections = 10)
        val before = room()
        filled(before)
        repeat(BufferRoom.PATIENCE) { before.sample() }
        heap = HeapReading(usedBytes = 352 * MB, maxBytes = 384 * MB, collections = 11)
        before.sample()
        heap = HeapReading(usedBytes = 320 * MB, maxBytes = 384 * MB, collections = 11)
        val next = before.next().also { it.open() }
        assertTrue(next !== before)
        filled(next)
        repeat(2 * BufferRoom.PATIENCE - 1) { next.sample() }
        assertEquals(32 * MB, next.limitBytes.toLong())
        next.sample()
        assertEquals(40 * MB, next.limitBytes.toLong())
    }

    /**
     * A player whose decoder hangs is released without giving its blocks back: they do not count against the next one,
     * which could load nothing. A few blocks late are no reason to leave the others.
     */
    @Test
    fun theNextPlayerLoadsWhileTheOneBeforeStillHoldsItsBlocks() {
        val room = room()
        val stuck = playerLoadControl(bufferSeconds = 0, isLive = false, room = room) {}.filledWith(targetBytes)
        assertFalse(stuck.shouldContinueLoading(parameters(3_000)))

        val next = room.next().also { it.open() }
        assertTrue("room to load, not only a buffer that is not full", next.limitBytes >= 10 * MB)
        assertTrue(playerLoadControl(bufferSeconds = 0, isLive = false, room = next) {}.filledWith(0).shouldContinueLoading(parameters(3_000)))

        val late = room()
        playerLoadControl(bufferSeconds = 0, isLive = false, room = late) {}.filledWith(200_000)
        assertSame(late, late.next())
    }

    /** The screen closes while another film opens: the blocks go at once, those its player still held as it gives them back. */
    @Test
    fun aScreenThatClosesKeepsNoBlock() {
        val room = room()
        val control = playerLoadControl(bufferSeconds = 0, isLive = false, room = room) {}
        control.onPrepared(playerId)
        val allocator = control.getAllocator(playerId)
        val blocks = List(100) { allocator.allocate() }
        blocks.take(40).forEach(allocator::release)
        room.close()
        assertEquals(0, room.allocator.unusedBytesAllocated)
        blocks.subList(40, 70).forEach(allocator::release)
        control.onStopped(playerId)
        assertEquals("the player stopped", 0, room.allocator.unusedBytesAllocated)
        blocks.drop(70).forEach(allocator::release)
        room.sample()
        assertEquals("the last ones, from its loading threads", 0, room.allocator.unusedBytesAllocated)
    }

    /**
     * A film opened again after a cut of its provider: the blocks of its buffer are used again. Media3's own allocator
     * dropped them all at each stop, a whole buffer to collect each time.
     */
    @Test
    fun theBuffersBlocksServeAgainAfterAStop() {
        val room = room()
        val control = playerLoadControl(bufferSeconds = 0, isLive = false, room = room) {}
        fun fill(control: LoadControl): Set<ByteArray> {
            control.onPrepared(playerId)
            control.onTracksSelected(parameters(0), TrackGroupArray.EMPTY, emptyArray())
            val allocator = control.getAllocator(playerId)
            val blocks = List(100) { allocator.allocate() }
            blocks.forEach(allocator::release)
            return blocks.mapTo(java.util.Collections.newSetFromMap(java.util.IdentityHashMap())) { it.data }
        }
        val first = fill(control)
        control.onStopped(playerId)
        assertTrue("opened again", fill(control).all { it in first })
        control.onReleased(playerId)
        assertTrue("in a new player too", fill(playerLoadControl(bufferSeconds = 10, isLive = false, room = room) {}).all { it in first })
        room.close()
        assertEquals("nothing is kept once the screen closes", 0, room.allocator.unusedBytesAllocated)
    }

    @Test
    fun aCollectionThatStoppedTheAppIsTold() {
        heap = HeapReading(300 * MB, 384 * MB, collections = 1, blocking = 5, blockingMs = 1_000)
        val room = room()
        assertNull(room.sample())
        heap = HeapReading(310 * MB, 384 * MB, collections = 2, blocking = 5, blockingMs = 1_000)
        assertNull("one beside the app stops nothing", room.sample())
        heap = HeapReading(280 * MB, 384 * MB, collections = 3, blocking = 6, blockingMs = 3_950)
        val told = requireNotNull(room.sample())
        assertEquals(listOf(2_950L, 310 * MB, 280 * MB), listOf(told.stoppedMs, told.beforeBytes, told.afterBytes))
        assertNull("once", room.sample())
    }

    private companion object {
        const val MB = 1024L * 1024
    }
}
