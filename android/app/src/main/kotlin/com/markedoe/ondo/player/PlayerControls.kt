package com.markedoe.ondo.player

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** A panel of the player (a side panel on a TV, a sheet on a phone), opened from its button, or from a row of More ([parent]). */
enum class PlayerPanel {
    SUBTITLES, AUDIO, SPEED, MORE, ASPECT, SUBTITLE_SIZE, SLEEP, CHANNELS,

    /** Subtitles → Search online…: the subtitle services' results for the film or episode playing. */
    ONLINE_SUBTITLES,

    /** Subtitles → Subtitle sync: no panel but a line at the top, over the film that goes on ([SubtitleSync]). */
    SUBTITLE_SYNC,
    ;

    /** The panel Back returns to, null for a panel of the button row. */
    val parent: PlayerPanel? get() = when (this) {
        ASPECT, SUBTITLE_SIZE, SLEEP -> MORE
        ONLINE_SUBTITLES, SUBTITLE_SYNC -> SUBTITLES
        else -> null
    }
}

/**
 * What the player shows over the video, on a TV and on a phone, and what it knows of the player for that ([refresh]).
 * The controls show on a key or a tap and go away [TIMEOUT_MS] after the last one while the video plays; paused, they stay. A peek shows the title and
 * where the video is, without the buttons, at the start and after a skip with the controls hidden: the remote's keys
 * keep their hidden-controls meaning meanwhile. The timers run on [scope] (the player's, on the main thread).
 */
