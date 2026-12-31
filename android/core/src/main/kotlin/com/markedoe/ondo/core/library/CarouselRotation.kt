package com.markedoe.ondo.core.library

import java.time.LocalDate
import kotlinx.serialization.Serializable

/**
 * Which recent releases ([RecentReleases]) Home's carousel shows today: another choice every day, the same all day for a
 * profile and a playlist, going by what the viewer really saw of it ([CarouselMemory]). The same rule, constants and
 * test vectors (`fixtures/carousel`) as the Apple core (`CarouselRotation.swift`).
 *
 * In order: the rated releases never seen yet, best first ([RecentReleases.score]); the rated ones seen before, in the
 * day's own draw (their score plus up to [Selections.SPREAD], drawn from the profile, the day and the title), those
 * seen the day before after the others; the releases with too few votes to be rated, never seen then seen, likewise.
 * When there are not enough of them, the titles at rest come back, the one seen longest ago first. A title rests for
 * [REST_DAYS] days once seen on [DAYS_BEFORE_REST] days; a series with a new episode since is not at rest. A title
 * rated clearly badly ([isBad]) comes only when there is nothing else, and one in progress is left out. Movies and
 * series take turns, and two titles of the same main genre do not follow each other when another can come between.
 */
object CarouselRotation {
    /** A page on screen this long was seen. */
    const val SEEN_MS = 2_000L

    /** Seen on this many days, a title rests. */
    const val DAYS_BEFORE_REST = 2

    /** The days a title rests, after the last one it was seen on. */
    const val REST_DAYS = 14L

    /** Rated under this by at least [BAD_VOTES] voters: clearly bad (TMDb's average is about 6.5). */
    const val BAD_AVERAGE = 5.5
    const val BAD_VOTES = 20

    fun isBad(candidate: RecentReleases.Candidate): Boolean =
        candidate.votes >= BAD_VOTES && candidate.average != null && candidate.average > 0.0 && candidate.average < BAD_AVERAGE

    /**
     * Whether a title in Continue Watching stays out of the carousel: always, but for a series whose latest episode came
     * out ([released]) after the day it was last watched ([watched]).
     */
    fun leavesOutInProgress(series: Boolean, released: Long?, watched: Long): Boolean = !(series && released != null && released > watched)

    /**
     * The carousel of [today] (an epoch day), up to [size] titles. [profile] seeds the day's draw; [planned]: the
     * identities of today's carousel as already chosen ([CarouselMemory.planned]), which keep their places while they may
     * still show, others coming after them only when there is room. [lead]: the title already on screen as a day's
     * carousel is first chosen (Home kept from the last start), which stays first. Never a title released after [today]
     * or outside its window, without artwork or of a [hidden] category.
     */
    fun pick(
        candidates: List<RecentReleases.Candidate>,
        today: Long,
        size: Int,
        profile: String = "",
        memory: CarouselMemory = CarouselMemory(),
        planned: List<String> = emptyList(),
        lead: String? = null,
        hidden: Set<String> = emptySet(),
    ): List<RecentReleases.Candidate> {
        if (size <= 0) return emptyList()
        val pool = RecentReleases.eligible(candidates, today, hidden)
        val byIdentity = pool.associateBy { it.identity }
        val kept = planned.ifEmpty { listOfNotNull(lead) }.distinct().mapNotNull { byIdentity[it] }.take(size)
        val room = size - kept.size
        if (room == 0) return kept
        val taken = kept.mapTo(HashSet()) { it.identity }
        val others = pool.filter { it.identity !in taken && !it.inProgress }
        // Nothing better: a badly rated title rather than no carousel.
        val good = others.filterNot(::isBad).ifEmpty { if (kept.isEmpty()) others else emptyList() }

        val seen = memory.shown.associateBy { it.id }
        val (resting, awake) = good.partition { isResting(it, seen[it.identity], today) }
        val fresh = turns(ordered(awake, seen, today, profile), kept.lastOrNull(), apart = false).take(room)
        val back = RecentReleases.rank(resting, today).sortedBy { seen.getValue(it.identity).last }
        val result = ArrayList(kept)
        result += turns(fresh, result.lastOrNull(), apart = true)
        if (fresh.size < room) {
            result += turns(back.take(room - fresh.size), result.lastOrNull(), apart = true)
        }
        return result
    }

    /** Whether [candidate], last [seen] as told, is at rest on [today]. */
    fun isResting(candidate: RecentReleases.Candidate, seen: CarouselMemory.Shown?, today: Long): Boolean =
        seen != null && seen.days >= DAYS_BEFORE_REST && today - seen.last in 0..REST_DAYS && !hasNewEpisode(candidate.series, candidate.released, seen)

    internal fun hasNewEpisode(series: Boolean, released: Long?, seen: CarouselMemory.Shown): Boolean =
        series && released != null && seen.released != null && released > seen.released

