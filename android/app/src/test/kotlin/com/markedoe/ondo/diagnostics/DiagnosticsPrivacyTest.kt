package com.markedoe.ondo.diagnostics

import android.net.NetworkCapabilities
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.core.library.FilmVersions
import com.markedoe.ondo.core.library.SeriesVersions
import com.markedoe.ondo.core.model.ContentType
import com.markedoe.ondo.core.model.MediaCategory
import com.markedoe.ondo.core.model.Movie
import com.markedoe.ondo.core.model.PlaylistContent
import com.markedoe.ondo.core.net.HttpClient
import com.markedoe.ondo.core.playback.AlternateSource
import com.markedoe.ondo.core.playback.RecoveryFault
import com.markedoe.ondo.core.sync.SyncKey
import com.markedoe.ondo.data.AppSettings
import com.markedoe.ondo.data.OndoRepository
import com.markedoe.ondo.data.OndoState
import com.markedoe.ondo.data.SavedPlaylist
import com.markedoe.ondo.player.LiveRecovery
import com.markedoe.ondo.player.PlayRequest
import com.markedoe.ondo.player.PlaySource
import com.markedoe.ondo.player.PlaybackMatch
import com.markedoe.ondo.player.PlayerDiagnostics
import com.markedoe.ondo.player.RecoveryDriver
import com.markedoe.ondo.player.SourceSwitching
import com.markedoe.ondo.player.StreamLoadErrorPolicy
import com.markedoe.ondo.ui.tv.FocusMemory
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities

/**
 * Live diagnostics sends titles, categories and what is watched, never the login or an address (docs/DIAGNOSTICS.md): an
 * Xtream address, its host, username, password and query, pushed through every kind of event the app makes, in titles
 * too, appear nowhere in the batches sent. A stream is named by its salted hash, scheme and extension only.
 */
