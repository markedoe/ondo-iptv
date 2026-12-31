package com.markedoe.ondo.player

import com.markedoe.ondo.diagnostics.DiagEvent
import com.markedoe.ondo.diagnostics.DiagnosticsSink
import com.markedoe.ondo.diagnostics.Word
import kotlin.math.min

/**
 * What the player does when a live stream stops:
 * - [ended], its server closed it: the same address again after the wait of [LiveReconnects] (none the first time). Closed
 *   twice ([LiveReconnects.CLOSES]), an address gives way to the channel's next one, which has its own reconnections; the
 *   last one uses them all, then the error shows;
 * - [failed], an error: the channel's next address; from the last one, a channel that played reconnects from its first
 *   address; one that never played shows the error at once;
 * - [behindWindow], the player fell behind the stream's window: back to the live edge at once, a few times in a row
 *   ([LiveReopening]), then the next address, then the error;
 * - [stuck], it stands still with its buffer full and says no error ([StuckPlayer]): a small seek, then a new player, once
 *   each until a minute of pictures, then the next address, then the error.
 *
 * Only the first opening after a stop is at once: each later one, a change of address included, waits longer. A channel
 * chosen that has shown nothing yet tries its addresses one after the other without a wait.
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

        /** The channel's next address after [afterMs] (0: at once), the connection closed meanwhile. */
        data class NextAddress(val afterMs: Long) : Step

        /** A small seek: the decoders and the sound start again, with what is loaded. */
        data object Nudge : Step

        /** The same address in a new player, its decoders and its audio output new too. */
        data object NewPlayer : Step
        data object Error : Step
    }

    /** Where Live diagnostics hears each decision; nothing while it is off. */
    var diagnostics: DiagnosticsSink = DiagnosticsSink.None

    private val catchingUp = LiveReopening()

    /** The channel's pictures moved since it was chosen, or since Try Again. */
    private var played = false

    /** The steps made for a stuck player since a minute of pictures. */
    private var unstuck = 0

    /** The channel stopped and no picture moved since: how long, while meant to play. Null otherwise. */
    private var stillMs: Long? = null
    private var sampledAt: Long? = null

    /** The channel has several addresses: what is said counts them together. */
    private var several = false

    /** The openings in a row, and how many there can be, for the line that says them. */
    val count: Int get() = if (several) reconnects.total else reconnects.count
    val of: Int get() = if (several) LiveReconnects.TOTAL else LiveReconnects.LIMIT

    /** Another channel, or Try Again: everything starts again. */
    fun reset() {
        reconnects.reset()
        catchingUp.reset()
        played = false
        unstuck = 0
        several = false
        stillMs = null
    }

    /** Another address of the channel opens: its place in the window is another one. */
    fun addressChanged() = catchingUp.reset()

    /** The pictures moved at [nowMs]. */
    fun moved(nowMs: Long) {
        played = true
        stillMs = null
        if (reconnects.moved(nowMs / 1_000.0)) unstuck = 0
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

    /** The player stands still with its buffer full; [seekable]: it can seek in the stream. */
    fun stuck(nextAddress: Boolean, seekable: Boolean): Step = decided("stuck", afterStanding(nextAddress, seekable))

    private fun decided(cause: String, step: Step): Step {
        val afterMs = when (step) {
            is Step.Reconnect -> step.afterMs
            is Step.NextAddress -> step.afterMs
            else -> null
        }
        diagnostics.event(
            DiagEvent.LIVE_DECISION, "cause" to Word(cause), "step" to Word(step.javaClass.name.substringAfterLast('$')), "afterMs" to afterMs,
            "count" to count, "of" to of, "played" to played,
        )
        return step
    }

    private fun afterEnd(nextAddress: Boolean): Step {
        stopped(nextAddress)
        reconnects.closed()
        if (nextAddress && reconnects.leavesAddress) return changeAddress()
        return reconnects.next()?.let { Step.Reconnect(millis(it)) } ?: otherwise(nextAddress)
    }

    private fun afterFailure(nextAddress: Boolean): Step {
        // The channel was just chosen: its addresses are tried one after the other, at once.
        if (!played && reconnects.total == 0) return if (nextAddress) Step.NextAddress(0) else Step.Error
        if (played) stopped(nextAddress)
        return when {
            nextAddress -> changeAddress()
            played -> reconnects.firstAddress()?.let { Step.Reconnect(millis(it)) } ?: Step.Error
            else -> Step.Error
        }
    }

    private fun afterFallingBehind(nowMs: Long, nextAddress: Boolean): Step {
        stopped(nextAddress)
        return if (catchingUp.reopens(nowMs)) Step.BackToLiveEdge else otherwise(nextAddress)
    }

    private fun afterStanding(nextAddress: Boolean, seekable: Boolean): Step {
        stopped(nextAddress)
        unstuck = if (unstuck == 0 && !seekable) 2 else unstuck + 1
        return when (unstuck) {
            1 -> Step.Nudge
            2 -> Step.NewPlayer
            else -> otherwise(nextAddress)
        }
    }

    private fun stopped(nextAddress: Boolean) {
        if (nextAddress) several = true
        if (stillMs != null) return
        stillMs = 0
        sampledAt = null
    }

    private fun changeAddress(): Step = reconnects.nextAddress()?.let { Step.NextAddress(millis(it)) } ?: Step.Error

    private fun otherwise(nextAddress: Boolean): Step = if (nextAddress) changeAddress() else Step.Error

    private fun millis(seconds: Double): Long = (seconds * 1_000).toLong()

    companion object {
        /** A channel that stopped shows the error after this long without a moving picture. */
        const val STILL_MS = 60_000L

        /** The time between two samples counts for this long at most. */
        private const val MAX_GAP_MS = 1_000L
    }
}
