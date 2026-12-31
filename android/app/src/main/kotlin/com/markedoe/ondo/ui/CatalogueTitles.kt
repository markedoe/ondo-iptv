package com.markedoe.ondo.ui

import com.markedoe.ondo.core.library.FilmVersions
import com.markedoe.ondo.core.library.SeriesVersions
import com.markedoe.ondo.core.library.TitleKeys
import com.markedoe.ondo.core.model.Movie
import com.markedoe.ondo.core.model.Series
import com.markedoe.ondo.data.TitleFiles
import com.markedoe.ondo.diagnostics.Diag
import java.util.concurrent.atomic.AtomicInteger

/**
 * What is read of a catalogue's titles, once for everything that needs it: their versions, and the numbers the awards and
 * TMDb's titles find them by. Made for a list of movies or series, and kept for it as long as it is the one in use: a refresh
 * that changes the channels only keeps the movies' ([com.markedoe.ondo.core.library.Unchanged]). Taken from [files] when the
 * catalogue is the one they hold; else only the names that were not in it are read.
 */
object CatalogueTitles {
    class Entry<T, V> internal constructor(internal val list: List<T>, val versions: V, val matches: LongArray)

    /** Where it is kept between two starts; set by the application. Null: nowhere (the tests). */
    @Volatile var files: TitleFiles? = null

    /** How many lists were grouped, and how many came from [files] ready made. */
    internal val filmGroupings = AtomicInteger()
    internal val filmGroupingsRestored = AtomicInteger()
    internal val seriesGroupings = AtomicInteger()
    internal val seriesGroupingsRestored = AtomicInteger()

    private val films = Holder<Movie, FilmVersions>()
    private val shows = Holder<Series, SeriesVersions>()

    /** One list's findings: whoever asks while they are being made waits for them, rather than making them again. */
    private class Holder<T, V> {
        @Volatile private var entry: Entry<T, V>? = null
        private val lock = Any()

        fun ready(list: List<T>): Entry<T, V>? = entry?.takeIf { it.list === list }

        fun get(list: List<T>, make: () -> Entry<T, V>): Entry<T, V> {
            ready(list)?.let { return it }
            return synchronized(lock) {
                ready(list) ?: run {
                    // The list before is let go first: a TV's memory does not hold two catalogues' titles.
                    entry = null
                    make().also { entry = it }
                }
            }
        }

        fun keepOnly(list: List<T>) {
            entry?.let { if (it.list !== list) entry = null }
        }

        fun forget() {
            entry = null
        }
    }

    fun filmsIfReady(movies: List<Movie>): FilmVersions? = films.ready(movies)?.versions
    fun showsIfReady(series: List<Series>): SeriesVersions? = shows.ready(series)?.versions

    /** [checkActive] throws to stop the work (the player opens); the next to ask makes it again. */
    fun films(movies: List<Movie>, checkActive: () -> Unit = {}): Entry<Movie, FilmVersions> = films.get(movies) {
        made(
            TitleFiles.Kind.MOVIES, movies, "filmGroups", filmGroupings, filmGroupingsRestored, checkActive,
            digest = { TitleFiles.digest(movies.size) { row -> movies[row].let { text(it.id); text(it.name); number(it.year); number(it.tmdbId) } } },
            name = { movies[it].name },
            restored = { FilmVersions.restored(movies, it) },
            grouped = { FilmVersions.of(movies, titleKeys = it) },
            groups = { it.groups() },
        )
    }

    fun shows(series: List<Series>, checkActive: () -> Unit = {}): Entry<Series, SeriesVersions> = shows.get(series) {
        made(
            TitleFiles.Kind.SERIES, series, "seriesGroups", seriesGroupings, seriesGroupingsRestored, checkActive,
            digest = {
                TitleFiles.digest(series.size) { row ->
                    series[row].let { text(it.id); text(it.name); number(it.year); number(it.tmdbId) }
                }
            },
            name = { series[it].name },
            restored = { SeriesVersions.restored(series, it) },
            grouped = { SeriesVersions.of(series, titleKeys = it) },
            groups = { it.groups() },
        )
    }

    private fun <T, V> made(
        kind: TitleFiles.Kind,
        list: List<T>,
        said: String,
        groupings: AtomicInteger,
        restorings: AtomicInteger,
        checkActive: () -> Unit,
        digest: () -> Long,
        name: (Int) -> String,
        restored: (IntArray) -> V?,
        grouped: (Array<String>) -> V,
        groups: (V) -> IntArray?,
    ): Entry<T, V> {
        if (list.isEmpty()) return Entry(list, grouped(emptyArray()), LongArray(0))
        val started = System.nanoTime()
        val files = files
        val ticket = files?.ticket() ?: 0
        val sum = if (files == null) 0L else digest()
        files?.read(kind, list.size, sum)?.let { found ->
            restored(found.groups)?.let { versions ->
                restorings.incrementAndGet()
                Diag.built(said + "Kept", started, atLaunch = true)
                return Entry(list, versions, found.matches)
            }
        }
        checkActive()
        val keys = TitleKeys.of(list.size, files?.known(kind)) { row ->
            if (row and CHECK_EVERY == 0) checkActive()
            name(row)
        }
        checkActive()
        groupings.incrementAndGet()
        val versions = grouped(keys.films)
        val numbers = groups(versions)
        if (files != null && numbers != null) files.write(kind, sum, numbers, keys, ticket, name)
        Diag.built(said, started, atLaunch = true)
        return Entry(list, versions, keys.matches)
    }

    /** What was found in other lists goes: they left the screen, and a TV's memory does not hold two catalogues. */
    fun keepOnly(movies: List<Movie>, series: List<Series>) {
        films.keepOnly(movies)
        shows.keepOnly(series)
    }

    fun forget() {
        films.forget()
        shows.forget()
    }

    private const val CHECK_EVERY = 255
}
