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
 * the codes of the languages that have no chip ([CategoryTags], [ofCode]). The same as the Swift `VersionLanguages`.
 */
object VersionLanguages {
    /** Sound in the viewer's language. */
    const val SPOKEN = 0
    /** Several sounds of which none is named: most likely the viewer's among them. */
    const val SEVERAL = 1
    /** Subtitles in the viewer's subtitle language. */
    const val SUBTITLED = 2
    /** Subtitles in the viewer's sound language, another subtitle language being set. */
    const val READABLE = 3
    /** Nothing says its language, or it has several sounds and another language is named. */
    const val UNKNOWN = 4
    /** Subtitles in the viewer's sound language, with subtitles off: a sound known not to be the viewer's. */
    const val UNWANTED = 5
    /** The original language, or subtitles in another or an unknown one. */
    const val ORIGINAL = 6
    /** Another sound, in the language of the viewer's subtitles. */
    const val FAMILIAR = 7
    /** Sound in another language. */
    const val FOREIGN = 8

    /** Whether a version of this rank is described in the viewer's language: its sound, or its subtitles. */
    internal fun isReadable(rank: Int): Boolean = rank != UNKNOWN && rank <= UNWANTED

    /** The language of a version's sound named by each tag. */
    val OF_TAG: Map<VersionTag, String> = mapOf(
        VersionTag.VF to "fr", VersionTag.VFF to "fr", VersionTag.VFQ to "fr", VersionTag.VFI to "fr", VersionTag.ENGLISH to "en",
        VersionTag.SPANISH to "es", VersionTag.GERMAN to "de", VersionTag.ITALIAN to "it", VersionTag.PORTUGUESE to "pt",
        VersionTag.ARABIC to "ar",
    )

    /**
     * The codes providers start or end a name or a category with, by language: an ISO code of the language, or of a country
     * that speaks it. Its own table, not [PlotLanguage.TABLE], which decides what hiding a tag hides. Left out: countries
     * of several languages (BE, CH, CA) and codes that are also names (BEN, DAN, MAR). The same as the Swift one.
     */
    private const val CODES = """
            fr|FR FRA FRE VF VFF VFQ QC
            en|EN ENG UK US USA GB AU NZ IE
            es|ES ESP SPA LAT LATINO LATAM MX CAST
            pt|PT POR BR PTBR PT-BR
            de|DE GER DEU AT
            it|IT ITA
            nl|NL NLD DUT
            ar|AR ARA ARAB KSA EG
            hi|HI IN HIN
            zh|ZH CN CHI CHN TW HK
            ja|JA JP JPN JAP
            ko|KO KR KOR
            ru|RU RUS
            tr|TR TUR
            pl|PL POL
            sv|SV SE SWE
            no|NO NOR
            da|DA DK DNK
            fi|FI FIN
            el|EL GR GRE GRC
            ro|RO ROM ROU RUM
            hu|HU HUN
            cs|CS CZ CZE
            sk|SK SVK
            sl|SL SI SLO
            uk|UA UKR
            bg|BG BUL
            hr|HR HRV CRO
            sr|SR RS SRB
            bs|BS BA BIH
            mk|MK MKD
            sq|SQ AL ALB
            he|HE IL HEB ISR
            fa|FA IR IRN PER
            ku|KU KUR KRD
            th|TH THA
            vi|VI VN VIE
            id|ID IDN
            ms|MS MY
            tl|TL PH
            ur|UR PK URD
            bn|BN BD
            ta|TA TAM
            te|TE TEL
            lt|LT LTU
            lv|LV LVA
            et|ET EE EST
            is|IS ISL
            hy|HY ARM
            ka|KA GEO
            az|AZ AZE
    """

    /** What a code says in several languages: the countries of former Yugoslavia. */
    private val YUGOSLAV = listOf("sr", "hr", "bs")

