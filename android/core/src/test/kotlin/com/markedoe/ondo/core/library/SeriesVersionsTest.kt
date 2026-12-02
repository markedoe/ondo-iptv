package com.markedoe.ondo.core.library

import com.markedoe.ondo.core.HangGuard
import com.markedoe.ondo.core.model.Series
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Rule

/**
 * A series' versions: the groups written by hand in `fixtures/series-versions/golden.json`, the same file Apple's
 * `SeriesVersionsTests` reads, and the chips and default version of a series' page. Invented titles only.
 */
class SeriesVersionsTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    private val cases = Json.parseToJsonElement(File("../../fixtures/series-versions/golden.json").readText()).jsonObject["cases"]!!.jsonArray

    @Test
    fun everyCaseMakesItsExpectedGroups() {
        assertTrue(cases.isNotEmpty())
        for (case in cases.map { it.jsonObject }) {
            val name = case["name"]!!.jsonPrimitive.content
            val rows = case["rows"]!!.jsonArray.map { element ->
                val row = element.jsonObject
                Series(
                    id = row["id"]!!.jsonPrimitive.content,
                    name = row["name"]!!.jsonPrimitive.content,
                    categoryId = row["category"]!!.jsonPrimitive.content,
                    year = row["year"]?.jsonPrimitive?.intOrNull,
                    tmdbId = row["tmdb"]?.jsonPrimitive?.intOrNull,
                )
            }
            fun rowOf(show: Series) = rows.indexOfFirst { it === show }
            val versions = SeriesVersions.of(rows)
            val groups = (0 until versions.groupCount).map { group -> versions.versions(group).map(::rowOf) }
            assertEquals(case["groups"]!!.jsonArray.map { group -> group.jsonArray.map { it.jsonPrimitive.int } }, groups, name)
            for (sublist in (case["sublists"] as? JsonArray).orEmpty().map { it.jsonObject }) {
                val category = sublist["category"]!!.jsonPrimitive.content
                val shown = versions.distinct(rows.filter { it.categoryId == category }).map(::rowOf)
                assertEquals(sublist["distinct"]!!.jsonArray.map { it.jsonPrimitive.int }, shown, "$name, category $category")
            }
            assertEquals(rows.indices.toList(), groups.flatten().sorted(), name)
        }
    }

    private val body = listOf(
        Series(id = "x1", name = "The Body MULTI VFF", categoryId = "series-1", year = 2023),
        Series(id = "x2", name = "The Body 4K DOLBY VISION", categoryId = "series-2", year = 2023),
    )

    @Test
    fun theTitleLeavesOutDolbyVisionWrittenInFull() {
        assertEquals("The Body", CatalogueMatcher.displayTitle("The Body 4K DOLBY VISION"))
        assertEquals("The Body", CatalogueMatcher.displayTitle("The Body Dolby Vision"))
        // One word alone, or the whole name, stays.
        assertEquals("Vision", CatalogueMatcher.displayTitle("Vision"))
        assertEquals("Dolby Vision", CatalogueMatcher.displayTitle("Dolby Vision"))
        assertEquals("The Vision", CatalogueMatcher.displayTitle("The Vision"))
    }

    @Test
    fun aLanguageVersionAndA4kDolbyVisionOneAreOneSeries() {
        val versions = SeriesVersions.of(body)
        assertEquals(1, versions.groupCount)
        assertEquals(listOf(body[0]), versions.distinct(body))
        assertEquals(body, versions.versions(body[1]))
        assertTrue(versions.hasVersions(body[0]))
        assertEquals(setOf("x1", "x2"), versions.expand(setOf("x2")))
        // "Group versions" off: each series as the playlist lists it.
        val none = SeriesVersions.of(body, grouped = false)
        assertFalse(none.isGrouped)
        assertEquals(body, none.distinct(body))
        assertEquals(listOf(body[1]), none.versions(body[1]))
        assertEquals(setOf("x2"), none.expand(setOf("x2")))
    }

    @Test
    fun itsPageOffersEachVersionAsAChip() {
        val choices = SeriesVersions.choices(body, { null })
        assertEquals(2, choices.size)
        assertEquals(listOf("x1", "x2"), choices.map { it.id })
        assertEquals(2, choices.map { it.label }.toSet().size)
        assertTrue(choices[1].label.startsWith("4K Dolby Vision"), choices[1].label)
        // A version alone has no chip of its own to tell apart.
        assertEquals(listOf("Standard"), SeriesVersions.choices(body.take(1), { null }).map { it.label })
    }

    /** Every case grouped the same whatever the order of its rows (the version without a year included). */
    @Test
    fun theGroupsDoNotDependOnTheOrderOfTheRows() {
        for (case in cases.map { it.jsonObject }) {
            val rows = case["rows"]!!.jsonArray.map { element ->
                val row = element.jsonObject
                Series(
                    id = row["id"]!!.jsonPrimitive.content, name = row["name"]!!.jsonPrimitive.content,
                    categoryId = row["category"]!!.jsonPrimitive.content, year = row["year"]?.jsonPrimitive?.intOrNull,
                    tmdbId = row["tmdb"]?.jsonPrimitive?.intOrNull,
                )
            }
            fun groups(list: List<Series>): Set<Set<String>> {
                val versions = SeriesVersions.of(list)
                return (0 until versions.groupCount).mapTo(HashSet()) { group -> versions.versions(group).mapTo(HashSet()) { it.id } }
            }
            assertEquals(groups(rows), groups(rows.reversed()), case["name"]!!.jsonPrimitive.content)
        }
    }

    /** A version without a year merged with one of a year: its chip and the dated one's say which is which. */
    @Test
    fun chipsOfDifferentYearsSayTheirYear() {
        val dated = Series(id = "y1", name = "Harbour Lights", categoryId = "c", year = 2024)
        val undated = Series(id = "y2", name = "Harbour Lights", categoryId = "c")
        val versions = SeriesVersions.of(listOf(dated, undated))
        assertEquals(1, versions.groupCount)
        val choices = SeriesVersions.choices(versions.versions(dated), { null })
        assertEquals(listOf(listOf("y1"), listOf("y2")), choices.map { chip -> chip.members.map { it.id } })
        assertEquals(listOf("Standard · 2024", "Standard"), choices.map { it.label })
        // The same year on every chip: no year in the labels.
        assertTrue(SeriesVersions.choices(body, { null }).none { "2023" in it.label })
    }

    @Test
    fun theDefaultVersionFollowsTheFilmsRules() {
        val categories: (String) -> String? = { null }
        // In progress first, then the one chosen last, then the one the screen suits best, then the first.
        assertEquals("x2", SeriesVersions.defaultVersion(body, "x2", listOf("x1"), PictureSupport(), categories)?.id)
        assertEquals("x1", SeriesVersions.defaultVersion(body, null, listOf("x1"), PictureSupport(uhd = true), categories)?.id)
        assertEquals("x2", SeriesVersions.defaultVersion(body, null, emptyList(), PictureSupport(hdr = true, dolbyVision = true, uhd = true), categories)?.id)
        assertEquals("x1", SeriesVersions.defaultVersion(body, null, emptyList(), PictureSupport(), categories)?.id)
    }
}
