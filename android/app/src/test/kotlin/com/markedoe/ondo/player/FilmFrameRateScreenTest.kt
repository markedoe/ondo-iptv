package com.markedoe.ondo.player

import android.content.pm.ActivityInfo
import android.os.Build
import android.os.Looper
import android.view.Display
import android.view.View
import android.view.ViewGroup
import androidx.core.view.children
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ApplicationProvider
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.OndoApplication
import java.net.InetAddress
import java.net.ServerSocket
import java.time.Duration
import java.util.function.Consumer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDisplayManager
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter.from

/** The Android and the screen of a TV before Android 12: 60, 50, 24 and 23.976 Hz are its modes 1 to 4. */
internal object OlderTv {
    fun android(version: Int) = ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", version)

    private fun mode(id: Int, rate: Float): Display.Mode = ReflectionHelpers.callConstructor(
        Display.Mode::class.java, from(Int::class.java, id), from(Int::class.java, 1920), from(Int::class.java, 1080), from(Float::class.java, rate),
    )

    /** The screen is now in mode [id]. */
    fun screen(id: Int) {
        val modes = arrayOf(mode(1, 60f), mode(2, 50f), mode(3, 24f), mode(4, 23.976f))
        val change = Consumer<Any> {
            ReflectionHelpers.setField(it, "supportedModes", modes)
            ReflectionHelpers.setField(it, "modeId", id)
        }
        ReflectionHelpers.callStaticMethod<Any?>(
            ShadowDisplayManager::class.java, "changeDisplay", from(Int::class.java, Display.DEFAULT_DISPLAY), from(Consumer::class.java, change),
        )
        // The ones apps are told of.
        ShadowDisplayManager.setSupportedModes(Display.DEFAULT_DISPLAY, *modes)
        shadowOf(Looper.getMainLooper()).idle()
    }
}

