package com.markedoe.ondo.ui

import androidx.tracing.trace
import com.markedoe.ondo.core.TextNormalizer
import com.markedoe.ondo.core.library.AwardsCatalogue
import com.markedoe.ondo.core.library.CategoryTags
import com.markedoe.ondo.core.library.DefaultReason
import com.markedoe.ondo.core.library.EpisodeTitles
import com.markedoe.ondo.core.library.CreditedTitles
import com.markedoe.ondo.core.library.FilmVersions
import com.markedoe.ondo.core.library.MeasuredSpecs
import com.markedoe.ondo.core.library.PictureSupport
import com.markedoe.ondo.core.library.People
import com.markedoe.ondo.core.library.PeopleIndex
import com.markedoe.ondo.core.library.RecentReleases
import com.markedoe.ondo.core.library.RowOrder
import com.markedoe.ondo.core.library.Genres
import com.markedoe.ondo.core.library.Selections
import com.markedoe.ondo.core.library.SeriesVersions
import com.markedoe.ondo.core.library.SharedResume
import com.markedoe.ondo.core.library.TitleMetadata
import com.markedoe.ondo.core.library.TmdbRating
import com.markedoe.ondo.core.library.TrendingMatch
import com.markedoe.ondo.core.library.VersionChoice
import com.markedoe.ondo.core.library.VersionWords
import com.markedoe.ondo.core.library.ViewerLanguage
import com.markedoe.ondo.core.library.WeightedRating
import com.markedoe.ondo.core.model.Channel
import com.markedoe.ondo.core.sync.SyncSelection
import com.markedoe.ondo.core.model.Episode
import com.markedoe.ondo.core.model.MediaCategory
import com.markedoe.ondo.core.model.MediaDetails
import com.markedoe.ondo.core.model.Movie
import com.markedoe.ondo.core.model.PlaylistContent
import com.markedoe.ondo.core.model.Season
import com.markedoe.ondo.core.model.Series
import com.markedoe.ondo.core.model.SeriesDetails
import com.markedoe.ondo.core.model.SpecSource
import com.markedoe.ondo.core.model.StreamSpecs
import com.markedoe.ondo.core.playback.TrackMemory
import com.markedoe.ondo.data.Favorite
import com.markedoe.ondo.data.ItemKind
import com.markedoe.ondo.data.NewTitles
import com.markedoe.ondo.data.OndoState
import com.markedoe.ondo.data.PosterSort
import com.markedoe.ondo.data.CarouselDay
import com.markedoe.ondo.data.Showcase
import com.markedoe.ondo.data.SyncDevice
import com.markedoe.ondo.data.WatchEntry
import com.markedoe.ondo.data.profileTrackDefaults
import com.markedoe.ondo.data.shownDetails
import com.markedoe.ondo.data.shownEpisode
import com.markedoe.ondo.diagnostics.Diag
import com.markedoe.ondo.ui.components.HeroPage
import com.markedoe.ondo.ui.model.ChannelRow
import com.markedoe.ondo.ui.model.PersonRow
import com.markedoe.ondo.ui.model.PosterFacts
import com.markedoe.ondo.ui.model.ResumeItem
import com.markedoe.ondo.ui.model.ShowcaseItem
import com.markedoe.ondo.ui.model.TitleHeader
import com.markedoe.ondo.ui.screens.BrowseKind
import com.markedoe.ondo.ui.screens.BrowseUiState
import com.markedoe.ondo.ui.screens.CategoryRow
import com.markedoe.ondo.ui.screens.CollectionChoice
import com.markedoe.ondo.ui.screens.CollectionRow
import com.markedoe.ondo.ui.screens.CollectionUiState
import com.markedoe.ondo.ui.screens.GuideRow
import com.markedoe.ondo.ui.screens.GuideUiState
import com.markedoe.ondo.ui.screens.HomeUiState
import com.markedoe.ondo.ui.screens.LiveUiState
import com.markedoe.ondo.ui.screens.MovieDetailUiState
import com.markedoe.ondo.ui.screens.MyListUiState
import com.markedoe.ondo.ui.screens.PersonUiState
import com.markedoe.ondo.ui.screens.PlaylistSummary
import com.markedoe.ondo.ui.screens.RowOrderEntry
import com.markedoe.ondo.ui.screens.RowOrderUiState
import com.markedoe.ondo.ui.screens.SearchFilters
import com.markedoe.ondo.ui.screens.SearchUiState
import com.markedoe.ondo.ui.screens.SeriesDetailUiState
import com.markedoe.ondo.ui.screens.SettingsUiState
import com.markedoe.ondo.ui.screens.VersionChip
import com.markedoe.ondo.ui.screens.VodUiState
import com.markedoe.ondo.ui.screens.WatchProgress
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Localised words the mappers need (resolved by the caller, so the mappers stay pure). */
data class Labels(
    val movie: String = "Movie",
    val series: String = "Series",
    val locale: Locale = Locale.getDefault(),
    /** What a film version's chip says, and Continue Watching of the version in progress ([FilmVersions.labels]). */
    val versionWords: VersionWords = VersionWords(),
    /** The viewer's language and country codes, for the "show only your languages?" suggestion. */
    val viewerCodes: Set<String> = CategoryFilter.viewerCodes(listOf(locale)),
    /** Why a series is in the carousel: "New episode", before the day it aired. */
    val newEpisode: String = "New episode",
    /** A day and a month in the viewer's language ("3 Nov", "Nov 3", "11月3日"): the carousel's release dates. */
    val dayMonth: String = "d MMM",
)

/** Builds the screens' states from the app state. Pure functions, unit tested. */
object UiMappers {
    private const val ROW_LENGTH = 20

    /**
     * Categories hidden by the user, on their own or with their language tag, and adult-looking ones unless the
     * user shows them in Settings; a Kids profile never sees those (docs/PROFILES.md).
     */
    fun hiddenCategoryIds(state: OndoState): Set<String> = with(state.content) {
        val showAdult = state.settings.showAdultCategories && !state.activeProfile.isKids
        (movieCategories + seriesCategories + liveCategories)
            .filter { (!showAdult && it.looksAdult) || CategoryFilter.isHidden(state, it) }
            .mapTo(HashSet()) { it.id }
    }

    /** Live TV's channels: hidden categories, the provider's headers and channels of a hidden tag left out. */
    fun visibleChannels(state: OndoState, hidden: Set<String> = hiddenCategoryIds(state)): List<Channel> {
        val left = CategoryFilter.hiddenChannelIds(state)
        return state.content.channels.filter { it.categoryId !in hidden && it.id !in left }
    }

    /**
     * [kept]: what TMDb said and the device kept, by poster key ([OndoRepository.keptPosterFacts]); its release dates and
     * votes, and those of the answers of this session, pick and rank the carousel's titles.
     */
    fun showcase(
        state: OndoState,
        kept: Map<String, TitleMetadata> = emptyMap(),
        grouped: FilmVersions = films(state),
        hidden: Set<String> = hiddenCategoryIds(state),
        watched: Set<String> = emptySet(),
        shows: SeriesVersions = shows(state),
    ): Showcase {
        val votes = HashMap<String, TmdbRating>()
        kept.forEach { (key, title) -> title.rating?.let { votes[key] = it } }
        votes.putAll(state.tmdbRatings)
        val byName = CategoryFilter.hiddenTitles(state)
        return Showcase(
            state.content, state.library, state.activePlaylistId.orEmpty(), hidden, state.settings.hideWatchedMovies, state.trending, votes, grouped,
            excludedMovieIds = byName.movies, excludedSeriesIds = byName.series,
            kept = kept,
            providerRelease = { item -> providerRelease(state, item) },
            hasBackdrop = { item -> backdrop(state, item) != null },
            watchedTitles = watched,
            shows = shows,
            mainGenre = { item -> mainGenre(state, item, kept[item.key]) },
            detailedMovies = state.movieDetails.keys, detailedSeries = state.seriesDetails.keys,
        )
    }

    /** The first genre TMDb gives [item], else the provider's, by its key whatever the language it is written in ([Genres]). */
    private fun mainGenre(state: OndoState, item: ShowcaseItem, kept: TitleMetadata?): String? {
        val provider = when (item) {
            is ShowcaseItem.MovieItem -> state.movieDetails[item.movie.id]?.genre
            is ShowcaseItem.SeriesItem -> state.seriesDetails[item.series.id]?.info?.genre ?: item.series.genre
        }
        return Genres.keys(kept?.genres?.firstOrNull()?.name ?: provider).firstOrNull()
    }

    /**
     * The provider's release date of a title whose details are known, when it is a full date ([RecentReleases.epochDay]):
     * a movie's; a series' latest episode's, else its own (its first).
     */
    fun providerRelease(state: OndoState, item: ShowcaseItem): String? = when (item) {
        is ShowcaseItem.MovieItem -> state.movieDetails[item.movie.id]?.releaseDate
        is ShowcaseItem.SeriesItem -> state.seriesDetails[item.series.id]?.let { details ->
            details.seasons.asSequence().flatMap { it.episodes }.mapNotNull { episode -> episode.releaseDate?.takeIf { RecentReleases.epochDay(it) != null }?.take(10) }.maxOrNull()
                ?: details.info.releaseDate
        }
    }

    /**
     * The movies left out where the viewer browses: the finished ones, when Settings hides them, with the other versions
     * of their films (a film is watched once one of its versions is).
     */
    fun hiddenMovieIds(state: OndoState): Set<String> =
        if (state.settings.hideWatchedMovies) films(state).expand(state.library.finishedMovies(state.activePlaylistId.orEmpty())) else emptySet()

    private val noVersions = FilmVersions.none()

    /**
     * What the screen shows (HDR, Dolby Vision, 4K), for the version a title plays first; set by the activity as it reads
     * it, bit by bit after the start, and again when the screen changes: a page open follows it ([screenSupport]).
     */
    var pictureSupport: PictureSupport
        get() = support.value
        set(value) { support.value = value }
    private val support = MutableStateFlow(PictureSupport())
    val screenSupport: StateFlow<PictureSupport> = support.asStateFlow()

    /**
     * The versions of the catalogue's films (`FilmVersions`): grouped once per catalogue, in the background (the view
     * model starts it when a catalogue arrives); each stream alone when Settings' "Group versions" is off.
     */
    fun films(state: OndoState): FilmVersions = if (state.settings.groupVersions) films(state.content) else noVersions

    /** [films] when already grouped, else each stream alone: for the main thread, which never groups a catalogue. */
    fun filmsIfReady(state: OndoState): FilmVersions {
        if (!state.settings.groupVersions) return noVersions
        return CatalogueTitles.filmsIfReady(state.content.movies) ?: noVersions
    }

    /** The versions of a catalogue's films, made once per catalogue ([CatalogueTitles]). */
    fun films(content: PlaylistContent): FilmVersions = CatalogueTitles.films(content.movies).versions

    /**
     * The episode a series' Play plays, and its season. On the main thread (a tap): never waits for a catalogue's grouping
     * being built ([filmsIfReady]); a series' episodes do not depend on it.
     */
    fun nextEpisode(state: OndoState, series: Series, details: SeriesDetails): Pair<Episode, Season>? =
        showcase(state, grouped = filmsIfReady(state), shows = showsIfReady(state)).nextEpisode(series, details)

    /** The versions of [movie]'s film the viewer can see ([movie] itself, and the others not in a hidden category), in catalogue order. */
    fun visibleVersions(state: OndoState, movie: Movie, grouped: FilmVersions = films(state)): List<Movie> {
        val versions = grouped.versions(movie)
        if (versions.size < 2) return versions
        val hidden = hiddenCategoryIds(state)
        val byName = CategoryFilter.hiddenTitles(state).movies
        // A stream a panel lists twice (the same id) is one version.
        return versions.filter { it.id == movie.id || (it.categoryId !in hidden && it.id !in byName) }.distinctBy { it.id }
    }

    /**
     * The version of [movie]'s film its card plays and its page selects first (`FilmVersions.defaultVersion`): the one in
     * progress, else the one chosen last on this device, else, of those in the viewer's language, the best for the screen,
     * else the first.
     */
    fun defaultVersion(state: OndoState, movie: Movie, versions: List<Movie> = visibleVersions(state, movie), ranks: List<Int>? = null): Movie {
        if (versions.size < 2) return movie
        return defaultChoice(state, movie, versions, ranks).first
    }

    /**
     * [defaultVersion] and why it is that one (`FilmVersions.defaultChoice`), for the player's title data. [ranks]: the
     * versions' [languageRanks], when the caller has them already.
     */
    fun defaultChoice(state: OndoState, movie: Movie, versions: List<Movie> = visibleVersions(state, movie), ranks: List<Int>? = null): Pair<Movie, DefaultReason> {
        if (versions.size < 2) return movie to DefaultReason.ONLY
        return FilmVersions.defaultChoice(
            versions, inProgress(state, versions).firstOrNull(), state.settings.chosenVersions, pictureSupport,
            FilmVersions.categoryNames(state.content.movieCategories), viewerLanguage(state, ItemKind.MOVIE, versions.map { it.id }),
            ranks = ranks,
            // What the player measured, else the provider's: a Dolby Vision profile whose base layer this screen shows.
            specs = { id -> streamSpecs(state, id) },
        ) ?: (movie to DefaultReason.ONLY)
    }

    /**
     * The languages a title's [versions] (their ids) are chosen by: the sound and the subtitles chosen for it, else the
     * open profile's (Settings, Player), else the app's (docs/TRACKS.md). Read at each choice, never kept with the groups,
     * which every profile shares.
     */
    fun viewerLanguage(state: OndoState, kind: ItemKind, versions: List<String>): ViewerLanguage? {
        val memory = if (state.library.titleTracks.isEmpty()) null else {
            TrackMemory.remembered(state.library.titleTracks, versions.map { "${state.activePlaylistId}|${kind.name}|$it" })
        }
        return ViewerLanguage.of(profileTrackDefaults(state.library, state.activeProfile.isMain, state.settings), Locale.getDefault().language, memory)
    }

    /** The version whose name, poster and description from the provider [movie]'s page shows ([FilmVersions.told]). */
    fun toldMovie(state: OndoState, movie: Movie, versions: List<Movie> = visibleVersions(state, movie), ranks: List<Int>? = languageRanks(state, versions)): Movie =
        if (ranks == null) movie else FilmVersions.told(movie, versions, ranks)

