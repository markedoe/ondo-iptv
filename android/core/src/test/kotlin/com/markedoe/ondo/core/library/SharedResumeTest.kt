package com.markedoe.ondo.core.library

import com.markedoe.ondo.core.HangGuard
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull
import org.junit.Rule

/** Where a version goes on from, from what was watched of the others: `fixtures/film-versions/resume.json`, Apple's too. */
class SharedResumeTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    private val fixture = Json.parseToJsonElement(File("../../fixtures/film-versions/resume.json").readText()).jsonObject

    @Test
    fun aVersionGoesOnFromTheOneOfItsLengthWatchedLast() {
        for (case in fixture["cases"]!!.jsonArray.map { it.jsonObject }) {
            fun value(element: JsonElement?) = element!!.jsonPrimitive
            val others = case["others"]!!.jsonArray.map { it.jsonObject }.map {
                SharedResume.Watched(value(it["position"]).double, value(it["length"]).doubleOrNull, value(it["at"]).long, value(it["resumable"]).boolean)
            }
            val source = SharedResume.source(value(case["length"]).doubleOrNull, value(case["own"]).longOrNull, case["ownPosition"]?.jsonPrimitive?.double, others)
            val name = value(case["name"]).content
            assertEquals(value(case["source"]).intOrNull, source, name)
            assertEquals(value(case["start"]).doubleOrNull, source?.let { SharedResume.start(others[it].position) }, name)
            // The length read by the player: the same place, offered.
            val elsewhere = SharedResume.Elsewhere(value(case["own"]).longOrNull, case["ownPosition"]?.jsonPrimitive?.double, others)
            assertEquals(value(case["start"]).doubleOrNull, SharedResume.offer(value(case["length"]).doubleOrNull, elsewhere), name)
        }
    }

    @Test
    fun itStartsTenSecondsBeforeNeverBeforeTheBeginning() {
        for (pair in fixture["starts"]!!.jsonArray.map { it.jsonArray }) {
            assertEquals(pair[1].jsonPrimitive.double, SharedResume.start(pair[0].jsonPrimitive.double))
        }
    }

    @Test
    fun theLengthIsThePlayersElseTheProviders() {
        assertEquals(6_000.0, SharedResume.length(6_000.0, 5_000))
        assertEquals(5_000.0, SharedResume.length(0.0, 5_000))
        assertEquals(5_000.0, SharedResume.length(1.0, 5_000), "one second is a mark's")
        assertEquals(null, SharedResume.length(null, 0))
        assertEquals(null, SharedResume.length(Double.NaN, null))
    }
}
