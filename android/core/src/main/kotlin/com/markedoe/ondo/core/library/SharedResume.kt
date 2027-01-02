package com.markedoe.ondo.core.library

import com.markedoe.ondo.core.model.HistoryEntry
import kotlinx.serialization.Serializable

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
    @Serializable
    data class Watched(val position: Double, val length: Double?, val watchedAt: Long, val resumable: Boolean)

    /**
     * What a version that starts without a shared place takes with it to the player: its own place ([ownWatchedAt],
     * [ownPosition], as in [source]) and the other versions'. Its length may only be known once it plays ([offer]).
     */
    @Serializable
    data class Elsewhere(val ownWatchedAt: Long?, val ownPosition: Double?, val others: List<Watched>)

    /** A length worth comparing: the player's ([measured]), else the provider's. One second is a mark's, not a film's. */
    fun length(measured: Double?, provider: Int?): Double? =
        measured?.takeIf { it.isFinite() && it > 1 } ?: provider?.takeIf { it > 1 }?.toDouble()

    fun sameLength(one: Double?, other: Double?): Boolean = one != null && other != null && kotlin.math.abs(one - other) < LENGTH_TOLERANCE

    /**
     * Which of [others] a version goes on from: the one watched last, of those that can be resumed, have its [length] and
     * were watched after it ([ownWatchedAt]; null: it has nothing of its own). With an unfinished place of its own
     * ([ownPosition]; null: none, or watched to its end), only one further on: a short look at another version never costs
     * it its place. Null: it keeps its own.
     */
    fun source(length: Double?, ownWatchedAt: Long?, ownPosition: Double?, others: List<Watched>): Int? =
        others.indices
            .filter { index ->
                val other = others[index]
                other.resumable && sameLength(length, other.length) && (ownWatchedAt == null || other.watchedAt > ownWatchedAt) &&
                    (ownPosition == null || start(other.position) > ownPosition) &&
                    !HistoryEntry.isFinished(start(other.position), length ?: 0.0)
            }
            // The first of a tie, in catalogue order.
            .maxByOrNull { others[it].watchedAt }

    /**
     * The player read the version's [length]: where to offer to go on, the place it would have started at had its length
     * been known. Null: nothing to offer (another cut, no length).
     */
    fun offer(length: Double?, elsewhere: Elsewhere): Double? =
        source(length(length, null), elsewhere.ownWatchedAt, elsewhere.ownPosition, elsewhere.others)?.let { start(elsewhere.others[it].position) }

    /** Where a version starts that goes on from [position] of another. */
    fun start(position: Double): Double = maxOf(0.0, position - STEP_BACK)
}
