package com.markedoe.ondo.diagnostics

import java.util.EnumMap

/** Where the player tells what it does: a session ([DiagnosticsSession]), or what is kept for one ([PlaybackRecord]). */
interface PlaybackRecorder : DiagnosticsSink {
    /** Names the streams and titles of this session. */
    val names: Anonymizer

    /** What plays now is made of [urls]: masked in what is sent. */
    fun playing(urls: Collection<String>)
}

/**
 * The last minutes of playback, kept in memory in a build with diagnostics while no session runs, for the player's
 * "Report a playback problem" (docs/DIAGNOSTICS.md): a session begins with them, then gets the rest live. At most
 * [maxEvents] events that weigh [maxBytes], the oldest let go; the latest of each kind that says what plays ([CONTEXT])
 * stays however old, sent or not. Never on the disk. Any thread.
 */
class PlaybackRecord(
    private val clock: () -> Long,
    private val maxEvents: Int = MAX_EVENTS,
    private val maxBytes: Int = MAX_BYTES,
) : PlaybackRecorder {
    private class Kept(val event: DiagnosticsEvent, val bytes: Int)

    private val events = ArrayDeque<Kept>()
    private val context = EnumMap<DiagEvent, DiagnosticsEvent>(DiagEvent::class.java)
    private var session: DiagnosticsSession? = null
    private var secrets: List<String> = emptyList()

    /** What the kept events weigh, about ([weight]). */
    var bytes = 0
        private set
    val size: Int @Synchronized get() = events.size

    override val isOn: Boolean get() = true

    @Volatile
    override var names = Anonymizer(newSalt())
        private set

    /** To the session while one runs, else kept. [DiagnosticsEvent.t] is the clock's own time here ([DiagnosticsSession.replay]). */
    @Synchronized
    override fun event(type: DiagEvent, vararg fields: Pair<String, Any?>) {
        val event = DiagnosticsEvent(clock(), type, fields)
        if (type in CONTEXT) context[type] = event
        val live = session
        if (live != null) return live.event(type, *fields)
        val weight = fields.sumOf { PAIR + weight(it.second) } + PAIR
        events.addLast(Kept(event, weight))
        bytes += weight
        while (events.size > maxEvents || (bytes > maxBytes && events.size > 1)) {
            bytes -= events.removeFirst().bytes
        }
    }

    @Synchronized
    override fun playing(urls: Collection<String>) {
        val found = DiagnosticsSecrets.of(urls)
        secrets = (found + secrets).distinct().take(DiagnosticsSession.MAX_SECRETS)
        session?.mask(found)
    }

    /** [started] first gets what was kept, and [before] it, in order; then what comes. */
    @Synchronized
    internal fun begin(started: DiagnosticsSession, before: List<DiagnosticsEvent>) {
        started.mask(secrets)
        val older = context.values.filter { said -> events.none { it.event === said } }
        started.replay((before + older + events.map { it.event }).sortedBy { it.t })
        events.clear()
        bytes = 0
        session = started
    }

    @Synchronized
    internal fun end(ended: DiagnosticsSession) {
        if (session !== ended) return
        session = null
        // Another session's names are its own: what plays goes on in it without those of this one.
        names = Anonymizer(newSalt())
        for (said in context.entries) said.setValue(said.value.run { DiagnosticsEvent(t, type, fields.filter { it.first !in NAMES }.toTypedArray()) })
    }

    companion object {
        /** More than 5 minutes of a film that opens again every few seconds; 25 minutes or more of one that plays. */
        const val MAX_EVENTS = 3_000
        const val MAX_BYTES = 1024 * 1024

        /** What says which stream plays and how: sent hours into a film too. */
        private val CONTEXT = setOf(
            DiagEvent.STREAM_OPEN, DiagEvent.TRACKS, DiagEvent.FORMAT_VIDEO, DiagEvent.FORMAT_AUDIO, DiagEvent.DECODER_VIDEO,
            DiagEvent.DECODER_AUDIO, DiagEvent.VIDEO_SIZE, DiagEvent.PLAYBACK_MATCH, DiagEvent.NETWORK_CAPABILITIES,
        )

        /** The fields made by [Anonymizer]. */
        private val NAMES = setOf("stream", "item")

        private const val PAIR = 32

        /** About the bytes [value] takes in memory, without making anything. */
        private fun weight(value: Any?): Int = when (value) {
            null, is Boolean, is Enum<*> -> 0
            is Number -> 16
            is Word -> PAIR + 2 * value.text.length
            is Title -> PAIR + 2 * value.text.length
            is CharSequence -> PAIR + 2 * value.length
            is Map<*, *> -> PAIR + value.entries.sumOf { PAIR + weight(it.value) }
            is Iterable<*> -> PAIR + value.sumOf { weight(it) }
            else -> PAIR
        }

        /** A salt for one session's hashes alone: the same stream keeps its name within a session, never across them. */
        fun newSalt(): String {
            val bytes = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }
            return bytes.joinToString("") { "%02x".format(it) }
        }
    }
}
