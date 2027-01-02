package com.markedoe.ondo.core.playback

/**
 * The sizes, speeds and waits of the reserve of a film (docs/READ-AHEAD.md): what is read ahead of the player's own
 * buffer, so that a provider that cuts the connection is asked again while the film goes on.
 */
object ReadAheadRules {
    private const val MB = 1024L * 1024L

    const val MAX_MEMORY_BYTES = 384 * MB
    const val MIN_MEMORY_BYTES = 32 * MB

    const val MAX_CARD_BYTES = 2_048 * MB
    const val MIN_CARD_FREE_BYTES = 2_048 * MB

    /** Up to this far ahead, as fast as it comes; beyond, at most [FASTER] times the film's own speed. */
    const val FREE_SPEED_SECONDS = 60
    const val FASTER = 2

    /** On a network that counts what it carries, no further ahead than this. */
    const val METERED_SECONDS = 60

    /** Connections in a row that brought next to nothing: the film is not to be had that way. */
    const val MAX_FRUITLESS = 8

    /**
     * Behind the picture: several steps back of the remote (10 s each) in a row, in a scene heavier than the film as a
     * whole. Out of the reserve, a step back loses all that was ahead and waits for the provider.
     */
    private const val BEHIND_SECONDS = 60

    /** One step back and a little more: with no room for that, nothing is kept for it. */
    private const val LEAST_BEHIND_SECONDS = 15

    /** Never again by itself: the player is told once its reserve is played. */
    const val NEVER = Long.MAX_VALUE

    /**
     * The memory for the reserve, outside the app's own: a quarter of what the device has available above the level where
     * Android starts closing apps (the decoder has yet to take its own); 0 when that is too little to be of use.
     */
    fun memoryBytes(availableBytes: Long, lowLevelBytes: Long): Long =
        ((availableBytes - lowLevelBytes) / 4).coerceAtMost(MAX_MEMORY_BYTES).takeIf { it >= MIN_MEMORY_BYTES } ?: 0

    /** The room on a memory card: a quarter of what it has free, [MAX_CARD_BYTES] at most; 0 under [MIN_CARD_FREE_BYTES] free. */
    fun cardBytes(freeBytes: Long): Long = if (freeBytes < MIN_CARD_FREE_BYTES) 0 else (freeBytes / 4).coerceAtMost(MAX_CARD_BYTES)

    /** The device's memory while the reserve holds a part of it. */
    enum class Pressure {
        NONE,

        /** Nothing more is taken, and half goes back if it lasts. */
        SHORT,

        /** Android is closing apps: half goes back at once. */
        SEVERE,
    }

    /** What the device has left, which others may have taken since the film opened. */
    fun pressure(availableBytes: Long, lowLevelBytes: Long, isLow: Boolean): Pressure = when {
        isLow || availableBytes <= lowLevelBytes -> Pressure.SEVERE
        availableBytes <= lowLevelBytes + lowLevelBytes / 2 -> Pressure.SHORT
        else -> Pressure.NONE
    }

    /**
     * What is kept behind the player's reading, which is [bufferBytes] ahead of the picture: enough for a few steps back,
     * in half of the reserve at most; when not even one fits there, a little, for a file whose sound and picture lie apart.
     */
    fun behindBytes(capacityBytes: Long, bufferBytes: Long?, bytesPerSecond: Long?): Long {
        if (bufferBytes == null || bytesPerSecond == null) return capacityBytes / 8
        val most = capacityBytes / 2
        if (bufferBytes + LEAST_BEHIND_SECONDS * bytesPerSecond > most) return capacityBytes / 16
        return minOf(bufferBytes + BEHIND_SECONDS * bytesPerSecond, most)
    }

    /**
     * The wait before the film is asked for again without the player knowing, after [attempt] tries in a row that failed
     * (0 after a cut); [status] is the server's answer, null for a cut or a connection that failed; [random] (0 to 1) keeps
     * players from coming back together. [NEVER]: the answer is the player's to know.
     */
    fun retryDelayMs(attempt: Int, status: Int?, retryAfterSeconds: Double?, random: Double = 0.5): Long = when {
        status == null -> backoff(attempt)
        status == 429 || status == 503 -> retryAfterSeconds?.let { (it * 1_000).toLong().coerceIn(1_000, 120_000) } ?: backoff(attempt + 3)
        status in 500..599 -> backoff(attempt + 2)
        // The connection just cut may still count for a moment on the account; then, rarely enough not to weigh on it.
        isRefusal(status) -> if (attempt <= 2) 3_000 else 20_000 + (random * 10_000).toLong()
        else -> NEVER
    }

    /** The server says no to this account now, not that the film is not there. */
    fun isRefusal(status: Int): Boolean = status in 400..499 && status !in setOf(404, 410, 416, 429)

    /** What a connection must bring not to count as a failed try: a few seconds of the film. */
    fun worthBytes(filmBytesPerSecond: Long?): Long = filmBytesPerSecond?.let { (it * 5).coerceIn(256 * 1024L, 8 * MB) } ?: MB

    private fun backoff(attempt: Int): Long = (500L shl attempt.coerceIn(0, 5)).coerceAtMost(15_000)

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
