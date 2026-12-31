package com.markedoe.ondo.player

/**
 * What the player does when a live stream stops:
 * - [ended], its server closed it: the same address again after the wait of [LiveReconnects], then the channel's next
 *   address, then the error;
 * - [failed], an error: the channel's next address; from the last one, a channel that played reconnects from its first
 *   address on the same waits and the same count; one that never played shows the error at once;
 * - [behindWindow], the player fell behind the stream's window: back to the live edge at once, a few times in a row
 *   ([LiveReopening]), then the next address, then the error.
 *
 * The reconnections are counted for the channel, not for each address: only a minute of pictures in a row, another
 * channel or Try Again forgets them, so a channel that keeps stopping always ends on the error.
 */
class LiveRecovery(private val reconnects: LiveReconnects = LiveReconnects()) {
    sealed interface Step {
        /** Opened again after [afterMs], its connection closed meanwhile. */
        data class Reconnect(val afterMs: Long) : Step
        data object BackToLiveEdge : Step
        data object NextAddress : Step
        data object Error : Step
    }

    private val catchingUp = LiveReopening()

    /** The channel's pictures moved since it was chosen, or since Try Again. */
    private var played = false

    /** The reconnections in a row, for the line that says them. */
    val count: Int get() = reconnects.count

    /** Another channel, or Try Again: everything starts again. */
    fun reset() {
        reconnects.reset()
        catchingUp.reset()
        played = false
    }

    /** Another address of the channel: its place in the window is another one, the reconnections stay counted. */
    fun addressChanged() = catchingUp.reset()

    /** The pictures moved at [nowMs]. */
    fun moved(nowMs: Long) {
        played = true
        reconnects.moved(nowMs / 1_000.0)
    }

    fun ended(nextAddress: Boolean): Step = reconnect() ?: otherwise(nextAddress)

    fun failed(nextAddress: Boolean): Step = when {
        nextAddress -> Step.NextAddress
        played -> reconnect() ?: Step.Error
        else -> Step.Error
    }

    fun behindWindow(nowMs: Long, nextAddress: Boolean): Step =
        if (catchingUp.reopens(nowMs)) Step.BackToLiveEdge else otherwise(nextAddress)

    private fun reconnect(): Step? = reconnects.next()?.let { Step.Reconnect((it * 1_000).toLong()) }

    private fun otherwise(nextAddress: Boolean): Step = if (nextAddress) Step.NextAddress else Step.Error
}