/**
 * A film on a TV before Android 12, the setting on: the screen goes to the mode that fits it, once, the player waiting for
 * it; back to its own when the player closes or something else is watched.
 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(application = OndoApplication::class, qualifiers = "w960dp-h540dp-land-television-xhdpi")
class FilmFrameRateScreenTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    /** Takes the connections and never answers: the film stays opening. */
    private val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    private val app: OndoApplication = ApplicationProvider.getApplicationContext()
    private val sdk = Build.VERSION.SDK_INT
    private val film = PlayRequest(title = "Northern Lights", urls = listOf("http://127.0.0.1:${server.localPort}/film.mkv"), isLive = false, matchFrameRate = true)
    private val channel get() = film.copy(title = "Harbor News", isLive = true)
    private var controller: ActivityController<PlayerActivity>? = null
    private val activity get() = controller!!.get()
    private val asked get() = activity.window.attributes.preferredDisplayModeId

    @Before
    fun anOlderTv() {
        OlderTv.android(30)
        screen(1)
    }

    @After
    fun close() {
        controller?.pause()?.stop()?.destroy()
        server.close()
        OlderTv.android(sdk)
    }

    private fun screen(id: Int) = OlderTv.screen(id)

    private fun after(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun open(request: PlayRequest) {
        controller = Robolectric.buildActivity(PlayerActivity::class.java, PlayerActivity.intent(app, request)).setup()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private val player: ExoPlayer
        get() = generateSequence(listOf<View>(activity.window.decorView)) { level ->
            level.flatMap { (it as? ViewGroup)?.children?.toList().orEmpty() }.takeIf { it.isNotEmpty() }
        }.flatten().filterIsInstance<PlayerView>().first().player as ExoPlayer

    /** The film's rate is known. */
    private fun rate(rate: Double?) = activity.matchMode(player, rate, "pictures")

    /** The film opened at 24 pictures a second and the screen gone to them. */
    private fun openAt24() {
        open(film)
        rate(24.0)
        screen(3)
        after(FrameRateMatching.SETTLE_MS + 100)
    }

    @Test
    fun theFilmWaitsForTheScreenThenPlays() {
        open(film)
        assertEquals("nothing until its rate is known", 0, asked)
        assertTrue(player.playWhenReady)
        rate(24_000 / 1001.0)
        assertEquals(4, asked)
        assertFalse("waits for the screen", player.playWhenReady)
        after(1_000)
        assertFalse("still", player.playWhenReady)
        val sample = StuckSamples.of(player, 0, 0.0, player.playWhenReady, false)
        assertFalse("a pause, not a player that stands still", sample.wantsToPlay)
        screen(4)
        after(FrameRateMatching.SETTLE_MS - 200)
        assertFalse("still dark", player.playWhenReady)
        after(300)
        assertTrue("plays", player.playWhenReady)
    }

    @Test
    fun aScreenThatNeverSwitchesHoldsTheFilmForTheTimeLimitOnly() {
        open(film)
        rate(24.0)
        after(FrameRateMatching.WAIT_MS + FrameRateMatching.SETTLE_MS + 200)
        assertTrue(player.playWhenReady)
    }

    /** A player opened again, a seek, the next episode at the same rate: no second black screen. */
    @Test
    fun theScreenSwitchesOnce() {
        openAt24()
        rate(24_000 / 1001.0)
        assertEquals("once per film", 3, asked)
        val before = player
        activity.rebuildPlayer()
        assertNotSame(before, player)
        rate(24.0)
        assertTrue("a new player does not wait", player.playWhenReady)
        activity.switchTo(film.copy(title = "Northern Lights 2"))
        assertEquals("kept until the next one's rate is known", 3, asked)
        rate(24.0)
        assertEquals(3, asked)
        assertTrue("already there", player.playWhenReady)
        activity.switchTo(film.copy(title = "Quiet Harbor"))
        rate(25.0)
        assertEquals("another rate", 2, asked)
        assertFalse(player.playWhenReady)
    }

    /** The player knows the film's format as soon as its track, the first picture seconds later from a slow provider. */
    @Test
    fun aFormatKnownBeforeTheFirstPictureWaitsForThem() {
        open(film)
        val reader = ReflectionHelpers.getField<PictureTimesReader>(activity, "pictureTimes")
        val tracks = object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput = DiscardingTrackOutput()
            override fun endTracks() = Unit
            override fun seekMap(seekMap: SeekMap) = Unit
        }
        lateinit var output: ExtractorOutput
        val container = ReflectionHelpers.createNullProxy(Extractor::class.java)
        val listened = ReflectionHelpers.callInstanceMethod<Array<Extractor>>(
            reader, "listened", from(Array<Extractor>::class.java, arrayOf(object : Extractor by container {
                override fun init(given: ExtractorOutput) { output = given }
            })),
        )
        listened.single().init(tracks)
        val pictures = output.track(1, androidx.media3.common.C.TRACK_TYPE_VIDEO)
        ReflectionHelpers.callInstanceMethod<Unit>(activity, "filmRateSaid", from(ExoPlayer::class.java, player), from(Float::class.java, -1f))
        assertEquals(0, asked)
        repeat(200) { pictures.sampleMetadata(it * 1_000_000L / 24, 0, 10, 0, null) }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("told by them", 3, asked)
    }

    @Test
    fun aRateNotKnownChangesNothingOrGivesTheScreenBack() {
        open(film)
        rate(null)
        assertEquals(0, asked)
        assertTrue(player.playWhenReady)
        activity.switchTo(film.copy(title = "Northern Lights 2"))
        rate(24.0)
        screen(3)
        after(FrameRateMatching.SETTLE_MS + 100)
        activity.switchTo(film.copy(title = "Quiet Harbor"))
        rate(null)
        assertEquals("the screen's own", 0, asked)
    }

    @Test
    fun theScreenHasItsOwnModeBackOnLeavingTheFilm() {
        openAt24()
        activity.switchTo(channel)
        assertEquals("a channel", 0, asked)
        screen(1)
        activity.switchTo(film)
        rate(24.0)
        assertEquals(3, asked)
        screen(3)
        activity.finish()
        controller!!.pause()
        assertEquals("closed", 0, asked)
    }

    @Test
    fun pictureInPictureGivesTheScreenBackThenTakesItAgain() {
        openAt24()
        activity.onPictureInPictureModeChanged(true, activity.resources.configuration)
        assertEquals(0, asked)
        rate(24.0)
        assertEquals("nothing in the small picture", 0, asked)
        screen(1)
        activity.onPictureInPictureModeChanged(false, activity.resources.configuration)
        assertEquals(3, asked)
    }

    @Test
    fun aChannelTheSettingOffOrALaterAndroidAskNothing() {
        open(channel)
        rate(24.0)
        assertEquals("a channel", 0, asked)
        activity.switchTo(film.copy(matchFrameRate = false))
        rate(24.0)
        assertEquals("the setting off", 0, asked)
        activity.switchTo(film)
        OlderTv.android(31)
        rate(24.0)
        assertEquals("Android 12 has its own way", 0, asked)
        assertTrue(player.playWhenReady)
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-xxhdpi")
    fun aPhoneAsksNothing() {
        open(film)
        rate(24.0)
        assertEquals(0, asked)
    }

    /** The HDMI output goes with the screen's mode: Android says the sound's output left, which pauses a player. */
    @Test
    fun aSoundOutputLostWithTheSwitchDoesNotPauseTheFilm() {
        openAt24()
        noisy()
        assertTrue("just after the switch: it comes back", player.playWhenReady)
        after(FrameRateMatching.SOUND_BACK_MS + 500)
        noisy()
        assertFalse("later, it is the viewer's headphones", player.playWhenReady)
    }

    private fun noisy() {
        app.sendBroadcast(android.content.Intent(android.media.AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        val deadline = System.currentTimeMillis() + 1_000
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    /** A Dolby or DTS sound sent as it is is chosen again once the HDMI output is back, whatever languages were set since. */
    @Test
    fun theSoundIsChosenAgainWhenItsOutputChanges() {
        open(film)
        assertTrue((player.trackSelector as DefaultTrackSelector).parameters.allowInvalidateSelectionsOnRendererCapabilitiesChange)
        assertEquals(androidx.media3.common.C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF, player.videoChangeFrameRateStrategy)
        assertEquals(Player.STATE_BUFFERING, player.playbackState)
    }

    /** Found while the film is small, its rate waits for the whole screen; closed there, nothing is asked. */
    @Test
    fun aRateFoundInTheSmallPictureIsForTheScreenOnly() {
        open(film)
        activity.onPictureInPictureModeChanged(true, activity.resources.configuration)
        rate(24.0)
        assertEquals("small", 0, asked)
        assertTrue(player.playWhenReady)
        activity.onPictureInPictureModeChanged(false, activity.resources.configuration)
        assertEquals("on the screen again", 3, asked)
    }

    @Test
    fun theSmallPictureClosedAsksForNothing() {
        openAt24()
        activity.onPictureInPictureModeChanged(true, activity.resources.configuration)
        controller!!.pause().stop()
        activity.onPictureInPictureModeChanged(false, activity.resources.configuration)
        assertEquals(0, asked)
        assertTrue(activity.isFinishing)
    }

    /** The next episode opened in the small picture has its own rate: the one before's is not asked for. */
    @Test
    fun theRateOfTheFilmBeforeIsNotAskedForAfterTheSmallPicture() {
        openAt24()
        activity.onPictureInPictureModeChanged(true, activity.resources.configuration)
        screen(1)
        activity.switchTo(film.copy(title = "Quiet Harbor"))
        activity.onPictureInPictureModeChanged(false, activity.resources.configuration)
        assertEquals("not known yet", 0, asked)
        rate(25.0)
        assertEquals(2, asked)
    }

    @Test
    fun theFilmGoesOnInTheSmallPictureWhileTheScreenSwitches() {
        open(film)
        rate(24.0)
        assertFalse(player.playWhenReady)
        activity.onPictureInPictureModeChanged(true, activity.resources.configuration)
        assertTrue("nothing to wait for", player.playWhenReady)
    }

    /** Behind the menus the screen has its own mode: it switches again as the film comes back, and Play waits for it. */
    @Test
    fun playAfterHomeWaitsForTheScreen() {
        openAt24()
        for (again in listOf(false, true)) {
            controller!!.pause().stop()
            screen(1)
            controller!!.restart().resume()
            after(200)
            assertFalse("left paused", player.playWhenReady)
            player.play()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse("still dark", player.playWhenReady)
            if (again) {
                player.play()
                assertTrue("pressed again", player.playWhenReady)
                player.pause()
            }
            screen(3)
            after(FrameRateMatching.SETTLE_MS + 100)
            assertEquals("as the viewer left it", !again, player.playWhenReady)
        }
        controller!!.pause().stop()
        controller!!.restart().resume()
        player.play()
        assertTrue("the screen never left", player.playWhenReady)
    }

    /** The screen is still at the last film's rate as the next one opens: it is not the screen's own. */
    @Test
    fun aFilmOpenedRightAfterAnotherKnowsTheScreensOwnMode() {
        openAt24()
        val first = controller!!
        first.get().finish()
        first.pause()
        open(film.copy(title = "Quiet Harbor"))
        rate(24.0)
        assertEquals("asked for this window too", 3, asked)
        first.stop().destroy()
        activity.switchTo(film.copy(title = "Harbor Lights"))
        rate(60.0)
        assertEquals("the screen's own", 0, asked)
        assertFalse("which it goes back to", player.playWhenReady)
    }

    /** A TV's mode comes with its density and its colours: the player made again would ask for it again, without end. */
    @Test
    fun aChangeOfTheScreenDoesNotMakeThePlayerAgain() {
        val handled = app.packageManager.getActivityInfo(android.content.ComponentName(app, PlayerActivity::class.java), 0).configChanges
        val changes = mapOf(
            "size" to ActivityInfo.CONFIG_SCREEN_SIZE, "smallest size" to ActivityInfo.CONFIG_SMALLEST_SCREEN_SIZE,
            "layout" to ActivityInfo.CONFIG_SCREEN_LAYOUT, "density" to ActivityInfo.CONFIG_DENSITY, "colours" to ActivityInfo.CONFIG_COLOR_MODE,
        )
        for ((name, change) in changes) assertTrue(name, handled and change != 0)
    }
}
