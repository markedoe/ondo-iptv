package com.markedoe.ondo.player

import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.core.view.children
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.BaseRenderer
import androidx.media3.exoplayer.ExoPlayer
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
import androidx.lifecycle.Lifecycle
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.OndoApplication
import com.markedoe.ondo.core.model.CatchupInfo
import com.markedoe.ondo.data.AppSettings
import com.markedoe.ondo.data.AppStore
import com.markedoe.ondo.data.OndoRepository
import com.markedoe.ondo.Fixtures
import java.time.Duration
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/**
 * Paused for half an hour, then Play, from the remote's key or the player: the video opens again once, where it was, a
 * channel from its archive, with its picture kept until then and no longer. The player is ExoPlayer itself, fed by a local
 * server that counts what is opened.
 */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = OndoApplication::class, qualifiers = "w960dp-h540dp-land-television-xhdpi")
class LongPauseTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val compose = createEmptyComposeRule()

    /** Reads its stream, always ready. */
    private class Decoder(private val type: Int) : BaseRenderer(type) {
        override fun getName() = "Decoder$type"
        override fun supportsFormat(format: Format): Int =
            RendererCapabilities.create(if (MimeTypes.getTrackType(format.sampleMimeType) == type) C.FORMAT_HANDLED else C.FORMAT_UNSUPPORTED_TYPE)
        override fun isReady() = true
        override fun isEnded(): Boolean = hasReadStreamToEnd()
        override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
            val buffer = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DISABLED)
            if (!hasReadStreamToEnd()) readSource(formatHolder, buffer, androidx.media3.exoplayer.source.SampleStream.FLAG_REQUIRE_FORMAT)
        }
    }

    /** Lets the test say that a picture was drawn. */
    private class Renderers : RenderersFactory {
        lateinit var pictures: VideoRendererEventListener

        override fun createRenderers(
            eventHandler: Handler,
            videoRendererEventListener: VideoRendererEventListener,
            audioRendererEventListener: AudioRendererEventListener,
            textRendererOutput: TextOutput,
            metadataRendererOutput: MetadataOutput,
        ): Array<Renderer> {
            pictures = videoRendererEventListener
            return arrayOf(Decoder(C.TRACK_TYPE_VIDEO), Decoder(C.TRACK_TYPE_AUDIO))
        }
    }

    private val app: OndoApplication = ApplicationProvider.getApplicationContext()
    private val server = MockWebServer()
    private val renderers = Renderers()
    private var scenario: ActivityScenario<PlayerActivity>? = null

    /** What the server answers, by its path; the sound of a minute unless said otherwise. */
    @Volatile private var refused = false
    private val asked = java.util.Collections.synchronizedList(ArrayList<String>())

    /** A sound the player cannot seek in (AAC as broadcast), and one it can. */
    private val aac = Buffer().apply {
        val frame = byteArrayOf(0xFF.toByte(), 0xF1.toByte(), 0x50, 0x80.toByte(), (207 shr 3).toByte(), ((207 and 7) shl 5 or 0x1F).toByte(), 0xFC.toByte()) + ByteArray(200)
        repeat(60 * 44_100 / 1_024) { write(frame) }
    }

    /** Two seconds with a picture. */
    private val picture = requireNotNull(javaClass.getResourceAsStream("/media/subtitles.mkv")).readBytes()
    private val wav = Buffer().apply {
        val size = 60 * 8_000
        writeUtf8("RIFF").writeIntLe(36 + size).writeUtf8("WAVEfmt ").writeIntLe(16).writeShortLe(1).writeShortLe(1)
        writeIntLe(8_000).writeIntLe(8_000).writeShortLe(1).writeShortLe(8).writeUtf8("data").writeIntLe(size).write(ByteArray(size))
    }

    @Before
    fun prepare() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                asked += request.path.orEmpty()
                return when {
                    refused -> MockResponse().setResponseCode(403)
                    request.path.orEmpty().contains(".mkv") -> MockResponse().setBody(Buffer().write(picture))
                    request.path.orEmpty().contains(".wav") -> MockResponse().setBody(wav.clone())
                    else -> MockResponse().setBody(aac.clone())
                }
            }
        }
        server.start()
        val channels = Fixtures.content.channels.map { it.copy(streamUrl = server.url("/${it.id}.aac").toString()) }
        val content = Fixtures.content.copy(
            channels = listOf(channels[0].copy(catchup = CatchupInfo(CatchupInfo.Mode.SHIFT, days = 3, source = null)), channels[1].copy(catchup = null)) + channels.drop(2),
            fetchedAt = System.currentTimeMillis(),
        )
        val store = AppStore(app.filesDir.resolve("ondo"))
        store.savePlaylists(listOf(Fixtures.playlist))
        store.saveSettings(AppSettings(activePlaylistId = Fixtures.PLAYLIST_ID))
        store.saveContent(Fixtures.PLAYLIST_ID, content)
        app.repository.bootstrap()
        waitFor("the catalogue") { app.repository.state.value.content.channels.isNotEmpty() }
    }

    @After
    fun close() {
        scenario?.close()
        server.shutdown()
    }

    private fun waitFor(what: String, done: () -> Boolean) {
        repeat(1_000) {
            if (done()) return
            Thread.sleep(10)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1))
        }
        error("never: $what")
    }

    private fun <T : Any> read(read: (PlayerActivity) -> T): T {
        var value: T? = null
        scenario!!.onActivity { value = read(it) }
        return value!!
    }

    private fun view(activity: PlayerActivity): PlayerView = generateSequence(listOf<View>(activity.window.decorView)) { level ->
        level.flatMap { (it as? ViewGroup)?.children?.toList().orEmpty() }.takeIf { it.isNotEmpty() }
    }.flatten().filterIsInstance<PlayerView>().first()

    private fun player(): Player = read { view(it).player!! }

    private val film get() = PlayRequest(title = "Orbit", urls = listOf(server.url("/film.wav").toString()), isLive = false)

    private fun open(request: PlayRequest) {
        scenario = ActivityScenario.launch(PlayerActivity.intent(app, film.copy(title = "Before")))
        play(request)
    }

    private fun play(request: PlayRequest) {
        scenario!!.onActivity {
            it.renderersForTests = renderers
            asked.clear()
            it.switchTo(request)
        }
        waitFor("${request.title} plays") { player().isPlaying }
    }

    private fun pauseForLong() {
        scenario!!.onActivity {
            val exoPlayer = view(it).player as ExoPlayer
            exoPlayer.pause()
            // Its own thread has paused before the clock moves: those minutes would count as played.
            exoPlayer.createMessage { _, _ -> }.send().blockUntilDelivered()
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(OndoRepository.IDLE_PLAYER_MS + 1_000))
        assertEquals("rests", Player.STATE_IDLE, player().playbackState)
        // Its loading threads give the last blocks back a moment later.
        waitFor("no block is kept") { read { it.bufferRoom.sample(); it.bufferRoom.allocator.run { totalBytesAllocated + unusedBytesAllocated } } == 0 }
        asked.clear()
    }

    private fun press(key: Int) = scenario!!.onActivity {
        it.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
        it.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
    }

    private fun shutter(activity: PlayerActivity): View = view(activity).findViewById(androidx.media3.ui.R.id.exo_shutter)

    private fun pictureDrawn() {
        renderers.pictures.onRenderedFirstFrame(Any(), 0)
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** The film's last picture stays while it rests, until the next one is drawn; another title never shows it. */
    @Test
    fun theLastPictureStaysForTheFilmOnly() {
        val film = film.copy(urls = listOf(server.url("/film.mkv").toString()))
        open(film)
        scenario!!.onActivity { shutter(it).visibility = View.INVISIBLE }
        pauseForLong()
        assertEquals("still there", View.INVISIBLE, read { shutter(it).visibility })
        press(KeyEvent.KEYCODE_MEDIA_PLAY)
        waitFor("it plays again") { player().isPlaying }
        assertEquals(View.INVISIBLE, read { shutter(it).visibility })
        pictureDrawn()
        assertFalse("the new pictures' turn", read { ReflectionHelpers.getField(view(it), "keepContentOnPlayerReset") })

        // Again, and the next title before any picture: not the old film's.
        scenario!!.onActivity { shutter(it).visibility = View.INVISIBLE }
        pauseForLong()
        scenario!!.onActivity { view(it).player!!.play() }
        scenario!!.onActivity { it.switchTo(film.copy(title = "Quiet Harbor")) }
        assertEquals("black", View.VISIBLE, read { shutter(it).visibility })
        assertFalse(read { ReflectionHelpers.getField(view(it), "keepContentOnPlayerReset") })
    }

    @Test
    fun theFilmOpensAgainOnceWhereItWas() {
        for (key in listOf(KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)) {
            if (scenario == null) open(film) else play(film)
            scenario!!.onActivity { view(it).player!!.seekTo(20_000) }
            waitFor("the seek") { player().isPlaying && player().currentPosition >= 20_000 }
            pauseForLong()
            val at = player().currentPosition
            press(key)
            waitFor("it plays again") { player().isPlaying }
            assertTrue("from $at: ${player().currentPosition}", player().currentPosition in at..at + 5_000)
            assertEquals("opened once, then moved to its place", true, asked.size in 1..2 && asked.all { it == "/film.wav" })
            assertTrue("the refreshes stop", app.repository.playerOpenNow.value)
        }
    }

    /** A channel with an archive goes on from there: the live address is not opened first (one connection is allowed). */
    @Test
    fun aChannelWithAnArchiveOpensTheArchiveAlone() {
        val request = requireNotNull(app.repository.playRequest(app.repository.state.value.content.channels[0]))
        for (key in listOf(KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)) {
            if (scenario == null) open(request) else play(request)
            assertFalse("no window to seek in", player().isCurrentMediaItemSeekable)
            pauseForLong()
            // The wall clock does not follow the test's.
            scenario!!.onActivity { ReflectionHelpers.setField(it, "livePausedAt", System.currentTimeMillis() - OndoRepository.IDLE_PLAYER_MS) }
            press(key)
            waitFor("the archive plays") { player().isPlaying && asked.any { "utc=" in it } }
            assertEquals("$asked", 1, asked.size)
        }
    }

    /** Without an archive, the channel as it is on air. */
    @Test
    fun aChannelWithoutAnArchiveOpensLiveAgain() {
        open(requireNotNull(app.repository.playRequest(app.repository.state.value.content.channels[1])))
        pauseForLong()
        scenario!!.onActivity { ReflectionHelpers.setField(it, "livePausedAt", System.currentTimeMillis() - OndoRepository.IDLE_PLAYER_MS) }
        press(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        waitFor("it plays again") { player().isPlaying }
        assertEquals("$asked", 1, asked.size)
    }

    /** A subtitle downloaded while it rests opens nothing: Play does, with it. */
    @Test
    fun aSubtitleChosenWhileItRestsOpensNothing() {
        open(film)
        pauseForLong()
        val file = java.io.File(app.cacheDir, "a.srt").apply { writeText("1\n00:00:01,000 --> 00:00:50,000\nHarbor\n") }
        scenario!!.onActivity { it.loadSubtitle(null, com.markedoe.ondo.data.ChosenSubtitle(file.path, "en", "srt", "Service")) }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(30))
        assertEquals(Player.STATE_IDLE, player().playbackState)
        assertEquals("$asked", 0, asked.size)
        press(KeyEvent.KEYCODE_MEDIA_PLAY)
        waitFor("it plays again") { player().isPlaying }
        assertEquals("with the subtitle", 1, player().currentMediaItem!!.localConfiguration!!.subtitleConfigurations.size)
    }

    /** Another source chosen while it rests opens alone: not the one before first. */
    @Test
    fun anotherSourceChosenWhileItRestsOpensAlone() {
        open(film)
        val other = PlaySource("b", "HD · French", listOf(server.url("/other.wav").toString()), com.markedoe.ondo.core.playback.AlternateSource.Kind.QUALITY)
        val switching = read { ReflectionHelpers.getField<SourceSwitching>(it, "switching") }
        scenario!!.onActivity { switching.known(PlaySource("a", "Full HD · French", film.urls), listOf(other)) }
        pauseForLong()
        scenario!!.onActivity { switching.choose(other) }
        waitFor("it plays") { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20)); player().isPlaying }
        assertEquals("$asked", setOf("/other.wav"), asked.toSet())
    }

    /** Refused as it opens again: recovery takes it from there, and the film plays once the provider agrees. */
    @Test
    fun aRefusalAsItOpensAgainIsRecoveredFrom() {
        open(film)
        pauseForLong()
        refused = true
        press(KeyEvent.KEYCODE_MEDIA_PLAY)
        waitFor("refused") { asked.isNotEmpty() }
        refused = false
        repeat(120) {
            Thread.sleep(5)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        }
        waitFor("it plays") { player().isPlaying }
    }

    /** The next title after a resume, and after a rest without one: its own player, that plays. */
    @Test
    fun theNextTitlePlaysAfterwards() {
        open(film)
        pauseForLong()
        val before = player()
        play(film.copy(title = "Quiet Harbor"))
        assertNotSame(before, player())
        pauseForLong()
        press(KeyEvent.KEYCODE_MEDIA_PLAY)
        waitFor("it plays again") { player().isPlaying }
        play(film.copy(title = "Northern Lights"))
    }

    /** Back from Home while it rests: the picture went with the screen, the controls show, and nothing opens by itself. */
    @Test
    fun theControlsShowOnComingBack() {
        open(film)
        pauseForLong()
        scenario!!.onActivity { it.controls.hide() }
        scenario!!.moveToState(Lifecycle.State.CREATED)
        scenario!!.moveToState(Lifecycle.State.RESUMED)
        assertTrue(read { it.controls.shown })
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(60))
        assertTrue("until the viewer chooses", read { it.controls.shown })
        assertEquals(0, asked.size)
        press(KeyEvent.KEYCODE_MEDIA_PLAY)
        waitFor("it plays again") { player().isPlaying }
    }
}
