package com.markedoe.ondo.data

import com.markedoe.ondo.core.library.CarouselMemory
import com.markedoe.ondo.core.library.CarouselRotation
import com.markedoe.ondo.core.library.CatalogueMatcher
import com.markedoe.ondo.core.library.FilmVersions
import com.markedoe.ondo.core.library.RecentReleases
import com.markedoe.ondo.core.library.SeriesVersions
import com.markedoe.ondo.core.library.TitleMetadata
import com.markedoe.ondo.core.library.TmdbRating
import com.markedoe.ondo.core.library.TrendingMatch
import com.markedoe.ondo.core.model.Episode
import com.markedoe.ondo.core.model.MediaDetails
import com.markedoe.ondo.core.model.Movie
import com.markedoe.ondo.core.model.PlaylistContent
import com.markedoe.ondo.core.model.Season
import com.markedoe.ondo.core.model.Series
import com.markedoe.ondo.core.model.SeriesDetails
import com.markedoe.ondo.ui.model.ShowcaseItem
import java.time.Instant
import java.time.ZoneId

/**
 * What the home screen and detail pages feature, as pure functions of the catalogue and the library
 * (the same rules as the iPhone app, see `AppModel+Showcase.swift`, except that More like this puts the closest
 * titles first and leaves out copies of the title: see [similarMovies]).
 */
