package com.markedoe.ondo.player

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import androidx.annotation.OptIn
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ApplicationProvider
import com.markedoe.ondo.HangGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/**
 * With the player's controls shown, every kind of subtitle is above the progress bar: drawn by Media3's own view, what
 * reaches the picture is looked at. The ones with a place of their own (ASS, WebVTT, PGS, DVB) stayed behind the bar.
 */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RaisedSubtitlesTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    private val playerView = PlayerView(ApplicationProvider.getApplicationContext())
    private val view = requireNotNull(playerView.subtitleView).apply {
        measure(View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(HEIGHT, View.MeasureSpec.EXACTLY))
        layout(0, 0, WIDTH, HEIGHT)
    }
    private val raised = RaisedSubtitles(playerView)

    private fun text(words: String = "Where were you?") = Cue.Builder().setText(words)

    private fun picture() = Cue.Builder().setPosition(0.25f).setPositionAnchor(Cue.ANCHOR_TYPE_START).setSize(0.5f)
        .setBitmap(Bitmap.createBitmap(200, 40, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) })

    private val kinds = mapOf(
        "plain text" to text().build(),
        "ASS, at its bottom" to text().setLine(0.95f, Cue.LINE_TYPE_FRACTION).setLineAnchor(Cue.ANCHOR_TYPE_END).setPosition(0.5f).setPositionAnchor(Cue.ANCHOR_TYPE_MIDDLE).build(),
        "two lines from their top" to text("Where were you?\nHere.").setLine(0.85f, Cue.LINE_TYPE_FRACTION).setLineAnchor(Cue.ANCHOR_TYPE_START).build(),
        "WebVTT, the last line" to text().setLine(-1f, Cue.LINE_TYPE_NUMBER).setLineAnchor(Cue.ANCHOR_TYPE_START).build(),
        "PGS, DVB" to picture().setLine(0.85f, Cue.LINE_TYPE_FRACTION).setLineAnchor(Cue.ANCHOR_TYPE_START).setBitmapHeight(0.1f).build(),
        "a picture without its height" to picture().setLine(0.85f, Cue.LINE_TYPE_FRACTION).setLineAnchor(Cue.ANCHOR_TYPE_START).build(),
    )

    /** The first and last rows drawn, as shares of the height. */
    private fun drawn(): ClosedFloatingPointRange<Float> {
        val picture = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        // A software canvas: laid out again for its new cues.
        view.measure(View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(HEIGHT, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, WIDTH, HEIGHT)
        view.draw(Canvas(picture))
        val rows = (0 until HEIGHT).filter { y -> (0 until WIDTH step 2).any { picture.getPixel(it, y) != 0 } }
        assertTrue("nothing drawn", rows.isNotEmpty())
        return rows.first().toFloat() / HEIGHT..rows.last().toFloat() / HEIGHT
    }

    /** What the player does: the view sets the cues, then this listener. */
    private fun cues(vararg cues: Cue) {
        view.setCues(cues.toList())
        raised.onCues(CueGroup(cues.toList(), 0))
    }

    @Test
    fun everyKindOfSubtitleIsAboveTheProgressBarWhileItShows() {
        for ((kind, cue) in kinds) {
            raised.raise(null)
            cues(cue)
            val before = drawn()
            assertTrue("$kind, clear: $before", before.endInclusive > BAR)
            raised.raise(BAR)
            assertTrue("$kind, shown then the bar: ${drawn()}", drawn().endInclusive < BAR && drawn().start > 0.4f)
            // The next line, while the bar shows.
            cues(cue)
            assertTrue("$kind, the bar then shown: ${drawn()}", drawn().endInclusive < BAR)
            raised.raise(null)
            assertEquals(kind, before, drawn())
        }
    }

    /** Two dialogue lines one above the other keep their distance; a sign at the top does not move. */
    @Test
    fun theLinesKeepTheirPlacesBetweenThem() {
        val low = text().setLine(0.95f, Cue.LINE_TYPE_FRACTION).setLineAnchor(Cue.ANCHOR_TYPE_END).build()
        val above = text().setLine(0.85f, Cue.LINE_TYPE_FRACTION).setLineAnchor(Cue.ANCHOR_TYPE_END).build()
        val sign = text().setLine(0.05f, Cue.LINE_TYPE_FRACTION).setLineAnchor(Cue.ANCHOR_TYPE_START).build()
        val moved = RaisedSubtitles.raised(listOf(low, above, sign), 0.7f, 16f / 9, 0.06f)
        assertEquals(0.7f, moved[0].line, 0.001f)
        assertEquals(0.6f, moved[1].line, 0.001f)
        assertEquals(sign, moved[2])
        // Nothing low enough to be behind the bar: nothing moves.
        assertEquals(listOf(sign), RaisedSubtitles.raised(listOf(sign), 0.7f, 16f / 9, 0.06f))
    }

    private companion object {
        const val WIDTH = 640
        const val HEIGHT = 360
        const val BAR = 0.75f
    }
}
