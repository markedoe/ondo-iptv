package com.markedoe.ondo.core.library

import com.markedoe.ondo.core.model.HistoryEntry

/**
 * The resume point of one version of a film for another of the same length (docs/VERSIONS.md, "Where a film goes on"):
 * worked out when it is read, nothing of it is stored. The same as Apple's (`fixtures/film-versions/resume.json`).
 */
object SharedResume {
    /** Two versions whose lengths differ by less than this many seconds are one cut: a place in one is that place in the other. */
    const val LENGTH_TOLERANCE = 60.0

    /** A version goes on this many seconds before where another was left: their starts may differ a little. */
    const val STEP_BACK = 10.0

    /** What was watched of a version, in seconds; [length]: measured by the player, else the provider's; null when unknown. */
    data class Watched(val position: Double, val length: Double?, val watchedAt: Long, val resumable: Boolean)

    /** A length worth comparing: the player's ([measured]), else the provider's. One second is a mark's, not a film's. */
    fun length(measured: Double?, provider: Int?): Double? =
        measured?.takeIf { it.isFinite() && it > 1 } ?: provider?.takeIf { it > 1 }?.toDouble()

    fun sameLength(one: Double?, other: Double?): Boolean = one != null && other != null && kotlin.math.abs(one - other) < LENGTH_TOLERANCE

    /**
     * Which of [others] a version goes on from: the one watched last, of those that can be resumed, have its [length] and
     * were watched after it ([ownWatchedAt]; null: it has nothing of its own). Null: it keeps its own.
     */
    fun source(length: Double?, ownWatchedAt: Long?, others: List<Watched>): Int? =
        others.indices
            .filter { index ->
                val other = others[index]
                other.resumable && sameLength(length, other.length) && (ownWatchedAt == null || other.watchedAt > ownWatchedAt) &&
                    !HistoryEntry.isFinished(start(other.position), length ?: 0.0)
            }
            // The first of a tie, in catalogue order.
            .maxByOrNull { others[it].watchedAt }

    /** Where a version starts that goes on from [position] of another. */
    fun start(position: Double): Double = maxOf(0.0, position - STEP_BACK)
}
