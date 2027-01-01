package com.markedoe.ondo.player

import androidx.annotation.OptIn
import androidx.annotation.VisibleForTesting
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import com.markedoe.ondo.diagnostics.Diag
import com.markedoe.ondo.diagnostics.DiagEvent
import com.markedoe.ondo.diagnostics.DiagnosticsSink
import com.markedoe.ondo.diagnostics.PlaybackRecorder
import com.markedoe.ondo.diagnostics.StreamWords
import com.markedoe.ondo.diagnostics.Title
import com.markedoe.ondo.diagnostics.Word
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * The player's side of Live diagnostics (docs/DIAGNOSTICS.md): made by [PlayerActivity] only in a build with
 * diagnostics, so nothing listens and nothing is counted in an ordinary one. Its [AnalyticsListener] reports every change of state, the loading
 * and buffering with their durations, the formats, bitrates and resolutions chosen, the dropped frames, the errors (their
 * code name, the class names of their causes, the HTTP status); a stats line each second while the player plays or
 * waits for data. A stream is named by [com.markedoe.ondo.diagnostics.Anonymizer], never by its address. Main thread
 * (the player's events come on it), but for [session], which any thread may call.
 */
@OptIn(UnstableApi::class)
class PlayerDiagnostics(
    /** A build with diagnostics keeps it, or sends it while a session runs ([com.markedoe.ondo.diagnostics.PlaybackRecord]). */
    private val session: PlaybackRecorder,
    /** The bytes the player received so far, from the network ([PlayerActivity]'s count: from nothing with each player). */
    private val received: () -> Long = { 0L },
    private val clock: () -> Long,
) : AnalyticsListener, DiagnosticsSink by session {
    private var player: ExoPlayer? = null
    private var ticker: Job? = null
    private var bufferingSince: Long? = null
    private var loadingSince: Long? = null

    /** The time spent loading, and how many times it started, since the last stats line. */
    private var loadedMs = 0L
    private var loads = 0
    private var receivedBefore = 0L
    private var statsAt = 0L

    /** Media3's estimate, once it comes from enough data ([onBandwidthEstimate]). */
    private var bandwidth: Long? = null
    private var estimatedMs = 0L
    private var estimatedBytes = 0L

    /** What the viewer asked for, until its first picture: when, and what ("open", "zap", "next"). */
    private var asked: Pair<Long, String>? = null
    private var openedAt: Long? = null
    private var seek: Pair<Long, Player.PositionInfo>? = null
    private var lastState = -1

    init {
        made.incrementAndGet()
    }

    /** [exoPlayer] is the player now: its events come here from now on. */
    fun attach(exoPlayer: ExoPlayer) {
        player = exoPlayer
        bufferingSince = null
        loadingSince = null
        loadedMs = 0
        loads = 0
        receivedBefore = 0
        statsAt = clock()
        seek = null
        lastState = -1
        exoPlayer.addAnalyticsListener(this)
        event(DiagEvent.PLAYER_CREATED)
    }

    /** The viewer asked for a title ([what]: "open", "zap" to another channel, "next" one): timed from their key, if there was one. */
    fun asked(what: String) {
        val sinceKeyMs = Diag.lastKeyNanos.takeIf { it != 0L }?.let { (System.nanoTime() - it) / 1_000_000L }?.takeIf { it in 0..KEY_BEFORE_MS } ?: 0L
        asked = clock() - sinceKeyMs to what
        Diag.playAskedNanos = System.nanoTime()
    }

    /** What [request] is, and which of its addresses ([index] of them) is opened at [positionMs]. */
    fun opened(request: PlayRequest, index: Int, url: String, positionMs: Long) {
        session.playing(request.urls + url)
        openedAt = clock()
        val names = session.names
        event(
            DiagEvent.STREAM_OPEN,
            "content" to Word(contentKind(request)),
            "title" to Title(request.title),
            "subtitle" to request.subtitle?.let { Title(it) },
            "item" to names.item(request.progressKey ?: request.channelId),
            "stream" to names.stream(url),
            "address" to index + 1,
            "addresses" to request.urls.size,
            "positionMs" to positionMs,
        )
    }

    /** The subtitles are moved by [offsetMs] (positive: later): set by the viewer, or [kept] from an earlier play. */
    fun subtitleSync(offsetMs: Int, kept: Boolean, downloaded: Boolean) =
        event(DiagEvent.SUBTITLE_SYNC, "offsetMs" to offsetMs, "kept" to kept, "downloaded" to downloaded, "positionMs" to player?.currentPosition)

    /** The stats line, once a second while the player plays or waits for data, until [stop]. */
    fun start(scope: CoroutineScope) {
        ticker?.cancel()
        ticker = scope.launch {
            while (isActive) {
                delay(STATS_PERIOD_MS)
                if (!session.isOn) break
                stats()
            }
        }
    }

    fun stop() {
        ticker?.cancel()
        ticker = null
        player = null
    }

    private fun stats() {
        val exoPlayer = player ?: return
        val state = exoPlayer.playbackState
        if (state != Player.STATE_READY && state != Player.STATE_BUFFERING) return
        // Paused by the viewer: nothing moves, nothing to say each second.
        if (!exoPlayer.playWhenReady) return
        statsLine(state, exoPlayer.playWhenReady, exoPlayer.currentPosition, exoPlayer.bufferedPosition, exoPlayer.isLoading)
    }

    /** What is read ahead of the player's own buffer ([ReadAhead]); null for what has none. */
    internal var reserve: ReadAhead.State? = null

    /** One stats line: where the player is, how much it holds ahead, what it received since the last one. */
    @VisibleForTesting
    internal fun statsLine(state: Int, playWhenReady: Boolean, position: Long, buffered: Long, loading: Boolean) {
        val now = clock()
        val bytes = received()
        val sinceMs = now - statsAt
        // A new player counts from nothing.
        val got = if (bytes >= receivedBefore) bytes - receivedBefore else bytes
        val loadingMs = loadedMs + (loadingSince?.let { now - maxOf(it, statsAt) } ?: 0L)
        event(
            DiagEvent.STATS,
            "state" to Word(stateName(state)),
            "playWhenReady" to playWhenReady,
            "positionMs" to position,
            "bufferedMs" to buffered,
            "aheadMs" to (buffered - position).coerceAtLeast(0),
            "receivedBps" to if (sinceMs > 0) got * 8_000 / sinceMs else null,
            "bandwidthBps" to bandwidth,
            "loading" to loading,
            "loadingMs" to loadingMs,
            "loads" to loads,
            "reserveMs" to reserve?.aheadMs,
            "reserveMb" to reserve?.let { it.memoryBytes shr 20 },
            // The card of a viewer who turned it on: OFF; WAITING, the memory is enough so far; USED; or why it was left.
            "card" to reserve?.let { Word(it.card?.run { loss?.name ?: if (used) "USED" else "WAITING" } ?: "OFF") },
            "cardMb" to reserve?.card?.let { it.bytes shr 20 },
            "cardWrittenMb" to reserve?.card?.let { it.writtenBytes shr 20 },
            "cardSlowestWriteMs" to reserve?.card?.slowestWriteMs,
        )
        receivedBefore = bytes
        statsAt = now
        loadedMs = 0
        loads = 0
    }

    override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
        val now = clock()
        val since = bufferingSince
        if (state == Player.STATE_BUFFERING && since == null) {
            bufferingSince = now
            event(DiagEvent.BUFFERING_START, "positionMs" to eventTime.currentPlaybackPositionMs)
        } else if (state != Player.STATE_BUFFERING && since != null) {
            bufferingSince = null
            event(DiagEvent.BUFFERING_END, "durationMs" to now - since, "to" to Word(stateName(state)))
        }
        event(DiagEvent.PLAYER_STATE, "from" to lastState.takeIf { it >= 0 }?.let { Word(stateName(it)) }, "state" to Word(stateName(state)))
        lastState = state
        val sought = seek ?: return
        if (state != Player.STATE_READY) return
        seek = null
        event(DiagEvent.SEEK, "ms" to now - sought.first, "toMs" to sought.second.positionMs)
    }

    override fun onIsLoadingChanged(eventTime: AnalyticsListener.EventTime, isLoading: Boolean) {
        val now = clock()
        val since = loadingSince
        if (isLoading && since == null) {
            // Said in the stats line: with the buffer full, it starts and stops more than once a second.
            loadingSince = now
            loads++
        } else if (!isLoading && since != null) {
            loadingSince = null
            loadedMs += now - maxOf(since, statsAt)
        }
    }

    override fun onPlayWhenReadyChanged(eventTime: AnalyticsListener.EventTime, playWhenReady: Boolean, reason: Int) =
        event(DiagEvent.PLAY_WHEN_READY, "value" to playWhenReady, "reason" to reason)

    override fun onIsPlayingChanged(eventTime: AnalyticsListener.EventTime, isPlaying: Boolean) =
        event(DiagEvent.IS_PLAYING, "value" to isPlaying)

    override fun onPlaybackSuppressionReasonChanged(eventTime: AnalyticsListener.EventTime, playbackSuppressionReason: Int) =
        event(DiagEvent.SUPPRESSION, "reason" to playbackSuppressionReason)

    override fun onPositionDiscontinuity(
        eventTime: AnalyticsListener.EventTime,
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
    ) {
        // Until the player is ready again ([onPlaybackStateChanged]); several in a row: from the last one.
        if (reason == Player.DISCONTINUITY_REASON_SEEK) seek = clock() to newPosition
        event(DiagEvent.DISCONTINUITY, "reason" to reason, "fromMs" to oldPosition.positionMs, "toMs" to newPosition.positionMs)
    }

    override fun onRenderedFirstFrame(eventTime: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) {
        val now = clock()
        event(DiagEvent.FIRST_FRAME, "after" to asked?.let { Word(it.second) }, "sinceAskedMs" to asked?.let { now - it.first }, "sinceOpenMs" to openedAt?.let { now - it })
        asked = null
        openedAt = null
    }

    override fun onVideoSizeChanged(eventTime: AnalyticsListener.EventTime, videoSize: VideoSize) =
        event(DiagEvent.VIDEO_SIZE, "width" to videoSize.width, "height" to videoSize.height)

    override fun onDroppedVideoFrames(eventTime: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) =
        event(DiagEvent.DROPPED_FRAMES, "count" to droppedFrames, "elapsedMs" to elapsedMs)

    override fun onAudioUnderrun(eventTime: AnalyticsListener.EventTime, bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) =
        event(DiagEvent.AUDIO_UNDERRUN, "bufferMs" to bufferSizeMs, "sinceFeedMs" to elapsedSinceLastFeedMs)

    override fun onBandwidthEstimate(eventTime: AnalyticsListener.EventTime, totalLoadTimeMs: Int, totalBytesLoaded: Long, bitrateEstimate: Long) {
        // Media3 measures when a transfer ends, and until enough came (as here: 2 s or 512 KiB) says its own first guess,
        // by country and network: a film or a channel is one transfer that lasts as long as it plays.
        estimatedMs += totalLoadTimeMs
        estimatedBytes += totalBytesLoaded
        if (estimatedMs >= 2_000 || estimatedBytes >= 512 * 1024) bandwidth = bitrateEstimate
    }

    override fun onVideoInputFormatChanged(eventTime: AnalyticsListener.EventTime, format: Format, decoderReuseEvaluation: androidx.media3.exoplayer.DecoderReuseEvaluation?) =
        event(DiagEvent.FORMAT_VIDEO, *formatFields(format))

    override fun onAudioInputFormatChanged(eventTime: AnalyticsListener.EventTime, format: Format, decoderReuseEvaluation: androidx.media3.exoplayer.DecoderReuseEvaluation?) =
        event(DiagEvent.FORMAT_AUDIO, *formatFields(format))

    override fun onVideoDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) =
        event(DiagEvent.DECODER_VIDEO, "name" to StreamWords.decoder(decoderName), "initMs" to initializationDurationMs)

    override fun onAudioDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) =
        event(DiagEvent.DECODER_AUDIO, "name" to StreamWords.decoder(decoderName), "initMs" to initializationDurationMs)

    /** The bitrate and resolution of what the player chose to load. */
    override fun onDownstreamFormatChanged(eventTime: AnalyticsListener.EventTime, mediaLoadData: MediaLoadData) {
        val format = mediaLoadData.trackFormat ?: return
        event(DiagEvent.FORMAT_CHOSEN, "track" to Word(trackType(mediaLoadData.trackType)), "reason" to mediaLoadData.trackSelectionReason, *formatFields(format))
    }

    override fun onTracksChanged(eventTime: AnalyticsListener.EventTime, tracks: Tracks) {
        val groups = tracks.groups.map { group ->
            mapOf(
                "type" to Word(trackType(group.type)),
                "count" to group.length,
                "selected" to (0 until group.length).firstOrNull(group::isTrackSelected)?.let { formatMap(group.getTrackFormat(it)) },
            )
        }
        event(DiagEvent.TRACKS, "groups" to groups)
    }

    override fun onPlayerError(eventTime: AnalyticsListener.EventTime, error: PlaybackException) =
        event(DiagEvent.PLAYER_ERROR, *errorFields(error), "positionMs" to eventTime.currentPlaybackPositionMs)

    override fun onLoadError(
        eventTime: AnalyticsListener.EventTime,
        loadEventInfo: LoadEventInfo,
        mediaLoadData: MediaLoadData,
        error: IOException,
        wasCanceled: Boolean,
    ) = event(
        DiagEvent.LOAD_ERROR,
        "stream" to session.names.stream(loadEventInfo.uri.toString()),
        "dataType" to mediaLoadData.dataType,
        "track" to Word(trackType(mediaLoadData.trackType)),
        "loadMs" to loadEventInfo.loadDurationMs,
        "bytes" to loadEventInfo.bytesLoaded,
        "canceled" to wasCanceled,
        *errorFields(error),
    )

    private fun formatFields(format: Format): Array<Pair<String, Any?>> = formatMap(format).toList().toTypedArray()

    private fun formatMap(format: Format): Map<String, Any?> = mapOf(
        "mime" to StreamWords.mime(format.sampleMimeType),
        "container" to StreamWords.mime(format.containerMimeType),
        "codecs" to StreamWords.codecs(format.codecs),
        "bitrate" to format.bitrate.takeIf { it != Format.NO_VALUE },
        "peakBitrate" to format.peakBitrate.takeIf { it != Format.NO_VALUE },
        "width" to format.width.takeIf { it != Format.NO_VALUE },
        "height" to format.height.takeIf { it != Format.NO_VALUE },
        "fps" to format.frameRate.takeIf { it > 0 },
        "channels" to format.channelCount.takeIf { it != Format.NO_VALUE },
        "sampleRate" to format.sampleRate.takeIf { it != Format.NO_VALUE },
        "language" to StreamWords.language(format.language),
    )

    companion object {
        const val STATS_PERIOD_MS = 1_000L

        /** A key this long before a title is asked for is what asked for it. */
        private const val KEY_BEFORE_MS = 5_000L

        /** How many were made in this process (tests: none in an ordinary build). */
        @VisibleForTesting
        internal val made = java.util.concurrent.atomic.AtomicInteger()

        fun stateName(state: Int): String = when (state) {
            Player.STATE_IDLE -> "IDLE"
            Player.STATE_BUFFERING -> "BUFFERING"
            Player.STATE_READY -> "READY"
            Player.STATE_ENDED -> "ENDED"
            else -> "STATE_$state"
        }

        fun trackType(type: Int): String = when (type) {
            C.TRACK_TYPE_VIDEO -> "video"
            C.TRACK_TYPE_AUDIO -> "audio"
            C.TRACK_TYPE_TEXT -> "text"
            C.TRACK_TYPE_METADATA -> "metadata"
            C.TRACK_TYPE_UNKNOWN -> "unknown"
            else -> "type$type"
        }

        /** Live, a replay, an episode or a movie, as far as the request says. */
        fun contentKind(request: PlayRequest): String = when {
            request.isReplay -> "replay"
            request.isLive -> "live"
            request.progressKey?.split('|')?.getOrNull(1) == "SERIES" -> "episode"
            else -> "vod"
        }

        /**
         * An error's code name (a [PlaybackException]'s), the class names of its causes, and the HTTP status of a refusal:
         * never its messages, which can hold the address.
         */
        fun errorFields(error: Throwable): Array<Pair<String, Any?>> {
            val chain = generateSequence(error) { it.cause }.take(8).toList()
            val http = chain.filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode
            return arrayOf(
                "code" to (error as? PlaybackException)?.errorCodeName?.let { Word(it) },
                "causes" to chain.map { Word(it.javaClass.name) },
                "http" to http,
            )
        }
    }
}
