package com.markedoe.ondo.core.library

import com.markedoe.ondo.core.HangGuard
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Rule

/**
 * The carousel's choice of the day and what it remembers. The Apple core has the same tests (`CarouselRotationTests.swift`)
 * and the same vectors (`fixtures/carousel/cases.json`).
 */
class CarouselRotationTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @Serializable
    private class Title(
        val id: String, val average: Double, val votes: Int, val series: Boolean, val genre: String? = null, val inProgress: Boolean = false,
        val released: Long? = null, val releases: List<Long> = emptyList(),
    ) {
        /** As it stands on [today]: a series by its latest episode out. */
        fun on(today: Long) = (released ?: releases.lastOrNull { it <= today })?.let {
            RecentReleases.Candidate(id, id, it, average, votes, series = series, genre = genre, inProgress = inProgress)
        }
    }

    @Serializable
    private class Case(
        val name: String, val today: Long, val size: Int, val profile: String, val candidates: List<Title>, val memory: List<CarouselMemory.Shown>,
        val planned: List<String> = emptyList(), val lead: String? = null, val expected: List<String>,
    )

    @Serializable
    private class Month(val profile: String, val start: Long, val days: Int, val size: Int, val candidates: List<Title>, val expected: List<List<String>>)

    @Serializable
    private class Vectors(val cases: List<Case>, val month: Month)

    private val vectors = Json.decodeFromString<Vectors>(File("../../fixtures/carousel/cases.json").readText())
    private val month = vectors.month

    private fun title(id: String, daysAgo: Long, average: Double = 7.0, votes: Int = 500, series: Boolean = false, today: Long = TODAY) =
        RecentReleases.Candidate(id, id, today - daysAgo, average, votes, series = series)

    private fun List<RecentReleases.Candidate>.ids() = map { it.identity }

    /**
     * The carousel on each day of the month: its viewer opens the app every day and sees its first [seen] titles.
     * [remembers] false: the carousel as it was, the best ranked every day.
     */
    private fun simulate(
        profile: String = month.profile, size: Int = month.size, seen: Int = size, remembers: Boolean = true, days: Int = month.days,
        pool: (Long) -> List<RecentReleases.Candidate> = { today -> month.candidates.mapNotNull { it.on(today) } },
    ): List<List<RecentReleases.Candidate>> {
        var memory = CarouselMemory()
        return (0 until days).map { index ->
            val today = month.start + index
            val shown = CarouselRotation.pick(pool(today), today, size, profile, memory)
            if (remembers) {
                memory = memory.planning("p", today, shown.ids())
                for (title in shown.take(seen)) memory = memory.seeing(title.identity, title.released, title.series, today)
            }
            shown
        }
    }

    /** The titles seen more than two days in a row without a new episode. */
    private fun tooOften(days: List<List<RecentReleases.Candidate>>): List<String> =
        days.windowed(3).flatMap { (a, b, c) -> c.filter { title -> listOf(a, b).all { day -> day.any { it.identity == title.identity && it.released == title.released } } } }.ids()

    @Test
    fun theSharedCases() {
        for (case in vectors.cases) {
            val candidates = case.candidates.mapNotNull { it.on(case.today) }
            fun pick(order: List<RecentReleases.Candidate>) =
                CarouselRotation.pick(order, case.today, case.size, case.profile, CarouselMemory(case.memory), case.planned, case.lead).ids()
            assertEquals(case.expected, pick(candidates), case.name)
            assertEquals(pick(candidates), pick(candidates.reversed()), "${case.name}: whatever the order they come in")
        }
    }

    /** A month opened every day, about sixty titles in their window each day. */
    @Test
    fun aMonthShowsManyTitlesAndNoneForLong() {
        val days = simulate()
        assertEquals(month.expected, days.map { it.ids() })
        for (index in 0 until month.days) {
            val pool = RecentReleases.eligible(month.candidates.mapNotNull { it.on(month.start + index) }, month.start + index)
            assertTrue(pool.size in 50..70, "about sixty candidates: ${pool.size}")
            assertEquals(month.size, days[index].size)
            assertTrue(days[index].none(CarouselRotation::isBad), "never one rated clearly badly")
            if (index > 0) assertNotEquals(days[index - 1].ids(), days[index].ids(), "another carousel each day")
        }
        assertEquals(emptyList(), tooOften(days))
        val before = simulate(remembers = false)
        for ((name, size, seen) in listOf(Triple("15 titles, all seen", 15, 15), Triple("15 titles, 5 seen", 15, 5), Triple("15 titles, 1 seen", 15, 1), Triple("5 titles, all seen", 5, 5))) {
            val now = simulate(size = size, seen = seen).map { it.take(seen) }
            val old = simulate(size = size, remembers = false).map { it.take(seen) }
            fun distinct(days: List<List<RecentReleases.Candidate>>) = days.flatten().ids().distinct().size
            fun most(days: List<List<RecentReleases.Candidate>>) = days.flatten().ids().groupingBy { it }.eachCount().values.max()
            fun renewed(days: List<List<RecentReleases.Candidate>>) = days.zipWithNext { a, b -> b.ids().count { it !in a.ids() } }.average()
            println("$name: different titles ${distinct(old)} -> ${distinct(now)}, days the most seen one shows ${most(old)} -> ${most(now)}, new from one day to the next ${"%.1f".format(renewed(old))} -> ${"%.1f".format(renewed(now))} of $seen")
            assertTrue(distinct(now) > distinct(old), name)
            assertEquals(emptyList(), tooOften(now), name)
        }
        assertTrue(tooOften(before).isNotEmpty(), "what the rule is for")
    }

    /** The same day, the same carousel: started again, more releases known, a title seen meanwhile; one gone leaves, its place taken at the end. */
    @Test
    fun theCarouselStaysTheSameAllDay() {
        val pool = (1..12).map { title("t$it", it.toLong(), 6.0 + it % 4) }
        var memory = CarouselMemory()
        val morning = CarouselRotation.pick(pool, TODAY, 6, "p", memory).ids()
        memory = memory.planning("list", TODAY, morning)
        for (id in morning.take(3)) memory = memory.seeing(id, TODAY - 1, false, TODAY)
        fun now(titles: List<RecentReleases.Candidate>, day: Long = TODAY) = CarouselRotation.pick(titles, day, 6, "p", memory, memory.planned("list", day)).ids()
        assertEquals(morning, now(pool))
        assertEquals(morning, now(pool + title("better", 0, 9.5, 9_000)), "a release known since waits for tomorrow")
        assertEquals("better", now(pool + title("better", 0, 9.5, 9_000), TODAY + 1).first())
        // Watched, or its category hidden: the app no longer gives it.
        val without = now(pool.filter { it.id != morning[1] })
        assertEquals(morning - morning[1], without.dropLast(1))
        assertFalse(without.last() in morning)
        memory = memory.planning("list", TODAY, without)
        assertEquals(without, now(pool.filter { it.id != morning[1] }))
        assertEquals(morning, now(pool), "back: its own place")
        // Started from the carousel, a title stays in it today, not tomorrow.
        val started = pool.map { if (it.id == morning[0]) it.copy(inProgress = true) else it }
        assertEquals(morning, now(started))
        assertFalse(morning[0] in now(started, TODAY + 1))
    }

    /** Three titles in all: they come back every day, in another order, rather than an empty carousel. */
    @Test
    fun aTinyPoolRepeatsRatherThanStayingEmpty() {
        val titles = listOf(title("a", 1, 8.0), title("b", 2, 7.0), title("c", 3, 6.8), title("bad", 1, 3.0))
        val days = simulate(days = 10) { today -> titles.map { it.copy(released = today - (TODAY - it.released!!)) } }
        for (day in days) assertEquals(setOf("a", "b", "c"), day.ids().toSet(), "all three, never the badly rated one")
    }

    @Test
    fun aSeriesWithANewEpisodeComesBackAtOnce() {
        var memory = CarouselMemory()
        for (day in TODAY - 2..TODAY - 1) memory = memory.seeing("s", TODAY - 5, true, day)
        val seen = memory.shown.single()
        assertTrue(CarouselRotation.isResting(title("s", 5, series = true), seen, TODAY))
        assertFalse(CarouselRotation.isResting(title("s", 0, series = true), seen, TODAY), "a new episode")
        assertTrue(CarouselRotation.isResting(title("s", 0), seen, TODAY), "a movie dated otherwise since is not one")
        // Counted anew from the new episode.
        assertEquals(1, memory.seeing("s", TODAY, true, TODAY).shown.single().days)
        // In progress: only a series with an episode out since it was watched is not left out.
        assertFalse(CarouselRotation.leavesOutInProgress(series = true, released = TODAY, watched = TODAY - 1))
        assertTrue(CarouselRotation.leavesOutInProgress(series = true, released = TODAY - 1, watched = TODAY - 1))
        assertTrue(CarouselRotation.leavesOutInProgress(series = true, released = null, watched = TODAY - 1))
        assertTrue(CarouselRotation.leavesOutInProgress(series = false, released = TODAY, watched = TODAY - 1))
    }

    @Test
    fun aRestLastsFourteenDaysAndIsCountedAnew() {
        var memory = CarouselMemory().seeing("a", 5, false, TODAY)
        assertSame(memory, memory.seeing("a", 5, false, TODAY), "once a day")
        assertFalse(CarouselRotation.isResting(title("a", 1), memory.shown.single(), TODAY + 1))
        memory = memory.seeing("a", 5, false, TODAY + 3)
        assertTrue(CarouselRotation.isResting(title("a", 1), memory.shown.single(), TODAY + 17))
        assertFalse(CarouselRotation.isResting(title("a", 1), memory.shown.single(), TODAY + 18))
        assertEquals(3, memory.seeing("a", 5, false, TODAY + 10).shown.single().days, "shown at rest, for want of others")
        assertEquals(1, memory.seeing("a", 5, false, TODAY + 18).shown.single().days)
    }

    @Test
    fun theMemoryIsBounded() {
        var memory = CarouselMemory()
        for (index in 0 until 700) memory = memory.seeing("t$index", TODAY, false, TODAY + index / 100)
        assertEquals(CarouselMemory.LIMIT, memory.shown.size)
        assertTrue(memory.shown.any { it.id == "t699" } && memory.shown.none { it.id == "t0" }, "those seen longest ago go")
        memory = memory.seeing("new", TODAY, false, TODAY + 6 + RecentReleases.WIDEST)
        assertEquals(listOf("new"), memory.shown.map { it.id }, "none longer than a release stays in the carousel")
        for (day in 0 until 5L) for (list in listOf("one", "two")) memory = memory.planning(list, TODAY + day, listOf("a", "b"))
        assertEquals(listOf("one", "two"), memory.plans.map { it.playlist })
        assertTrue(memory.plans.all { it.day == TODAY + 4 })
        for (index in 0 until 100) memory = memory.planning("one", TODAY + 4, listOf("x$index"))
        assertEquals(CarouselMemory.PLAN_LIMIT, memory.planned("one", TODAY + 4).size)
    }

    /** Two profiles: each its own draw and its own memory. */
    @Test
    fun twoProfilesHaveTheirOwnCarousels() {
        val mine = simulate(profile = "main").map { it.ids() }
        val theirs = simulate(profile = "other").map { it.ids() }
        assertEquals(mine, simulate(profile = "main").map { it.ids() })
        assertEquals(mine.first(), theirs.first(), "nothing seen yet: the same best releases")
        assertTrue(mine.zip(theirs).drop(3).count { (a, b) -> a != b } > 20, "then each its own")
    }

    private companion object {
        const val TODAY = 20_762L
    }
}
