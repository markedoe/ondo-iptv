package com.markedoe.ondo.player

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderCounters
import androidx.media3.exoplayer.ExoPlayer
import com.markedoe.ondo.diagnostics.DiagEvent
import com.markedoe.ondo.diagnostics.DiagnosticsSink

/** What [StuckPlayer] looks at, read from the player. */
@OptIn(UnstableApi::class)
internal object StuckSamples {
    fun of(player: ExoPlayer, nowMs: Long, positionSeconds: Double, wantsToPlay: Boolean): StuckPlayer.Sample {
        val video = player.videoDecoderCounters?.also(DecoderCounters::ensureUpdated)
        val audio = player.audioDecoderCounters?.also(DecoderCounters::ensureUpdated)
        return StuckPlayer.Sample(
            nowMs = nowMs,
            positionSeconds = positionSeconds,
            pictures = video?.let { it.renderedOutputBufferCount.toLong() + it.droppedBufferCount + it.skippedOutputBufferCount } ?: 0,
            aheadMs = player.totalBufferedDuration,
            loading = player.isLoading,
            wantsToPlay = wantsToPlay,
            sound = sound(video, audio),
        )
    }

    /** The sound of a picture that shows, from the decoders' own counts. */
    fun sound(video: DecoderCounters?, audio: DecoderCounters?): StuckPlayer.Sound = when {
        audio == null || video == null || video.renderedOutputBufferCount == 0 || audio.renderedOutputBufferCount > 0 -> StuckPlayer.Sound.PLAYS
        audio.queuedInputBufferCount == 0 || audio.skippedOutputBufferCount > 0 -> StuckPlayer.Sound.ABSENT
        else -> StuckPlayer.Sound.SILENT
    }

    /** Live diagnostics: which decoder gives nothing, in counts. */
    fun tell(diagnostics: DiagnosticsSink, player: ExoPlayer, verdict: StuckPlayer.Verdict) {
        if (!diagnostics.isOn) return
        val video = player.videoDecoderCounters
        val audio = player.audioDecoderCounters
        diagnostics.event(
            DiagEvent.PLAYER_STUCK, "verdict" to verdict, "aheadMs" to player.totalBufferedDuration,
            "videoIn" to video?.queuedInputBufferCount, "videoOut" to video?.renderedOutputBufferCount, "videoSkipped" to video?.skippedOutputBufferCount,
            "audioIn" to audio?.queuedInputBufferCount, "audioOut" to audio?.renderedOutputBufferCount, "audioSkipped" to audio?.skippedOutputBufferCount,
        )
    }
}