    private val OF_CODE: Map<String, List<String>> = buildMap {
        for (line in CODES.lines()) {
            val (language, codes) = line.trim().split('|').takeIf { it.size == 2 } ?: continue
            for (code in codes.split(' ')) put(code, listOf(language))
        }
        for (code in listOf("EX-YU", "EXYU", "YU")) put(code, YUGOSLAV)
    }

    /** The languages a provider's code names ("RU": "ru", "EX-YU": three), none for a label ("VIP"). */
    fun ofCode(code: String): List<String> = OF_CODE[code].orEmpty()

    /**
     * The rank of a version, the best first. [name] and [category]: the chip tags of each alone; [codes] and
     * [categoryCodes]: the languages of the codes its name and its category start or end with.
     */
    internal fun rank(
        name: List<VersionTag>, category: List<VersionTag>, codes: List<String>, categoryCodes: List<String>,
        specs: StreamSpecs?, viewer: ViewerLanguage,
    ): Int {
        // A category of several kinds ("VF & VOSTFR") says nothing of the subtitles of a version whose name gives its language.
        val said = codes.isNotEmpty() || name.any { it != VersionTag.MULTI && (it.aspect == VersionAspect.LANGUAGE || it.aspect == VersionAspect.SUBTITLES) }
        val subtitleTags = if (said) name else name + category
        val french = VersionTag.VOSTFR in subtitleTags
        val subtitled = french || VersionTag.VOST in subtitleTags
        val subtitles = HashSet<String>()
        if (french) subtitles.add("fr")
        // "NL - Sandstorm VOST": the code is the subtitles' language.
        else if (subtitled) subtitles.addAll(codes.ifEmpty { categoryCodes })
        // "FR - Sandstorm VOSTFR" has no French sound; "EN - Sandstorm VOSTFR" has an English one. Without a code its sound
        // is unknown: it counts by its subtitles alone.
        fun sounds(codes: List<String>) = if (french) codes - "fr" else if (subtitled) emptyList() else codes
        // What the name says of its sound goes before its category: "EN - Sandstorm" filed in "FR | Drama".
        val spoken = (name.mapNotNull { OF_TAG[it] } + sounds(codes))
            .ifEmpty { category.filterNot { subtitled && it == VersionTag.VF }.mapNotNull { OF_TAG[it] } + sounds(categoryCodes) }
        fun read(languages: Collection<String>): Int? = when {
            viewer.subtitles != null && viewer.subtitles in languages -> SUBTITLED
            viewer.audio !in languages -> null
            else -> if (viewer.subtitles == null) UNWANTED else READABLE
        }
        fun heard(languages: Collection<String>) = if (viewer.subtitles != null && viewer.subtitles in languages) FAMILIAR else FOREIGN
        val several = VersionTag.MULTI in name || VersionTag.MULTI in category
        val measured = specs?.audioLanguages.orEmpty()
        if (viewer.audio in measured) return SPOKEN
        if (measured.isNotEmpty() && UNDETERMINED !in measured) return read(subtitles + specs?.subtitleLanguages.orEmpty()) ?: heard(measured)
        if (viewer.audio in spoken) return SPOKEN
        // Several sounds, none named; French subtitles beside them point to the French viewer's.
        if (several && spoken.isEmpty()) return if (viewer.audio in subtitles) SPOKEN else SEVERAL
        val readable = read(subtitles)
        return when {
            several -> minOf(readable ?: UNKNOWN, UNKNOWN)
            readable != null -> readable
            spoken.isNotEmpty() -> heard(spoken)
            subtitled || VersionTag.VO in name || VersionTag.VO in category -> ORIGINAL
            else -> UNKNOWN
        }
    }

    /** A track whose language its stream does not say, in [StreamSpecs.audioLanguages]. */
    const val UNDETERMINED = "und"

    /** The languages of a stream's tracks as [StreamSpecs] keeps them: each once, [UNDETERMINED] for the others; null for no track. */
    fun measured(tracks: List<String?>): List<String>? =
        tracks.map { TrackMemory.language(it) ?: UNDETERMINED }.distinct().sorted().takeIf { it.isNotEmpty() }
}
