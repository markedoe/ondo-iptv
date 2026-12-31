package com.markedoe.ondo.diagnostics

import java.util.concurrent.atomic.AtomicInteger

/**
 * Where the parts of the app that have no session at hand (the repository, the stores, the pages, the image loader)
 * tell Live diagnostics what they measured (docs/DIAGNOSTICS.md). Off, a call does nothing; in an ordinary build it
 * never does anything else. In a build with diagnostics, the launch and the latest refreshes are kept in a small
 * bounded list ([EarlyEvents]) even while it is off: the code is typed after them. Any thread.
 */
object Diag {
    @Volatile private var session: DiagnosticsSession? = null
    @Volatile private var early: EarlyEvents? = null

    /** Where the player tells what it does, session or not: null in an ordinary build, which then records nothing. */
    @Volatile var playback: PlaybackRecord? = null
        private set

    /** A session runs. */
    val isOn: Boolean get() = session != null

    /** This build has diagnostics: what is said with [kept] goes somewhere. */
    val keeps: Boolean get() = early != null || session != null

    /** The page on screen, by its kind ([PageWatch]); "Player" over it while the player is open. */
    @Volatile var page: String = ""
    @Volatile var inPlayer: Boolean = false
    val screen: String get() = if (inPlayer) "Player" else page

    /** When the remote was last pressed ([System.nanoTime]), while a session runs. */
    @Volatile var lastKeyNanos: Long = 0

    /** The remote moved within the last second: a scroll, as far as a TV can tell. */
    val scrolling: Boolean get() = lastKeyNanos != 0L && System.nanoTime() - lastKeyNanos < 1_000_000_000L

    /** When the player was last asked for something to play ([System.nanoTime]). */
    @Volatile var playAskedNanos: Long = 0

    /** The viewer scrolls, or a video starts: what can wait does ([ContentReport]). */
    val busy: Boolean get() = scrolling || (playAskedNanos != 0L && System.nanoTime() - playAskedNanos < 15_000_000_000L)

    /** What is masked in everything sent: the playlists' logins and addresses ([secretsOf]); read for each batch. */
    @Volatile var secrets: () -> List<String> = { emptyList() }

    /** The domains of the catalogue's streams, masked too ([CatalogueHosts]); read for each batch, off the main thread. */
    @Volatile var hosts: () -> Set<String> = { emptySet() }

    /** How many sessions began: what is said once is said once in each. */
    @Volatile var sessions: Int = 0
        private set

    val images = ImageStats()
    private val metadataMs = Durations()
    private val metadataFailures = AtomicInteger()

    /** Keeps the launch, the refreshes and the last minutes of playback from now on: only in a build with diagnostics, at its start. */
    fun keepEarly(clock: () -> Long) {
        early = EarlyEvents(clock)
        playback = PlaybackRecord(clock)
    }

    /** Tests: as in an ordinary build. */
    internal fun forget() {
        session = null
        early = null
        playback = null
        page = ""
        inPlayer = false
        lastKeyNanos = 0
        playAskedNanos = 0
        secrets = { emptyList() }
        hosts = { emptySet() }
    }

    /** [started] runs from now on, and first gets what was kept before it. */
    internal fun begin(started: DiagnosticsSession) {
        images.send(DiagnosticsSink.None)
        metadataMs.take()
        metadataFailures.set(0)
        lastKeyNanos = 0
        sessions++
        session = started
        val before = early?.take().orEmpty()
        playback?.begin(started, before) ?: started.replay(before)
    }

    internal fun end(ended: DiagnosticsSession) {
        if (session === ended) session = null
        playback?.end(ended)
    }

    /** Said only while a session runs. */
    fun event(type: DiagEvent, vararg fields: Pair<String, Any?>) {
        session?.event(type, *fields)
    }

    /** Said now, or kept for the next session. */
    fun kept(type: DiagEvent, vararg fields: Pair<String, Any?>) {
        val live = session
        if (live != null) live.event(type, *fields) else early?.add(type, fields)
    }

    /** A moment of the launch ([com.markedoe.ondo.data.LaunchMarks]): since the process started, and what it took if known. */
    fun launchMark(name: String, sinceStartMs: Long, tookMs: Long?) =
        kept(DiagEvent.STARTUP, "mark" to Word(name.replace(":", "")), "sinceStartMs" to sinceStartMs, "tookMs" to tookMs)

