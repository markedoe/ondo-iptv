package com.markedoe.ondo.core.playback

import com.markedoe.ondo.core.HangGuard
import com.markedoe.ondo.core.playback.ReadAheadRules.NEVER
import com.markedoe.ondo.core.playback.ReadAheadRules.Shortage
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test

class ReadAheadRulesTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    private val mb = 1024L * 1024
    private val gb = 1024 * mb

    @Test fun `the memory follows what the device has available`() {
        assertEquals(384 * mb, ReadAheadRules.memoryBytes(1_900 * mb, 300 * mb))
        assertEquals(150 * mb, ReadAheadRules.memoryBytes(800 * mb, 200 * mb))
        assertEquals(0, ReadAheadRules.memoryBytes(300 * mb, 200 * mb))
        assertEquals(0, ReadAheadRules.memoryBytes(100 * mb, 200 * mb))
        assertTrue(ReadAheadRules.mayGrow(400 * mb, 200 * mb))
        assertFalse(ReadAheadRules.mayGrow(290 * mb, 200 * mb))
    }

    @Test fun `the disk is left alone when it is nearly full`() {
        assertEquals(gb, ReadAheadRules.diskBytes(23 * gb))
        assertEquals(3 * gb / 10, ReadAheadRules.diskBytes(3 * gb))
        assertEquals(0, ReadAheadRules.diskBytes(2 * gb - 1))
    }

    @Test fun `a step back is kept when it leaves half of the reserve ahead`() {
        // 15 Mbit/s, 50 s in the player: 65 s behind its reading.
        val rate = 15_000_000L / 8
        assertEquals(65 * rate, ReadAheadRules.behindBytes(384 * mb, 50 * rate, rate))
        assertEquals(256 * mb / 16, ReadAheadRules.behindBytes(256 * mb, 120 * mb, 65_000_000L / 8))
        assertEquals(32 * mb, ReadAheadRules.behindBytes(256 * mb, null, null))
    }

    @Test fun `a cut is asked again at once, a refusal rarely, a missing file never`() {
        assertEquals(listOf(500L, 1_000L, 2_000L, 4_000L, 8_000L, 15_000L, 15_000L), (0..6).map { ReadAheadRules.retryDelayMs(it, null, null) })
        assertEquals(20_000, ReadAheadRules.retryDelayMs(1, 503, 20.0))
        assertEquals(120_000, ReadAheadRules.retryDelayMs(1, 429, 9_000.0))
        assertEquals(8_000, ReadAheadRules.retryDelayMs(1, 503, null))
        assertEquals(listOf(3_000L, 3_000L, NEVER), (1..3).map { ReadAheadRules.retryDelayMs(it, 403, null) })
        assertEquals(NEVER, ReadAheadRules.retryDelayMs(1, 404, null))
    }

    @Test fun `the disk is for cuts longer than the memory covers`() {
        assertTrue(ReadAheadRules.memoryTooSmall(256 * mb, 200 * mb, 20 * mb))
        assertFalse(ReadAheadRules.memoryTooSmall(256 * mb, 200 * mb, 150 * mb))
        // The reserve was never full: more room would have changed nothing.
        assertFalse(ReadAheadRules.memoryTooSmall(256 * mb, 30 * mb, 0))
        assertTrue(ReadAheadRules.memoryTooSmall(0, 0, 0))
    }

    @Test fun `a provider slower than the film is told from one that cuts`() {
        assertEquals(Shortage.SLOW, ReadAheadRules.shortage(60 * mb, 60_000, 2 * mb))
        assertEquals(Shortage.CUTS, ReadAheadRules.shortage(60 * mb, 10_000, 2 * mb))
        assertEquals(Shortage.CUTS, ReadAheadRules.shortage(0, 0, 2 * mb))
    }
}