    /** The titles not at rest, in the order they are chosen in. */
    private fun ordered(awake: List<RecentReleases.Candidate>, seen: Map<String, CarouselMemory.Shown>, today: Long, profile: String): List<RecentReleases.Candidate> {
        val (rated, unrated) = awake.partition { RecentReleases.score(it, today) != null }
        val day = LocalDate.ofEpochDay(today).toString()
        return listOf(rated, unrated).flatMap { titles ->
            val (known, new) = titles.partition { it.identity in seen }
            val drawn = known.map { title ->
                val rating = RecentReleases.carouselRating(title.average, title.votes) ?: WeightedRating.PRIOR_AVERAGE
                val score = rating + RecentReleases.freshness(today - (title.released ?: today), title.series)
                title to score + Selections.SPREAD * Selections.draw("carousel:$profile|$day|${title.identity}")
            }.sortedWith(compareByDescending<Pair<RecentReleases.Candidate, Double>> { it.second }.thenBy { it.first.identity }).map { it.first }
            val (yesterday, before) = drawn.partition { today - seen.getValue(it.identity).last in 0..1 }
            RecentReleases.rank(new, today) + before + yesterday
        }
    }

    /**
     * Movies and series in turn after [previous] (the kind of the first one first without it), each kind in its order,
     * the rest of one kind at the end. [apart]: the next of its kind with another main genre than the title before goes
     * first, when there is one.
     */
    fun turns(ordered: List<RecentReleases.Candidate>, previous: RecentReleases.Candidate?, apart: Boolean): List<RecentReleases.Candidate> {
        val first = ordered.firstOrNull() ?: return emptyList()
        val (series, movies) = ordered.partition { it.series }.let { (s, m) -> ArrayDeque(s) to ArrayDeque(m) }
        var last = previous
        var wantsSeries = if (previous != null) !previous.series else first.series
        val result = ArrayList<RecentReleases.Candidate>(ordered.size)
        while (series.isNotEmpty() || movies.isNotEmpty()) {
            val queue = if (wantsSeries) series.ifEmpty { movies } else movies.ifEmpty { series }
            val genre = last?.genre
            val index = if (apart && genre != null) queue.indexOfFirst { it.genre != genre }.coerceAtLeast(0) else 0
            val next = queue.removeAt(index)
            result += next
            last = next
            wantsSeries = !next.series
        }
        return result
    }
}

/**
 * What a profile saw of Home's carousel, on this device only and never synced: the titles seen ([shown], by
 * [RecentReleases.identity]), at most [LIMIT] and none longer than a release stays in the carousel, and the carousel
 * chosen today for each playlist ([plans]).
 */
@Serializable
data class CarouselMemory(val shown: List<Shown> = emptyList(), val plans: List<Plan> = emptyList()) {
    /** A title seen: the last day ([last], an epoch day), on how many days since it last rested, and its release then. */
    @Serializable
    data class Shown(val id: String, val last: Long, val days: Int = 1, val released: Long? = null)

    /** The carousel of a playlist chosen on [day]: its titles in their order. */
    @Serializable
    data class Plan(val playlist: String, val day: Long, val ids: List<String>)

    /** The carousel chosen on [today] for [playlist]; empty: none yet. */
    fun planned(playlist: String, today: Long): List<String> = plans.firstOrNull { it.playlist == playlist && it.day == today }?.ids.orEmpty()

    /**
     * [picked] shown as [playlist]'s carousel on [today]: the titles chosen before keep their places, those that no
     * longer show too (one marked unwatched again comes back to its own). The other days' plans go.
     */
    fun planning(playlist: String, today: Long, picked: List<String>): CarouselMemory {
        val before = planned(playlist, today)
        val ids = (before + picked).distinct().take(PLAN_LIMIT)
        if (ids == before || ids.isEmpty()) return this
        return copy(plans = plans.filter { it.day == today && it.playlist != playlist } + Plan(playlist, today, ids))
    }

    /** The title [id], released on [released], seen on [today]; the same memory when it already was today. */
    fun seeing(id: String, released: Long?, series: Boolean, today: Long): CarouselMemory {
        val before = shown.firstOrNull { it.id == id }
        if (before != null && before.last == today) return this
        // Counted anew once it rested, or for a new episode.
        val again = before != null && (
            before.days >= CarouselRotation.DAYS_BEFORE_REST && today - before.last > CarouselRotation.REST_DAYS ||
                CarouselRotation.hasNewEpisode(series, released, before)
            )
        val now = Shown(id, today, if (before == null || again) 1 else before.days + 1, released ?: before?.released)
        val kept = shown.filter { it.id != id && today - it.last < RecentReleases.WIDEST }
        return copy(shown = (listOf(now) + kept).sortedByDescending { it.last }.take(LIMIT))
    }

    companion object {
        /** The titles remembered at most: those seen longest ago go first. */
        const val LIMIT = 500

        /** The titles of a day's carousel remembered at most, those that left it meanwhile included. */
        const val PLAN_LIMIT = 60
    }
}
