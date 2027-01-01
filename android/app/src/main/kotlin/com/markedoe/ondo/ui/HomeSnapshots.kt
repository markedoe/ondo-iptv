package com.markedoe.ondo.ui

import com.markedoe.ondo.core.library.CarouselRotation
import com.markedoe.ondo.core.library.RecentReleases
import com.markedoe.ondo.core.library.RowOrder
import com.markedoe.ondo.data.HomeSnapshot
import com.markedoe.ondo.data.ItemKind
import com.markedoe.ondo.data.OndoState
import com.markedoe.ondo.data.WatchEntry
import com.markedoe.ondo.data.WatchedTitles
import com.markedoe.ondo.data.leavesOnceWatched
import com.markedoe.ondo.ui.components.HeroPage
import com.markedoe.ondo.ui.model.ChannelRow
import com.markedoe.ondo.ui.model.ResumeItem
import com.markedoe.ondo.ui.model.ShowcaseItem
import com.markedoe.ondo.ui.screens.HomeUiState
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId

/**
 * Home kept for the next start ([HomeSnapshot]): made from a Home worked out with its catalogue and its carousel, shown
 * at a cold start while the catalogue is read, only when it is the same playlist, the same profile and nothing else Home
 * is made of changed since ([fingerprint]): another playlist or profile, hidden categories, languages or words, the
 * rows' order, a setting or the app's language leave it unused. Kept with or without a carousel (a playlist whose titles
 * have no recent release date has none), and shown on a later day too: Home never starts on a wheel once it was drawn. The profile's own lists are checked as it is shown
 * ([home]): only what its history and My List still hold shows, so what was watched or changed since Home was kept
 * (in the player, on a title's page) never brings back what is gone, and nothing of another profile ever shows.
 */
object HomeSnapshots {
    /**
     * [scores]: TMDb's score of Home's titles ([keys]), formatted (`UiMappers.posterScores`), kept with it, as is the next
     * day's carousel ([nextHero]). [heroAt]: the time of its carousel's day.
     */
    fun of(home: HomeUiState, state: OndoState, labels: Labels, scores: Map<String, String> = emptyMap(), nextHero: List<HeroPage> = emptyList(), heroAt: Long = home.now): HomeSnapshot? {
        val playlistId = state.activePlaylistId ?: return null
        // Each card's entry of the history: the latest of its title, as Continue watching takes them.
        val entries = state.library.continueWatching(playlistId).associateBy { "${it.kind}|${it.itemId}" }
        return HomeSnapshot(
            playlistId = playlistId,
            profileId = state.activeProfile.id,
            fingerprint = fingerprint(state, labels),
            fetchedAt = state.content.fetchedAt,
            day = SelectionRows.day(heroAt),
            playlistName = home.playlistName,
            hero = home.hero.map { hero(it, state) },
            nextHero = nextHero.map { hero(it, state) },
            continueWatching = home.continueWatching.mapNotNull { card ->
                val entry = WatchEntry.ofKey(card.key)?.let { entries["${it.kind}|${it.itemId}"] } ?: return@mapNotNull null
                HomeSnapshot.Resume(
                    card.key, card.title, card.subtitle, card.imageUrl, card.progress, card.minutesLeft, card.isSeries, card.hasPage,
                    // With its film's versions: a version watched since takes the card away ([home]).
                    card.showcase?.let { listed(it, state) }, card.upNext, entryKey = entry.key, entryResumable = entry.isResumable,
                )
            },
            myList = home.myList.map { listed(it, state) },
            newMovies = home.newMovies.map(::title),
            newSeries = home.newSeries.map(::title),
            trending = home.trending.map(::title),
            hasVod = home.hasVod,
            order = home.order,
            selections = home.selections.map { (key, row) -> HomeSnapshot.Selection(key, row.id, row.name, row.tags, row.genreNames, row.items.map(::title)) },
            channels = home.channels.map { it.channel },
            channelsAreFavorites = home.channelsAreFavorites,
            scores = scores,
        )
    }

    private fun hero(page: HeroPage, state: OndoState) =
        HomeSnapshot.Hero(listed(page.item, state), page.meta, page.inMyList, page.resumable, page.backdropUrl, page.plot, page.released)

