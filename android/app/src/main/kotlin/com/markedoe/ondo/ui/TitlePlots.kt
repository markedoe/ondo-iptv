package com.markedoe.ondo.ui

import com.markedoe.ondo.core.library.ShownPlot
import com.markedoe.ondo.core.library.SteadyPlot
import com.markedoe.ondo.core.library.TitleOverview
import com.markedoe.ondo.core.library.TmdbLanguage
import com.markedoe.ondo.core.model.Movie
import com.markedoe.ondo.data.OndoState
import com.markedoe.ondo.ui.model.ShowcaseItem
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * What the titles of one screen are about, as it shows it: TMDb's overview in the app's language, else the provider's
 * text, else TMDb's English one ([ShownPlot.of]). Every screen that says what a title is about asks it here: a title's
 * page, a TV's header, Home's carousel. One for each time the screen opens: a text shown stays while it is read
 * ([SteadyPlot]). [kept]: the overview the device kept of a title, read as the screen is worked out, off the main thread.
 */
class TitlePlots(private val kept: (OndoState, ShowcaseItem) -> TitleOverview? = { _, _ -> null }) {
    private val shown = ConcurrentHashMap<String, SteadyPlot>()

    /** The text to show of [item] now; the provider's is [told]'s, the version of a film its page tells of. */
    fun of(state: OndoState, item: ShowcaseItem, locale: Locale, told: Movie? = null): String? =
        // Another playlist's title can have the same key; the text in another language is another text.
        shown.getOrPut("${state.activePlaylistId}|${locale.toLanguageTag()}|${item.key}") { SteadyPlot() }.next(best(state, item, locale, told))

    /** The best text known of [item], whatever the screen shows now. */
    fun best(state: OndoState, item: ShowcaseItem, locale: Locale, told: Movie? = null): ShownPlot? {
        val (details, listed) = when (item) {
            is ShowcaseItem.MovieItem -> (told ?: item.movie).let { state.movieDetails[it.id] to it.plot }
            is ShowcaseItem.SeriesItem -> state.seriesDetails[item.series.id]?.info to item.series.plot
        }
        val language = TmdbLanguage.of(locale.toLanguageTag())
        val overview = state.tmdbOverviews[item.key]?.takeIf { it.language == language } ?: kept(state, item)?.takeIf { it.language == language }
        return ShownPlot.of(details?.plot?.takeIf { it.isNotBlank() } ?: listed, overview)
    }
}