class Showcase(
    private val content: PlaylistContent,
    private val library: LibraryState,
    private val playlistId: String,
    private val excludedCategoryIds: Set<String> = emptySet(),
    /** Finished movies stay out of the new titles and similar titles (they stay in My List); the carousel never has them ([watchedTitles]). */
    private val hideWatchedMovies: Boolean = false,
    /** Titles of the catalogue that are trending on TMDb (with the viewer's token), in TMDb's order. */
    private val trendingMatches: List<TrendingMatch> = emptyList(),
    /** What TMDb's voters said of the catalogue's titles, by [ShowcaseItem.key]: the carousel ranks by it. */
    private val votes: Map<String, TmdbRating> = emptyMap(),
    /** The versions of the catalogue's films: each film once in every list, finished when one of its versions is. */
    private val films: FilmVersions = FilmVersions.none(),
    /** Movies and series left out whatever their category: their own name carries a hidden language ("|PT| …"). */
    private val excludedMovieIds: Set<String> = emptySet(),
    private val excludedSeriesIds: Set<String> = emptySet(),
    /** What TMDb said of the catalogue's titles and the device kept, by [ShowcaseItem.key]: the carousel's release dates and backdrops. */
    private val kept: Map<String, TitleMetadata> = emptyMap(),
    /** The provider's release date of a title whose details are known (a movie's info, a series' latest episode). */
    private val providerRelease: (ShowcaseItem) -> String? = { null },
    /** Whether a title has a backdrop to show besides its poster (the provider's, TMDb's of this session). */
    private val hasBackdrop: (ShowcaseItem) -> Boolean = { false },
    /**
     * The keys ([ShowcaseItem.key]) of the titles watched, as their posters' check mark has them (`UiMappers.watchedKeys`):
     * never in the carousel, whatever Settings says. Titles only in progress are not in it.
     */
    private val watchedTitles: Set<String> = emptySet(),
    /** The versions of the catalogue's series: each series once in every list, as a film. */
    private val shows: SeriesVersions = SeriesVersions.NONE,
    /** A title's main genre ([com.markedoe.ondo.core.library.Genres]' key), when known: the carousel keeps two of one apart. */
    private val mainGenre: (ShowcaseItem) -> String? = { null },
    /** The titles whose details are known, by id: the only ones [providerRelease] can date. Null: any may be. */
    private val detailedMovies: Set<String>? = null,
    private val detailedSeries: Set<String>? = null,
) {
    /** [items] with each film once and each series once: the first of its versions stands for it. */
    private fun distinctItems(items: List<ShowcaseItem>): List<ShowcaseItem> = films.distinctItems(items, shows)

    private fun shown(movie: Movie) = movie.categoryId !in excludedCategoryIds && movie.id !in excludedMovieIds
    private fun shown(series: Series) = series.categoryId !in excludedCategoryIds && series.id !in excludedSeriesIds
    private val movies by lazy { content.movies.filter(::shown) }
    private val watchedMovies by lazy { if (hideWatchedMovies) films.expand(library.finishedMovies(playlistId)) else emptySet() }
    private val browsableMovies by lazy {
        if (!hideWatchedMovies) movies else watchedMovies.let { watched -> movies.filter { it.id !in watched } }
    }
    private val series by lazy { content.series.filter(::shown) }

    /**
     * The titles the library names (My List, the history), by id: the only ones looked for by id in these lists. Home is made
     * many times an evening: never a map of the whole catalogue for it.
     */
    private val named by lazy {
        val movies = HashSet<String>()
        val series = HashSet<String>()
        for (favorite in library.favorites) if (favorite.kind == ItemKind.MOVIE) movies += favorite.itemId else if (favorite.kind == ItemKind.SERIES) series += favorite.itemId
        for (entry in library.history) if (entry.kind == ItemKind.MOVIE) movies += entry.itemId else if (entry.kind == ItemKind.SERIES) series += entry.itemId
        movies to series
    }
    private val moviesById by lazy { shownById(content.movies, named.first, { it.id }, ::shown) }
    private val seriesById by lazy { shownById(content.series, named.second, { it.id }, ::shown) }

    /** Those of [list] of these [ids] that show; the last of an id listed twice. */
    private inline fun <T> shownById(list: List<T>, ids: Set<String>, id: (T) -> String, shown: (T) -> Boolean): Map<String, T> {
        val found = HashMap<String, T>()
        if (ids.isNotEmpty()) for (item in list) if (id(item) in ids && shown(item)) found[id(item)] = item
        return found
    }

    val hasVod: Boolean get() = content.movies.any(::shown) || content.series.any(::shown)

    /**
     * New movies: released this year or last year, by release year and not by the date the provider added
     * them (an old film added yesterday is not new). Newest first, then the latest additions, then the
     * best rated. Titles without a known year never appear.
     */
    fun newMovies(now: Long, limit: Int = 20): List<ShowcaseItem> {
        val window = releaseWindow(now)
        return NewTitles.movies(NewTitles.Key(content.movies, films, excludedCategoryIds, excludedMovieIds, watchedMovies, window, limit)) {
            val found = browsableMovies.filter { it.year?.let { year -> year in window } == true }.map { ShowcaseItem.MovieItem(it) }.sortedWith(newer)
            films.distinctItems(found).take(limit)
        }
    }

    /** New series, by the same rule as [newMovies]. */
    fun newSeries(now: Long, limit: Int = 20): List<ShowcaseItem> {
        val window = releaseWindow(now)
        return NewTitles.series(NewTitles.Key(content.series, shows, excludedCategoryIds, excludedSeriesIds, emptySet(), window, limit)) {
            shows.distinct(series.filter { it.year?.let { year -> year in window } == true }).map { ShowcaseItem.SeriesItem(it) }.sortedWith(newer).take(limit)
        }
    }

    /** New movies and series alternating (the carousel). */
    fun newReleases(now: Long, limit: Int = 20): List<ShowcaseItem> {
        val newMovies = newMovies(now, limit)
        val newSeries = newSeries(now, limit)
        val result = ArrayList<ShowcaseItem>()
        for (index in 0 until maxOf(newMovies.size, newSeries.size)) {
            if (result.size >= limit) break
            newMovies.getOrNull(index)?.let { result.add(it) }
            if (result.size < limit) newSeries.getOrNull(index)?.let { result.add(it) }
        }
        return result
    }

    /** This year and last year. */
    private fun releaseWindow(now: Long): IntRange {
        val thisYear = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).year
        return (thisYear - 1)..thisYear
    }

    private val newer = compareByDescending<ShowcaseItem> { it.year ?: 0 }
        .thenByDescending { it.addedAt ?: Long.MIN_VALUE }
        .thenByDescending { it.rating ?: 0.0 }
        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title }

    /** The trending titles to show: not in an excluded category, and not finished when Settings hides those. */
    fun trending(): List<ShowcaseItem> {
        val watched = watchedMovies
        val found = trendingMatches.mapNotNull { match ->
            when (match) {
                is TrendingMatch.MovieMatch -> match.movie.takeIf { shown(it) && it.id !in watched }?.let { ShowcaseItem.MovieItem(it) }
                is TrendingMatch.SeriesMatch -> match.series.takeIf { shown(it) }?.let { ShowcaseItem.SeriesItem(it) }
            }
        }.distinctBy { it.key }
        return distinctItems(found)
    }

    /** Movies and series of My List, most recently added first; a film once, whichever of its versions are kept. */
    fun myList(): List<ShowcaseItem> =
        library.favorites
            .filter { it.playlistId == playlistId && (it.kind == ItemKind.MOVIE || it.kind == ItemKind.SERIES) }
            .sortedByDescending { it.addedAt }
            .mapNotNull { item(it.kind, it.itemId) }
            .let { distinctItems(it) }

    /**
     * Continue watching: movies and episodes in progress, and a series whose last episode watched was finished goes on
     * with the next one ([nextEpisode], from its seasons in [details]: an entry at the start, or the next one's own
     * when it was started); a series watched to its last episode leaves. Without its seasons yet, the finished entry
     * stands for the series (its Play plays the next episode).
     *
     * Never a title [watched] (the keys of `UiMappers.watchedKeys`, as its poster's check mark has it): a film once one of
     * its versions is watched or marked so (another version left halfway included), a series once every episode known is,
     * whatever order they were watched or marked in (of its version watched last, for a series of several versions; an
     * episode left halfway in another version stays). Marked unwatched again, a version left halfway comes back with its
     * resume point (marking a title watched never erases another version's progress).
     */
    fun continueWatching(watched: Set<String>, details: (String) -> SeriesDetails? = { null }): List<WatchEntry> {
        // A series once, by the version watched last that still has a card (the history comes latest first), as its
        // card opens it: a version watched to its end leaves the place to one still in progress.
        val seenSeries = java.util.BitSet()
        // A film once too, by the version watched last, in whichever categories its versions are.
        val seenFilms = java.util.BitSet()
        return library.continueWatching(playlistId).mapNotNull { entry ->
            val card = card(entry, watched, details) ?: return@mapNotNull null
            if (entry.kind == ItemKind.SERIES && shows.isGrouped) {
                val group = shows.groupOf(entry.itemId)
                if (group >= 0) {
                    if (seenSeries[group]) return@mapNotNull null
                    seenSeries.set(group)
                }
            }
            if (entry.kind == ItemKind.MOVIE && films.isGrouped) {
                val group = films.groupOf(entry.itemId)
                if (group >= 0) {
                    if (seenFilms[group]) return@mapNotNull null
                    seenFilms.set(group)
                }
            }
            card
        }
    }

    /** [entry]'s card in Continue Watching ([continueWatching]), or null when it has none. */
    private fun card(entry: WatchEntry, watched: Set<String>, details: (String) -> SeriesDetails?): WatchEntry? {
        val key = if (entry.kind == ItemKind.MOVIE) "m-${entry.itemId}" else "s-${entry.itemId}"
        if (key in watched && entry.leavesOnceWatched) return null
        if (entry.kind != ItemKind.SERIES || !entry.isFinished) return entry
        val series = seriesById[entry.itemId] ?: return entry
        val seasons = details(series.id) ?: return entry
        val (episode, _) = nextEpisode(series, seasons) ?: return null
        if (episode.id == entry.episodeId) return null
        return progress(series, episode)?.takeIf { it.isResumable } ?: WatchEntry(
            playlistId, ItemKind.SERIES, series.id, episode.id, entry.title, "${episode.code} · ${episode.title}",
            episode.posterUrl ?: series.coverUrl, lastWatchedAt = entry.lastWatchedAt,
        )
    }

    /** A title of My List or of the history ([named]). */
    private fun item(kind: ItemKind, itemId: String): ShowcaseItem? = when (kind) {
        ItemKind.MOVIE -> moviesById[itemId]?.let { ShowcaseItem.MovieItem(it) }
        ItemKind.SERIES -> seriesById[itemId]?.let { ShowcaseItem.SeriesItem(it) }
        ItemKind.CHANNEL, ItemKind.PERSON -> null
    }

    /** The day of [now] (epoch ms) where the viewer is, as [RecentReleases] counts days. */
    private fun today(now: Long): Long = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay()

    /** The day the carousel counts a title's release from ([RecentReleases.releaseDay]): TMDb's, else the provider's full date. */
    fun releaseDay(item: ShowcaseItem): Long? = RecentReleases.releaseDay(kept[item.key]?.releaseDate, providerRelease(item))

    private fun hasArtwork(item: ShowcaseItem): Boolean =
        !item.posterUrl.isNullOrBlank() || !kept[item.key]?.backdropUrl.isNullOrBlank() || hasBackdrop(item)

    private val categoryOf: (ShowcaseItem) -> String = { item ->
        when (item) {
            is ShowcaseItem.MovieItem -> item.movie.categoryId
            is ShowcaseItem.SeriesItem -> item.series.categoryId
        }
    }

    /**
     * The movies and series whose release TMDb is asked about for the carousel ([RecentReleases.mayBeRecent]: released
     * this year or last year, or changed by the provider in the last [RecentReleases.WIDEST] days, as a series with a new
     * season), the latest changed first; the caller asks those it needs ([RecentReleases.needsAsking]), a bounded number.
     */
    fun releasesToAsk(now: Long): List<ShowcaseItem> {
        val today = today(now)
        val found = browsableMovies.filter { RecentReleases.mayBeRecent(it.year, it.addedAt, today) }.map { ShowcaseItem.MovieItem(it) } +
            series.filter { RecentReleases.mayBeRecent(it.year, it.addedAt, today) }.map { ShowcaseItem.SeriesItem(it) }
        // sortedByDescending is stable: titles without a date keep the playlist's order, after the others. A title listed
        // several times (once per new episode, under other categories) is asked once, by its latest entry.
        return distinctItems(found).sortedByDescending { it.addedAt ?: Long.MIN_VALUE }.distinctBy(::identity)
    }

    /**
     * The titles worth preparing ahead (Settings, "Prepare new titles"): the carousel's, the titles whose release the
     * carousel needs ([releasesToAsk]), the new movies and series and the trending ones, each once, up to [limit].
     * Without the carousel ([carousel] false: the viewer hid it), neither its titles nor those it needs are picked.
     */
    fun aheadTitles(now: Long, limit: Int, carousel: Boolean = true, day: CarouselDay = CarouselDay(now)): List<ShowcaseItem> =
        ((if (carousel) heroItems(day) + releasesToAsk(now).take(limit) else emptyList()) + newReleases(now, limit) + trending())
            .distinctBy { it.key }
            .take(limit)

    /** What a title is for the carousel, whatever the provider's entry ([RecentReleases.identity]). */
    private fun identity(item: ShowcaseItem): String = item.identity

    /** The titles that may show in the carousel on the day of [now] or the next one, read from the catalogue once. */
    private class CarouselPool(val today: Long, val candidates: List<RecentReleases.Candidate>, val byKey: Map<String, ShowcaseItem>)

    private var carouselPool: CarouselPool? = null

    private fun carouselPool(today: Long): CarouselPool {
        carouselPool?.takeIf { it.today == today }?.let { return it }
        val dated = HashMap<String, Long>()
        val shown = ArrayList<ShowcaseItem>()
        fun add(item: ShowcaseItem) {
            if (item.key in watchedTitles) return
            val day = releaseDay(item) ?: return
            dated[item.key] = day
            if (today - day in -1 until RecentReleases.WIDEST) shown += item
        }
        // Only the titles something dates: a card made for each title of a large catalogue, at each Home, is most of its cost.
        val datedMovies = HashSet<String>()
        val datedSeries = HashSet<String>()
        for ((key, title) in kept) {
            if (title.releaseDate == null) continue
            if (key.startsWith("m-")) datedMovies += key.substring(2) else if (key.startsWith("s-")) datedSeries += key.substring(2)
        }
        for (movie in content.movies) {
            if (movie.id !in datedMovies && detailedMovies?.contains(movie.id) == false) continue
            if (shown(movie) && movie.id !in watchedMovies) add(ShowcaseItem.MovieItem(movie))
        }
        for (show in content.series) {
            if (show.id !in datedSeries && detailedSeries?.contains(show.id) == false) continue
            if (shown(show)) add(ShowcaseItem.SeriesItem(show))
        }
        val inProgress = inProgress()
        val byKey = HashMap<String, ShowcaseItem>()
        // One card per title ([RecentReleases.identity]): a series listed once per new episode or under other categories.
        val candidates = distinctItems(shown)
            .map { item ->
                byKey[item.key] = item
                val rating = votes[item.key] ?: kept[item.key]?.rating
                val isSeries = item is ShowcaseItem.SeriesItem
                val released = dated[item.key]
                val identity = identity(item)
                RecentReleases.Candidate(
                    item.key, item.title, released, rating?.average, rating?.votes ?: 0, categoryOf(item), hasArtwork(item), identity, isSeries, mainGenre(item),
                    inProgress = inProgress[identity]?.let { CarouselRotation.leavesOutInProgress(isSeries, released, watched = today(it)) } == true,
                )
            }
        return CarouselPool(today, candidates, byKey).also { carouselPool = it }
    }

    /** What is in Continue Watching, in any of its versions ([RecentReleases.identity]), and when it was last watched. */
    private fun inProgress(): Map<String, Long> {
        val result = HashMap<String, Long>()
        for (entry in library.continueWatching(playlistId)) {
            val versions: List<ShowcaseItem> = when (entry.kind) {
                ItemKind.MOVIE -> moviesById[entry.itemId]?.let { movie -> (films.versions(movie) + movie).map { ShowcaseItem.MovieItem(it) } }
                ItemKind.SERIES -> seriesById[entry.itemId]?.let { show -> (shows.versions(show) + show).map { ShowcaseItem.SeriesItem(it) } }
                ItemKind.CHANNEL, ItemKind.PERSON -> null
            }.orEmpty()
            // The latest comes first.
            versions.forEach { result.putIfAbsent(identity(it), entry.lastWatchedAt) }
        }
        return result
    }

    /**
     * Up to [limit] titles for the carousel, by release date and not by the day the provider added them: of the movies
     * released in the last 90 days and the series with an episode in the last 30 ([RecentReleases]), the choice of the [day]
     * ([CarouselRotation.pick]: never listed first, another each day, a title seen on two days at rest); with no recent
     * release, none (the carousel hides). Only titles with artwork, never one of a hidden category, hidden by name, or
     * watched ([watchedTitles]: a movie, a series watched to its last episode; other titles take their place); one in
     * Continue Watching is not chosen, unless a new episode came out since; each film, and each series, once.
     */
    fun heroItems(day: CarouselDay, limit: Int = HERO_TITLES): List<ShowcaseItem> {
        val today = today(day.now)
        val pool = carouselPool(today)
        // Prepared the day before and on screen already: the day's, but for what the viewer started since.
        val planned = day.memory.planned(playlistId, today).ifEmpty {
            val started = if (day.ready.isEmpty()) emptySet() else pool.candidates.filter { it.inProgress }.mapTo(HashSet()) { it.identity }
            day.ready.filterNot { it in started }
        }
        return CarouselRotation.pick(pool.candidates, today, limit, day.profileId, day.memory, planned, day.lead, excludedCategoryIds)
            .mapNotNull { pool.byKey[it.id] }
    }

    fun heroItems(now: Long, limit: Int = HERO_TITLES): List<ShowcaseItem> = heroItems(CarouselDay(now), limit)

    /**
     * The carousel the day after [day]'s, [shown] being that day's: Home kept for the next start has it, and the first
     * start of the next day shows it at once ([CarouselDay.ready]).
     */
    fun nextHeroItems(day: CarouselDay, shown: List<ShowcaseItem>, limit: Int = HERO_TITLES): List<ShowcaseItem> {
        val today = today(day.now)
        val pool = carouselPool(today)
        val episodes = HashMap<String, Long>()
        for (item in shown) if (item is ShowcaseItem.SeriesItem) releaseDay(item)?.let { episodes[identity(item)] = it }
        val memory = day.memory.planning(playlistId, today, shown.map(::identity), episodes)
        return CarouselRotation.pick(pool.candidates, today + 1, limit, day.profileId, memory, hidden = excludedCategoryIds).mapNotNull { pool.byKey[it.id] }
    }

    /**
     * "More like this" for a movie: other movies of its category (the provider's grouping, often one language or one
     * genre; none when that category is excluded, such as a hidden adult one), never the movie itself or another copy
     * of it (another language or quality, see [CatalogueMatcher.isSameFilm]), each film once, finished ones left out
     * when Settings hides them. Best first: the most genres, director and actors shared with it (known from the pages
     * opened, [details]), then released in the same years, then the best rated, then in the playlist's order.
     */
    fun similarMovies(movie: Movie, limit: Int = 15, related: List<Movie> = emptyList(), details: (String) -> MediaDetails? = { null }): List<Movie> {
        if (!shown(movie)) return emptyList()
        // TMDb's recommendations the playlist has come first (from any category: TMDb chose them), then the closest of
        // the category (another one is often another language).
        val shown = browsableIds
        // Never another version of the film itself.
        val own = films.groupOf(movie)
        fun versionOfItself(other: Movie) = own >= 0 && films.isGrouped && films.groupOf(other) == own
        val pinned = films.distinct(related.filter { it.id in shown && it.id != movie.id && !versionOfItself(it) })
        val candidates = films.distinct(browsableMovies.filter { it.id != movie.id && it.categoryId == movie.categoryId && !versionOfItself(it) })
        val pinnedIds = pinned.mapTo(HashSet()) { it.id }
        val ranked = Similarity.rank(
            Similarity.Title(movie.name, movie.year, details(movie.id)),
            candidates.filter { it.id !in pinnedIds }.map { Similarity.Title(it.name, it.year, details(it.id), it.rating) to it },
            limit,
        ) { it.id }
        return pinnedFirst(movie.name, movie.year, pinned, ranked, limit, { it.id }) { it.name to it.year }
    }

    private val browsableIds by lazy { browsableMovies.mapTo(HashSet()) { it.id } }

    /**
     * The [pinned] titles first, in their order, then the [ranked] ones: never the title itself ([name], [year]) or
     * another copy of a title already listed (another language or quality).
     */
    private fun <T> pinnedFirst(name: String, year: Int?, pinned: List<T>, ranked: List<T>, limit: Int, id: (T) -> String, title: (T) -> Pair<String, Int?>): List<T> {
        if (pinned.isEmpty()) return ranked.take(limit)
        class Kept(val item: T, val key: String, val name: String, val year: Int?)
        fun sameFilm(a: Kept, b: Kept) = a.key.isNotEmpty() && a.key == b.key && CatalogueMatcher.isSameFilm(a.name, a.year, b.name, b.year)
        val own = Kept(pinned.first(), CatalogueMatcher.filmKey(name), name, year)
        val ids = HashSet<String>()
        val kept = ArrayList<Kept>()
        for (item in pinned + ranked) {
            if (kept.size >= limit) break
            if (!ids.add(id(item))) continue
            val (itemName, itemYear) = title(item)
            val candidate = Kept(item, CatalogueMatcher.filmKey(itemName), itemName, itemYear)
            if (sameFilm(own, candidate) || kept.any { sameFilm(it, candidate) }) continue
            kept += candidate
        }
        return kept.map { it.item }
    }

    private val shownSeriesIds by lazy { series.mapTo(HashSet()) { it.id } }

    /** "More like this" for a series, by the rules of [similarMovies]; a series list names its genre and cast itself. */
    fun similarSeries(item: Series, limit: Int = 15, related: List<Series> = emptyList(), details: (String) -> MediaDetails? = { null }): List<Series> {
        if (!shown(item)) return emptyList()
        fun title(series: Series): Similarity.Title {
            val info = details(series.id)
            return Similarity.Title(
                series.name, series.year,
                MediaDetails(
                    title = series.name,
                    genre = info?.genre ?: series.genre,
                    cast = info?.cast ?: series.cast,
                    director = info?.director ?: series.director,
                ),
                series.rating ?: info?.rating,
            )
        }
        // Never another version of the series itself; each series once.
        val own = shows.groupOf(item)
        fun versionOfItself(other: Series) = own >= 0 && shows.isGrouped && shows.groupOf(other) == own
        val pinned = shows.distinct(related.filter { it.id in shownSeriesIds && it.id != item.id && !versionOfItself(it) })
        val pinnedIds = pinned.mapTo(HashSet()) { it.id }
        val candidates = shows.distinct(series.filter { it.id != item.id && it.id !in pinnedIds && it.categoryId == item.categoryId && !versionOfItself(it) })
        val ranked = Similarity.rank(title(item), candidates.map { title(it) to it }, limit) { it.id }
        return pinnedFirst(item.name, item.year, pinned, ranked, limit, { it.id }) { it.name to it.year }
    }

    fun progress(series: Series, episode: Episode): WatchEntry? =
        library.progress(WatchEntry(playlistId, ItemKind.SERIES, series.id, episode.id, title = "", lastWatchedAt = 0).key)

    fun progress(movie: Movie): WatchEntry? =
        library.progress(WatchEntry(playlistId, ItemKind.MOVIE, movie.id, null, title = "", lastWatchedAt = 0).key)

    /** Episode to watch next: the one in progress, else the one after the last finished, else the first. */
    fun nextEpisode(series: Series, details: SeriesDetails): Pair<Episode, Season>? {
        var last: Triple<Episode, Season, WatchEntry>? = null
        for (season in details.seasons) {
            for (episode in season.episodes) {
                val entry = progress(series, episode) ?: continue
                if (last == null || entry.lastWatchedAt > last.third.lastWatchedAt) last = Triple(episode, season, entry)
            }
        }
        if (last == null) {
            val first = details.seasons.firstOrNull() ?: return null
            return first.episodes.firstOrNull()?.let { it to first }
        }
        val (episode, season, entry) = last
        if (entry.isFinished) {
            // An episode listed twice (the same address) is not the one after it.
            val index = season.episodes.indexOf(episode)
            season.episodes.drop(index + 1).firstOrNull { it.streamUrl != episode.streamUrl }?.let { return it to season }
            val seasonIndex = details.seasons.indexOf(season)
            details.seasons.getOrNull(seasonIndex + 1)?.let { next -> next.episodes.firstOrNull()?.let { return it to next } }
        }
        return episode to season
    }
}

