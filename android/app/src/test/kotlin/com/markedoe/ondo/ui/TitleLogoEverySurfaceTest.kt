package com.markedoe.ondo.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.requestFocus
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.Uri
import coil3.annotation.DelicateCoilApi
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.request.Options
import coil3.request.crossfade
import com.markedoe.ondo.Fixtures
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.ui.components.HeroPage
import com.markedoe.ondo.ui.model.ShowcaseItem
import com.markedoe.ondo.ui.model.TitleHeader
import com.markedoe.ondo.ui.screens.DetailActions
import com.markedoe.ondo.ui.screens.HomeActions
import com.markedoe.ondo.ui.screens.HomeUiState
import com.markedoe.ondo.ui.theme.OndoTheme
import com.markedoe.ondo.ui.tv.LocalTitleHeaders
import com.markedoe.ondo.ui.tv.TelevisionFrame
import com.markedoe.ondo.ui.tv.TitleHeaders
import com.markedoe.ondo.ui.tv.TvFocusHeader
import com.markedoe.ondo.ui.tv.TvHomeScreen
import com.markedoe.ondo.ui.tv.TvMovieDetailScreen
import com.markedoe.ondo.ui.tv.TvSeriesDetailScreen
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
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

/**
 * A title's logo too dark for the page reads wherever it shows: drawn in white, or the title's name in its place when it
 * has colours. A new place showing a title's logo is added here.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
class TitleLogoEverySurfaceTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val HOME = "Home's frame over its rows"

    private val black = "https://example.com/title-logo/black.png"
    private val navy = "https://example.com/title-logo/navy.png"

    private fun strokes(color: Int): Bitmap = Bitmap.createBitmap(480, 120, Bitmap.Config.ARGB_8888).also { bitmap ->
        val canvas = Canvas(bitmap)
        for (stroke in 0 until 10) canvas.drawRect(20f + stroke * 45f, 20f, 42f + stroke * 45f, 100f, Paint().apply { this.color = color })
    }

    private val logos = mapOf(black to strokes(Color.BLACK), navy to strokes(Color.rgb(10, 20, 90)))

    private inner class Logos : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
            val bitmap = logos[data.toString()] ?: return null
            return Fetcher { ImageFetchResult(bitmap.asImage(), isSampled = false, dataSource = DataSource.NETWORK) }
        }
    }

    @OptIn(DelicateCoilApi::class)
    @Before
    fun setUp() {
        SingletonImageLoader.setUnsafe(
            ImageLoader.Builder(compose.activity)
                .components { add(Logos(), Uri::class) }
                .crossfade(false)
                .coroutineContext(Dispatchers.Unconfined)
                .mainCoroutineContext(Dispatchers.Unconfined)
                .build(),
        )
    }

    @OptIn(DelicateCoilApi::class)
    @After
    fun tearDown() = SingletonImageLoader.reset()

    private val movie = Fixtures.northernLights
    private val film = ShowcaseItem.MovieItem(movie)
    private val series = Fixtures.harborLights

    private fun headers(logo: String) = object : TitleHeaders {
        override fun header(item: ShowcaseItem): Flow<TitleHeader> = flowOf(TitleHeader(item, logoUrl = logo))

        override suspend fun load(item: ShowcaseItem) = Unit
    }

    /** Every place: what shows there, the tag of its logo and of the title's name under it. */
    private fun surfaces(logo: String): Map<String, Triple<String, String, @Composable () -> Unit>> = mapOf(
        "the header of a TV's pages (Home's rows, Movies, Series, grids)" to Triple("headerLogo", "headerTitle") {
            TvFocusHeader(TitleHeader(film, logoUrl = logo))
        },
        HOME to Triple("headerLogo", "headerTitle") {
            val featured = HeroPage(film, meta = "Movie", inMyList = false, resumable = false, plot = null)
            CompositionLocalProvider(LocalTitleHeaders provides headers(logo)) {
                val state = HomeUiState(playlistName = "Example", hero = listOf(featured), newMovies = listOf(ShowcaseItem.MovieItem(Fixtures.glassCity)), hasVod = true)
                TvHomeScreen(state, HomeActions(), autoAdvance = false)
            }
        },
        "a film's page" to Triple("detailLogo", "detailTitle") {
            TvMovieDetailScreen(UiMappers.movieDetail(Fixtures.state(), movie, Locale.ENGLISH).copy(logoUrl = logo), DetailActions())
        },
        "a series' page" to Triple("detailLogo", "detailTitle") {
            TvSeriesDetailScreen(UiMappers.seriesDetail(Fixtures.state(), series, null, null).copy(logoUrl = logo), DetailActions())
        },
    )

    /** The brightest the screen is where the first node tagged [tag] stands, 0 to 1. */
    private fun brightest(tag: String): Float {
        val bounds = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().first().boundsInWindow
        return compose.runOnIdle {
            val screen = compose.activity.window.decorView
            val picture = Bitmap.createBitmap(screen.width, screen.height, Bitmap.Config.ARGB_8888)
            screen.draw(Canvas(picture))
            var best = 0f
            for (y in bounds.top.toInt() until bounds.bottom.toInt()) for (x in bounds.left.toInt() until bounds.right.toInt()) {
                best = maxOf(best, Color.luminance(picture.getPixel(x, y)))
            }
            best
        }
    }

    private fun count(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().size

    /** [surface] alone on a TV, its logo loaded and crossfaded. */
    private fun check(logo: String, surface: String, then: (logoTag: String, nameTag: String) -> Unit) {
        val (logoTag, nameTag, content) = surfaces(logo).getValue(surface)
        var inputModes: InputModeManager? = null
        compose.setContent {
            inputModes = LocalInputModeManager.current
            OndoTheme { TelevisionFrame { content() } }
        }
        compose.waitForIdle()
        // Home's frame shows a title's header, logo included, while the remote is on a poster of its rows.
        if (surface == HOME) {
            compose.runOnIdle { inputModes?.requestInputMode(InputMode.Keyboard) }
            compose.onNode(hasContentDescription(Fixtures.glassCity.name) and hasClickAction()).requestFocus()
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        then(logoTag, nameTag)
    }

    private fun blackReadsInWhite(surface: String) = check(black, surface) { logoTag, _ ->
        assertEquals("$surface shows the logo", 1, count(logoTag))
        val shine = brightest(logoTag)
        assertTrue("$surface: a black logo is drawn in white, not $shine", shine > 0.8f)
    }

    private fun darkColoursGiveWayToTheName(surface: String) = check(navy, surface) { logoTag, nameTag ->
        assertEquals("$surface: no dark logo", 0, count(logoTag))
        val name = compose.onAllNodesWithTag(nameTag, useUnmergedTree = true).fetchSemanticsNodes().first()
        assertTrue("$surface names the title", name.config.getOrNull(SemanticsProperties.Text).orEmpty().isNotEmpty())
        val shine = brightest(nameTag)
        assertTrue("$surface: the name shows: $shine", shine > 0.6f)
    }

    @Test
    fun aBlackLogoInTheHeaderIsWhite() = blackReadsInWhite("the header of a TV's pages (Home's rows, Movies, Series, grids)")

    @Test
    fun aBlackLogoOnHomeIsWhite() = blackReadsInWhite(HOME)

    @Test
    fun aBlackLogoOnAFilmsPageIsWhite() = blackReadsInWhite("a film's page")

    @Test
    fun aBlackLogoOnASeriesPageIsWhite() = blackReadsInWhite("a series' page")

    @Test
    fun aDarkColouredLogoInTheHeaderGivesWayToTheName() = darkColoursGiveWayToTheName("the header of a TV's pages (Home's rows, Movies, Series, grids)")

    @Test
    fun aDarkColouredLogoOnHomeGivesWayToTheName() = darkColoursGiveWayToTheName(HOME)

    @Test
    fun aDarkColouredLogoOnAFilmsPageGivesWayToTheName() = darkColoursGiveWayToTheName("a film's page")

    @Test
    fun aDarkColouredLogoOnASeriesPageGivesWayToTheName() = darkColoursGiveWayToTheName("a series' page")

    /** A title's logo is drawn by one composable alone, which looks at it: nothing else loads its address. */
    @Test
    fun everyTitleLogoIsDrawnByTheOneThatLooksAtIt() {
        val root = File("src/main/kotlin/com/markedoe/ondo/ui")
        val sources = root.walkTopDown().filter { it.extension == "kt" }.associate { it.relativeTo(root).invariantSeparatorsPath to it.readText() }
        val calls = sources.flatMap { (path, text) -> Regex("""(?<!fun )TvTitleOrLogo\(""").findAll(text).map { path } }
        assertEquals("the header and the pages", listOf("tv/TvDetailScreens.kt", "tv/TvFocusHeader.kt"), calls.sorted())
        val named = sources.filterValues { "logoUrl" in it.replace("channel.logoUrl", "") }.keys
        assertEquals(
            "who holds a title's logo",
            setOf("UiMappers.kt", "model/UiModels.kt", "screens/DetailScreens.kt", "tv/TvDetailScreens.kt", "tv/TvFocusHeader.kt"),
            named,
        )
    }
}