    /** How well the viewer understands each of a film's [versions] (`FilmVersions.languageRanks`); null for one alone. */
    private fun languageRanks(state: OndoState, versions: List<Movie>): List<Int>? {
        if (versions.size < 2) return null
        val viewer = viewerLanguage(state, ItemKind.MOVIE, versions.map { it.id }) ?: return null
        return FilmVersions.languageRanks(versions, FilmVersions.categoryNames(state.content.movieCategories), { id -> streamSpecs(state, id) }, viewer)
    }

    /**
     * The provider's details of the film [movie]'s page shows: those of [told]; what they lack, and everything until they
     * are loaded, from the version opened, but for what is written in its language (genre, description, poster).
     */
    private fun toldDetails(state: OndoState, movie: Movie, told: Movie): MediaDetails? {
        val own = state.movieDetails[movie.id]
        if (told.id == movie.id) return own
        val details = state.movieDetails[told.id] ?: return own?.copy(plot = null, genre = null, posterUrl = null)
        if (own == null) return details
        return details.copy(
            cast = details.cast ?: own.cast, director = details.director ?: own.director, releaseDate = details.releaseDate ?: own.releaseDate,
            rating = details.rating ?: own.rating, durationSeconds = details.durationSeconds ?: own.durationSeconds,
            backdropUrl = details.backdropUrl ?: own.backdropUrl, trailerYouTubeId = details.trailerYouTubeId ?: own.trailerYouTubeId,
        )
    }

    /** The ids of [versions] that can be resumed, the one watched last first. */
    private fun inProgress(state: OndoState, versions: List<Movie>): List<String> {
        return versions.mapNotNull { version ->
            filmEntry(state, version.id)?.takeIf { it.isResumable }?.let { version.id to it.lastWatchedAt }
        }.sortedByDescending { it.second }.map { it.first }
    }

    /**
     * The entry [version]'s Play goes on from and its page shows: its own, or that of the version of the same film and
     * length watched last ([sharedResume]). [versions]: the film's visible ones.
     */
    fun resumeEntry(state: OndoState, version: Movie, versions: List<Movie> = visibleVersions(state, version)): WatchEntry? =
        sharedResume(state, version, versions) ?: filmEntry(state, version.id)

    /**
     * The entry of another of the film's [versions] that [version] goes on from ([SharedResume.source]), null when it keeps
     * its own. The lengths: the player's, kept with the progress, else the provider's details already read. No request, and
     * nothing is kept of it.
     */
    fun sharedResume(state: OndoState, version: Movie, versions: List<Movie>): WatchEntry? {
        val others = othersInProgress(state, version, versions)
        val places = places(state, version, others) ?: return null
        val own = filmEntry(state, version.id)?.takeIf { it.isStarted }
        return SharedResume.source(filmLength(state, version.id, own), places.ownWatchedAt, places.ownPosition, places.others)?.let { others[it] }
    }

    /**
     * What the player compares once it has read [version]'s length, when [sharedResume] gives no place ([SharedResume.offer]):
     * the places of the film's other [versions], null without any.
     */
    fun placesElsewhere(state: OndoState, version: Movie, versions: List<Movie>): SharedResume.Elsewhere? =
        places(state, version, othersInProgress(state, version, versions))

    private fun places(state: OndoState, version: Movie, others: List<WatchEntry>): SharedResume.Elsewhere? {
        if (others.isEmpty()) return null
        val own = filmEntry(state, version.id)?.takeIf { it.isStarted }
        return SharedResume.Elsewhere(
            own?.lastWatchedAt, own?.takeUnless { it.isFinished }?.position,
            others.map { SharedResume.Watched(it.position, filmLength(state, it.itemId, it), it.lastWatchedAt, resumable = true) },
        )
    }

    private fun othersInProgress(state: OndoState, version: Movie, versions: List<Movie>): List<WatchEntry> =
        versions.filter { it.id != version.id }.mapNotNull { filmEntry(state, it.id) }.filter { it.isResumable }

    /** The player's length, kept with the progress, else the provider's. */
    private fun filmLength(state: OndoState, id: String, entry: WatchEntry?): Double? =
        SharedResume.length(entry?.duration, state.movieDetails[id]?.durationSeconds)

    /** The keys of the film's other versions in progress, which the Continue watching card [entry] stands for too ([Showcase.continueWatching]). */
    fun behindCard(state: OndoState, entry: WatchEntry, grouped: FilmVersions = films(state)): List<String> {
        if (entry.kind != ItemKind.MOVIE || entry.playlistId != state.activePlaylistId) return emptyList()
        val movie = state.content.movies.firstOrNull { it.id == entry.itemId } ?: return emptyList()
        return grouped.versions(movie).filter { it.id != movie.id }.mapNotNull { filmEntry(state, it.id) }.filter { it.isResumable }.map { it.key }
    }

    private fun filmEntry(state: OndoState, id: String): WatchEntry? =
        state.library.progress(WatchEntry(state.activePlaylistId.orEmpty(), ItemKind.MOVIE, id, null, title = "", lastWatchedAt = 0).key)

    /**
     * A film's chips ([FilmVersions.choices]): versions that play the same thing are one, which plays the member in
     * progress, else the one chosen last, else its first. [versions]: the film's visible ones.
     */
    fun versionChoices(state: OndoState, versions: List<Movie>, words: VersionWords = VersionWords()): List<VersionChoice> {
        if (versions.size < 2) return versions.map { VersionChoice(words.standard, listOf(it), it) }
        return FilmVersions.choices(
            versions, FilmVersions.categoryNames(state.content.movieCategories), words, inProgress(state, versions), state.settings.chosenVersions,
            specs = { id -> streamSpecs(state, id) },
        )
    }

    /**
     * What is known of stream [id]'s picture and sound, best first: what the player measured ([OndoState.measuredSpecs]),
     * else (field by field) the provider's details ([MediaDetails.streamSpecs]); null when nothing. The tags of its name
     * come after, where it is shown ([StreamSpecs.badges], `FilmVersions.choices`). Reads what is kept: never a request.
     */
    fun streamSpecs(state: OndoState, id: String): StreamSpecs? {
        val provider = state.movieDetails[id]?.streamSpecs?.takeUnless { it.isEmpty }
        val playlistId = state.activePlaylistId ?: return provider
        val measured = state.measuredSpecs[MeasuredSpecs.key(playlistId, id)]?.takeUnless { it.isEmpty }
        return measured?.orElse(provider) ?: provider
    }

    /** Where [id]'s specs come from ([streamSpecs]): measured, the provider's, or null (its name's tags only). */
    fun specSource(state: OndoState, id: String): SpecSource? {
        val playlistId = state.activePlaylistId
        if (playlistId != null && state.measuredSpecs[MeasuredSpecs.key(playlistId, id)]?.isEmpty == false) return SpecSource.MEASURED
        return SpecSource.PROVIDER.takeIf { state.movieDetails[id]?.streamSpecs?.isEmpty == false }
    }

    /**
     * The facts line's badges of [version], the one Play plays ("4K", "Dolby Vision", "HEVC", "5.1 AAC"), and what a
     * screen reader says of them: its specs ([streamSpecs]) where known, the tags of its name (as its chip reads them,
     * among [versions]) elsewhere.
     */
    fun specBadges(state: OndoState, version: Movie, versions: List<Movie>, words: StreamSpecs.Words = StreamSpecs.Words()): Pair<List<String>, String> {
        val categoryName = FilmVersions.categoryNames(state.content.movieCategories)
        val index = versions.indexOfFirst { it.id == version.id }
        val tags = if (versions.size > 1 && index >= 0) FilmVersions.labelTags(versions, categoryName)[index] else FilmVersions.labelTags(version.name, categoryName(version.categoryId))
        val specs = streamSpecs(state, version.id)
        return StreamSpecs.badges(specs, tags) to StreamSpecs.description(specs, tags, words)
    }

    /** The chips of a film's versions, each with the stream it plays (for its page), in [words]; empty for one chip. */
    fun versionChips(state: OndoState, versions: List<Movie>, words: VersionWords = VersionWords()): List<VersionChip> {
        if (versions.size < 2) return emptyList()
        val choices = versionChoices(state, versions, words)
        if (choices.size < 2) return emptyList()
        return choices.map { VersionChip(it.id, it.label, plays = it.preferred.id, members = it.members.map { member -> member.id }) }
    }

    /**
     * The other streams of [movie]'s chip ([VersionChoice.playOrder]): the versions that play the same thing, visible
     * ones of the same headers only. Empty when its chip has one stream. Never played by themselves: the player asks
     * the viewer first (`OndoRepository.playSources`).
     */
    fun fallbacks(state: OndoState, movie: Movie, grouped: FilmVersions = films(state)): List<Movie> {
        val versions = visibleVersions(state, movie, grouped)
        if (versions.size < 2) return emptyList()
        val choice = versionChoices(state, versions).firstOrNull { movie.id in it } ?: return emptyList()
        return choice.playOrder.filter { it.id != movie.id && it.headers == movie.headers }
    }

    private val noShows = SeriesVersions.none()

    /**
     * The versions of the catalogue's series (`SeriesVersions`): grouped once per catalogue, in the background (the view
     * model starts it with the films' grouping); each series alone when Settings' "Group versions" is off.
     */
    fun shows(state: OndoState): SeriesVersions = if (state.settings.groupVersions) shows(state.content) else noShows

    /** [shows] when already grouped, else each series alone: for the main thread, which never groups a catalogue. */
    fun showsIfReady(state: OndoState): SeriesVersions {
        if (!state.settings.groupVersions) return noShows
        return CatalogueTitles.showsIfReady(state.content.series) ?: noShows
    }

    /** The versions of a catalogue's series, made once per catalogue ([CatalogueTitles]). */
    fun shows(content: PlaylistContent): SeriesVersions = CatalogueTitles.shows(content.series).versions

    /**
     * The versions of [series] the viewer can see ([series] itself, and the others not in a hidden category nor hidden by
     * name), in catalogue order.
     */
    fun visibleSeriesVersions(state: OndoState, series: Series, grouped: SeriesVersions = shows(state)): List<Series> {
        val versions = grouped.versions(series)
        if (versions.size < 2) return versions
        val hidden = hiddenCategoryIds(state)
        val byName = CategoryFilter.hiddenTitles(state).series
        return versions.filter { it.id == series.id || (it.categoryId !in hidden && it.id !in byName) }.distinctBy { it.id }
    }

    /**
     * The ids of [versions] the viewer has watched an episode of, the one watched last first; of a tie, the first in
     * catalogue order (as [versionWatchedLast], which the series' check mark comes from).
     */
    private fun seriesInProgress(state: OndoState, versions: List<Series>): List<String> {
        if (versions.size < 2) return emptyList()
        val playlistId = state.activePlaylistId.orEmpty()
        val ids = versions.mapTo(HashSet()) { it.id }
        val latest = HashMap<String, Long>()
        for (entry in state.library.history) {
            if (entry.kind != ItemKind.SERIES || entry.playlistId != playlistId || entry.itemId !in ids) continue
            if (entry.lastWatchedAt > (latest[entry.itemId] ?: Long.MIN_VALUE)) latest[entry.itemId] = entry.lastWatchedAt
        }
        // A stable sort over the catalogue order.
        return versions.map { it.id }.distinct().filter { it in latest }.sortedByDescending { latest.getValue(it) }
    }

    /**
     * The version of [series] its card opens and its page shows first (`SeriesVersions.defaultVersion`, the films'
     * rules): the one watched last, else the one chosen last on this device, else, of those in the viewer's language, the
     * best for the screen, else the first.
     */
    fun defaultSeriesVersion(state: OndoState, series: Series, versions: List<Series> = visibleSeriesVersions(state, series)): Series {
        if (versions.size < 2) return series
        return SeriesVersions.defaultVersion(
            versions, seriesInProgress(state, versions).firstOrNull(), state.settings.chosenSeriesVersions, pictureSupport,
            FilmVersions.categoryNames(state.content.seriesCategories), viewerLanguage(state, ItemKind.SERIES, versions.map { it.id }),
        ) ?: series
    }

    /** The chips of a series' versions, each with the series it shows (for its page), in [words]; empty for one chip. */
    fun seriesVersionChips(state: OndoState, versions: List<Series>, words: VersionWords = VersionWords()): List<VersionChip> {
        if (versions.size < 2) return emptyList()
        val choices = SeriesVersions.choices(
            versions, FilmVersions.categoryNames(state.content.seriesCategories), words, seriesInProgress(state, versions), state.settings.chosenSeriesVersions,
        )
        if (choices.size < 2) return emptyList()
        return choices.map { VersionChip(it.id, it.label, plays = it.preferred.id, members = it.members.map { member -> member.id }) }
    }

    /** Movies and series by id; the first of an id the catalogue lists twice, as a search through the list would find. */
    class CatalogueIndex(content: PlaylistContent) {
        val movies: Map<String, Movie> = HashMap<String, Movie>(content.movies.size).also { map -> content.movies.forEach { map.getOrPut(it.id) { it } } }
        val series: Map<String, Series> = HashMap<String, Series>(content.series.size).also { map -> content.series.forEach { map.getOrPut(it.id) { it } } }
    }

    @Volatile private var catalogueIndex: Pair<PlaylistContent, CatalogueIndex>? = null

    /**
     * Drops what the screens built from a catalogue that left them (switched or deleted playlist): these objects live as
     * long as the app, and a large catalogue and its indexes are most of a TV's memory. Main thread.
     */
    fun forgetCatalogue() {
        catalogueIndex = null
        CatalogueTitles.forget()
        NewTitles.forget()
        movieShelves.forget()
        seriesShelves.forget()
        SelectionRows.forget()
        SearchIndex.forget()
        CategoryFilter.forget()
        MovieAwards.forget()
    }

