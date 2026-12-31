package com.markedoe.ondo.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.markedoe.ondo.core.playback.AlternateSource
import com.markedoe.ondo.diagnostics.DiagEvent
import com.markedoe.ondo.diagnostics.DiagnosticsSink
import com.markedoe.ondo.diagnostics.Word

/**
 * A stream the film or the episode can play from: the one the viewer started ([kind] null), or another one they may be
 * asked about (another stream of the same version, another picture, another language).
 */
data class PlaySource(
    /** The film's id, or the series' and the episode's: what the memory of failing sources keeps. */
    val id: String,
    /** What its version's chip says, with its place among the chip's streams when it has several ("Full HD · French (stream 2)"). */
    val label: String,
    val urls: List<String>,
    val kind: AlternateSource.Kind? = null,
)

/** A change of source during this playback, for the notice, the player's information and the problem report. */
data class SourceSwitch(val atMs: Long, val from: String, val to: String, val reason: Reason) {
    enum class Reason {
        /** The viewer said yes when asked, the source not responding. */
        NOT_RESPONDING,

        /** The viewer went back to the previous version. */
        WENT_BACK,
    }
}

/**
 * The source a film or an episode plays from during this playback, always in the viewer's hands
 * (docs/PLAYBACK-RECOVERY.md):
 *
 * - **Asked**: nothing here changes the source by itself. [offer] only shows the question; [accept], [choose] and
 *   [back] are the viewer's. A slow source with no other one to offer is asked about too ([tooSlow]).
 * - **Visible**: [notice] says what was left and what plays ("Full HD → HD"), [current] stays shown with the title, and
 *   [history] lists every change.
 * - **Reversible**: [back] returns to the source before the last change, where the film is now.
 * - **For this playback only**: the version chosen on the title's page is never touched, and nothing is kept.
 *
 * Main thread.
 */
