package com.markedoe.ondo.core.library

import com.markedoe.ondo.core.HangGuard
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/** When the rating prompt is asked for (`fixtures/rate-prompt`, the same cases as the Swift `RatePromptTests`). */
class RatePromptTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    private val json = Json { ignoreUnknownKeys = true }
    private val cases: JsonObject = Json.parseToJsonElement(File("../../fixtures/rate-prompt/cases.json").readText()).jsonObject

    private fun state(element: kotlinx.serialization.json.JsonElement?): RatePromptState =
        json.decodeFromJsonElement(RatePromptState.serializer(), element!!)

    @Test
    fun theThresholdsAreTheFixturesOnes() {
        val thresholds = cases.getValue("thresholds").jsonObject
        assertEquals(thresholds.getValue("titles").jsonPrimitive.int, RatePrompt.TITLES)
        assertEquals(thresholds.getValue("daysSinceFirst").jsonPrimitive.int, RatePrompt.DAYS_SINCE_FIRST)
        assertEquals(thresholds.getValue("daysBetweenAsks").jsonPrimitive.int, RatePrompt.DAYS_BETWEEN_ASKS)
    }

    @Test
    fun theSystemPromptIsAskedForOnlyAtAnEngagedViewersPause() {
        val asks = cases.getValue("asks").jsonArray.map { it.jsonObject }
        assertTrue(asks.isNotEmpty())
        for (case in asks) {
            val moment = json.decodeFromJsonElement(RatePromptMoment.serializer(), case.getValue("moment"))
            val expected = case.getValue("expected").jsonPrimitive.content.toBoolean()
            assertEquals(case.getValue("name").jsonPrimitive.content, expected, RatePrompt.shouldAsk(state(case["state"]), moment))
        }
    }

    @Test
    fun aTitleWatchedToTheEndIsCounted() {
        for (case in cases.getValue("finished").jsonArray.map { it.jsonObject }) {
            val now = case.getValue("now").jsonPrimitive.long
            val key = case.getValue("key").jsonPrimitive.content
            assertEquals(case.getValue("name").jsonPrimitive.content, state(case["expected"]), RatePrompt.finished(state(case["state"]), key, now))
        }
    }

    @Test
    fun anAskIsKeptWithItsVersion() {
        for (case in cases.getValue("asked").jsonArray.map { it.jsonObject }) {
            val now = case.getValue("now").jsonPrimitive.long
            val version = case.getValue("version").jsonPrimitive.content
            assertEquals(case.getValue("name").jsonPrimitive.content, state(case["expected"]), RatePrompt.asked(state(case["state"]), now, version))
        }
    }

    /** A fake clock over a viewer's months: five titles in a week, one ask per version, 120 days apart at least. */
    @Test
    fun aViewersMonthsWithAFakeClock() {
        val day = 86_400L
        var clock = 1_800_000_000L
        var state = RatePromptState()
        fun moment(version: String) = RatePromptMoment(now = clock, version = version, finishedTitle = true)
        repeat(5) {
            state = RatePrompt.finished(state, "p1|MOVIE|$it|", clock)
            // The same title again the same day: not counted twice.
            state = RatePrompt.finished(state, "p1|MOVIE|$it|", clock)
            assertFalse("day ${it + 1}", RatePrompt.shouldAsk(state, moment("2.3.0")))
            clock += day
        }
        assertEquals(5, state.titlesFinished)
        clock += 2 * day
        assertTrue(RatePrompt.shouldAsk(state, moment("2.3.0")))
        state = RatePrompt.asked(state, clock, "2.3.0")
        assertFalse("same version", RatePrompt.shouldAsk(state, moment("2.3.0")))
        clock += 30 * day
        assertFalse("a new version a month later", RatePrompt.shouldAsk(state, moment("2.4.0")))
        clock += 90 * day
        assertTrue("a new version 120 days later", RatePrompt.shouldAsk(state, moment("2.4.0")))
    }
}
