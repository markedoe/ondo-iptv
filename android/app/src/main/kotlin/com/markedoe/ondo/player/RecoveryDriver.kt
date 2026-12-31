package com.markedoe.ondo.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.markedoe.ondo.core.playback.PlaybackRecovery
import com.markedoe.ondo.core.playback.RecoveryAction
import com.markedoe.ondo.core.playback.RecoveryFault
import com.markedoe.ondo.diagnostics.DiagEvent
import com.markedoe.ondo.diagnostics.DiagnosticsSink
import kotlin.math.ceil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What the small line at the top of the player says while a film or an episode is being recovered. */
sealed interface RecoveryNotice {
    data class Reconnecting(val attempt: Int, val of: Int) : RecoveryNotice

    data object WaitingForNetwork : RecoveryNotice

    /** The provider asked to wait: [seconds] are left. */
    data class Busy(val seconds: Int) : RecoveryNotice

    /** The picture waits on a source known to be slow: nothing is being done, the data comes when it comes. */
    data object SlowSource : RecoveryNotice

    /** The stream brings no sound the player can use here: the picture goes on without it. */
    data object WithoutSound : RecoveryNotice
}

/**
 * Runs [PlaybackRecovery]'s decisions on the player of a film or an episode (docs/PLAYBACK-RECOVERY.md): the player
 * tells it what happens, it closes the connection first, waits, then opens the same address again where the film was.
 * Never two connections: [Host.close] always comes before [Host.open], with at least [GAP_MS] between them for the
 * provider to see the first one closed. It never changes the source: [Host.sourceSuspect] only says when the viewer may
 * be asked. Main thread.
 */