class SourceSwitching(
    /** The time of day, for the list of changes. */
    private val wallClock: () -> Long = System::currentTimeMillis,
    private val host: Host,
) {
    interface Host {
        /** Where the film is now, in milliseconds. */
        fun positionMs(): Long

        /** [source] plays from [positionMs]: the connection of the one playing closes first. */
        fun play(source: PlaySource, positionMs: Long)

        /** A line for the problem report. */
        fun note(text: String)

        /** The viewer answered Keep trying. */
        fun keptTrying() = Unit

        /** The viewer asked for the source playing to open again where the film is. */
        fun tryAgain() = Unit
    }

    /** Live diagnostics (docs/DIAGNOSTICS.md): the questions and the changes told, by kind, never by name. */
    var diagnostics: DiagnosticsSink = DiagnosticsSink.None

    /** What plays now; null before the title's sources are known (it plays its own). */
    var current by mutableStateOf<PlaySource?>(null)
        private set

    /** What played before the last change: Back to the previous version returns to it. */
    var previous by mutableStateOf<PlaySource?>(null)
        private set

    /** The other sources, in the order they are asked about. */
    var alternates by mutableStateOf<List<PlaySource>>(emptyList())
        private set

    /** The question on screen: switch to this source? */
    var prompt by mutableStateOf<PlaySource?>(null)
        private set

    /** [prompt] is asked because the source is too slow: it answers, and the question says so. */
    var promptedSlow by mutableStateOf(false)
        private set

    /** The other question on screen: the source is too slow and there is no other one to offer. Keep trying, or again? */
    var tooSlow by mutableStateOf(false)
        private set

    /** A question waits for the viewer's answer. */
    val asks: Boolean get() = prompt != null || tooSlow

    /** The change just made, shown a few seconds with Back to the previous version. */
    var notice by mutableStateOf<SourceSwitch?>(null)
        private set

    /** Every change of this playback, the first first. */
    val history = mutableStateListOf<SourceSwitch>()

    /** The sources the viewer said no to: not asked about again during this playback. */
    private val declined = HashSet<String>()

    /** Whether another source than the one started plays. */
    val switched: Boolean get() = current?.kind != null

    /** Another title: nothing of the previous one's stays. */
    fun reset() {
        current = null
        previous = null
        alternates = emptyList()
        prompt = null
        tooSlow = false
        notice = null
        history.clear()
        declined.clear()
    }

    /**
     * The title's sources are known: [original] is the one started, [others] the ones to ask about, in order. What
     * plays stays what plays.
     */
    fun known(original: PlaySource, others: List<PlaySource>) {
        if (current == null) current = original
        val playing = current?.id
        alternates = (listOf(original) + others).filter { it.id != playing }.distinctBy { it.id }.let { all ->
            // The source started is the way back, not a question: it comes last unless it is the previous one.
            all.filter { it.kind != null } + all.filter { it.kind == null }
        }
    }

    /**
     * The source playing is not responding: the first source not refused yet is asked about. Nothing changes. [slow]: it
     * is too slow, which is asked about even with no other source to offer, and over the notice of a change.
     */
    fun offer(slow: Boolean = false) {
        if (asks || (notice != null && !slow)) return
        prompt = alternates.firstOrNull { it.id !in declined && it.kind != null }
        promptedSlow = slow && prompt != null
        tooSlow = slow && prompt == null
        if (asks) notice = null
        if (asks && diagnostics.isOn) {
            diagnostics.event(DiagEvent.SOURCE_PROMPT, "kind" to prompt?.kind, "alternates" to alternates.size, "slow" to slow)
        }
    }

    /** The viewer's yes to the question. */
    fun accept() {
        val target = prompt ?: return
        if (diagnostics.isOn) diagnostics.event(DiagEvent.SOURCE_ACCEPT, "kind" to target.kind)
        switchTo(target, SourceSwitch.Reason.NOT_RESPONDING)
    }

    /** The viewer's no: the source playing keeps being tried, and this one is not asked about again. */
    fun keepTrying() {
        if (asks && diagnostics.isOn) diagnostics.event(DiagEvent.SOURCE_KEEP_TRYING, "kind" to prompt?.kind)
        prompt?.let { declined += it.id }
        withdraw()
        host.keptTrying()
    }

    /** The viewer's other answer about a slow source: it opens again where the film is. */
    fun tryAgain() {
        withdraw()
        host.tryAgain()
    }

    /** The question goes without an answer (the sleep timer, the source plays well again): nothing is refused. */
    fun withdraw() {
        prompt = null
        tooSlow = false
    }

    /** A source the viewer picked on the error screen. */
    fun choose(source: PlaySource) = switchTo(source, SourceSwitch.Reason.NOT_RESPONDING)

    /** Back to the previous version, where the film is now. */
    fun back() {
        val target = previous ?: return
        switchTo(target, SourceSwitch.Reason.WENT_BACK)
    }

    fun dismissNotice() {
        notice = null
    }

    private fun switchTo(target: PlaySource, reason: SourceSwitch.Reason) {
        val from = current ?: return
        if (from.id == target.id) return
        val position = host.positionMs()
        val change = SourceSwitch(wallClock(), from.label, target.label, reason)
        previous = from
        current = target
        alternates = (alternates.filter { it.id != target.id } + from).distinctBy { it.id }
        // The source left for not responding is not asked about again.
        if (reason == SourceSwitch.Reason.NOT_RESPONDING) declined += from.id
        withdraw()
        history += change
        notice = change
        host.note("source: ${from.label} -> ${target.label} (${reason.name.lowercase()}) at ${position / 1_000} s")
        if (diagnostics.isOn) {
            diagnostics.event(DiagEvent.SOURCE_SWITCH, "from" to Word(from.kind?.name ?: "original"), "to" to Word(target.kind?.name ?: "original"), "reason" to reason, "positionMs" to position)
        }
        host.play(target, position)
    }
}