    /**
     * [content] took the place of another catalogue (a refresh): what was made from the one before goes with it at once, not
     * when each screen is next worked out, which may be after a film. Main thread.
     */
    fun keepOnly(content: PlaylistContent) {
        if (catalogueIndex?.first !== content) catalogueIndex = null
        CatalogueTitles.keepOnly(content.movies, content.series)
        NewTitles.keepOnly(content)
        movieShelves.keepOnly(content.movies)
        seriesShelves.keepOnly(content.series)
        SelectionRows.keepOnly(content)
        SearchIndex.keepOnly(content)
        CategoryFilter.keepOnly(content)
        MovieAwards.keepOnly(content)
    }

    /**
     * The player opens: the index of Search goes, one text for each title and person. No other screen reads it, and Search
     * makes it again. The versions stay: a few arrays, which weigh little and take long to read back.
     */
    fun playerOpens() = SearchIndex.forget()

    /** Built once per catalogue, in the background (it goes through the whole catalogue). */
    fun index(content: PlaylistContent): CatalogueIndex {
        catalogueIndex?.let { (known, index) -> if (known === content) return index }
        return CatalogueIndex(content).also { catalogueIndex = content to it }
    }

    fun movie(state: OndoState, id: String): Movie? = index(state.content).movies[id]

    fun series(state: OndoState, id: String): Series? = index(state.content).series[id]

    /** The seasons Continue watching finds a series' next episode in: those already fetched, in the app's words. */
    private fun nextEpisodeDetails(state: OndoState): (String) -> SeriesDetails? =
        { id -> state.seriesDetails[id]?.let { state.placeholderNames.rename(it) } }

    /**
     * The line of an episode in Continue watching, `"S03E02 · <title>"`, as its series' page shows it: from the series'
     * episodes when they are known ([shownEpisode]: TMDb's name too), else the line kept, cleaned the same way.
     */
    private fun episodeLine(state: OndoState, entry: WatchEntry): String? {
        val series = series(state, entry.itemId)
        val episode = entry.episodeId?.let { id -> state.seriesDetails[entry.itemId]?.seasons?.firstNotNullOfOrNull { season -> season.episodes.firstOrNull { it.id == id } } }
        if (series != null && episode != null) return state.shownEpisode(series, episode).let { "${it.code} · ${it.title}" }
        return entry.subtitle?.let { EpisodeTitles.cleanSubtitle(it, series?.name ?: entry.title, state.placeholderNames) }
    }

    fun resume(entry: WatchEntry, state: OndoState, versionWords: VersionWords = VersionWords()): ResumeItem {
        // A series that goes on with its next episode: none of it seen yet, and no finished episode named as if to resume.
        val upNext = entry.kind == ItemKind.SERIES && !entry.isResumable
        val backdrop = when (entry.kind) {
            ItemKind.MOVIE -> backdrop(state, ItemKind.MOVIE, entry.itemId)
            ItemKind.SERIES -> backdrop(state, ItemKind.SERIES, entry.itemId)
            ItemKind.CHANNEL, ItemKind.PERSON -> null
        }
        // Continue Watching stays per stream: a film of several versions says which one is in progress.
        val version = if (entry.kind == ItemKind.MOVIE && entry.subtitle.isNullOrBlank()) {
            movie(state, entry.itemId)?.let { movie -> versionChips(state, visibleVersions(state, movie), versionWords).firstOrNull { movie.id in it.members }?.label }
        } else {
            null
        }
        // An episode's line as its series' page shows it, a line kept before included ("S03E02 · Episode 2").
        val subtitle = if (entry.kind == ItemKind.SERIES) episodeLine(state, entry) else entry.subtitle
        return ResumeItem(
            key = entry.key,
            title = entry.title,
            subtitle = version ?: subtitle.takeUnless { upNext && entry.isFinished },
            imageUrl = backdrop ?: entry.imageUrl,
            progress = if (upNext) 0f else entry.progress.toFloat(),
            minutesLeft = if (upNext) 0 else entry.minutesLeft,
            upNext = upNext,
            isSeries = entry.kind == ItemKind.SERIES,
            hasPage = entry.kind != ItemKind.CHANNEL,
            showcase = when (entry.kind) {
                ItemKind.MOVIE -> movie(state, entry.itemId)?.let { ShowcaseItem.MovieItem(it) }
                ItemKind.SERIES -> series(state, entry.itemId)?.let { ShowcaseItem.SeriesItem(it) }
                ItemKind.CHANNEL, ItemKind.PERSON -> null
            },
        )
    }

    /**
     * A title's wide picture (as on Apple devices): the provider's backdrop unless it did not load this session, else
     * the one found on TMDb, else the trending one.
     */
    fun backdrop(state: OndoState, item: ShowcaseItem): String? = when (item) {
        is ShowcaseItem.MovieItem -> backdrop(state, ItemKind.MOVIE, item.movie.id)
        is ShowcaseItem.SeriesItem -> backdrop(state, ItemKind.SERIES, item.series.id)
    }

    private fun backdrop(state: OndoState, kind: ItemKind, id: String): String? {
        val provider = if (kind == ItemKind.MOVIE) state.movieDetails[id]?.backdropUrl else state.seriesDetails[id]?.info?.backdropUrl
        provider?.takeIf { it.isNotBlank() && it !in state.deadBackdrops }?.let { return it }
        state.tmdbBackdrops[(if (kind == ItemKind.MOVIE) "m-" else "s-") + id]?.takeIf { it !in state.deadBackdrops }?.let { return it }
        val trending = state.trending.firstOrNull { match ->
            when (match) {
                is TrendingMatch.MovieMatch -> kind == ItemKind.MOVIE && match.movie.id == id
                is TrendingMatch.SeriesMatch -> kind == ItemKind.SERIES && match.series.id == id
            }
        }
        return trending?.trending?.backdropUrl?.takeIf { it !in state.deadBackdrops }
    }

    /**
     * TMDb's rating of a title with its number of votes, when a TMDb answer gave it (trending, backdrop, cast); null
     * otherwise: no count is guessed.
     */
    fun tmdbRating(state: OndoState, item: ShowcaseItem): TmdbRating? = state.tmdbRatings[item.key] ?: state.trending.firstOrNull { match ->
        when (match) {
            is TrendingMatch.MovieMatch -> item is ShowcaseItem.MovieItem && match.movie.id == item.movie.id
            is TrendingMatch.SeriesMatch -> item is ShowcaseItem.SeriesItem && match.series.id == item.series.id
        }
    }?.trending?.rating

    /**
     * The ratings side by side: the provider's ("★ 7.1") and TMDb's with its number of votes ("TMDb 7.3 (12,345)"), as
     * "★ 7.1 · TMDb 7.3 (12,345)". The provider's alone without TMDb's votes; TMDb's alone when the provider gives none
     * or the same. Not [counted]: without the number of votes, where the line has no room for it (the featured title's).
     */
    fun ratingFact(provider: Double?, votes: TmdbRating?, locale: Locale, counted: Boolean = true): String? {
        fun one(value: Double) = String.format(locale, "%.1f", value)
        val own = provider?.takeIf { it > 0 }?.let { "★ " + one(it) }
        val tmdb = votes?.let { "TMDb " + one(it.average) + if (counted) " (" + java.text.NumberFormat.getIntegerInstance(locale).format(it.votes) + ")" else "" }
        return when {
            tmdb == null -> own
            own == null || one(provider) == one(votes.average) -> tmdb
            else -> "$own · $tmdb"
        }
    }

    /**
     * What each poster of a category's page shows ([PosterFacts]): TMDb's rating (from the pages opened, its trending
     * titles, or [kept] on the device), else the provider's; TMDb's genres, else the provider's; two at most.
     */
    fun posterFacts(state: OndoState, items: List<ShowcaseItem>, kept: Map<String, TitleMetadata>, locale: Locale): Map<String, PosterFacts> {
        val trending = HashMap<String, TmdbRating>()
        for (match in state.trending) match.trending.rating?.let { trending.putIfAbsent(match.id, it) }
        val result = HashMap<String, PosterFacts>(items.size * 2)
        for (item in items) {
            val details = when (item) {
                is ShowcaseItem.MovieItem -> state.movieDetails[item.movie.id]
                is ShowcaseItem.SeriesItem -> state.seriesDetails[item.series.id]?.info
            }
            val stored = kept[item.key]
            val rating = (state.tmdbRatings[item.key] ?: trending[item.key] ?: stored?.rating)?.average
                ?: (details?.rating ?: item.rating)?.takeIf { it > 0 }
            val genres = stored?.genres?.map { it.name }?.filter { it.isNotBlank() }?.takeIf { it.isNotEmpty() }
                ?: genres(details?.genre ?: (item as? ShowcaseItem.SeriesItem)?.series?.genre)
            result[item.key] = PosterFacts(
                rating = rating?.let { String.format(locale, "%.1f", it.coerceIn(0.0, 10.0)) },
                halfStars = rating?.let { halfStars(it) } ?: 0,
                genres = genres.distinct().take(2),
            )
        }
        return result
    }

    /**
     * What the TV's header shows of [item], the poster with the focus, from what the device has: TMDb's rating (from
     * the pages opened, its trending titles, or [kept] on the device), else the provider's; TMDb's genres, else the
     * provider's; what it is about ([TitlePlots]); the backdrop of the details kept, else the playlist's own.
     */
    fun titleHeader(state: OndoState, item: ShowcaseItem, kept: TitleMetadata?, locale: Locale, plots: TitlePlots = TitlePlots()): TitleHeader {
        val details = when (item) {
            is ShowcaseItem.MovieItem -> state.movieDetails[item.movie.id]
            is ShowcaseItem.SeriesItem -> state.seriesDetails[item.series.id]?.info
        }
        val format = { value: Double -> String.format(locale, "%.1f", value.coerceIn(0.0, 10.0)) }
        val tmdb = tmdbScore(state, item, kept)
        val provider = (details?.rating ?: item.rating)?.takeIf { it > 0 }
        val genres = kept?.genres?.map { it.name }?.filter { it.isNotBlank() }?.takeIf { it.isNotEmpty() }
            ?: genres(details?.genre ?: (item as? ShowcaseItem.SeriesItem)?.series?.genre)
        val category = when (item) {
            is ShowcaseItem.MovieItem -> categoryName(state, false, item.movie.categoryId)
            is ShowcaseItem.SeriesItem -> categoryName(state, true, item.series.categoryId)
        }
        return TitleHeader(
            item = item,
            genres = genres.distinct().take(3),
            tmdbRating = tmdb?.let { formatScore(it, locale) },
            providerRating = if (tmdb == null) provider?.let(format) else null,
            plot = plots.of(state, item, locale),
            backdropUrl = backdrop(state, item),
            category = category?.takeIf { it.isNotBlank() },
            logoUrl = state.tmdbLogos[item.key],
        )
    }

    /**
     * TMDb's score of [item] as a TV's header shows it and its poster's badge too ([posterScores]): from the pages opened
     * (its first trending match included), else what the device [kept]; null when not known, or 0 (no votes yet).
     */
    fun tmdbScore(state: OndoState, item: ShowcaseItem, kept: TitleMetadata?): Double? =
        (tmdbRating(state, item) ?: kept?.rating)?.average?.takeIf { it > 0 }

    /**
     * TMDb's rating of [item] with its votes, as the featured title's facts and a title's page say it: the score of its
     * badge ([tmdbScore]), what the device [kept] when TMDb did not answer this time.
     */
    private fun shownRating(state: OndoState, item: ShowcaseItem, kept: TitleMetadata?): TmdbRating? =
        (tmdbRating(state, item) ?: kept?.rating)?.takeIf { it.average > 0 }

    /** A score out of 10 as the header and the posters show it: "7.8", "7,8" in French. */
    fun formatScore(value: Double, locale: Locale): String = String.format(locale, "%.1f", value.coerceIn(0.0, 10.0))

    /**
     * TMDb's score of each title the device knows it of, by poster key, formatted ([formatScore]): what the posters'
     * badges show ([com.markedoe.ondo.ui.components.LocalPosterScores]), the same as the header's ([tmdbScore]) for every
     * title. Made off the main thread, once per change of what is known, never per card: a card's badge is one lookup.
     * [only]: those keys alone (Home kept for the next start); null: every title known.
     */
    fun posterScores(state: OndoState, kept: Map<String, TitleMetadata>, locale: Locale, only: Collection<String>? = null): Map<String, String> {
        // The first trending match of a title, as the header takes it ([tmdbRating]), even without a rating.
        val trending = HashMap<String, TrendingMatch>()
        for (match in state.trending) trending.putIfAbsent(match.id, match)
        val keys: Collection<String> = only ?: HashSet<String>(kept.size + state.tmdbRatings.size + trending.size).apply {
            addAll(kept.keys)
            addAll(state.tmdbRatings.keys)
            addAll(trending.keys)
        }
        // Many titles share a score: each value is formatted once.
        val formatted = HashMap<Double, String>()
        val result = HashMap<String, String>(keys.size * 2)
        for (key in keys) {
            val votes = state.tmdbRatings[key] ?: trending[key]?.trending?.rating ?: kept[key]?.rating ?: continue
            val score = votes.average.takeIf { it > 0 } ?: continue
            result[key] = formatted.getOrPut(score) { formatScore(score, locale) }
        }
        return result
    }

    /** A rating out of 10 as half stars out of five stars: 7.4 is three and a half stars. */
    fun halfStars(rating: Double): Int = kotlin.math.floor(rating.coerceIn(0.0, 10.0) + 0.5).toInt()

    /**
     * How far [entry] was watched, for its page's button, its bars and marks: only when Play resumes it (the rule of the
     * start position and of Continue watching, [WatchEntry.isResumable]) or when it is watched; else as never played.
     */
    fun progress(entry: WatchEntry?): WatchProgress? =
        entry?.takeIf { it.isResumable || it.isFinished }?.let { WatchProgress(it.progress.toFloat(), it.minutesLeft, it.isFinished) }

    /**
     * The facts of [item] on one line; TMDb's rating is the one its poster's badge shows ([tmdbScore]): what the device
     * [kept] too. Without its number of votes, which its page says: the line is short, and the score must be whole.
     */
    fun meta(item: ShowcaseItem, state: OndoState, labels: Labels, kept: TitleMetadata? = null): String {
        val details = when (item) {
            is ShowcaseItem.MovieItem -> state.movieDetails[item.movie.id]
            is ShowcaseItem.SeriesItem -> state.seriesDetails[item.series.id]?.info
        }
        val genre = (details?.genre ?: (item as? ShowcaseItem.SeriesItem)?.series?.genre)
            ?.split(",", "/")?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
        return listOfNotNull(
            if (item is ShowcaseItem.MovieItem) labels.movie else labels.series,
            item.year?.toString(),
            ratingFact(details?.rating ?: item.rating, shownRating(state, item, kept), labels.locale, counted = false),
            // Last: a line too short for it all cuts the genre, never the rating.
            genre,
        ).joinToString(" · ")
    }

