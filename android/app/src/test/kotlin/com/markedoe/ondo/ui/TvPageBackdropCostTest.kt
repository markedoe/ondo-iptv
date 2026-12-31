package com.markedoe.ondo.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.test.core.app.ApplicationProvider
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
import com.markedoe.ondo.core.model.Movie
import com.markedoe.ondo.ui.model.ShowcaseItem
import com.markedoe.ondo.ui.theme.OndoTheme
import com.markedoe.ondo.ui.tv.TvPageBackdrop
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The picture behind a whole TV page is under every frame of the rows' scroll: it draws nothing that is not seen (the
 * poster under a backdrop that has come), and fades only from one picture to another, never to the same one because more
 * is known of its title.
 */
@OptIn(ExperimentalCoilApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
class TvPageBackdropCostTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val compose = createComposeRule()

    private val missing = "https://example.com/missing.jpg"

    /** Until completed, no backdrop comes, nor fails; null: at once. */
    private var onItsWay: CompletableDeferred<Unit>? = null
    private val failures = mutableListOf<Pair<String, String>>()

    @OptIn(DelicateCoilApi::class)
    @Before
    fun setUp() {
        compose.mainClock.autoAdvance = false
        SingletonImageLoader.setUnsafe(
            ImageLoader.Builder(ApplicationProvider.getApplicationContext<android.content.Context>())
                .components { add(Answers()) }
                .coroutineContext(Dispatchers.Unconfined)
                .mainCoroutineContext(Dispatchers.Unconfined)
                .build(),
        )
    }

    @OptIn(DelicateCoilApi::class)
    @After
    fun tearDown() {
        SingletonImageLoader.reset()
    }

    /** Every address gives a picture, but [missing]. */
    private inner class Answers : Interceptor {
        override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
            val request = chain.request
            if (request.data == missing || "/backdrop/" in request.data.toString()) onItsWay?.await()
            if (request.data == missing) return ErrorResult(null, request, IllegalArgumentException("Missing"))
            return SuccessResult(Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).asImage(), request, DataSource.NETWORK)
        }
    }

    private fun movie(id: String, rating: Double? = null) = ShowcaseItem.MovieItem(
        Movie(id = id, name = "Example Film $id", categoryId = "m-drama", streamUrl = "https://example.com/movie/$id.mp4", posterUrl = "https://example.com/poster/$id.jpg", rating = rating),
    )

    private var item by mutableStateOf(movie("1"))
    private var backdrop by mutableStateOf<String?>("https://example.com/backdrop/1.jpg")

    private var view: View? = null

    /** A frame drawn: a picture that has come fades in from its first one. */
    private fun draw() = compose.runOnIdle {
        val screen = checkNotNull(view).rootView
        screen.draw(Canvas(Bitmap.createBitmap(screen.width, screen.height, Bitmap.Config.ARGB_8888)))
    }

    private fun show() {
        compose.setContent {
            view = LocalView.current
            OndoTheme { TvPageBackdrop(item, backdrop, Modifier.fillMaxSize()) { title, url -> failures += title.key to url } }
        }
        advance(1_000)
    }

    private fun advance(ms: Long) = repeat((ms / 20).toInt()) {
        compose.mainClock.advanceTimeBy(20)
        compose.waitForIdle()
    }

    private fun count(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().size

    @Test
    fun nothingIsDrawnUnderABackdropThatHasCome() {
        val coming = CompletableDeferred<Unit>().also { onItsWay = it }
        show()
        assertEquals("the poster until the backdrop comes", 1, count("backdropPoster"))
        coming.complete(Unit)
        advance(20)
        draw()
        advance(1_000)
        assertEquals("the backdrop alone", 0, count("backdropPoster"))
        assertEquals(1, count("tvArtworkBackdrop"))
    }

    @Test
    fun thePosterStaysWhileTheBackdropDoesNotLoad() {
        backdrop = missing
        show()
        assertEquals("the poster in the backdrop's place", 1, count("backdropPoster"))
    }

    /** Its own picture fails as the title fades out, and the remote is back on it before it is gone: another is looked for. */
    @Test
    fun aBackdropThatFailsAsItsTitleFadesOutIsSaidOnceTheTitleIsBack() {
        val coming = CompletableDeferred<Unit>().also { onItsWay = it }
        backdrop = missing
        show()
        item = movie("2")
        backdrop = "https://example.com/backdrop/2.jpg"
        advance(60)
        coming.complete(Unit)
        advance(40)
        assertEquals("the first title is still fading out", 2, count("tvArtwork"))
        assertEquals("nothing for a title no longer shown", emptyList<Pair<String, String>>(), failures)
        item = movie("1")
        backdrop = missing
        advance(100)
        assertEquals(listOf("m-1" to missing), failures)
    }

    @Test
    fun theSamePictureDoesNotFadeIntoItselfAsMoreIsKnownOfItsTitle() {
        show()
        // The title's details come: its rating is known, its pictures are the same.
        item = movie("1", rating = 7.4)
        advance(100)
        assertEquals("one picture drawn", 1, count("tvArtwork"))
        // Another title: one picture fades into the other, then one is left.
        item = movie("2")
        backdrop = "https://example.com/backdrop/2.jpg"
        advance(100)
        assertEquals("a fade between two titles", 2, count("tvArtwork"))
        advance(1_000)
        assertEquals(1, count("tvArtwork"))
    }
}
