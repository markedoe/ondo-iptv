package com.markedoe.ondo.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.annotation.ExperimentalCoilApi
import coil3.asImage
import coil3.decode.DataSource
import coil3.intercept.Interceptor
import coil3.request.ErrorResult
import coil3.request.ImageResult
import coil3.request.SuccessResult
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.ui.components.Artwork
import com.markedoe.ondo.ui.components.onCoverDrawn
import com.markedoe.ondo.ui.theme.OndoTheme
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A poster that has come draws nothing under it: the pages of posters draw dozens of them at every frame of a scroll. */
@OptIn(ExperimentalCoilApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
class PosterDrawCostTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private var covers = 0

    /** A photo, a picture with transparency, and an address that leads nowhere. */
    private class Answers : Interceptor {
        override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
            val request = chain.request
            val address = request.data.toString()
            if ("missing" in address) return ErrorResult(null, request, IllegalArgumentException("Missing"))
            val picture = Bitmap.createBitmap(4, 6, Bitmap.Config.ARGB_8888)
            picture.eraseColor(if ("photo" in address) Color.RED else Color.TRANSPARENT)
            picture.setHasAlpha("photo" !in address)
            return SuccessResult(picture.asImage(), request, DataSource.NETWORK)
        }
    }

    @OptIn(DelicateCoilApi::class)
    @Before
    fun setUp() {
        SingletonImageLoader.setUnsafe(
            ImageLoader.Builder(compose.activity)
                .components { add(Answers()) }
                .coroutineContext(Dispatchers.Unconfined)
                .mainCoroutineContext(Dispatchers.Unconfined)
                .build(),
        )
        onCoverDrawn = { covers++ }
    }

    @OptIn(DelicateCoilApi::class)
    @After
    fun tearDown() {
        onCoverDrawn = null
        SingletonImageLoader.reset()
    }

    /** The covers one frame of [url]'s card draws, once its picture has come (or failed) and faded in. */
    private fun coversDrawn(url: String): Int {
        compose.setContent { OndoTheme { Artwork(url, "Example Film", Modifier.size(100.dp, 150.dp)) } }
        aSecond()
        // The picture fades in from its first drawing.
        coversOfAFrame()
        aSecond()
        return coversOfAFrame()
    }

    private fun aSecond() = repeat(50) {
        compose.mainClock.advanceTimeBy(20)
        compose.waitForIdle()
    }

    private fun coversOfAFrame(): Int = compose.runOnIdle {
        val screen = compose.activity.window.decorView
        covers = 0
        screen.draw(Canvas(Bitmap.createBitmap(screen.width, screen.height, Bitmap.Config.ARGB_8888)))
        covers
    }

    @Test
    fun nothingIsDrawnUnderAPosterThatHasCome() {
        assertEquals("covers drawn under the poster", 0, coversDrawn("https://example.com/photo.jpg"))
    }

    /** A row prepares its next card off screen: its picture comes long before it is drawn, and fades in only then, over the cover. */
    @Test
    fun aPosterPreparedOffScreenFadesInOverItsCover() {
        var shown by mutableStateOf(false)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            OndoTheme {
                Layout(content = { Artwork("https://example.com/photo.jpg", "Example Film", Modifier.size(100.dp, 150.dp)) }) { cards, constraints ->
                    val measured = cards.map { it.measure(constraints.copy(minWidth = 0, minHeight = 0)) }
                    layout(constraints.maxWidth, constraints.maxHeight) { if (shown) measured.forEach { it.place(0, 0) } }
                }
            }
        }
        aSecond()
        assertEquals("nothing drawn off screen", 0, coversOfAFrame())
        compose.runOnUiThread { shown = true }
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        assertTrue("the cover under the picture fading in", coversOfAFrame() > 0)
        aSecond()
        assertEquals("the picture alone once it has faded in", 0, coversOfAFrame())
    }

    @Test
    fun theCoverStaysUnderAPictureItShowsThrough() {
        assertTrue("the cover under a picture with transparency", coversDrawn("https://example.com/drawing.png") > 0)
    }

    @Test
    fun theCoverStaysWhenThePosterDoesNotLoad() {
        assertTrue("the cover in the poster's place", coversDrawn("https://example.com/missing.jpg") > 0)
    }
}
