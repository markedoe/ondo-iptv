package com.markedoe.ondo.core.playback

import com.markedoe.ondo.core.HangGuard
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Rule

/** The rules of Subtitle sync: its steps and limits, and one offset per stream. */
class SubtitleOffsetsTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @Test
    fun aStepIsATenthOfASecondAndGoesFasterWhileHeld() {
        assertEquals(100, SubtitleOffsets.moved(0, later = true))
        assertEquals(-100, SubtitleOffsets.moved(0, later = false))
        assertEquals(100, SubtitleOffsets.moved(0, later = true, repeat = 9))
        assertEquals(500, SubtitleOffsets.moved(0, later = true, repeat = 10))
        assertEquals(-1_000, SubtitleOffsets.moved(0, later = false, repeat = 30))
    }

    @Test
    fun itStopsAtAMinuteEachWay() {
        assertEquals(60_000, SubtitleOffsets.moved(59_800, later = true, repeat = 30))
        assertEquals(-60_000, SubtitleOffsets.moved(-60_000, later = false))
    }

    /** Another version is another file: its key is the one it has when it is started itself. */
    @Test
    fun aStreamHasItsOwnKey() {
        assertEquals("p|MOVIE|m1|", SubtitleOffsets.key("p|MOVIE|m1|"))
        assertEquals("p|MOVIE|m2|", SubtitleOffsets.key("p|MOVIE|m1|", sourceId = "m2"))
        assertEquals("p|SERIES|s1|e1", SubtitleOffsets.key("p|SERIES|s1|e1"))
        assertEquals("p|SERIES|s2|e9", SubtitleOffsets.key("p|SERIES|s1|e1", sourceId = "s2/e9"))
        assertNull(SubtitleOffsets.key(null))
        assertNull(SubtitleOffsets.key("channel"))
    }

    @Test
    fun oneOffsetIsKeptPerStreamAndNoneInSync() {
        var kept = SubtitleOffsets.remember(emptyList(), "a", 300, at = 1)
        kept = SubtitleOffsets.remember(kept, "b", -500, at = 2)
        kept = SubtitleOffsets.remember(kept, "a", 400, at = 3)
        assertEquals(listOf("a" to 400, "b" to -500), kept.map { it.key to it.ms })
        assertEquals(0, SubtitleOffsets.of(kept, "c"))
        assertEquals(0, SubtitleOffsets.of(kept, null))
        assertEquals(listOf("b"), SubtitleOffsets.remember(kept, "a", 0, at = 4).map { it.key })
        val many = (0..SubtitleOffsets.MAX_STREAMS).fold(emptyList<SubtitleOffset>()) { all, i -> SubtitleOffsets.remember(all, "k$i", 100, at = i.toLong()) }
        assertEquals(SubtitleOffsets.MAX_STREAMS, many.size)
        assertEquals(0, SubtitleOffsets.of(many, "k0"))
    }
}