    /** Whether [snapshot] shows the next day's carousel at [now]: a later day than its own (a TV's clock may be behind as it starts). */
    fun showsNextHero(snapshot: HomeSnapshot, now: Long): Boolean = snapshot.nextHero.isNotEmpty() && snapshot.day < SelectionRows.day(now)

    /**
     * The next day's carousel as Home worked out anew keeps it ([com.markedoe.ondo.data.Showcase.heroItems]): without the
     * titles whose window ended since, nor those started since, in any version, but for a series with a new episode.
     */
    private fun nextHero(snapshot: HomeSnapshot, state: OndoState, heroAt: Long): List<HomeSnapshot.Hero> {
        fun day(time: Long): Long = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay()
        val today = day(heroAt)
        val started = HashMap<String, Long>()
        // The latest comes first.
        for (entry in state.library.continueWatching(snapshot.playlistId)) started.putIfAbsent("${entry.kind}|${entry.itemId}", entry.lastWatchedAt)
        return snapshot.nextHero.filter { page ->
            val series = page.title.series != null
            val kind = if (series) ItemKind.SERIES else ItemKind.MOVIE
            val watched = (page.title.ids + listOfNotNull(page.title.movie?.id, page.title.series?.id)).mapNotNull { started["$kind|$it"] }.maxOrNull()
            val released = page.released
            (released == null || today - released in 0 until RecentReleases.window(series)) &&
                (watched == null || !CarouselRotation.leavesOutInProgress(series, released, day(watched)))
        }
    }

    /** The poster keys of every title [home] shows: its carousel, its cards to continue watching and its rows. */
    fun keys(home: HomeUiState): Set<String> {
        val keys = HashSet<String>()
        home.hero.forEach { keys.add(it.item.key) }
        home.continueWatching.forEach { card -> card.showcase?.let { keys.add(it.key) } }
        (home.myList + home.newMovies + home.newSeries + home.trending).forEach { keys.add(it.key) }
        home.selections.values.forEach { row -> row.items.forEach { keys.add(it.key) } }
        return keys
    }

    /**
     * Whether [snapshot] is Home as [state] would show it, its catalogue and the profile's lists aside. Whatever day it
     * was made on: the selections' rows are a new pick each day, and the first start of a day shows yesterday's while the
     * catalogue is read rather than a wheel; the carousel is that day's own, prepared the day before ([showsNextHero]).
     * Home worked out anew then takes its place.
     */
    fun matches(snapshot: HomeSnapshot, state: OndoState, labels: Labels): Boolean =
        snapshot.version == HomeSnapshot.VERSION &&
            snapshot.playlistId == state.activePlaylistId &&
            snapshot.profileId == state.activeProfile.id &&
            snapshot.fingerprint == fingerprint(state, labels)