/**
 * What a day's carousel goes by besides the catalogue: the day ([now], epoch ms), whose it is, what that profile saw of
 * it ([memory]) and, as it is first chosen, what is on screen already: the whole carousel prepared for that day
 * ([ready]), or the title the player was opened from the day before ([lead]), by their [identity].
 */
class CarouselDay(
    val now: Long,
    val profileId: String = "",
    val memory: CarouselMemory = CarouselMemory(),
    val lead: String? = null,
    val ready: List<String> = emptyList(),
)

/** What a title is for the carousel, whatever the provider's entry ([RecentReleases.identity]). */
val ShowcaseItem.identity: String get() = RecentReleases.identity(title, this is ShowcaseItem.SeriesItem, year)

/**
 * The new movies and the new series last worked out, one row of each: finding them sorts thousands of titles, and Home and the
 * tabs ask for the same ones each time the viewer's progress or a rating changes. Only for the very same lists and what is
 * left out of them.
 */
object NewTitles {
    internal class Key(
        internal val list: List<Any>,
        private val versions: Any,
        private val excludedCategories: Set<String>,
        private val excluded: Set<String>,
        private val watched: Set<String>,
        private val years: IntRange,
        val limit: Int,
    ) {
        fun sameAs(other: Key): Boolean = list === other.list && versions === other.versions && limit == other.limit && years == other.years &&
            excludedCategories == other.excludedCategories && excluded == other.excluded && watched == other.watched
    }

