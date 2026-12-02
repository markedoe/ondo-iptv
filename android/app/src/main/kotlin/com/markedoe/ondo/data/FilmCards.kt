package com.markedoe.ondo.data

import com.markedoe.ondo.core.library.FilmVersions
import com.markedoe.ondo.core.library.SeriesVersions
import com.markedoe.ondo.core.model.Movie
import com.markedoe.ondo.core.model.Series
import com.markedoe.ondo.ui.model.ShowcaseItem
import java.util.Collections
import java.util.IdentityHashMap

/**
 * [items] with each film once ([FilmVersions.distinct]) and each series once ([SeriesVersions.distinct]): the first of
 * its versions stands for it. Unchanged when nothing is grouped.
 */
fun FilmVersions.distinctItems(items: List<ShowcaseItem>, shows: SeriesVersions = SeriesVersions.NONE): List<ShowcaseItem> {
    if (items.size < 2 || (!isGrouped && !shows.isGrouped)) return items
    val movies = if (isGrouped) items.mapNotNull { (it as? ShowcaseItem.MovieItem)?.movie } else emptyList()
    val keptMovies = distinct(movies)
    val series = if (shows.isGrouped) items.mapNotNull { (it as? ShowcaseItem.SeriesItem)?.series } else emptyList()
    val keptSeries = shows.distinct(series)
    if (keptMovies.size == movies.size && keptSeries.size == series.size) return items
    val shownMovies: MutableSet<Movie> = Collections.newSetFromMap(IdentityHashMap())
    shownMovies.addAll(keptMovies)
    val shownSeries: MutableSet<Series> = Collections.newSetFromMap(IdentityHashMap())
    shownSeries.addAll(keptSeries)
    return items.filter { item ->
        when (item) {
            is ShowcaseItem.MovieItem -> !isGrouped || item.movie in shownMovies
            is ShowcaseItem.SeriesItem -> !shows.isGrouped || item.series in shownSeries
        }
    }
}

/** [items] with each series once ([SeriesVersions.distinct]); films stay as they are. */
fun SeriesVersions.distinctItems(items: List<ShowcaseItem>): List<ShowcaseItem> = FilmVersions.NONE.distinctItems(items, this)
