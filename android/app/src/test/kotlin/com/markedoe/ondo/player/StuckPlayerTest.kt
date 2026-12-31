package com.markedoe.ondo.player

import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.core.view.children
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.BaseRenderer
import androidx.media3.exoplayer.DecoderCounters
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.metadata.MetadataOutput
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.OndoApplication
import com.markedoe.ondo.player.StuckPlayer.Sound
import com.markedoe.ondo.player.StuckPlayer.Verdict
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A player that waits with its buffer full and says no error: it is seen, a small seek then a new player are tried, and it
 * ends on the error, for a film and for a channel; a picture whose sound never comes is played without it. The player is
 * ExoPlayer itself, fed by a local server, with a renderer that never becomes ready.
 */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = OndoApplication::class, qualifiers = "w960dp-h540dp-land-television-xhdpi")
class StuckPlayerTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val compose = createEmptyComposeRule()

    /** Reads its stream as it should, and says it is ready only when [ready]. */
    private class FakeAudio(private val ready: () -> Boolean) : BaseRenderer(C.TRACK_TYPE_AUDIO) {
        override fun getName() = "FakeAudio"
        override fun supportsFormat(format: Format): Int = RendererCapabilities.create(C.FORMAT_HANDLED)
        override fun isReady(): Boolean = ready()
        override fun isEnded(): Boolean = hasReadStreamToEnd()
        override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
            val buffer = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DISABLED)
            if (!hasReadStreamToEnd()) readSource(formatHolder, buffer, androidx.media3.exoplayer.source.SampleStream.FLAG_REQUIRE_FORMAT)
        }
    }

    /** [counts]: the decoders' counts the player is told, a picture's and its sound's. */
    private inner class Renderers(private val counts: Pair<DecoderCounters, DecoderCounters>? = null) : RenderersFactory {
        var ready = false
        var built = 0

        override fun createRenderers(
            eventHandler: Handler,
            videoRendererEventListener: VideoRendererEventListener,
            audioRendererEventListener: AudioRendererEventListener,
            textRendererOutput: TextOutput,
            metadataRendererOutput: MetadataOutput,
        ): Array<Renderer> {
            built += 1
            counts?.let { (video, audio) ->
                eventHandler.post {
                    videoRendererEventListener.onVideoEnabled(video)
                    audioRendererEventListener.onAudioEnabled(audio)
                }
            }
            return arrayOf(FakeAudio { ready })
        }
    }

    private val app: OndoApplication = ApplicationProvider.getApplicationContext()
    private val server = MockWebServer()
    private lateinit var scenario: ActivityScenario<PlayerActivity>

    private fun film() = PlayRequest(title = "Orbit", urls = listOf(server.url("/film.wav").toString()), isLive = false)

    private fun channel() = PlayRequest(title = "World Report", urls = listOf(server.url("/live.wav").toString()), isLive = true)

    @Before
    fun open() {
        val sound = wav(seconds = 60)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = MockResponse().setBody(Buffer().write(sound))
        }
        server.start()
        scenario = ActivityScenario.launch(PlayerActivity.intent(app, PlayRequest(title = "Before", urls = listOf(server.url("/before.wav").toString()), isLive = true)))
    }

    @After
    fun close() {
        scenario.close()
        server.shutdown()
    }

    private fun wav(seconds: Int): ByteArray {
        val size = seconds * 8_000
        return ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(36 + size).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(1).putInt(8_000).putInt(8_000).putShort(1).putShort(8)
            .put("data".toByteArray()).putInt(size).array()
    }

    private fun play(request: PlayRequest, renderers: Renderers) = scenario.onActivity {
        it.renderersForTests = renderers
        it.switchTo(request)
    }

    /** The app's time goes on, with a moment of real time for the player's own threads. */
    private fun settle(ms: Long) {
        repeat((ms / 250).toInt()) {
            Thread.sleep(4)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(250))
        }
        compose.waitForIdle()
    }

    /** What the player's own threads bring (the local server's answer) takes real time: the app's hardly moves meanwhile. */
    private fun waitFor(done: () -> Boolean) {
        repeat(1_000) {
            if (done()) return
            Thread.sleep(10)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1))
        }
    }

    private fun player(): Player {
        var found: Player? = null
        scenario.onActivity { activity ->
            found = generateSequence(listOf<View>(activity.window.decorView)) { level ->
                level.flatMap { (it as? ViewGroup)?.children?.toList().orEmpty() }.takeIf { it.isNotEmpty() }
            }.flatten().filterIsInstance<PlayerView>().first().player
        }
        return requireNotNull(found)
    }

    private fun shown(tag: String): Boolean = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    /** Loaded, waiting: the state of the player on the box. */
    private fun assertWaitsWithItsBufferFull() {
        waitFor { player().totalBufferedDuration > 40_000 }
        assertTrue("${player().totalBufferedDuration} ms ahead", player().totalBufferedDuration > 40_000)
        assertEquals(Player.STATE_BUFFERING, player().playbackState)
        assertEquals(null, player().playerError)
    }

    private fun endsOnTheError(request: PlayRequest) {
        val renderers = Renderers()
        play(request, renderers)
        assertWaitsWithItsBufferFull()
        assertEquals(0, player().currentPosition)
        settle(9_000)
        assertEquals("a small seek first, in the same player", 500, player().currentPosition)
        assertEquals(1, renderers.built)
        settle(8_000)
        assertEquals("then a new player", 2, renderers.built)
        assertFalse("no error yet", shown("tryAgain"))
        settle(12_000)
        assertTrue("never a silent loop", shown("tryAgain"))
        assertEquals("nothing opens behind the error", Player.STATE_IDLE, player().playbackState)
        settle(30_000)
        assertEquals(2, renderers.built)
    }

    @Test
    fun aStuckFilmIsSeenAndEndsOnTheError() = endsOnTheError(film())

    @Test
    fun aStuckChannelIsSeenAndEndsOnTheError() = endsOnTheError(channel())

    @Test
    fun aFilmThatStartsSlowlyOrIsPausedIsLeftAlone() {
        val renderers = Renderers()
        play(film(), renderers)
        waitFor { player().totalBufferedDuration > 40_000 }
        settle(6_000)
        assertEquals(Player.STATE_BUFFERING, player().playbackState)
        assertEquals("nothing was done", 0, player().currentPosition)
        renderers.ready = true
        settle(2_000)
        assertEquals(Player.STATE_READY, player().playbackState)
        assertTrue(player().currentPosition > 0)
        scenario.onActivity { player().pause() }
        renderers.ready = false
        settle(500)
        val paused = player().currentPosition
        settle(60_000)
        assertEquals("a pause is no fault", paused, player().currentPosition)
        assertEquals(1, renderers.built)
        assertFalse(shown("tryAgain"))
    }

    @Test
    fun aPictureWhoseSoundNeverComesPlaysWithoutIt() {
        // A picture was drawn; its sound's decoder was given nothing.
        val renderers = Renderers(DecoderCounters().apply { renderedOutputBufferCount = 1 } to DecoderCounters())
        play(film(), renderers)
        waitFor { player().totalBufferedDuration > 40_000 }
        settle(7_000)
        assertFalse("not while the audio output may still be opening", soundIsOff())
        repeat(80) { if (!soundIsOff()) settle(250) }
        assertTrue(soundIsOff())
        compose.onNodeWithText("No sound arrives: playing the picture only").assertExists()
        val from = player().currentPosition
        settle(3_000)
        assertEquals(Player.STATE_READY, player().playbackState)
        assertTrue("it plays", player().currentPosition > from + 1_000)
        assertEquals("a new player was tried first", 2, renderers.built)
        settle(8_000)
        assertFalse("the line goes", shown("recoveryPill"))
        assertFalse(shown("tryAgain"))
    }

    /** A new player takes the speed and the downloaded subtitle of the one it replaces. */
    @Test
    fun aNewPlayerKeepsTheSpeedAndTheDownloadedSubtitle() {
        val renderers = Renderers()
        play(film(), renderers)
        val file = java.io.File(app.subtitleServices.folder.apply { mkdirs() }, "a.srt").apply { writeText("1\n00:00:01,000 --> 00:00:02,000\nHello\n") }
        scenario.onActivity {
            it.loadSubtitle(null, com.markedoe.ondo.data.ChosenSubtitle(file.path, "en", "srt", "Service"))
            player().setPlaybackSpeed(1.25f)
        }
        fun chosen() = SideLoadedSubtitle.isChosen(player().trackSelectionParameters)
        waitFor { chosen() && player().totalBufferedDuration > 40_000 }
        assertTrue(chosen())
        val stuck = player()
        repeat(100) { if (renderers.built < 2) settle(250) }
        waitFor(::chosen)
        assertEquals("a new player, once (${player().playbackState}, ${player().totalBufferedDuration} ms ahead)", 2, renderers.built)
        assertTrue(stuck !== player())
        assertEquals(1.25f, player().playbackParameters.speed)
        assertTrue("its subtitle still chosen", chosen())
    }

    /** The player is stuck, not its film: the new one reads it from the reserve, with no connection more. */
    @Test
    fun aNewPlayerForAFilmAsksTheProviderNothingMore() {
        val renderers = Renderers()
        play(film(), renderers)
        waitFor { player().totalBufferedDuration > 40_000 }
        val asked = server.requestCount
        repeat(100) { if (renderers.built < 2) settle(250) }
        assertEquals(2, renderers.built)
        waitFor { player().totalBufferedDuration > 40_000 }
        assertEquals(asked, server.requestCount)
    }

    private fun soundIsOff() = C.TRACK_TYPE_AUDIO in player().trackSelectionParameters.disabledTrackTypes

    // The rule alone.

    private var clock = 0L

    /** [seconds] of samples, twice a second; the verdicts that ask for something, with when. */
    private fun StuckPlayer.watch(seconds: Int, sample: (Int) -> StuckPlayer.Sample): List<Pair<Double, Verdict>> {
        val from = clock
        return (0 until seconds * 2).mapNotNull { turn ->
            clock += 500
            sample(sample(turn).copy(nowMs = clock)).takeIf { it != Verdict.FINE }?.let { (clock - from) / 1_000.0 to it }
        }
    }

    private val full = StuckPlayer.Sample(nowMs = 0, positionSeconds = 10.0, pictures = 1, aheadMs = 50_000, loading = false, wantsToPlay = true)

    @Test
    fun onlyAFullBufferThatShouldPlayIsStuck() {
        assertEquals(listOf(8.5 to Verdict.STUCK, 13.5 to Verdict.STUCK, 18.5 to Verdict.STUCK), StuckPlayer().watch(20) { full })
        assertEquals("paused", emptyList<Any>(), StuckPlayer().watch(60) { full.copy(wantsToPlay = false) })
        assertEquals("the data comes slowly", emptyList<Any>(), StuckPlayer().watch(60) { full.copy(aheadMs = 9_000, loading = true) })
        assertEquals("it waits for the buffer chosen in Settings", emptyList<Any>(), StuckPlayer().watch(60) { full.copy(aheadMs = 10_000, loading = true) })
        assertEquals("plays", emptyList<Any>(), StuckPlayer().watch(60) { full.copy(positionSeconds = it / 2.0) })
        assertEquals("a decoder on its way to the picture", emptyList<Any>(), StuckPlayer().watch(60) { full.copy(pictures = it * 10L) })
        assertEquals("a long wait for data, then it plays", emptyList<Any>(), StuckPlayer().watch(60) { full.copy(aheadMs = minOf(it * 150L, 50_000), loading = true, positionSeconds = maxOf(0, it - 82) / 2.0) })
    }

    /** The whole app stopped 3 s at a time (a tool that reads its memory does it): that time is not the player's. */
    @Test
    fun theTimeTheAppWasStoppedDoesNotCount() {
        val stuck = StuckPlayer()
        val verdicts = (1..10).map {
            clock += 3_000
            stuck.sample(full.copy(nowMs = clock))
        }
        assertEquals(List(10) { Verdict.FINE }, verdicts)
        assertEquals("the app runs again: it is counted from there", 8.0, stuck.watch(10) { full }.first().first, 0.0)
    }

    /** Near its edge a channel has no more to load: a few seconds ahead are an ordinary wait. */
    @Test
    fun aChannelNearItsEdgeIsNotStuck() {
        assertEquals(emptyList<Any>(), StuckPlayer().watch(60) { full.copy(aheadMs = 6_000, live = true) })
        assertEquals("a film stopped loading for good reason", 8.5 to Verdict.STUCK, StuckPlayer().watch(10) { full.copy(aheadMs = 6_000) }.first())
        assertEquals(8.5 to Verdict.STUCK, StuckPlayer().watch(10) { full.copy(live = true) }.first())
    }

    /**
     * No sound out yet is no proof: sent as it is to the TV it is never counted as given to a decoder, and a film resumed
     * in the middle skips its first sound. Only a seek and a new player without any leave the picture alone.
     */
    @Test
    fun aSoundIsLeftOutOnlyAfterASeekAndANewPlayer() {
        fun counts(given: Int = 0, out: Int = 0, skipped: Int = 0) = DecoderCounters().apply {
            queuedInputBufferCount = given
            renderedOutputBufferCount = out
            skippedOutputBufferCount = skipped
        }
        val picture = counts(5, 1)
        assertEquals(Sound.PLAYS, StuckSamples.sound(picture, null))
        assertEquals("no picture yet", Sound.PLAYS, StuckSamples.sound(counts(5, 0), counts()))
        assertEquals(Sound.PLAYS, StuckSamples.sound(picture, counts(50, 40, 10)))
        assertEquals("sent as it is, and it plays", Sound.PLAYS, StuckSamples.sound(picture, counts(0, 40)))
        val waits = mapOf("sent as it is" to counts(), "resumed in the middle" to counts(50, 0, 48), "a decoder that gives nothing" to counts(50))
        for ((what, audio) in waits) {
            val sample = full.copy(sound = StuckSamples.sound(picture, audio))
            assertEquals("$what: 7 s to open the audio output", emptyList<Any>(), StuckPlayer().watch(7) { sample })
            assertEquals(what, listOf(8.5 to Verdict.STUCK, 13.5 to Verdict.STUCK, 18.5 to Verdict.WITHOUT_SOUND), StuckPlayer().watch(20) { sample })
        }
    }

    @Test
    fun aRefusalOfOneStreamDoesNotBlameTheSubscription() {
        val refused = com.markedoe.ondo.R.string.error_provider_refused
        for (status in listOf(401, 403, 429)) assertEquals(refused, PlayerActivity.refusalMessage(status, isLive = true))
        for (status in listOf(404, 500, 503)) {
            assertEquals(com.markedoe.ondo.R.string.error_channel_unavailable, PlayerActivity.refusalMessage(status, isLive = true))
            assertEquals(com.markedoe.ondo.R.string.error_title_unavailable, PlayerActivity.refusalMessage(status, isLive = false))
        }
    }
}
