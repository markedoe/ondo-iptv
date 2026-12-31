package com.markedoe.ondo.diagnostics

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Why a session of Live diagnostics ended; [TIME_OVER]: the one of a report, after its 30 minutes. */
enum class StopReason { TURNED_OFF, APP_LEFT, SESSION_REFUSED, RELAY_FULL, TIME_OVER }

/**
 * One session of Live diagnostics: what the app tells it ([event], any thread) waits in a bounded queue, and goes to
 * the relay in batches every [BATCH_PERIOD_MS] on [dispatcher] (never the main thread). A batch the relay could not take
 * goes back in the queue; the relay refusing the session's token or being full ends the session.
 */
class DiagnosticsSession(
    /** The session's id on the relay, shown on the Diagnostics screen. */
    val code: String,
    private val anonymizer: Anonymizer,
    /** Milliseconds that never go back (the time since the device started). */
    private val clock: () -> Long,
    dispatcher: CoroutineDispatcher,
    private val send: suspend (batch: String) -> RelayAnswer,
    /** The memory line, every [MEMORY_PERIOD_MS]: its fields. */
    private val memory: () -> Array<Pair<String, Any?>> = { emptyArray() },
    private val onStop: (StopReason) -> Unit = {},
    /** How many events wait at most ([DiagnosticsQueue]). */
    capacity: Int = DiagnosticsQueue.CAPACITY,
    /** It ends by itself after this long; null: it does not. */
    private val lastsMs: Long? = null,
) : PlaybackRecorder {
    val startedAt: Long = clock()

    private val queue = DiagnosticsQueue(capacity)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    @Volatile
    private var running = true

    /** The secrets of what played this session: masked wherever they would show ([DiagnosticsJson.clean]). */
    @Volatile
    private var secrets: List<String> = emptyList()

    /** Batches the relay took. */
    @Volatile
    var sentBatches: Int = 0
        private set

    override val isOn: Boolean get() = running

    private var reportedDropped = 0L

    /** Events the relay would not take (too large, malformed): dropped, and said in the next batch. */
    @Volatile
    var rejected: Long = 0
        private set

    /** Whether the relay took all that waited when the session started; false when it ended before. */
    private val caughtUp = CompletableDeferred<Boolean>()

    override val names: Anonymizer get() = anonymizer

    override fun event(type: DiagEvent, vararg fields: Pair<String, Any?>) {
        if (!running) return
        queue.offer(DiagnosticsEvent(clock() - startedAt, type, fields))
    }

    /** What was kept before the session ([EarlyEvents], [PlaybackRecord], on the same clock): before its start, so [DiagnosticsEvent.t] is negative. */
    internal fun replay(kept: List<DiagnosticsEvent>) {
        for (event in kept) queue.offer(DiagnosticsEvent(event.t - startedAt, event.type, event.fields))
    }

    /**
     * What plays now is made of [urls]: their hosts, logins and path parts are masked in what follows, wherever they
     * would show, as are the playlists' ([Diag.secrets]).
     */
    override fun playing(urls: Collection<String>) = mask(DiagnosticsSecrets.of(urls))

    internal fun mask(found: List<String>) {
        if (found.isEmpty()) return
        secrets = (found + secrets).distinct().take(MAX_SECRETS)
    }

    /** Starts the sending, the memory line and the summaries that go with it ([Diag.summaries]). */
    fun start(): DiagnosticsSession {
        lastsMs?.let { ms ->
            scope.launch {
                delay(ms)
                stop(StopReason.TIME_OVER)
            }
        }
        scope.launch {
            while (isActive && running) {
                delay(BATCH_PERIOD_MS)
                flush()
            }
        }
        scope.launch {
            while (isActive && running) {
                event(DiagEvent.MEMORY, *memory())
                Diag.summaries(this@DiagnosticsSession)
                delay(MEMORY_PERIOD_MS)
            }
        }
        return this
    }

    /** Waits, [withinMs] at most, until the relay has all that was kept before the session. */
    suspend fun caughtUp(withinMs: Long): Boolean = withTimeoutOrNull(withinMs) { caughtUp.await() } ?: false

    /** Sends what waits, a batch at a time ([MAX_BATCH] events, [MAX_BATCH_BYTES] at most). */
    internal suspend fun flush() {
        while (running) {
            val batch = queue.drain(MAX_BATCH)
            if (batch.isEmpty()) {
                caughtUp.complete(true)
                return
            }
            val body = fitting(batch)
            when (val answer = send(body.first)) {
                RelayAnswer.SENT -> {
                    sentBatches++
                    // What did not fit waits for the next batch.
                    if (body.second < batch.size) {
                        queue.putBack(batch.subList(body.second, batch.size))
                    } else if (batch.size < MAX_BATCH) {
                        caughtUp.complete(true)
                    }
                }
                RelayAnswer.FAILED -> {
                    queue.putBack(batch)
                    return
                }
                // That request only: what was in it goes (counted, said in a later batch), the rest waits for the next
                // turn, 2 seconds on (a relay refusing everything is never asked in a loop).
                RelayAnswer.TOO_LARGE, RelayAnswer.BAD -> {
                    rejected += body.second
                    if (body.second < batch.size) queue.putBack(batch.subList(body.second, batch.size))
                    event(DiagEvent.BATCH_REJECTED, "events" to body.second, "reason" to Word(if (answer == RelayAnswer.BAD) "bad" else "tooLarge"))
                    return
                }
                RelayAnswer.REFUSED -> return stop(StopReason.SESSION_REFUSED)
                RelayAnswer.FULL -> return stop(StopReason.RELAY_FULL)
            }
            // Said once for each loss, in the next batch: how many events the full queue let go.
            val dropped = queue.dropped
            if (dropped > reportedDropped) {
                event(DiagEvent.QUEUE_DROPPED, "events" to dropped - reportedDropped)
                reportedDropped = dropped
            }
            if (batch.size < MAX_BATCH) return
        }
    }

    /** The serialized batch of the first events of [batch] that fit in [MAX_BATCH_BYTES], and how many they are. */
    private fun fitting(batch: List<DiagnosticsEvent>): Pair<String, Int> {
        var count = batch.size
        val masked = secrets + Diag.secrets()
        val hosts = Diag.hosts()
        while (true) {
            val json = DiagnosticsJson.batch(batch.subList(0, count), masked, hosts)
            // In bytes, as the relay counts: a letter outside English's takes two or three.
            if (json.toByteArray().size <= MAX_BATCH_BYTES || count == 1) return json to count
            count = maxOf(1, count / 2)
        }
    }

    /** Ends the session: nothing more is kept or sent. */
    fun stop(reason: StopReason = StopReason.TURNED_OFF) {
        if (!running) return
        running = false
        caughtUp.complete(false)
        queue.clear()
        scope.cancel()
        onStop(reason)
    }

    companion object {
        const val BATCH_PERIOD_MS = 2_000L
        const val MEMORY_PERIOD_MS = 10_000L

        /** The relay takes 200 events and 64 KiB a request: a margin below. */
        const val MAX_BATCH = 200
        const val MAX_BATCH_BYTES = 48 * 1024

        internal const val MAX_SECRETS = 400
    }
}
