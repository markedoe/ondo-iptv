package com.markedoe.ondo.core.playback

import kotlinx.serialization.Serializable

/**
 * How far the subtitles of one stream are moved (docs/TRACKS.md): [ms] after the time they were made for (negative:
 * before). [key] is the stream's: its file has its own timing, so another version or another episode has its own offset.
 */
@Serializable
data class SubtitleOffset(
    /** Empty only for an entry saved damaged: it stands for no stream. */
    val key: String = "",
    val ms: Int = 0,
    /** When it was last set (epoch milliseconds). */
    val at: Long = 0,
)

/** The rules of the player's Subtitle sync: its steps, its limits, and what is kept of it. */
object SubtitleOffsets {
    const val STEP_MS = 100
    const val LIMIT_MS = 60_000

    /** Streams remembered at most per profile, the latest first. */
    const val MAX_STREAMS = 500

    /** One step from [ms], [later] or earlier: 0.1 s, then 0.5 s and 1 s once the key is held ([repeat], its repeat count). */
    fun moved(ms: Int, later: Boolean, repeat: Int = 0): Int {
        val step = when {
            repeat < 10 -> STEP_MS
            repeat < 30 -> 5 * STEP_MS
            else -> 10 * STEP_MS
        }
        return (if (later) ms + step else ms - step).coerceIn(-LIMIT_MS, LIMIT_MS)
    }

    /**
     * The key of the stream playing: [progressKey] (`playlist|KIND|id|episode`) as the title was started, or that of
     * the other source the viewer switched to ([sourceId]: a film's id, or `series/episode`), which is the key that
     * version has when it is started itself. Null for a channel or anything without a place in the history.
     */
    fun key(progressKey: String?, sourceId: String? = null): String? {
        val parts = progressKey?.split('|') ?: return null
        if (parts.size != 4 || parts[2].isEmpty()) return null
        if (sourceId == null) return progressKey
        val film = parts[3].isEmpty()
        val item = if (film) sourceId else sourceId.substringBeforeLast('/')
        val episode = if (film) "" else sourceId.substringAfterLast('/')
        return listOf(parts[0], parts[1], item, episode).joinToString("|")
    }

    /** What is kept for [key], 0 when nothing is. */
    fun of(kept: List<SubtitleOffset>, key: String?): Int =
        if (key.isNullOrEmpty()) 0 else kept.firstOrNull { it.key == key }?.ms?.coerceIn(-LIMIT_MS, LIMIT_MS) ?: 0

    /** [kept] with [ms] for [key], the latest first; 0 is not kept: a stream starts in sync. */
    fun remember(kept: List<SubtitleOffset>, key: String, ms: Int, at: Long): List<SubtitleOffset> {
        val others = kept.filter { it.key != key }
        return (if (ms == 0) others else listOf(SubtitleOffset(key, ms, at)) + others).take(MAX_STREAMS)
    }
}
