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
    private class Month(val profile: String, val start: Long, val days: Int, val size: Int, val candidates: List<Title>, val expected: List<List<String>>, val glanced: List<List<String>>)

    @Serializable
    private class Day(val today: Long, val fetched: Long?, val known: Long?, val expected: Long)

    @Serializable
    private class Vectors(val cases: List<Case>, val days: List<Day>, val month: Month)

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
            val shown = if (remembers) {
                CarouselRotation.pick(pool(today), today, size, profile, memory)
            } else {
                CarouselRotation.turns(RecentReleases.rank(RecentReleases.eligible(pool(today), today), today), null, apart = false).take(size)
            }
            if (remembers) {
                memory = memory.planning("p", today, shown.ids(), shown.filter { it.series }.associate { it.identity to it.released!! })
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

    /** The date the carousel goes by, whatever the device's clock says before it has the time from the network. */
    @Test
    fun aWrongClockIsNotFollowed() {
        for (day in vectors.days) assertEquals(day.expected, CarouselRotation.day(day.today, day.fetched, day.known), "${day.today}, fetched ${day.fetched}, known ${day.known}")
    }

    /** A month opened every day, about sixty titles in their window each day, by a viewer of one page, of three, of all. */
    @Test
    fun aMonthShowsManyTitlesAndNoneForLong() {
        assertEquals(month.expected, simulate().map { it.ids() })
        assertEquals(month.glanced, simulate(seen = 1).map { it.ids() })
        for (index in 0 until month.days) {
            val pool = RecentReleases.eligible(month.candidates.mapNotNull { it.on(month.start + index) }, month.start + index)
            assertTrue(pool.size in 50..70, "about sixty candidates: ${pool.size}")
        }
        fun first(days: List<List<RecentReleases.Candidate>>) = days.flatMap { it.take(CarouselRotation.FIRST) }.ids().distinct().size
        val best = first(simulate(remembers = false))
        for (size in listOf(15, 5)) for (seen in listOf(0, 1, 3, 15)) {
            val days = simulate(size = size, seen = seen)
            assertOtherTitlesEachDay(days, size, "$size titles, $seen seen")
            assertEquals(emptyList(), tooOften(days))
            assertTrue(days.flatten().none(CarouselRotation::isBad), "never one rated clearly badly")
            println("$size titles, $seen seen: different titles among the first three places $best -> ${first(days)}")
            assertTrue(first(days) >= 40, "$size titles, $seen seen: ${first(days)} among the first three places")
        }
        assertTrue(tooOften(simulate(remembers = false)).isNotEmpty(), "what the rule is for")
    }

    /** Few of the sixty have votes enough to be rated: another carousel each day all the same. */
    @Test
    fun fewRatedTitlesStillMakeAnotherCarouselEachDay() {
        val titles = month.candidates.mapIndexed { index, title -> if (index % 4 == 0) title else Title(title.id, title.average, 2, title.series, title.genre, releases = title.releases) }
        for (seen in listOf(0, 1, 3, 15)) {
            val days = simulate(seen = seen) { today -> titles.mapNotNull { it.on(today) } }
            assertOtherTitlesEachDay(days, 15, "$seen seen")
        }
    }

    /** The first three titles, and two thirds of all, are none of the day before's. */
    private fun assertOtherTitlesEachDay(days: List<List<RecentReleases.Candidate>>, size: Int, name: String) {
        days.zipWithNext().forEachIndexed { index, (before, now) ->
            assertEquals(size, now.size)
            assertTrue(now.take(CarouselRotation.FIRST).ids().none { it in before.ids() }, "$name, day ${index + 2}: other first titles")
            assertTrue(now.ids().count { it !in before.ids() } * 3 >= size * 2, "$name, day ${index + 2}: two thirds are others")
        }
    }

    /** A pool too small for that still never opens on the same title two days in a row. */
    @Test
    fun aSmallPoolOpensOnAnotherTitleEachDay() {
        for (count in 2..20) for (seen in listOf(0, 1, 3, 15)) {
            val titles = (1..count).map { title("t$it", it.toLong(), 6.0 + it % 3, series = it % 4 == 0) }
            simulate(seen = seen, days = 10) { today -> titles.map { it.copy(released = today - (TODAY - it.released!!)) } }.zipWithNext { before, now ->
                assertNotEquals(before.first().identity, now.first().identity, "$count titles, $seen seen")
                if (count >= 6) assertTrue(now.take(3).ids().none { it in before.take(3).ids() }, "$count titles, $seen seen")
            }
        }
    }

    /** A well rated film of the last days is in within three days, among three hundred releases never listed. */
    @Test
    fun aGoodNewReleaseComesEarly() {
        for (name in listOf("one", "two", "three", "four", "five")) {
            val days = simulate(days = 6, seen = 1) { today ->
                val pool = (0 until 300).map { title("t$it", it % 80L, 5.6 + it % 20 / 10.0, votes = if (it % 3 == 0) 0 else 300, today = month.start).copy(released = month.start - it % 80) }
                if (today < month.start + 2) pool else pool + title(name, 0, 8.2, 400, today = month.start + 1)
            }
            assertTrue(days.drop(2).take(3).any { day -> day.any { it.identity == name } }, name)
        }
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
        assertTrue("better" in now(pool + title("better", 0, 9.5, 9_000), TODAY + 1))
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
        // Listed for it and not seen: still to be seen the next days.
        val listed = memory.planning("p", TODAY, listOf("s"), mapOf("s" to TODAY)).shown.single()
        assertEquals(0, listed.days)
        assertFalse(CarouselRotation.isResting(title("s", 0, series = true), listed, TODAY + 1))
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
        for (day in 0 until 5L) for (list in listOf("one", "two")) memory = memory.planning(list, TODAY + day, listOf("a", "b"))
        assertEquals(listOf("one", "two"), memory.plans.map { it.playlist })
        assertTrue(memory.plans.all { it.day == TODAY + 4 })
        for (index in 0 until 100) memory = memory.planning("one", TODAY + 4, listOf("x$index"))
        assertEquals(CarouselMemory.PLAN_LIMIT, memory.planned("one", TODAY + 4).size)
    }

    /** A clock far in the future, then right again: what was known stays, what it left goes. */
    @Test
    fun aClockInTheFutureTakesNothingAway() {
        val before = CarouselMemory().planning("p", TODAY, listOf("a", "b")).seeing("a", TODAY, false, TODAY)
        val wrong = before.seeing("c", null, false, TODAY + 900).planning("p", TODAY + 900, listOf("c"))
        assertEquals(setOf("a", "b", "c"), wrong.shown.map { it.id }.toSet())
        assertEquals(TODAY + 900, wrong.lastDay)
        val right = wrong.planning("p", TODAY + 1, listOf("d"))
        assertEquals(before.shown.toSet(), right.shown.filter { it.id != "d" }.toSet())
        assertEquals(TODAY + 1, right.lastDay)
        assertSame(right, right.until(TODAY + 1))
    }

    /** Two profiles: each its own draw and its own memory. */
    @Test
    fun twoProfilesHaveTheirOwnCarousels() {
        val mine = simulate(profile = "main").map { it.ids() }
        val theirs = simulate(profile = "other").map { it.ids() }
        assertEquals(mine, simulate(profile = "main").map { it.ids() })
        assertTrue(mine.zip(theirs).all { (a, b) -> a != b }, "each its own, from the first day")
    }

    private companion object {
        const val TODAY = 20_762L
    }
}
