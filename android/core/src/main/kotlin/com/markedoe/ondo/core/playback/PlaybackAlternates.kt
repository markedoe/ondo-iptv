package com.markedoe.ondo.core.playback

/**
 * A stream of a film or an episode as the choice of another source reads it ([PlaybackAlternates]): its version's chip,
 * the language its chip says and how sharp its picture is.
 */
data class SourceCandidate(
    val id: String,
    /** What its version's chip says ("4K · French"). */
    val chip: String,
    /** The language and subtitles its name says ("VF", "VOSTFR"); empty when it says none. */
    val language: String = "",
    /** 4 for 4K, 3 for Full HD, 2 for HD, 1 for SD, 0 when its name does not say. */
    val quality: Int = 0,
    /** It is played with the same HTTP headers as the stream playing. */
    val sameHeaders: Boolean = true,
    /** In a category the viewer hid, or hidden by name. */
    val hidden: Boolean = false,
)

/** Another source the viewer may be asked about, and how it differs from what plays. */
data class AlternateSource(val id: String, val kind: Kind) {
    enum class Kind {
        /** Another stream of the same chip: it plays the same thing. */
        SAME_VERSION,

        /** Another picture, the same language. */
        QUALITY,

        /** Another language: always said when it is offered. */
        LANGUAGE,
    }
}

/**
 * The other sources of a film or an episode that stopped, in the order the viewer is asked about them; never chosen
 * without them. The same rules as Apple's `PlaybackAlternates` (IPTVCore), on the table
 * `fixtures/playback-recovery/ladder.json`.
 *
 * Strict: never the stream playing, a hidden one, or one that needs other headers. First the other streams of the same
 * chip, then the other pictures in the same language (the closest picture at or under the one playing first: a failing
 * Full HD is more often saved by HD than by 4K), then the other languages. A source that failed lately
 * ([SourceMemory]) is asked about last; it is never left out.
 */
object PlaybackAlternates {
    fun of(playing: SourceCandidate, candidates: List<SourceCandidate>, failing: Set<String> = emptySet()): List<AlternateSource> {
        val seen = HashSet<String>()
        seen.add(playing.id)
        val kept = candidates.filter { !it.hidden && it.sameHeaders && seen.add(it.id) }
        fun kind(candidate: SourceCandidate) = when {
            candidate.chip == playing.chip -> AlternateSource.Kind.SAME_VERSION
            candidate.language == playing.language -> AlternateSource.Kind.QUALITY
            else -> AlternateSource.Kind.LANGUAGE
        }
        // At or under the picture playing, the sharpest first; then the sharper ones, the closest first.
        fun distance(candidate: SourceCandidate): Int =
            if (candidate.quality <= playing.quality) playing.quality - candidate.quality else 100 + candidate.quality - playing.quality
        val ordered = kept.withIndex().sortedWith(
            compareBy<IndexedValue<SourceCandidate>> { kind(it.value).ordinal }
                .thenBy { if (kind(it.value) == AlternateSource.Kind.SAME_VERSION) 0 else distance(it.value) }
                .thenBy { it.index },
        ).map { AlternateSource(it.value.id, kind(it.value)) }
        return ordered.filter { it.id !in failing } + ordered.filter { it.id in failing }
    }
}

/**
 * The sources that failed lately, for one playlist on this device: for [FAILING_FOR] seconds they are asked about last
 * ([PlaybackAlternates]). Never synced, never a reason to switch or to hide a source. Times are seconds since 1970.
 */
class SourceMemory(entries: Map<String, Double> = emptyMap()) {
    private val failedAt = HashMap(entries)

    /** What is kept: each source and when it failed last. */
    val entries: Map<String, Double> get() = HashMap(failedAt)

    /** [id] gave up with the network up. */
    fun failed(id: String, now: Double) {
        failedAt[id] = now
    }

    /** [id] played well again. */
    fun recovered(id: String): Boolean = failedAt.remove(id) != null

    fun failing(now: Double): Set<String> {
        failedAt.entries.removeAll { now - it.value >= FAILING_FOR || it.value > now + 60 }
        return failedAt.keys.toSet()
    }

    companion object {
        const val FAILING_FOR = 30 * 60.0
    }
}