    /**
     * The facts of a title in the carousel ([meta]), with the day it came out in place of its year, since the carousel
     * goes by it: "Movie · 3 Nov · ★ 7.8 · Drama"; a series says why it is there, "Series · New episode · 3 Nov · …"
     * (its latest episode or season, not the year it started). Without a known day, [meta].
     */
    fun heroMeta(item: ShowcaseItem, state: OndoState, labels: Labels, releaseDay: Long?, kept: TitleMetadata? = null): String {
        val day = releaseDay ?: return meta(item, state, labels, kept)
        val date = runCatching { java.time.format.DateTimeFormatter.ofPattern(labels.dayMonth, labels.locale) }
            .getOrElse { java.time.format.DateTimeFormatter.ofPattern("d MMM", labels.locale) }
            .format(java.time.LocalDate.ofEpochDay(day))
        val year = item.year?.toString()
        val facts = meta(item, state, labels, kept).split(" · ").toMutableList()
        val released = if (item is ShowcaseItem.SeriesItem) listOf(labels.newEpisode, date) else listOf(date)
        // The year, right after the kind, gives way to the day.
        if (year != null && facts.getOrNull(1) == year) facts.removeAt(1)
        facts.addAll(1, released)
        return facts.joinToString(" · ")
    }

    /**
     * Whether the viewer hid Home's carousel (Settings → Row order): Home then starts at its first row, and nothing is
     * picked or fetched for the carousel.
     */
    fun carouselHidden(state: OndoState): Boolean = RowOrder.carouselHidden(state.library.rowOrder(RowOrder.HOME)?.hidden)

    /**
     * [keptRead]: [kept] was read for this catalogue; before that, a selection may still get its titles ([homeRowsToCome]).
     * [day]: what the carousel goes by; [onNextHero] is given the next day's, for Home kept for the next start.
     */
    fun home(
        state: OndoState,
        labels: Labels,
        now: Long,
        kept: Map<String, TitleMetadata> = emptyMap(),
        keptRead: Boolean = true,
        plots: TitlePlots = TitlePlots(),
        day: CarouselDay = CarouselDay(now),
        onNextHero: ((List<HeroPage>) -> Unit)? = null,
    ): HomeUiState {
        // The carousel leaves out the titles watched, as their check mark has them (off the main thread: Home's flow).
        val watched = watchedKeys(state)
        val showcase = showcase(state, kept, watched = watched)
        val playlistId = state.activePlaylistId.orEmpty()
        val hidden = hiddenCategoryIds(state)
        val noCarousel = carouselHidden(state)
        // Hidden: no title is picked for it.
        val heroItems = if (noCarousel) emptyList() else showcase.heroItems(day)
        fun page(item: ShowcaseItem, plot: String?): HeroPage {
            val resumable = (item as? ShowcaseItem.MovieItem)?.let { showcase.progress(defaultVersion(state, it.movie))?.isResumable } == true
            val released = showcase.releaseDay(item)
            return HeroPage(item, heroMeta(item, state, labels, released, kept[item.key]), isFavorite(state, item), resumable, backdrop(state, item) ?: kept[item.key]?.backdropUrl?.takeIf { it !in state.deadBackdrops }, plot, released)
        }
        val hero = heroItems.map { page(it, plots.of(state, it, labels.locale)) }
        if (onNextHero != null && heroItems.isNotEmpty()) onNextHero(showcase.nextHeroItems(day, heroItems).map { page(it, plot = null) })
        val visibleChannels = visibleChannels(state, hidden)
        val favorites = state.library.favorites(playlistId, ItemKind.CHANNEL)
        val recents = state.library.recentChannels(playlistId)
        // The few channels named, not a map of them all.
        val named = favorites.mapTo(HashSet()) { it.itemId }.also { ids -> recents.mapTo(ids) { it.itemId } }
        val channelsById = if (named.isEmpty()) emptyMap() else visibleChannels.filter { it.id in named }.associateBy { it.id }
        val favoriteChannels = favorites.mapNotNull { channelsById[it.itemId] }
        val recentChannels = recents.mapNotNull { channelsById[it.itemId] }
        val channels = favoriteChannels.ifEmpty { recentChannels }.ifEmpty { visibleChannels.asSequence().distinctBy { it.id }.take(ROW_LENGTH).toList() }
        val savedOrder = state.library.rowOrder(RowOrder.HOME)
        // The viewer's order of Home's rows (Settings → Row order); a row they hid never shows.
        val selections = SelectionRows.rows(state, RowOrder.HOME, now, kept, ROW_LENGTH)
        val order = RowOrder.arrange(homeRowKeys(showcase.hasVod, selections.keys.toList()), savedOrder?.order.orEmpty(), savedOrder?.hidden.orEmpty())
            .filter { !it.hidden }.map { it.key }
        return HomeUiState(
            playlistName = state.activePlaylist?.name.orEmpty(),
            updatedAt = state.fetchedAt.takeIf { it > 0 && !state.content.isEmpty },
            now = now,
            hero = hero,
            // Never a title watched, as the carousel ([Showcase.continueWatching]).
            continueWatching = showcase.continueWatching(watched, nextEpisodeDetails(state)).map { resume(it, state, labels.versionWords) },
            myList = showcase.myList(),
            newMovies = showcase.newMovies(now),
            newSeries = showcase.newSeries(now),
            trending = showcase.trending(),
            hasVod = showcase.hasVod,
            order = order,
            selections = selections,
            channels = channels.map { channelRow(it, state, now) },
            channelsAreFavorites = favoriteChannels.isNotEmpty(),
            isLoading = state.isLoading,
            isRestoring = state.isRestoring,
            tagSuggestion = CategoryFilter.suggestion(state, labels.viewerCodes, labels.locale),
            profile = state.activeProfile.takeIf { state.profiles.isNotEmpty() },
            carouselHidden = noCarousel,
        ).let { withRowsLeftOn(it, state, keptRead) }
    }

    /**
     * [home] with whether its rows left on fill by themselves, and may still fill: only for a Home with nothing on it, its
     * carousel hidden, the only one it matters to. Any other stays equal to itself as they fill: no new state to draw.
     */
    fun withRowsLeftOn(home: HomeUiState, state: OndoState, keptRead: Boolean): HomeUiState {
        val order = home.order
        if (!home.carouselHidden || order == null || home.shownRows.isNotEmpty()) return home
        return home.copy(rowsLeftOn = homeRowsLeftOn(state, order), rowsToCome = homeRowsToCome(state, order, keptRead))
    }

    /**
     * Whether one of Home's rows left on ([order]) fills by itself: Trending with a TMDb token that TMDb takes (asked at
     * each start, and again when it could not be reached), or a selection.
     */
    private fun homeRowsLeftOn(state: OndoState, order: List<String>): Boolean = order.any { fillsByItself(state, it) }

    private fun fillsByItself(state: OndoState, key: String): Boolean =
        if (key == RowOrder.TRENDING) state.settings.tmdbToken != null && !state.tmdbRefused else Selections.idOfRow(key) != null

    /**
     * Whether one of those rows may still fill: Trending until TMDb was asked, whatever came of it (never asked for a
     * playlist of channels only: [com.markedoe.ondo.data.OndoRepository.loadTrending]), and a selection until
     * what its titles are picked by is read (what the device kept of them, [keptRead], and the awards for one made of them).
     */
    private fun homeRowsToCome(state: OndoState, order: List<String>, keptRead: Boolean): Boolean = order.any { key ->
        when {
            !fillsByItself(state, key) -> false
            key == RowOrder.TRENDING -> (state.content.movies.isNotEmpty() || state.content.series.isNotEmpty()) && state.trendingAskedFor != state.activePlaylistId
            !keptRead -> true
            else -> state.awardsPending && Selections.idOfRow(key).let { id -> state.library.selections.any { it.id == id && it.tags.any { tag -> tag.startsWith(Selections.AWARD) } } }
        }
    }

    /**
     * The Movies or Series tab. While the catalogue is not read yet (the saved one being read), a card to continue
     * watching still has a title for a TV's header: [keptTitle]'s (the one Home kept from the last start), else one made
     * of what the history holds of it ([standIn]). Once it is read, a title gone from it has none.
     */
    fun vod(
        state: OndoState,
        series: Boolean,
        title: String,
        now: Long = System.currentTimeMillis(),
        kept: Map<String, TitleMetadata> = emptyMap(),
        versionWords: VersionWords = VersionWords(),
        keptTitle: (WatchEntry) -> ShowcaseItem? = { null },
    ): VodUiState = trace(if (series) "Ondo.vod.series" else "Ondo.vod.movies") { vodState(state, series, title, now, kept, versionWords, keptTitle) }

    /**
     * A title made of what the history holds of [entry] (its name and picture), for a TV's header to show a card to
     * continue watching whose title the catalogue does not hold; null for a channel.
     */
    fun standIn(entry: WatchEntry): ShowcaseItem? = when (entry.kind) {
        ItemKind.MOVIE -> ShowcaseItem.MovieItem(Movie(id = entry.itemId, name = entry.title, posterUrl = entry.imageUrl, categoryId = "", streamUrl = ""))
        ItemKind.SERIES -> ShowcaseItem.SeriesItem(Series(id = entry.itemId, name = entry.title, coverUrl = entry.imageUrl, categoryId = ""))
        ItemKind.CHANNEL, ItemKind.PERSON -> null
    }

    /** The rows of a tab's categories (their first [ROW_LENGTH] titles) and its row of the latest titles. */
    internal class Shelves(val byCategory: Map<String, List<ShowcaseItem>>, val all: List<ShowcaseItem>, val allCount: Int) {
        /**
         * The ones last made for a tab: they change with the catalogue and with what is hidden or left out, not with the
         * viewer's progress nor with what TMDb says, which make the tab's state again many times an evening.
         */
        class Kept {
            private class Made(val list: List<Any>, val versions: Any, val hidden: Set<String>, val byName: Set<String>, val watched: Set<String>, val shelves: Shelves)

            @Volatile private var last: Made? = null

            fun of(list: List<Any>, versions: Any, hidden: Set<String>, byName: Set<String>, watched: Set<String>, make: () -> Shelves): Shelves {
                last?.let { if (it.list === list && it.versions === versions && it.hidden == hidden && it.byName == byName && it.watched == watched) return it.shelves }
                shelvesMade.incrementAndGet()
                return make().also { last = Made(list, versions, hidden, byName, watched, it) }
            }

            fun keepOnly(list: List<Any>) {
                if (last?.list !== list) last = null
            }

            fun forget() {
                last = null
            }
        }

        private class Row {
            val items = ArrayList<ShowcaseItem>()
            val groups = IntArray(ROW_LENGTH)
        }

        companion object {
            /** One pass, a card for the titles shown only: a card for each title of a large catalogue was tens of megabytes. */
            fun <T> make(
                list: List<T>, shown: (T) -> Boolean, category: (T) -> String, group: ((T) -> Int)?, addedAt: (T) -> Long?, card: (T) -> ShowcaseItem,
            ): Shelves {
                val rows = LinkedHashMap<String, Row>()
                val seen = java.util.BitSet(list.size)
                val once = ArrayList<T>(list.size)
                for (title in list) {
                    if (!shown(title)) continue
                    // Not grouped, or not in a group: always a title of its own.
                    val own = group?.invoke(title) ?: -1
                    if (own < 0 || !seen[own]) {
                        once += title
                        if (own >= 0) seen.set(own)
                    }
                    val row = rows.getOrPut(category(title)) { Row() }
                    val size = row.items.size
                    if (size == ROW_LENGTH || (own >= 0 && (0 until size).any { row.groups[it] == own })) continue
                    row.groups[size] = own
                    row.items += card(title)
                }
                return Shelves(rows.mapValues { it.value.items }, latest(once, ROW_LENGTH, addedAt).map(card), once.size)
            }
        }
    }

    private val movieShelves = Shelves.Kept()
    private val seriesShelves = Shelves.Kept()

    /** How many times a tab's shelves were made (the tests). */
    internal val shelvesMade = java.util.concurrent.atomic.AtomicInteger()

