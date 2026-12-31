package com.markedoe.ondo.player

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.upstream.Allocation
import androidx.media3.exoplayer.upstream.DefaultAllocator
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.core.playback.PlaybackBuffer
import com.markedoe.ondo.core.playback.RebufferPolicy
import java.util.IdentityHashMap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A provider that cuts the connection every 30 s and takes 1 to 12 s to answer again, for a two-hour film: how often the
 * loading wheel comes back, by the size of the buffer. The player's own load control decides when to load and to play; the
 * line gives 100 or 75 Mb/s while it is connected.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class ProviderCutsTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    private val playerId = PlayerId("test")
    private val timeline = SinglePeriodTimeline(7_200_000_000, true, false, false, null, MediaItem.fromUri("https://example.com/film.mkv"))
    private val period = MediaSource.MediaPeriodId(timeline.getUidOfPeriod(0))

    /** What the film showed: the wheels after its start, how long they turned, the blocks the buffer was made of. */
    private class Seen(val wheels: Int, val waitedSeconds: Int, val blocks: Int)

    private fun play(megabits: Int, control: LoadControl, line: Int = 100, look: (Double) -> Unit = {}): Seen {
        control.onPrepared(playerId)
        val allocator = control.getAllocator(playerId)
        val block = allocator.individualAllocationLength
        val filmPerTick = megabits * 125_000.0 * TICK
        val linePerTick = line * 125_000.0 * TICK
        val held = ArrayDeque<Allocation>()
        val blocks = IdentityHashMap<ByteArray, Unit>()
        var ahead = 0.0
        var played = 0.0
        var clock = 0.0
        var connectedFor = 0.0
        var cut = 0.0
        var cuts = 0
        var playing = false
        var started = false
        var stoppedAt = C.TIME_UNSET
        var wheels = 0
        var waited = 0.0
        control.onTracksSelected(parameters(0.0, false, C.TIME_UNSET), TrackGroupArray.EMPTY, emptyArray())
        while (played < FILM_SECONDS) {
            clock += TICK
            val seconds = ahead / (megabits * 125_000.0)
            val now = parameters(seconds, started && !playing, stoppedAt)
            if (cut > 0) {
                cut -= TICK
            } else {
                connectedFor += TICK
                if (control.shouldContinueLoading(now)) ahead += linePerTick
                if (connectedFor >= CONNECTED_SECONDS) {
                    connectedFor = 0.0
                    cut = CUTS[cuts++ % CUTS.size]
                }
            }
            if (playing) {
                if (ahead < filmPerTick) {
                    playing = false
                    wheels += 1
                    stoppedAt = (clock * 1_000).toLong()
                } else {
                    ahead -= filmPerTick
                    played += TICK
                }
            } else {
                if (started) waited += TICK
                if (control.shouldStartPlayback(now)) {
                    playing = true
                    started = true
                }
            }
            while (held.size * block < ahead) held += allocator.allocate().also { blocks[it.data] = Unit }
            while (held.isNotEmpty() && (held.size - 1) * block >= ahead) allocator.release(held.removeFirst())
            look(clock)
        }
        return Seen(wheels, waited.toInt(), blocks.size)
    }

    private fun parameters(aheadSeconds: Double, rebuffering: Boolean, since: Long) =
        LoadControl.Parameters(playerId, timeline, period, 0, (aheadSeconds * 1_000_000).toLong(), 1f, true, rebuffering, C.TIME_UNSET, since)

    /** A buffer of one size for the whole film, as it was chosen once when the player was built. */
    private fun fixed(bytes: Int): LoadControl = AdaptiveLoadControl(
        DefaultLoadControl.Builder().setAllocator(DefaultAllocator(false, C.DEFAULT_BUFFER_SEGMENT_SIZE)).setTargetBufferBytes(bytes).build(),
        RebufferPolicy(PlaybackBuffer.RAISED_VOD_MS * 1_000L),
    )

    /** The app's own: a memory of 384 MB, 352 in use at the opening, 133 without the buffer from the collection 10 s later. */
    private fun followed(megabits: Int, line: Int): Pair<Seen, BufferRoom> {
        var clock = 0.0
        lateinit var room: BufferRoom
        room = BufferRoom {
            val held = if (clock == 0.0) 0 else room.allocator.totalBytesAllocated.toLong()
            if (clock < 10) HeapReading(352 * MB, 384 * MB, 10) else HeapReading(133 * MB + held, 384 * MB, 11)
        }
        // The room reads its own allocator: made first, opened next.
        room.open()
        var looked = 0.0
        val seen = play(megabits, playerLoadControl(bufferSeconds = 0, isLive = false, room = room) {}, line) {
            clock = it
            if (it - looked >= 0.5) {
                looked = it
                room.sample()
            }
        }
        return seen to room
    }

    @Test
    fun theBufferCoversTheProvidersCuts() {
        val table = StringBuilder("line, buffer: for a film of $FILMS Mb/s, the wheels in two hours (seconds waited)\n")
        fun row(line: Int, name: String, play: (Int) -> Seen) = FILMS.map(play).also { seen ->
            table.append("$line Mb/s, $name: ${seen.joinToString { "${it.wheels} (${it.waitedSeconds} s)" }}\n")
        }
        val rows = LINES.associateWith { line ->
            listOf(16, 72, 120).map { size -> row(line, "$size MB") { play(it, fixed((size * MB).toInt()), line) } } + listOf(
                row(line, "32 then 120 MB") { rate ->
                    val (seen, room) = followed(rate, line)
                    assertEquals("its whole size once the memory is freed", 120 * MB, room.limitBytes.toLong())
                    // The blocks are used again: no more were ever made than the largest buffer holds, and the last loading.
                    assertTrue("${seen.blocks} blocks", seen.blocks <= 120 * MB / C.DEFAULT_BUFFER_SEGMENT_SIZE + 32)
                    seen
                },
            )
        }
        println(table)

        val (small, middle, large, followed) = rows.getValue(100).map { row -> row.map { it.wheels } }
        assertTrue("16 MB, the fault: a wheel every few minutes\n$table", small[0] > 20 && small[3] > 100)
        assertEquals("72 MB: enough up to 40 Mb/s\n$table", listOf(0, 0, 0), middle.take(3))
        assertTrue("not at 65\n$table", middle[3] in 20..100)
        assertEquals("120 MB: none\n$table", listOf(0, 0, 0, 0), large)
        assertEquals("$table", listOf(0, 0, 0, 0), followed)

        // Connected 30 s of 36.5, a line of 75 Mb/s brings 62 on average: no buffer makes up for a film of 65.
        val (slowSmall, slowMiddle, slowLarge, slowFollowed) = rows.getValue(75).map { row -> row.map { it.wheels } }
        assertEquals("up to 40 Mb/s, still none\n$table", listOf(0, 0, 0), slowLarge.take(3))
        assertEquals("$table", listOf(0, 0, 0), slowFollowed.take(3))
        assertTrue("wheels whatever the buffer, fewer with a larger one\n$table", slowLarge[3] in 1 until slowMiddle[3] && slowMiddle[3] < slowSmall[3])
        assertTrue("$table", slowFollowed[3] in 1 until slowMiddle[3])
    }

    private companion object {
        const val MB = 1024L * 1024

        /** Mb/s while connected, and of the films. */
        val LINES = listOf(100, 75)
        val FILMS = listOf(15, 25, 40, 65)
        const val TICK = 0.1
        const val FILM_SECONDS = 7_200
        const val CONNECTED_SECONDS = 30.0

        /** The seconds before the provider answers again, one after the other: 6.5 on average. */
        val CUTS = listOf(1.0, 12.0, 2.0, 11.0, 3.0, 10.0, 4.0, 9.0, 5.0, 8.0, 6.0, 7.0)
    }
}
