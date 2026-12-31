package com.markedoe.ondo.core.playback

import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/** What went wrong with the stream of a film or an episode, as [PlaybackRecovery] tells the causes apart. */
enum class RecoveryFault {
    /** 404 or 410: the provider no longer has the file. */
    HTTP_GONE,

    /** Another 4xx (401, 403…): a refusal, often the account's connection not freed yet. */
    HTTP_REFUSED,

    /** 429 or 503: the provider asks to wait ([PlaybackRecovery.error]'s `retryAfter`). */
    HTTP_BUSY,

    /** Another 5xx. */
    HTTP_SERVER,

    /** No answer in time. */
    TIMEOUT,

    /** The connection failed or was cut. */
    CONNECTION,

    /** A decoder failed while playing. */
    DECODER,

    /** The file is not one the player reads. */
    FORMAT,

    /** The stream ended far from its end: the server closed the connection. */
    ENDED_EARLY,

    /** Meant to play, the picture has not moved for too long ([PlaybackRecovery.progress]). */
    STALLED,

    /** Opened, nothing played in time ([PlaybackRecovery.progress]). */
    NOT_STARTED,

    /** Enough of the film is loaded and the player does not play it, without an error (Android's `StuckPlayer`). */
    STUCK,

    OTHER,
    ;

    /** Counts against the source itself, whatever the network does: a reason to offer another one at once. */
    val blamesSource: Boolean get() = this == HTTP_GONE || this == HTTP_REFUSED || this == HTTP_SERVER || this == FORMAT
}

/** What the player does next ([PlaybackRecovery]); [after] seconds from now, try [attempt] of [of]. */
data class RecoveryAction(
    val kind: Kind,
    val after: Double = 0.0,
    val attempt: Int = 0,
    val of: Int = 0,
    val fault: RecoveryFault? = null,
) {
    enum class Kind {
        NONE,

        /** The same player prepares again where it was (a decoder that fell over on a broken frame, a stuck player). */
        REPREPARE,

        /** The connection closed, then the same address opened again where the film was. */
        RECONNECT,

        /** A new player, then the same address where the film was. */
        REBUILD,

        /** No network: nothing is tried, and no try is spent, until it is back ([PlaybackRecovery.network]). */
        WAIT_FOR_NETWORK,

        /**
         * The source is too slow ([PlaybackRecovery.asksSlow]): it plays on, and the viewer is asked, about another
         * source or, when there is none to offer, whether to keep trying or to open it again.
         */
        ASK,

        /** Every try failed: the error shows, with Try Again and the other sources. */
        GIVE_UP,

        /** The real end of the film. */
        FINISHED,
    }

    val retries: Boolean get() = kind == Kind.REPREPARE || kind == Kind.RECONNECT || kind == Kind.REBUILD

    companion object {
        val NONE = RecoveryAction(Kind.NONE)
    }
}

/**
 * What the player does when a film or an episode stops: the decisions only, with no player in them, so that Android
 * and Apple decide alike (the same class as Apple's `PlaybackRecovery`, IPTVCore; both replay
 * `fixtures/playback-recovery/ladder.json`). The app tells it what happens ([opened], [progress], [error], [ended],
 * [network]) with its own clock in seconds, and does the one thing it answers. docs/PLAYBACK-RECOVERY.md.
 *
 * - **Watchdogs** ([progress], twice a second): nothing played [Rules.startBound] after an opening; or, meant to play,
 *   the picture has not moved for [Rules.stallBound], or for [Rules.quietStallBound] with no byte received either; or
 *   it stood still [Rules.starvedBound] of the last [Rules.starvedWindow] in short stops (a source that drips).
 * - **Ladder**: the same address again after a backoff ([Rules.baseDelay] doubled each time, at most
 *   [Rules.maxDelay], times a jitter), [Rules.reconnects] times; then a new player once; then the error. A decoder
 *   error prepares again at once, then rebuilds the player. A refusal waits longer, twice at most; a 404 or an unknown
 *   format gives up at once; "busy" waits what the provider says.
 * - **Network**: with no network nothing is tried and no try is spent; when it is back the ladder goes on, and an
 *   error already shown is tried again once.
 * - **Limits**: the tries are forgotten after [Rules.freshAfter] of good playback; never more than
 *   [Rules.maxActions] actions in [Rules.actionWindow]. [Rules.troubleFaults] faults in [Rules.troubleWindow] let the
 *   app ask the viewer about another source, good minutes between them or not.
 * - **Another source** is never chosen here: [offersAlternate] only says when the app may ask the viewer.
 */