    private fun vodState(
        state: OndoState,
        series: Boolean,
        title: String,
        now: Long,
        kept: Map<String, TitleMetadata>,
        versionWords: VersionWords,
        keptTitle: (WatchEntry) -> ShowcaseItem?,
    ): VodUiState {
        // What is hidden, worked out once for every row of the tab.
        val hidden = hiddenCategoryIds(state)
        val showcase = showcase(state, hidden = hidden)
        // A panel can list a category twice (same id): one chip and one row each.
        val categories = (if (series) state.content.seriesCategories else state.content.movieCategories).filter { it.id !in hidden }.distinctBy { it.id }
        val watched = hiddenMovieIds(state)
        // A title whose own name carries a hidden language stays out of its category's row, and out of All.
        val byName = CategoryFilter.hiddenTitles(state)
        // Each title once in a category's row, in every category one of its versions is in; All: each once.
        val shelves = if (series) {
            val shows = shows(state)
            seriesShelves.of(state.content.series, shows, hidden, byName.series, emptySet()) {
                Shelves.make(state.content.series, { it.categoryId !in hidden && it.id !in byName.series }, { it.categoryId }, if (shows.isGrouped) shows::groupOf else null, { it.addedAt }) {
                    ShowcaseItem.SeriesItem(it)
                }
            }
        } else {
            val films = films(state)
            movieShelves.of(state.content.movies, films, hidden, byName.movies, watched) {
                Shelves.make(
                    state.content.movies, { it.categoryId !in hidden && it.id !in watched && it.id !in byName.movies }, { it.categoryId },
                    if (films.isGrouped) films::groupOf else null, { it.addedAt },
                ) { ShowcaseItem.MovieItem(it) }
            }
        }
        val rows = categories.mapNotNull { category -> shelves.byCategory[category.id]?.let { CategoryRow(category, it) } }
        val kind = if (series) ItemKind.SERIES else ItemKind.MOVIE
        // The catalogue not read yet: a card's title is not in it for now. Once read, a title not in it is gone (no title).
        val reading = state.isRestoring || state.content.isEmpty
        val saved = state.library.rowOrder(series)
        val selections = SelectionRows.rows(state, if (series) RowOrder.SERIES else RowOrder.MOVIES, now, kept, ROW_LENGTH)
        // The viewer's order (Settings → Row order); a row they hid never shows, nor one a hidden category or language left out.
        val order = RowOrder.arrange(tabRowKeys(categories, series, selections.keys.toList()), saved?.order.orEmpty(), saved?.hidden.orEmpty())
            .filter { !it.hidden }.map { it.key }
        return VodUiState(
            title = title,
            categories = rows.map { it.category },
            // Never a title watched, as Home's row ([watchedKeys]: off the main thread, as the tab is worked out).
            continueWatching = showcase.continueWatching(watchedKeys(state), nextEpisodeDetails(state)).filter { it.kind == kind }.map { entry ->
                resume(entry, state, versionWords).let { card -> if (card.showcase != null || !reading) card else card.copy(showcase = keptTitle(entry) ?: standIn(entry)) }
            },
            myList = showcase.myList().filter { (it is ShowcaseItem.SeriesItem) == series },
            rows = rows,
            awardWinners = rowTitles(state, GridSource.AWARDS, series, now, ROW_LENGTH, showcase, hidden),
            all = shelves.all,
            allCount = shelves.allCount,
            newReleases = rowTitles(state, GridSource.NEW, series, now, ROW_LENGTH, showcase, hidden),
            trending = showcase.trending().filter { (it is ShowcaseItem.SeriesItem) == series },
            order = order,
            selections = selections,
            series = series,
            reading = state.isRestoring || state.isLoading,
            profileId = state.activeProfile.id,
        )
    }

    /**
     * The first [limit] titles of a row Ondo picks ([source]), in the row's order: the row shows the first ones, its See
     * all grid every one ([grid]). Hidden categories and languages, and movies hidden as watched, stay out of both.
     */
    fun rowTitles(
        state: OndoState,
        source: GridSource,
        series: Boolean,
        now: Long,
        limit: Int,
        showcase: Showcase? = null,
        hidden: Set<String> = hiddenCategoryIds(state),
    ): List<ShowcaseItem> =
        when (source) {
            GridSource.NEW -> (showcase ?: showcase(state, hidden = hidden)).let { if (series) it.newSeries(now, limit) else it.newMovies(now, limit) }
            GridSource.AWARDS -> if (series) {
                MovieAwards.seriesWinners(state, hidden, limit, CategoryFilter.hiddenTitles(state).series, shows(state)).map { ShowcaseItem.SeriesItem(it) }
            } else {
                MovieAwards.winners(state, hidden, limit, hiddenMovieIds(state), films(state), alsoLeftOut = CategoryFilter.hiddenTitles(state).movies)
                    .map { ShowcaseItem.MovieItem(it) }
            }
        }

    /**
     * The keys of the rows of the Movies or Series tab ([RowOrder]): the built-in rows, the [selections]' rows
     * (`sel:<id>`), then [categories] in their order.
     */
    fun tabRowKeys(categories: List<MediaCategory>, series: Boolean, selections: List<String> = emptyList()): List<String> =
        RowOrder.builtIns(series) + selections + categories.map { RowOrder.categoryKey(it.id, it.name) }

    /**
     * The keys of Home's rows ([RowOrder]) in their default order: the channels last, or right after My List on a
     * playlist without movies or series ([hasVod] false). No collections row: Android's Home has none (an order saved
     * on an Apple device keeps it in its place).
     */
    fun homeRowKeys(hasVod: Boolean, selections: List<String> = emptyList()): List<String> {
        val builtIns = RowOrder.homeBuiltIns(hasVod, collections = false)
        // The selections' rows (`sel:<id>`) before the channels when they come last.
        val at = if (hasVod) builtIns.indexOf(RowOrder.HOME_CHANNELS).takeIf { it >= 0 } ?: builtIns.size else builtIns.size
        return builtIns.take(at) + selections + builtIns.drop(at)
    }

    /**
     * Settings → Row order: the rows of each tab in the viewer's order, hidden or not. The categories hidden in Settings
     * (or by a hidden language, or adult) are not listed: they never show, whatever the order.
     */
    fun rowOrder(state: OndoState): RowOrderUiState {
        val hidden = hiddenCategoryIds(state)
        val hasVod = state.content.movies.any { it.categoryId !in hidden } || state.content.series.any { it.categoryId !in hidden }
        val savedHome = state.library.rowOrder(RowOrder.HOME)
        // The selections of each tab, by row key: named as the viewer named them.
        fun selections(tab: String) = SelectionRows.of(state, tab).associateBy { Selections.rowKey(it.id) }
        fun entry(row: RowOrder.Row, name: String?, selections: Map<String, SyncSelection>) = selections[row.key]
            ?.let { RowOrderEntry(row.key, null, row.hidden, selection = it) } ?: RowOrderEntry(row.key, name, row.hidden)
        val homeSelections = selections(RowOrder.HOME)
        val home = RowOrder.arrange(homeRowKeys(hasVod, homeSelections.keys.toList()), savedHome?.order.orEmpty(), savedHome?.hidden.orEmpty())
            .map { entry(it, null, homeSelections) }
        fun tab(series: Boolean): List<RowOrderEntry> {
            val categories = (if (series) state.content.seriesCategories else state.content.movieCategories).filter { it.id !in hidden }.distinctBy { it.id }
            val names = categories.associate { RowOrder.categoryKey(it.id, it.name) to it.name }
            val saved = state.library.rowOrder(series)
            val tabSelections = selections(if (series) RowOrder.SERIES else RowOrder.MOVIES)
            return RowOrder.arrange(tabRowKeys(categories, series, tabSelections.keys.toList()), saved?.order.orEmpty(), saved?.hidden.orEmpty())
                .map { entry(it, names[it.key], tabSelections) }
        }
        return RowOrderUiState(
            movies = tab(series = false), series = tab(series = true), home = home,
            carouselHidden = RowOrder.carouselHidden(savedHome?.hidden), profileId = state.activeProfile.id,
        )
    }

    /**
     * The [count] latest additions of [items] (by the provider's date, [addedAt]; those without one after, in the
     * playlist's order), without sorting the whole catalogue: a TV's memory holds no second copy of it.
     */
    internal fun <T> latest(items: List<T>, count: Int, addedAt: (T) -> Long?): List<T> {
        if (count <= 0) return emptyList()
        // Kept sorted, the latest first; an item later in the playlist goes after those of the same date.
        val kept = ArrayList<T>(count + 1)
        val dates = ArrayList<Long>(count + 1)
        for (item in items) {
            val date = addedAt(item) ?: Long.MIN_VALUE
            if (kept.size == count && date <= dates[count - 1]) continue
            var at = kept.size
            while (at > 0 && dates[at - 1] < date) at--
            kept.add(at, item)
            dates.add(at, date)
            if (kept.size > count) {
                kept.removeAt(count)
                dates.removeAt(count)
            }
        }
        return kept
    }

    /**
     * Items of a poster grid, filtered by [filter] (accent and case insensitive), in the order [sort]: a category's, My
     * List's, or every title of a row Ondo picks ([source]; [PosterSort.PLAYLIST] keeps the row's own order).
     */
    fun grid(
        state: OndoState,
        series: Boolean,
        categoryId: String?,
        myList: Boolean,
        filter: String,
        anyType: Boolean = false,
        sort: PosterSort = PosterSort.PLAYLIST,
        source: GridSource? = null,
        now: Long = System.currentTimeMillis(),
        kept: Map<String, TitleMetadata> = emptyMap(),
        /** A selection's titles ([Routes.Grid.selection]), as its row in [selectionTab] picks them. */
        selection: String? = null,
        selectionTab: String? = null,
    ): List<ShowcaseItem> {
        val hidden = hiddenCategoryIds(state)
        val byName = CategoryFilter.hiddenTitles(state)
        val items: List<ShowcaseItem> = when {
            selection != null -> state.library.selection(selection)?.let { SelectionRows.titles(state, it, selectionTab ?: RowOrder.MOVIES, now, kept, Int.MAX_VALUE) }.orEmpty()
            source != null -> rowTitles(state, source, series, now, Int.MAX_VALUE)
            myList -> showcase(state).myList().filter { anyType || (it is ShowcaseItem.SeriesItem) == series }
            series -> shows(state).distinct(state.content.series.filter { it.categoryId !in hidden && it.id !in byName.series && (categoryId == null || it.categoryId == categoryId) })
                .map { ShowcaseItem.SeriesItem(it) }
            else -> {
                val watched = hiddenMovieIds(state)
                films(state).distinct(state.content.movies.filter { it.categoryId !in hidden && it.id !in watched && it.id !in byName.movies && (categoryId == null || it.categoryId == categoryId) })
                    .map { ShowcaseItem.MovieItem(it) }
            }
        }
        val query = TextNormalizer.normalize(filter)
        return sorted(if (query.isEmpty()) items else items.filter { TextNormalizer.normalize(it.title).contains(query) }, sort, sortRatings(state, sort, kept))
    }

    /**
     * TMDb's ratings a sort by rating ranks by, by poster key: those [kept] on the device
     * ([OndoRepository.keptPosterFacts], read again when a page's fill brought more) and of the trending titles. Not the
     * answers of the page's own header as they come: the poster the remote is on would move under it. Null for another
     * order or without the viewer's TMDb token: the provider's rating then, as before.
     */
    fun sortRatings(state: OndoState, sort: PosterSort, kept: Map<String, TitleMetadata>): Map<String, TmdbRating>? {
        if (sort != PosterSort.RATING || state.settings.tmdbToken == null) return null
        val ratings = HashMap<String, TmdbRating>(kept.size * 2)
        kept.forEach { (key, title) -> title.rating?.let { ratings[key] = it } }
        for (match in state.trending) match.trending.rating?.let { ratings.putIfAbsent(match.id, it) }
        return ratings
    }

    /** The titles of the poster grid [route] opens, as [grid] gives them. */
    fun grid(
        state: OndoState,
        route: Routes.Grid,
        filter: String = "",
        sort: PosterSort = PosterSort.PLAYLIST,
        now: Long = System.currentTimeMillis(),
        kept: Map<String, TitleMetadata> = emptyMap(),
    ): List<ShowcaseItem> = grid(
        state, route.series, route.categoryId, route.myList, filter, route.anyType, sort, GridSource.of(route.source), now, kept, route.selection,
        route.selectionTab,
    )

    /**
     * Grid order. Release date: newest year first, titles without a year last, the latest addition first within a
     * year, then by name.
     */
    fun sorted(items: List<ShowcaseItem>, sort: PosterSort, ratings: Map<String, TmdbRating>? = null): List<ShowcaseItem> {
        // One collator per sort, not per comparison (getInstance() is costly, and a sort compares n log n times).
        val collator = java.text.Collator.getInstance().apply { strength = java.text.Collator.PRIMARY }
        val byName = Comparator<ShowcaseItem> { a, b -> collator.compare(a.title, b.title) }
        return when (sort) {
            PosterSort.PLAYLIST -> items
            PosterSort.NAME -> items.sortedWith(byName)
            PosterSort.RECENT -> items.sortedByDescending { it.addedAt ?: Long.MIN_VALUE }
            PosterSort.RELEASE -> items.sortedWith(
                compareByDescending<ShowcaseItem> { it.year ?: Int.MIN_VALUE }
                    .thenByDescending { it.addedAt ?: Long.MIN_VALUE }
                    .then(byName),
            )
            // With the viewer's TMDb token ([sortRatings]), TMDb's weighted rating before the provider's.
            PosterSort.RATING -> if (ratings == null) {
                items.sortedByDescending { it.rating ?: 0.0 }
            } else {
                WeightedRating.ratingOrder(items, tmdb = { ratings[it.key] }, provider = { it.rating }, title = { it.title }, id = { it.key })
            }
        }
    }


    fun categoryName(state: OndoState, series: Boolean, categoryId: String?): String? =
        (if (series) state.content.seriesCategories else state.content.movieCategories).firstOrNull { it.id == categoryId }?.name

    /**
     * Live TV: [favoritesOnly] null when the viewer has chosen nothing yet (on opening, after a profile or a playlist
     * change): My List, or all channels while My List has none that shows.
     */
    fun live(state: OndoState, categoryId: String?, favoritesOnly: Boolean?, now: Long): LiveUiState {
        val selection = liveChannels(state, categoryId, favoritesOnly)
        return LiveUiState(
            categories = selection.categories,
            selectedCategoryId = selection.categoryId,
            showingFavorites = selection.favoritesOnly,
            channels = selection.channels.map { channelRow(it, state, now) },
            favoriteIds = selection.favoriteIds,
            hasFavorites = selection.hasFavorites,
            profileId = state.activeProfile.id,
        )
    }

    /** The channels the player's channel keys go through: all of Live TV, hidden categories left out. */
    fun zappingChannels(state: OndoState): List<Channel> {
        val hidden = hiddenCategoryIds(state)
        return visibleChannels(state, hidden)
    }

    /**
     * The channels of a Live TV choice (My List, a category or all), the categories that have some, the favourites, and
     * the category shown ([categoryId] when it is still among them), whether My List is shown, and whether it has any
     * channel that shows (hidden categories and languages left out).
     */
    private class ChannelSelection(
        val channels: List<Channel>,
        val categories: List<MediaCategory>,
        val favoriteIds: Set<String>,
        val categoryId: String?,
        val favoritesOnly: Boolean,
        val hasFavorites: Boolean,
    )