    /**
     * Home drawn from [snapshot], with [state]'s own playlist name, profile and progress flags, and its lists as the
     * profile's library has them now: a card to continue watching only while its entry is still its title's latest (its
     * progress as it is now) and its title is not watched, a title of My List only while My List holds it, the carousel's My List mark as it is now.
     * [heroAt]: the time of its carousel's day.
     */
    fun home(snapshot: HomeSnapshot, state: OndoState, now: Long, heroAt: Long = now): HomeUiState {
        val playlistId = state.activePlaylistId.orEmpty()
        val library = state.library
        val entries = if (playlistId == snapshot.playlistId) library.continueWatching(playlistId).associateBy { "${it.kind}|${it.itemId}" } else emptyMap()
        // The carousel and Continue watching never show a title watched since it was kept (`UiMappers.watchedKeys`'s rule,
        // from the history alone: the catalogue is not grouped for it).
        val watched = library.watchedTitles(playlistId)
        val latest = UiMappers.latestSeriesWatch(state)
        fun inMyList(title: HomeSnapshot.Title): Boolean = when {
            title.movie != null -> (title.ids + title.movie.id).any { library.isFavorite(playlistId, ItemKind.MOVIE, it) }
            title.series != null -> (title.ids + title.series.id).any { library.isFavorite(playlistId, ItemKind.SERIES, it) }
            else -> false
        }
        // The carousel hidden since (the fingerprint then differs, but a Home kept while it was hidden has none either):
        // no title of it, no place kept for it.
        val noCarousel = UiMappers.carouselHidden(state)
        val hero = if (noCarousel) emptyList() else (if (showsNextHero(snapshot, heroAt)) nextHero(snapshot, state, heroAt) else snapshot.hero).filterNot { isWatched(it.title, watched, latest, state) }
            .mapNotNull { page -> item(page.title)?.let { HeroPage(it, page.meta, inMyList(page.title), page.resumable, page.backdropUrl, page.plot, page.released) } }
        // A film once, as Continue watching has it since (a Home kept by an earlier version of the app had a card per version).
        val films = HashSet<String>()
        return HomeUiState(
            playlistName = state.activePlaylist?.name ?: snapshot.playlistName,
            updatedAt = snapshot.fetchedAt.takeIf { it > 0 },
            now = now,
            hero = hero,
            continueWatching = snapshot.continueWatching.mapNotNull { card ->
                val kept = WatchEntry.ofKey(card.key)?.takeIf { it.playlistId == playlistId } ?: return@mapNotNull null
                val entry = entries["${kept.kind}|${kept.itemId}"] ?: return@mapNotNull null
                if (entry.key != card.entryKey || entry.isResumable != card.entryResumable) return@mapNotNull null
                // Never a title watched since it was kept (another version of its film, every episode of its series), as
                // Continue watching once the catalogue is read ([com.markedoe.ondo.data.Showcase.continueWatching]).
                if (entry.leavesOnceWatched && card.showcase?.let { isWatched(it, watched, latest, state) } == true) return@mapNotNull null
                if (kept.kind == ItemKind.MOVIE && (card.showcase?.ids.orEmpty() + kept.itemId).let { ids -> ids.any { it in films }.also { films.addAll(ids) } }) return@mapNotNull null
                val same = entry.key == card.key && !card.upNext
                ResumeItem(
                    card.key, card.title, card.subtitle, card.imageUrl,
                    progress = if (same) entry.progress.toFloat() else card.progress,
                    minutesLeft = if (same) entry.minutesLeft else card.minutesLeft,
                    isSeries = card.isSeries, hasPage = card.hasPage, showcase = card.showcase?.let(::item), upNext = card.upNext,
                )
            },
            myList = snapshot.myList.filter(::inMyList).mapNotNull(::item),
            newMovies = snapshot.newMovies.mapNotNull(::item),
            newSeries = snapshot.newSeries.mapNotNull(::item),
            trending = snapshot.trending.mapNotNull(::item),
            hasVod = snapshot.hasVod,
            order = snapshot.order,
            selections = snapshot.selections.associate { row -> row.key to SelectionRow(row.id, row.name, row.tags, row.genreNames, row.items.mapNotNull(::item)) },
            channels = snapshot.channels.map { ChannelRow(it, null, null, null) },
            channelsAreFavorites = snapshot.channelsAreFavorites,
            isLoading = state.isLoading,
            isRestoring = state.isRestoring,
            profile = state.activeProfile.takeIf { state.profiles.isNotEmpty() },
            // Every title of its carousel watched since: its place stays until Home is worked out anew, which picks others.
            pending = if (!noCarousel && hero.isEmpty() && snapshot.hero.isNotEmpty()) (if (state.isRestoring) HomeStep.READING else HomeStep.FINISHING) else null,
            keptWithoutCarousel = snapshot.hero.isEmpty(),
            carouselHidden = noCarousel,
        ).let { UiMappers.withRowsLeftOn(it, state, keptRead = false) }
    }

    /**
     * Whether a kept title is watched: a movie once one of its versions kept with it is, a series once every episode
     * known (its seasons fetched, else the playlist's own list) of its version watched last ([latest]) is; as its poster's
     * check mark ([UiMappers.watchedKeys]). That version's episodes not known yet: not watched.
     */
    private fun isWatched(title: HomeSnapshot.Title, watched: WatchedTitles, latest: Map<String, Long>, state: OndoState): Boolean = when {
        title.movie != null -> (title.ids + title.movie.id).any { it in watched.movies }
        title.series != null -> run {
            val id = UiMappers.versionWatchedLast((title.ids + title.series.id).distinct(), latest) ?: return@run false
            if (watched.episodes[id].isNullOrEmpty()) return@run false
            val known = state.seriesDetails[id]?.seasons?.flatMap { season -> season.episodes.map { it.id } }
                ?: state.content.series.firstOrNull { it.id == id && it.episodes.isNotEmpty() }?.episodes?.map { it.id }
                ?: title.series.takeIf { it.id == id }?.episodes?.map { it.id }
                ?: return@run false
            watched.isSeriesWatched(id, known)
        }
        else -> false
    }