    /** What [name] took since [startNanos], when it was long enough to feel: rows worked out, films grouped. */
    fun built(name: String, startNanos: Long, atLaunch: Boolean) {
        if (!keeps) return
        val ms = since(startNanos)
        if (ms < SLOW_BUILD_MS) return
        val fields = arrayOf<Pair<String, Any?>>("rows" to Word(name), "ms" to ms, "scrolling" to scrolling)
        if (atLaunch) kept(DiagEvent.ROWS_BUILT, *fields) else event(DiagEvent.ROWS_BUILT, *fields)
    }

    /** A slow request to the device's storage: [name] is the function's, or the kind of the document. */
    fun stored(name: String, startNanos: Long, action: String, bytes: Long? = null) {
        if (!keeps) return
        val ms = since(startNanos)
        if (ms < SLOW_QUERY_MS) return
        val fields = arrayOf<Pair<String, Any?>>(
            "query" to Word(name), "action" to Word(action), "ms" to ms, "bytes" to bytes, "main" to (Thread.currentThread().name == "main"),
        )
        // A document read slowly is part of a launch.
        if (action == "readDocument") kept(DiagEvent.DB_SLOW, *fields) else event(DiagEvent.DB_SLOW, *fields)
    }

    /** One title asked of TMDb, summed up every few seconds ([summaries]). */
    fun metadataAsked(startNanos: Long, failed: Boolean) {
        if (!isOn) return
        metadataMs.add(since(startNanos))
        if (failed) metadataFailures.incrementAndGet()
    }

    /** What was only counted, said every few seconds by the session ([DiagnosticsSession.start]). */
    fun summaries(sink: DiagnosticsSink) {
        images.send(sink)
        metadataMs.take()?.let { sink.event(DiagEvent.METADATA, *it.fields(), "failed" to metadataFailures.getAndSet(0)) }
    }

    private fun since(startNanos: Long): Long = (System.nanoTime() - startNanos) / 1_000_000L

    private const val SLOW_BUILD_MS = 50L
    private const val SLOW_QUERY_MS = 100L
}

/**
 * The launch and the latest refreshes, kept in memory until a session starts: at most [LAUNCH] events of the launch (the
 * first ones) and the last [RECENT] others.
 */
class EarlyEvents(private val clock: () -> Long) {
    private val launch = ArrayList<DiagnosticsEvent>()
    private val recent = ArrayDeque<DiagnosticsEvent>()

    /** [DiagnosticsEvent.t] is the clock's own time here: the session counts it from its start ([DiagnosticsSession.replay]). */
    @Synchronized
    fun add(type: DiagEvent, fields: Array<out Pair<String, Any?>>) {
        val event = DiagnosticsEvent(clock(), type, fields)
        if (type == DiagEvent.STARTUP) {
            if (launch.size < LAUNCH) launch += event
            return
        }
        if (recent.size >= RECENT) recent.removeFirst()
        recent.addLast(event)
    }

    /** All of it, oldest first, and nothing is kept of it: a second session does not get it again. */
    @Synchronized
    fun take(): List<DiagnosticsEvent> {
        val all = (launch + recent).sortedBy { it.t }
        launch.clear()
        recent.clear()
        return all
    }

    companion object {
        const val LAUNCH = 30
        const val RECENT = 60
    }
}

/**
 * Durations summed up without keeping them: how many of each millisecond, up to [LIMIT_MS] (longer ones count there,
 * the longest is kept as it is).
 */
class Durations {
    private val counts = IntArray(LIMIT_MS + 1)
    private var count = 0
    private var max = 0L

    @Synchronized
    fun add(ms: Long) {
        val value = ms.coerceAtLeast(0)
        counts[value.coerceAtMost(LIMIT_MS.toLong()).toInt()]++
        count++
        if (value > max) max = value
    }

    /** The summary since the last one, null when there is nothing; starts again from nothing. */
    @Synchronized
    fun take(): Summary? {
        if (count == 0) return null
        val summary = Summary(count, percentile(0.50), percentile(0.95), max)
        counts.fill(0)
        count = 0
        max = 0
        return summary
    }

    /** The smallest duration at least [share] of them do not exceed. */
    private fun percentile(share: Double): Long {
        val rank = kotlin.math.ceil(share * count).toInt().coerceAtLeast(1)
        var seen = 0
        for (ms in counts.indices) {
            seen += counts[ms]
            if (seen >= rank) return if (ms == LIMIT_MS) max else ms.toLong()
        }
        return max
    }

    data class Summary(val count: Int, val p50: Long, val p95: Long, val max: Long) {
        fun fields(): Array<Pair<String, Any?>> = arrayOf("count" to count, "p50Ms" to p50, "p95Ms" to p95, "maxMs" to max)
    }

    companion object {
        const val LIMIT_MS = 3_000
    }
}