    private fun liveChannels(state: OndoState, categoryId: String?, chosenFavoritesOnly: Boolean?): ChannelSelection {
        val playlistId = state.activePlaylistId.orEmpty()
        val hidden = hiddenCategoryIds(state)
        val favoriteIds = state.library.favorites(playlistId, ItemKind.CHANNEL).mapTo(HashSet()) { it.itemId }
        val visible = visibleChannels(state, hidden)
        val used = visible.mapTo(HashSet()) { it.categoryId }
        val categories = state.content.liveCategories.filter { it.id in used }.distinctBy { it.id }
        // A category hidden since, or gone with a refresh: all channels again, rather than an empty list with no chip on.
        val shown = categoryId?.takeIf { id -> categories.any { it.id == id } }
        val hasFavorites = visible.any { it.id in favoriteIds }
        // Nothing chosen yet: My List when it has channels, else all of them (never an empty page on opening).
        val favoritesOnly = chosenFavoritesOnly ?: (categoryId == null && hasFavorites)
        val channels = visible.filter {
            when {
                favoritesOnly -> it.id in favoriteIds
                shown != null -> it.categoryId == shown
                else -> true
            }
        }
        return ChannelSelection(channels, categories, favoriteIds, shown, favoritesOnly, hasFavorites)
    }

    /** Rows of the TV guide at most: each row lays out its programmes. Beyond, a note asks to choose a category. */
    const val GUIDE_ROW_LIMIT = 300

    /** Two hours back and twelve ahead, from the half hour. */
    fun guideWindow(now: Long): LongRange {
        val halfHour = 30 * 60_000L
        val start = (now - 2 * 3_600_000L) / halfHour * halfHour
        return start..(start + 14 * 3_600_000L)
    }

    /** The TV guide of the Live TV choice: its channels (at most [GUIDE_ROW_LIMIT]) and their programmes. */
    fun guide(state: OndoState, categoryId: String?, favoritesOnly: Boolean?, now: Long): GuideUiState {
        val selection = liveChannels(state, categoryId, favoritesOnly)
        val window = guideWindow(now)
        val guide = state.guide
        val playlistId = state.activePlaylistId.orEmpty()
        return GuideUiState(
            rows = selection.channels.take(GUIDE_ROW_LIMIT).map { GuideRow(it, guide?.programs(it, window.first, window.last).orEmpty()) },
            total = selection.channels.size,
            start = window.first,
            end = window.last,
            now = now,
            hasGuide = guide != null,
            isLoading = state.isLoading,
            categories = selection.categories,
            selectedCategoryId = selection.categoryId,
            showingFavorites = selection.favoritesOnly,
            reminders = state.library.upcomingReminders(playlistId, now).mapTo(HashSet()) { "${it.channelId}|${it.start}" },
            profileId = state.activeProfile.id,
        )
    }

    /** The My List tab: the movies and series kept (latest addition first), and the channels. */
    fun myList(state: OndoState, now: Long): MyListUiState {
        val hidden = hiddenCategoryIds(state)
        val playlistId = state.activePlaylistId.orEmpty()
        val channelsById = visibleChannels(state, hidden).associateBy { it.id }
        return MyListUiState(
            movies = grid(state, series = false, categoryId = null, myList = true, filter = ""),
            series = grid(state, series = true, categoryId = null, myList = true, filter = ""),
            channels = state.library.favorites(playlistId, ItemKind.CHANNEL).mapNotNull { channelsById[it.itemId] }.map { channelRow(it, state, now) },
            collections = collectionRows(state, hidden),
            people = people(state.library.favorites),
            profileId = state.activeProfile.id,
        )
    }

    /** The people kept (actors and directors), latest addition first. */
    private fun people(items: List<Favorite>): List<PersonRow> =
        items.filter { it.kind == ItemKind.PERSON }.sortedByDescending { it.addedAt }.map { PersonRow(it.title, it.imageUrl) }

    /** The collections, each with the number of its items the collection page shows. */
    private fun collectionRows(state: OndoState, hidden: Set<String>): List<CollectionRow> {
        val playlistId = state.activePlaylistId.orEmpty()
        val byName = CategoryFilter.hiddenTitles(state)
        val shown by lazy {
            mapOf(
                ItemKind.MOVIE to state.content.movies.filter { it.categoryId !in hidden && it.id !in byName.movies }.mapTo(HashSet()) { it.id },
                ItemKind.SERIES to state.content.series.filter { it.categoryId !in hidden && it.id !in byName.series }.mapTo(HashSet()) { it.id },
                ItemKind.CHANNEL to visibleChannels(state, hidden).mapTo(HashSet()) { it.id },
            )
        }
        return state.collections.map { list ->
            CollectionRow(
                list.id, list.name, list.items.count { it.kind == ItemKind.PERSON || (it.playlistId == playlistId && it.itemId in shown.getValue(it.kind)) },
                shared = state.isShared(list.id),
            )
        }
    }

    /** A collection's items the playlist has, in the order they were added; null once it is deleted. */
    fun collection(state: OndoState, id: String, now: Long): CollectionUiState? {
        val list = state.collections.firstOrNull { it.id == id } ?: return null
        val shared = state.isShared(id)
        val playlistId = state.activePlaylistId.orEmpty()
        val hidden = hiddenCategoryIds(state)
        val byName = CategoryFilter.hiddenTitles(state)
        fun order(kind: ItemKind): Map<String, Int> =
            list.items.filter { it.playlistId == playlistId && it.kind == kind }.withIndex().associate { it.value.itemId to it.index }
        val movies = order(ItemKind.MOVIE)
        val series = order(ItemKind.SERIES)
        val channels = order(ItemKind.CHANNEL)
        return CollectionUiState(
            id = list.id,
            name = list.name,
            movies = state.content.movies.filter { it.id in movies && it.categoryId !in hidden && it.id !in byName.movies }.sortedBy { movies[it.id] }.map { ShowcaseItem.MovieItem(it) },
            series = shows(state).distinct(state.content.series.filter { it.id in series && it.categoryId !in hidden && it.id !in byName.series }.sortedBy { series[it.id] })
                .map { ShowcaseItem.SeriesItem(it) },
            channels = visibleChannels(state, hidden).filter { it.id in channels }.sortedBy { channels[it.id] }.map { channelRow(it, state, now) },
            people = list.items.filter { it.kind == ItemKind.PERSON }.map { PersonRow(it.title, it.imageUrl) },
            shared = shared,
            // A Kids profile sees a shared collection (without what its rules hide) and changes nothing of it.
            canEdit = !shared || state.canEditShared,
            // The switch shows once there are two profiles (or the collection is shared), never in a Kids profile.
            canShare = state.canEditShared && (state.profiles.size > 1 || shared),
        )
    }

    /** The collections, ticked when they hold this item of the current playlist ([ids]: a series by any of its versions). */
    fun collectionChoices(state: OndoState, kind: ItemKind, itemId: String, ids: List<String> = listOf(itemId)): List<CollectionChoice> {
        val playlistId = if (kind == ItemKind.PERSON) Favorite.ANY_PLAYLIST else state.activePlaylistId.orEmpty()
        // A Kids profile cannot add to the shared collections: only its own are offered.
        return state.collections.filter { state.canEditShared || !state.isShared(it.id) }
            .map { list -> CollectionChoice(list.id, list.name, ids.any { list.contains(playlistId, kind, it) }, shared = state.isShared(list.id)) }
    }

    fun channelRow(channel: Channel, state: OndoState, now: Long): ChannelRow {
        val guide = state.guide ?: return ChannelRow(channel, null, null, null)
        val current = guide.current(channel, now)
        // The programme on now comes first in `upcoming`; in a gap, the next one does.
        val next = guide.upcoming(channel, now, 2).firstOrNull { it != current }
        return ChannelRow(channel, current?.title, current?.progress(now)?.toFloat(), next?.title)
    }

    /**
     * The keys ([ShowcaseItem.key]) of the titles watched in the current playlist: the movies (every version of a film
     * once one is) and the series whose episodes, as known (the provider's seasons, else the playlist's own list), are all
     * watched; a series of several versions (every version's key) once its version watched last is. Made once per change
     * of the history, the catalogue or the seasons known, off the main thread ([films]): each thumbnail's badge is a lookup
     * in it ([LocalWatchedTitles]).
     */
    fun watchedKeys(state: OndoState): Set<String> {
        val watched = state.library.watchedTitles(state.activePlaylistId.orEmpty())
        if (watched.movies.isEmpty() && watched.episodes.isEmpty()) return emptySet()
        val keys = HashSet<String>()
        watched.movies.forEach { keys.add("m-$it") }
        if (watched.movies.isNotEmpty()) films(state).expand(watched.movies).forEach { keys.add("m-$it") }
        val missing = watched.episodes.keys.filterTo(HashSet()) { it !in state.seriesDetails }
        val listed = if (missing.isEmpty()) emptyMap() else state.content.series.asSequence()
            .filter { it.id in missing && it.episodes.isNotEmpty() }
            .associate { series -> series.id to series.episodes.map { it.id } }
        for (seriesId in watched.episodes.keys) {
            val known = state.seriesDetails[seriesId]?.seasons?.flatMap { season -> season.episodes.map { it.id } } ?: listed[seriesId] ?: continue
            if (watched.isSeriesWatched(seriesId, known)) keys.add("s-$seriesId")
        }
        // A series of several versions is watched as its version watched last is: not as a film, whose versions are the
        // same content. A series' versions are other provider series, with their own episodes (one ahead, one with season
        // 1 only): one watched to its end says nothing of the others, unless it is the one the viewer is on. Among the
        // versions the viewer can see, as [defaultSeriesVersion] takes the one its card opens.
        val series = keys.mapNotNullTo(HashSet()) { key -> key.removePrefix("s-").takeIf { key.startsWith("s-") } }
        if (series.isEmpty()) return keys
        val shows = shows(state)
        if (!shows.isGrouped) return keys
        val byId = index(state.content).series
        val latest = latestSeriesWatch(state)
        val hidden = hiddenCategoryIds(state)
        val byName = CategoryFilter.hiddenTitles(state).series
        fun visible(show: Series) = show.categoryId !in hidden && show.id !in byName
        val groups = series.mapNotNull { id ->
            val show = byId[id]?.takeIf(::visible) ?: return@mapNotNull null
            val all = shows.versions(show)
            Triple(id, all.filter(::visible), all).takeIf { it.second.size > 1 }
        }
        // A version watched to its end that is not the one watched last: not watched as the series.
        for ((id, shown) in groups) if (versionWatchedLast(shown.map { it.id }, latest) != id) keys.remove("s-$id")
        // The one watched last, watched: the series is, every version's card.
        for ((id, shown, all) in groups) if (versionWatchedLast(shown.map { it.id }, latest) == id) all.forEach { keys.add("s-${it.id}") }
        return keys
    }

    /** The last time each series of the current playlist was watched (its latest history entry), by series id. */
    internal fun latestSeriesWatch(state: OndoState): Map<String, Long> {
        val playlistId = state.activePlaylistId.orEmpty()
        val latest = HashMap<String, Long>()
        for (entry in state.library.history) {
            if (entry.kind != ItemKind.SERIES || entry.playlistId != playlistId) continue
            if (entry.lastWatchedAt > (latest[entry.itemId] ?: Long.MIN_VALUE)) latest[entry.itemId] = entry.lastWatchedAt
        }
        return latest
    }

    /**
     * The version of a series watched last ([versions], its versions' ids; [latest], [latestSeriesWatch]): the one its card
     * opens and its page shows ([defaultSeriesVersion]'s first rule), so the one whose state the series has. Null when
     * none was watched; the first in catalogue order of a tie.
     */
    internal fun versionWatchedLast(versions: List<String>, latest: Map<String, Long>): String? {
        var best: String? = null
        var at = Long.MIN_VALUE
        for (version in versions) {
            val time = latest[version] ?: continue
            if (best == null || time > at) {
                best = version
                at = time
            }
        }
        return best
    }

    /** The keys ([ShowcaseItem.key]) of the movies and series in My List, for the current playlist. */
    /** A film is in My List when one of its versions is: every version's key then. Main thread ([filmsIfReady]). */
    fun myListKeys(state: OndoState): Set<String> {
        val playlistId = state.activePlaylistId.orEmpty()
        val movies = HashSet<String>()
        val series = HashSet<String>()
        val keys = state.library.favorites.mapNotNullTo(HashSet()) { favorite ->
            when {
                favorite.playlistId != playlistId -> null
                favorite.kind == ItemKind.MOVIE -> {
                    movies.add(favorite.itemId)
                    "m-" + favorite.itemId
                }
                favorite.kind == ItemKind.SERIES -> {
                    series.add(favorite.itemId)
                    "s-" + favorite.itemId
                }
                else -> null
            }
        }
        filmsIfReady(state).expand(movies).forEach { keys.add("m-$it") }
        showsIfReady(state).expand(series).forEach { keys.add("s-$it") }
        return keys
    }

    /** Whether the item is in My List: a film when one of its versions is. Main thread too ([filmsIfReady]). */
    fun isFavorite(state: OndoState, item: ShowcaseItem): Boolean {
        val playlistId = state.activePlaylistId.orEmpty()
        return when (item) {
            is ShowcaseItem.MovieItem -> visibleVersions(state, item.movie, filmsIfReady(state)).any { state.library.isFavorite(playlistId, ItemKind.MOVIE, it.id) }
            is ShowcaseItem.SeriesItem -> visibleSeriesVersions(state, item.series, showsIfReady(state)).any { state.library.isFavorite(playlistId, ItemKind.SERIES, it.id) }
        }
    }

    /**
     * The YouTube id of a trailer as the provider gives it: the id alone, or a YouTube address (watch, youtu.be,
     * embed, shorts). Null for anything else: no button rather than a broken one.
     */
    fun youTubeId(trailer: String?): String? {
        val text = trailer?.trim().orEmpty()
        if (YOUTUBE_ID.matches(text)) return text
        return YOUTUBE_ADDRESS.find(text)?.groupValues?.get(1)
    }

    private val YOUTUBE_ID = Regex("[A-Za-z0-9_-]{11}")
    private val YOUTUBE_ADDRESS = Regex(
        """^(?:https?://)?(?:(?:www|m)\.)?(?:youtube(?:-nocookie)?\.com/(?:watch\?(?:[^#]*&)?v=|embed/|shorts/|v/)|youtu\.be/)([A-Za-z0-9_-]{11})(?![A-Za-z0-9_-])""",
    )

