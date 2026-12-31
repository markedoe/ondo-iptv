package com.markedoe.ondo.diagnostics

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What became of a "Report a playback problem": sent, noted in the session that runs, or not sent yet. */
enum class ReportAnswer { SENT, MARKED, LATER }

/**
 * Settings → Diagnostics → Live diagnostics (docs/DIAGNOSTICS.md): off unless the viewer turns it on with a diagnostics
 * code, six digits valid once for 10 minutes, which Ondo's relay at [address] trades for a session. The session's token
 * and this session's salt live in memory only: nothing is written to the disk, so a new launch starts with it off and
 * every activation needs a new code. It ends when the viewer turns it off, when Ondo leaves the screen ([appLeft]), or
 * when the relay ends it.
 *
 * The player's "Report a playback problem" ([report]) starts one without a code, for 30 minutes at most.
 *
 * Nothing is sent while it is off ([sink] is [DiagnosticsSink.None]); a build with diagnostics only keeps its launch, its
 * latest refreshes and the last minutes of playback in memory, for the session to come ([Diag.keepEarly]).
 */
class LiveDiagnostics(
    /** Ondo's diagnostics relay (BuildConfig.DIAGNOSTICS_RELAY); empty in a build made without it. */
    val address: String,
    private val claim: suspend (address: String, code: String) -> RelayClaim,
    private val send: suspend (address: String, token: String, session: String, batch: String) -> RelayAnswer,
    /** The first event's fields: the app, the device, the network. */
    private val about: () -> Array<Pair<String, Any?>> = { emptyArray() },
    /** The memory line's fields. */
    private val memory: () -> Array<Pair<String, Any?>> = { emptyArray() },
    /** Watches the device for a session (the network, the main thread, the heat); what it returns stops it. */
    private val watchDevice: (DiagnosticsSink) -> (() -> Unit) = { {} },
    private val clock: () -> Long,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    /** Asks the relay for a session without a code ([report]). */
    private val openSession: suspend (address: String) -> RelayClaim = { RelayClaim(ClaimAnswer.UNREACHABLE) },
    /** Where a report goes on once its player is closed. */
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + dispatcher),
) {
    /** This build has a relay: without one, Settings has no Live diagnostics. */
    val isAvailable: Boolean get() = address.isNotEmpty()

    private val sessionState = MutableStateFlow<DiagnosticsSession?>(null)
    private val stopState = MutableStateFlow<StopReason?>(null)

    /** The session running, null while Live diagnostics is off. */
    val session: StateFlow<DiagnosticsSession?> = sessionState.asStateFlow()

    /** Why the last session ended, until another starts. */
    val lastStop: StateFlow<StopReason?> = stopState.asStateFlow()

    /** Where the player's parts tell what they decide: [DiagnosticsSink.None] while it is off. */
    val sink: DiagnosticsSink get() = sessionState.value ?: DiagnosticsSink.None

    private var stopWatching: (() -> Unit)? = null

    /** Counts the times it was turned off or Ondo left: a code answered after either starts nothing. */
    @Volatile private var stops = 0

    /**
     * Trades [typedCode] for a session with the relay and starts it when the relay accepts it; says what happened
     * otherwise (a wrong, used or expired code; too many tries this hour; the relay not reached), and stays off.
     */
    suspend fun turnOn(typedCode: String): ClaimAnswer {
        sessionState.value?.let { return ClaimAnswer.ACCEPTED }
        if (!isAvailable) return ClaimAnswer.UNREACHABLE
        val code = diagnosticsCode(typedCode) ?: return ClaimAnswer.INVALID_CODE
        val before = stops
        val claimed = claim(address, code)
        if (stops != before) return ClaimAnswer.UNREACHABLE
        val id = claimed.session
        val token = claimed.token
        if (claimed.answer != ClaimAnswer.ACCEPTED || id == null || token == null) {
            return if (claimed.answer == ClaimAnswer.ACCEPTED) ClaimAnswer.UNREACHABLE else claimed.answer
        }
        start(id, token)
        return ClaimAnswer.ACCEPTED
    }

    /** The moments reported that no session has yet: sent first by the next one. */
    private val reported = ArrayDeque<DiagnosticsEvent>()
    private val opening = Mutex()
    private var retrying: Job? = null

    /**
     * "Report a playback problem" pressed, on the main thread: a marker with [fields] in the session that runs; else a
     * session is opened without a code and gets the marker, what was kept, then the rest live. A relay that cannot take
     * it is asked again quietly until Ondo leaves the screen; nothing kept is lost meanwhile.
     */
    suspend fun report(vararg fields: Pair<String, Any?>): ReportAnswer {
        sessionState.value?.let { running ->
            running.event(DiagEvent.VIEWER_REPORT, *fields)
            return ReportAnswer.MARKED
        }
        if (reported.size >= MAX_REPORTED) reported.removeFirst()
        reported.addLast(DiagnosticsEvent(clock(), DiagEvent.VIEWER_REPORT, fields))
        val before = stops
        return scope.async {
            val sent = openReport() && sessionState.value?.caughtUp(REPORT_WAIT_MS) == true
            if (sessionState.value == null && stops == before) retry()
            if (sent) ReportAnswer.SENT else ReportAnswer.LATER
        }.await()
    }

    /** One attempt at a time; true once a session runs. */
    private suspend fun openReport(): Boolean = opening.withLock {
        if (sessionState.value != null) return true
        val before = stops
        val opened = openSession(address)
        val id = opened.session
        val token = opened.token
        if (stops != before || opened.answer != ClaimAnswer.ACCEPTED || id == null || token == null) return false
        start(id, token, REPORT_MS)
        true
    }

    private fun retry() {
        if (retrying?.isActive == true) return
        retrying = scope.launch {
            var wait = RETRY_MS
            while (sessionState.value == null) {
                delay(wait)
                openReport()
                wait = (wait * 2).coerceAtMost(MAX_RETRY_MS)
            }
        }
    }

    /** [lastsMs]: a report's session, which ends by itself and leaves nothing to say in Settings. */
    private fun start(id: String, token: String, lastsMs: Long? = null) {
        if (sessionState.value != null) return
        lateinit var started: DiagnosticsSession
        started = DiagnosticsSession(
            code = id,
            anonymizer = Diag.playback?.names ?: Anonymizer(PlaybackRecord.newSalt()),
            clock = clock,
            dispatcher = dispatcher,
            send = { batch -> send(address, token, id, batch) },
            memory = memory,
            onStop = { reason -> ended(started, reason.takeIf { lastsMs == null }) },
            lastsMs = lastsMs,
        )
        stopState.value = null
        sessionState.value = started
        started.replay(reported)
        reported.clear()
        started.event(DiagEvent.SESSION_START, *about())
        // The launch, the refreshes and the playback before it, then what the rest of the app says.
        Diag.begin(started)
        stopWatching = watchDevice(started)
        started.start()
    }

    fun turnOff() {
        stops++
        retrying?.cancel()
        sessionState.value?.stop(StopReason.TURNED_OFF)
    }

    /**
     * Ondo left the screen (the process stopped: Home, another app, the TV asleep): the session ends, so nothing is
     * ever sent while its indicator cannot be seen.
     */
    fun appLeft() {
        stops++
        retrying?.cancel()
        sessionState.value?.stop(StopReason.APP_LEFT)
    }

    private fun ended(session: DiagnosticsSession, reason: StopReason?) {
        if (sessionState.compareAndSet(session, null)) {
            stopState.value = reason
            Diag.end(session)
            stopWatching?.invoke()
            stopWatching = null
        }
    }

    companion object {
        /** How long a report goes on live. */
        const val REPORT_MS = 30 * 60_000L

        /** How long the viewer waits to hear that the report was sent. */
        const val REPORT_WAIT_MS = 20_000L
        private const val RETRY_MS = 5_000L
        private const val MAX_RETRY_MS = 60_000L
        private const val MAX_REPORTED = 20
    }
}
