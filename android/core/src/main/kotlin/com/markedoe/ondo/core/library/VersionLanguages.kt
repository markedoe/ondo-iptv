package com.markedoe.ondo.core.library

import com.markedoe.ondo.core.model.StreamSpecs
import com.markedoe.ondo.core.playback.TitleTracks
import com.markedoe.ondo.core.playback.TrackDefaults
import com.markedoe.ondo.core.playback.TrackMemory

/** The languages of a viewer, as codes ("fr"): of the sound, and of the subtitles wanted when it has none (null: off). */
data class ViewerLanguage(val audio: String, val subtitles: String? = null) {
    companion object {
        /**
         * Part by part: what the viewer chose for the title ([memory]), else the profile's [defaults] (Settings, Player),
         * else, for the sound, the [app]'s language ("Automatic"). Null without any sound language.
         */
        fun of(defaults: TrackDefaults?, app: String?, memory: TitleTracks? = null): ViewerLanguage? {
            val audio = TrackMemory.language(memory?.audio?.language) ?: TrackMemory.language(defaults?.audio) ?: TrackMemory.language(app)
            return audio?.let { ViewerLanguage(it, TrackMemory.subtitleLanguages(memory, defaults).firstOrNull()) }
        }
    }
}

/**
 * How well a viewer understands a version (docs/VERSIONS.md, "The version shown first"): what the player measured of its
 * tracks, else the tags of its name, else those of its category. The tags are the chips' ([FilmVersions.labelTags]), with
 * the codes of the languages that have no chip ([CategoryTags], [PlotLanguage]). The same as the Swift `VersionLanguages`.
 */
object VersionLanguages {
    /** Sound in the viewer's language, or several sounds of which none is named. */
    const val SPOKEN = 0
    /** Subtitles in the viewer's subtitle language. */
    const val SUBTITLED = 1
    /** Subtitles in the viewer's sound language. */
    const val READABLE = 2
    /** Nothing says its language, or it has several sounds and another language is named. */
    const val UNKNOWN = 3
    /** The original language, or subtitles in another or an unknown one. */
    const val ORIGINAL = 4
    /** Another sound, in the language of the viewer's subtitles. */
    const val FAMILIAR = 5
    /** Sound in another language. */
    const val FOREIGN = 6

    /** The language of a version's sound named by each tag. */
    val OF_TAG: Map<VersionTag, String> = mapOf(
        VersionTag.VF to "fr", VersionTag.VFF to "fr", VersionTag.VFQ to "fr", VersionTag.VFI to "fr", VersionTag.ENGLISH to "en",
        VersionTag.SPANISH to "es", VersionTag.GERMAN to "de", VersionTag.ITALIAN to "it", VersionTag.PORTUGUESE to "pt",
        VersionTag.ARABIC to "ar",
    )

    /**
     * The rank of a version, the best first. [name] and [category]: the chip tags of each alone; [both]: of the two
     * together; [codes] and [categoryCode]: the languages of the codes its name and its category start or end with.
     */
    internal fun rank(
        name: List<VersionTag>, category: List<VersionTag>, both: List<VersionTag>,
        codes: List<String>, categoryCode: String?, specs: StreamSpecs?, viewer: ViewerLanguage,
    ): Int {
        val french = VersionTag.VOSTFR in both
        val subtitled = french || VersionTag.VOST in both
        val subtitles = HashSet<String>()
        if (french) subtitles.add("fr")
        // "NL - Sandstorm VOST": the code is the subtitles' language.
        else if (subtitled) subtitles.addAll(codes.ifEmpty { listOfNotNull(categoryCode) })
        // "FR - Sandstorm VOSTFR" has no French sound; "EN - Sandstorm VOSTFR" has an English one. Without a code its sound
        // is unknown: it counts by its subtitles alone.
        fun sounds(codes: List<String>) = if (french) codes - "fr" else if (subtitled) emptyList() else codes
        // What the name says of its sound goes before its category: "EN - Sandstorm" filed in "FR | Drama".
        val named = name.filter { it in both }.mapNotNull { OF_TAG[it] } + sounds(codes)
        val spoken = named.ifEmpty { category.filter { it in both }.mapNotNull { OF_TAG[it] } + sounds(listOfNotNull(categoryCode)) }
        fun read(languages: Collection<String>): Int? = when {
            viewer.subtitles != null && viewer.subtitles in languages -> SUBTITLED
            viewer.audio in languages -> READABLE
            else -> null
        }
        fun heard(languages: Collection<String>) = if (viewer.subtitles != null && viewer.subtitles in languages) FAMILIAR else FOREIGN
        val several = VersionTag.MULTI in both
        val measured = specs?.audioLanguages.orEmpty()
        if (viewer.audio in measured) return SPOKEN
        if (measured.isNotEmpty() && UNDETERMINED !in measured) return read(subtitles + specs?.subtitleLanguages.orEmpty()) ?: heard(measured)
        if (viewer.audio in spoken || several && spoken.isEmpty()) return SPOKEN
        return read(subtitles) ?: when {
            several -> UNKNOWN
            spoken.isNotEmpty() -> heard(spoken)
            subtitled || VersionTag.VO in both -> ORIGINAL
            else -> UNKNOWN
        }
    }

    /** A track whose language its stream does not say, in [StreamSpecs.audioLanguages]. */
    const val UNDETERMINED = "und"

    /** The languages of a stream's tracks as [StreamSpecs] keeps them: each once, [UNDETERMINED] for the others; null for no track. */
    fun measured(tracks: List<String?>): List<String>? =
        tracks.map { TrackMemory.language(it) ?: UNDETERMINED }.distinct().sorted().takeIf { it.isNotEmpty() }
}