class RecoveryDriver(
    private val scope: CoroutineScope,
    /** Milliseconds that never go back (the time since the device started). */
    private val clock: () -> Long,
    private val host: Host,
    private val recovery: PlaybackRecovery = PlaybackRecovery(),
    /** Live diagnostics (docs/DIAGNOSTICS.md): each decision told, read-only; nothing while it is off. */
    private val diagnostics: DiagnosticsSink = DiagnosticsSink.None,
) {
    interface Host {
        /** The stream's connection is closed (the player stops loading); where the film is stays. */
        fun close()

        /** The address playing opens at [positionMs], on the same player; an error on screen goes. */
        fun open(positionMs: Long)

        /** The same player prepares again where it is. */
        fun prepareAgain()

        /** Before the [rebuild] of a stuck player: the source is not at fault. */
        fun closePlayer() = close()

        /** The same player, stuck without an error, starts its decoders again: a small seek in what it holds. */
        fun nudge() = prepareAgain()

        /** A new player, which opens the address playing at [positionMs]. */
        fun rebuild(positionMs: Long)

        /** The real end of the film or the episode. */
        fun finished()

        /** Every try failed: the error shows. */
        fun gaveUp(fault: RecoveryFault)

        /** There is evidence against the source: the viewer may be asked about another one. */
        fun sourceSuspect()

        /** What the question was about is over (the source plays well again): one still on screen closes. */
        fun questionExpired() = Unit

        /** The device has a network that reaches the internet (validated), whatever the network callbacks said. */
        fun hasNetwork(): Boolean = false

        /**
         * The source played well again ([PlaybackRecovery.playedWell]: a minute in a row since it was opened, not its
         * first picture): no longer one that failed lately. Once per opening.
         */
        fun playedWell()

        /** The device has no network at all now, whatever the network callbacks said. */
        fun isOffline(): Boolean = false

        /** The source failed every try, the network not being the cause: it is asked about last for a while. */
        fun sourceFailed() = Unit

        /** A line for the problem report. */
        fun note(text: String)
    }

    /** What the line at the top says; null while the film plays. */
    var notice by mutableStateOf<RecoveryNotice?>(null)
        private set

    private var job: Job? = null
    private var suspected = false

    /** The opening a wait leads to, until it is done: what [resume] does when the wait was cut by [suspend]. */
    private var pendingOpen: (() -> Unit)? = null

    /** The app is not on screen ([suspend]): nothing is opened, and the network is only listened to. */
    private var suspended = false

    /** What the network last said while [suspended]. */
    private var heardNetwork: Boolean? = null

    /** The network was said lost, and not back since. */
    private var networkLost = false

    /** Where the picture was at the first sample after an opening: the line goes once it moved on from there. */
    private var firstSampleMs: Long? = null

    /** When the last sample came, in seconds. */
    private var sampledAt: Double? = null

    private fun now(): Double = clock() / 1_000.0

    /** Where the film opens again: the last place that played, whatever the player says after a stop. */
    val resumeMs: Long get() = (recovery.resumePosition * 1_000).toLong()

    /** The film plays, or tries to by itself: where it is, is the player's to say. */
    val isPlaying: Boolean get() = recovery.phase == PlaybackRecovery.Phase.PLAYING

    /** The source is too slow and the viewer has not answered: asked even when there is no other source to offer. */
    val asksSlow: Boolean get() = recovery.asksSlow

    /**
     * There is still evidence against the source, and it is still being tried: what a question is about. Checked again
     * once the other sources were looked up, which takes a while (the source may play well again by then, the sleep timer
     * may have fired).
     */
    val inQuestion: Boolean get() = recovery.offersAlternate && !gaveUp

    /** The viewer answered Keep trying. */
    fun keepTrying() = recovery.keepTrying()

    /** The question left the screen without an answer: it may come again. */
    fun questionWithdrawn() {
        recovery.questionWithdrawn()
        suspected = false
    }

    val gaveUp: Boolean get() = recovery.phase == PlaybackRecovery.Phase.GAVE_UP

    /** The address was opened at [positionMs] by the app itself (the title starts, a subtitle was loaded). */
    fun opened(positionMs: Long) {
        firstSampleMs = null
        recovery.opened(now(), positionMs / 1_000.0)
    }

    /** The viewer moved to [positionMs]; [withinBuffer]: into what the player already holds. */
    fun seeked(positionMs: Long, withinBuffer: Boolean = false) {
        firstSampleMs = null
        recovery.seeked(now(), positionMs / 1_000.0, withinBuffer)
    }

    /** Twice a second. */
    fun sample(positionMs: Long, receivedBytes: Long, wantsToPlay: Boolean) {
        if (suspended) return
        val now = now()
        // The device slept, or the app was held, between two samples: that time is no stall.
        val held = sampledAt?.let { now - it > HELD_SECONDS } ?: false
        sampledAt = now
        val wasWell = recovery.playedWell
        val watched = recovery.progress(now, positionMs / 1_000.0, receivedBytes, wantsToPlay && !held)
        // The watchdog fired: a stall seen by the samples, not an error of the player.
        if (watched.kind != RecoveryAction.Kind.NONE && diagnostics.isOn) {
            diagnostics.event(DiagEvent.WATCHDOG, "action" to watched.kind, "fault" to watched.fault, "positionMs" to positionMs, "receivedBytes" to receivedBytes)
        }
        perform(watched)
        if (!wasWell && recovery.playedWell) {
            host.note("recovery: played well again")
            host.playedWell()
        }
        // The picture moves again: nothing more to say.
        val first = firstSampleMs
        if (!isPlaying || !wantsToPlay) {
            firstSampleMs = null
        } else if (first == null) {
            firstSampleMs = positionMs
        } else if (notice != null && notice != RecoveryNotice.SlowSource && positionMs > first + MOVING_MS) {
            notice = null
        }
        // Never a bare spinner on a source known to be slow, whatever was answered.
        if (recovery.waitsOnSlowSource) {
            if (notice == null) notice = RecoveryNotice.SlowSource
        } else if (notice == RecoveryNotice.SlowSource) {
            notice = null
        }
        if (!recovery.offersAlternate && suspected) {
            suspected = false
            host.questionExpired()
        }
    }

    fun error(fault: RecoveryFault, retryAfter: Double? = null) {
        host.note("recovery: $fault")
        if (diagnostics.isOn) diagnostics.event(DiagEvent.RECOVERY_ERROR, "fault" to fault, "retryAfterS" to retryAfter, "phase" to recovery.phase)
        perform(recovery.error(now(), fault, retryAfter))
    }

    /** The player reached the end at [positionMs] of [durationMs] (null when unknown). */
    fun ended(positionMs: Long, durationMs: Long?) = perform(recovery.ended(now(), positionMs / 1_000.0, durationMs?.let { it / 1_000.0 }))

    fun network(available: Boolean) {
        if (suspended) {
            heardNetwork = available
            return
        }
        networkLost = !available
        val action = recovery.network(now(), available)
        if (action.retries) host.note("recovery: the network is back")
        perform(action)
    }

    /**
     * Try Again, or a source the viewer chose: the connection closes, then the address playing (the host's) opens at
     * [positionMs], with the tries starting from nothing.
     */
    fun reopen(positionMs: Long) {
        job?.cancel()
        recovery.restart()
        suspected = false
        notice = null
        host.close()
        after(GAP_MS) {
            host.open(positionMs)
            opened(positionMs)
        }
    }

    /** Another title, or the player closes: nothing more is tried. */
    fun cancel() {
        job?.cancel()
        job = null
        pendingOpen = null
        notice = null
    }

    /**
     * The app left the screen: no wait goes on behind it and nothing is opened (a connection, and the refreshes held
     * for it, with nobody watching). What the network says is kept for [resume].
     */
    fun suspend() {
        if (suspended) return
        suspended = true
        job?.cancel()
        job = null
    }

    /** The app is back: the network as it is now, then the opening that was waiting, after the usual gap. */
    fun resume() {
        if (!suspended) return
        suspended = false
        // The time away is no stall.
        sampledAt = null
        heardNetwork?.let(::network)
        heardNetwork = null
        val waiting = pendingOpen
        if (job == null && waiting != null && recovery.phase == PlaybackRecovery.Phase.RECOVERING) after(GAP_MS, waiting)
        if (job == null && recovery.phase == PlaybackRecovery.Phase.WAITING_FOR_NETWORK) waitForNetwork()
    }

    /**
     * Waiting for the network is bounded: after [NETWORK_CHECK_MS] the film goes on if the device has a validated
     * network (a callback missed or out of order), and after [NETWORK_CEILING_MS] whatever it has, so that the ladder
     * reaches the question or the error instead of waiting for good.
     */
    private fun waitForNetwork() {
        if (suspended) return
        job = scope.launch {
            delay(NETWORK_CHECK_MS)
            if (!host.hasNetwork()) delay(NETWORK_CEILING_MS - NETWORK_CHECK_MS)
            job = null
            host.note("recovery: waited for the network long enough, going on")
            perform(recovery.goOnWithoutNetwork(now()))
        }
    }

    /** [open] once [waiting] is over; kept for [resume] when the app is not on screen. */
    private fun after(waiting: suspend () -> Unit, open: () -> Unit) {
        job?.cancel()
        job = null
        pendingOpen = open
        if (suspended) return
        job = scope.launch {
            waiting()
            pendingOpen = null
            open()
        }
    }

    private fun after(waitMs: Long, open: () -> Unit) = after({ delay(waitMs) }, open)

    private fun perform(action: RecoveryAction) {
        if (action.kind != RecoveryAction.Kind.NONE && diagnostics.isOn) {
            diagnostics.event(
                DiagEvent.RECOVERY_DECISION, "action" to action.kind, "fault" to action.fault, "attempt" to action.attempt, "of" to action.of,
                "afterS" to action.after, "phase" to recovery.phase, "resumeMs" to resumeMs,
            )
        }
        when (action.kind) {
            RecoveryAction.Kind.NONE -> Unit
            RecoveryAction.Kind.ASK -> {
                host.note("recovery: slow source, asking")
                // Asked now, even if an earlier fault already put the source in question.
                suspected = false
            }
            RecoveryAction.Kind.FINISHED -> host.finished()
            RecoveryAction.Kind.GIVE_UP -> {
                job?.cancel()
                job = null
                pendingOpen = null
                notice = null
                // Nothing stays open behind the error: the provider counts that connection too.
                host.close()
                host.note("recovery: gave up (${action.fault})")
                // Without a network nothing is held against the source.
                val offline = host.isOffline() || (networkLost && !host.hasNetwork())
                if (!offline) host.sourceFailed()
                host.gaveUp(action.fault ?: RecoveryFault.OTHER)
            }
            RecoveryAction.Kind.WAIT_FOR_NETWORK -> {
                job?.cancel()
                job = null
                pendingOpen = null
                host.close()
                host.note("recovery: no network, waiting")
                notice = RecoveryNotice.WaitingForNetwork
                waitForNetwork()
            }
            RecoveryAction.Kind.REPREPARE, RecoveryAction.Kind.RECONNECT, RecoveryAction.Kind.REBUILD -> retry(action)
        }
        if (recovery.offersAlternate && !suspected) {
            suspected = true
            host.sourceSuspect()
        }
    }

    private fun retry(action: RecoveryAction) {
        val position = resumeMs
        val again = action.kind == RecoveryAction.Kind.REPREPARE
        // The old connection closes before anything is opened again.
        when {
            action.kind == RecoveryAction.Kind.REBUILD && action.fault == RecoveryFault.STUCK -> host.closePlayer()
            !again -> host.close()
        }
        val waitMs = if (again) 0L else maxOf(GAP_MS, (action.after * 1_000).toLong())
        host.note("recovery: ${action.kind} ${action.attempt}/${action.of} in ${waitMs / 1_000.0} s at ${position / 1_000} s")
        if (diagnostics.isOn) diagnostics.event(DiagEvent.RECOVERY_RETRY, "action" to action.kind, "attempt" to action.attempt, "of" to action.of, "delayMs" to waitMs, "positionMs" to position)
        notice = RecoveryNotice.Reconnecting(action.attempt, action.of)
        val waiting: suspend () -> Unit = {
            if (action.fault == RecoveryFault.HTTP_BUSY && waitMs >= BUSY_SHOWN_MS) {
                var left = ceil(waitMs / 1_000.0).toInt()
                val spare = waitMs - (left - 1) * 1_000L
                notice = RecoveryNotice.Busy(left)
                delay(spare)
                while (--left > 0) {
                    notice = RecoveryNotice.Busy(left)
                    delay(1_000)
                }
            } else {
                delay(waitMs)
            }
            notice = RecoveryNotice.Reconnecting(action.attempt, action.of)
        }
        after(waiting) {
            if (diagnostics.isOn) diagnostics.event(DiagEvent.RECOVERY_STEP, "action" to action.kind, "attempt" to action.attempt, "positionMs" to position)
            when (action.kind) {
                RecoveryAction.Kind.REPREPARE -> if (action.fault == RecoveryFault.STUCK) host.nudge() else host.prepareAgain()
                RecoveryAction.Kind.REBUILD -> host.rebuild(position)
                else -> host.open(position)
            }
            opened(position)
        }
    }

    companion object {
        /** Between a connection closed and the next one opened: the provider counts connections with a delay. */
        const val GAP_MS = 300L

        /** A wait the provider asked for is counted down on screen from this long. */
        const val BUSY_SHOWN_MS = 5_000L

        /** Samples come twice a second: further apart than this, the app was not running. */
        const val HELD_SECONDS = 5.0

        /** The picture moved this far since the stream was opened: it plays again. */
        const val MOVING_MS = 500L

        /** Waiting for the network this long, a validated network goes on ([waitForNetwork]). */
        const val NETWORK_CHECK_MS = 60_000L

        /** Waiting for the network this long, the film goes on whatever the device says. */
        const val NETWORK_CEILING_MS = 180_000L
    }
}