@Stable
@OptIn(UnstableApi::class)
class PlayerControls(
    private val scope: CoroutineScope,
    private val clock: () -> Long = SystemClock::uptimeMillis,
    /** The time of day ([clockMs]); a fixed one in screenshots, where the clock is drawn. */
    private val wallClock: () -> Long = System::currentTimeMillis,
    private val onShownChange: (Boolean) -> Unit = {},
) {
    /** The buttons are on screen and the remote moves through them. */
    var shown by mutableStateOf(false)
        private set

    /** On a phone, the screen is locked: it ignores every touch but the unlock button's, whatever is over the video. */
    var locked by mutableStateOf(false)

    var panel by mutableStateOf<PlayerPanel?>(null)
        private set

    /** Where the progress bar starts, as a share of the screen's height (0 at the top), as last drawn. */
    internal var bottomTop by mutableStateOf<Float?>(null)

    /** Where the "Up next" panel starts while it shows, as a share of the screen's height; null: not shown. */
    internal var upNextTop by mutableStateOf<Float?>(null)

    /**
     * Where the bottom of the screen is covered from, by the controls or the progress shown for a moment, or by "Up next";
     * null: clear.
     */
    val coveredFrom: Float?
        get() = listOfNotNull(bottomTop.takeIf { (shown || peeking) && !locked && panel != PlayerPanel.SUBTITLE_SYNC }, upNextTop).minOrNull()

    /** More, Back to the previous version: there once the viewer switched to another source of the film or the episode. */
    var previousVersion by mutableStateOf<PreviousVersion?>(null)

    /** The panel Back just left for its [PlayerPanel.parent]: the parent's remote starts on the row that opened it. */
    var cameBackFrom by mutableStateOf<PlayerPanel?>(null)
        private set

    /** The Episodes row of a series is open under the buttons (a TV). */
    var episodesShown by mutableStateOf(false)
        private set

    /** The title and the progress, for a moment, without the buttons. */
    var peeking by mutableStateOf(false)
        private set

    /** The direction of the last skip made with the controls hidden (-1, 1), 0 for none: its icon shows meanwhile. */
    var skipped by mutableIntStateOf(0)
        private set

    /** Where the progress bar is being moved to, before the player goes there. */
    var scrubMs by mutableStateOf<Long?>(null)
        private set

    /** Counts the times the controls came on screen: each time, Play/Pause takes the focus. */
    var shows by mutableIntStateOf(0)
        private set

    // What the player is doing, kept up to date by [refresh].
    var positionMs by mutableLongStateOf(0)
        private set
    var bufferedMs by mutableLongStateOf(0)
        private set

    /** The length of the video (or of a live stream's window), null while unknown. */
    var durationMs by mutableStateOf<Long?>(null)
        private set
    var playWhenReady by mutableStateOf(false)
        private set
    var seekable by mutableStateOf(false)
        private set
    var speed by mutableFloatStateOf(1f)
        private set
    var tracks by mutableStateOf(Tracks.EMPTY)
        private set
    var trackParameters by mutableStateOf(TrackSelectionParameters.DEFAULT)
        private set

    /** The time of day, for the clock and a live programme's progress. */
    var clockMs by mutableLongStateOf(wallClock())
        private set

    /** Whether the controls may go away by themselves (the video plays); set by the player screen. */
    var playing: () -> Boolean = { playWhenReady }

    /** When the last skip was asked ([clock]): the presses of a run are gathered into one seek. */
    private var lastSkipAt = Long.MIN_VALUE / 2

    private var hideJob: Job? = null
    private var peekJob: Job? = null
    private var scrubJob: Job? = null

    fun refresh(player: Player) {
        positionMs = player.currentPosition.coerceAtLeast(0)
        bufferedMs = player.bufferedPosition.coerceAtLeast(0)
        durationMs = player.duration.takeIf { it != C.TIME_UNSET && it > 0 }
        if (playWhenReady != player.playWhenReady) {
            playWhenReady = player.playWhenReady
            // Playing again: the controls go away after a while.
            if (playWhenReady) touch()
        }
        seekable = player.isCurrentMediaItemSeekable
        speed = player.playbackParameters.speed
        tracks = player.currentTracks
        trackParameters = player.trackSelectionParameters
        clockMs = wallClock()
    }

    /** The controls, with the focus on Play/Pause (or on [panel]); a panel already open stays (a media key). */
    fun show(panel: PlayerPanel? = null) {
        endPeek()
        if (panel != null || !shown) {
            this.panel = panel
            cameBackFrom = null
        }
        // A panel (the remote's subtitles key) takes the place of the Episodes row.
        if (panel != null) episodesShown = false
        if (!shown) {
            shown = true
            shows++
            onShownChange(true)
        }
        touch()
    }

    fun hide() {
        cancelScrub()
        panel = null
        episodesShown = false
        hideJob?.cancel()
        endPeek()
        if (shown) {
            shown = false
            onShownChange(false)
        }
    }

    /** A key was pressed: the controls stay [TIMEOUT_MS] more. */
    fun touch() {
        hideJob?.cancel()
        if (!shown) return
        hideJob = scope.launch {
            delay(TIMEOUT_MS)
            if (panel == null && !episodesShown && scrubMs == null && playing()) hide()
        }
    }

    fun open(panel: PlayerPanel) = show(panel)

    /** The controls with the Episodes row open (Down on a series): the remote goes to the episode playing. */
    fun showEpisodes() {
        endPeek()
        panel = null
        episodesShown = true
        if (!shown) {
            shown = true
            shows++
            onShownChange(true)
        }
        touch()
    }

    /** The Episodes row closes (the remote left it, Back): the remote goes back to the Episodes button. */
    fun hideEpisodes() {
        if (!episodesShown) return
        episodesShown = false
        touch()
    }

    /** Closes the panels (a choice was made): the remote goes back to the button of the row. */
    fun closePanel() {
        panel = null
        touch()
    }

    /**
     * Back: returns from a panel of More to More, closes another panel, else closes the Episodes row, else drops the
     * bar's move, else hides the controls; false when nothing was shown.
     */
    fun back(): Boolean {
        val parent = panel?.parent
        when {
            parent != null -> {
                cameBackFrom = panel
                panel = parent
                touch()
            }
            panel != null -> closePanel()
            episodesShown -> hideEpisodes()
            scrubMs != null -> cancelScrub()
            shown -> hide()
            else -> return false
        }
        return true
    }

    /** The title and the progress for [ms], without the buttons (nothing when the controls are shown). */
    fun peek(ms: Long = PEEK_MS, skip: Int = 0) {
        if (shown) return
        peeking = true
        skipped = skip
        peekJob?.cancel()
        peekJob = scope.launch {
            delay(ms)
            endPeek()
        }
    }

    private fun endPeek() {
        peekJob?.cancel()
        peeking = false
        skipped = 0
    }

    /**
     * [byMs] forward (or back), within the video: the buttons and, with the controls hidden, Left and Right. The first
     * press seeks at once; the next ones of a run (a key held down repeats) move a target, and the player goes there
     * once they stop ([SKIP_RUN_MS]): one request to the provider, not one per press. Nothing where the player cannot
     * seek: it would start the video over.
     */
    fun skip(player: Player, byMs: Long) {
        if (!player.isCurrentMediaItemSeekable) return
        val duration = player.duration.takeIf { it != C.TIME_UNSET && it > 0 }
        fun within(ms: Long) = ms.coerceAtLeast(0).let { if (duration != null) it.coerceAtMost(duration) else it }
        val now = clock()
        val inRun = now - lastSkipAt < SKIP_RUN_MS
        lastSkipAt = now
        if (inRun) {
            scrubMs = within((scrubMs ?: player.currentPosition) + byMs)
            scrubJob?.cancel()
            scrubJob = scope.launch {
                delay(SKIP_RUN_MS)
                commitScrub(player)
            }
        } else {
            cancelScrub()
            player.seekTo(within(player.currentPosition + byMs))
            refresh(player)
        }
        if (shown) touch() else peek(SKIP_PEEK_MS, if (byMs < 0) -1 else 1)
    }

    /**
     * Left or Right on the progress bar: the target moves, in larger steps while the key is held ([repeat] is the key's
     * repeat count), and the player goes there once the remote stops ([SCRUB_APPLY_MS]) or on OK ([commitScrub]): one
     * seek for a move, not one per press, each seek being a new request to the provider and a wait for the picture.
     */
    fun scrub(player: Player, forward: Boolean, repeat: Int) {
        if (!player.isCurrentMediaItemSeekable) return
        val duration = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: return
        val step = when {
            repeat < 5 -> 10_000L
            repeat < 15 -> 30_000L
            else -> maxOf(60_000L, duration / 60)
        }
        val from = scrubMs ?: player.currentPosition
        scrubMs = (from + if (forward) step else -step).coerceIn(0, duration)
        touch()
        scrubJob?.cancel()
        scrubJob = scope.launch {
            delay(SCRUB_APPLY_MS)
            commitScrub(player)
        }
    }

    /** A finger on the progress bar: the target follows it, the player goes there when it lifts ([commitScrub]). */
    fun scrubTo(player: Player, ms: Long) {
        if (!player.isCurrentMediaItemSeekable) return
        val duration = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: return
        scrubJob?.cancel()
        scrubMs = ms.coerceIn(0, duration)
        touch()
    }

    fun commitScrub(player: Player) {
        val target = scrubMs ?: return
        scrubJob?.cancel()
        scrubMs = null
        player.seekTo(target)
        refresh(player)
        touch()
    }

    fun cancelScrub() {
        scrubJob?.cancel()
        scrubMs = null
    }

    companion object {
        /** How long the controls stay without a key while the video plays. */
        const val TIMEOUT_MS = 5_000L

        /** The title and the progress at the start. */
        const val PEEK_MS = 4_000L

        /** The progress after a skip with the controls hidden. */
        const val SKIP_PEEK_MS = 2_000L

        /** The pause after the last move on the progress bar before the player goes there. */
        const val SCRUB_APPLY_MS = 800L

        /** The buttons' and the remote's skip. */
        const val SKIP_MS = 10_000L

        /** Skips closer than this make one run: the player goes there this long after the last one. */
        const val SKIP_RUN_MS = 600L
    }
}