    /**
     * What Home is made of besides its catalogue, the time, what the device kept of TMDb and the profile's lists (checked
     * as it is shown), as one value: the playlist, the profile, hidden categories, languages and words, the rows' order
     * (with whether the carousel is hidden: a key of Home's record) and selections, the settings Home reads, and the
     * app's words and language.
     */
    fun fingerprint(state: OndoState, labels: Labels): String {
        val settings = state.settings
        val library = state.library
        val profile = state.activeProfile
        val text = buildString {
            append(HomeSnapshot.VERSION).append('\n')
            append(state.activePlaylistId.orEmpty()).append('\n')
            append(profile.id).append(' ').append(profile.isKids).append('\n')
            append(settings.showAdultCategories).append(' ').append(settings.hideWatchedMovies).append(' ').append(settings.groupVersions).append('\n')
            settings.chosenVersions.sorted().joinTo(this, ",").append('\n')
            settings.chosenSeriesVersions.sorted().joinTo(this, ",").append('\n')
            library.hiddenCategories.sorted().joinTo(this, ",").append('\n')
            library.hiddenTags.sorted().joinTo(this, ",").append('\n')
            library.hiddenWords.sorted().joinTo(this, ",").append('\n')
            append(library.rowOrder(RowOrder.HOME)).append('\n')
            append(library.selections).append('\n')
            append(labels.locale.toLanguageTag()).append('|').append(labels.movie).append('|').append(labels.series).append('|')
            append(labels.newEpisode).append('|').append(labels.dayMonth)
        }
        return MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    /**
     * Every title [snapshot] holds (its cards to continue watching, its carousel and its rows), by the title it is of
     * ([resumeKey]): the Movies and Series tabs show them in a TV's header while the catalogue is read, a series with its
     * own picture rather than an episode's.
     */
    fun titles(snapshot: HomeSnapshot?): Map<String, ShowcaseItem> {
        if (snapshot == null) return emptyMap()
        val titles = HashMap<String, ShowcaseItem>()
        fun add(item: ShowcaseItem?) {
            val key = when (item) {
                is ShowcaseItem.MovieItem -> "${snapshot.playlistId}|${ItemKind.MOVIE}|${item.movie.id}"
                is ShowcaseItem.SeriesItem -> "${snapshot.playlistId}|${ItemKind.SERIES}|${item.series.id}"
                null -> return
            }
            titles.putIfAbsent(key, item)
        }
        snapshot.continueWatching.forEach { add(it.showcase?.let(::item)) }
        snapshot.hero.forEach { add(item(it.title)) }
        (snapshot.myList + snapshot.newMovies + snapshot.newSeries + snapshot.trending).forEach { add(item(it)) }
        snapshot.selections.forEach { row -> row.items.forEach { add(item(it)) } }
        return titles
    }

    /** The title an entry of the history is of, its playlist's: the same in every one of its entries (its episodes). */
    fun resumeKey(entry: WatchEntry): String = "${entry.playlistId}|${entry.kind}|${entry.itemId}"

    private fun title(item: ShowcaseItem): HomeSnapshot.Title = when (item) {
        is ShowcaseItem.MovieItem -> HomeSnapshot.Title(movie = item.movie)
        is ShowcaseItem.SeriesItem -> HomeSnapshot.Title(series = item.series)
    }

    /** A title with the ids My List may hold it by: a film, or a series, by any of its versions. */
    private fun listed(item: ShowcaseItem, state: OndoState): HomeSnapshot.Title = when (item) {
        is ShowcaseItem.MovieItem -> HomeSnapshot.Title(movie = item.movie, ids = UiMappers.visibleVersions(state, item.movie, UiMappers.filmsIfReady(state)).map { it.id })
        is ShowcaseItem.SeriesItem ->
            HomeSnapshot.Title(series = item.series, ids = UiMappers.visibleSeriesVersions(state, item.series, UiMappers.showsIfReady(state)).map { it.id })
    }

    private fun item(title: HomeSnapshot.Title): ShowcaseItem? =
        title.movie?.let { ShowcaseItem.MovieItem(it) } ?: title.series?.let { ShowcaseItem.SeriesItem(it) }
}