@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class DiagnosticsPrivacyTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    private val host = "panel.example.com"
    private val username = "diaguser"
    private val password = "pw-example-31"
    private val query = "qs-example-77"
    private val title = "Night Harbor Special"
    private val url = "http://$host:8080/live/$username/$password/4242.ts?token=$query"

    /** A title in which the provider put what it must not say. */
    private val badTitle = "$title ($username) $host $password $url"
    private val forbidden = listOf(url, host, username, password, query, "/live/", "STORAGE-ID")

    private val request = PlayRequest(title = badTitle, subtitle = badTitle, urls = listOf(url), isLive = false, progressKey = "p|SERIES|77|$title", reserveStorage = "STORAGE-ID")

    private fun eventTime() = AnalyticsListener.EventTime(0, Timeline.EMPTY, 0, null, 0, Timeline.EMPTY, 0, null, 0, 0)

    private val spec = DataSpec(Uri.parse(url))

    /** An error whose every message and cause carries the address and the login. */
    private fun ioError(): IOException = HttpDataSource.InvalidResponseCodeException(
        403, "Forbidden $url", IOException("connect to $url as $username:$password"), mapOf("Location" to listOf(url)), spec, url.toByteArray(),
    )

    /** A format whose id and label are the provider's (an address, a title). */
    private fun format(mime: String) = Format.Builder()
        .setId(url)
        .setLabel(title)
        .setSampleMimeType(mime)
        .setContainerMimeType(MimeTypes.VIDEO_MP2T)
        .setCodecs("avc1.64001F")
        .setAverageBitrate(4_000_000)
        .setPeakBitrate(6_000_000)
        .setWidth(1920)
        .setHeight(1080)
        .setFrameRate(25f)
        .setLanguage("fr")
        .build()

    @Test
    fun noAddressOrLoginInAnyEvent() = runTest {
        val sent = mutableListOf<String>()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val session = DiagnosticsSession(
            code = "ABCD2345",
            anonymizer = Anonymizer("test-salt"),
            clock = { testScheduler.currentTime },
            dispatcher = dispatcher,
            send = { batch ->
                sent += batch
                RelayAnswer.SENT
            },
            memory = DeviceFacts::memory,
        ).start()
        val state = OndoState(
            settings = AppSettings(activePlaylistId = "p", reserveStorage = "STORAGE-ID"),
            playlists = listOf(SavedPlaylist("p", "$title of $username", "http://$host:8080", username, password)),
            content = PlaylistContent(
                movies = listOf("(2019) MULTI $badTitle", "(2019)", "(2019) 4K", "", "S01E02").mapIndexed { index, end ->
                    Movie(id = "x$index", name = "Quiet Harbor $end".trim(), categoryId = "1", streamUrl = url)
                },
                movieCategories = listOf(MediaCategory("1", "FR - $badTitle", ContentType.MOVIE)),
            ),
        )
        Diag.begin(session)
        Diag.secrets = { secretsOf(state) }
        session.event(DiagEvent.SESSION_START, *DeviceFacts.about(ApplicationProvider.getApplicationContext()))

        // The network's changes.
        val network = DeviceFacts.networkCallback(session)
        val anyNetwork = ShadowNetwork.newInstance(1)
        network.onAvailable(anyNetwork)
        network.onCapabilitiesChanged(anyNetwork, ShadowNetworkCapabilities.newInstance())
        network.onLost(anyNetwork)

        // The app's speed: each of its recorders, given the address, the login and the title where it is given anything.
        Diag.launchMark("ready", 400, null)
        val refresh = RefreshRecord.start("playlist", "viewer", playing = false)!!
        val failing = refresh.http(object : HttpClient {
            override suspend fun get(url: String, headers: Map<String, String>): ByteArray = throw ioError()
        })
        val refused = runCatching { failing.get(url) }.exceptionOrNull()
        refresh.loaded(PlaylistContent(movies = listOf(Movie(id = "m1", name = title, categoryId = "1", streamUrl = url))))
        refresh.end("failed", refused)
        val longAgo = System.nanoTime() - 2_000_000_000L
        Diag.built("home", longAgo, atLaunch = true)
        Diag.stored("titles", longAgo, "read")
        Diag.metadataAsked(longAgo, failed = true)
        Diag.images.loaded(coil3.decode.DataSource.NETWORK, 80)
        Diag.event(DiagEvent.SYNC, "role" to Word("client"), "worked" to true)
        DeviceFacts.trimMemory(15)
        DeviceFacts.heat(session, 2)
        PageWatch("MovieDetail") { testScheduler.currentTime }.apply {
            title = badTitle
            opened()
            checkStuck()
            drawn()
            closed()
        }
        FrameStats(session, { "Home" }, 60f).apply {
            key(android.view.KeyEvent.KEYCODE_DPAD_DOWN, 0, 1_000_000)
            frame(2_000_000, 400_000_000, 398_000_000, 300_000_000, 0)
            send()
        }
        MainThreadWatch(session).stalled(400, listOf(Thread.currentThread().stackTrace))
        FocusMemory().dropped()
        Diag.event(DiagEvent.ROWS, "rows" to listOf(listOf(Title(badTitle), Word("shown"), 3)))
        Diag.event(DiagEvent.SCREEN_MODE, "filmRate" to 24.0, "source" to Word("pictures"), "beforeHz" to 60f, "askedHz" to 24f, "obtainedHz" to 24f, "tookMs" to 900L)
        Diag.event(DiagEvent.SEARCH, "query" to Title(badTitle), "movies" to 1)
        ContentReport(session).send(state, FilmVersions.of(state.content.movies), SeriesVersions.none(), emptyMap())
        val playing = request.copy(progressKey = "p|MOVIE|x0|")
        val sound = Tracks(listOf(Tracks.Group(TrackGroup("a", format(MimeTypes.AUDIO_AAC)), false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(true))))
        session.event(DiagEvent.PLAYBACK_MATCH, *PlaybackMatch.of(state, playing, sound, "stream", switched = false))
        LiveRecovery().also { it.diagnostics = session }.failed(nextAddress = true)

        // The player's listener, through each of its events.
        val player = PlayerDiagnostics(session) { testScheduler.currentTime }
        val time = eventTime()
        val exoPlayer = ExoPlayer.Builder(ApplicationProvider.getApplicationContext()).build()
        player.attach(exoPlayer)
        player.opened(request, 0, url, 1_000)
        player.statsLine(Player.STATE_READY, true, 1_000, 31_000, true)
        for (loss in com.markedoe.ondo.player.ReadAhead.CardLoss.entries + null) {
            player.reserve = com.markedoe.ondo.player.ReadAhead.State(
                0, 0, 0, 1, 0, 0, 0, 0, 0, connected = true, complete = false, filmBytesPerSecond = null,
                card = com.markedoe.ondo.player.ReadAhead.State.Card(loss == null, 64L shl 20, 128L shl 20, 180, loss),
            )
            player.statsLine(Player.STATE_READY, true, 1_000, 31_000, true)
        }
        player.onPlaybackStateChanged(time, Player.STATE_BUFFERING)
        player.onIsLoadingChanged(time, true)
        player.onIsLoadingChanged(time, false)
        player.onPlaybackStateChanged(time, Player.STATE_READY)
        player.onPlayWhenReadyChanged(time, true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        player.onIsPlayingChanged(time, true)
        player.onPlaybackSuppressionReasonChanged(time, Player.PLAYBACK_SUPPRESSION_REASON_NONE)
        player.onRenderedFirstFrame(time, Any(), 0)
        player.onVideoSizeChanged(time, VideoSize(1920, 1080))
        player.onDroppedVideoFrames(time, 12, 1_000)
        player.onAudioUnderrun(time, 1024, 20, 30)
        player.onBandwidthEstimate(time, 100, 1_000, 8_000_000)
        player.onVideoInputFormatChanged(time, format(MimeTypes.VIDEO_H264), null)
        player.onAudioInputFormatChanged(time, format(MimeTypes.AUDIO_AAC), null)
        player.onVideoDecoderInitialized(time, "c2.android.avc.decoder", 0, 12)
        player.onAudioDecoderInitialized(time, "$username:$password@$host", 0, 3)
        player.onDownstreamFormatChanged(time, MediaLoadData(C.DATA_TYPE_MEDIA, C.TRACK_TYPE_VIDEO, format(MimeTypes.VIDEO_H264), C.SELECTION_REASON_ADAPTIVE, null, 0, 1_000))
        player.onTracksChanged(time, Tracks(listOf(Tracks.Group(TrackGroup(title, format(MimeTypes.VIDEO_H264)), false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(true)))))
        player.onLoadError(time, LoadEventInfo(1, spec, 0), MediaLoadData(C.DATA_TYPE_MEDIA), ioError(), false)
        player.onPlayerError(time, PlaybackException("Source error at $url", ioError(), PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS))
        player.onPositionDiscontinuity(
            time,
            Player.PositionInfo(url, 0, null, title, 0, 0, 0, 0, 0),
            Player.PositionInfo(url, 0, null, title, 0, 5_000, 5_000, 0, 0),
            Player.DISCONTINUITY_REASON_SEEK,
        )
        player.onPlaybackStateChanged(time, Player.STATE_READY)
        player.subtitleSync(-500, kept = false, downloaded = true)

        // The load error policy's answers.
        StreamLoadErrorPolicy(session).getRetryDelayMsFor(LoadErrorHandlingPolicy.LoadErrorInfo(LoadEventInfo(1, spec, 0), MediaLoadData(C.DATA_TYPE_MEDIA), ioError(), 1))
        StreamLoadErrorPolicy(session).getRetryDelayMsFor(LoadErrorHandlingPolicy.LoadErrorInfo(LoadEventInfo(1, spec, 0), MediaLoadData(C.DATA_TYPE_MEDIA), IOException("reset by $host"), 1))

        // A redirected live playlist, refused where it was led to.
        val refusing = object : androidx.media3.datasource.DataSource {
            var opened = 0
            override fun open(dataSpec: DataSpec): Long {
                if (++opened == 2) throw androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException(406, "no $host", null, emptyMap(), dataSpec, ByteArray(0))
                return 0
            }
            override fun getUri(): Uri = Uri.parse("http://$host/edge/$opened/1.m3u8?token=secret")
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int = C.RESULT_END_OF_INPUT
            override fun addTransferListener(transferListener: androidx.media3.datasource.TransferListener) = Unit
            override fun close() = Unit
        }
        com.markedoe.ondo.player.RedirectedPlaylists({ refusing }, session).createDataSource().run {
            open(spec)
            open(DataSpec(requireNotNull(uri)))
        }

        // The reserve of a film: a cut not seen, then a provider too slow for it.
        com.markedoe.ondo.player.ReadAheadWatch(session) {}.run {
            fun moment(second: Long) = com.markedoe.ondo.player.ReadAhead.State(
                aheadBytes = 0, aheadMs = 0, memoryBytes = 0, requests = 2, hiddenCuts = 1, shownCuts = 0, lastWaitMs = 900,
                receivedBytes = second * 1_000, readingMs = second * 1_000, connected = true, complete = false, filmBytesPerSecond = 1_000_000,
                card = com.markedoe.ondo.player.ReadAhead.State.Card(used = second < 9, 64L shl 20, 128L shl 20, 180, com.markedoe.ondo.player.ReadAhead.CardLoss.EJECTED.takeIf { second >= 9 }),
            )
            for (second in 0L..40) sample(second * 1_000, moment(second), 0)
        }

        // A player stuck with its buffer full.
        androidx.media3.exoplayer.ExoPlayer.Builder(ApplicationProvider.getApplicationContext()).build().run {
            com.markedoe.ondo.player.StuckSamples.tell(session, this, com.markedoe.ondo.player.StuckPlayer.Verdict.STUCK)
            com.markedoe.ondo.player.BufferDiagnostics.collected(session, this, com.markedoe.ondo.player.BlockingCollection(2_950, 364L shl 20, 279L shl 20), com.markedoe.ondo.player.BufferRoom())
            com.markedoe.ondo.player.BufferDiagnostics.full(session, this, com.markedoe.ondo.player.HeapReading(370L shl 20, 384L shl 20), com.markedoe.ondo.player.BufferRoom())
            release()
        }

        // A film whose sound starts late.
        com.markedoe.ondo.player.LateSound { session }.tell(10_800_000, atStart = true, silentUs = 10_800_000, jumpedUs = 0)
        com.markedoe.ondo.player.tellStaleCount(session)

        // Recovery's decisions, steps, retries and watchdog, on its own scope.
        val recoveryScope = TestScope(dispatcher)
        val driver = RecoveryDriver(recoveryScope, { testScheduler.currentTime }, NoHost, diagnostics = session)
        driver.opened(0)
        driver.error(RecoveryFault.HTTP_BUSY, 1.0)
        recoveryScope.advanceTimeBy(5_000)
        driver.network(false)
        driver.network(true)
        driver.cancel()
        // A stream opened that never plays: the watchdog fires.
        val watched = RecoveryDriver(recoveryScope, { testScheduler.currentTime }, NoHost, diagnostics = session)
        watched.opened(0)
        repeat(80) {
            watched.sample(0, 0, wantsToPlay = true)
            recoveryScope.advanceTimeBy(500)
        }
        recoveryScope.runCurrent()
        watched.cancel()

        // The changes of source and their question: by kind, never by label.
        val switching = SourceSwitching(host = object : SourceSwitching.Host {
            override fun positionMs() = 0L
            override fun play(source: PlaySource, positionMs: Long) = Unit
            override fun note(text: String) = Unit
        })
        switching.diagnostics = session
        switching.known(
            PlaySource("m-1", title, listOf(url)),
            listOf(PlaySource("m-2", "$title HD", listOf(url), AlternateSource.Kind.QUALITY), PlaySource("m-4", "$title 4K", listOf(url), AlternateSource.Kind.SAME_VERSION)),
        )
        switching.offer()
        switching.keepTrying()
        switching.offer()
        switching.accept()
        switching.back()
        switching.choose(PlaySource("m-3", "$title ($username)", listOf(url), AlternateSource.Kind.LANGUAGE))
        switching.back()

        // And any part of the app that would pass them as they are, in any event.
        for (type in DiagEvent.entries) {
            session.event(type, "text" to url, "host" to host, "user" to username, "password" to password, "title" to Title(badTitle), "list" to listOf(url, host), "map" to mapOf(url to host))
        }

        advanceTimeBy(DiagnosticsSession.BATCH_PERIOD_MS * 3)
        runCurrent()
        session.stop()
        Diag.forget()
        exoPlayer.release()

        // The viewer's report of a playback problem: a session of its own, without a code.
        Diag.secrets = { secretsOf(state) }
        val live = LiveDiagnostics(
            "https://relay.example.com",
            { _, _ -> RelayClaim(ClaimAnswer.UNREACHABLE) },
            { _, _, _, batch ->
                sent += batch
                RelayAnswer.SENT
            },
            clock = { testScheduler.currentTime },
            dispatcher = dispatcher,
            openSession = { RelayClaim(ClaimAnswer.ACCEPTED, "JKMN2345", "token-example") },
        )
        live.report("positionMs" to 1_000L, "state" to Word("READY"), "shown" to Word("player"), "text" to url)
        live.turnOff()
        Diag.forget()

        // The queue's losses and the relay's refusals, from a session with a small queue and a relay that refuses once.
        var refuseOnce = true
        val small = DiagnosticsSession("EFGH2345", Anonymizer("test-salt"), { testScheduler.currentTime }, dispatcher, { batch ->
            if (refuseOnce) {
                refuseOnce = false
                RelayAnswer.TOO_LARGE
            } else {
                sent += batch
                RelayAnswer.SENT
            }
        }, capacity = 3)
        small.playing(listOf(url))
        repeat(5) { small.event(DiagEvent.STATS, "title" to Title(badTitle)) }
        repeat(3) { small.flush() }
        small.stop()

        val all = sent.joinToString("\n")
        assertTrue("batches were sent", sent.isNotEmpty())
        assertTrue("titles are sent", all.contains(title) && all.contains("Quiet Harbor (2019) 4K"))
        // Every kind of event the app makes, made by the part of the app that makes it, is in the batches.
        val made = sent.flatMap { batch -> Json.parseToJsonElement(batch).jsonObject["events"]!!.jsonArray }
            // Not those of the loop above, the only ones with a "password" ("text" is also playback.match's subtitle tracks).
            .filter { it.jsonObject["password"] == null }
            .map { it.jsonObject["type"]!!.jsonPrimitive.content }
            .toSet()
        for (type in DiagEvent.entries) assertTrue("${type.wire} is made and sent", type.wire in made)
        for (secret in forbidden) assertFalse("\"$secret\" leaves the device", all.contains(secret, ignoreCase = true))
        // The stream is still named: a hash, its scheme and its extension.
        assertTrue(all.contains("\"scheme\":\"http\""))
        assertTrue(all.contains("\"ext\":\"ts\""))
        assertTrue("the error's code name and cause classes are kept", all.contains("ERROR_CODE_IO_BAD_HTTP_STATUS") && all.contains("InvalidResponseCodeException"))
        assertTrue("the HTTP status is kept", all.contains("\"http\":403"))
        assertTrue("a MIME type is kept", all.contains("video/avc"))
    }

    /** What was kept before a report names its streams and hides their logins as what comes after it. */
    @Test
    fun whatWasKeptBeforeAReportSaysNoLoginEither() = runTest {
        val record = PlaybackRecord({ testScheduler.currentTime })
        val player = PlayerDiagnostics(record) { testScheduler.currentTime }
        player.opened(request, 0, url, 1_000)
        player.onLoadError(eventTime(), LoadEventInfo(1, spec, 0), MediaLoadData(C.DATA_TYPE_MEDIA), ioError(), false)
        val sent = mutableListOf<String>()
        val session = DiagnosticsSession("ABCD2345", record.names, { testScheduler.currentTime }, StandardTestDispatcher(testScheduler), { batch ->
            sent += batch
            RelayAnswer.SENT
        })
        record.begin(session, emptyList())
        session.flush()
        session.stop()
        val all = sent.single()
        assertTrue(all, all.contains(title) && all.contains("\"type\":\"load.error\""))
        for (secret in forbidden) assertFalse("\"$secret\" leaves the device", all.contains(secret, ignoreCase = true))
    }

    /** It was sent as `type`, which is the event's own name: the relay never had it. */
    @Test
    fun theNetworksKindIsSent() {
        val sent = mutableListOf<String>()
        val sink = object : DiagnosticsSink {
            override val isOn = true

            override fun event(type: DiagEvent, vararg fields: Pair<String, Any?>) {
                sent += DiagnosticsJson.event(DiagnosticsEvent(0, type, fields)).toString()
            }
        }
        val wifi = ShadowNetworkCapabilities.newInstance()
        shadowOf(wifi).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        DeviceFacts.networkCallback(sink).onCapabilitiesChanged(ShadowNetwork.newInstance(1), wifi)
        val event = Json.parseToJsonElement(sent.single()).jsonObject
        assertEquals("network.capabilities", event["type"]!!.jsonPrimitive.content)
        assertEquals("wifi", event["network"]!!.jsonPrimitive.content)
    }

    @Test
    fun aStreamIsNamedTheSameWayWithinAnInstallationOnly() {
        val one = Anonymizer("salt-one")
        assertTrue(one.stream(url) == one.stream(url))
        assertFalse(one.stream(url)!!["id"] == Anonymizer("salt-two").stream(url)!!["id"])
        assertTrue(one.stream("rtsp://$host/cam")!!["ext"] == null)
        assertFalse(one.stream(url).toString().contains(host))
    }

    /** A title keeps its own signs; an address, a login or an e-mail in it does not leave. */
    @Test
    fun aTitleIsSentWithoutWhatItMustNotSay() {
        for (kept in listOf("Copper Valley: Night / Day?", "Quiet Harbor (2019) 4K", "FR| Films & Séries", "Night @ Sea 100%", "S.W.A.T", "[FR] #1")) {
            assertEquals(kept, DiagnosticsJson.title(kept))
        }
        for (private in listOf("http://tv.example.com/a", "www.example.com", "viewer@example.com", "tv.example.com/live/a", "user: diaguser", "password=pw-example-31", "code: example7", "mot de passe : example7", "login diaguser pass example7", "203.0.113.5:8080")) {
            val sent = DiagnosticsJson.title("Harbor $private")
            assertTrue(sent, sent.startsWith("Harbor ") && DiagnosticsJson.MASK in sent && "example" !in sent && username !in sent && "203.0" !in sent)
        }
        // A login where the title is cut: masked first, no part of it left.
        assertEquals("Harbor ••…", DiagnosticsJson.title("Harbor $username", listOf(username), max = 9))
    }

    /** A panel's domain does not leave either, however much of its host a name says; nor does the streams' own host. */
    @Test
    fun aPanelsDomainNeverLeaves() {
        val state = OndoState(
            playlists = listOf(
                // Added without a name: the app calls it by its host, without "www.".
                SavedPlaylist("p", OndoRepository.hostName("http://www.panel-one.tv/"), "http://www.panel-one.tv/list/films/get.php"),
                SavedPlaylist("q", "Second", "http://line.panel-two.co.uk:8080", username, password),
            ),
            content = PlaylistContent(movies = listOf(Movie(id = "1", name = "Harbor", categoryId = "1", streamUrl = "http://cdn7.panel-three.net:80/a/1.mkv"))),
            storedKeys = listOf(SyncKey(SyncKey.ADDIC7ED, SyncKey.OFF, 0), SyncKey(SyncKey.TMDB, "key-example-55", 0)),
        )
        val hosts = CatalogueHosts()
        val names = state.playlists.map { it.name } +
            listOf("## PANEL-ONE.TV ##", "VIP|Panel-Two.co.uk|", "PANEL-THREE.NET 4K", "x cdn9.panel-three.net", "panel-three.net.fr", "key-example-55")
        val fields = names.mapIndexed { index, name -> "n$index" to Title("Harbor $name") } + ("text" to "Harbor panel-three.net")
        val batch = DiagnosticsJson.batch(listOf(DiagnosticsEvent(0, DiagEvent.ROWS, fields.toTypedArray())), secretsOf(state), hosts.of(state.content))
        for (secret in listOf("panel-one", "panel-two", "panel-three", "key-example")) assertFalse("$secret in $batch", batch.contains(secret, ignoreCase = true))
        // Another catalogue: what waits from the one before is still masked.
        assertTrue("panel-three.net" in hosts.of(PlaylistContent.EMPTY))
        assertFalse("co.uk is no one's", "co.uk" in secretsOf(state))
        // What is no secret stays as it is.
        for (kept in listOf("Official Films", "Mr.Harbor S.W.A.T")) assertEquals(kept, DiagnosticsJson.title(kept, secretsOf(state), hosts = hosts.of(state.content)))
    }

    /** A title made of the app's own words masks them only in free text: states and kinds are sent as they are. */
    @Test
    fun aTitleLikeAStateMasksOnlyFreeText() {
        val secrets = listOf("Ready", "video")
        val event = DiagnosticsEvent(0, DiagEvent.PLAYER_STATE, arrayOf("state" to Word("READY"), "track" to Word("video"), "kind" to AlternateSource.Kind.QUALITY, "text" to "Ready video"))
        val json = DiagnosticsJson.event(event, secrets).toString()
        assertTrue(json, json.contains("\"state\":\"READY\"") && json.contains("\"track\":\"video\"") && json.contains("\"kind\":\"QUALITY\""))
        assertTrue(json, json.contains("\"text\":\"${DiagnosticsJson.MASK} ${DiagnosticsJson.MASK}\""))
        assertTrue(json, json.contains("\"type\":\"player.state\""))
    }

    /** The stream's own strings are sent only when they are what they say they are. */
    @Test
    fun aStreamsLanguageAndCodecsAreKeptOnlyWhenTheyLookLikeThem() {
        assertEquals("pt-BR", StreamWords.language("pt-BR"))
        assertEquals("fra", StreamWords.language("fra"))
        assertEquals(null, StreamWords.language("Night Harbor"))
        assertEquals(null, StreamWords.language("$host"))
        assertEquals("mp4a.40.2, avc1.4d401f", StreamWords.codecs("mp4a.40.2, avc1.4d401f"))
        assertEquals(null, StreamWords.codecs("avc1 $title"))
        assertEquals(null, StreamWords.codecs("$username:$password"))
        assertEquals("video/avc", StreamWords.mime("video/avc"))
        assertEquals(null, StreamWords.mime("video/avc?$query"))
        assertEquals(null, StreamWords.decoder("decoder for $url"))
    }

    /** A host that does nothing: only the driver's decisions are looked at. */
    private object NoHost : RecoveryDriver.Host {
        override fun close() = Unit
        override fun open(positionMs: Long) = Unit
        override fun prepareAgain() = Unit
        override fun rebuild(positionMs: Long) = Unit
        override fun finished() = Unit
        override fun gaveUp(fault: RecoveryFault) = Unit
        override fun sourceSuspect() = Unit
        override fun playedWell() = Unit
        override fun note(text: String) = Unit
    }
}
