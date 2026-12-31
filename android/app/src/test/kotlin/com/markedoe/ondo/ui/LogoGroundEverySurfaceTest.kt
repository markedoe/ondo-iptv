package com.markedoe.ondo.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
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
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.ui.components.ChannelLogo
import com.markedoe.ondo.ui.components.LogoGrounds
import com.markedoe.ondo.ui.theme.OndoColors
import com.markedoe.ondo.ui.theme.OndoTheme
import java.io.File
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A dark logo with a transparent ground shows on a light one, wherever a channel's logo does; the others as they are. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w960dp-h540dp-land-xhdpi")
class LogoGroundEverySurfaceTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    /** A logo of a bar of each of [colors], one under the other, over [ground]. */
    private fun logo(vararg colors: Int, ground: Int = Color.TRANSPARENT): Bitmap = Bitmap.createBitmap(120, 80, Bitmap.Config.ARGB_8888).also { bitmap ->
        val canvas = Canvas(bitmap)
        canvas.drawColor(ground)
        val height = 40f / colors.size
        colors.forEachIndexed { index, color -> canvas.drawRect(20f, 20f + index * height, 100f, 20f + (index + 1) * height, Paint().apply { this.color = color }) }
    }

    private val logos = mapOf(
        "https://example.com/logo/dark.png" to logo(Color.BLACK),
        "https://example.com/logo/white.png" to logo(Color.WHITE),
    )

    private inner class Logos : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
            val bitmap = logos[data.toString()] ?: return null
            return Fetcher { ImageFetchResult(bitmap.asImage(), isSampled = false, dataSource = DataSource.NETWORK) }
        }
    }

    @Before
    fun setUp() = useLoader(fades = false)

    /** [fades]: a logo fades in as it comes, as in the app. */
    @OptIn(DelicateCoilApi::class)
    private fun useLoader(fades: Boolean) {
        SingletonImageLoader.setUnsafe(
            ImageLoader.Builder(compose.activity)
                .components { add(Logos(), Uri::class) }
                .crossfade(fades)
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

    @Test
    fun onlyADarkLogoWithNoGroundOfItsOwnNeedsALightOne() {
        val navy = Color.rgb(10, 20, 90)
        val red = Color.rgb(220, 20, 30)
        for ((what, bitmap) in mapOf("black" to logo(Color.BLACK), "navy" to logo(navy), "black and red" to logo(Color.BLACK, red))) {
            assertTrue("$what on dark grey", LogoGrounds.needsLight(bitmap))
        }
        for ((what, bitmap) in mapOf(
            "white" to logo(Color.WHITE),
            "red" to logo(red),
            "black and white" to logo(Color.BLACK, Color.WHITE),
            "black on its own white ground" to logo(Color.BLACK, ground = Color.WHITE),
            "white on its own black ground" to logo(Color.WHITE, ground = Color.BLACK),
            "empty" to logo(Color.TRANSPARENT),
        )) {
            assertFalse("$what as it is", LogoGrounds.needsLight(bitmap))
        }
    }

    /** How bright the frame of the logo at [url] is near its corner, 0 to 1: outside the logo, in the frame's padding. */
    private fun frameBrightness(url: String): Float {
        val bounds = compose.onNodeWithTag(url).fetchSemanticsNode().boundsInWindow
        return compose.runOnIdle {
            val screen = compose.activity.window.decorView
            val picture = Bitmap.createBitmap(screen.width, screen.height, Bitmap.Config.ARGB_8888)
            screen.draw(Canvas(picture))
            Color.luminance(picture.getPixel((bounds.left + 5).toInt(), bounds.center.y.toInt()))
        }
    }

    @Test
    fun theLightGroundFillsTheFrameOfADarkLogoOnly() {
        compose.setContent {
            OndoTheme {
                Row {
                    for (url in logos.keys) {
                        Box(Modifier.size(72.dp, 48.dp).testTag(url).background(OndoColors.SurfaceHigh).padding(6.dp)) {
                            ChannelLogo(url, "Example Channel", ground = 6.dp, corner = 8.dp)
                        }
                    }
                }
            }
        }
        compose.waitUntil(5_000) { LogoGrounds.isLight("https://example.com/logo/dark.png") }
        compose.waitForIdle()
        val dark = frameBrightness("https://example.com/logo/dark.png")
        assertTrue("the dark logo on a light ground: $dark", dark > 0.6f)
        val white = frameBrightness("https://example.com/logo/white.png")
        assertTrue("the white logo on the grey one: $white", white < 0.2f)
    }

    /** The light ground comes as the logo does, little by little, rather than at once under a logo hardly seen yet. */
    @Test
    fun theLightGroundFadesInWithItsLogo() {
        useLoader(fades = true)
        compose.mainClock.autoAdvance = false
        val url = "https://example.com/logo/dark.png"
        compose.setContent {
            OndoTheme {
                Box(Modifier.size(72.dp, 48.dp).testTag(url).background(OndoColors.SurfaceHigh).padding(6.dp)) {
                    ChannelLogo(url, "Example Channel", ground = 6.dp, corner = 8.dp)
                }
            }
        }
        val seen = (1..60).map {
            compose.mainClock.advanceTimeByFrame()
            frameBrightness(url)
        }
        assertTrue("the light ground has come: $seen", seen.last() > 0.6f)
        assertTrue("it came little by little: $seen", seen.count { it in 0.2f..0.6f } >= 3)
    }

    /** Where channels' logos show, all through [ChannelLogo] with the size of their frame: a new place is added here. */
    @Test
    fun everyPlaceWithAChannelsLogoGivesItItsFrame() {
        val root = File("src/main/kotlin/com/markedoe/ondo")
        val calls = root.walkTopDown().filter { it.extension == "kt" }.flatMap { file ->
            Regex("""(?<!fun )ChannelLogo\([^\n]*""").findAll(file.readText()).map { file.relativeTo(root).invariantSeparatorsPath to it.value }
        }.toList()
        val places = setOf(
            "ui/screens/CollectionScreens.kt", "ui/screens/GuideScreen.kt", "ui/screens/HomeScreen.kt", "ui/screens/LiveScreen.kt",
            "ui/screens/MyListScreen.kt", "ui/screens/SearchScreen.kt", "ui/tv/TvDesign.kt",
        )
        assertEquals(places, calls.map { it.first }.toSet())
        assertEquals("the rows of Live TV and the channel shown large", 2, calls.count { it.first == "ui/screens/LiveScreen.kt" })
        val drawnAlone = root.walkTopDown().filter { it.extension == "kt" && "model = row.channel.logoUrl" in it.readText() }.map { it.name }.toList()
        assertEquals("a channel's logo drawn without its ground", emptyList<String>(), drawnAlone)
    }
}
