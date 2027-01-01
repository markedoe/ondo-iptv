package com.markedoe.ondo.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import coil3.size.Size
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.ui.components.TitleLogoCheck
import com.markedoe.ondo.ui.components.TitleLogoInk
import com.markedoe.ondo.ui.components.TitleLogos
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/** Which title logos are drawn as they are, in white, or left for the title's name, from their pixels. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TitleLogoInkTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    /** A logo of upright strokes, their colours taken in turn, each with an outline of [outline] when given, over [ground]. */
    private fun logo(vararg colors: Int, outline: Int? = null, ground: Int = Color.TRANSPARENT): Bitmap =
        Bitmap.createBitmap(480, 120, Bitmap.Config.ARGB_8888).also { bitmap ->
            val canvas = Canvas(bitmap)
            canvas.drawColor(ground)
            for (stroke in 0 until 10) {
                val left = 20f + stroke * 45f
                outline?.let { canvas.drawRect(left - 7f, 13f, left + 29f, 107f, Paint().apply { color = it }) }
                canvas.drawRect(left, 20f, left + 22f, 100f, Paint().apply { color = colors[stroke % colors.size] })
            }
        }

    private fun assertInk(ink: TitleLogoInk, vararg logos: Pair<String, Bitmap>) {
        for ((what, bitmap) in logos) assertEquals(what, ink, TitleLogos.inkFor(bitmap))
    }

    @Test
    fun aDarkLogoWithoutColoursIsDrawnInWhite() = assertInk(
        TitleLogoInk.WHITE,
        "black" to logo(Color.BLACK),
        "dark grey" to logo(Color.rgb(60, 60, 60)),
        "tinted black" to logo(Color.rgb(20, 14, 30)),
        "black and dark grey" to logo(Color.BLACK, Color.rgb(70, 70, 70)),
    )

    @Test
    fun aDarkLogoWithColoursGivesWayToTheName() = assertInk(
        TitleLogoInk.NAME,
        "navy" to logo(Color.rgb(10, 20, 90)),
        "dark red" to logo(Color.rgb(90, 0, 10)),
        "black and blue" to logo(Color.BLACK, Color.rgb(0, 0, 200)),
        "nearly transparent" to logo(Color.argb(40, 255, 255, 255)),
        "nothing drawn" to logo(Color.TRANSPARENT),
    )

    @Test
    fun aLogoThatReadsIsLeftAsItIs() = assertInk(
        TitleLogoInk.AS_IS,
        "white" to logo(Color.WHITE),
        "red" to logo(Color.rgb(220, 20, 30)),
        "gold" to logo(Color.rgb(230, 190, 60)),
        "mid grey" to logo(Color.rgb(150, 150, 150)),
        "black with a white outline" to logo(Color.BLACK, outline = Color.WHITE),
        "black and white" to logo(Color.BLACK, Color.WHITE),
        "black on its own white ground" to logo(Color.BLACK, ground = Color.WHITE),
    )

    @Test
    fun aPictureIsMeasuredOnceAndLeftAsItIs() = runBlocking<Unit> {
        val url = "https://example.com/title-logo/once.png"
        val check = TitleLogoCheck(url)
        val black = logo(Color.BLACK)
        assertSame(black, check.transform(black, Size.ORIGINAL))
        check.transform(logo(Color.WHITE), Size.ORIGINAL)
        assertEquals(TitleLogoInk.WHITE, TitleLogos.ink(url))
    }
}
