package com.markedoe.ondo.player

import com.markedoe.ondo.core.library.CatalogueMatcher
import android.annotation.SuppressLint
import android.app.PictureInPictureParams
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Rational
import android.view.Display
import android.view.KeyEvent
import android.view.Surface
import android.view.SurfaceView
import android.view.ViewGroup
import android.view.accessibility.CaptioningManager
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.OptIn
import androidx.annotation.VisibleForTesting
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaLibraryInfo
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.DecoderCounters
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.extractor.metadata.Chapter
import androidx.media3.session.MediaSession
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import com.markedoe.ondo.BuildConfig
import com.markedoe.ondo.OndoApplication
import com.markedoe.ondo.diagnostics.DeviceFacts
import com.markedoe.ondo.diagnostics.Diag
import com.markedoe.ondo.diagnostics.DiagEvent
import com.markedoe.ondo.diagnostics.DiagnosticsSink
import com.markedoe.ondo.diagnostics.UiRecorder
import com.markedoe.ondo.diagnostics.Word
import com.markedoe.ondo.ui.components.LiveDiagnosticsIndicator
import com.markedoe.ondo.R
import com.markedoe.ondo.bootCount
import com.markedoe.ondo.core.library.ChannelZapping
import com.markedoe.ondo.core.model.Channel
import com.markedoe.ondo.core.model.Episode
import com.markedoe.ondo.core.model.Series
import com.markedoe.ondo.core.net.DEFAULT_IPTV_USER_AGENT
import com.markedoe.ondo.core.library.SharedResume
import com.markedoe.ondo.core.playback.CreditsChapter
import com.markedoe.ondo.core.playback.MediaChapter
import com.markedoe.ondo.core.playback.MediaFormat
import com.markedoe.ondo.core.playback.PlaybackBuffer
import com.markedoe.ondo.core.playback.PlaybackHealth
import com.markedoe.ondo.core.playback.PlaybackRecovery
import com.markedoe.ondo.core.playback.RecoveryFault
import com.markedoe.ondo.core.playback.PlaybackSample
import com.markedoe.ondo.core.playback.ProblemReport
import com.markedoe.ondo.core.playback.SubtitleOffsets
import com.markedoe.ondo.core.playback.TitleTracks
import com.markedoe.ondo.core.playback.TrackDefaults
import com.markedoe.ondo.core.playback.TrackMemory
import com.markedoe.ondo.data.ItemKind
import com.markedoe.ondo.data.OndoState
import com.markedoe.ondo.data.PlayingNow
import com.markedoe.ondo.data.SubtitleSize
import com.markedoe.ondo.data.VideoScale
import com.markedoe.ondo.playingNowFile
import com.markedoe.ondo.versionWords
import com.markedoe.ondo.ui.UiMappers
import com.markedoe.ondo.ui.theme.OndoTheme
import com.markedoe.ondo.ui.tv.OndoTvTheme
import com.markedoe.ondo.ui.tv.TvSafeArea
import com.markedoe.ondo.ui.tv.isTelevision
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json

/**
 * Full-screen player (Media3 / ExoPlayer): HLS, MPEG-TS, MP4, MKV; fallback addresses, resume position,
 * Picture-in-Picture (entered when the user leaves while a video plays), media session (headset and remote
 * buttons). Progress is saved every 10 s. More, Stream Statistics shows what arrives and the freezes, explained
 * ([PlaybackHealth], sampled twice a second); More, Report a Problem… shows a report of the playback ([PlaybackReporter]).
 * The controls are the player's own ([PlayerControls]): drawn for the remote on a TV ([TvPlayerOverlay]), for touch on
 * a phone or a tablet ([PhonePlayerOverlay], with gestures); Media3's view only shows the video, the subtitles and the
 * spinner.
 */
@OptIn(UnstableApi::class)
class PlayerActivity : ComponentActivity() {
    /** The player of what plays now (a new one for each channel): the controls follow it. */
    private var player: ExoPlayer? by mutableStateOf(null)
    private var session: MediaSession? = null

    /** What this player holds the refreshes by (`OndoRepository.playerOpened`): not another one's, opened before it is destroyed. */
    private val holder = Any()
    private val requestState = mutableStateOf<PlayRequest?>(null)
    private var request: PlayRequest
        get() = requireNotNull(requestState.value)
        set(value) {
            requestState.value = value
        }
    private var urlIndex = 0
    private var errorMessage by mutableStateOf<String?>(null)
    @VisibleForTesting
    internal val liveRecovery = LiveRecovery()

    /**
     * What a film or an episode does when it stops (docs/PLAYBACK-RECOVERY.md): watched for stalls, opened again after a
     * wait, never switched to another source by itself. Null for a channel or a replay, which keep [liveRecovery] and
     * their addresses in turn.
     */
    private var recovery by mutableStateOf<RecoveryDriver?>(null)

    /**
     * Live diagnostics' listener and stats line (docs/DIAGNOSTICS.md): made only in a build with diagnostics, which keeps
     * the last minutes of playback; null in an ordinary one, and then nothing listens.
     */
    @Volatile private var diagnostics: PlayerDiagnostics? = null
    private var uiRecorder: UiRecorder? = null
    private val diagnosticsSink: DiagnosticsSink get() = diagnostics ?: DiagnosticsSink.None

    /** "Report a playback problem"; null in an ordinary build, which has no such button. */
    private var playbackReport: PlaybackReport? = null

    /** Where the player is when the viewer reports a problem. */
    private fun reportedMoment(): Array<Pair<String, Any?>> = arrayOf(
        "positionMs" to (recovery?.takeUnless { it.isPlaying }?.resumeMs ?: player?.currentPosition),
        "state" to player?.let { Word(PlayerDiagnostics.stateName(it.playbackState)) },
        "playWhenReady" to player?.playWhenReady,
        "shown" to Word(if (errorMessage != null) "error" else if (questionShown) "question" else "player"),
    )

    /** Whether Live diagnostics listens to this player (tests). */
    @VisibleForTesting
    internal val diagnosticsAttached: Boolean get() = diagnostics != null

    /** The source the film or the episode plays from during this playback: changed only by the viewer, and reversible. */
    private val switching = SourceSwitching(
        host = object : SourceSwitching.Host {
            // After a stop the player no longer says where the film was: the last place that played does.
            override fun positionMs(): Long = recovery?.takeUnless { it.isPlaying }?.resumeMs ?: player?.currentPosition ?: 0

            override fun play(source: PlaySource, positionMs: Long) {
                errorMessage = null
                // Paused for long, its player stopped: only the source chosen opens.
                restIsOver()
                anotherSource = true
                // Chosen: it plays, even if the film was paused.
                player?.play()
                recovery?.reopen(positionMs)
                showSwitchNotice()
            }

            override fun note(text: String) {
                reporter.note(text)
            }

            override fun keptTrying() {
                recovery?.keepTrying()
            }

            override fun tryAgain() = retry()
        },
    )

    /** The title's sources are being looked up, or were ([askAboutAnotherSource]): once per title. */
    private var sourcesJob: Job? = null
    private var switchNoticeJob: Job? = null

    /** Where another version of the film was left, offered on screen, in milliseconds ([offerResume]). */
    private var resumeOffer by mutableStateOf<Long?>(null)
    private var resumeOfferJob: Job? = null

    /** The other versions' places, until this film's length was read and compared with theirs. */
    private var elsewhere: SharedResume.Elsewhere? = null

    /** A question waits for the viewer's answer: another source, or another version's place. */
    private val questionShown: Boolean get() = switching.asks || resumeOffer != null

    /** On a TV, the remote went up to the notice of a change of source: its Back to the previous version has the focus. */
    private var switchNoticeFocused by mutableStateOf(false)