class PlaybackRecovery(
    private val rules: Rules = Rules(),
    /** A factor around 1 for each wait, so that many players do not come back to a provider at the same instant. */
    private val jitter: () -> Double = { 0.8 + Random.nextDouble() * 0.4 },
) {
    data class Rules(
        val startBound: Double = 25.0,
        /** Resuming far into a file takes longer (an index at the end of the file). */
        val resumeStartBound: Double = 30.0,
        val stallBound: Double = 30.0,
        val quietStallBound: Double = 12.0,
        /**
         * Started, the picture stood still this long in all within the last [starvedWindow], in stops each shorter than
         * [stallBound]: the data comes too slowly, the film plays a moment, then waits again.
         */
        val starvedBound: Double = 40.0,
        val starvedWindow: Double = 90.0,
        /** On a source known to be slow, a stop this long is said ([waitsOnSlowSource]). */
        val slowNotice: Double = 2.0,
        val reconnects: Int = 3,
        val baseDelay: Double = 1.0,
        val maxDelay: Double = 30.0,
        val refusedDelay: Double = 3.0,
        val refusedTries: Int = 2,
        val formatTries: Int = 2,
        val maxRetryAfter: Double = 120.0,
        val freshAfter: Double = 60.0,
        val maxActions: Int = 12,
        val actionWindow: Double = 300.0,
        /** This many faults within [troubleWindow], whatever played between them: the viewer may be asked. */
        val troubleFaults: Int = 3,
        val troubleWindow: Double = 600.0,
        /** An end this far from the duration, or further, is not the end: seconds, and a share of the duration. */
        val earlyEndSeconds: Double = 30.0,
        val earlyEndShare: Double = 0.02,
        /** How far before the last place that played the stream opens again. */
        val resumeBack: Double = 2.0,
    )

    enum class Phase { PLAYING, RECOVERING, WAITING_FOR_NETWORK, GAVE_UP, FINISHED }

    var phase = Phase.PLAYING
        private set

    /** The tries in a row, since the last [Rules.freshAfter] of good playback. */
    var attempts = 0
        private set

    /** There is evidence against the source: the app may ask the viewer whether to switch to another one. */
    var offersAlternate = false
        private set

    /**
     * Since the last opening the source played [Rules.freshAfter] in a row, the moment the tries are forgotten: it plays
     * well again, and the app forgets it failed lately (`SourceMemory.recovered`). Not at the first picture: a source
     * that stutters and comes back for a moment stays a source that failed.
     */
    var playedWell = false
        private set

    /** The fault the error on screen is about ([Phase.GAVE_UP]). */
    var gaveUpFor: RecoveryFault? = null
        private set

    /** The steps made for a stuck player since the last [Rules.freshAfter] of good playback. */
    private var unstuck = 0

    private var networkUp = true
    private val actionTimes = ArrayDeque<Double>()
    private var openedAt = 0.0
    private var resuming = false
    private var started = false
    private var lastPosition: Double? = null
    private var lastMovedAt = 0.0
    private var lastBytes = -1L
    private var lastBytesAt = 0.0
    private var goodSince: Double? = null
    private var played: Double? = null
    private var sampledAt: Double? = null

    /** The stops of the picture since the opening, within [Rules.starvedWindow]: when, how long, and their sum. */
    private val stopTimes = ArrayDeque<Double>()
    private val stopLengths = ArrayDeque<Double>()
    private var stopped = 0.0

    /** When the faults of this playback came, within [Rules.troubleWindow]: not forgotten by a good minute. */
    private val faultTimes = ArrayDeque<Double>()

    /**
     * The drips of this source ([Rules.starvedBound]): the first one reconnects, the next one asks the viewer, then the
     * source plays on as it is, until [restart] or a seek outside what the player holds.
     */
    private var drips = 0

    /** The viewer answered Keep trying about this source: however slow, it is left alone, even once it plays well again. */
    private var kept = false

    /** The picture stood still for [Rules.slowNotice] at the last sample, meant to play. */
    private var waiting = false

    /** The source is too slow and the viewer has not answered yet: they are to be asked. */
    val asksSlow: Boolean get() = drips >= DRIPS_ASKED && !kept

    /**
     * The picture has waited [Rules.slowNotice], on a source known to be slow: the app says so, whatever was answered,
     * never a bare spinner for longer.
     */
    val waitsOnSlowSource: Boolean get() = drips >= DRIPS_ASKED && waiting && phase == Phase.PLAYING

    /** The wait for the network ran out ([goOnWithoutNetwork]): tries are spent until the network is said back. */
    private var withoutNetwork = false

    /** The tries of the ladder for a fault that reconnects: the reconnections, then the new player. */
    val ladderLength: Int get() = rules.reconnects + 1

    /** Where the stream opens again, in seconds: a little before the last place that played; never before the start. */
    val resumePosition: Double get() = max(0.0, (played ?: 0.0) - rules.resumeBack)

    /** The stream was opened (the first time, or again) at [position]: its watchdogs start from now. */
    fun opened(now: Double, position: Double = 0.0) {
        if (phase == Phase.FINISHED) return
        phase = Phase.PLAYING
        openedAt = now
        resuming = position > 0
        started = false
        lastPosition = null
        lastMovedAt = now
        lastBytes = -1
        lastBytesAt = now
        goodSince = null
        playedWell = false
        if (played == null && position > 0) played = position + rules.resumeBack
        sampledAt = null
        waiting = false
        clearStops()
    }

    /**
     * The viewer moved in the film: the wait that follows is not a stall, and the film resumes from there. Outside what
     * the player holds ([withinBuffer] false) the source is watched for drips again.
     */
    fun seeked(now: Double, position: Double, withinBuffer: Boolean = false) {
        if (!withinBuffer) forgetDrips()
        waiting = false
        lastPosition = null
        lastMovedAt = now
        lastBytesAt = now
        if (!started) openedAt = now
        goodSince = null
        played = position + rules.resumeBack
        clearStops()
    }

    /**
     * Twice a second: where the picture is ([position], seconds), the bytes received so far, and whether the film is
     * meant to play ([wantsToPlay]: not paused by the viewer or the system).
     */
    fun progress(now: Double, position: Double, receivedBytes: Long, wantsToPlay: Boolean): RecoveryAction {
        if (phase != Phase.PLAYING) return RecoveryAction.NONE
        val gap = sampledAt?.let { now - it } ?: 0.0
        sampledAt = now
        if (!wantsToPlay) {
            // Paused: no watchdog runs, and the pause is not good playback.
            waiting = false
            lastMovedAt = now
            lastBytesAt = now
            if (!started) openedAt = now
            lastPosition = position
            goodSince = null
            return RecoveryAction.NONE
        }
        if (receivedBytes != lastBytes) {
            lastBytes = receivedBytes
            lastBytesAt = now
        }
        val previous = lastPosition
        lastPosition = position
        if (previous != null && position > previous + MOVED) {
            started = true
            waiting = false
            lastMovedAt = now
            played = position
            val since = goodSince ?: now.also { goodSince = it }
            if (now - since >= rules.freshAfter) {
                playedWell = true
                // Watched for drips again, unless the viewer chose to keep the source as it is.
                if (!kept) drips = 0
                // The question goes too: the next fault asks again when it is one too many within [Rules.troubleWindow].
                attempts = 0
                unstuck = 0
                offersAlternate = false
            }
            return RecoveryAction.NONE
        }
        if (previous == null) return RecoveryAction.NONE
        // A short stop is an ordinary wait: a slow source is named only once it lasts.
        waiting = now - lastMovedAt >= rules.slowNotice
        goodSince = null
        if (!started) {
            val bound = if (resuming) rules.resumeStartBound else rules.startBound
            return if (now - openedAt >= bound) fault(now, RecoveryFault.NOT_STARTED, null) else RecoveryAction.NONE
        }
        val still = now - lastMovedAt
        val quiet = now - lastBytesAt
        if (still >= rules.stallBound || (still >= rules.quietStallBound && quiet >= rules.quietStallBound)) {
            return fault(now, RecoveryFault.STALLED, null)
        }
        // Short stops that add up: each one is forgiven by the bounds above, not all of them.
        if (drips < DRIPS_ASKED && stoppedFor(now, gap) >= rules.starvedBound - EPSILON) return dripped(now)
        return RecoveryAction.NONE
    }

    /** The player reported an error; [retryAfter]: the seconds a "busy" answer asks to wait, when it says. */
    fun error(now: Double, fault: RecoveryFault, retryAfter: Double? = null): RecoveryAction {
        if (phase != Phase.PLAYING) return RecoveryAction.NONE
        return fault(now, fault, retryAfter)
    }

    /**
     * The player reached the end at [position] of a stream [duration] long (null when unknown): far from the end, the
     * server closed the connection and it is a fault; else the film is over. A stream of unknown length ends when it ends.
     */
    fun ended(now: Double, position: Double, duration: Double?): RecoveryAction {
        if (phase != Phase.PLAYING) return RecoveryAction.NONE
        if (duration != null && duration > 0) {
            val margin = max(rules.earlyEndSeconds, duration * rules.earlyEndShare)
            if (position < duration - margin) {
                if (position > (played ?: 0.0)) played = position
                return fault(now, RecoveryFault.ENDED_EARLY, null)
            }
        }
        phase = Phase.FINISHED
        return RecoveryAction(RecoveryAction.Kind.FINISHED)
    }

    /** The device's network came or went. Back, what waited for it goes on, and an error on screen is tried again once. */
    fun network(now: Double, available: Boolean): RecoveryAction {
        if (available == networkUp) return RecoveryAction.NONE
        networkUp = available
        if (!available) return RecoveryAction.NONE
        withoutNetwork = false
        return when (phase) {
            Phase.WAITING_FOR_NETWORK -> {
                phase = Phase.RECOVERING
                RecoveryAction(RecoveryAction.Kind.RECONNECT, 0.0, max(1, attempts), ladderLength)
            }
            Phase.GAVE_UP -> {
                // A file that is gone, or one the player cannot read, is no better with the network back.
                if (gaveUpFor == RecoveryFault.HTTP_GONE || gaveUpFor == RecoveryFault.FORMAT) return RecoveryAction.NONE
                if (recentActions(now) >= rules.maxActions) return RecoveryAction.NONE
                attempts = 1
                gaveUpFor = null
                phase = Phase.RECOVERING
                actionTimes.addLast(now)
                RecoveryAction(RecoveryAction.Kind.RECONNECT, 0.0, 1, ladderLength)
            }
            else -> RecoveryAction.NONE
        }
    }

    /**
     * The wait for the network ran out while the device may have one after all (a callback missed): the ladder goes on,
     * its tries spent, to the question and the error. The network is still said down, so that when it is said back
     * the error on screen is tried again once ([network]).
     */
    fun goOnWithoutNetwork(now: Double): RecoveryAction {
        if (phase != Phase.WAITING_FOR_NETWORK) return RecoveryAction.NONE
        withoutNetwork = true
        phase = Phase.RECOVERING
        actionTimes.addLast(now)
        return RecoveryAction(RecoveryAction.Kind.RECONNECT, 0.0, max(1, attempts), ladderLength)
    }

    /** Try Again, or another source chosen by the viewer: everything starts from nothing; [opened] follows. */
    fun restart() {
        phase = Phase.RECOVERING
        attempts = 0
        unstuck = 0
        offersAlternate = false
        gaveUpFor = null
        actionTimes.clear()
        faultTimes.clear()
        forgetDrips()
    }

    /**
     * The viewer answered Keep trying, whatever they were asked for: the source is not asked about for being slow until
     * [restart] or a seek outside the buffer.
     */
    fun keepTrying() {
        kept = true
    }

    /** The question went without an answer (nobody is there): it may come again with the next evidence, not before. */
    fun questionWithdrawn() {
        offersAlternate = false
        if (asksSlow) drips = DRIPS_ASKED - 1
        clearStops()
    }

    private fun forgetDrips() {
        drips = 0
        kept = false
    }

    /**
     * The picture stood still too long in short stops: once, the same address again; then the viewer is asked, and
     * the source plays on as it is. A drip never leads to the error: a slow source may still be watched.
     */
    private fun dripped(now: Double): RecoveryAction {
        clearStops()
        drips += 1
        if (drips == 1 && attempts < rules.reconnects && recentActions(now) < rules.maxActions) return fault(now, RecoveryFault.STALLED, null)
        drips = DRIPS_ASKED
        if (kept) return RecoveryAction.NONE
        offersAlternate = true
        return RecoveryAction(RecoveryAction.Kind.ASK, fault = RecoveryFault.STALLED)
    }

    private fun clearStops() {
        stopTimes.clear()
        stopLengths.clear()
        stopped = 0.0
    }

    /** The picture stood still for the [gap] since the last sample: the seconds it stood still in the window. */
    private fun stoppedFor(now: Double, gap: Double): Double {
        val length = min(gap, MAX_GAP)
        stopTimes.addLast(now)
        stopLengths.addLast(length)
        stopped += length
        while (stopTimes.isNotEmpty() && now - stopTimes.first() > rules.starvedWindow) {
            stopTimes.removeFirst()
            stopped -= stopLengths.removeFirst()
        }
        return stopped
    }

    private fun troubled(now: Double): Boolean {
        while (faultTimes.isNotEmpty() && now - faultTimes.first() > rules.troubleWindow) faultTimes.removeFirst()
        return faultTimes.size >= rules.troubleFaults
    }

    private fun recentActions(now: Double): Int {
        while (actionTimes.isNotEmpty() && now - actionTimes.first() > rules.actionWindow) actionTimes.removeFirst()
        return actionTimes.size
    }

    private fun backoff(n: Int): Double {
        var delay = rules.baseDelay
        repeat(max(0, n - 1)) { delay = min(rules.maxDelay, delay * 2) }
        return min(rules.maxDelay, delay) * jitter()
    }

    private fun fault(now: Double, fault: RecoveryFault, retryAfter: Double?): RecoveryAction {
        // Without a network no source is at fault and no try is spent.
        if (!networkUp && !withoutNetwork) {
            phase = Phase.WAITING_FOR_NETWORK
            return RecoveryAction(RecoveryAction.Kind.WAIT_FOR_NETWORK, fault = fault)
        }
        if (recentActions(now) >= rules.maxActions) return giveUp(fault)
        faultTimes.addLast(now)
        attempts += 1
        if (fault.blamesSource || attempts >= 2 || troubled(now)) offersAlternate = true
        val n = attempts
        val action = when (fault) {
            RecoveryFault.HTTP_GONE -> return giveUp(fault)
            // A busy provider answers a page or nothing where the film should be: opened again before it is given up.
            RecoveryFault.FORMAT ->
                if (n > rules.formatTries) return giveUp(fault)
                else RecoveryAction(RecoveryAction.Kind.RECONNECT, backoff(n), n, rules.formatTries, fault)
            RecoveryFault.HTTP_REFUSED ->
                if (n > rules.refusedTries) return giveUp(fault)
                else RecoveryAction(RecoveryAction.Kind.RECONNECT, rules.refusedDelay * n * jitter(), n, rules.refusedTries, fault)
            RecoveryFault.HTTP_BUSY ->
                if (n > ladderLength) return giveUp(fault)
                else RecoveryAction(RecoveryAction.Kind.RECONNECT, retryAfter?.coerceIn(1.0, rules.maxRetryAfter) ?: backoff(n), n, ladderLength, fault)
            RecoveryFault.DECODER -> when (n) {
                1 -> RecoveryAction(RecoveryAction.Kind.REPREPARE, 0.0, 1, 2, fault)
                2 -> RecoveryAction(RecoveryAction.Kind.REBUILD, backoff(1), 2, 2, fault)
                else -> return giveUp(fault)
            }
            // Counted apart: reconnections made before it are no reason to skip its two steps.
            RecoveryFault.STUCK -> when (++unstuck) {
                1 -> RecoveryAction(RecoveryAction.Kind.REPREPARE, 0.0, 1, 2, fault)
                2 -> RecoveryAction(RecoveryAction.Kind.REBUILD, 0.0, 2, 2, fault)
                else -> return giveUp(fault)
            }
            else -> when {
                n <= rules.reconnects -> RecoveryAction(RecoveryAction.Kind.RECONNECT, backoff(n), n, ladderLength, fault)
                n == ladderLength -> RecoveryAction(RecoveryAction.Kind.REBUILD, backoff(n), n, ladderLength, fault)
                else -> return giveUp(fault)
            }
        }
        phase = Phase.RECOVERING
        actionTimes.addLast(now)
        return action
    }

    private fun giveUp(fault: RecoveryFault): RecoveryAction {
        phase = Phase.GAVE_UP
        gaveUpFor = fault
        offersAlternate = true
        return RecoveryAction(RecoveryAction.Kind.GIVE_UP, fault = fault)
    }

    companion object {
        /** The picture moved: more than this many seconds since the last sample. */
        private const val MOVED = 0.05

        /** A sample counts for this long at most: two samples' time (the app held longer is no stall either). */
        private const val MAX_GAP = 1.0

        private const val EPSILON = 1e-9

        /** The drips after which the viewer was asked: no more are counted. */
        private const val DRIPS_ASKED = 2

        /** The fault of an HTTP status the provider answered a stream request with. */
        fun fault(httpStatus: Int): RecoveryFault = when (httpStatus) {
            404, 410 -> RecoveryFault.HTTP_GONE
            429, 503 -> RecoveryFault.HTTP_BUSY
            in 400..499 -> RecoveryFault.HTTP_REFUSED
            in 500..599 -> RecoveryFault.HTTP_SERVER
            else -> RecoveryFault.OTHER
        }

        /** A `Retry-After` header in seconds ("20"); null for a date or anything else (the backoff then applies). */
        fun retryAfter(header: String?): Double? = header?.trim()?.toLongOrNull()?.takeIf { it >= 0 }?.toDouble()
    }
}
