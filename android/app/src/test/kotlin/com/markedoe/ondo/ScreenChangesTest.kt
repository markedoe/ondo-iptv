package com.markedoe.ondo

import android.content.Intent
import android.os.Looper
import android.view.Display
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.markedoe.ondo.core.library.PictureSupport
import com.markedoe.ondo.data.AppSettings
import com.markedoe.ondo.data.AppStore
import com.markedoe.ondo.data.SqliteMetadataStore
import com.markedoe.ondo.player.PictureSupportProbe
import com.markedoe.ondo.ui.UiMappers
import java.io.File
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowDisplayManager
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

/**
 * The version a film plays first follows the screen: read late, or another one plugged in while the film's page is open,
 * the page selects the version that suits it, the remote staying where it is. Before, the page kept what the first
 * reading said, and the screen was read only as the app started.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
@Config(application = OndoApplication::class, qualifiers = "w960dp-h540dp-land-television-xhdpi")
class ScreenChangesTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val compose = createEmptyComposeRule()

    private val app: OndoApplication = ApplicationProvider.getApplicationContext()
    private var scenario: ActivityScenario<MainActivity>? = null

    /** The activity has its display, as on a device (Robolectric gives it none by default: `Activity.getDisplay` throws). */
    private val activityContexts = System.setProperty(ACTIVITY_CONTEXTS, "true")

    @After
    fun close() {
        scenario?.close()
        if (activityContexts == null) System.clearProperty(ACTIVITY_CONTEXTS) else System.setProperty(ACTIVITY_CONTEXTS, activityContexts)
        UiMappers.pictureSupport = PictureSupport()
    }

    private fun settle(ms: Long = 200) {
        val deadline = System.currentTimeMillis() + ms
        do {
            Thread.sleep(20)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
            compose.waitForIdle()
        } while (System.currentTimeMillis() < deadline)
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 15_000
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "timed out waiting for $what; the focus on ${focusedTag()}, ${UiMappers.pictureSupport}" }
            settle(60)
        }
    }

    private fun exists(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    private fun focusedTag(): String =
        compose.onAllNodes(isFocused()).fetchSemanticsNodes().lastOrNull()?.config?.getOrNull(SemanticsProperties.TestTag).orEmpty()

    private fun selected(id: String) = compose.onNodeWithTag("version-$id").fetchSemanticsNode().config.getOrNull(SemanticsProperties.Selected) == true

    private fun plug(vararg sizes: Pair<Int, Int>, rate: Float = 60f) {
        val modes = sizes.map { (width, height) -> ShadowDisplayManager.ModeBuilder.modeBuilder(width).setWidth(width).setHeight(height).setRefreshRate(rate).build() }
        // The modes an app is given (`Display.supportedModes`) are a field of their own on Android 15, which the shadow does not set.
        val global = ReflectionHelpers.callStaticMethod<Any>(Class.forName("android.hardware.display.DisplayManagerGlobal"), "getInstance")
        val info = ReflectionHelpers.callInstanceMethod<Any>(global, "getDisplayInfo", ClassParameter.from(Int::class.javaPrimitiveType!!, Display.DEFAULT_DISPLAY))
        ReflectionHelpers.setField(info, "supportedModes", modes.toTypedArray())
        ReflectionHelpers.setField(info, "appsSupportedModes", modes.toTypedArray())
        // The first is the mode of the moment (their ids are their widths).
        ReflectionHelpers.setField(info, "modeId", sizes.first().first)
        val shadow = Shadow.extract<Any>(global)
        ReflectionHelpers.callInstanceMethod<Any>(shadow, "changeDisplay", ClassParameter.from(Int::class.javaPrimitiveType!!, Display.DEFAULT_DISPLAY), ClassParameter.from(info.javaClass, info))
    }

    @Test
    fun theVersionSelectedFollowsTheScreenAndTheRemoteStays() {
        val film = Fixtures.glassCity
        val content = Fixtures.content.copy(
            movies = listOf(film.copy(id = "small", name = "Glass City 720p"), film.copy(id = "hd", name = "Glass City 1080p"), film.copy(id = "uhd", name = "Glass City 4K")),
            series = emptyList(),
        )
        val store = AppStore(File(app.filesDir, "ondo"))
        store.savePlaylists(listOf(Fixtures.playlist))
        store.saveSettings(AppSettings(activePlaylistId = Fixtures.PLAYLIST_ID))
        val now = System.currentTimeMillis()
        store.saveContent(Fixtures.PLAYLIST_ID, content.copy(fetchedAt = now))
        SqliteMetadataStore(app).save(Fixtures.released(content, now).values.toList())
        scenario = ActivityScenario.launch(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClass(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        waitFor("Home's Play") { exists("heroPlay") }
        compose.onRoot().performKeyInput { pressKey(Key.ShiftLeft) }
        compose.onNodeWithTag("heroInfo").performSemanticsAction(SemanticsActions.OnClick)
        waitFor("the film's page") { exists("detailPlay") && exists("version-hd") }
        waitFor("the 1080p version on a screen that is not 4K") { selected("hd") }
        waitFor("Play focused") { focusedTag() == "detailPlay" }

        // A 4K projector plugged in, its menus still drawn in 1080p.
        plug(1920 to 1080, 3840 to 2160)
        waitFor("the 4K version") { selected("uhd") }
        settle(500)
        assertEquals("the remote has not moved", "detailPlay", focusedTag())

        // Its refresh rate alone changes (an adaptive screen does all the time): nothing is read.
        val reads = PictureSupportProbe.reads.get()
        plug(1920 to 1080, 3840 to 2160, rate = 24f)
        settle(500)
        assertEquals("another refresh rate", reads, PictureSupportProbe.reads.get())

        // Back to a 1080p one.
        plug(1920 to 1080)
        waitFor("the 1080p version again") { selected("hd") }
        assertEquals("the remote has not moved", "detailPlay", focusedTag())
    }

    private companion object {
        const val ACTIVITY_CONTEXTS = "robolectric.createActivityContexts"
    }
}
