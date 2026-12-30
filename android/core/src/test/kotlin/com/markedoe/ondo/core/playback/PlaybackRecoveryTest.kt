package com.markedoe.ondo.core.playback

import com.markedoe.ondo.core.HangGuard
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Rule

/**
 * What the player does when a film or an episode stops, and the other sources it may ask about: the table written by
 * hand in `fixtures/playback-recovery/ladder.json`, the same file Apple's `PlaybackRecoveryTests` replays.
 */
class PlaybackRecoveryTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    private val table = Json.parseToJsonElement(File("../../fixtures/playback-recovery/ladder.json").readText()).jsonObject

    private fun JsonObject.number(key: String): Double? = this[key]?.takeUnless { it is JsonNull }?.jsonPrimitive?.double

    private fun JsonObject.text(key: String): String? = this[key]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content

    private fun JsonObject.flag(key: String, default: Boolean): Boolean = this[key]?.jsonPrimitive?.boolean ?: default

    private fun rules(overrides: JsonObject?): PlaybackRecovery.Rules {
        val base = PlaybackRecovery.Rules()
        if (overrides == null) return base
        // A rule the table names that this test does not read would pass unnoticed.
        assertTrue(overrides.keys.all { it == "maxActions" || it == "freshAfter" }, "unknown rule in ${overrides.keys}")
        return base.copy(
            maxActions = overrides["maxActions"]?.jsonPrimitive?.int ?: base.maxActions,
            freshAfter = overrides.number("freshAfter") ?: base.freshAfter,
        )
    }

    @Test
    fun theLadderOfTheSharedTable() {
        val cases = table["cases"]!!.jsonArray.map { it.jsonObject }
        assertTrue(cases.size >= 20)
        for (case in cases) {
            val name = case.text("name")!!
            val factor = case.number("jitter") ?: 1.0
            val recovery = PlaybackRecovery(rules(case["rules"]?.jsonObject)) { factor }
            var position = 0.0
            var bytes = 0L
            case["steps"]!!.jsonArray.map { it.jsonObject }.forEachIndexed { index, step ->
                val where = "$name, step $index"
                var action: RecoveryAction? = null
                var firedAt: Double? = null
                when (val what = step.text("do")) {
                    "opened" -> {
                        position = step.number("position") ?: 0.0
                        recovery.opened(step.number("t")!!, position)
                    }
                    "seeked" -> {
                        position = step.number("position")!!
                        recovery.seeked(step.number("t")!!, position, step.flag("withinBuffer", false))
                    }
                    "goOnWithoutNetwork" -> action = recovery.goOnWithoutNetwork(step.number("t")!!)
                    "restart" -> recovery.restart()
                    "keepTrying" -> recovery.keepTrying()
                    "questionWithdrawn" -> recovery.questionWithdrawn()
                    "play" -> {
                        val from = step.number("from")!!
                        val samples = Math.round((step.number("to")!! - from) / 0.5).toInt()
                        action = RecoveryAction.NONE
                        for (sample in 0..samples) {
                            val now = from + sample * 0.5
                            if (step.flag("moving", true)) position += 0.5
                            if (step.flag("receiving", true)) bytes += 1_000
                            val answer = recovery.progress(now, position, bytes, step.flag("plays", true))
                            if (answer.kind != RecoveryAction.Kind.NONE) {
                                action = answer
                                firedAt = now
                                break
                            }
                        }
                    }
                    "progress" -> action = recovery.progress(step.number("t")!!, step.number("position")!!, step.number("bytes")!!.toLong(), step.flag("plays", true))
                    "error" -> action = recovery.error(step.number("t")!!, RecoveryFault.valueOf(step.text("fault")!!), step.number("retryAfter"))
                    "ended" -> action = recovery.ended(step.number("t")!!, step.number("position")!!, step.number("duration"))
                    "network" -> action = recovery.network(step.number("t")!!, step.flag("available", true))
                    else -> error("unknown step $what in $where")
                }
                step["expect"]?.jsonObject?.let { expected ->
                    val got = requireNotNull(action) { "$where expects an action" }
                    assertEquals(RecoveryAction.Kind.valueOf(expected.text("kind")!!), got.kind, where)
                    assertEquals(expected.number("after") ?: 0.0, got.after, 1e-6, where)
                    assertEquals(expected["attempt"]?.jsonPrimitive?.int ?: 0, got.attempt, where)
                    assertEquals(expected["of"]?.jsonPrimitive?.int ?: 0, got.of, where)
                    assertEquals(expected.text("fault")?.let(RecoveryFault::valueOf), got.fault, where)
                    expected.number("at")?.let { assertEquals(it, firedAt, where) }
                }
                step["state"]?.jsonObject?.forEach { (key, value) ->
                    when (key) {
                        "offers" -> assertEquals(value.jsonPrimitive.boolean, recovery.offersAlternate, where)
                        "asksSlow" -> assertEquals(value.jsonPrimitive.boolean, recovery.asksSlow, where)
                        "waitsOnSlowSource" -> assertEquals(value.jsonPrimitive.boolean, recovery.waitsOnSlowSource, where)
                        "phase" -> assertEquals(PlaybackRecovery.Phase.valueOf(value.jsonPrimitive.content), recovery.phase, where)
                        "attempts" -> assertEquals(value.jsonPrimitive.int, recovery.attempts, where)
                        "resume" -> assertEquals(value.jsonPrimitive.double, recovery.resumePosition, 1e-6, where)
                        else -> error("unknown state $key in $where")
                    }
                }
            }
        }
    }

    @Test
    fun httpStatusesAndRetryAfter() {
        table["statuses"]!!.jsonObject.forEach { (status, fault) ->
            assertEquals(RecoveryFault.valueOf(fault.jsonPrimitive.content), PlaybackRecovery.fault(status.toInt()), status)
        }
        for (row in table["retryAfter"]!!.jsonArray.map { it.jsonObject }) {
            assertEquals(row.number("seconds"), PlaybackRecovery.retryAfter(row.text("header")), row.toString())
        }
    }

    /** The jitter of a player in use stays within a fifth of the wait, either way. */
    @Test
    fun theDefaultJitterStaysNearTheWait() {
        repeat(200) {
            val recovery = PlaybackRecovery()
            recovery.opened(0.0)
            val wait = recovery.error(1.0, RecoveryFault.TIMEOUT).after
            assertTrue(wait in 0.8..1.2, "wait $wait")
        }
    }

    @Test
    fun theOtherSourcesOfTheSharedTable() {
        fun candidate(row: JsonObject) = SourceCandidate(
            id = row.text("id")!!, chip = row.text("chip")!!, language = row.text("language") ?: "", quality = row["quality"]?.jsonPrimitive?.int ?: 0,
            sameHeaders = row.flag("sameHeaders", true), hidden = row.flag("hidden", false),
        )
        val cases = table["alternates"]!!.jsonArray.map { it.jsonObject }
        assertTrue(cases.size >= 4)
        for (case in cases) {
            val expected = case["expect"]!!.jsonArray.map { it.jsonObject }.map { AlternateSource(it.text("id")!!, AlternateSource.Kind.valueOf(it.text("kind")!!)) }
            val found = PlaybackAlternates.of(
                candidate(case["playing"]!!.jsonObject),
                case["candidates"]!!.jsonArray.map { candidate(it.jsonObject) },
                case["failing"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet(),
            )
            assertEquals(expected, found, case.text("name"))
        }
    }

    /** A source that failed is remembered half an hour, and forgotten when it plays well again. */
    @Test
    fun aFailingSourceIsRememberedHalfAnHour() {
        val memory = SourceMemory()
        memory.failed("a", 1_000.0)
        memory.failed("b", 1_600.0)
        assertEquals(setOf("a", "b"), memory.failing(1_700.0))
        assertEquals(setOf("b"), memory.failing(1_000.0 + SourceMemory.FAILING_FOR))
        assertTrue(memory.recovered("b"))
        assertEquals(emptySet(), memory.failing(1_700.0))
        // Kept across a restart of the app, read back as it was written.
        memory.failed("c", 2_000.0)
        assertEquals(setOf("c"), SourceMemory(memory.entries).failing(2_100.0))
    }

    /**
     * Before the fix a source that failed stayed asked about last for half an hour, even once it played well again:
     * nothing said it played well. It does after a minute in a row since its opening, never at its first picture.
     */
    @Test
    fun aSourceThatPlaysAMinuteInARowPlaysWellAgain() {
        val recovery = PlaybackRecovery(jitter = { 1.0 })
        recovery.opened(0.0)
        var now = 0.0
        fun play(seconds: Double, moving: Boolean = true) {
            val end = now + seconds
            while (now < end) {
                now += 0.5
                recovery.progress(now, if (moving) now else 1.0, (now * 1_000).toLong(), wantsToPlay = true)
            }
        }
        play(1.0)
        assertEquals(false, recovery.playedWell, "not at its first picture")
        play(59.0)
        assertEquals(false, recovery.playedWell)
        play(1.0)
        assertEquals(true, recovery.playedWell)
        // Opened again: it has to play well again.
        recovery.opened(now, now)
        assertEquals(false, recovery.playedWell)

        // A source that failed, then played well again: asked about in its own place again.
        val playing = SourceCandidate("a", "Full HD", quality = 3)
        val candidates = listOf(SourceCandidate("b", "Full HD", quality = 3), SourceCandidate("c", "HD", quality = 2))
        val memory = SourceMemory()
        memory.failed("b", 1_000.0)
        assertEquals(listOf("c", "b"), PlaybackAlternates.of(playing, candidates, memory.failing(1_010.0)).map { it.id })
        assertTrue(memory.recovered("b"))
        assertEquals(listOf("b", "c"), PlaybackAlternates.of(playing, candidates, memory.failing(1_020.0)).map { it.id })
    }
}
