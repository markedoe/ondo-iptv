package com.markedoe.ondo.diagnostics

/**
 * Where the player's parts tell Live diagnostics what they decide (docs/DIAGNOSTICS.md): [RecoveryDriver]'s steps, the
 * load error policy's answers, the changes of source. [None] in an ordinary build; in one with diagnostics each
 * call is one small object in a bounded list, kept ([PlaybackRecord]) or sent off the main thread while a session runs. Thread-safe.
 *
 * Fields are numbers, booleans, the app's own words, a [Title], or a stream as [Anonymizer] names it: never an address or
 * a login (each string is checked again before it leaves, [DiagnosticsJson]).
 */
interface DiagnosticsSink {
    /** Whether anything is collected: callers skip work when it is not. */
    val isOn: Boolean

    fun event(type: DiagEvent, vararg fields: Pair<String, Any?>)

    companion object {
        /** An ordinary build, or no session: nothing is kept, nothing is sent. */
        val None: DiagnosticsSink = object : DiagnosticsSink {
            override val isOn: Boolean get() = false

            override fun event(type: DiagEvent, vararg fields: Pair<String, Any?>) = Unit
        }
    }
}
