package com.markedoe.ondo.core.library

import java.time.LocalDate
import kotlinx.serialization.Serializable

/**
 * Which recent releases ([RecentReleases]) Home's carousel shows today: another choice every day, the same all day for a
 * profile and a playlist, going by what it showed and what the viewer really saw of it ([CarouselMemory]). The same rule,
 * constants and test vectors (`fixtures/carousel`) as the Apple core (`CarouselRotation.swift`).
 *
 * In order ([tiers]): the releases the carousel never listed, or a series with an episode out since; those it listed
 * without their page being seen; those seen; those at rest, the one seen longest ago first; and the titles of the last
 * carousel, the first [FIRST] of them at the very end. So each day opens on other titles than the day before, whether
 * the viewer looks at one page or at all of them. Within each, the day's own draw: a title's score ([RecentReleases.score],
 * an average rating for one with too few votes) plus up to [NEW_SPREAD], or [Selections.SPREAD] once listed, drawn from
 * the profile, the day and the title. A title rests for [REST_DAYS] days once seen on [DAYS_BEFORE_REST] days, unless a new
 * episode came out since. A title rated clearly badly ([isBad]) comes only when there is nothing else, and one in progress
 * is left out. Movies and series take turns within each, and two titles of the same main genre do not follow each other
 * when another can come between.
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

    /** The draw's share among the titles never listed: less than for the others, so that a well rated release comes early. */
    const val NEW_SPREAD = 1.0

    /** The first titles of a carousel: the ones most viewers see. They come back last the next day. */
    const val FIRST = 3

    /** The last known day counts while it is at most this long after the catalogue's download: later, it was a wrong clock's. */
    const val KNOWN_DAYS = 30L

    /**
     * The day the carousel goes by: [today], the device's date, unless its clock cannot be right (a TV starts before it
     * has the time from the network): never earlier than the catalogue's download ([fetched]) nor than the last day of a
     * carousel ([known]), but for one a wrong clock left in the future. Epoch days.
     */
    fun day(today: Long, fetched: Long?, known: Long?): Long {
        if (fetched == null || today == fetched) return today
        if (known != null && known <= today && fetched - today > KNOWN_DAYS) return today
        return maxOf(today, fetched, known?.takeIf { it - fetched <= KNOWN_DAYS } ?: fetched)
    }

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
     * carousel is first chosen (back from the player on another day), which stays first. Never a title released after [today]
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
        if (kept.size == size) return kept
        val taken = kept.mapTo(HashSet()) { it.identity }
        val others = pool.filter { it.identity !in taken && !it.inProgress }
        // Nothing better: a badly rated title rather than no carousel.
        val good = others.filterNot(::isBad).ifEmpty { if (kept.isEmpty()) others else emptyList() }

        val seen = memory.shown.associateBy { it.id }
        val result = ArrayList(kept)
        for (tier in tiers(good, seen, today, profile)) {
            val room = size - result.size
            if (room == 0) break
            val chosen = turns(tier, result.lastOrNull(), apart = false).take(room)
            result += turns(chosen, result.lastOrNull(), apart = true)
        }
        return result
    }

    /** Whether [candidate], last [seen] as told, is at rest on [today]. */
    fun isResting(candidate: RecentReleases.Candidate, seen: CarouselMemory.Shown?, today: Long): Boolean =
        seen != null && seen.days >= DAYS_BEFORE_REST && today - seen.last in 0..REST_DAYS && !hasNewEpisode(candidate.series, candidate.released, seen)

    internal fun hasNewEpisode(series: Boolean, released: Long?, seen: CarouselMemory.Shown): Boolean =
        series && released != null && seen.released != null && released > seen.released

    /** [titles] in the order they are chosen in, those of one step together. */
    private fun tiers(titles: List<RecentReleases.Candidate>, seen: Map<String, CarouselMemory.Shown>, today: Long, profile: String): List<List<RecentReleases.Candidate>> {
        val last = seen.values.maxOfOrNull { if (it.listed < today) it.listed else 0L } ?: 0L
        val steps = List(7) { ArrayList<RecentReleases.Candidate>() }
        for (title in titles) {
            val before = seen[title.identity]
            val step = when {
                before == null -> 0
                before.listed > 0 && before.listed >= last -> if (before.place >= FIRST) 4 else if (before.place > 0) 5 else 6
                hasNewEpisode(title.series, title.released, before) -> 0
                before.days == 0 -> 1
                isResting(title, before, today) -> 3
                else -> 2
            }
            steps[step] += title
        }
        val day = LocalDate.ofEpochDay(today).toString()
        fun drawn(titles: List<RecentReleases.Candidate>, spread: Double) = titles.map { title ->
            val rating = RecentReleases.carouselRating(title.average, title.votes) ?: WeightedRating.PRIOR_AVERAGE
            val score = rating + RecentReleases.freshness(today - (title.released ?: today), title.series)
            title to score + spread * Selections.draw("carousel:$profile|$day|${title.identity}")
        }.sortedWith(compareByDescending<Pair<RecentReleases.Candidate, Double>> { it.second }.thenBy { it.first.identity }).map { it.first }
        return steps.mapIndexed { step, group ->
            when (step) {
                0 -> drawn(group, NEW_SPREAD)
                3 -> RecentReleases.rank(group, today).sortedBy { seen.getValue(it.identity).last }
                // Of the last carousel, those not looked at first.
                4 -> drawn(group, Selections.SPREAD).sortedBy { if (seen.getValue(it.identity).days > 0) 1 else 0 }
                else -> drawn(group, Selections.SPREAD)
            }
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
 * What a profile saw of Home's carousel, on this device only and never synced: the titles it listed or that were seen
 * ([shown], by [RecentReleases.identity]), at most [LIMIT], and the carousel chosen today for each playlist ([plans]).
 */
@Serializable
data class CarouselMemory(val shown: List<Shown> = emptyList(), val plans: List<Plan> = emptyList()) {
    /**
     * A title the carousel showed: the last day it was seen ([last], an epoch day; 0: never), on how many days since it
     * last rested, its release then, and the last day it was in the carousel ([listed]; 0: never) and where ([place]).
     */
    @Serializable
    data class Shown(val id: String, val last: Long = 0, val days: Int = 0, val released: Long? = null, val listed: Long = 0, val place: Int = 0) {
        val day: Long get() = maxOf(last, listed)
    }

    /** The carousel of a playlist chosen on [day]: its titles in their order. */
    @Serializable
    data class Plan(val playlist: String, val day: Long, val ids: List<String>)

    /** The last day of a carousel shown or seen; null: none yet. */
    val lastDay: Long? get() = maxOf(shown.maxOfOrNull { it.day } ?: 0L, plans.maxOfOrNull { it.day } ?: 0L).takeIf { it > 0 }

    /** The carousel chosen on [today] for [playlist]; empty: none yet. */
    fun planned(playlist: String, today: Long): List<String> = plans.firstOrNull { it.playlist == playlist && it.day == today }?.ids.orEmpty()

    /**
     * [picked] shown as [playlist]'s carousel on [today]: the titles chosen before keep their places, those that no
     * longer show too (one marked unwatched again comes back to its own). The other days' plans go. [episodes]: the
     * release of the series' latest episodes, by identity.
     */
    fun planning(playlist: String, today: Long, picked: List<String>, episodes: Map<String, Long> = emptyMap()): CarouselMemory {
        val before = planned(playlist, today)
        val ids = (before + picked).distinct().take(PLAN_LIMIT)
        if (ids == before || ids.isEmpty()) return this
        val known = until(today)
        val entries = known.shown.associateByTo(LinkedHashMap()) { it.id }
        ids.forEachIndexed { place, id ->
            if (place < before.size) return@forEachIndexed
            val entry = entries[id] ?: Shown(id)
            val released = episodes[id]
            // Listed for a new episode: not seen yet.
            val isNew = CarouselRotation.hasNewEpisode(released != null, released, entry)
            entries[id] = entry.copy(days = if (isNew) 0 else entry.days, released = released ?: entry.released, listed = today, place = place)
        }
        return CarouselMemory(bounded(entries.values), known.plans.filter { it.day == today && it.playlist != playlist } + Plan(playlist, today, ids))
    }

    /** The title [id], released on [released], seen on [today]; the same memory when it already was that day or later. */
    fun seeing(id: String, released: Long?, series: Boolean, today: Long): CarouselMemory {
        val before = shown.firstOrNull { it.id == id } ?: Shown(id)
        if (before.last >= today) return this
        // Counted anew once it rested, or for a new episode.
        val again = before.days >= CarouselRotation.DAYS_BEFORE_REST && today - before.last > CarouselRotation.REST_DAYS ||
            CarouselRotation.hasNewEpisode(series, released, before)
        val now = before.copy(last = today, days = if (again) 1 else before.days + 1, released = released ?: before.released)
        return copy(shown = bounded(listOf(now) + shown.filter { it.id != id }))
    }

    /** Without what a wrong clock left after [today]. */
    fun until(today: Long): CarouselMemory =
        if ((lastDay ?: 0L) <= today) this else CarouselMemory(shown.filter { it.day <= today }, plans.filter { it.day <= today })

    companion object {
        /** The titles remembered at most: those shown longest ago go first. */
        const val LIMIT = 500

        /** The titles of a day's carousel remembered at most, those that left it meanwhile included. */
        const val PLAN_LIMIT = 60

        private fun bounded(entries: Collection<Shown>): List<Shown> = entries.sortedByDescending { it.day }.take(LIMIT)
    }
}
