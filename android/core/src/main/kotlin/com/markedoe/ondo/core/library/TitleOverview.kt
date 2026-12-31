package com.markedoe.ondo.core.library

/**
 * The language TMDb is asked in for a viewer's: the app speaks Brazilian Portuguese and Simplified Chinese ("pt-BR",
 * "zh-CN"); a script ("zh-Hans-CN") is not TMDb's to know, nor most countries of a language ("fr-CH").
 */
object TmdbLanguage {
    /** The countries TMDb has texts of its own for, by language; the first one stands for the others. */
    private val regions = mapOf(
        "en" to listOf("US", "AU", "CA", "GB", "IE", "NZ"),
        "fr" to listOf("FR", "CA"),
        "es" to listOf("ES", "MX"),
        "pt" to listOf("BR"),
        "zh" to listOf("CN"),
        "ar" to listOf("SA", "AE"),
        "hi" to listOf("IN"),
    )

    /** "fr-FR" for "fr", "fr-FR" or "fr-CH"; "pt-BR" for "pt-PT"; "zh-CN" for "zh-Hans-FR"; "de-DE" as it is. */
    fun of(tag: String): String {
        val parts = tag.split('-', '_').filter { it.isNotEmpty() }
        val language = parts.firstOrNull()?.lowercase()?.takeIf { it.length in 2..3 && it != "und" } ?: return "en-US"
        // After the language: a script of four letters, then the country, two letters (or a part of the world, three digits).
        val region = parts.drop(1).firstOrNull { it.length == 2 }?.uppercase()
        val known = regions[language] ?: return if (region == null) language else "$language-$region"
        // Spanish outside Spain is Latin America's, which TMDb has as Mexico's.
        val spoken = if (language == "es" && parts.size > 1 && region != "ES" && known.none { it == region }) "MX" else region
        return "$language-" + (spoken?.takeIf { it in known } ?: known.first())
    }
}

/**
 * What TMDb says a movie or a series is about, for a viewer reading [language] ([TmdbLanguage]): its [text] in that
 * language; or, [english], TMDb's English one because it has none in it; or empty, it has neither. Kept as asked, so that
 * a title without one is not asked again.
 */
data class TitleOverview(val language: String, val text: String, val english: Boolean = false) {
    companion object {
        /**
         * The text to keep among TMDb's [translations] of a title ("fr-FR" to its text): the viewer's own, else the same
         * language's from another country (not Traditional Chinese for Simplified), else the English one.
         */
        fun of(language: String, translations: List<Pair<String, String>>): TitleOverview {
            val written = translations.filter { it.second.isNotBlank() }
            val spoken = language.substringBefore('-')
            val own = written.firstOrNull { it.first == language }
                ?: written.firstOrNull { it.first.substringBefore('-') == spoken && it.first !in TRADITIONAL }
            if (own != null) return TitleOverview(language, own.second.trim())
            val english = written.firstOrNull { it.first == "en-US" } ?: written.firstOrNull { it.first.substringBefore('-') == "en" }
            return TitleOverview(language, english?.second?.trim().orEmpty(), english = english != null)
        }

        private val TRADITIONAL = setOf("zh-TW", "zh-HK")
    }
}

/** What a title is about, as a page shows it, and whose text it is. */
data class ShownPlot(val text: String, val source: Source) {
    /** Whose text it is, the one preferred last. */
    enum class Source { TMDB_ENGLISH, PROVIDER, TMDB }

    companion object {
        /** TMDb's text in the viewer's language, else the [provider]'s, else TMDb's English one; null: none. */
        fun of(provider: String?, tmdb: TitleOverview?): ShownPlot? {
            val own = provider?.trim()?.takeIf { it.isNotEmpty() }
            val text = tmdb?.text?.takeIf { it.isNotBlank() }
            return when {
                text != null && tmdb?.english == false -> ShownPlot(text, Source.TMDB)
                own != null -> ShownPlot(own, Source.PROVIDER)
                text != null -> ShownPlot(text, Source.TMDB_ENGLISH)
                else -> null
            }
        }
    }
}

/**
 * The text a page shows while it is open: it gives way to a better one ([ShownPlot.Source]) once at most, and only in the
 * moment after it showed ([CHANGES_FOR_MS]), never while it is being read. The better one shows the next time.
 */
class SteadyPlot(private val clock: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private var shown: ShownPlot? = null
    private var shownAt = 0L
    private var changed = false

    /** The text to show now that [plot] is the best one known. */
    @Synchronized
    fun next(plot: ShownPlot?): String? {
        val current = shown
        when {
            plot == null -> Unit
            current == null -> {
                shown = plot
                shownAt = clock()
            }
            plot.source <= current.source -> Unit
            // The same words: whoever they are from, nothing changes on screen.
            plot.text == current.text -> shown = plot
            !changed && clock() - shownAt < CHANGES_FOR_MS -> {
                shown = plot
                changed = true
            }
        }
        return shown?.text
    }

    companion object {
        /** How long a text that just showed may still give way: about what a page takes to open and TMDb to answer. */
        const val CHANGES_FOR_MS = 2_000L
    }
}
