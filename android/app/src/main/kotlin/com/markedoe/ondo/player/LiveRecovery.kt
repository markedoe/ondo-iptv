package com.markedoe.ondo.player

import com.markedoe.ondo.diagnostics.DiagEvent
import com.markedoe.ondo.diagnostics.DiagnosticsSink
import com.markedoe.ondo.diagnostics.Word
import kotlin.math.min

/**
 * What the player does when a live stream stops:
 * - [ended], its server closed it: the same address again after the wait of [LiveReconnects] (none the first time). Closed
 *   [CLOSES] times, an address gives way to the channel's next one, which has its own reconnections; the last one uses
 *   them all, then the error shows;
 * - [failed], an error: the channel's next address; from the last one, a channel that played reconnects from its first
 *   address on the same waits; one that never played shows the error at once;
 * - [behindWindow], the player fell behind the stream's window: back to the live edge at once, a few times in a row
 *   ([LiveReopening]), then the next address, then the error.
 *
 * It always ends on the error: the reconnections are bounded for the channel, whatever its addresses, and forgotten only
 * after a minute of pictures in a row, for another channel or by Try Again; and once the channel stopped, [tooLong] ends
 * all of it after [STILL_MS] without a moving picture, however long each opening takes to fail.
 */
class LiveRecovery(private val reconnects: LiveReconnects = LiveReconnects()) {
    sealed interface Step {
        /** Opened again after [afterMs] (0: at once), its connection closed meanwhile. */
        data class Reconnect(val afterMs: Long) : Step
        data object BackToLiveEdge : Step
        data object NextAddress : Step
        data object Error : Step
    }

    /** Where Live diagnostics hears each decision; nothing while it is off. */
    var diagnostics: DiagnosticsSink = DiagnosticsSink.None

    private val catchingUp = LiveReopening()

    /** The channel's pictures moved since it was chosen, or since Try Again. */
    private var played = false

    /** The channel stopped and no picture moved since: how long, while meant to play. Null otherwise. */
    private var stillMs: Long? = null
    private var sampledAt: Long? = null

    /** The reconnections in a row, for the line that says them. */
    val count: Int get() = reconnects.count

    /** Another channel, or Try Again: everything starts again. */
    fun reset() {
        reconnects.reset()
        catchingUp.reset()
        played = false
        stillMs = null
    }

    /** Another address of the channel opens: its place in the window is another one. */
    fun addressChanged() = catchingUp.reset()

    /** The pictures moved at [nowMs]. */
    fun moved(nowMs: Long) {
        played = true
        stillMs = null
        reconnects.moved(nowMs / 1_000.0)
    }

    /**
     * Twice a second: true, once, when a channel that stopped has shown no moving picture for [STILL_MS]. A pause or the
     * app off the screen ([wantsToPlay] false) does not count, nor time the device slept.
     */
    fun tooLong(nowMs: Long, wantsToPlay: Boolean): Boolean {
        val still = stillMs ?: return false
        val gap = sampledAt?.let { min(nowMs - it, MAX_GAP_MS) } ?: 0
        sampledAt = nowMs
        val total = if (wantsToPlay) still + gap else still
        stillMs = total.takeIf { it < STILL_MS }
        if (total >= STILL_MS) decided("tooLong", Step.Error)
        return total >= STILL_MS
    }

    fun ended(nextAddress: Boolean): Step = decided("ended", afterEnd(nextAddress))

    fun failed(nextAddress: Boolean): Step = decided("failed", afterFailure(nextAddress))

    fun behindWindow(nowMs: Long, nextAddress: Boolean): Step = decided("behindWindow", afterFallingBehind(nowMs, nextAddress))

    private fun decided(cause: String, step: Step): Step {
        diagnostics.event(
            DiagEvent.LIVE_DECISION, "cause" to Word(cause), "step" to Word(step.javaClass.name.substringAfterLast('$')), "afterMs" to (step as? Step.Reconnect)?.afterMs,
            "count" to count, "of" to LiveReconnects.LIMIT, "played" to played,
        )
        return step
    }

    private fun afterEnd(nextAddress: Boolean): Step {
        stopped()
        if (nextAddress && reconnects.count >= CLOSES - 1) {
            reconnects.nextAddress()
            return Step.NextAddress
        }
        return reconnect() ?: otherwise(nextAddress)
    }

    private fun afterFailure(nextAddress: Boolean): Step {
        if (played) stopped()
        return when {
            nextAddress -> Step.NextAddress
            played -> reconnect() ?: Step.Error
            else -> Step.Error
        }
    }

    private fun afterFallingBehind(nowMs: Long, nextAddress: Boolean): Step {
        stopped()
        return if (catchingUp.reopens(nowMs)) Step.BackToLiveEdge else otherwise(nextAddress)
    }

    private fun stopped() {
        if (stillMs != null) return
        stillMs = 0
        sampledAt = null
    }

    private fun reconnect(): Step? = reconnects.next()?.let { Step.Reconnect((it * 1_000).toLong()) }

    private fun otherwise(nextAddress: Boolean): Step = if (nextAddress) Step.NextAddress else Step.Error

    companion object {
        /** An address its server closed this many times in a row gives way to the next one. */
        const val CLOSES = 2

        /** A channel that stopped shows the error after this long without a moving picture. */
        const val STILL_MS = 60_000L

        /** The time between two samples counts for this long at most. */
        private const val MAX_GAP_MS = 1_000L
    }
}
