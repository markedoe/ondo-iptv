package com.markedoe.ondo.core.playback

/**
 * The sizes, speeds and waits of the reserve of a film (docs/READ-AHEAD.md): what is read ahead of the player's own
 * buffer, so that a provider that cuts the connection is asked again while the film goes on.
 */
object ReadAheadRules {
    private const val MB = 1024L * 1024L
    private const val GB = 1024L * MB

    const val MAX_MEMORY_BYTES = 384 * MB
    const val MIN_MEMORY_BYTES = 32 * MB

    const val MAX_DISK_BYTES = GB

    /** Less free space than this on the device: nothing goes to disk. */
    const val DISK_FLOOR_BYTES = 2 * GB

    /** The most one film writes: the flash of a TV box wears with each byte written. */
    const val MAX_WRITTEN_BYTES = 4 * GB

    /** How long the disk is used after a cut the memory alone hardly covered. */
    const val DISK_LEASE_MS = 10 * 60_000L

    /** Up to this far ahead, as fast as it comes; beyond, at most [FASTER] times the film's own speed. */
    const val FREE_SPEED_SECONDS = 60
    const val FASTER = 2

    /** A step back of the remote (10 s) and a little more, behind the picture. */
    private const val BEHIND_SECONDS = 15

    /** Never again by itself: the player is told once its reserve is played. */
    const val NEVER = Long.MAX_VALUE

    /**
     * The memory for the reserve, outside the app's own: a quarter of what the device has available above the level where
     * Android starts closing apps (the decoder has yet to take its own); 0 when that is too little to be of use.
     */
    fun memoryBytes(availableBytes: Long, lowLevelBytes: Long): Long =
        ((availableBytes - lowLevelBytes) / 4).coerceAtMost(MAX_MEMORY_BYTES).takeIf { it >= MIN_MEMORY_BYTES } ?: 0

    /** Whether the reserve may take more memory now: the rest of the device may have taken it since the film opened. */
    fun mayGrow(availableBytes: Long, lowLevelBytes: Long): Boolean = availableBytes > lowLevelBytes + lowLevelBytes / 2

    /** The room on disk, with [freeBytes] free there. */
    fun diskBytes(freeBytes: Long): Long = if (freeBytes < DISK_FLOOR_BYTES) 0 else (freeBytes / 10).coerceAtMost(MAX_DISK_BYTES)

    /**
     * What is kept behind the player's reading, which is [bufferBytes] ahead of the picture: enough for a step back when
     * it fits in half of the reserve; else a little, for a file whose sound and picture lie apart.
     */
    fun behindBytes(capacityBytes: Long, bufferBytes: Long?, bytesPerSecond: Long?): Long {
        if (bufferBytes == null || bytesPerSecond == null) return capacityBytes / 8
        val stepBack = bufferBytes + BEHIND_SECONDS * bytesPerSecond
        return if (stepBack <= capacityBytes / 2) stepBack else capacityBytes / 16
    }

    /**
     * The wait before the film is asked for again without the player knowing, after [attempt] tries in a row that failed
     * (0 after a cut); [status] is the server's answer, null for a cut or a connection that failed. [NEVER]: the answer
     * is the player's to know.
     */
    fun retryDelayMs(attempt: Int, status: Int?, retryAfterSeconds: Double?): Long = when (status) {
        null -> backoff(attempt)
        404, 410, 416 -> NEVER
        429, 503 -> retryAfterSeconds?.let { (it * 1_000).toLong().coerceIn(1_000, 120_000) } ?: backoff(attempt + 3)
        in 500..599 -> backoff(attempt + 2)
        // Refused: the connection just cut may still count for a moment on the account. Twice, no more.
        else -> if (attempt <= 2) 3_000 else NEVER
    }

    private fun backoff(attempt: Int): Long = (500L shl attempt.coerceIn(0, 5)).coerceAtMost(15_000)

    /** Whether a cut took so much of the reserve that memory alone may not cover the next: it was full, and little is left. */
    fun memoryTooSmall(memoryBytes: Long, aheadAtCut: Long, aheadNow: Long): Boolean =
        memoryBytes == 0L || (aheadAtCut >= memoryBytes * 3 / 8 && aheadNow < aheadAtCut / 4)

    enum class Shortage {
        /** While it answers, the provider sends less than the film needs: no reserve lasts. */
        SLOW,

        /** It sends enough while it answers: the time without a connection is what empties the reserve. */
        CUTS,
    }

    /** Why the reserve runs out: [receivedBytes] came in [readingMs] of waiting for them (no time spent full or cut). */
    fun shortage(receivedBytes: Long, readingMs: Long, filmBytesPerSecond: Long): Shortage =
        if (readingMs > 0 && receivedBytes * 1_000 / readingMs < filmBytesPerSecond * 11 / 10) Shortage.SLOW else Shortage.CUTS
}
