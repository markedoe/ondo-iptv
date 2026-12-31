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
        assertEquals(72 * MB, room.limitBytes.toLong())
        val control = playerLoadControl(bufferSeconds = 0, isLive = false, room = room) {}.filledWith((60 * MB).toInt())
        assertTrue(control.shouldContinueLoading(parameters(8_000)))

        heap = HeapReading(usedBytes = 370 * MB, maxBytes = 384 * MB, collections = 10)
        room.sample()
        assertEquals("not collected yet: nothing is known", 72 * MB, room.limitBytes.toLong())

        // 340 MB in use, 60 of them the buffer's own: 104 MB left without it.
        heap = HeapReading(usedBytes = 340 * MB, maxBytes = 384 * MB, collections = 11)
        room.sample()
        assertEquals("one collection may have left much behind", 72 * MB, room.limitBytes.toLong())
        heap = HeapReading(usedBytes = 341 * MB, maxBytes = 384 * MB, collections = 12)
        room.sample()
        assertEquals("two agree", 40 * MB, room.limitBytes.toLong())
        assertFalse("no more is loaded", control.shouldContinueLoading(parameters(8_000)))
        assertTrue("what there is plays", control.shouldStartPlayback(parameters(500)))

        heap = HeapReading(usedBytes = 240 * MB, maxBytes = 384 * MB, collections = 13)
        room.sample()
        assertEquals("the rest of the app shrank", 72 * MB, room.limitBytes.toLong())
        assertTrue(control.shouldContinueLoading(parameters(8_000)))

        for (collection in 14L..17L) {
            heap = HeapReading(usedBytes = if (collection % 2 == 0L) 383 * MB else 240 * MB, maxBytes = 384 * MB, collections = collection)
            room.sample()
            assertEquals("they do not agree", 72 * MB, room.limitBytes.toLong())
        }
        for (collection in 18L..19L) {
            heap = HeapReading(usedBytes = 383 * MB + 60 * MB, maxBytes = 384 * MB, collections = collection)
            room.sample()
        }
        assertEquals("4 s of a 65 Mb/s film whatever is left", 32 * MB, room.limitBytes.toLong())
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
     * dropped them all at each stop, 72 MB to collect each time.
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
