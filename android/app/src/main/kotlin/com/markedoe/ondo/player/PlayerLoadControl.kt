package com.markedoe.ondo.player

import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import com.markedoe.ondo.core.playback.PlaybackBuffer
import com.markedoe.ondo.core.playback.RebufferPolicy

/**
 * The player's buffer: the length chosen in Settings, or automatic (Media3's own durations, and a longer wait once
 * the provider has stopped twice, [AdaptiveLoadControl]). Either way at most what [room] allows: the picture starts once
 * that is there, even before the chosen length. [onRaised] runs on the player's thread when the longer wait starts, with
 * its length in milliseconds. [lateSound] has more loaded when its silence needs it.
 */
@UnstableApi
internal fun playerLoadControl(bufferSeconds: Int, isLive: Boolean, room: BufferRoom, lateSound: LateSound? = null, onRaised: (Int) -> Unit): LoadControl {
    // The room changes while the film plays: it is [AdaptiveLoadControl] that keeps to it.
    val base = DefaultLoadControl.Builder().setAllocator(room.allocator).setTargetBufferBytes(PlaybackBuffer.MAX_TARGET_BYTES)
    PlaybackBuffer.durations(bufferSeconds)?.let { buffer ->
        base.setBufferDurationsMs(buffer.minBufferMs, buffer.maxBufferMs, buffer.bufferForPlaybackMs, buffer.bufferForPlaybackAfterRebufferMs)
            .setPrioritizeTimeOverSizeThresholds(false)
        return AdaptiveLoadControl(base.build(), policy = null, room = room, lateSound = lateSound)
    }
    val raisedMs = if (isLive) PlaybackBuffer.RAISED_LIVE_MS else PlaybackBuffer.RAISED_VOD_MS
    return AdaptiveLoadControl(base.build(), RebufferPolicy(raisedMs * 1_000L), room, lateSound) { onRaised(raisedMs) }
}
