package com.markedoe.ondo.player

import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.player.FrameRateMatching.Plan
import com.markedoe.ondo.player.FrameRateMatching.ScreenMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** A film at 24 frames a second on a 60 Hz TV: the screen moves to 24 Hz, when the viewer allows it. */
class FrameRateMatchingTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    private val tv = listOf(60f, 59.94f, 50f, 30f, 25f, 24f, 23.976f)

    @Test
    fun aScreenFitsAFrameRateItRefreshesAWholeNumberOfTimesPerFrame() {
        assertTrue(FrameRateMatching.fits(60f, 30f))
        assertTrue(FrameRateMatching.fits(50f, 25f))
        assertTrue(FrameRateMatching.fits(24f, 23.976f))
        assertTrue(FrameRateMatching.fits(120f, 24f))
        assertTrue(FrameRateMatching.fits(59.94f, 29.97f))
        assertFalse("judder", FrameRateMatching.fits(60f, 24f))
        assertFalse(FrameRateMatching.fits(60f, 25f))
        assertFalse(FrameRateMatching.fits(50f, 24f))
        assertFalse("slower than the video", FrameRateMatching.fits(24f, 50f))
    }

    @Test
    fun aFilmThatDoesNotFitSwitchesTheScreenWhenTheViewerAllowsIt() {
        assertEquals(Plan.SWITCH, FrameRateMatching.plan(23.976f, long = true, refreshRate = 60f, refreshRates = tv, viewerAllows = true))
        assertEquals(Plan.SWITCH, FrameRateMatching.plan(25f, long = true, refreshRate = 60f, refreshRates = tv, viewerAllows = true))
        assertEquals("not allowed: seamless only", Plan.SEAMLESS, FrameRateMatching.plan(23.976f, long = true, refreshRate = 60f, refreshRates = tv, viewerAllows = false))
        assertEquals("already even", Plan.SEAMLESS, FrameRateMatching.plan(30f, long = true, refreshRate = 60f, refreshRates = tv, viewerAllows = true))
        assertEquals("no mode for it", Plan.SEAMLESS, FrameRateMatching.plan(24f, long = true, refreshRate = 60f, refreshRates = listOf(60f), viewerAllows = true))
    }

    private fun mode(id: Int, rate: Float, width: Int = 1920) = ScreenMode(id, width, width * 9 / 16, rate)

    /** A box's modes: those of a 4K TV first, then the ones it shows its menus at. */
    private val modes = listOf(
        mode(1, 60f, 3840), mode(2, 24f, 3840), mode(3, 23.976f, 3840),
        mode(4, 60f), mode(5, 59.94f), mode(6, 50f), mode(7, 24f), mode(8, 23.976f),
    )

    @Test
    fun theModeThatFitsTheFilmBestAtTheScreensOwnSize() {
        val cases = listOf<Triple<Double?, Int, Int>>(
            // rate of the film, the screen's own mode, the mode for it
            Triple(24_000 / 1001.0, 4, 8),
            Triple(24.0, 4, 7),
            Triple(25.0, 4, 6),
            Triple(50.0, 4, 6),
            Triple(30_000 / 1001.0, 5, 5),
            // Even on 60 Hz but for a picture in a thousand: no black screen for it.
            Triple(30_000 / 1001.0, 4, 4),
            Triple(60_000 / 1001.0, 4, 4),
            Triple(30.0, 4, 4),
            Triple(60.0, 4, 4),
            Triple(24.0, 6, 7),
            Triple(24_000 / 1001.0, 1, 3),
            // None fits at this size, and a rate not known.
            Triple(25.0, 1, 1),
            Triple(null, 4, 4),
        )
        for ((rate, own, expected) in cases) {
            val ordinary = modes.first { it.id == own }
            assertEquals("$rate on ${ordinary.refreshRate} Hz", expected, FrameRateMatching.modeFor(rate, ordinary, ordinary, modes).id)
        }
        val ordinary = modes[3]
        assertEquals("only 24 Hz for a 23.976 film", 7, FrameRateMatching.modeFor(24_000 / 1001.0, ordinary, ordinary, modes - modes[7]).id)
        assertEquals("a multiple", 9, FrameRateMatching.modeFor(24.0, ordinary, ordinary, listOf(ordinary, mode(9, 120f))).id)
        val slow = listOf(ordinary, mode(9, 25f), mode(10, 29.97f), mode(11, 30f))
        val film = ScreenMode(12, 1920, 1080, 50f)
        assertEquals("25 Hz makes the controls drag: 50", 12, FrameRateMatching.modeFor(25.0, ordinary, ordinary, slow + film).id)
        assertEquals("no 50 Hz: as it is", 4, FrameRateMatching.modeFor(25.0, ordinary, ordinary, slow).id)
        assertEquals("nor kept at 25 Hz", 12, FrameRateMatching.modeFor(25.0, ordinary, slow[1], slow + film).id)
        assertEquals("30 on 50 Hz: 60, not 30", 4, FrameRateMatching.modeFor(30.0, film, film, slow + film).id)
        assertEquals("the next film at the same rate", 8, FrameRateMatching.modeFor(24_000 / 1001.0, ordinary, modes[7], modes).id)
        assertEquals("then one at 25", 6, FrameRateMatching.modeFor(25.0, ordinary, modes[7], modes).id)
        assertEquals("then one not known", 4, FrameRateMatching.modeFor(null, ordinary, modes[7], modes).id)
    }

    /** The next film may open while the screen is still in the last one's mode. */
    @Test
    fun theScreensOwnModeIsKeptWhileAnotherOneIsAskedForOrGivenBack() {
        val (sixty, film) = modes[3] to modes[6]
        val first = Any()
        val second = Any()
        assertEquals(sixty, OrdinaryScreen.mode(sixty, 0))
        OrdinaryScreen.left(first, sixty)
        assertEquals("as long as it is asked for", sixty, OrdinaryScreen.mode(film, 9_000_000))
        OrdinaryScreen.givenBack(first, 9_000_000)
        assertEquals("on its way back", sixty, OrdinaryScreen.mode(film, 9_003_000))
        OrdinaryScreen.left(second, sixty)
        OrdinaryScreen.givenBack(first, 9_004_000)
        assertEquals("the second film still asks", sixty, OrdinaryScreen.mode(film, 9_900_000))
        OrdinaryScreen.givenBack(second, 9_900_000)
        assertEquals("changed since in the TV's settings", film, OrdinaryScreen.mode(film, 9_900_001 + OrdinaryScreen.GIVING_BACK_MS))
    }

    @Test
    fun theAppChoosesTheModeOnATvBeforeAndroid12Only() {
        for (sdk in 26..30) assertTrue("Android API $sdk", FrameRateMatching.choosesMode(television = true, sdk = sdk))
        assertFalse(FrameRateMatching.choosesMode(television = true, sdk = 31))
        assertFalse("a phone", FrameRateMatching.choosesMode(television = false, sdk = 30))
    }

    @Test
    fun aLiveChannelOrAnUnknownRateAsksNothing() {
        assertEquals(Plan.NONE, FrameRateMatching.plan(25f, long = false, refreshRate = 60f, refreshRates = tv, viewerAllows = true))
        assertEquals(Plan.NONE, FrameRateMatching.plan(-1f, long = true, refreshRate = 60f, refreshRates = tv, viewerAllows = true))
    }
}