    /** On a TV, Back answers "Keep trying" to the question about another source, "Not now" to a place offered, and closes the notice of a change. */
    private val closeSwitchOnBack: OnBackPressedCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            when {
                switching.asks -> switching.keepTrying()
                resumeOffer != null -> closeResumeOffer()
                else -> closeSwitchNotice()
            }
        }
    }

    /** The device's network comes and goes: a film waiting for it goes on, an error on screen is tried again. */
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = runOnUiThread {
            if (!isDestroyed) {
                readAhead.retryNow()
                recovery?.network(true)
            }
        }

        override fun onLost(network: Network) = runOnUiThread { if (!isDestroyed) recovery?.network(false) }
    }

    private val recoveryHost = object : RecoveryDriver.Host {
        override fun close() {
            player?.stop()
            readAhead.forget()
        }

        override fun closePlayer() {
            player?.stop()
        }

        override fun open(positionMs: Long) {
            errorMessage = null
            play(0, positionMs)
        }

        override fun prepareAgain() {
            errorMessage = null
            health.restart()
            readAhead.openAgain()
            player?.prepare()
        }

        override fun nudge() = nudgePlayer()

        override fun rebuild(positionMs: Long) {
            errorMessage = null
            rebuildPlayer()
            // For a stuck player's sake, what was read is good; otherwise [close] has let go of it.
            play(0, positionMs, keepReserve = true)
        }

        override fun finished() = playbackFinished()

        override fun gaveUp(fault: RecoveryFault) {
            val message = when (fault) {
                RecoveryFault.HTTP_GONE, RecoveryFault.HTTP_REFUSED, RecoveryFault.HTTP_BUSY, RecoveryFault.HTTP_SERVER -> refusalMessage(refusedWith, isLive = false)
                RecoveryFault.TIMEOUT, RecoveryFault.CONNECTION -> R.string.error_network
                RecoveryFault.FORMAT, RecoveryFault.DECODER -> R.string.error_format
                else -> R.string.error_generic
            }
            showError(getString(message))
            // The error takes the question's place.
            switching.withdraw()
            // The other sources, under Try Again.
            askAboutAnotherSource()
        }

        override fun sourceSuspect() = askAboutAnotherSource()

        override fun questionExpired() = switching.withdraw()

        override fun isOffline(): Boolean = runCatching {
            getSystemService(ConnectivityManager::class.java)?.let { it.activeNetwork == null } == true
        }.getOrDefault(false)

        // Kept for this playlist a while: this source is asked about last when another title's stops.
        override fun sourceFailed() = repository.sourceFailed(request, switching.current?.id)

        override fun hasNetwork(): Boolean = runCatching {
            val connectivity = getSystemService(ConnectivityManager::class.java)
            connectivity?.getNetworkCapabilities(connectivity.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        }.getOrDefault(false)

        // No longer asked about last: it plays well again.
        override fun playedWell() = repository.sourceRecovered(request, switching.current?.id)

        override fun note(text: String) {
            reporter.note(text)
        }
    }
    private var shownReport by mutableStateOf<String?>(null)
    private lateinit var reporter: PlaybackReporter
    private var inPictureInPicture by mutableStateOf(false)
    private var playerView: PlayerView? = null

    /** The subtitles of [playerView], above the controls while they show. */
    internal var raisedSubtitles: RaisedSubtitles? = null
        private set

    /**
     * No Picture-in-Picture on a TV: Google's TV app quality wants it entered only by an explicit action (TV-IE), and
     * the remote's Home is not one.
     */
    private val supportsPictureInPicture by lazy {
        packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) && !resources.configuration.isTelevision
    }

    /**
     * A TV: no Picture-in-Picture, the overlays inside the safe area, Back to close, and the player's own controls drawn
     * for the remote ([TvPlayerOverlay]) instead of Media3's.
     */
    private val television by lazy { resources.configuration.isTelevision }

    /** The player's own controls, on a TV and on a phone: shown, their panel, what the player does. */
    @VisibleForTesting
    internal val controls: PlayerControls by lazy {
        PlayerControls(lifecycleScope) { shown ->
            // On a TV, Back hides the controls before it leaves; on a phone it leaves.
            hideControlsOnBack.isEnabled = shown && television
        }.apply { playing = { player?.playWhenReady == true } }
    }

    /** The player's controls are on screen (the remote's arrows then move through them). */
    private val controlsShown: Boolean get() = controls.shown

    /** The channel just zapped to, shown a moment at the top. */
    private var banner by mutableStateOf<ChannelBanner?>(null)
    private var bannerJob: Job? = null

    /** A channel number being typed on the remote. */
    private val numberEntry = ChannelNumberEntry()
    private var typedNumber by mutableStateOf("")
    private var numberJob: Job? = null

    /** The channel watched before this one (the remote's "last channel" key). */
    private var lastChannel: PlayRequest? = null

    /** When the viewer paused a live channel ([LivePause]). */
    private var livePausedAt: Long? = null

    /**
     * A film, an episode or a replay on a TV with Android 12 or later: it asks the screen for its own frame rate
     * ([FrameRateMatching]), once per video.
     */
    private val matchesFrameRate: Boolean get() = television && !request.isLive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    private var frameRateAsked = false

    /** Another source of the film was chosen and opens next: its rate may be another one. */
    private var anotherSource = false

    /** The same on a TV before Android 12, by its display modes, when the viewer turned it on in Settings ([matchMode]). */
    private val choosesMode: Boolean get() = !request.isLive && request.matchFrameRate && FrameRateMatching.choosesMode(television)

    /** The film's rate (null: none to match) once it is found, for when it comes back from Picture-in-Picture. */
    private var filmRate: FoundRate? = null

    private class FoundRate(val rate: Double?)

    /** Reads the times of the film's pictures as it loads, on a TV that chooses its mode. */
    private var pictureTimes: PictureTimesReader? = null

    /** When the screen's last switch was over: the sound's output may be told gone a moment after. */
    private var screenSwitchedAt: Long? = null

    /** The player waits for the screen, which is dark while it switches; [plays] once it is there. */
    private class ScreenWait(val player: ExoPlayer, var plays: Boolean) {
        var job: Job? = null
    }

    private var screenWait: ScreenWait? = null

    /**
     * The player paused while the screen switches to the film's frame rate ([matchFrameRate]): not a stop of playback,
     * so the record of what plays ([PlayingNow]) stays. A restart of the device then is one to catch.
     */
    private val frameRateSwitch: ExoPlayer? get() = screenWait?.takeIf { it.plays }?.player

    /** Keys the player handled when pressed: their release is consumed too. */
    private val handledKeys = HashSet<Int>()

    /**
     * On a TV, Back closes a panel, then hides the controls, before it leaves (the system's back: the key itself no longer
     * reaches the app). Enabled while the controls show.
     */
    private val hideControlsOnBack: OnBackPressedCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            if (controls.back()) return
            isEnabled = false
            onBackPressedDispatcher.onBackPressed()
        }
    }

    /** Freezes and lost pictures of this playback, explained; shown by More, Stream Statistics. */
    private var health = PlaybackHealth()
    private var healthStart = SystemClock.elapsedRealtime()
    private var showsStatistics by mutableStateOf(false)
    private var statistics by mutableStateOf<StreamStatistics?>(null)


    /** The episode after this one (a series), looked up when it starts: null for a movie, a channel or the last one. */
    private var nextEpisode: Pair<Series, Episode>? = null

    /** The episodes of the series playing, for the TV controls' Episodes row; null for a movie or a channel. */
    private var episodes by mutableStateOf<EpisodeList?>(null)

    /** Subtitles → Search online… for the film or episode playing; null for a channel. */
    private var online by mutableStateOf<OnlineSubtitles?>(null)

    /** The subtitle downloaded for what plays (now or earlier), loaded with the video; selected once its track shows. */
    private var sideLoaded: com.markedoe.ondo.data.ChosenSubtitle? = null
    private var sideLoadPending = false

    /** Subtitles → Subtitle sync: how far the subtitles of the stream playing are moved, and the key it is kept under. */
    private val subtitleShift = SubtitleShift()

    /** A film whose sound starts late plays its beginning in silence. */
    @VisibleForTesting
    internal val lateSound = LateSound { diagnosticsSink }
    @VisibleForTesting
    internal var subtitleOffsetMs by mutableIntStateOf(0)
        private set
    private var subtitleOffsetKey: String? = null
    private var subtitleOffsetRequest: PlayRequest? = null
    private var subtitleOffsetJob: Job? = null

    /** The downloaded subtitle was just loaded or found for the title: chosen whatever the selection says. */
    private var sideLoadFresh = false

    /** Tells the viewer's track choices from the app's on the player playing ([TrackLearner]). */
    private var trackLearner = TrackLearner()

    /** The title's tracks were picked for this request, once its stream listed them (`TrackMemory.plan`): once only. */
    private var tracksPlanned = false

    /** The viewer chose a track on this request: nothing the app picks replaces it (a retry, the settings read late). */
    private var viewerChoseTracks = false

    /** Up next is on screen, near the end of an episode; null otherwise, and once the viewer declined it. */
    private var upNext by mutableStateOf<UpNext?>(null)
    private var upNextDeclined = false

    /** On a TV, Back while Up next shows declines it (the remote's Back no longer reaches the keys). */
    private val declineUpNextOnBack: OnBackPressedCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            // The Episodes row hides the card: Back closes the row, it does not decline what is not on screen.
            if (controls.episodesShown) controls.back() else declineUpNext()
        }
    }

    /** The aspect ratio last chosen (the player's More), kept in the settings for the next videos. */
    private val videoScale: StateFlow<VideoScale> by lazy {
        repository.state.map { it.settings.videoScale }.stateIn(lifecycleScope, SharingStarted.Eagerly, repository.state.value.settings.videoScale)
    }

    /** The subtitle size last chosen (the player's More), kept in the settings for the next videos. */
    private val subtitleSize: StateFlow<SubtitleSize> by lazy {
        repository.state.map { it.settings.subtitleSize }.stateIn(lifecycleScope, SharingStarted.Eagerly, repository.state.value.settings.subtitleSize)
    }

    /** The subtitles' height as a fraction of the video's, as set on Media3's view (tests). */
    @VisibleForTesting
    internal var subtitleFraction: Float = SubtitleView.DEFAULT_TEXT_SIZE_FRACTION
        private set

    /** The size of Android's caption settings, as Media3's view reads it: 1 while captions are off there. */
    private val captionScale: Float by lazy {
        getSystemService(CaptioningManager::class.java)?.takeIf { it.isEnabled }?.fontScale ?: 1f
    }

    /** Pauses the video when its time is up (the player's More); it keeps running across the channels zapped to. */
    private val sleepTimer by lazy {
        SleepTimer(lifecycleScope) { sleepTimeUp() }
    }

    /** The sleep timer's time is up: the film pauses, a question about another source goes (nobody is there to answer). */
    @VisibleForTesting
    internal fun sleepTimeUp() {
        player?.pause()
        switching.withdraw()
        closeResumeOffer()
        // Asked again if the source is still slow once the viewer is back; not by a lookup still under way.
        recovery?.questionWithdrawn()
        showControls()
    }

    /** Bytes the player received from the network (counted on its loading threads). */
    private var receivedBytes = AtomicLong()

    /**
     * Those the player took, a film's from its reserve: whether a freeze came with data on time is judged by them. The
     * reserve may be filling while a freeze is the device's, or be played while the provider is away.
     */
    private var playerBytes = AtomicLong()

    /** Pictures shown and lost, kept across the video decoders the player creates (one per address or track). */
    private var decoder: DecoderCounters? = null
    private var shownBefore = 0L
    private var lostBefore = 0L
    private val period = Timeline.Period()

    /** The decoders Media3 started for this player (their names, for the record of what plays and the report). */
    private var videoDecoderName: String? = null
    private var audioDecoderName: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Recreated (Android stopped the app in the background, or a setting changed): what played, from where it was.
        request = savedInstanceState?.getString(EXTRA_REQUEST)?.let(::decodeRequest)
            ?: requireNotNull(intent.playRequest()) { "PlayerActivity needs a play request" }
        // Opened alone (from a launcher's row, Android's recents): the screen read here, as the app's pages read it, for the
        // title data's version that plays first.
        if (PictureSupportProbe.facts == null) {
            UiMappers.pictureSupport = PictureSupportProbe.of(this) { UiMappers.pictureSupport = it.pictureSupport() }.pictureSupport()
        }
        // Edge to edge on every Android version (the default from Android 15), light bars over the black video.
        enableEdgeToEdge(SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        // A phone turns sideways for the video, either way round; a tablet stays as it is held.
        if (!television && resources.configuration.smallestScreenWidthDp < TABLET_WIDTH_DP) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        reporter = PlaybackReporter(request, SystemClock::elapsedRealtime)
        // The channel list for the remote's channel keys, when the player was opened again alone (after Android
        // stopped the app in the background).
        repository.bootstrap()
        // Before the stream opens: a refresh running stops, and its memory is free as the buffer fills.
        repository.playerOpened(holder)
        onBackPressedDispatcher.addCallback(this, hideControlsOnBack)
        onBackPressedDispatcher.addCallback(this, declineUpNextOnBack)
        onBackPressedDispatcher.addCallback(this, closeSwitchOnBack)
        runCatching { getSystemService(ConnectivityManager::class.java)?.registerDefaultNetworkCallback(networkCallback) }
        val live = (application as OndoApplication).liveDiagnostics
        playbackReport = live.takeIf { it.isAvailable }?.let { PlaybackReport(it, lifecycleScope, ::reportedMoment) }
        Diag.playback?.let { record ->
            val bound = PlayerDiagnostics(record, received = { receivedBytes.get() }, clock = SystemClock::elapsedRealtime)
            diagnostics = bound
            switching.diagnostics = bound
            liveRecovery.diagnostics = bound
            bound.asked("open")
            Diag.inPlayer = true
            uiRecorder = UiRecorder(window, record)
            bound.start(lifecycleScope)
            DeviceFacts.keepWhilePlaying(this, lifecycleScope, record)
        }
        startRecovery()
        nextEpisode = repository.nextEpisode(request)
        episodes = episodeList(request)
        startOnlineSubtitles()
        val exoPlayer = buildPlayer()
        player = exoPlayer
        // Opened again alone, before the settings were read: the title's and the profile's languages as soon as they are.
        val opening = repository.state.value
        if (!opening.isReady) {
            lifecycleScope.launch {
                repository.state.first { it.isReady }
                player?.let { opened ->
                    val (memory, defaults) = titleTracks()
                    // The tracks already chosen (a downloaded subtitle, the viewer's) stay.
                    applyTracks(opened, TrackPreferences.parameters(opened.trackSelectionParameters, memory, defaults, deviceLanguages(), keepOverrides = true))
                    tracksPlanned = false
                    planTracks(opened, opened.currentTracks)
                }
                // And the offset of its subtitles, unless the viewer moved them meanwhile.
                if (subtitleOffsetMs == 0 && subtitleOffsetJob == null) {
                    subtitleOffsetRequest = null
                    restoreSubtitleOffset()
                }
            }
        }
        // Opened again alone, before the catalogue was read (the settings may be read already): an episode's series, Up
        // next and Episodes row once it is, read from the device or downloaded (unless another title plays by then).
        if (!catalogueRead(opening)) {
            val opened = request
            lifecycleScope.launch {
                repository.state.first { catalogueRead(it) }
                if (request !== opened) return@launch
                nextEpisode = repository.nextEpisode(opened)
                episodes = episodeList(opened)
            }
        }
        // Prepared first: the media session starts from a player that is already loading.
        play(urlIndex, request.startPositionMs)
        recovery?.opened(request.startPositionMs)
        openSession(exoPlayer)

        setContent {
            val safeArea = if (television) Modifier.padding(TvSafeArea) else Modifier
            val scale by videoScale.collectAsState()
            val sizeOfSubtitles by subtitleSize.collectAsState()
            val report = playbackReport
            CompositionLocalProvider(LocalPlaybackReport provides report?.press) { OndoTheme {
                Box(Modifier.fillMaxSize().background(Color.Black)) {
                    AndroidView(
                        factory = { context ->
                            PlayerView(context).apply {
                                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                                // The spinner while the stream starts, after a seek and when it waits for data.
                                setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                                // The screen stays on while the video plays only: paused, it may dim and a TV may
                                // show its screen saver (TV-BU, TV-BY).
                                keepScreenOn = exoPlayer.isPlaying
                                // The player draws its own controls over this view (TvPlayerOverlay, PhonePlayerOverlay):
                                // Media3's view keeps drawing the picture, the subtitles and the spinner.
                                useController = false
                                // The video's place on screen, for the animation into Picture-in-Picture.
                                videoSurfaceView?.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updatePictureInPictureParams() }
                            }.also {
                                playerView = it
                                raisedSubtitles = RaisedSubtitles(it).apply { player?.let(::follow) }
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                        update = { view ->
                            view.resizeMode = scale.resizeMode
                            subtitleFraction = sizeOfSubtitles.fraction(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION, captionScale)
                            view.subtitleView?.setFractionalTextSize(subtitleFraction)
                            raisedSubtitles?.textFraction = subtitleFraction
                        },
                    )
                    // The subtitles rise above the controls, the progress shown after a skip, and "Up next".
                    LaunchedEffect(Unit) {
                        snapshotFlow { controls.coveredFrom.takeIf { !inPictureInPicture && errorMessage == null } }.collect { raisedSubtitles?.raise(it) }
                    }
                    // On a TV, the controls drawn for the remote; none over an error, where Try Again has the focus.
                    val shownPlayer = player
                    // The programme on now, looked up again each minute.
                    val minute by remember { derivedStateOf { controls.clockMs / 60_000 } }
                    if (television && !inPictureInPicture && shownPlayer != null && errorMessage == null) {
                        OndoTvTheme {
                            TvPlayerOverlay(
                                player = shownPlayer,
                                controls = controls,
                                // Looked up once a minute and for each channel, not on each frame of the controls.
                                info = remember(request, minute, switching.current) { playerInfo(minute * 60_000) },
                                statisticsShown = showsStatistics,
                                onToggleStatistics = ::toggleStatistics,
                                onReportProblem = { shownReport = problemReport() },
                                scale = scale,
                                onScale = repository::setVideoScale,
                                sleep = sleepTimer,
                                channels = channelList.takeIf { request.channelId != null },
                                onRestart = ::restartProgramme,
                                onWatchLive = ::watchLive,
                                subtitles = SubtitleSizing(sizeOfSubtitles, repository::setSubtitleSize),
                                episodes = episodes,
                                online = online,
                                sync = subtitleSync(),
                            )
                        }
                    }
                    // What the provider calls the title and its versions, read off the main thread when the statistics
                    // show, again for each title played, and again when what is known of its streams changes (the
                    // player's reading of this one, a version's details).
                    val titleData by produceState<TitleData?>(null, request, showsStatistics) {
                        if (!showsStatistics) {
                            value = null
                            return@produceState
                        }
                        repository.state
                            .distinctUntilChanged { old, new ->
                                old.measuredSpecs === new.measuredSpecs && old.movieDetails === new.movieDetails && old.detailsFailures === new.detailsFailures
                            }
                            .collectLatest { value = titleDataOf(request) }
                    }
                    statistics?.takeIf { showsStatistics && !inPictureInPicture }?.let {
                        Row(
                            // On a TV, below the title of the controls; never past the bottom of the screen: the title
                            // data scrolls within what is left.
                            Modifier.align(Alignment.TopStart).windowInsetsPadding(WindowInsets.safeDrawing).then(safeArea).padding(start = 16.dp, top = if (television) 96.dp else 64.dp, end = 16.dp, bottom = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                StreamStatisticsPanel(it)
                                // What plays, and every change of source of this playback.
                                switching.current?.takeIf { switching.history.isNotEmpty() }?.let { playing ->
                                    SourceSwitchesPanel(playing.label, switching.history)
                                }
                            }
                            titleData?.let { data ->
                                // A new title starts at the top of its panel; the remote's Up and Down reach it through
                                // remoteKey while the controls are hidden (never the focus, which stays the controls').
                                val scroll = remember(request) { ScrollState(0) }
                                // The composition's scope: its frame clock runs the scrolling.
                                val scope = rememberCoroutineScope()
                                DisposableEffect(scroll, scope) {
                                    val shown = scroll to scope
                                    titleDataScroll = shown
                                    onDispose { if (titleDataScroll === shown) titleDataScroll = null }
                                }
                                TitleDataPanel(data, television, scroll = scroll, canFocus = false)
                            }
                        }
                    }
                    // The small Picture-in-Picture window shows the video only: the system draws its own controls.
                    if (!television && !inPictureInPicture && shownPlayer != null && errorMessage == null) {
                        PhonePlayerOverlay(
                            player = shownPlayer,
                            controls = controls,
                            info = remember(request, minute, switching.current) { playerInfo(minute * 60_000) },
                            statisticsShown = showsStatistics,
                            onToggleStatistics = ::toggleStatistics,
                            onReportProblem = { shownReport = problemReport() },
                            scale = scale,
                            onScale = repository::setVideoScale,
                            sleep = sleepTimer,
                            levels = levels,
                            onClose = ::finish,
                            onPictureInPicture = if (supportsPictureInPicture) ::enterPictureInPicture else null,
                            channels = channelList.takeIf { request.channelId != null },
                            onRestart = ::restartProgramme,
                            onWatchLive = ::watchLive,
                            subtitles = SubtitleSizing(sizeOfSubtitles, repository::setSubtitleSize),
                            online = online,
                            sync = subtitleSync(),
                        )
                    }
                    // Not over the Episodes row, which offers the next episode too.
                    // Nor under the question about another source, which has the remote.
                    upNext?.takeIf { !controls.episodesShown && !questionShown && !controls.locked }?.let { offer ->
                        UpNextCard(
                            offer,
                            television = television,
                            onPlay = ::playNextEpisode,
                            onDecline = ::declineUpNext,
                            modifier = Modifier.align(Alignment.BottomEnd).windowInsetsPadding(WindowInsets.safeDrawing).then(safeArea).padding(24.dp).subtitlesAboveUpNext(controls),
                        )
                    }
                    // Over an error, a way out on a phone (a TV's Back closes; no button for the focus to wander to).
                    if (!television && !inPictureInPicture && errorMessage != null) {
                        IconButton(
                            onClick = { finish() },
                            modifier = Modifier.align(Alignment.TopStart).windowInsetsPadding(WindowInsets.safeDrawing).padding(8.dp).testTag("playerClose"),
                        ) {
                            Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.close), tint = Color.White)
                        }
                    }
                    shownReport?.takeIf { !inPictureInPicture }?.let { report ->
                        // Share when an app can take the text; the GitHub issue opens in a browser, which a TV
                        // does not open (TV-WB).
                        ProblemReportDialog(
                            report = report,
                            onDismiss = { shownReport = null },
                            onCopy = { copyReport(report) },
                            onShare = if (canShare) ({ shareReport(report) }) else null,
                            onOpenIssue = if (resources.configuration.isTelevision) null else ({ startOrIgnore(Intent(Intent.ACTION_VIEW, ProblemReport.issueUrl(report).toUri())) }),
                        )
                    }
                    errorMessage?.takeIf { !inPictureInPicture }?.let { message ->
                        // With a remote, Try Again has the focus: OK retries.
                        val retryFocus = remember { FocusRequester() }
                        LaunchedEffect(message) { runCatching { retryFocus.requestFocus() } }
                        Column(
                            modifier = Modifier.align(Alignment.Center).padding(32.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(message, color = Color.White, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                            WithPlaybackReport {
                                Button(onClick = { retry() }, modifier = Modifier.padding(top = 16.dp).focusRequester(retryFocus).testTag("tryAgain")) {
                                    Text(stringResource(R.string.try_again))
                                }
                            }
                            // The other sources of the film or the episode: the viewer's to choose, never taken alone.
                            SourceChoices(switching.alternates, switching.previous, onChoose = switching::choose, onBack = switching::back)
                        }
                    }
                    // Live diagnostics is on: always said, never hidden.
                    val diagnosing by (application as OndoApplication).liveDiagnostics.session.collectAsState()
                    // In picture in picture too, as a dot alone: nothing is sent unseen.
                    if (diagnosing != null) {
                        LiveDiagnosticsIndicator(
                            when {
                                inPictureInPicture -> Modifier.align(Alignment.BottomStart).padding(4.dp)
                                // Where nothing else is drawn: over the film alone, the top corner (on a phone, under the
                                // line recovery may show).
                                !controls.shown && !controls.peeking ->
                                    Modifier.align(Alignment.TopEnd).windowInsetsPadding(WindowInsets.safeDrawing).then(safeArea)
                                        .then(if (television) Modifier else Modifier.padding(top = 56.dp, end = 16.dp))
                                // With the controls: on a TV between the title and the statistics, beside the side panel;
                                // on a phone at the edge, between the title's bar and the buttons in the middle.
                                // The subtitles' line takes that place, and leaves the bottom, without the buttons.
                                television && controls.panel == PlayerPanel.SUBTITLE_SYNC -> Modifier.align(Alignment.BottomStart).then(safeArea)
                                television -> Modifier.align(Alignment.TopEnd).then(safeArea).padding(top = 68.dp, end = 360.dp)
                                else -> Modifier.align(BiasAlignment(1f, -0.44f)).windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 16.dp)
                            },
                            compact = inPictureInPicture,
                            thin = television,
                        )
                    }
                    // What recovery is doing, said without taking the remote or stopping anything.
                    // A phone's controls stay in reach under it, and under the question below.
                    val raised = !television && controls.shown
                    (RecoveryNotice.WithoutSound.takeIf { withoutSound } ?: recovery?.notice ?: liveNotice)?.takeIf { !inPictureInPicture && errorMessage == null }?.let {
                        RecoveryPill(it, Modifier.align(Alignment.TopCenter).windowInsetsPadding(WindowInsets.safeDrawing).then(safeArea).padding(start = 16.dp, top = if (raised) LineBelowTitle else 16.dp, end = 16.dp))
                    }
                    // The question shows as soon as it is due, over whatever is open ([offerAnotherSource] closed the controls).
                    // Not while a phone's screen is locked: it shows once unlocked, if it is still due.
                    val answerable = !inPictureInPicture && errorMessage == null && !controls.locked
                    val questionBottom = if (raised) QuestionAboveControls else 24.dp
                    val asked = switching.prompt?.takeIf { answerable }
                    val slow = switching.tooSlow && answerable
                    val changed = switching.notice?.takeIf { answerable && !controls.shown }
                    // On a TV, Back answers the question (Keep trying) or closes the notice.
                    val resumeAt = resumeOffer?.takeIf { answerable && asked == null && !slow }
                    LaunchedEffect(asked, slow, changed, resumeAt) { closeSwitchOnBack.isEnabled = television && (asked != null || slow || changed != null || resumeAt != null) }
                    resumeAt?.let {
                        ResumeOfferCard(
                            it,
                            television = television,
                            onResume = ::resumeElsewhere,
                            onNotNow = ::closeResumeOffer,
                            modifier = Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing).then(safeArea).padding(start = 24.dp, end = 24.dp, bottom = questionBottom),
                        )
                    }
                    asked?.let { source ->
                        SwitchPromptCard(
                            source,
                            television = television,
                            onSwitch = switching::accept,
                            onKeepTrying = switching::keepTrying,
                            slow = switching.promptedSlow,
                            modifier = Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing).then(safeArea).padding(start = 24.dp, end = 24.dp, bottom = questionBottom),
                        )
                    }
                    if (slow) {
                        SlowSourceCard(
                            television = television,
                            onTryAgain = switching::tryAgain,
                            onKeepTrying = switching::keepTrying,
                            modifier = Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing).then(safeArea).padding(start = 24.dp, end = 24.dp, bottom = questionBottom),
                        )
                    }
                    changed?.takeIf { asked == null && !slow }?.let { change ->
                        SwitchNoticeCard(
                            change,
                            television = television,
                            focused = switchNoticeFocused,
                            onBack = switching::back,
                            modifier = Modifier.align(Alignment.TopCenter).windowInsetsPadding(WindowInsets.safeDrawing).then(safeArea).padding(top = 64.dp, start = 16.dp, end = 16.dp),
                        )
                    }
                    // More, Back to the previous version: for the rest of this playback.
                    val before = switching.previous
                    LaunchedEffect(before) {
                        controls.previousVersion = before?.let { PreviousVersion(it.label) { switching.back() } }
                    }
                    banner?.takeIf { !inPictureInPicture }?.let {
                        // A long name reaches the other corner: under the sign of live diagnostics.
                        val top = if (diagnosing == null) 16.dp else if (television) 24.dp else 92.dp
                        ChannelBannerView(it, Modifier.align(Alignment.TopStart).windowInsetsPadding(WindowInsets.safeDrawing).then(safeArea).padding(start = 16.dp, top = top, end = 16.dp))
                    }
                    typedNumber.takeIf { it.isNotEmpty() && !inPictureInPicture }?.let {
                        Text(
                            it,
                            color = Color.White,
                            style = MaterialTheme.typography.displaySmall,
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .windowInsetsPadding(WindowInsets.safeDrawing)
                                .then(safeArea)
                                // Under the corner that says live diagnostics is on.
                                .padding(horizontal = 16.dp, vertical = 24.dp)
                                .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                                .testTag("typedNumber"),
                        )
                    }
                    if (report != null && !inPictureInPicture) {
                        PlaybackReportLine(report, Modifier.align(Alignment.TopCenter).windowInsetsPadding(WindowInsets.safeDrawing).then(safeArea).padding(start = 16.dp, top = 112.dp, end = 16.dp))
                    }
                }
            } }
        }

        lifecycleScope.launch {
            while (isActive) {
                delay(10_000)
                saveProgress()
            }
        }
        lifecycleScope.launch {
            while (isActive) {
                delay(500)
                sampleHealth()
            }
        }
        lifecycleScope.launch { (application as OndoApplication).repository.playerOpenNow.collect { open -> if (!open) restBuffer() } }
        // What plays, kept up to date while it plays: a restart of the whole device leaves it behind (PlayingNow).
        lifecycleScope.launch {
            while (isActive) {
                delay(PLAYING_NOW_PERIOD_MS)
                savePlayingNow()
            }
        }
        // The title and where the video starts, a moment, without taking the remote's keys.
        if (television) controls.peek()
        lifecycleScope.launch {
            while (isActive) {
                delay(500)
                // Where the video is, while the controls show it.
                if (controls.shown || controls.peeking) player?.let(controls::refresh)
                checkUpNext()
            }
        }
    }

    /** What was chosen for the title playing, and the languages of the profile playback belongs to (docs/TRACKS.md). */
    private fun titleTracks(): Pair<TitleTracks?, TrackDefaults?> = repository.titleTracks(trackKeys(), request.profileId)

    /** Where the title's tracks are kept; a request saved before it carried them, from its progress key. */
    private fun trackKeys(): List<String> = request.trackKeys.ifEmpty { listOfNotNull(TrackMemory.titleKey(request.progressKey)) }

    /** [parameters] set by the app, not by the viewer: nothing is learned from them. */
    private fun applyTracks(exoPlayer: ExoPlayer, parameters: androidx.media3.common.TrackSelectionParameters) {
        if (trackLearner.applying(exoPlayer.trackSelectionParameters, parameters)) exoPlayer.trackSelectionParameters = parameters
    }

    /** The title's sound and subtitles among the tracks [tracks] lists, once per stream: by language and kind, never by place. */
    private fun planTracks(exoPlayer: ExoPlayer, tracks: androidx.media3.common.Tracks) {
        // A channel opens as it always did: zapping waits for nothing more.
        if (request.isLive || tracksPlanned || viewerChoseTracks || tracks.groups.none { it.type == C.TRACK_TYPE_AUDIO || it.type == C.TRACK_TYPE_TEXT }) return
        tracksPlanned = true
        tracksWhy = "stream"
        val (memory, defaults) = titleTracks()
        if (memory == null && defaults == null) return
        val planned = TrackPreferences.planned(exoPlayer.trackSelectionParameters, tracks, memory, defaults) ?: return
        tracksWhy = if (memory != null) "remembered" else "setting"
        applyTracks(exoPlayer, planned.parameters)
        // Another sound once the stream plays: the same seek as a choice in the Audio panel keeps the pictures with it.
        if (planned.audioChanged) TrackChoices.resync(exoPlayer)
    }

    /** A change of the track selection: when the viewer made it, what they chose is kept for the title. */
    private fun tracksChanged(parameters: androidx.media3.common.TrackSelectionParameters) {
        val chosen = trackLearner.changed(parameters)
        if (chosen.isEmpty) return
        viewerChoseTracks = true
        repository.rememberTracks(trackKeys(), chosen.audio, chosen.subtitles, chosen.subtitlesOff, request.profileId)
    }

    /** Subtitles → Subtitle sync; not on a live channel, where nothing is kept of a stream. */
    private fun subtitleSync(): SubtitleSync? = if (request.isLive) null else SubtitleSync(
        subtitleOffsetMs,
        onMove = { later, repeat -> moveSubtitles(SubtitleOffsets.moved(subtitleOffsetMs, later, repeat)) },
        onReset = { moveSubtitles(0) },
    )

    /** The subtitles moved to [ms], seen at once; kept once the viewer stops ([SUBTITLE_OFFSET_SETTLES_MS]). */
    @VisibleForTesting
    internal fun moveSubtitles(ms: Int) {
        if (ms == subtitleOffsetMs) return
        subtitleOffsetMs = ms
        subtitleShift.set(ms, player)
        subtitleOffsetJob?.cancel()
        subtitleOffsetJob = lifecycleScope.launch {
            delay(SUBTITLE_OFFSET_SETTLES_MS)
            keepSubtitleOffset()
        }
    }

    /** The offset the viewer just set, if any is still to keep, kept for its stream. */
    private fun keepSubtitleOffset() {
        subtitleOffsetJob ?: return
        subtitleOffsetJob = null
        subtitleOffsetKey?.let { repository.rememberSubtitleOffset(it, subtitleOffsetMs, subtitleOffsetRequest?.profileId) }
        reporter.note("subtitles: moved by $subtitleOffsetMs ms")
        diagnostics?.subtitleSync(subtitleOffsetMs, kept = false, downloaded = subtitleDownloadedShows())
    }

    /** The stream that opens has its subtitles where the viewer left them; one opened again (a retry) keeps what it has. */
    private fun restoreSubtitleOffset() {
        val key = if (request.isLive) null else SubtitleOffsets.key(request.progressKey, switching.current?.takeIf { switching.switched }?.id)
        if (request === subtitleOffsetRequest && key == subtitleOffsetKey) return
        settleSubtitleOffset()
        subtitleOffsetRequest = request
        subtitleOffsetKey = key
        subtitleOffsetMs = repository.subtitleOffset(key, request.profileId)
        subtitleShift.set(subtitleOffsetMs, player)
        if (subtitleOffsetMs != 0) diagnostics?.subtitleSync(subtitleOffsetMs, kept = true, downloaded = sideLoaded != null)
    }

    /** What waits to be kept is, now: another stream opens, or the player leaves the screen. */
    private fun settleSubtitleOffset() {
        val waiting = subtitleOffsetJob ?: return
        waiting.cancel()
        keepSubtitleOffset()
    }

    private fun subtitleDownloadedShows(): Boolean = player?.let { SideLoadedSubtitle.isChosen(it.trackSelectionParameters) } == true

    /** The online search for what plays now, and the subtitle downloaded for it earlier. */
    private fun startOnlineSubtitles() {
        val services = (application as OndoApplication).subtitleServices
        // The previous title's search or download stops: what it brings would be another title's.
        online?.cancel()
        val hint = request.subtitleSearch?.takeIf { !request.isLive }
        val titleKey = request.progressKey
        sideLoaded = hint?.let { services.chosen(titleKey) }
        sideLoadFresh = sideLoaded != null
        online = hint?.let {
            val wanted = titleTracks().let { (memory, defaults) -> TrackMemory.subtitleLanguages(memory, defaults).firstOrNull() }
            val languages = com.markedoe.ondo.core.subtitles.SubtitleLanguages.defaults(wanted, deviceLanguages())
            OnlineSubtitles(lifecycleScope, ServicesSource(services, titleKey), it, languages) { chosen -> loadSubtitle(titleKey, chosen) }
        }
    }

    /** A subtitle downloaded from the panel: the video starts again where it is, with it, and it shows. */
    @VisibleForTesting
    internal fun loadSubtitle(titleKey: String?, chosen: com.markedoe.ondo.data.ChosenSubtitle) {
        // Downloaded for a title that no longer plays: kept for it, not shown over this one.
        if (!SideLoadedSubtitle.sameTitle(titleKey, request.progressKey)) return
        val exoPlayer = player ?: return
        val item = exoPlayer.currentMediaItem ?: return
        sideLoaded = chosen
        sideLoadFresh = true
        sideLoadPending = true
        // Another file, with its own timing: the offset was the previous subtitles'.
        moveSubtitles(0)
        reporter.note("subtitles: one downloaded from ${chosen.label} (${chosen.format})")
        val position = exoPlayer.currentPosition
        health.restart()
        exoPlayer.setMediaItem(item.buildUpon().setSubtitleConfigurations(listOf(SideLoadedSubtitle.configuration(chosen))).build(), position)
        // Paused for long, nothing opens until Play, which does ([openAfterRest]).
        if (restingAtMs == null) {
            exoPlayer.prepare()
            recovery?.opened(position)
        }
        controls.closePanel()
    }

    /** The device's languages, the first first ("fr", "en"). */
    private fun deviceLanguages(): List<String> {
        val locales = resources.configuration.locales
        return (0 until locales.size()).map { locales[it].language }.filter { it.isNotEmpty() }.distinct()
    }

    /**
     * What the controls say at the top: the title and its line, or a channel's number, name and programme (on now, or
     * the one the replay is at).
     */
    private fun playerInfo(now: Long): PlayerInfo {
        val current = request
        val state = repository.state.value
        val channel = current.channelId?.let { id -> state.content.channels.firstOrNull { it.id == id } }
        val replayAt = current.replayStart?.takeIf { current.isReplay }?.let { it + (player?.currentPosition ?: 0) }
        val programme = channel?.let { state.guide?.current(it, replayAt ?: now) }
        return PlayerInfo(
            // A title without the provider's tags; a channel's name as the provider writes it.
            title = channel?.let { listOfNotNull(it.number?.toString(), it.name).joinToString("  ") } ?: current.title.let { if (current.isLive) it else CatalogueMatcher.displayTitle(it) },
            // Another source than the one started is said with the title for as long as it plays.
            subtitle = programme?.title ?: current.title.takeIf { channel != null && current.isReplay }
                ?: listOfNotNull(current.subtitle, switching.current?.takeIf { switching.switched }?.label).joinToString(" · ").ifEmpty { null },
            live = current.isLive,
            programmeStart = programme?.start?.takeIf { current.isLive },
            programmeEnd = programme?.end?.takeIf { current.isLive },
            canRestart = current.isLive && channel != null && repository.canRestart(channel.id, now),
            replay = current.isReplay,
        )
    }

    /**
     * The screen at a rate that fits the film's [frameRate] ([FrameRateMatching]). A switch the viewer allowed blanks the
     * screen a moment: the player waits for it, at most [FrameRateMatching.WAIT_MS], as Google recommends for movies.
     */
    private fun matchFrameRate(exoPlayer: ExoPlayer, frameRate: Float) {
        if (!matchesFrameRate || frameRateAsked || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val surface = (playerView?.videoSurfaceView as? SurfaceView)?.holder?.surface?.takeIf { it.isValid } ?: return
        val displays = getSystemService(DisplayManager::class.java) ?: return
        val display = displays.getDisplay(Display.DEFAULT_DISPLAY) ?: return
        val mode = display.mode
        val rates = display.supportedModes.filter { it.physicalWidth == mode.physicalWidth && it.physicalHeight == mode.physicalHeight }.map { it.refreshRate }
        val allowed = displays.matchContentFrameRateUserPreference == DisplayManager.MATCH_CONTENT_FRAMERATE_ALWAYS
        val plan = FrameRateMatching.plan(frameRate, long = true, refreshRate = mode.refreshRate, refreshRates = rates, viewerAllows = allowed)
        if (plan == FrameRateMatching.Plan.NONE) return
        frameRateAsked = true
        if (plan == FrameRateMatching.Plan.SEAMLESS) {
            surface.setFrameRate(frameRate, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE, Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS)
            return
        }
        reporter.note("frame rate: the screen switches for ${"%.3f".format(java.util.Locale.ROOT, frameRate)} fps")
        switchScreen(exoPlayer, displays, display, reached = { FrameRateMatching.fits(it.refreshRate, frameRate) }) {
            surface.setFrameRate(frameRate, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE, Surface.CHANGE_FRAME_RATE_ALWAYS)
        }
    }

    /**
     * What a TV before Android 12 knows of the film's rate, [said] by its stream: a rate that may be rounded waits for the
     * pictures' times, when they are read ([pictureTimes]).
     */
    private fun filmRateSaid(exoPlayer: ExoPlayer, said: Float) {
        val rate = FilmRate.standard(said.toDouble())
        val read = pictureTimes?.reads == true
        if (rate != null && (!read || !FilmRate.mayBeRounded(rate))) {
            matchMode(exoPlayer, rate, "stream")
        } else if (!read) {
            matchMode(exoPlayer, null, "stream")
        }
    }

    /**
     * The display mode that fits the film's [rate] ([FrameRateMatching.modeFor]), asked for this window; a rate not known
     * (null) leaves the screen as it is, or gives it back its own after another film. Once per title: a seek, a
     * reconnection or a new player changes nothing. The player waits for the screen as [matchFrameRate] does.
     */
    @VisibleForTesting
    internal fun matchMode(exoPlayer: ExoPlayer, rate: Double?, source: String) {
        if (!choosesMode || frameRateAsked || isFinishing) return
        filmRate = FoundRate(rate)
        // The screen shows something else around the small picture: asked once the film has it again.
        if (inPictureInPicture) return
        val displays = getSystemService(DisplayManager::class.java) ?: return
        val display = displays.getDisplay(Display.DEFAULT_DISPLAY) ?: return
        frameRateAsked = true
        val current = display.mode.asScreenMode()
        val ordinary = OrdinaryScreen.mode(current, SystemClock.elapsedRealtime())
        val mode = FrameRateMatching.modeFor(rate, ordinary, current, display.supportedModes.map { it.asScreenMode() })
        val asked = if (mode.id == ordinary.id) 0 else mode.id
        if (asked == window.attributes.preferredDisplayModeId || mode.id == current.id) {
            // Already there: nothing to wait for.
            askMode(asked, ordinary)
            ScreenModeDiagnostics.tell(diagnosticsSink, rate, source, current, null, current, 0)
            return
        }
        reporter.note("frame rate: the screen goes from ${current.refreshRate} to ${mode.refreshRate} Hz for ${rate ?: "an unknown rate"}")
        val startedAt = SystemClock.elapsedRealtime()
        val over = { ScreenModeDiagnostics.tell(diagnosticsSink, rate, source, current, mode, display.mode.asScreenMode(), SystemClock.elapsedRealtime() - startedAt) }
        switchScreen(exoPlayer, displays, display, reached = { it.modeId == mode.id }, over = over) { askMode(asked, ordinary) }
    }

    private fun Display.Mode.asScreenMode() = FrameRateMatching.ScreenMode(modeId, physicalWidth, physicalHeight, refreshRate)

    /** The display mode this window prefers in place of the screen's [ordinary] one; 0: that one. */
    private fun askMode(id: Int, ordinary: FrameRateMatching.ScreenMode? = null) {
        if (id != 0 && ordinary != null) OrdinaryScreen.left(holder, ordinary) else OrdinaryScreen.givenBack(holder, SystemClock.elapsedRealtime())
        if (window.attributes.preferredDisplayModeId == id) return
        window.attributes = window.attributes.apply { preferredDisplayModeId = id }
    }

    /** The player pauses, [ask]s the screen to switch, and plays again once it is [reached], or not in time. */
    private fun switchScreen(exoPlayer: ExoPlayer, displays: DisplayManager, display: Display, reached: (Display.Mode) -> Boolean, over: () -> Unit = {}, ask: () -> Unit) {
        val plays = exoPlayer.playWhenReady || frameRateSwitch === exoPlayer
        // Written before the pause, kept through it: the switch is when the record matters most.
        savePlayingNow()
        endScreenWait()
        val wait = ScreenWait(exoPlayer, plays)
        screenWait = wait
        exoPlayer.pause()
        ask()
        waitForScreen(wait, displays, display, reached, over)
    }

    private fun waitForScreen(wait: ScreenWait, displays: DisplayManager, display: Display, reached: (Display.Mode) -> Boolean, over: () -> Unit = {}) {
        wait.job = lifecycleScope.launch {
            withTimeoutOrNull(FrameRateMatching.WAIT_MS) { screenIs(displays, display.displayId, reached) }
            over()
            delay(FrameRateMatching.SETTLE_MS)
            if (screenWait !== wait) return@launch
            screenSwitchedAt = SystemClock.elapsedRealtime()
            screenWait = null
            if (player !== wait.player) return@launch
            if (wait.plays) wait.player.play()
            // Still paused once the switch is over: playback stopped.
            if (!wait.player.playWhenReady) clearPlayingNow()
        }
    }

    /** The screen is not waited for any more; whether the player was to play after it. */
    private fun endScreenWait(): Boolean {
        val wait = screenWait ?: return false
        screenWait = null
        wait.job?.cancel()
        return wait.plays && wait.player === player
    }

    /**
     * Back on screen (from Home): Android gave the screen its own mode meanwhile and changes it again for this window. The
     * film is paused; Play waits for the screen ([holdForScreen]).
     */
    private fun screenComesBack() {
        val exoPlayer = player ?: return
        val asked = window.attributes.preferredDisplayModeId
        val displays = getSystemService(DisplayManager::class.java) ?: return
        val display = displays.getDisplay(Display.DEFAULT_DISPLAY) ?: return
        if (asked == 0 || display.mode.modeId == asked) return
        endScreenWait()
        val wait = ScreenWait(exoPlayer, plays = false)
        screenWait = wait
        waitForScreen(wait, displays, display, reached = { it.modeId == asked })
    }

    /** Play while the screen comes back: the film starts once it is there. Pressed again, it plays at once. */
    private fun holdForScreen(exoPlayer: ExoPlayer) {
        val wait = screenWait?.takeIf { it.player === exoPlayer } ?: return
        wait.plays = !wait.plays
        if (wait.plays) exoPlayer.pause()
    }

    /** Waits until the screen's mode is [reached]. */
    private suspend fun screenIs(displays: DisplayManager, displayId: Int, reached: (Display.Mode) -> Boolean) = suspendCancellableCoroutine { waiting ->
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(id: Int) = Unit
            override fun onDisplayRemoved(id: Int) = Unit
            override fun onDisplayChanged(id: Int) {
                val mode = displays.getDisplay(id)?.mode ?: return
                if (id == displayId && reached(mode) && waiting.isActive) {
                    displays.unregisterDisplayListener(this)
                    waiting.resume(Unit)
                }
            }
        }
        displays.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
        waiting.invokeOnCancellation { displays.unregisterDisplayListener(listener) }
    }

    /** The programme on now, from its start, from the provider's archive. */
    private fun restartProgramme() {
        val channelId = request.channelId?.takeIf { request.isLive } ?: return
        repository.restartRequest(channelId)?.let { switchTo(it.copy(profileId = request.profileId)) }
    }

    /** From a replay, the channel live again. */
    private fun watchLive() {
        val channelId = request.channelId?.takeIf { request.isReplay } ?: return
        val channel = repository.state.value.content.channels.firstOrNull { it.id == channelId } ?: return
        repository.playRequest(channel, request.profileId)?.let(::switchTo)
    }

    /**
     * The viewer paused or played ([LivePause]): a live channel paused a while resumes where it was paused, from the
     * provider's archive. After the player's own listener: the player changes once its callback is over. True when it
     * will.
     */
    private fun livePause(playing: Boolean): Boolean {
        val exoPlayer = player ?: return false
        if (!playing) {
            livePausedAt = LivePause.pausedAt(request, exoPlayer.isCurrentMediaItemSeekable, System.currentTimeMillis())
            return false
        }
        val from = LivePause.resumeFrom(livePausedAt, System.currentTimeMillis())
        livePausedAt = null
        val channelId = request.channelId ?: return false
        val replay = from?.let { repository.pausedLiveRequest(channelId, it) }?.copy(profileId = request.profileId) ?: return false
        reporter.note("live pause: resumed from the archive")
        lifecycleScope.launch { switchTo(replay) }
        return true
    }

    /** Up next shows in the last seconds of an episode that has a next one ([UpNext.offer]). */
    private fun checkUpNext() {
        val next = nextEpisode
        val exoPlayer = player
        val duration = exoPlayer?.duration?.takeIf { it != C.TIME_UNSET && it > 0 }
        val left = if (exoPlayer != null && duration != null) duration - exoPlayer.currentPosition else Long.MAX_VALUE
        upNext = if (upNextDeclined || errorMessage != null || inPictureInPicture) null else UpNext.offer(next, left)
        declineUpNextOnBack.isEnabled = television && upNext != null
    }

    private fun playNextEpisode() {
        val (series, episode) = nextEpisode ?: return
        saveProgress(ended = true)
        val next = repository.playRequest(series, episode, request.profileId)
        if (next == null) {
            finish()
            return
        }
        // Watched: the switch must not save the position over it (Play now leaves a few seconds unplayed).
        switchTo(next, ended = true)
    }

    /** The Episodes row of the series [request] plays (a TV): its seasons, the episode playing marked. */
    /** Whether the playlist's catalogue is there to look in: read from the device, or its download over. */
    private fun catalogueRead(state: OndoState): Boolean =
        state.isReady && !state.isRestoring && (state.content.series.isNotEmpty() || state.content.movies.isNotEmpty() || !state.isLoading)

    private fun episodeList(request: PlayRequest): EpisodeList? {
        if (!television) return null
        val playing = repository.playingSeries(request) ?: return null
        val names = repository.state.value.placeholderNames
        val seasons = playing.seasons.map { season ->
            EpisodeSeason(
                season.number,
                season.episodes.map { provided ->
                    // The provider's episodes as they came: one it does not name reads in the app's words.
                    val episode = names.rename(provided)
                    val progress = repository.episodeProgress(playing.series, episode.id, request.profileId)
                    EpisodeChoice(
                        id = episode.id,
                        code = episode.code,
                        number = episode.number,
                        title = episode.title,
                        imageUrl = episode.posterUrl,
                        stillUrl = episode.stillUrl,
                        progress = progress?.progress?.toFloat() ?: 0f,
                        watched = progress?.isFinished == true,
                    )
                },
            )
        }
        return EpisodeList(seasons, playing.episodeId, ::playEpisode).takeIf { seasons.isNotEmpty() }
    }

    /** An episode chosen in the Episodes row: it plays from where the viewer left it. */
    private fun playEpisode(id: String) {
        val playing = repository.playingSeries(request) ?: return
        if (id == playing.episodeId) return
        val episode = playing.seasons.flatMap { it.episodes }.firstOrNull { it.id == id } ?: return
        saveProgress()
        repository.playRequest(playing.series, episode, request.profileId)?.let(::switchTo)
    }

    /** Up next as it shows near the end of an episode, until the next check of where the video is (tests). */
    @VisibleForTesting
    internal fun showUpNext(offer: UpNext) {
        upNext = offer
    }

    private fun declineUpNext() {
        upNextDeclined = true
        upNext = null
        declineUpNextOnBack.isEnabled = false
    }

    @VisibleForTesting
    internal fun toggleStatistics() {
        showsStatistics = !showsStatistics
        statistics = if (showsStatistics) currentStatistics() else null
    }

    /** The controls, with where the video is now (they are kept up to date only while they show). */
    private fun showControls(panel: PlayerPanel? = null) {
        // On a TV a question keeps the remote until it is answered.
        if (television && questionShown) return
        player?.let(controls::refresh)
        controls.show(panel)
    }

    private fun hideControls() = controls.hide()

    private fun pictureTimesReader(): PictureTimesReader {
        var reader: PictureTimesReader? = null
        return PictureTimesReader(answered = frameRateAsked) { rate, source ->
            runOnUiThread { player?.takeIf { pictureTimes === reader }?.let { matchMode(it, rate, source) } }
        }.also { reader = it }
    }

    /** Android says the sound's output is gone: just after a switch of the screen, it is the HDMI output coming back. */
    private fun soundLeft(exoPlayer: ExoPlayer) {
        val since = screenSwitchedAt?.let { SystemClock.elapsedRealtime() - it } ?: return
        if (since <= FrameRateMatching.SOUND_BACK_MS && player === exoPlayer) exoPlayer.play()
    }

    private fun buildPlayer(): ExoPlayer {
        // The last picture of a long pause ([restBuffer]) is not the next title's.
        playerView?.setKeepContentOnPlayerReset(false)
        // Streams go out with the same player identity as the catalogue (providers filter on it), unless
        // the playlist sets its own.
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(DEFAULT_IPTV_USER_AGENT)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(20_000)
            .setDefaultRequestProperties(request.headers)
            .setTransferListener(ByteCounter(AtomicLong().also { receivedBytes = it }, AtomicLong().also { playerBytes = it }))
        val ownAgent = request.headers.entries.firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }?.value
        ownAgent?.let(http::setUserAgent)
        filmIdentity = FilmIdentity(ownAgent ?: DEFAULT_IPTV_USER_AGENT, request.headers)
        val received = receivedBytes
        readAhead.received = { received.addAndGet(it.toLong()) }
        val delivered = playerBytes
        readAhead.delivered = { delivered.addAndGet(it.toLong()) }
        // A decoder that fails to start (a 4K stream beyond the TV's first one, a codec it has twice) gives way to the next.
        val renderers = renderersForTests ?: PlayerRenderersFactory(this, subtitleShift, lateSound).setEnableDecoderFallback(true)
        val times = if (choosesMode) pictureTimesReader() else null
        pictureTimes = times
        val tracks = DefaultTrackSelector(this)
        // The HDMI output goes for a moment with the screen's mode: a sound sent to it as it is (Dolby, DTS) is chosen
        // again once it is back.
        if (choosesMode) tracks.setParameters(tracks.buildUponParameters().setAllowInvalidateSelectionsOnRendererCapabilitiesChange(true))
        return ExoPlayer.Builder(this, renderers)
            .setTrackSelector(tracks)
            .setMediaSourceFactory(
                (if (times == null) DefaultMediaSourceFactory(this) else DefaultMediaSourceFactory(this, times)).setDataSourceFactory(dataSources((application as OndoApplication).subtitleServices.folder, http, diagnosticsSink, readAhead)).apply {
                    // A film or an episode: a refusal or "busy" is not asked again within the second; recovery decides
                    // when (docs/PLAYBACK-RECOVERY.md). A channel keeps Media3's own retries.
                    if (recovery != null) setLoadErrorHandlingPolicy(StreamLoadErrorPolicy(diagnosticsSink))
                },
            )
            .setLoadControl(loadControl())
            // A key frame within 1 s of the target, else the exact position: providers often space key frames
            // 10 s apart, and the closest one can land 5 to 10 s away from a 10 s skip.
            .setSeekParameters(SeekParameters(1_000_000, 1_000_000))
            // Audio focus: pause for a call, lower the volume under a navigation prompt, stop when another
            // app starts playing.
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .build()
            .apply {
                val exoPlayer = this
                // A film on a TV asks the screen for its own frame rate itself ([matchFrameRate]).
                if (matchesFrameRate || choosesMode) setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF)
                // The title's and the profile's languages, before the listener: what the app sets is no choice of the viewer's.
                tracksPlanned = false
                viewerChoseTracks = false
                val (memory, defaults) = titleTracks()
                trackSelectionParameters = TrackPreferences.parameters(trackSelectionParameters, memory, defaults, deviceLanguages())
                trackLearner = TrackLearner().also { it.started(trackSelectionParameters) }
                addListener(object : Player.Listener {
                    // A choice in the panels (or in Media3's phone controls) is kept for the title: its next episodes,
                    // its other versions, a restart (docs/TRACKS.md).
                    override fun onTrackSelectionParametersChanged(parameters: TrackSelectionParameters) {
                        if (player === exoPlayer) tracksChanged(parameters)
                    }

                    // The title's tracks once the stream lists them; the subtitle downloaded for this title as soon as
                    // its track is there.
                    override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                        sayMatch()
                        recordSpecs(tracks)
                        if (player === exoPlayer) planTracks(exoPlayer, tracks)
                        if (!sideLoadPending) return
                        val parameters = SideLoadedSubtitle.select(exoPlayer.trackSelectionParameters, tracks) ?: return
                        sideLoadPending = false
                        sideLoadFresh = false
                        applyTracks(exoPlayer, parameters)
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        val messages = generateSequence<Throwable>(error) { it.cause }.take(4).mapNotNull { it.message }.distinct().toList()
                        reporter.error(error.errorCodeName, messages)
                        // No rating prompt when the viewer is back after an error (docs/RATING.md).
                        (application as OndoApplication).ratePrompt.playbackFailed()
                        clearPlayingNow()
                        handleError(error)
                    }

                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        reporter.isPlaying(isPlaying)
                        sayWhetherItPlays(exoPlayer)
                        if (isPlaying) savePlayingNow()
                        playerView?.keepScreenOn = isPlaying
                        updatePictureInPictureParams()
                    }

                    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                        reporter.playWhenReady(playWhenReady)
                        sayWhetherItPlays(exoPlayer)
                        // Paused (by the viewer, the system, or onStop): playback stopped as it should. Not the
                        // player's own pause while the screen switches its frame rate.
                        if (!playWhenReady && frameRateSwitch !== exoPlayer) clearPlayingNow()
                        if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY) soundLeft(exoPlayer)
                        // The viewer's own pause, not the system's (a call, the audio focus lost, the end of the video).
                        val switches = reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST && livePause(playWhenReady)
                        // A channel that goes on from its archive opens that alone: one connection.
                        if (playWhenReady && player === exoPlayer && !switches) openAfterRest(exoPlayer)
                        if (playWhenReady && player === exoPlayer) holdForScreen(exoPlayer)
                    }

                    override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                        if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                            reporter.seek(oldPosition.positionMs, newPosition.positionMs)
                            // The wait until the picture moves again is not a freeze.
                            health.restart()
                            // Into what the player held at the last sample: a source that drips stays as the viewer kept it.
                            val withinBuffer = newPosition.positionMs >= oldPosition.positionMs && newPosition.positionMs <= bufferedToMs
                            if (player === exoPlayer) recovery?.seeked(newPosition.positionMs, withinBuffer)
                        }
                    }

                    override fun onPlaybackStateChanged(state: Int) {
                        reporter.playbackState(state, exoPlayer.playWhenReady)
                        // Play pressed during a channel's wait prepared what the player held: the address planned opens.
                        if (state == Player.STATE_BUFFERING && player === exoPlayer && liveOpening != null) openLiveAgain()
                        // Resumed after a long pause, or tried again: the refreshes let go meanwhile stop before it plays.
                        sayWhetherItPlays(exoPlayer)
                        if (state == Player.STATE_READY && player === exoPlayer) offerResume(exoPlayer.duration, exoPlayer.isCurrentMediaItemSeekable)
                        if (state != Player.STATE_ENDED) return
                        val watched = recovery
                        if (request.isLive) {
                            reopenLive()
                        } else if (watched != null) {
                            // A film or an episode whose server closed the connection far from the end is not over.
                            if (player === exoPlayer) watched.ended(exoPlayer.currentPosition, exoPlayer.duration.takeIf { it != C.TIME_UNSET && it > 0 })
                        } else {
                            playbackFinished()
                        }
                    }
                })
                addAnalyticsListener(object : AnalyticsListener {
                    override fun onVideoInputFormatChanged(eventTime: AnalyticsListener.EventTime, format: Format, decoderReuseEvaluation: DecoderReuseEvaluation?) {
                        if (choosesMode) filmRateSaid(exoPlayer, format.frameRate) else matchFrameRate(exoPlayer, format.frameRate)
                        savePlayingNow()
                    }

                    override fun onAudioInputFormatChanged(eventTime: AnalyticsListener.EventTime, format: Format, decoderReuseEvaluation: DecoderReuseEvaluation?) =
                        savePlayingNow()

                    override fun onVideoDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
                        videoDecoderName = decoderName
                        savePlayingNow()
                    }

                    override fun onAudioDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
                        audioDecoderName = decoderName
                        savePlayingNow()
                    }

                    override fun onRenderedFirstFrame(eventTime: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) {
                        reporter.firstFrame()
                        // Back from a long pause: the picture kept meanwhile has its successor.
                        if (restingAtMs == null) playerView?.setKeepContentOnPlayerReset(false)
                    }

                    override fun onDroppedVideoFrames(eventTime: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) =
                        reporter.droppedFrames(droppedFrames, elapsedMs)

                    override fun onBandwidthEstimate(eventTime: AnalyticsListener.EventTime, totalLoadTimeMs: Int, totalBytesLoaded: Long, bitrateEstimate: Long) =
                        reporter.bandwidth(bitrateEstimate)
                })
                diagnostics?.attach(exoPlayer)
                playWhenReady = true
            }
    }

    /**
     * The buffer chosen in Settings, no larger than what the app's memory has left ([playerLoadControl]). Automatic
     * keeps Media3's own durations, and waits longer before playing again once the provider has stopped twice.
     */
    private fun loadControl(): LoadControl {
        val heap = bufferRoom.open()
        reporter.note("buffer up to ${bufferRoom.limitBytes / MEGABYTE} MB (app memory ${heap.usedBytes / MEGABYTE} of ${heap.maxBytes / MEGABYTE} MB used)")
        val main = Handler(Looper.getMainLooper())
        return playerLoadControl(request.bufferSeconds, request.isLive, bufferRoom, lateSound) { raisedMs ->
            // From the player's thread: the reporter lives on the main one.
            main.post { reporter.note("second rebuffering: waits ${raisedMs / 1_000} s of video before playing again") }
        }
    }

    /** The memory of the buffer, the same blocks for each player of this screen once the one before gave them back. */
    internal var bufferRoom = BufferRoom()
        private set

    /** How the title playing is asked for, for the reserve's own connection. */
    @Volatile private var filmIdentity = FilmIdentity(DEFAULT_IPTV_USER_AGENT, emptyMap())

    /** What is read of a film ahead of the player, so that a cut of its provider does not stop it (docs/READ-AHEAD.md). */
    private val readAhead by lazy { ReadAhead(DeviceReserve(applicationContext)) { FilmConnection(it, filmIdentity) } }

    /** The storage [request] was made with, unless the viewer turned it off or chose another since (from a small window). */
    private fun chosenStorage(): String? = request.reserveStorage?.takeIf {
        val state = (application as OndoApplication).repository.state.value
        !state.isReady || state.settings.reserveStorage == it
    }

    private var storageWatch: kotlinx.coroutines.Job? = null

    /** The storage the reserve goes on on, for a viewer who chose one: left, and the file erased, as soon as it no longer is. */
    private fun useChosenStorage() {
        val chosen = chosenStorage()
        readAhead.keepOnCard(chosen?.let { ExternalReserve(applicationContext, it) })
        if (chosen == null || storageWatch != null) return
        storageWatch = lifecycleScope.launch {
            (application as OndoApplication).repository.state.collect { if (chosenStorage() == null) readAhead.keepOnCard(null) }
        }
    }

    private val readAheadWatch by lazy { ReadAheadWatch(diagnosticsSink) { reporter.note(it) } }

    private fun watchReserve(exoPlayer: ExoPlayer) {
        val state = readAhead.playing(exoPlayer.duration.takeIf { it != C.TIME_UNSET }, exoPlayer.totalBufferedDuration)
        diagnostics?.reserve = state
        if (state != null && exoPlayer.playWhenReady) readAheadWatch.sample(SystemClock.elapsedRealtime(), state, exoPlayer.totalBufferedDuration)
    }

    /** Android asks for memory (while on screen, up to Android 13 only: the reserve looks by itself too): the reserve is the first to give. */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> readAhead.shrink(atOnce = true)
            level in ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW until ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> readAhead.shrink(atOnce = false)
        }
    }

    /** Twice a second: the buffer keeps to the room the app's memory has; a collection that stopped the app is said. */
    private fun watchMemory(exoPlayer: ExoPlayer) {
        val limit = bufferRoom.limitBytes
        val collected = bufferRoom.sample()
        if (bufferRoom.limitBytes != limit) reporter.note("buffer up to ${bufferRoom.limitBytes / MEGABYTE} MB now")
        bufferRoom.takeFull()?.let {
            reporter.note("app memory full: ${it.usedBytes / MEGABYTE} of ${it.maxBytes / MEGABYTE} MB used, no room to try more than ${bufferRoom.limitBytes / MEGABYTE} MB of buffer")
            BufferDiagnostics.full(diagnosticsSink, exoPlayer, it, bufferRoom)
        }
        if (collected == null) return
        reporter.note("app memory collected: all stopped ${collected.stoppedMs} ms")
        BufferDiagnostics.collected(diagnosticsSink, exoPlayer, collected, bufferRoom)
    }

    /** Where the film was when its player was stopped for a long pause ([restBuffer]); null while it is opened. */
    private var restingAtMs: Long? = null

    /**
     * Paused for so long that the refreshes run again (`OndoRepository.IDLE_PLAYER_MS`): they need the memory, and what the
     * player holds only comes back when it stops. The picture stays; Play opens the film again where it was.
     */
    private fun restBuffer() {
        val exoPlayer = player ?: return
        if (exoPlayer.playWhenReady || exoPlayer.playbackState == Player.STATE_IDLE || exoPlayer.playbackState == Player.STATE_ENDED) return
        saveProgress()
        reporter.note("paused for long: the buffer goes, Play opens the video again")
        restingAtMs = exoPlayer.currentPosition
        playerView?.setKeepContentOnPlayerReset(true)
        bufferRoom.rest()
        // Nothing is opened while it rests: the network coming back is heard once it plays.
        recovery?.suspend()
        exoPlayer.stop()
        readAhead.forget()
    }

    /** Play after a long pause ([restBuffer]): the video opens again where it was, a channel at what is on air. */
    private fun openAfterRest(exoPlayer: ExoPlayer) {
        val position = restingAtMs?.let { exoPlayer.currentPosition } ?: return
        restIsOver()
        health.restart()
        // Said first: a slow opening is judged as one, not as a film that stands still.
        recovery?.opened(position)
        if (request.isLive) exoPlayer.seekToDefaultPosition()
        exoPlayer.prepare()
    }

    private fun restIsOver() {
        if (restingAtMs == null) return
        restingAtMs = null
        if (!behindApp) recovery?.resume()
    }

    /**
     * The player as the remote's keys and the media session drive it: their Play prepares a stopped player first, then
     * plays. After a long pause, it is playing that opens the video ([openAfterRest]).
     */
    private inner class DrivenPlayer(player: ExoPlayer) : ForwardingPlayer(player) {
        override fun prepare() {
            if (restingAtMs == null) super.prepare()
        }
    }

    /** The addresses of what plays: the title's own, or those of the source the viewer switched to. */
    private val playingUrls: List<String> get() = switching.current?.urls ?: request.urls

    /** The end of a movie or an episode: the next episode plays, else it counts as watched, back to the app. */
    private fun playbackFinished() {
        if (nextEpisode != null && !upNextDeclined) {
            playNextEpisode()
        } else {
            saveProgress(ended = true)
            finish()
        }
    }

    /** The recovery of the title in [request], and its sources from nothing. */
    private fun startRecovery() {
        recovery?.cancel()
        sourcesJob?.cancel()
        sourcesJob = null
        switchNoticeJob?.cancel()
        switchNoticeFocused = false
        switching.reset()
        closeResumeOffer()
        elsewhere = request.elsewhere
        recovery = if (request.isLive || request.isReplay) null else RecoveryDriver(lifecycleScope, SystemClock::elapsedRealtime, recoveryHost, diagnostics = diagnosticsSink)
    }

    /**
     * A new player for the title playing (a decoder that no longer works): the controls follow it, and a film paused, by
     * the viewer or the sleep timer, stays paused.
     */
    @VisibleForTesting
    internal fun rebuildPlayer() {
        // Paused a moment by the switch of the screen's frame rate, it is still meant to play.
        val paused = player?.let { !it.playWhenReady && frameRateSwitch !== it } == true
        val speed = player?.playbackParameters
        // The downloaded subtitle that shows is chosen again when the new player opens it ([play]).
        if (sideLoaded != null && player?.let { SideLoadedSubtitle.isChosen(it.trackSelectionParameters) } == true) sideLoadFresh = true
        player?.release()
        bufferRoom = bufferRoom.next()
        session?.release()
        videoDecoderName = null
        audioDecoderName = null
        val exoPlayer = buildPlayer()
        speed?.let { exoPlayer.playbackParameters = it }
        if (paused) exoPlayer.pause()
        player = exoPlayer
        raisedSubtitles?.follow(exoPlayer)
        openSession(exoPlayer)
    }

    /** The title's sources, looked up; tests answer in its place. */
    @VisibleForTesting
    internal var lookUpSources: suspend (PlayRequest) -> Pair<PlaySource, List<PlaySource>>? = { asked ->
        repository.playSources(asked, resources.versionWords()) { label, number -> getString(R.string.version_stream_number, label, number) }
    }

    /** The recovery of the film or the episode playing (tests). */
    @VisibleForTesting
    internal val recoveryForTests: RecoveryDriver? get() = recovery

    /**
     * The source playing is not responding: the title's other sources are looked up (once), and the viewer is asked
     * about the first. Nothing changes until they answer; the source playing keeps being tried meanwhile.
     */
    private fun askAboutAnotherSource() {
        val asked = request
        val pending = sourcesJob
        if (pending != null) {
            if (pending.isCompleted && recovery?.inQuestion == true) offerAnotherSource()
            return
        }
        sourcesJob = lifecycleScope.launch {
            val sources = lookUpSources(asked)
            if (request !== asked) return@launch
            sources?.let { switching.known(it.first, it.second) }
            // Over the error, the sources are listed under Try Again instead. The lookup took a while: the source may
            // play well again, or the sleep timer have fired; then nothing is asked.
            if (recovery?.inQuestion == true) offerAnotherSource()
        }
    }

    /**
     * The question about another source, at once. On a TV the controls and their panels close for it, so that Keep
     * trying has the remote, and they do not open over it until it is answered (Back keeps trying). On a phone it shows
     * over the controls, which stay (the viewer may be scrubbing).
     */
    private fun offerAnotherSource() {
        switching.offer(slow = recovery?.asksSlow == true)
        if (television && switching.asks && controls.shown) controls.hide()
    }

    /**
     * The film's length is read ([durationMs]): the place another version of the same length was left at is offered, once.
     * The film plays on; without an answer the offer goes, after [RESUME_OFFER_MS] on screen: picture in picture, a locked
     * phone, the app behind or a question about the source (which comes first) only put it off. On a TV the controls close
     * for it, as for the other questions. Nothing is offered when the film cannot be moved ([seekable]: a file without an
     * index, where a seek goes back to the beginning).
     */
    @VisibleForTesting
    internal fun offerResume(durationMs: Long, seekable: Boolean) {
        val places = elsewhere ?: return
        if (durationMs == C.TIME_UNSET || durationMs <= 0) return
        elsewhere = null
        if (!seekable) return
        val place = SharedResume.offer(durationMs / 1000.0, places)?.let { (it * 1000).toLong() } ?: return
        resumeOffer = place
        reporter.note("another version's place offered")
        if (television && controls.shown) controls.hide()
        resumeOfferJob = lifecycleScope.launch {
            var left = RESUME_OFFER_MS
            // The film itself past it, it would be a step back.
            while (left > 0 && (player?.currentPosition ?: 0) < place) {
                delay(RESUME_OFFER_STEP_MS)
                val inView = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && !inPictureInPicture && !controls.locked && errorMessage == null
                if (inView && !switching.asks) left -= RESUME_OFFER_STEP_MS
            }
            closeResumeOffer()
        }
    }

    private fun resumeElsewhere() {
        val at = resumeOffer ?: return
        closeResumeOffer()
        player?.seekTo(at)
    }

    private fun closeResumeOffer() {
        resumeOfferJob?.cancel()
        resumeOffer = null
    }

    /** The title's sources are known and the source playing is in question (tests). */
    @VisibleForTesting
    internal fun askAboutAnotherSource(original: PlaySource, others: List<PlaySource>, slow: Boolean = false) {
        switching.known(original, others)
        switching.offer(slow)
        offerAnotherSource()
    }

    /** The notice of a change of source stays a few seconds, longer while the remote is on it. */
    private fun showSwitchNotice() {
        switchNoticeFocused = false
        switchNoticeJob?.cancel()
        switchNoticeJob = lifecycleScope.launch {
            delay(SWITCH_NOTICE_MS)
            closeSwitchNotice()
        }
    }

    private fun closeSwitchNotice() {
        switchNoticeJob?.cancel()
        switchNoticeFocused = false
        switching.dismissNotice()
    }

    private fun play(index: Int, startMs: Long, keepReserve: Boolean = false) {
        val url = playingUrls.getOrNull(index) ?: return
        restoreSubtitleOffset()
        restIsOver()
        if (anotherSource) {
            anotherSource = false
            frameRateAsked = false
            filmRate = null
            pictureTimes?.again()
        }
        // Sync leaves this item's resume point alone while it plays (a live channel has none).
        (application as OndoApplication).repository.playbackStarted(request.progressKey.takeUnless { request.isLive }, holder, request.profileId)
        // A stream that starts (another title, or another address after an error): an earlier error is over.
        (application as OndoApplication).ratePrompt.playbackStarted()
        reporter.attempt(index, url)
        diagnostics?.opened(request, index, url, startMs)
        health.restart()
        // The sound is tried again with each opening.
        hearAgain()
        val item = MediaItem.Builder()
            .setUri(url)
            .apply { if (url.contains(".m3u8", ignoreCase = true)) setMimeType(MimeTypes.APPLICATION_M3U8) }
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(if (request.isLive) request.title else CatalogueMatcher.displayTitle(request.title))
                    .setSubtitle(request.subtitle)
                    .setArtworkUri(request.artworkUrl?.let(android.net.Uri::parse))
                    .build(),
            )
            .setSubtitleConfigurations(listOfNotNull(sideLoaded?.let(SideLoadedSubtitle::configuration)))
            .build()
        // Chosen again after the video is opened again (a retry, another address) only while the viewer keeps it: a
        // later Off or another track stays.
        sideLoadPending = sideLoaded != null && (sideLoadFresh || player?.let { SideLoadedSubtitle.isChosen(it.trackSelectionParameters) } == true)
        // A film's own file only: a channel stays at its edge, a playlist's segments are asked for one by one.
        val file = item.localConfiguration?.let { Util.inferContentTypeForUriAndMimeType(it.uri, it.mimeType) } == C.CONTENT_TYPE_OTHER
        lateSound.film = file && !request.isLive && !request.isReplay
        useChosenStorage()
        readAhead.film(item.localConfiguration?.uri?.takeIf { file && !request.isLive }, keepReserve)
        player?.apply {
            if (request.isLive || startMs <= 0) setMediaItem(item) else setMediaItem(item, startMs)
            prepare()
        }
    }

    /** Another title while the player is open (or in Picture-in-Picture). */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val next = intent.playRequest() ?: return
        // Another profile's playback: the channel before is not its own to go back to.
        if (next.profileId != request.profileId) lastChannel = null
        switchTo(next)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val position = player?.takeIf { !request.isLive }?.currentPosition ?: 0
        val current = if (position > 0) request.copy(startPositionMs = position, elsewhere = null) else request
        outState.putString(EXTRA_REQUEST, Json.encodeToString(PlayRequest.serializer(), current))
    }

    /** Plays [next] instead of what plays now (the progress of the current one is saved first). */
    @VisibleForTesting
    internal fun switchTo(next: PlayRequest, ended: Boolean = false) {
        saveProgress(ended)
        settleSubtitleOffset()
        diagnostics?.asked(if (next.isLive) "zap" else "next")
        request = next
        // The channel zapped to is the one to open again from the recent apps.
        setIntent(PlayerActivity.intent(this, next))
        urlIndex = 0
        // Zapping never waits: the wait of the channel left goes with it.
        cancelLiveReconnection()
        liveRecovery.reset()
        stuckPlayer.reset()
        startRecovery()
        livePausedAt = null
        frameRateAsked = false
        anotherSource = false
        filmRate = null
        endScreenWait()
        screenSwitchedAt = null
        // A channel, or the setting turned off meanwhile: the screen's own mode. Another film keeps the mode until its rate is known.
        if (!choosesMode) askMode(0)
        nextEpisode = repository.nextEpisode(next)
        episodes = episodeList(next)
        startOnlineSubtitles()
        upNext = null
        upNextDeclined = false
        declineUpNextOnBack.isEnabled = false
        errorMessage = null
        shownReport = null
        // The controls and their panels belong to the player that goes: the channel's banner shows instead.
        controls.hide()
        player?.release()
        bufferRoom = bufferRoom.next()
        session?.release()
        videoDecoderName = null
        audioDecoderName = null
        reporter = PlaybackReporter(request, SystemClock::elapsedRealtime)
        resetHealth()
        val exoPlayer = buildPlayer()
        player = exoPlayer
        raisedSubtitles?.follow(exoPlayer)
        play(0, request.startPositionMs)
        recovery?.opened(request.startPositionMs)
        openSession(exoPlayer)
    }

    /**
     * The media session: system media controls, remotes and voice commands. On a TV it lives only while the player is
     * on screen: a video app offers no system controls once the user has left it, the video being paused (TV-NP).
     */
    private fun openSession(exoPlayer: ExoPlayer) {
        session?.release()
        // Media3 refuses two sessions of one ID: a player opened just after another was closed is created before
        // Android destroys the closed one, which still holds its session then.
        session = MediaSession.Builder(this, DrivenPlayer(exoPlayer)).setId("player-${++sessionCount}").build()
    }

    /** Whether the media session is open (tests). */
    @VisibleForTesting
    internal val hasMediaSession: Boolean get() = session != null

    override fun onStart() {
        super.onStart()
        readAhead.suspend(false)
        if (player != null) (application as OndoApplication).repository.playbackStarted(request.progressKey.takeUnless { request.isLive }, holder, request.profileId)
        // What recovery was waiting to open when the app left the screen. Resting after a long pause, nothing is, and its
        // last picture went with the screen: the controls say what is there.
        if (restingAtMs == null) recovery?.resume() else controls.show()
        behindApp = false
        screenComesBack()
        if (liveOpening != null) openLiveAgain()
        if (television && session == null) player?.let(::openSession)
    }

    /**
     * Every key reaches the remote's handling first, before the focused control. Activity.dispatchKeyEvent is public
     * Android API; AndroidX's ComponentActivity only marks its own override as internal to its libraries.
     */
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val recorder = uiRecorder ?: return remoteKey(event) || super.dispatchKeyEvent(event)
        return recorder.key(event) { remoteKey(event) || super.dispatchKeyEvent(event) }
    }

    /** A key of the remote or a keyboard ([RemoteKeys]); false when it does what it does by default. */
    private fun remoteKey(event: KeyEvent): Boolean {
        if (inPictureInPicture) return false
        if (event.action == KeyEvent.ACTION_UP) return handledKeys.remove(event.keyCode)
        if (event.action != KeyEvent.ACTION_DOWN) return false
        val exoPlayer = player ?: return false
        if (reachesSwitchNotice(event)) {
            handledKeys += event.keyCode
            return true
        }
        if (switchKeys(event)) return false
        // Up next on a TV: OK plays the next episode now.
        if (television && upNext != null && !controls.shown && (event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == KeyEvent.KEYCODE_ENTER)) {
            playNextEpisode()
            handledKeys += event.keyCode
            return true
        }
        // Each key keeps the controls a while longer.
        controls.touch()
        // A replay keeps its channel: the channel keys go on from it.
        val zapping = request.channelId != null
        if (scrollsTitleData(event, zapping)) return true
        val action = RemoteKeys.action(event.keyCode, controlsShown, zapping, exoPlayer.isCurrentMediaItemSeekable, episodes = episodes != null)
            ?: return television && showsControlsFor(event)
        // A stream that failed: OK presses Try Again; the channel keys still lead to another channel.
        val changesChannel = action is RemoteAction.Digit || action == RemoteAction.NextChannel ||
            action == RemoteAction.PreviousChannel || action == RemoteAction.LastChannel
        if (errorMessage != null && !changesChannel) return false
        // A key held down repeats: seeking goes on, the rest happens once per press (each channel builds a new player).
        val seeks = action == RemoteAction.SeekBack || action == RemoteAction.SeekForward
        // Under a question, Play/Pause, rewind and forward neither pause nor move the film; Play resumes one paused before
        // (not prepared here: a film being opened again is recovery's). The arrows, OK and Back answer the question.
        if (television && questionShown && RemoteKeys.heldByQuestion(action)) {
            if (action == RemoteAction.Play || action == RemoteAction.TogglePlay) exoPlayer.play()
            handledKeys += event.keyCode
            return true
        }
        if (event.repeatCount > 0 && !seeks) return true
        when (action) {
            RemoteAction.TogglePlay -> {
                Util.handlePlayPauseButtonAction(DrivenPlayer(exoPlayer))
                showControls()
            }
            RemoteAction.Play -> Util.handlePlayButtonAction(DrivenPlayer(exoPlayer))
            RemoteAction.Pause -> Util.handlePauseButtonAction(exoPlayer)
            // 10 s, where the video lands shown a moment on a TV (the controls stay hidden: the next press skips again).
            RemoteAction.SeekBack -> controls.skip(exoPlayer, -PlayerControls.SKIP_MS)
            RemoteAction.SeekForward -> controls.skip(exoPlayer, PlayerControls.SKIP_MS)
            RemoteAction.NextChannel -> zap(1)
            RemoteAction.PreviousChannel -> zap(-1)
            RemoteAction.LastChannel -> backToLastChannel()
            RemoteAction.ShowControls -> showControls()
            RemoteAction.ShowEpisodes -> if (!television || !questionShown) {
                player?.let(controls::refresh)
                controls.showEpisodes()
            }
            RemoteAction.HideControls -> hideControls()
            RemoteAction.Subtitles -> showControls(PlayerPanel.SUBTITLES)
            RemoteAction.Audio -> showControls(PlayerPanel.AUDIO)
            is RemoteAction.Digit -> typeDigit(action.value)
        }
        handledKeys += event.keyCode
        return true
    }

    /**
     * On a TV with the controls hidden, the keys that belong to the question about another source (its buttons have the
     * focus: the arrows and OK are theirs), or to the notice of a change once Up reached its Back to the previous
     * version. The video goes on meanwhile; every other key keeps its meaning.
     */
    private fun switchKeys(event: KeyEvent): Boolean {
        if (!television || controls.shown || errorMessage != null) return false
        val moves = event.keyCode == KeyEvent.KEYCODE_DPAD_UP || event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN ||
            event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT || event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
        val presses = event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == KeyEvent.KEYCODE_ENTER || event.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
        if (questionShown) return moves || presses
        return switching.notice != null && switchNoticeFocused && (moves || presses)
    }

    /**
     * On a TV, Up reaches the notice of a change of source at the top, which then stays while the remote is on it: OK
     * goes back to the previous version, Back closes it. Until then the remote's keys keep their meaning (a second OK
     * after "Switch" does not undo it).
     */
    private fun reachesSwitchNotice(event: KeyEvent): Boolean {
        if (!television || controls.shown || errorMessage != null || event.keyCode != KeyEvent.KEYCODE_DPAD_UP) return false
        if (questionShown || switching.notice == null || switchNoticeFocused) return false
        switchNoticeFocused = true
        switchNoticeJob?.cancel()
        return true
    }

    /**
     * The title data panel shown (More, Stream Statistics) on a film or an episode, the controls hidden: Up and Down
     * scroll it while it can still move that way (held, they go on); at its top Up, at its bottom Down, do what they do
     * without it (the controls, the Episodes row). A channel keeps them for zapping.
     */
    private fun scrollsTitleData(event: KeyEvent, zapping: Boolean): Boolean {
        if (!television || zapping || controlsShown || !showsStatistics) return false
        val (scroll, scope) = titleDataScroll ?: return false
        val down = TitleDataScrolling.direction(event.keyCode) ?: return false
        if (!TitleDataScrolling.canScroll(scroll, down)) return false
        scope.launch { TitleDataScrolling.step(scroll, down) }
        handledKeys += event.keyCode
        return true
    }

    /** The scroll of the title data panel on screen and its composition's scope; null while it is not. */
    private var titleDataScroll: Pair<ScrollState, CoroutineScope>? = null

    /**
     * On a TV with the controls hidden, a key with nothing else to do shows them; not the system's keys (Back, the
     * volume…), which do what they do.
     */
    private fun showsControlsFor(event: KeyEvent): Boolean {
        if (controlsShown || errorMessage != null || event.isSystem || KeyEvent.isModifierKey(event.keyCode) || event.repeatCount > 0) return false
        showControls()
        handledKeys += event.keyCode
        return true
    }

    private val repository get() = (application as OndoApplication).repository

    /**
     * A film's tracks are known: what its stream is made of is kept for its page (`MeasuredSpecs`), written off the main
     * thread. Its own stream only: not a fallback's (another version's address, [urlIndex] past the first), not a channel.
     */
    private fun recordSpecs(tracks: androidx.media3.common.Tracks) {
        // Another source the viewer switched to is another stream: its specs are not this film's.
        if (switching.switched) return
        val (playlistId, movieId) = MeasuredTracks.recordedFilm(request, urlIndex) ?: return
        val specs = MeasuredTracks.specs(tracks) ?: return
        // Once read, a stream is read again only when its picture grew (an adaptive stream climbing), not on every change
        // of its tracks (the viewer picking another sound or subtitles).
        val key = request.progressKey
        val area = (specs.width ?: 0).toLong() * (specs.height ?: 0)
        if (key == recordedKey && area <= recordedArea) return
        recordedKey = key
        recordedArea = area
        repository.recordMeasuredSpecs(playlistId, movieId, specs)
    }

    /** The stream whose specs were recorded last, and its picture's size then ([recordSpecs]). */
    private var recordedKey: String? = null
    private var recordedArea = 0L

    /** What chose the sound and subtitles, for Live diagnostics: "stream", "remembered", "setting" or "viewer". */
    private var tracksWhy = "stream"
    private var matchJob: Job? = null
    private var matched: String? = null

    /**
     * The stream lists its tracks: what the app said of the title against what they hold ([PlaybackMatch]), once per
     * stream and once it plays; only in a build with diagnostics. Before [recordSpecs]: what the title's page showed.
     */
    private fun sayMatch() {
        val bound = diagnostics ?: return
        val playing = "${request.progressKey ?: request.channelId}|$urlIndex|${switching.switched}"
        if (playing == matched) return
        matched = playing
        val before = repository.state.value
        val switched = switching.switched
        val opened = request
        matchJob?.cancel()
        matchJob = lifecycleScope.launch {
            delay(MATCH_AFTER_MS)
            // A stream slow to open: its tracks are waited for.
            while (player?.currentTracks?.isEmpty() != false) {
                if (diagnostics !== bound) return@launch
                delay(1_000)
            }
            val tracks = player?.currentTracks ?: return@launch
            val why = if (viewerChoseTracks) "viewer" else tracksWhy
            withContext(Dispatchers.Default) {
                val said = runCatching { PlaybackMatch.of(before, opened, tracks, why, switched) }
                    .getOrElse { arrayOf<Pair<String, Any?>>("failed" to Word(it.javaClass.name)) }
                bound.event(DiagEvent.PLAYBACK_MATCH, *said)
            }
        }
    }

    /** The channel [by] places after (or before) this one in Live TV. */
    private fun zap(by: Int) {
        val from = request.channelId ?: return
        ChannelZapping.step(UiMappers.zappingChannels(repository.state.value), from, by)?.let(::playChannel)
    }

    /** The channel of a number typed on the remote, or a word that there is none. */
    private fun zapTo(number: Int) {
        val channel = ChannelZapping.byNumber(UiMappers.zappingChannels(repository.state.value), number)
        if (channel == null) showBanner(ChannelBanner(getString(R.string.no_channel_number, number), null)) else playChannel(channel)
    }

    /** The Channels list of a live channel's controls: the channels zapped through, with the programme on now. */
    private val channelList = ChannelList(
        load = {
            val state = repository.state.value
            val now = System.currentTimeMillis()
            UiMappers.zappingChannels(state).map { channel ->
                ChannelChoice(channel.id, channel.number, channel.name, state.guide?.current(channel, now)?.title, playing = channel.id == request.channelId)
            }
        },
        onChoose = { id -> UiMappers.zappingChannels(repository.state.value).firstOrNull { it.id == id }?.let(::playChannel) },
    )

    private fun playChannel(channel: Channel) {
        // The channel on now: nothing to change. From its replay, it plays live again.
        if (channel.id == request.channelId && request.isLive) return
        val next = repository.playRequest(channel, request.profileId) ?: return
        // Last channel goes back into a replay where it was.
        lastChannel = if (request.isReplay) request.copy(startPositionMs = player?.currentPosition ?: 0) else request
        switchTo(next)
        val now = repository.state.value.guide?.current(channel, System.currentTimeMillis())?.title
        showBanner(ChannelBanner(listOfNotNull(channel.number?.toString(), channel.name).joinToString("  "), now))
    }

    private fun backToLastChannel() {
        val previous = lastChannel ?: return
        // A replay is left where it was, as playChannel keeps it.
        lastChannel = if (request.isReplay) request.copy(startPositionMs = player?.currentPosition ?: 0) else request
        switchTo(previous)
        showBanner(ChannelBanner(previous.title, null))
    }

    private fun typeDigit(digit: Int) {
        val complete = numberEntry.add(digit)
        typedNumber = numberEntry.typed
        numberJob?.cancel()
        if (complete != null) {
            zapTo(complete)
            return
        }
        numberJob = lifecycleScope.launch {
            delay(ChannelNumberEntry.WAIT_MS)
            typedNumber = ""
            numberEntry.finish()?.let(::zapTo)
        }
    }

    @VisibleForTesting
    internal fun showBanner(value: ChannelBanner) {
        banner = value
        bannerJob?.cancel()
        bannerJob = lifecycleScope.launch {
            delay(4_000)
            banner = null
        }
    }

    private fun retry() {
        errorMessage = null
        reporter.retry()
        // It plays, even paused before (and a channel from now, not from where it was paused).
        livePausedAt = null
        stuckPlayer.reset()
        player?.play()
        // A film or an episode: the same source again, where it was, its tries from nothing.
        recovery?.let {
            it.reopen(it.resumeMs)
            return
        }
        urlIndex = 0
        cancelLiveReconnection()
        liveRecovery.reset()
        play(0, if (request.isLive) 0 else player?.currentPosition ?: 0)
    }

    private val hasNextAddress: Boolean get() = urlIndex + 1 < playingUrls.size

    /** Another address of the title (format or version of the channel); a channel's, after the wait of [liveRecovery]. */
    private fun playNextAddress(afterMs: Long = 0) {
        if (request.isLive) {
            reconnectLive(urlIndex + 1, afterMs)
            return
        }
        urlIndex += 1
        liveRecovery.addressChanged()
        play(urlIndex, player?.currentPosition ?: 0)
    }

    /**
     * A live stream has no end: its server closed the connection ([LiveRecovery]). It is opened again from its address,
     * not sought in what the player kept: an HLS playlist that got an end mark would only replay its last segments.
     */
    @VisibleForTesting
    internal fun reopenLive() {
        cancelLiveReconnection()
        when (val step = liveRecovery.ended(hasNextAddress)) {
            is LiveRecovery.Step.Reconnect -> {
                reporter.note("live stream ended: reconnection ${liveRecovery.count} of ${liveRecovery.of} in ${step.afterMs / 1_000.0} s")
                reconnectLive(urlIndex, step.afterMs)
            }
            is LiveRecovery.Step.NextAddress -> {
                reporter.note("live stream ended again: next address in ${step.afterMs / 1_000.0} s")
                playNextAddress(step.afterMs)
            }
            else -> {
                reporter.note("live stream ended again: error shown")
                player?.stop()
                showError(getString(R.string.error_channel_keeps_stopping))
            }
        }
    }

    /** The address a live channel opens again once its wait is over; null while none is waiting. */
    private var liveOpening: Int? = null
    private var liveReconnection: Job? = null

    /** The line at the top while a live channel reconnects; it goes when the channel plays, or fails. */
    private var liveNotice by mutableStateOf<RecoveryNotice?>(null)

    /** The app is not on screen (nor in Picture-in-Picture): nothing is opened, a channel's reconnection waits for it. */
    private var behindApp = false

    /**
     * A live channel that stopped opens again at its address [index]: at once, or in [afterMs] with a line that says so,
     * its connection closed meanwhile.
     */
    private fun reconnectLive(index: Int, afterMs: Long) {
        liveReconnection?.cancel()
        if (afterMs <= 0 && !behindApp) {
            liveOpening = index
            openLiveAgain()
            return
        }
        player?.stop()
        liveOpening = index
        if (liveRecovery.count > 0) liveNotice = RecoveryNotice.Reconnecting(liveRecovery.count, liveRecovery.of)
        if (behindApp) return
        liveReconnection = lifecycleScope.launch {
            delay(afterMs)
            openLiveAgain()
        }
    }

    private fun openLiveAgain() {
        val index = liveOpening ?: return
        liveReconnection?.cancel()
        liveReconnection = null
        liveOpening = null
        urlIndex = index
        liveRecovery.addressChanged()
        play(index, 0)
    }

    /** Renderers in place of Media3's, set before a player is built (tests). */
    @VisibleForTesting
    internal var renderersForTests: RenderersFactory? = null

    private val stuckPlayer = StuckPlayer()

    /** The player whose sound the app turned off ([playWithoutSound]), not the viewer. */
    private var soundLeftOut: ExoPlayer? = null
    private var withoutSound by mutableStateOf(false)
    private var withoutSoundJob: Job? = null

    /** Twice a second: the player stands still with enough of the stream ahead ([StuckPlayer]). */
    private fun watchStuck(exoPlayer: ExoPlayer, playing: Boolean) {
        // Being opened again, or the error is on screen: nothing to watch.
        val watched = playing && errorMessage == null && liveOpening == null && recovery?.isPlaying != false
        val verdict = stuckPlayer.sample(StuckSamples.of(exoPlayer, SystemClock.elapsedRealtime(), mediaSeconds(exoPlayer), watched, request.isLive))
        if (verdict == StuckPlayer.Verdict.FINE) return
        reporter.note("stuck with ${exoPlayer.totalBufferedDuration / 1_000} s ahead: $verdict")
        StuckSamples.tell(diagnosticsSink, exoPlayer, verdict)
        if (verdict == StuckPlayer.Verdict.WITHOUT_SOUND) {
            playWithoutSound(exoPlayer)
            return
        }
        recovery?.let {
            it.error(RecoveryFault.STUCK)
            return
        }
        // A channel, or a replay.
        when (val step = liveRecovery.stuck(hasNextAddress, exoPlayer.isCurrentMediaItemSeekable)) {
            LiveRecovery.Step.Nudge -> nudgePlayer()
            LiveRecovery.Step.NewPlayer -> {
                val position = if (request.isLive) 0 else exoPlayer.currentPosition
                rebuildPlayer()
                play(urlIndex, position, keepReserve = true)
            }
            is LiveRecovery.Step.NextAddress -> playNextAddress(step.afterMs)
            else -> {
                exoPlayer.stop()
                showError(getString(R.string.error_generic))
            }
        }
    }

    /** Half a second on, in what is loaded: never the very position, where Media3 skips a seek. */
    private fun nudgePlayer() {
        errorMessage = null
        val stuck = player ?: return
        if (stuck.isCurrentMediaItemSeekable) {
            stuck.seekTo(stuck.currentPosition + NUDGE_MS)
        } else {
            stuck.stop()
            stuck.prepare()
        }
    }

    /** The picture goes on without the sound that does not come; the Audio panel, or the next opening, tries it again. */
    private fun playWithoutSound(exoPlayer: ExoPlayer) {
        soundLeftOut = exoPlayer
        applyTracks(exoPlayer, exoPlayer.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).build())
        withoutSound = true
        withoutSoundJob?.cancel()
        withoutSoundJob = lifecycleScope.launch {
            delay(SWITCH_NOTICE_MS)
            withoutSound = false
        }
    }

    private fun hearAgain() {
        withoutSoundJob?.cancel()
        withoutSound = false
        val silenced = soundLeftOut ?: return
        soundLeftOut = null
        if (silenced === player) applyTracks(silenced, silenced.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false).build())
    }

    private fun cancelLiveReconnection() {
        liveReconnection?.cancel()
        liveReconnection = null
        liveOpening = null
        liveNotice = null
    }

    /** The HTTP status of the last error, when it was the provider's answer. */
    private var refusedWith: Int? = null

    @VisibleForTesting
    internal fun handleError(error: PlaybackException) {
        refusedWith = httpStatus(error)
        // A film or an episode: the same source again after a wait, never another one by itself.
        recovery?.let {
            val (fault, retryAfter) = recoveryFault(error)
            it.error(fault, retryAfter)
            return
        }
        // A live stream fell behind its window: back to the live edge, a few times in a row at most.
        if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
            when (val step = liveRecovery.behindWindow(SystemClock.elapsedRealtime(), hasNextAddress)) {
                LiveRecovery.Step.BackToLiveEdge -> {
                    reporter.note("behind the live window: back to the live edge")
                    player?.apply {
                        seekToDefaultPosition()
                        prepare()
                    }
                    return
                }
                is LiveRecovery.Step.NextAddress -> {
                    reporter.note("behind the live window again: next address")
                    playNextAddress(step.afterMs)
                    return
                }
                else -> {
                    reporter.note("behind the live window again: error shown")
                    showError(getString(R.string.error_generic))
                    return
                }
            }
        }
        if (request.isLive) {
            when (val step = liveRecovery.failed(hasNextAddress)) {
                // A channel that played and lost its connection: opened again from its first address.
                is LiveRecovery.Step.Reconnect -> {
                    reporter.note("live stream failed: reconnection ${liveRecovery.count} of ${liveRecovery.of} in ${step.afterMs / 1_000.0} s")
                    reconnectLive(0, step.afterMs)
                    return
                }
                is LiveRecovery.Step.NextAddress -> {
                    reporter.note("live stream failed: next address in ${step.afterMs / 1_000.0} s")
                    playNextAddress(step.afterMs)
                    return
                }
                else -> Unit
            }
        } else if (hasNextAddress) {
            // Another address (format or version) before giving up.
            reporter.note("fallback to the next address")
            playNextAddress()
            return
        }
        val (message, cause) = when (error.errorCode) {
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> refusalMessage(refusedWith, request.isLive) to "provider refused"
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> R.string.error_network to "network"
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED -> R.string.error_format to "format"
            else -> R.string.error_generic to "other"
        }
        reporter.note("no address left: error shown ($cause)")
        showError(getString(message))
    }

    /**
     * Whether the player holds the refreshes for as long as it goes on (docs/PLAYBACK-RECOVERY.md): it plays, or waits for the
     * network or a reconnection to, until its error; not paused, nor at the end of its film.
     */
    private fun sayWhetherItPlays(from: ExoPlayer) {
        // Not a player let go meanwhile (another title's took its place).
        if (player !== from) return
        val plays = from.isPlaying || (from.playWhenReady && from.playbackState != Player.STATE_ENDED && errorMessage == null)
        (application as OndoApplication).repository.playerPlaying(plays, holder)
    }

    /** The error and Try Again, alone on screen: the controls go. */
    private fun showError(message: String) {
        cancelLiveReconnection()
        controls.hide()
        errorMessage = message
        (application as OndoApplication).repository.playerFailed(holder)
    }

    /** A new title: its freezes and counters start from nothing. */
    private fun resetHealth() {
        health = PlaybackHealth()
        healthStart = SystemClock.elapsedRealtime()
        decoder = null
        shownBefore = 0
        lostBefore = 0
        if (showsStatistics) statistics = currentStatistics()
    }

    /** Twice a second: what arrived, where the picture is, the pictures shown and lost. */
    private fun sampleHealth() {
        val exoPlayer = player ?: return
        watchMemory(exoPlayer)
        watchReserve(exoPlayer)
        val playing = exoPlayer.playWhenReady && exoPlayer.playerError == null &&
            exoPlayer.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE &&
            (exoPlayer.playbackState == Player.STATE_READY || exoPlayer.playbackState == Player.STATE_BUFFERING)
        val (shown, lost) = pictureCounts(exoPlayer)
        health.add(
            PlaybackSample(
                clock = (SystemClock.elapsedRealtime() - healthStart) / 1_000.0,
                mediaTime = if (playing) mediaSeconds(exoPlayer) else null,
                receivedBytes = playerBytes.get(),
                displayedPictures = shown,
                lostPictures = lost,
                isPlaying = playing,
            ),
        )
        if (showsStatistics) statistics = currentStatistics()
        // The watchdogs of a film or an episode: paused by the viewer or the system, none runs.
        val wantsToPlay = exoPlayer.playWhenReady && exoPlayer.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE
        recovery?.sample(exoPlayer.currentPosition, receivedBytes.get(), wantsToPlay)
        if (recovery == null) sampleLive(exoPlayer, playing, wantsToPlay)
        watchStuck(exoPlayer, playing)
        bufferedToMs = exoPlayer.bufferedPosition
    }

    /** Where the player's buffer ended at the last sample ([sampleHealth]). */
    @VisibleForTesting
    internal var bufferedToMs = 0L

    /** Where a live channel was at the last sample: its pictures moved since when it is further ([LiveRecovery.moved]). */
    private var liveSeconds = 0.0

    private fun sampleLive(exoPlayer: ExoPlayer, playing: Boolean, wantsToPlay: Boolean) {
        val seconds = mediaSeconds(exoPlayer)
        if (exoPlayer.playbackState == Player.STATE_READY) {
            liveNotice = null
            if (playing && seconds > liveSeconds) liveRecovery.moved(SystemClock.elapsedRealtime())
        }
        liveSeconds = seconds
        // Each opening goes through the player's own retries and time limits: all of them together end here.
        if (request.isLive && errorMessage == null && liveRecovery.tooLong(SystemClock.elapsedRealtime(), wantsToPlay)) {
            reporter.note("live stream: nothing for ${LiveRecovery.STILL_MS / 1_000} s, error shown")
            exoPlayer.stop()
            showError(getString(R.string.error_channel_keeps_stopping))
        }
    }

    /**
     * The position in the stream itself, in seconds: a live channel's position in its window steps back each time
     * the window moves on, the stream's own position does not.
     */
    private fun mediaSeconds(exoPlayer: ExoPlayer): Double {
        val timeline = exoPlayer.currentTimeline
        val periodStartMs = if (timeline.isEmpty) 0 else timeline.getPeriod(exoPlayer.currentPeriodIndex, period).positionInWindowMs
        return (exoPlayer.currentPosition - periodStartMs) / 1_000.0
    }

    /** Pictures shown and lost since the title opened, across the decoders the player made meanwhile. */
    private fun pictureCounts(exoPlayer: ExoPlayer): Pair<Long, Long> {
        val counters = exoPlayer.videoDecoderCounters
        if (counters != null && counters !== decoder) {
            decoder?.let { previous ->
                previous.ensureUpdated()
                shownBefore += previous.renderedOutputBufferCount
                lostBefore += previous.droppedBufferCount
            }
            decoder = counters
        }
        val current = decoder ?: return shownBefore to lostBefore
        current.ensureUpdated()
        return shownBefore + current.renderedOutputBufferCount to lostBefore + current.droppedBufferCount
    }

    private fun currentStatistics(): StreamStatistics = StreamStatistics.of(
        health,
        engine = "ExoPlayer",
        format = playingUrls.getOrNull(urlIndex)?.let(MediaFormat::label),
        video = player?.videoSize?.takeIf { it.width > 0 && it.height > 0 }?.let { "${it.width}×${it.height}" },
        locale = resources.configuration.locales[0],
    )

    /**
     * What the provider calls [played] and its versions (TitleData), once the catalogue is read; off the main thread.
     * Never in the problem report, which promises no title.
     */
    private suspend fun titleDataOf(played: PlayRequest): TitleData? {
        // A film or an episode only: a channel has no title data.
        val key = played.progressKey?.split('|')?.takeIf { it.size == 4 }?.let { parts ->
            when (parts[1]) {
                ItemKind.MOVIE.name -> "m-" + parts[2]
                ItemKind.SERIES.name -> "s-" + parts[2]
                else -> null
            }
        } ?: return null
        val state = repository.state.value.takeIf(::catalogueRead) ?: repository.state.first { catalogueRead(it) }
        val words = resources.versionWords()
        return withContext(Dispatchers.Default) {
            val matched = runCatching { repository.keptPosterFacts()[key]?.tmdbId }.getOrNull()
            // The sound output of the moment (an amplifier switched on, another HDMI route), read here, off the main thread.
            val display = PictureSupportProbe.facts?.let { facts -> AudioOutput.read(applicationContext)?.let { facts.copy(audioOutput = it) } ?: facts }
            TitleData.of(state, played.progressKey, played.title, words, matched, display = display)
        }
    }

    /** The report of this playback, as it stands now. */
    private fun problemReport(): String {
        val exoPlayer = player
        val snapshot = PlaybackReporter.PlayerSnapshot(
            app = "Ondo ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
            system = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}",
            engine = "Media3 ${MediaLibraryInfo.VERSION}",
            bufferInUse = PlaybackBuffer.durations(request.bufferSeconds) ?: MEDIA3_BUFFER,
            video = exoPlayer?.videoSize?.takeIf { it.width > 0 && it.height > 0 }?.let { "${it.width}×${it.height}" },
            durationMs = exoPlayer?.duration?.takeIf { it != C.TIME_UNSET },
            positionMs = exoPlayer?.currentPosition,
            state = describeState(exoPlayer),
            statistics = exoPlayer?.let(::statistics).orEmpty(),
        )
        return reporter.report(snapshot)
    }

    private fun describeState(exoPlayer: ExoPlayer?): String {
        exoPlayer ?: return "no player"
        exoPlayer.playerError?.let { return "failed: ${it.errorCodeName}" }
        return when (exoPlayer.playbackState) {
            Player.STATE_IDLE -> "idle"
            Player.STATE_BUFFERING -> if (exoPlayer.playWhenReady) "buffering" else "buffering, paused"
            Player.STATE_ENDED -> "ended"
            else -> if (exoPlayer.isPlaying) "playing" else "paused"
        }
    }

    /**
     * The formats played, the decoder's frame counts, what is buffered ahead, then the colours, the decoders, tunneling,
     * the memory and the device's thermal status ([PlaybackDetails]).
     */
    private fun statistics(exoPlayer: ExoPlayer): List<String> = listOfNotNull(
        exoPlayer.videoFormat?.let { format ->
            "Video: " + listOfNotNull(
                format.sampleMimeType,
                format.codecs,
                format.frameRate.takeIf { it > 0 }?.let { String.format(Locale.ROOT, "%.2f fps", it) },
                format.bitrate.takeIf { it > 0 }?.let { PlaybackReporter.megabits(it.toLong()) },
            ).joinToString(", ")
        },
        exoPlayer.audioFormat?.let { format ->
            "Audio: " + listOfNotNull(
                format.sampleMimeType,
                format.codecs,
                format.channelCount.takeIf { it > 0 }?.let { "$it channels" },
                format.sampleRate.takeIf { it > 0 }?.let { "$it Hz" },
            ).joinToString(", ")
        },
        exoPlayer.videoDecoderCounters?.let { counters ->
            counters.ensureUpdated()
            "Video decoder: ${counters.renderedOutputBufferCount} frames shown, ${counters.droppedBufferCount} dropped, ${counters.skippedOutputBufferCount} skipped"
        },
        "Buffered ahead: ${PlaybackReporter.seconds(exoPlayer.totalBufferedDuration)} s",
    ) + listOfNotNull(
        exoPlayer.videoFormat?.let(PlaybackDetails::colour),
        PlaybackDetails.decoders(videoDecoderName, audioDecoderName),
        "Tunneling: ${if (tunneling(exoPlayer)) "on" else "off"}",
    ) + PlaybackDetails.system(this)

    /** Whether the player asks the TV for tunneled playback (decoder and screen joined, the app out of the loop). */
    private fun tunneling(exoPlayer: ExoPlayer): Boolean = (exoPlayer.trackSelector as? DefaultTrackSelector)?.parameters?.tunnelingEnabled == true

    /**
     * Rewrites the record of what plays ([PlayingNow]) while the player is meant to play: the formats, decoders and
     * buffer from the player (main thread), then the memory and temperature and the write on the record's own thread.
     * No address, provider or title goes in.
     */
    private fun savePlayingNow() {
        val exoPlayer = player ?: return
        val state = exoPlayer.playbackState
        val meantToPlay = exoPlayer.playWhenReady || frameRateSwitch === exoPlayer
        if (!meantToPlay || (state != Player.STATE_BUFFERING && state != Player.STATE_READY)) return
        val lines = listOfNotNull(
            "Playing: " + (request.kind ?: if (request.isLive) "live channel" else "film"),
            exoPlayer.videoFormat?.let(PlaybackDetails::video),
            exoPlayer.videoFormat?.let(PlaybackDetails::colour),
            exoPlayer.audioFormat?.let(PlaybackDetails::audio),
            PlaybackDetails.decoders(videoDecoderName, audioDecoderName),
            "Tunneling: ${if (tunneling(exoPlayer)) "on" else "off"}",
            "Buffer: ${if (request.bufferSeconds > 0) "${request.bufferSeconds} s" else "automatic"}, up to ${bufferRoom.limitBytes / MEGABYTE} MB",
        )
        val context = applicationContext
        PlayingNow.later {
            val details = (lines + PlaybackDetails.system(context)).joinToString("\n")
            PlayingNow.save(context.playingNowFile, PlayingNow.Record(System.currentTimeMillis(), context.bootCount(), details))
        }
    }

    /** Playback stopped as it should: no record is left for the next start. */
    private fun clearPlayingNow() {
        val context = applicationContext
        PlayingNow.clearLater { context.playingNowFile }
    }

    private fun copyReport(report: String) {
        getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(getString(R.string.problem_report), report))
    }

    /** An app on the device can take a shared text (not always so on a TV). */
    private val canShare by lazy { Intent(Intent.ACTION_SEND).setType("text/plain").resolveActivity(packageManager) != null }

    private fun shareReport(report: String) {
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, getString(R.string.playback_report_subject))
            .putExtra(Intent.EXTRA_TEXT, report)
        startOrIgnore(Intent.createChooser(send, null))
    }

    private fun startOrIgnore(intent: Intent) {
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            // Nothing on the device can open it: Copy Report still works.
        }
    }

    private fun saveProgress(ended: Boolean = false) {
        val exoPlayer = player ?: return
        val key = request.progressKey ?: return
        if (request.isLive) return
        val duration = exoPlayer.duration
        if (duration == C.TIME_UNSET || duration <= 0) return
        val position = if (ended) duration else exoPlayer.currentPosition
        // Stopped for a long pause: said as it stopped, with the chapters its tracks had.
        if (!ended && position == restingAtMs) return
        val creditsStart = CreditsChapter.start(chapters(exoPlayer.currentTracks), duration / 1000.0)
        (application as OndoApplication).repository.recordProgress(key, position / 1000.0, duration / 1000.0, creditsStart, request.profileId)
    }

    /**
     * The file's chapters, as Media3 reads them into its tracks' formats: an MP4 film's (Nero or QuickTime chapters).
     * Media3 reads no chapters from MKV files: those are watched by the rule by time.
     */
    private fun chapters(tracks: Tracks): List<MediaChapter> =
        tracks.groups.flatMap { group -> (0 until group.length).mapNotNull { group.getTrackFormat(it).metadata } }
            .flatMap { metadata -> (0 until metadata.length()).map { metadata.get(it) } }
            .filterIsInstance<Chapter>()
            .filter { it.startTimeMs != C.TIME_UNSET && !it.isHidden }
            .map { MediaChapter(it.title?.value, it.startTimeMs / 1000.0) }
            .distinct()

    /**
     * Picture-in-Picture settings, kept up to date: the video's bounds (the window shrinks from them) and its
     * shape. From Android 12 the system enters Picture-in-Picture by itself when the user leaves while a
     * video plays (auto-enter); before, [onUserLeaveHint] does it.
     */
    private fun pictureInPictureParams(): PictureInPictureParams {
        val builder = PictureInPictureParams.Builder()
        val bounds = Rect()
        if (playerView?.videoSurfaceView?.getGlobalVisibleRect(bounds) == true && !bounds.isEmpty) {
            // The system refuses shapes wider than 2.39:1 or taller than 1:2.39.
            val aspectRatio = when {
                bounds.width() > bounds.height() * 2.38f -> Rational(238, 100)
                bounds.height() > bounds.width() * 2.38f -> Rational(100, 238)
                else -> Rational(bounds.width(), bounds.height())
            }
            builder.setAspectRatio(aspectRatio).setSourceRectHint(bounds)
        } else {
            builder.setAspectRatio(Rational(16, 9))
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) builder.setAutoEnterEnabled(player?.isPlaying == true)
        return builder.build()
    }

    private fun updatePictureInPictureParams() {
        if (supportsPictureInPicture) runCatching { setPictureInPictureParams(pictureInPictureParams()) }
    }

    /** The Picture-in-Picture button of the phone's controls. */
    private fun enterPictureInPicture() {
        controls.hide()
        runCatching { enterPictureInPictureMode(pictureInPictureParams()) }
    }

    /**
     * The swipes' brightness (this window's, the system's until the first swipe) and volume (the media stream's): the
     * window's brightness goes back to the system's when the player closes.
     */
    private val levels: PlayerLevels by lazy {
        object : PlayerLevels {
            private val audio = getSystemService(AudioManager::class.java)

            override val brightness: Float
                get() = window.attributes.screenBrightness.takeIf { it >= 0f }
                    ?: (Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, SYSTEM_BRIGHTNESS_MAX / 2) / SYSTEM_BRIGHTNESS_MAX.toFloat())

            override fun setBrightness(level: Float) {
                window.attributes = window.attributes.apply { screenBrightness = level.coerceIn(MIN_BRIGHTNESS, 1f) }
            }

            override val volume: Float
                get() = audio?.let { it.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / it.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1) } ?: 0f

            override fun setVolume(level: Float) {
                val manager = audio ?: return
                val max = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                manager.setStreamVolume(AudioManager.STREAM_MUSIC, (level * max).roundToInt().coerceIn(0, max), 0)
            }
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && supportsPictureInPicture && player?.isPlaying == true) {
            runCatching { enterPictureInPictureMode(pictureInPictureParams()) }
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPictureInPicture = isInPictureInPictureMode
        if (choosesMode) {
            // The screen shows something else around the small picture, then the film again; closed, it asks for nothing.
            val found = filmRate
            if (isInPictureInPictureMode) {
                askMode(0)
                if (endScreenWait()) player?.play()
            } else if (found != null && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
                frameRateAsked = false
                player?.let { matchMode(it, found.rate, "known") }
            }
        }
        if (isInPictureInPictureMode) controls.hide()
        if (!isInPictureInPictureMode && !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
            // The PiP window was closed (not expanded): the player goes away with it instead of staying allocated.
            saveProgress()
            player?.pause()
            finish()
        }
    }

    /**
     * Closing (Back, the end of the film): the player stops now, without waiting. Its decoders and its connection close on
     * its own thread while the page under it comes back; its release in [onDestroy], which Media3 wants on this thread
     * and which waits for them, then finds them closed.
     */
    override fun onPause() {
        super.onPause()
        if (!isFinishing || isInPictureInPictureMode) return
        // Before the stop, which takes the tracks away (the chapters say where the end credits start).
        saveProgress()
        recovery?.suspend()
        behindApp = true
        liveReconnection?.cancel()
        player?.pause()
        player?.stop()
        endScreenWait()
        askMode(0)
        // Another film may open before this screen is destroyed: not two buffers at once, nor two connections.
        bufferRoom.close()
        readAhead.close()
    }

    override fun onStop() {
        super.onStop()
        settleSubtitleOffset()
        uiRecorder?.left()
        saveProgress()
        if (!isInPictureInPictureMode) {
            // Nothing is opened behind the app: no retry, no answer to the network coming back.
            recovery?.suspend()
            behindApp = true
            liveReconnection?.cancel()
            player?.pause()
            // Left while the screen switched: it stays paused.
            if (endScreenWait()) clearPlayingNow()
            readAhead.suspend(true)
            (application as OndoApplication).repository.playbackEnded(holder)
        }
        if (television) {
            session?.release()
            session = null
        }
    }

    private fun stopUiRecorder() {
        uiRecorder?.stop() ?: return
        uiRecorder = null
        Diag.inPlayer = false
    }

    override fun onDestroy() {
        askMode(0)
        recovery?.cancel()
        diagnostics?.stop()
        stopUiRecorder()
        runCatching { getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(networkCallback) }
        saveProgress()
        (application as OndoApplication).repository.playerClosed(holder)
        playerView?.player = null
        playerView = null
        raisedSubtitles = null
        session?.release()
        player?.release()
        bufferRoom.close()
        readAhead.close()
        session = null
        player = null
        clearPlayingNow()
        super.onDestroy()
    }

    /** Counts the bytes received from the network, on the player's loading threads. */
    private class ByteCounter(private val received: AtomicLong, private val taken: AtomicLong) : TransferListener {
        override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit

        override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit

        override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
            if (!isNetwork) return
            received.addAndGet(bytesTransferred.toLong())
            taken.addAndGet(bytesTransferred.toLong())
        }

        override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
    }

    companion object {
        /** How long another version's place is offered. */
        private const val RESUME_OFFER_MS = 20_000L
        private const val RESUME_OFFER_STEP_MS = 500L

        /** How long the notice of a change of source stays. */
        private const val SWITCH_NOTICE_MS = 8_000L

        /** Live diagnostics compares a stream's tracks once it has played this long ([sayMatch]). */
        private const val MATCH_AFTER_MS = 10_000L

        /** How far a stuck player is moved ([nudgePlayer]). */
        private const val NUDGE_MS = 500L

        private fun httpStatus(error: PlaybackException): Int? =
            generateSequence<Throwable>(error) { it.cause }.take(6).filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode

        /**
         * What the provider's [httpStatus] says: a stream it does not have or cannot send now (404, 410, 5xx) says nothing
         * of the subscription, which plays the next one; a refusal (401, 403, 429…) does.
         */
        internal fun refusalMessage(httpStatus: Int?, isLive: Boolean): Int = when {
            httpStatus == null || (httpStatus < 500 && httpStatus != 404 && httpStatus != 410) -> R.string.error_provider_refused
            isLive -> R.string.error_channel_unavailable
            else -> R.string.error_title_unavailable
        }

        /** What [error] is for the recovery of a film or an episode, and the wait its answer asks for ("Retry-After"). */
        internal fun recoveryFault(error: PlaybackException): Pair<RecoveryFault, Double?> {
            val refused = generateSequence<Throwable>(error) { it.cause }.take(6).filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()
            if (refused != null) {
                val wait = refused.headerFields.entries.firstOrNull { "Retry-After".equals(it.key, ignoreCase = true) }?.value?.firstOrNull()
                return PlaybackRecovery.fault(refused.responseCode) to PlaybackRecovery.retryAfter(wait)
            }
            val fault = when (error.errorCode) {
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT, PlaybackException.ERROR_CODE_TIMEOUT -> RecoveryFault.TIMEOUT
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, PlaybackException.ERROR_CODE_IO_UNSPECIFIED -> RecoveryFault.CONNECTION
                PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
                PlaybackException.ERROR_CODE_DECODING_FAILED, PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
                PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED -> RecoveryFault.DECODER
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED, PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
                PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED, PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES -> RecoveryFault.FORMAT
                else -> RecoveryFault.OTHER
            }
            return fault to null
        }

        /**
         * Where the player reads from: the stream over HTTP with [http] (the player's identity, the provider's
         * headers, the byte count), a subtitle downloaded from a service from its file in [subtitles], nothing else
         * of the device ([PlayerDataSource]). A redirected live playlist refused later is asked at its own address
         * again ([RedirectedPlaylists]). The film playing goes through [readAhead].
         */
        internal fun dataSources(
            subtitles: java.io.File,
            http: androidx.media3.datasource.DataSource.Factory,
            diagnostics: DiagnosticsSink = DiagnosticsSink.None,
            readAhead: ReadAhead? = null,
        ): androidx.media3.datasource.DataSource.Factory {
            val direct = RedirectedPlaylists(http, diagnostics)
            return PlayerDataSource.Factory(subtitles, readAhead?.factory(direct) ?: direct)
        }

        private const val EXTRA_REQUEST = "request"

        /** Sessions opened by the players of this process, for their IDs (main thread). */
        private var sessionCount = 0

        private const val MEGABYTE = 1024 * 1024

        /** How often the record of what plays is rewritten while it plays. */
        private const val PLAYING_NOW_PERIOD_MS = 30_000L

        /** The viewer stopped moving the subtitles: the offset is kept. */
        private const val SUBTITLE_OFFSET_SETTLES_MS = 1_000L

        /** Narrower than this (in dp, the shorter side), a phone. */
        private const val TABLET_WIDTH_DP = 600

        /** The system's brightness setting goes up to this. */
        private const val SYSTEM_BRIGHTNESS_MAX = 255

        /** The darkest the swipe makes the screen: not black, the video stays visible. */
        private const val MIN_BRIGHTNESS = 0.01f

        /** The durations Media3 uses on its own (automatic), for the report. */
        private val MEDIA3_BUFFER = PlaybackBuffer.Durations(
            minBufferMs = DefaultLoadControl.DEFAULT_MIN_BUFFER_MS,
            maxBufferMs = DefaultLoadControl.DEFAULT_MAX_BUFFER_MS,
            bufferForPlaybackMs = DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_MS,
            bufferForPlaybackAfterRebufferMs = DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
        )

        fun intent(context: Context, request: PlayRequest): Intent =
            Intent(context, PlayerActivity::class.java).putExtra(EXTRA_REQUEST, Json.encodeToString(PlayRequest.serializer(), request))

        private fun Intent.playRequest(): PlayRequest? = getStringExtra(EXTRA_REQUEST)?.let(::decodeRequest)

        private fun decodeRequest(json: String): PlayRequest? = runCatching { Json.decodeFromString(PlayRequest.serializer(), json) }.getOrNull()
    }
}
