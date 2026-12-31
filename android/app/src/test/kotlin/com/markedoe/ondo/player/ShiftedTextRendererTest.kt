package com.markedoe.ondo.player

import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.RendererConfiguration
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.extractor.text.CueEncoder
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.markedoe.ondo.HangGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * Media3's own text renderer, moved by Subtitle sync, given a stream as the player gives it: which line shows at which
 * time of the film, with subtitles earlier and later, after a seek, paused, and beyond what is loaded.
 */
@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class ShiftedTextRendererTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    /** A line every 10 s for 2 s: "10" from 10 s to 12 s, "20" from 20 s to 22 s… [loadedTo] is how far it is loaded. */
    private class Lines(var loadedTo: Int = 600) : SampleStream {
        private val times = (10..600 step 10).toList()
        private var next = 0
        private var formatGiven = false

        /** As the player's sample queue: from the line at or before [second]. */
        fun seekTo(second: Int) {
            next = times.indexOfLast { it <= second }.coerceAtLeast(0)
        }

        override fun isReady() = true
        override fun maybeThrowError() = Unit
        override fun skipData(positionUs: Long) = 0

        override fun readData(formatHolder: FormatHolder, buffer: DecoderInputBuffer, readFlags: Int): Int {
            if (!formatGiven) {
                formatGiven = true
                formatHolder.format = FORMAT
                return C.RESULT_FORMAT_READ
            }
            val time = times.getOrNull(next)
            if (time == null) {
                buffer.setFlags(C.BUFFER_FLAG_END_OF_STREAM)
                return C.RESULT_BUFFER_READ
            }
            if (time > loadedTo) return C.RESULT_NOTHING_READ
            buffer.setFlags(C.BUFFER_FLAG_KEY_FRAME)
            buffer.timeUs = time * 1_000_000L
            if (readFlags and SampleStream.FLAG_OMIT_SAMPLE_DATA == 0) {
                val bytes = CueEncoder().encode(listOf(Cue.Builder().setText("$time").build()), 2_000_000)
                buffer.ensureSpaceForWrite(bytes.size)
                buffer.data!!.put(bytes)
            }
            if (readFlags and SampleStream.FLAG_PEEK == 0) next++
            return C.RESULT_BUFFER_READ
        }
    }

    private val shown = mutableListOf<List<String>>()
    private val shift = SubtitleShift()
    private val renderer = ShiftedTextRenderer.create(
        object : TextOutput {
            override fun onCues(cueGroup: CueGroup) {
                shown += cueGroup.cues.map { it.text.toString() }
            }
        },
        Looper.getMainLooper(),
        shift,
    )

    private fun open(lines: SampleStream, atSecond: Double = 0.0) {
        renderer.init(0, PlayerId.UNSET, Clock.DEFAULT)
        val at = us(atSecond)
        renderer.enable(RendererConfiguration.DEFAULT, arrayOf(FORMAT), lines, at, false, true, at, OFFSET_US, MediaSource.MediaPeriodId(Any()))
    }

    /** The player's times are the film's, moved by its own offset. */
    private fun us(second: Double) = OFFSET_US + (second * 1_000_000).toLong()

    /** One turn of the player at [second] of the film: the text on screen. */
    private fun at(second: Double): String {
        renderer.render(us(second), 0)
        shadowOf(Looper.getMainLooper()).idle()
        return shown.lastOrNull().orEmpty().joinToString("+")
    }

    private fun seek(lines: Lines, second: Double) {
        lines.seekTo(second.toInt())
        renderer.resetPosition(us(second), true)
    }

    @Test
    fun inSyncALineShowsAtItsTime() {
        open(Lines())
        assertEquals("", at(9.9))
        assertEquals("10", at(10.0))
        assertEquals("10", at(11.9))
        assertEquals("", at(12.0))
    }

    @Test
    fun laterAndEarlierMoveEveryLine() {
        open(Lines())
        shift.set(1_500, null)
        assertEquals("", at(11.4))
        assertEquals("10", at(11.5))
        assertEquals("10", at(13.4))
        assertEquals("", at(13.6))
        shift.set(-3_000, null)
        assertEquals("", at(16.9))
        assertEquals("20", at(17.0))
        assertEquals("", at(19.0))
    }

    /** Paused, the time does not move: the line follows the offset both ways, the ones already gone included. */
    @Test
    fun pausedTheLinesFollowTheOffset() {
        open(Lines())
        for (second in 0..34) at(second.toDouble())
        assertEquals("", at(35.0))
        shift.set(4_000, null)
        assertEquals("30", at(35.0))
        shift.set(14_000, null)
        assertEquals("20", at(35.0))
        shift.set(-6_000, null)
        assertEquals("40", at(35.0))
        shift.set(4_000, null)
        assertEquals("30", at(35.0))
        shift.set(-60_000, null)
        assertEquals("", at(35.0))
        shift.set(-55_500, null)
        assertEquals("90", at(35.0))
    }

    /** A step with a line on screen does not take it off for a moment: the ear and the eye tune together. */
    @Test
    fun theLineOnScreenDoesNotBlinkAtAStep() {
        open(Lines())
        at(10.0)
        assertEquals("10", at(11.0))
        shown.clear()
        for (step in 1..5) {
            shift.set(step * 100, null)
            assertEquals("10", at(11.0))
        }
        assertTrue("$shown", shown.all { it == listOf("10") })
    }

    /** Back over what was read, later subtitles: the line that began before the place sought is there, once. */
    @Test
    fun aSeekBackKeepsTheLinesBeforeIt() {
        val lines = Lines()
        open(lines)
        for (second in 0..60) at(second.toDouble())
        shift.set(5_000, null)
        at(60.0)
        seek(lines, 35.0)
        assertEquals("30", at(35.0))
        assertEquals("30", at(36.9))
        assertEquals("", at(38.0))
        assertEquals("40", at(45.5))
    }

    /** Far ahead, nothing before was read: what comes after is right, and no line of the part left stays. */
    @Test
    fun aSeekAheadShowsNothingOfThePartLeft() {
        val lines = Lines()
        open(lines)
        for (second in 0..11) at(second.toDouble())
        shift.set(5_000, null)
        seek(lines, 300.0)
        assertEquals("", at(300.0))
        assertEquals("300", at(305.0))
        assertEquals("310", at(315.0))
    }

    /** Earlier than what is loaded: nothing to show yet, and the lines come as soon as the film is loaded that far. */
    @Test
    fun earlierThanWhatIsLoadedTheLinesComeWithTheLoading() {
        val lines = Lines(loadedTo = 30)
        open(lines)
        shift.set(-30_000, null)
        assertEquals("30", at(0.0))
        assertEquals("", at(10.0))
        lines.loadedTo = 50
        assertEquals("40", at(11.0))
        assertEquals("50", at(20.0))
    }

    /** The film does not wait for subtitles moved past its end, and the player finds the stream it gave. */
    @Test
    fun theFilmsEndIsNotDelayed() {
        val lines = Lines()
        open(lines)
        shift.set(60_000, null)
        at(600.0)
        assertTrue(renderer.isEnded)
        assertSame(lines, renderer.stream)
        renderer.disable()
        assertEquals(null, renderer.stream)
    }

    private companion object {
        const val OFFSET_US = 1_000_000_000_000L
        /** Made when first used: a runner loads this class before Robolectric's Android is there. */
        val FORMAT: Format by lazy {
            Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_MEDIA3_CUES).setCueReplacementBehavior(Format.CUE_REPLACEMENT_BEHAVIOR_MERGE).build()
        }
    }
}
