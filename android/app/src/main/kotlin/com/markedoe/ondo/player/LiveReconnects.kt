package com.markedoe.ondo.player

import com.markedoe.ondo.core.playback.PlaybackRecovery
import kotlin.math.min
import kotlin.random.Random

/**
 * The reconnections a live channel makes by itself (its server closed it, it failed after it played), the rule of the
 * Apple app's `LiveReconnects`: the first at once (a short drop costs the viewer nothing), then each after a wait on the
 * schedule of [PlaybackRecovery] (`baseDelay` doubled each time, at most [LONGEST_WAIT], times a jitter so that many players do
 * not come back to a provider at the same instant). The waits follow the channel's openings, a change of address included:
 * a provider that refuses a second connection is not asked faster because the channel has two addresses. At most [LIMIT]
 * in a row for an address, [TOTAL] for the channel. They are forgotten after `freshAfter` of pictures moving in a row, not
 * when the stream opens: a provider that answers a channel with a short clip, an empty body or a list that ends opens it
 * each time.
 */
class LiveReconnects(private val jitter: () -> Double = { 0.8 + Random.nextDouble() * 0.4 }) {
    private val rules = PlaybackRecovery.Rules()

    /** The reconnections made since the last good stretch of playback, or since the last change of address. */
    var count = 0
        private set

    /** The openings made since the last good stretch of playback, whatever the address: reconnections and changes. */
    var total = 0
        private set

    /** The times the address playing was closed, since it was opened from another one. */
    private var closes = 0

    /** The address playing closed often enough to leave its place to the next one. */
    val leavesAddress: Boolean get() = closes >= CLOSES

    private var movingSince: Double? = null
    private var lastMoved = 0.0

    /** Another channel, or Try Again. */
    fun reset() {
        forget()
        movingSince = null
    }

    private fun forget() {
        count = 0
        total = 0
        closes = 0
    }

    /** The server closed the address playing. */
    fun closed() {
        closes += 1
    }

    /** The pictures moved at [now] (seconds of the player's clock); true once they did for `freshAfter`: all is forgotten. */
    fun moved(now: Double): Boolean {
        var fresh = false
        val since = movingSince
        if (since != null && now - lastMoved <= GAP) {
            if (now - since >= rules.freshAfter) {
                forget()
                fresh = true
            }
        } else {
            movingSince = now
        }
        lastMoved = now
        return fresh
    }

    /** The seconds to wait before the next reconnection (0: at once), or null once they are spent. */
    fun next(): Double? {
        if (count >= LIMIT) return null
        val wait = opening() ?: return null
        count += 1
        return wait
    }

    /** The same back to the channel's first address, after its last one failed: it has its own closes. */
    fun firstAddress(): Double? = next()?.also { closes = 0 }

    /** The same before the channel's next address, which has its own reconnections and closes, within [TOTAL]. */
    fun nextAddress(): Double? = opening()?.also {
        count = 0
        closes = 0
    }

    private fun opening(): Double? {
        movingSince = null
        if (total >= TOTAL) return null
        total += 1
        if (total == 1) return 0.0
        var delay = rules.baseDelay
        repeat(total - 2) { delay = min(LONGEST_WAIT, delay * 2) }
        return delay * jitter()
    }

    companion object {
        /** Reconnections in a row without a good stretch of playback. */
        const val LIMIT = 5

        /** The same for a channel with several addresses, all of them together, the changes of address counted. */
        const val TOTAL = 10

        /** The longest wait before an opening, in seconds, before the jitter: a channel is live, the viewer waits for it. */
        const val LONGEST_WAIT = 8.0

        /** An address its server closed this many times gives way to the next one. */
        const val CLOSES = 2

        /** A pause in the pictures this long, in seconds, starts their stretch again (a stall, the app in the background). */
        const val GAP = 5.0
    }
}
