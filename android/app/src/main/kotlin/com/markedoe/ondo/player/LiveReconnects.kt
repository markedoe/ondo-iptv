package com.markedoe.ondo.player

import com.markedoe.ondo.core.playback.PlaybackRecovery
import kotlin.math.min
import kotlin.random.Random

/**
 * The reconnections a live channel makes by itself (its server closed it, it failed after it played), the rule of the
 * Apple app's `LiveReconnects`: the first at once (a short drop costs the viewer nothing), then each after a longer wait
 * than the one before, on the schedule of [PlaybackRecovery] (`baseDelay` doubled each time, at most `maxDelay`, times a jitter so that many players do not come back to a provider
 * at the same instant), and at most [LIMIT] in a row for an address of the channel, [TOTAL] for all of them. They are forgotten after `freshAfter` of pictures moving in a row,
 * not when the stream opens: a provider that answers a channel with a short clip, an empty body or a list that ends
 * opens it each time.
 */
class LiveReconnects(private val jitter: () -> Double = { 0.8 + Random.nextDouble() * 0.4 }) {
    private val rules = PlaybackRecovery.Rules()

    /** The reconnections made since the last good stretch of playback. */
    var count = 0
        private set

    /** The same, whatever the address. */
    private var total = 0

    private var movingSince: Double? = null
    private var lastMoved = 0.0

    /** Another channel, or Try Again. */
    fun reset() {
        count = 0
        total = 0
        movingSince = null
    }

    /** Another address of the channel, which has its own reconnections, within [TOTAL]. */
    fun nextAddress() {
        count = 0
        movingSince = null
    }

    /** The pictures moved at [now] (seconds of the player's clock). */
    fun moved(now: Double) {
        val since = movingSince
        if (since != null && now - lastMoved <= GAP) {
            if (now - since >= rules.freshAfter) {
                count = 0
                total = 0
            }
        } else {
            movingSince = now
        }
        lastMoved = now
    }

    /** The seconds to wait before the next reconnection (0: at once), or null once they are spent. */
    fun next(): Double? {
        movingSince = null
        if (count >= LIMIT || total >= TOTAL) return null
        count += 1
        total += 1
        if (count == 1) return 0.0
        var delay = rules.baseDelay
        repeat(count - 2) { delay = min(rules.maxDelay, delay * 2) }
        return delay * jitter()
    }

    companion object {
        /** Reconnections in a row without a good stretch of playback. */
        const val LIMIT = 5

        /** The same for a channel with several addresses, all of them together. */
        const val TOTAL = 10

        /** A pause in the pictures this long, in seconds, starts their stretch again (a stall, the app in the background). */
        const val GAP = 5.0
    }
}