    private const val ROW = 20

    @Volatile private var movies: Pair<Key, List<ShowcaseItem>>? = null
    @Volatile private var series: Pair<Key, List<ShowcaseItem>>? = null

    /** How many times a row was worked out (the tests). */
    internal val made = java.util.concurrent.atomic.AtomicInteger()

    internal fun movies(key: Key, make: () -> List<ShowcaseItem>): List<ShowcaseItem> = row(movies, key, make) { movies = it }
    internal fun series(key: Key, make: () -> List<ShowcaseItem>): List<ShowcaseItem> = row(series, key, make) { series = it }

    private inline fun row(last: Pair<Key, List<ShowcaseItem>>?, key: Key, make: () -> List<ShowcaseItem>, keep: (Pair<Key, List<ShowcaseItem>>) -> Unit): List<ShowcaseItem> {
        // A whole grid's list is not kept.
        if (key.limit > ROW) return make()
        if (last != null && last.first.sameAs(key)) return last.second
        made.incrementAndGet()
        return make().also { keep(key to it) }
    }

    /** As [com.markedoe.ondo.ui.CatalogueTitles.keepOnly]. */
    fun keepOnly(content: PlaylistContent) {
        if (movies?.first?.list !== content.movies) movies = null
        if (series?.first?.list !== content.series) series = null
    }

    fun forget() {
        movies = null
        series = null
    }
}

/** How many titles the carousel shows at most. */
const val HERO_TITLES = 15

/**
 * Whether this entry's card leaves Continue Watching, Home kept for the next start included, once its title is watched
 * (`UiMappers.watchedKeys`). Not an episode left halfway, proof its version is not watched: its card stays though
 * another version of the series, watched later to its end, gives the series its check mark.
 */
internal val WatchEntry.leavesOnceWatched: Boolean get() = kind != ItemKind.SERIES || isFinished