    /**
     * A movie's page: its details, and its film's versions as badges ([MovieDetailUiState.versions]) with [selected] (one
     * the viewer picked on the page), else the default version ([defaultVersion]), the one Play plays and whose progress
     * shows. [kept]: what the device kept of TMDb's answers, by poster key.
     */
    fun movieDetail(
        state: OndoState,
        movie: Movie,
        locale: Locale = Locale.getDefault(),
        selected: String? = null,
        versionWords: VersionWords = VersionWords(),
        specWords: StreamSpecs.Words = StreamSpecs.Words(),
        kept: Map<String, TitleMetadata> = emptyMap(),
        plots: TitlePlots = TitlePlots(),
    ): MovieDetailUiState {
        val showcase = showcase(state)
        val item = ShowcaseItem.MovieItem(movie)
        val versions = visibleVersions(state, movie)
        // Read once for the version selected and the one that tells of the film.
        val ranks = languageRanks(state, versions)
        val version = selected?.let { id -> versions.firstOrNull { it.id == id } } ?: defaultVersion(state, movie, versions, ranks)
        val (specBadges, specDescription) = specBadges(state, version, versions, specWords)
        val told = toldMovie(state, movie, versions, ranks)
        val details = toldDetails(state, movie, told)
        return MovieDetailUiState(
            specBadges = specBadges,
            specDescription = specDescription,
            item = item,
            told = told,
            details = details,
            plot = plots.of(state, item, locale, told),
            backdropUrl = backdrop(state, item),
            logoUrl = state.tmdbLogos[item.key],
            trailer = youTubeId(details?.trailerYouTubeId) ?: state.tmdbTrailers[item.key],
            faces = state.tmdbFaces[item.key].orEmpty(),
            votes = shownRating(state, item, kept[item.key]),
            progress = progress(resumeEntry(state, version, versions)),
            // A film is watched once one of its versions is.
            watched = films(state).versions(movie).any { showcase.progress(it)?.isFinished == true },
            inMyList = isFavorite(state, item),
            versions = versionChips(state, versions, versionWords),
            version = version,
            similar = showcase.similarMovies(movie, related = state.tmdbRelated[item.key].orEmpty().mapNotNull { (it as? TrendingMatch.MovieMatch)?.movie }) { state.movieDetails[it] }
                .map { ShowcaseItem.MovieItem(it) },
            awards = MovieAwards.rows(state, movie, locale),
            collections = collectionChoices(state, ItemKind.MOVIE, movie.id),
        )
    }

    /**
     * A series' page: its versions as badges ([SeriesDetailUiState.versions]) with [selected] (one the viewer picked on the
     * page), else the default version ([defaultSeriesVersion]); the page shows that version's seasons, episodes and
     * progress, and its Play, My List and marks act on it. [kept]: what the device kept of TMDb's answers, by poster key.
     */
    fun seriesDetail(
        state: OndoState,
        listed: Series,
        selectedSeason: Int?,
        error: String?,
        locale: Locale = Locale.getDefault(),
        selected: String? = null,
        versionWords: VersionWords = VersionWords(),
        kept: Map<String, TitleMetadata> = emptyMap(),
        plots: TitlePlots = TitlePlots(),
    ): SeriesDetailUiState {
        val showcase = showcase(state)
        val versions = visibleSeriesVersions(state, listed)
        val series = selected?.let { id -> versions.firstOrNull { it.id == id } } ?: defaultSeriesVersion(state, listed, versions)
        val item = ShowcaseItem.SeriesItem(series)
        // The provider's episodes as they came (they are saved), shown with their own titles, TMDb's stills where the
        // provider has none, and an episode named by nothing in the app's words.
        val details = state.seriesDetails[series.id]?.let { state.shownDetails(series, it) }
        val next = details?.let { showcase.nextEpisode(series, it) }
        val episodeProgress = details?.seasons.orEmpty().flatMap { it.episodes }
            .mapNotNull { episode -> progress(showcase.progress(series, episode))?.let { episode.id to it } }
            .toMap()
        // A panel can list an episode twice in a season (kept so in the details on disk): each row once.
        val seasons = details?.seasons.orEmpty().map { season -> season.copy(episodes = season.episodes.distinctBy { it.id }) }
        return SeriesDetailUiState(
            item = item,
            details = details?.info,
            plot = plots.of(state, item, locale),
            backdropUrl = backdrop(state, item),
            logoUrl = state.tmdbLogos[item.key],
            trailer = youTubeId(details?.info?.trailerYouTubeId) ?: state.tmdbTrailers[item.key],
            faces = state.tmdbFaces[item.key].orEmpty(),
            votes = shownRating(state, item, kept[item.key]),
            seasons = seasons,
            selectedSeason = selectedSeason ?: next?.second?.number,
            next = next?.first,
            nextProgress = next?.first?.let { episodeProgress[it.id] },
            episodeProgress = episodeProgress,
            // Watched once every episode of the version shown is (its seasons as the provider lists them, each once): never
            // through another version, whose episodes are not these. Its Mark as Unwatched unmarks this version only.
            watched = state.seriesDetails[series.id]?.let { raw ->
                state.library.watchedTitles(state.activePlaylistId.orEmpty()).isSeriesWatched(series.id, raw.seasons.flatMap { season -> season.episodes.map { it.id } })
            } == true,
            inMyList = isFavorite(state, item),
            similar = showcase.similarSeries(series, related = state.tmdbRelated[item.key].orEmpty().mapNotNull { (it as? TrendingMatch.SeriesMatch)?.series }) { state.seriesDetails[it]?.info }
                .map { ShowcaseItem.SeriesItem(it) },
            versions = seriesVersionChips(state, versions, versionWords),
            error = error,
            awards = MovieAwards.rows(state, series, locale),
            collections = collectionChoices(state, ItemKind.SERIES, series.id, versions.map { it.id }),
        )
    }

    fun settings(state: OndoState, version: String, syncDevices: List<SyncDevice> = emptyList(), kindLabel: (Boolean) -> String): SettingsUiState = SettingsUiState(
        canChangeRowOrder = !state.activeProfile.isKids,
        playlists = state.playlists.map { playlist ->
            val host = runCatching { java.net.URI(playlist.url.trim()).host }.getOrNull()
            val active = playlist.id == state.activePlaylistId
            PlaylistSummary(
                playlist.id, playlist.name, listOfNotNull(kindLabel(playlist.isXtream), host).joinToString(" · "), active, playlist.isXtream,
                updatedAt = state.fetchedAt.takeIf { active && it > 0 && !state.content.isEmpty },
                refreshWaits = active && state.refreshWaits,
            )
        },
        showAdultCategories = state.settings.showAdultCategories,
        updateAwards = state.settings.updateAwards,
        prepareAhead = state.settings.prepareAhead,
        liveBuffer = state.settings.liveBuffer,
        vodBuffer = state.settings.vodBuffer,
        matchFrameRate = state.settings.matchFrameRate,
        reserveStorage = state.settings.reserveStorage,
        trackDefaults = profileTrackDefaults(state.library, state.activeProfile.isMain, state.settings)
            ?: com.markedoe.ondo.core.playback.TrackDefaults(),
        autoRefreshHours = state.settings.autoRefreshHours,
        version = version,
        isRefreshing = state.isLoading,
        hideWatchedMovies = state.settings.hideWatchedMovies,
        groupVersions = state.settings.groupVersions,
        syncOnLocalNetwork = state.settings.syncOnLocalNetwork,
        syncDevices = if (state.settings.syncOnLocalNetwork) syncDevices else emptyList(),
        lastCrash = state.lastCrash,
        hasTmdbToken = state.settings.tmdbToken != null,
        tmdbRefused = state.tmdbRefused,
    )

    /**
     * The genres of a genre field ("Drama, Thriller", "Action / Adventure"), each once ("Action & Adventure, Adventure"),
     * its HTML references decoded first ("Action &amp; Adventure" is no "amp; Adventure"): [Genres.split].
     */
    fun genres(field: String?): List<String> = Genres.split(field)

    /**
     * The titles of the playlist sharing a value of a movie's or a series' page, hidden categories left out, in
     * [sort]'s order; [PosterSort.PLAYLIST] keeps the page's own (winners first for an award, the newest for a year or a
     * festival, by name for a genre). [found]: the genre's titles found beyond the pages opened
     * ([com.markedoe.ondo.data.OndoRepository.genreTitles]), sorted with the others.
     */
    fun browse(
        state: OndoState,
        kind: BrowseKind,
        value: String,
        locale: Locale = Locale.getDefault(),
        found: List<TrendingMatch> = emptyList(),
        sort: PosterSort = PosterSort.PLAYLIST,
        kept: Map<String, TitleMetadata> = emptyMap(),
    ): BrowseUiState {
        val page = browsePage(state, kind, value, locale, found)
        if (sort == PosterSort.PLAYLIST) return page
        val ratings = sortRatings(state, sort, kept)
        return page.copy(movies = sorted(page.movies, sort, ratings), series = sorted(page.series, sort, ratings))
    }

    private fun browsePage(state: OndoState, kind: BrowseKind, value: String, locale: Locale, found: List<TrendingMatch>): BrowseUiState {
        val hidden = hiddenCategoryIds(state)
        val watched = hiddenMovieIds(state)
        val byName = CategoryFilter.hiddenTitles(state)
        val movies = state.content.movies.filter { it.categoryId !in hidden && it.id !in watched && it.id !in byName.movies }
        val series = state.content.series.filter { it.categoryId !in hidden && it.id !in byName.series }
        val awards = MovieAwards.of(state)
        val seriesAwards = MovieAwards.ofSeries(state)
        val films = films(state)
        // Each film once, the first of its versions in the page's order standing for it.
        fun items(list: List<Movie>) = films.distinct(list).map { ShowcaseItem.MovieItem(it) }
        // Each series once, likewise.
        val shows = shows(state)
        fun shownSeries(list: List<Series>) = shows.distinct(list).map { ShowcaseItem.SeriesItem(it) }
        return when (kind) {
            BrowseKind.AWARD -> {
                val award = state.awards.award(value)
                val language = if (locale.language == "zh") "zh-Hans" else locale.language
                // Winners first, then the most recent.
                val found = movies.mapNotNull { movie -> awards[movie.id]?.firstOrNull { it.awardId == value }?.let { movie to it } }
                    .sortedWith(compareByDescending<Pair<Movie, AwardsCatalogue.Entry>> { it.second.won }.thenByDescending { it.second.year }.thenBy { it.first.name })
                val foundSeries = series.mapNotNull { show -> seriesAwards[show.id]?.firstOrNull { it.awardId == value }?.let { show to it } }
                    .sortedWith(compareByDescending<Pair<Series, AwardsCatalogue.Entry>> { it.second.won }.thenByDescending { it.second.year }.thenBy { it.first.name })
                BrowseUiState(
                    kind, value, award?.name(language) ?: value, movies = items(found.map { it.first }),
                    series = shownSeries(foundSeries.map { it.first }), festival = award?.group,
                )
            }
            BrowseKind.FESTIVAL -> {
                val found = movies.filter { movie -> awards[movie.id].orEmpty().any { state.awards.award(it.awardId)?.group == value } }
                val foundSeries = series.filter { show -> seriesAwards[show.id].orEmpty().any { state.awards.award(it.awardId)?.group == value } }
                BrowseUiState(
                    kind, value, movies = sorted(items(found), PosterSort.RELEASE),
                    series = sorted(shownSeries(foundSeries), PosterSort.RELEASE),
                )
            }
            BrowseKind.YEAR -> {
                val year = value.toIntOrNull()
                BrowseUiState(
                    kind, value,
                    movies = sorted(items(movies.filter { it.year == year }), PosterSort.RELEASE),
                    series = sorted(shownSeries(series.filter { it.year == year }), PosterSort.RELEASE),
                )
            }
            BrowseKind.GENRE -> {
                // The genre in any language ([Genres]): "Aventure" opens the titles of "Adventure" and "Abenteuer" too.
                val wanted = Genres.keys(value)
                fun has(field: String?) = wanted.isNotEmpty() && Genres.keys(field).containsAll(wanted)
                // A movie's genre is known once its page was opened; a series' comes with the catalogue. TMDb's genres
                // (kept on the device, or its most popular titles of the genre) add those of the pages never opened.
                val foundMovies = found.mapNotNullTo(HashSet()) { (it as? TrendingMatch.MovieMatch)?.movie?.id }
                val foundSeries = found.mapNotNullTo(HashSet()) { (it as? TrendingMatch.SeriesMatch)?.series?.id }
                BrowseUiState(
                    kind, value,
                    movies = sorted(items(movies.filter { it.id in foundMovies || has(state.movieDetails[it.id]?.genre) }), PosterSort.NAME),
                    series = sorted(
                        shownSeries(series.filter { it.id in foundSeries || has(it.genre) || has(state.seriesDetails[it.id]?.info?.genre) }),
                        PosterSort.NAME,
                    ),
                )
            }
        }
    }

