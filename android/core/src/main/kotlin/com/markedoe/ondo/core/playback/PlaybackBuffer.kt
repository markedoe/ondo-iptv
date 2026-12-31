package com.markedoe.ondo.core.playback

/**
 * The buffer settings (Settings, Player): seconds of video the player gathers before it shows the picture and
 * after a seek or a rebuffering. 0 is automatic (the player's own durations). A longer buffer covers longer
 * stops of the provider; the picture then appears later and seeks wait longer.
 */
object PlaybackBuffer {
    /** The choices offered, in seconds; 0 is automatic. */
    val CHOICES = listOf(0, 1, 2, 3, 5, 10)

    /** Media3's `DefaultLoadControl` buffer durations, in milliseconds. */
    data class Durations(
        val minBufferMs: Int,
        val maxBufferMs: Int,
        val bufferForPlaybackMs: Int,
        val bufferForPlaybackAfterRebufferMs: Int,
    )

    /**
     * Automatic: the wait before playing again once the provider has stopped twice in the same playback, in
     * milliseconds (Media3 waits 2 s after a rebuffering on its own). Same lengths as the Apple apps.
     */
    const val RAISED_LIVE_MS = 6_000
    const val RAISED_VOD_MS = 5_000

    /** Media3's smallest buffer (200 × 64 KB), and its own for a stream from the network: video and audio, 2 200 × 64 KB. */
    const val MIN_TARGET_BYTES = 13_107_200
    const val MAX_TARGET_BYTES = 144_179_200

    /**
     * Bytes of video and sound the player may keep ahead, from what the app's memory has left without them. Media3 keeps
     * the buffer in the app's memory: too large, it leaves the memory nearly full, collected again and again, until Android
     * stops the app; too small, each cut of the provider shows. So:
     * - half of what is left at most, and a sixth of the memory (64 MB of 384) stays free above the buffer;
     * - 5/16 of the memory at most (120 MB of 384, 15 s of a 65 Mb/s film; under 20 Mb/s, Media3's own 50 s), 48 MB on a small one: some
     *   providers cut the connection every 30 s, and take 1 to 12 s to answer again;
     * - a twelfth of the memory at least, whatever is left (32 MB of 384, 4 s of a 65 Mb/s film: with less a film plays
     *   from hand to mouth), and never less than Media3's smallest buffer nor more than its own.
     */
    fun targetBytes(maxHeapBytes: Long, usedHeapBytes: Long): Int {
        val left = maxHeapBytes - usedHeapBytes
        val most = mostBytes(maxHeapBytes).toLong()
        val least = maxOf(MIN_TARGET_BYTES.toLong(), maxHeapBytes / 12).coerceAtMost(most)
        return minOf(left / 2, left - maxHeapBytes / 6).coerceIn(least, most).toInt()
    }

    /** The largest [targetBytes] of a memory of [maxHeapBytes], however empty. */
    fun mostBytes(maxHeapBytes: Long): Int = maxOf(48L * 1024 * 1024, maxHeapBytes * 5 / 16).coerceAtMost(MAX_TARGET_BYTES.toLong()).toInt()

    /** The setting that applies: live channels have theirs, movies, episodes and catch-up the other. */
    fun setting(isLive: Boolean, live: Int, vod: Int): Int = if (isLive) live else vod

    /**
     * What the player keeps for a chosen length: it waits for `seconds` at the start and after a rebuffering, and
     * gathers at least 15 s and at most 50 s ahead (more when the chosen length is longer). `null` for automatic.
     * The order Media3 requires holds: forPlayback ≤ min, afterRebuffer ≤ min ≤ max.
     */
    fun durations(seconds: Int): Durations? {
        if (seconds <= 0) return null
        val wait = seconds * 1_000
        return Durations(
            minBufferMs = maxOf(wait, 15_000),
            maxBufferMs = maxOf(wait, 50_000),
            bufferForPlaybackMs = wait,
            bufferForPlaybackAfterRebufferMs = wait,
        )
    }
}

/**
 * Automatic buffer: the player's own waits until the playback rebuffers a second time, then a longer one after
 * each rebuffering, so that a provider that stops again and again freezes less often (the Apple apps' BufferPolicy).
 * One per playback; the player calls it from its own thread.
 */
class RebufferPolicy(private val raisedUs: Long) {
    private var rebufferStartedAt: Long? = null

    var rebufferings = 0
        private set

    val isRaised: Boolean get() = rebufferings >= 2

    /**
     * The wait, in microseconds, before playing again after the rebuffering that started at [rebufferStartedAtMs],
     * or null for the player's own. A live channel waits at most half its target distance from the live edge (more
     * cannot be buffered). [onRaised] runs once, when the longer wait starts to apply.
     */
    fun waitUs(rebuffering: Boolean, rebufferStartedAtMs: Long?, targetLiveOffsetUs: Long?, onRaised: () -> Unit = {}): Long? {
        if (!rebuffering) return null
        if (rebufferStartedAtMs != null && rebufferStartedAtMs != rebufferStartedAt) {
            rebufferStartedAt = rebufferStartedAtMs
            rebufferings += 1
            if (rebufferings == 2) onRaised()
        }
        if (!isRaised) return null
        return targetLiveOffsetUs?.let { minOf(raisedUs, it / 2) } ?: raisedUs
    }
}
