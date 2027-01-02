package com.markedoe.ondo.core.playback

import com.markedoe.ondo.core.HangGuard
import com.markedoe.ondo.core.playback.ReadAheadRules.NEVER
import com.markedoe.ondo.core.playback.ReadAheadRules.Pressure
import com.markedoe.ondo.core.playback.ReadAheadRules.Shortage
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test

class ReadAheadRulesTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    private val mb = 1024L * 1024

    @Test fun `the memory follows what the device has available`() {
        assertEquals(0, ReadAheadRules.cardBytes(2_047 * mb), "a card with little left")
        assertEquals(512 * mb, ReadAheadRules.cardBytes(2_048 * mb))
        assertEquals(1_500 * mb, ReadAheadRules.cardBytes(6_000 * mb))
        assertEquals(2_048 * mb, ReadAheadRules.cardBytes(500_000 * mb), "never more")
        assertEquals(384 * mb, ReadAheadRules.memoryBytes(1_900 * mb, 300 * mb))
        assertEquals(150 * mb, ReadAheadRules.memoryBytes(800 * mb, 200 * mb))
        assertEquals(0, ReadAheadRules.memoryBytes(300 * mb, 200 * mb))
        assertEquals(0, ReadAheadRules.memoryBytes(100 * mb, 200 * mb))
        assertEquals(Pressure.NONE, ReadAheadRules.pressure(400 * mb, 200 * mb, isLow = false))
        assertEquals(Pressure.SHORT, ReadAheadRules.pressure(290 * mb, 200 * mb, isLow = false))
        assertEquals(Pressure.SEVERE, ReadAheadRules.pressure(190 * mb, 200 * mb, isLow = false))
        assertEquals(Pressure.SEVERE, ReadAheadRules.pressure(400 * mb, 200 * mb, isLow = true))
    }

    @Test fun `a few steps back are kept, and half of the reserve stays ahead`() {
        // 10 Mbit/s, 50 s in the player: a minute of film behind the picture.
        val light = 10_000_000L / 8
        assertEquals(110 * light, ReadAheadRules.behindBytes(384 * mb, 50 * light, light))
        // Two steps back (20 s) and the second before, where the film is twice as heavy as on the whole.
        assertTrue(ReadAheadRules.behindBytes(376 * mb, 50 * light, light) >= 50 * light + 21 * 2 * light)
        // 20 Mbit/s: less than a minute fits in half of the reserve, one step back does.
        val heavy = 20_000_000L / 8
        assertEquals(192 * mb, ReadAheadRules.behindBytes(384 * mb, 50 * heavy, heavy))
        assertEquals(256 * mb / 16, ReadAheadRules.behindBytes(256 * mb, 120 * mb, 65_000_000L / 8))
        assertEquals(32 * mb, ReadAheadRules.behindBytes(256 * mb, null, null))
    }

    @Test fun `a cut is asked again at once, a refusal rarely, a missing file never`() {
        assertEquals(listOf(500L, 1_000L, 2_000L, 4_000L, 8_000L, 15_000L, 15_000L), (0..6).map { ReadAheadRules.retryDelayMs(it, null, null) })
        assertEquals(20_000, ReadAheadRules.retryDelayMs(1, 503, 20.0))
        assertEquals(120_000, ReadAheadRules.retryDelayMs(1, 429, 9_000.0))
        assertEquals(8_000, ReadAheadRules.retryDelayMs(1, 503, null))
        assertEquals(listOf(3_000L, 3_000L, 20_000L, 20_000L), (1..4).map { ReadAheadRules.retryDelayMs(it, 403, null, random = 0.0) })
        assertEquals(30_000, ReadAheadRules.retryDelayMs(9, 401, null, random = 1.0))
        assertEquals(NEVER, ReadAheadRules.retryDelayMs(1, 404, null))
    }

    @Test fun `a connection is worth a few seconds of the film`() {
        assertEquals(5 * 1_250_000L, ReadAheadRules.worthBytes(1_250_000))
        assertEquals(8 * mb, ReadAheadRules.worthBytes(8_000_000))
        assertEquals(256 * 1_024L, ReadAheadRules.worthBytes(1_000))
        assertEquals(mb, ReadAheadRules.worthBytes(null))
    }

    @Test fun `a provider slower than the film is told from one that cuts`() {
        assertEquals(Shortage.SLOW, ReadAheadRules.shortage(60 * mb, 60_000, 2 * mb))
        assertEquals(Shortage.CUTS, ReadAheadRules.shortage(60 * mb, 10_000, 2 * mb))
        assertEquals(Shortage.CUTS, ReadAheadRules.shortage(0, 0, 2 * mb))
    }
}