    /**
     * The movies and series whose opened page names this person (cast or director), and the series whose list entry
     * does (series lists name their cast; movie lists do not), newest first; each once, one title per language included
     * ([CreditedTitles]). [listed]: the series whose list entry names the person ([seriesListing]), when read already.
     */
    fun person(
        state: OndoState,
        name: String,
        online: List<TrendingMatch>? = null,
        kept: List<TrendingMatch> = emptyList(),
        listed: Set<String> = seriesListing(state.content, name),
    ): PersonUiState {
        val hidden = hiddenCategoryIds(state)
        val byName = CategoryFilter.hiddenTitles(state)
        val person = People.Person(name)
        fun names(details: MediaDetails) = person.isIn(details.cast) || person.isIn(details.director)
        val movieIds = state.movieDetails.filterValues(::names).keys
        val seriesIds = state.seriesDetails.filterValues { names(it.info) }.keys
        val watched = hiddenMovieIds(state)
        // The titles TMDb credits the person with that the playlist has: asked with the viewer's token, and those
        // kept on the device.
        val credited = online.orEmpty() + kept
        val onlineMovies = credited.mapNotNullTo(HashSet()) { (it as? TrendingMatch.MovieMatch)?.movie?.id }
        val onlineSeries = credited.mapNotNullTo(HashSet()) { (it as? TrendingMatch.SeriesMatch)?.series?.id }
        val movieWorks = LinkedHashMap<String, Int>()
        val seriesWorks = LinkedHashMap<String, Int>()
        for (match in credited) when (match) {
            is TrendingMatch.MovieMatch -> movieWorks.credit(match.movie.id, match.trending.id)
            is TrendingMatch.SeriesMatch -> seriesWorks.credit(match.series.id, match.trending.id)
        }
        val films = films(state)
        val shows = shows(state)
        val movies = state.content.movies
            .filter { (it.id in movieIds || it.id in onlineMovies) && it.categoryId !in hidden && it.id !in watched && it.id !in byName.movies }
            .distinctBy { it.id }
            .let(films::distinct)
            .let { if (films.isGrouped) CreditedTitles.oncePerWork(it, films::versions, Movie::id, Movie::tmdbId, movieWorks) else it }
            .map { ShowcaseItem.MovieItem(it) }
        val series = state.content.series.filter { show ->
            show.categoryId !in hidden && show.id !in byName.series &&
                (show.id in seriesIds || show.id in onlineSeries || show.id in listed)
        }
            .distinctBy { it.id }
            .let(shows::distinct)
            .let { if (shows.isGrouped) CreditedTitles.oncePerWork(it, shows::versions, Series::id, Series::tmdbId, seriesWorks) else it }
            .map { ShowcaseItem.SeriesItem(it) }
        val keptPerson = state.library.favorites.firstOrNull { it.kind == ItemKind.PERSON && it.itemId == name.trim() }
        val face = TextNormalizer.normalize(name)
        return PersonUiState(
            name,
            sorted(movies, PosterSort.RELEASE),
            sorted(series, PosterSort.RELEASE),
            searchedOnline = online != null,
            hasTmdbToken = state.settings.tmdbToken != null,
            photoUrl = keptPerson?.imageUrl ?: state.tmdbFaces.values.firstNotNullOfOrNull { it[face] },
            inMyList = keptPerson != null,
            collections = collectionChoices(state, ItemKind.PERSON, name.trim()),
        )
    }

    /** The first work known of a title is kept: TMDb's answer comes before what the device kept. */
    private fun LinkedHashMap<String, Int>.credit(id: String, work: Int) {
        if ((this[id] ?: 0) == 0) this[id] = work
    }

    /**
     * The series whose list entry names this person (cast or director): the whole list is read, a moment on a large
     * catalogue. A person's page reads it once and shows the rest meanwhile ([personPage]).
     */
    fun seriesListing(content: PlaylistContent, name: String, checkActive: () -> Unit = {}): Set<String> {
        val person = People.Person(name)
        val found = HashSet<String>()
        content.series.forEachIndexed { row, show ->
            if (row and 255 == 0) checkActive()
            if (person.isIn(show.cast) || person.isIn(show.director)) found += show.id
        }
        return found
    }

    /** Normalised titles, built once per catalogue (see [of]). */
    /**
     * What Search looks through: not the hidden categories, nor a title or channel whose own name starts or ends with a
     * hidden language tag ("|DE| …" in a category of no language), nor a title described in a hidden language in a
     * category of no language ([CategoryFilter.hiddenTitles]).
     */
    class SearchIndex(
        content: PlaylistContent,
        private val hidden: Set<String>,
        private val hiddenTags: Set<String> = emptySet(),
        /** The versions of the films: every version is searched by its own words, each film found once. */
        val films: FilmVersions = FilmVersions.none(),
        /** The versions of the series, likewise: each series found once. */
        val shows: SeriesVersions = SeriesVersions.NONE,
    ) {
        private fun shown(categoryId: String, name: String) =
            categoryId !in hidden && !CategoryTags.isHiddenByName(name, hiddenTags)

        private val byName = CategoryFilter.hiddenTitles(content, hiddenTags)

        // Every version, found by its own title and year; a search keeps each film once ([search]).
        val movies = content.movies.filter { it.categoryId !in hidden && it.id !in byName.movies }.map { TextNormalizer.normalize(it.name) to it }
        val series = content.series.filter { it.categoryId !in hidden && it.id !in byName.series }.map { TextNormalizer.normalize(it.name) to it }
        val channels = content.channels.filter { shown(it.categoryId, it.name) && !CategoryFilter.isHeader(it.name) }.map { TextNormalizer.normalize(it.name) to it }

        /** Release years of the movies and series, newest first (the filter's choices). */
        val years: List<Int> = (movies.mapNotNull { it.second.year } + series.mapNotNull { it.second.year }).distinct().sortedDescending()
        /** Every movie shown, each version of a film included (the people of the pages opened). */
        val movieIds: Set<String> = movies.mapTo(HashSet()) { it.second.id }
        val seriesIds: Set<String> = series.mapTo(HashSet()) { it.second.id }

        /** Actors and directors of the series shown (movie lists give no cast). */
        val people = PeopleIndex(series.flatMap { (_, it) -> listOf(it.cast, it.director) })

        companion object {
            /** A catalogue (the same object, not an equal one) with its hidden categories and tags and its versions. */
            private class Key(val content: PlaylistContent, val hidden: Set<String>, val hiddenTags: Set<String>, val films: FilmVersions, val shows: SeriesVersions) {
                override fun equals(other: Any?) =
                    other is Key && other.content === content && other.hidden == hidden && other.hiddenTags == hiddenTags && other.films === films &&
                        other.shows === shows
                override fun hashCode() =
                    (((System.identityHashCode(content) * 31 + hidden.hashCode()) * 31 + hiddenTags.hashCode()) * 31 + System.identityHashCode(films)) * 31 +
                        System.identityHashCode(shows)
            }

            /**
             * The last few indexes, the most recently used kept: another search on another thread (another catalogue,
             * other hidden categories) does not throw away the one Search is about to use again.
             */
            private val cached = object : LinkedHashMap<Key, SearchIndex>(8, 0.75f, true) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, SearchIndex>?) = size > CACHED_INDEXES
            }

            /**
             * The index of this catalogue, these hidden categories and tags and these versions: coming back to Search does
             * not build it again.
             */
            /** The index Search uses for [state]: its hidden categories and tags, each film once when "Group versions" is on. */
            fun of(state: OndoState): SearchIndex =
                of(state.content, UiMappers.hiddenCategoryIds(state), state.library.hiddenTags, UiMappers.films(state), UiMappers.shows(state))

            fun of(
                content: PlaylistContent,
                hidden: Set<String>,
                hiddenTags: Set<String> = emptySet(),
                films: FilmVersions = noFilms,
                shows: SeriesVersions = SeriesVersions.NONE,
            ): SearchIndex {
                val key = Key(content, hidden, hiddenTags, films, shows)
                synchronized(cached) { cached[key]?.let { return it } }
                val index = SearchIndex(content, hidden, hiddenTags, films, shows)
                synchronized(cached) { return cached.getOrPut(key) { index } }
            }

            internal fun keepOnly(content: PlaylistContent) {
                synchronized(cached) { cached.keys.removeAll { it.content !== content } }
            }

            internal fun forget() {
                synchronized(cached) { cached.clear() }
            }

            /** No versions grouped, one object for all: the key compares versions by identity. */
            private val noFilms = FilmVersions.none()

            // Two: an index holds every title of a catalogue, and a big one weighs on a TV's memory.
            private const val CACHED_INDEXES = 2
        }
    }

    /**
     * Actors and directors whose name matches a search: from the pages already opened, then the series lists; only the
     * pages of titles still shown (one opened before its category was hidden names nobody).
     */
    fun people(index: SearchIndex, state: OndoState, query: String): List<String> {
        val opened = PeopleIndex(
            state.movieDetails.filterKeys { it in index.movieIds }.values.flatMap { listOf(it.cast, it.director) } +
                state.seriesDetails.filterKeys { it in index.seriesIds }.values.flatMap { listOf(it.info.cast, it.info.director) },
        )
        val seen = HashSet<String>()
        return (opened.names(query) + index.people.names(query)).filter { seen.add(TextNormalizer.normalize(it)) }.take(20)
    }

    /** Most movies and series listed by a filtered search (it lists the whole playlist when the query is empty). */
    const val FILTERED_LIMIT = 1_000

    /**
     * Every word of the query is found in the title ("dark kni" finds "The Dark Knight", "dust" finds "Stardust"). With filters,
     * only movies and series released in those years, or movies of that festival or ceremony, are listed, newest
     * first; an empty query then lists all of them. [checkCancelled] is called while going through the titles: it
     * throws to stop a search that a newer query replaced.
     */
    fun search(
        index: SearchIndex,
        query: String,
        state: OndoState,
        now: Long,
        filters: SearchFilters = SearchFilters(),
        limit: Int = 60,
        checkCancelled: () -> Unit = {},
        /** False: titles and channels only, the people left for a second pass (they take longer to find). */
        withPeople: Boolean = true,
    ): SearchUiState {
        val words = TextNormalizer.normalize(query).split(' ').filter { it.isNotEmpty() }
        val empty = SearchUiState(query = query, filters = filters, years = index.years, awardGroups = awardGroups(index, state))
        if (words.isEmpty() && !filters.isActive) return empty
        val phrase = words.joinToString(" ")
        // Every word found anywhere in the title ("dust" finds "Stardust"); the title itself first, then the titles that
        // start with the words typed, then those with a word that does, then the others: catalogue order within each.
        fun rank(title: String): Int = when {
            title == phrase -> 0
            title.startsWith(phrase) -> 1
            words.all { word -> title.startsWith(word) || title.contains(" $word") } -> 2
            else -> 3
        }
        // One pass, each rank kept up to [cap]: a short query on a big catalogue stops once enough titles named
        // exactly that are found, and a newer query stops it between titles.
        // [film]: the film an item is a version of, so that a rank holds each film once (the cap counts films).
        fun <T> List<Pair<String, T>>.find(cap: Int = Int.MAX_VALUE, film: (T) -> Int = { -1 }): Sequence<T> {
            val ranked = List(4) { ArrayList<T>() }
            val seen = List(4) { HashSet<Int>() }
            for ((title, item) in this) {
                checkCancelled()
                if (!words.all { title.contains(it) }) continue
                val level = rank(title)
                val bucket = ranked[level]
                val group = film(item)
                if (bucket.size < cap && (group < 0 || seen[level].add(group))) bucket += item
                if (ranked[0].size >= cap) break
            }
            return ranked.asSequence().flatten()
        }
        val films = index.films
        fun film(movie: Movie) = if (films.isGrouped) films.groupOf(movie) else -1
        val shows = index.shows
        fun show(series: Series) = if (shows.isGrouped) shows.groupOf(series) else -1
        if (!filters.isActive) {
            return empty.copy(
                people = if (withPeople) people(index, state, query) else emptyList(),
                // Each film once, the version found at the best rank standing for it.
                movies = films.distinct(index.movies.find(limit, ::film).toList()).take(limit).map { ShowcaseItem.MovieItem(it) },
                // Each series once, likewise.
                series = shows.distinct(index.series.find(limit, ::show).toList()).take(limit).map { ShowcaseItem.SeriesItem(it) },
                channels = index.channels.find(limit).take(limit).map { channelRow(it, state, now) }.toList(),
            )
        }
        val years = filters.years
        fun released(year: Int?) = years == null || (year != null && year in years)
        val awards = MovieAwards.of(state)
        val seriesAwards = MovieAwards.ofSeries(state)
        fun awarded(entries: List<AwardsCatalogue.Entry>?) = filters.awardGroup == null || entries.orEmpty().any { entry ->
            (!filters.winnersOnly || entry.won) && state.awards.award(entry.awardId)?.group == filters.awardGroup
        }
        // Each version by its own year; each film once.
        val movies = films.distinct(index.movies.find().filter { released(it.year) && awarded(awards[it.id]) }.toList()).map { ShowcaseItem.MovieItem(it) }
        // Films by their film awards, series by their series awards (a ceremony can have both: the Golden Globes). Release
        // years and awards are not about channels.
        val series = shows.distinct(index.series.find().filter { released(it.year) && awarded(seriesAwards[it.id]) }.toList()).map { ShowcaseItem.SeriesItem(it) }
        return empty.copy(
            movies = sorted(movies, PosterSort.RELEASE).take(FILTERED_LIMIT),
            series = sorted(series, PosterSort.RELEASE).take(FILTERED_LIMIT),
        )
    }

    /**
     * The people of a search: the playlist's, then those TMDb knows by the words typed (with the viewer's token), each
     * name once. [online] is TMDb's answer for [query]; one for an older query, or a filtered search, adds nobody.
     */
    fun withTmdbPeople(search: SearchUiState, query: String, online: List<String>, photos: Map<String, String> = emptyMap()): SearchUiState {
        if (online.isEmpty() || search.query != query || search.filters.isActive) return search
        val seen = search.people.mapTo(HashSet()) { TextNormalizer.normalize(it) }
        val added = online.filter { it.isNotBlank() && seen.add(TextNormalizer.normalize(it)) }
        // TMDb's photos for the playlist's people too, when the pages opened gave none.
        val known = search.photos + photos.filterKeys { it !in search.photos }
        return if (added.isEmpty() && known == search.photos) search else search.copy(people = search.people + added, photos = known)
    }

    /** The photos of these people that the pages opened this session gave (TMDb's), by normalised name. */
    fun faces(state: OndoState, names: List<String>): Map<String, String> {
        if (names.isEmpty() || state.tmdbFaces.isEmpty()) return emptyMap()
        val wanted = names.mapTo(HashSet()) { TextNormalizer.normalize(it) }
        val found = HashMap<String, String>()
        for (faces in state.tmdbFaces.values) for ((name, url) in faces) if (name in wanted) found.putIfAbsent(name, url)
        return found
    }

    /** The festivals and ceremonies some visible movie or series took part in, in the order of the awards file. */
    private fun awardGroups(index: SearchIndex, state: OndoState): List<String> {
        val present = HashSet<String>()
        for ((id, entries) in MovieAwards.of(state)) {
            if (id !in index.movieIds) continue
            entries.mapNotNullTo(present) { state.awards.award(it.awardId)?.group }
        }
        for ((id, entries) in MovieAwards.ofSeries(state)) {
            if (id !in index.seriesIds) continue
            entries.mapNotNullTo(present) { state.awards.award(it.awardId)?.group }
        }
        return state.awards.groups.filter { it in present }
    }
}
