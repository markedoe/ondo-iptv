package com.markedoe.ondo.player

import com.markedoe.ondo.core.playback.ReadAheadRules
import com.markedoe.ondo.core.playback.ReadAheadRules.Shortage
import com.markedoe.ondo.diagnostics.DiagEvent
import com.markedoe.ondo.diagnostics.DiagnosticsSink
import com.markedoe.ondo.diagnostics.Word

/**
 * What the reserve lived through, told as it happens: a cut the viewer did not see, and a reserve that runs out, with the
 * reason: a provider slower than the film while it answers, or one that cuts for longer than the reserve lasts.
 */
internal class ReadAheadWatch(private val diagnostics: DiagnosticsSink, private val note: (String) -> Unit) {
    private class Moment(val at: Long, val received: Long, val readingMs: Long, val connected: Boolean)

    private val moments = ArrayDeque<Moment>()
    private var hidden = 0
    private var low = false
    private var toldAt = 0L
    private var card: String? = null

    /** Twice a second; [bufferedMs] is what the player itself holds ahead of the picture. */
    fun sample(now: Long, state: ReadAhead.State, bufferedMs: Long) {
        // Another film counts from nothing.
        if (moments.isNotEmpty() && (state.receivedBytes < moments.last().received || state.hiddenCuts < hidden)) reset()
        moments += Moment(now, state.receivedBytes, state.readingMs, state.connected)
        while (now - moments.first().at > WINDOW_MS) moments.removeFirst()
        if (state.hiddenCuts > hidden) {
            hidden = state.hiddenCuts
            note("connection cut ${state.lastWaitMs} ms, not seen: ${(state.aheadMs ?: 0) / 1_000} s in reserve")
            if (diagnostics.isOn) {
                diagnostics.event(
                    DiagEvent.READ_AHEAD_CUT, "waitMs" to state.lastWaitMs, "reserveMs" to state.aheadMs, "bufferedMs" to bufferedMs,
                    "hidden" to state.hiddenCuts, "shown" to state.shownCuts, "requests" to state.requests,
                )
            }
        }
        card(state)
        shortage(now, state, bufferedMs)
    }

    /** The card in the player's own report: when it starts to be used, and why it was left. */
    private fun card(state: ReadAhead.State) {
        val seen = state.card?.run { loss?.name ?: "USED".takeIf { used } }
        if (seen == card) return
        card = seen
        when (seen) {
            null -> Unit
            "USED" -> note("memory full: the reserve goes on on the card")
            else -> note("card left ($seen): ${(state.card?.writtenBytes ?: 0) shr 20} MB written, slowest write ${state.card?.slowestWriteMs} ms")
        }
    }

    private fun shortage(now: Long, state: ReadAhead.State, bufferedMs: Long) {
        val film = state.filmBytesPerSecond ?: return
        val aheadMs = (state.aheadMs ?: return) + bufferedMs
        // A film just opened has little ahead whatever the provider does.
        if (state.complete || aheadMs > ENOUGH_MS || now - moments.first().at < WINDOW_MS / 2) {
            if (aheadMs > ENOUGH_MS) low = false
            return
        }
        if (aheadMs > LOW_MS || (low && now - toldAt < WINDOW_MS)) return
        low = true
        toldAt = now
        val first = moments.first()
        val received = state.receivedBytes - first.received
        val readingMs = state.readingMs - first.readingMs
        val why = ReadAheadRules.shortage(received, readingMs, film)
        val away = moments.count { !it.connected } * 100 / moments.size
        val rate = if (readingMs > 0) received * 8_000 / readingMs else null
        note(
            when (why) {
                Shortage.SLOW -> "the provider is slower than the film: ${kilobits(rate)} received, ${kilobits(film * 8)} needed"
                Shortage.CUTS -> "the provider's cuts outlast the reserve: no connection $away % of the last minute"
            },
        )
        if (!diagnostics.isOn) return
        diagnostics.event(
            DiagEvent.READ_AHEAD_LOW, "why" to Word(why.name), "aheadMs" to aheadMs, "receivedBps" to rate, "filmBps" to film * 8,
            "withoutConnectionPct" to away, "hidden" to state.hiddenCuts, "shown" to state.shownCuts,
        )
    }

    private fun reset() {
        moments.clear()
        hidden = 0
        low = false
        toldAt = 0
    }

    private fun kilobits(bitsPerSecond: Long?) = "${(bitsPerSecond ?: 0) / 1_000} kbit/s"

    private companion object {
        const val WINDOW_MS = 60_000L
        const val LOW_MS = 8_000L
        const val ENOUGH_MS = 20_000L
    }
}
