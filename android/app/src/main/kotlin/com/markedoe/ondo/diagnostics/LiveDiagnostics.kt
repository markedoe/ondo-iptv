package com.markedoe.ondo.diagnostics

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Settings → Diagnostics → Live diagnostics (docs/DIAGNOSTICS.md): off unless the viewer turns it on with a diagnostics
 * code, six digits valid once for 10 minutes, which Ondo's relay at [address] trades for a session. The session's token
 * and this session's salt live in memory only: nothing is written to the disk, so a new launch starts with it off and
 * every activation needs a new code. It ends when the viewer turns it off, when Ondo leaves the screen ([appLeft]), or
 * when the relay ends it.
 *
 * Nothing here runs while it is off: no session, no listener, no timer ([sink] is [DiagnosticsSink.None]); a build with
 * diagnostics only keeps its launch and latest refreshes in memory, for the session to come ([Diag.keepEarly]).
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

    private fun start(id: String, token: String) {
        lateinit var started: DiagnosticsSession
        started = DiagnosticsSession(
            code = id,
            anonymizer = Anonymizer(newSalt()),
            clock = clock,
            dispatcher = dispatcher,
            send = { batch -> send(address, token, id, batch) },
            memory = memory,
            onStop = { reason -> ended(started, reason) },
        )
        stopState.value = null
        sessionState.value = started
        started.event(DiagEvent.SESSION_START, *about())
        // The launch and the refreshes before it, then what the rest of the app says.
        Diag.begin(started)
        stopWatching = watchDevice(started)
        started.start()
    }

    fun turnOff() {
        stops++
        sessionState.value?.stop(StopReason.TURNED_OFF)
    }

    /**
     * Ondo left the screen (the process stopped: Home, another app, the TV asleep): the session ends, so nothing is
     * ever sent while its indicator cannot be seen.
     */
    fun appLeft() {
        stops++
        sessionState.value?.stop(StopReason.APP_LEFT)
    }

    private fun ended(session: DiagnosticsSession, reason: StopReason) {
        if (sessionState.compareAndSet(session, null)) {
            stopState.value = reason
            Diag.end(session)
            stopWatching?.invoke()
            stopWatching = null
        }
    }

    /** A salt for this session's hashes alone: the same stream keeps its name within a session, never across them. */
    private fun newSalt(): String {
        val bytes = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
