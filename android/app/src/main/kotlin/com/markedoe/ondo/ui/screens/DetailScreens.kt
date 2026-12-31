package com.markedoe.ondo.ui.screens

import com.markedoe.ondo.diagnostics.PageMark
import com.markedoe.ondo.diagnostics.PageState
import com.markedoe.ondo.ui.components.drawnIcon
import com.markedoe.ondo.ui.components.myListIcon
import com.markedoe.ondo.core.library.CatalogueMatcher
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CheckCircleOutline
import androidx.compose.material.icons.rounded.EmojiEvents
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.LibraryAddCheck
import androidx.compose.material.icons.rounded.OndemandVideo
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.WorkspacePremium
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.markedoe.ondo.R
import com.markedoe.ondo.ui.trailerLabel
import com.markedoe.ondo.core.TextNormalizer
import com.markedoe.ondo.core.library.People
import com.markedoe.ondo.core.library.TmdbRating
import com.markedoe.ondo.core.model.Episode
import com.markedoe.ondo.core.model.MediaDetails
import com.markedoe.ondo.core.model.Movie
import com.markedoe.ondo.core.model.Season
import com.markedoe.ondo.core.playback.MediaFormat
import com.markedoe.ondo.ui.AwardRow
import com.markedoe.ondo.data.LibraryState
import com.markedoe.ondo.ui.UiMappers
import com.markedoe.ondo.ui.timeLeftText
import com.markedoe.ondo.ui.components.Artwork
import com.markedoe.ondo.ui.components.Backdrop
import com.markedoe.ondo.ui.components.CardShape
import com.markedoe.ondo.ui.components.Poster
import com.markedoe.ondo.ui.components.PosterCard
import com.markedoe.ondo.ui.components.ProgressBar
import com.markedoe.ondo.ui.components.Shelf
import com.markedoe.ondo.ui.components.ShelfMetrics
import com.markedoe.ondo.ui.components.WatchedBadge
import com.markedoe.ondo.ui.components.pressScale
import com.markedoe.ondo.ui.components.rememberShelfMetrics
import com.markedoe.ondo.ui.model.ShowcaseItem
import com.markedoe.ondo.ui.theme.OndoColors
import com.markedoe.ondo.ui.tv.TvRow
import com.markedoe.ondo.ui.tv.focusFrame
import com.markedoe.ondo.ui.tv.focusMemory
import com.markedoe.ondo.ui.tv.startToEndGradient

/** Progress of something being watched. */
data class WatchProgress(val fraction: Float, val minutesLeft: Int, val finished: Boolean)

data class MovieDetailUiState(
    val item: ShowcaseItem.MovieItem,
    val details: MediaDetails? = null,
    /** What it is about, as shown ([com.markedoe.ondo.ui.TitlePlots]). */
    val plot: String? = details?.plot ?: item.movie.plot,
    /** The provider's backdrop, else TMDb's (see `UiMappers.backdrop`). */
    val backdropUrl: String? = null,
    /** TMDb's picture of the title (its logo), shown in place of its name on a TV. */
    val logoUrl: String? = null,
    /** The YouTube id of the provider's trailer (see `UiMappers.youTubeId`). */
    val trailer: String? = null,
    /** TMDb's photos of the cast and directors, by name (`TextNormalizer.normalize`), with the viewer's token. */
    val faces: Map<String, String> = emptyMap(),
    /** TMDb's rating with its number of votes, when TMDb gave it (see `UiMappers.tmdbRating`). */
    val votes: TmdbRating? = null,
    /** The progress of [version]. */
    val progress: WatchProgress? = null,
    /** Watched: one of the film's versions was watched to the end, or marked so ("Mark as watched"). */
    val watched: Boolean = false,
    val inMyList: Boolean = false,
    /** The film's versions as badges (4K DV, HD, VOSTFR…), when it has several (`FilmVersions`); empty otherwise. */
    val versions: List<VersionChip> = emptyList(),
    /** The version Play plays: the one picked among [versions], else the film's default version; null is [item]'s own stream. */
    val version: Movie? = null,
    /**
     * What [version] is made of, as badges after its format ("4K", "Dolby Vision", "HEVC", "5.1 AAC"): measured by the
     * player, else the provider's, else its name's tags; only what is known (`UiMappers.specBadges`).
     */
    val specBadges: List<String> = emptyList(),
    /** What a screen reader says of [specBadges]: "4K, Dolby Vision, HEVC, 5.1 surround sound, AAC". */
    val specDescription: String = "",
    val similar: List<ShowcaseItem> = emptyList(),
    /** Awards and festival selections, wins first. */
    val awards: List<AwardRow> = emptyList(),
    val collections: List<CollectionChoice> = emptyList(),
)

data class SeriesDetailUiState(
    val item: ShowcaseItem.SeriesItem,
    val details: MediaDetails? = null,
    /** What it is about, as shown ([com.markedoe.ondo.ui.TitlePlots]). */
    val plot: String? = details?.plot ?: item.series.plot,
    /** The provider's backdrop, else TMDb's (see `UiMappers.backdrop`). */
    val backdropUrl: String? = null,
    /** TMDb's picture of the title (its logo), shown in place of its name on a TV. */
    val logoUrl: String? = null,
    /** The YouTube id of the provider's trailer (see `UiMappers.youTubeId`). */
    val trailer: String? = null,
    /** TMDb's photos of the cast and directors, by name (`TextNormalizer.normalize`), with the viewer's token. */
    val faces: Map<String, String> = emptyMap(),
    /** TMDb's rating with its number of votes, when TMDb gave it (see `UiMappers.tmdbRating`). */
    val votes: TmdbRating? = null,
    val seasons: List<Season> = emptyList(),
    val selectedSeason: Int? = null,
    /** Episode to play next and its progress. */
    val next: Episode? = null,
    val nextProgress: WatchProgress? = null,
    val episodeProgress: Map<String, WatchProgress> = emptyMap(),
    /** Watched: every episode of its seasons is. */
    val watched: Boolean = false,
    val inMyList: Boolean = false,
    val similar: List<ShowcaseItem> = emptyList(),
    /**
     * The series' versions as badges (MULTI VFF, 4K Dolby Vision, VOSTFR…), when it has several (`SeriesVersions`); empty
     * otherwise. [item] is the version shown: its seasons, episodes and progress.
     */
    val versions: List<VersionChip> = emptyList(),
    val error: String? = null,
    /** Its awards (Emmys, Golden Globes…), wins first. */
    val awards: List<AwardRow> = emptyList(),
    val collections: List<CollectionChoice> = emptyList(),
)

/**
 * A version of a film on its page: what its chip says, what sets it apart from the film's other versions in the app's
 * words ("4K Dolby Vision", "Original, French subtitles", "Standard": `FilmVersions.choices`), and its streams: versions
 * that play the same thing (one stream a panel files under two categories) are one chip.
 */
data class VersionChip(
    /** Its first stream's id, whichever plays: the chip's key, focus and test tag. */
    val id: String,
    val label: String,
    /** The stream it plays: the one in progress, else the one chosen last, else its first. */
    val plays: String = id,
    /** Its streams, in catalogue order. */
    val members: List<String> = listOf(id),
)

/**
 * The keys of a film's chips: each its first stream's id, which stays when another chip splits or relabels as what the
 * versions are made of becomes known (focus and scroll stay on the same version); a stream a panel lists twice that ends
 * on two chips gets its occurrence after it.
 */
fun versionKeys(versions: List<VersionChip>): List<String> {
    val seen = HashMap<String, Int>()
    return versions.map { chip ->
        val n = seen.merge(chip.id, 1, Int::plus) ?: 1
        if (n == 1) "version:${chip.id}" else "version:${chip.id}#$n"
    }
}

/** What a screen reader says of a version's chip: "Version: 4K Dolby Vision", so the row reads as the film's versions. */
@Composable
fun versionDescription(chip: VersionChip): String = stringResource(R.string.version_chip_description, chip.label)

class DetailActions(
    val onBack: () -> Unit = {},
    val onPlay: () -> Unit = {},
    val onPlayFromStart: () -> Unit = {},
    val onToggleMyList: () -> Unit = {},
    val onOpen: (ShowcaseItem) -> Unit = {},
    val onSeason: (Int) -> Unit = {},
    val onPlayEpisode: (Episode) -> Unit = {},
    /** A director or an actor tapped in the credits. */
    val onPerson: (String) -> Unit = {},
    /** A genre, the year or an award tapped on the page. */
    val onBrowse: (BrowseKind, String) -> Unit = { _, _ -> },
    val onToggleCollection: (String) -> Unit = {},
    /** Makes a collection with this name, holding the item. */
    val onNewCollection: (String) -> Unit = {},
    /** The backdrop at this address did not load. */
    val onBackdropFailed: (String) -> Unit = {},
    /** The trailer with this YouTube id. */
    val onTrailer: (String) -> Unit = {},
    /** A version of the film picked on its page (its stream's id). */
    val onVersion: (String) -> Unit = {},
    /** OK held on a version's chip (TV): what the provider calls the film and its versions, that version marked. */
    val onVersionInfo: (String) -> Unit = {},
    /** "Mark as watched" (true) or "Mark as unwatched" (false): the movie, or every episode of the series. */
    val onSetWatched: (Boolean) -> Unit = {},
    /** The same for one episode. */
    val onSetEpisodeWatched: (Episode, Boolean) -> Unit = { _, _ -> },
    /** The same for a season (its number). */
    val onSetSeasonWatched: (Int, Boolean) -> Unit = { _, _ -> },
)

/**
 * Whether a series' page offers to mark the whole series at once: its episodes known, no more than
 * [LibraryState.BULK_MARK_LIMIT] (a longer one is marked season by season).
 */
fun SeriesDetailUiState.canMarkSeries(): Boolean = LibraryState.canMarkAtOnce(seasons.sumOf { it.episodes.size })

/** Whether [season] is offered as a whole on its page: several seasons, and no more than the limit in it. */
fun SeriesDetailUiState.canMarkSeason(season: Season): Boolean = seasons.size > 1 && LibraryState.canMarkAtOnce(season.episodes.size)

/** Whether every episode of [season] is watched. */
fun SeriesDetailUiState.isSeasonWatched(season: Season): Boolean =
    season.episodes.isNotEmpty() && season.episodes.all { episodeProgress[it.id]?.finished == true }

@Composable
fun MovieDetailScreen(state: MovieDetailUiState, actions: DetailActions) {
    val movie = state.item.movie
    val facts = listOfNotNull(
        movie.year?.toString() ?: state.details?.releaseDate?.take(4),
        state.details?.durationSeconds?.takeIf { it > 0 }?.let { durationText(it, LocalConfiguration.current.locales[0]) },
        UiMappers.ratingFact(state.details?.rating ?: movie.rating, state.votes, LocalConfiguration.current.locales[0]),
        state.details?.genre,
    )
    // MKV, MP4…: the format the provider sends (of the version Play plays), as a badge.
    val badges = listOfNotNull(MediaFormat.label((state.version ?: movie).streamUrl))
    val resumable = state.progress?.let { !it.finished && it.fraction > 0f } == true
    var picking by rememberSaveable { mutableStateOf(false) }
    DetailScaffold(
        title = CatalogueMatcher.displayTitle(movie.name),
        posterUrl = state.details?.posterUrl ?: movie.posterUrl,
        backdropUrl = state.backdropUrl,
        facts = facts,
        badges = badges,
        // 4K, Dolby Vision, HEVC, 5.1 AAC: what that version is made of, as far as it is known.
        specBadges = state.specBadges,
        specDescription = state.specDescription,
        watched = state.watched,
        onBack = actions.onBack,
        onBackdropFailed = actions.onBackdropFailed,
        actions = { metrics ->
            PlayButton(if (resumable) stringResource(R.string.resume) else stringResource(R.string.play), state.progress.takeIf { resumable }, actions.onPlay)
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp), modifier = Modifier.padding(top = 16.dp)) {
                CircleAction(stringResource(R.string.my_list), myListIcon(state.inMyList), actions.onToggleMyList, state = myListState(state.inMyList))
                CollectionAction(state.collections) { picking = true }
                WatchedAction(state.watched) { actions.onSetWatched(!state.watched) }
                if (resumable) CircleAction(stringResource(R.string.from_start), Icons.Rounded.Replay, actions.onPlayFromStart)
                state.trailer?.let { id -> CircleAction(trailerLabel(), Icons.Rounded.OndemandVideo, { actions.onTrailer(id) }) }
            }
        },
        content = { metrics ->
            if (state.versions.size > 1) {
                item(key = "versions") {
                    // The film's versions: the one picked plays.
                    val selected = (state.version ?: movie).id
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = metrics.gutter),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.testTag("versions"),
                    ) {
                        val keys = versionKeys(state.versions)
                        itemsIndexed(state.versions, key = { index, _ -> keys[index] }) { _, chip ->
                            val description = versionDescription(chip)
                            FilterChip(
                                selected = selected in chip.members,
                                onClick = { actions.onVersion(chip.plays) },
                                label = { Text(chip.label) },
                                modifier = Modifier.testTag("version-${chip.id}").semantics { contentDescription = description },
                            )
                        }
                    }
                }
            }
            item { TextBlock(state.plot, state.details, metrics, actions, year = movie.year, genre = state.details?.genre) }
            peopleRow(state.details?.director, state.details?.cast, state.faces, metrics, actions)
            if (state.awards.isNotEmpty()) item { AwardsBlock(state.awards, metrics) { actions.onBrowse(BrowseKind.AWARD, it) } }
            similarRow(state.similar, metrics, actions)
        },
    )
    if (picking) CollectionPicker(state.collections, actions.onToggleCollection, actions.onNewCollection, onDismiss = { picking = false })
}

/** Awards and festival selections of a movie: the first few, then "And N more". */
@Composable
private fun AwardsBlock(awards: List<AwardRow>, metrics: ShelfMetrics, onAward: (String) -> Unit) {
    var all by remember { mutableStateOf(false) }
    Column(Modifier.padding(horizontal = metrics.gutter).widthIn(max = 680.dp).animateContentSize().testTag("awards")) {
        Text(stringResource(R.string.awards), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(bottom = 4.dp))
        (if (all) awards else awards.take(4)).forEach { award ->
            // An award opens the other movies of the playlist that won it or competed for it.
            Row(
                Modifier.padding(top = 6.dp).focusFrame(RoundedCornerShape(6.dp), grow = 1.02f).clip(RoundedCornerShape(6.dp)).clickable { onAward(award.awardId) }.semantics(mergeDescendants = true) {}.testTag("award-${award.awardId}"),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    if (award.won) Icons.Rounded.EmojiEvents else Icons.Rounded.WorkspacePremium,
                    contentDescription = null,
                    tint = if (award.won) Color(0xFFE6B422) else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(end = 8.dp).size(18.dp),
                )
                Column {
                    Text(award.name, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                    val status = when {
                        award.won -> R.string.award_winner
                        award.festival -> R.string.award_in_competition
                        else -> R.string.award_nominated
                    }
                    Text(stringResource(status, award.year.toString()), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (!all && awards.size > 4) {
            TextButton(onClick = { all = true }, contentPadding = PaddingValues(0.dp)) {
                Text(pluralStringResource(R.plurals.and_more, awards.size - 4, awards.size - 4))
            }
        }
    }
}

@Composable
fun SeriesDetailScreen(state: SeriesDetailUiState, actions: DetailActions) {
    val series = state.item.series
    val seasonCount = state.seasons.size
    val facts = listOfNotNull(
        series.year?.toString(),
        seasonCount.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.seasons, it, it) },
        UiMappers.ratingFact(state.details?.rating ?: series.rating, state.votes, LocalConfiguration.current.locales[0]),
        state.details?.genre ?: series.genre,
    )
    // The format of the episodes, when they all share one.
    val badges = listOfNotNull(MediaFormat.label(state.seasons.flatMap { season -> season.episodes.map { it.streamUrl } }))
    val season = state.seasons.firstOrNull { it.number == state.selectedSeason } ?: state.seasons.firstOrNull()
    var picking by rememberSaveable { mutableStateOf(false) }
    DetailScaffold(
        title = CatalogueMatcher.displayTitle(series.name),
        posterUrl = state.details?.posterUrl ?: series.coverUrl,
        backdropUrl = state.backdropUrl,
        facts = facts,
        badges = badges,
        watched = state.watched,
        onBack = actions.onBack,
        onBackdropFailed = actions.onBackdropFailed,
        actions = {
            state.next?.let { next ->
                val resumable = state.nextProgress?.let { !it.finished && it.fraction > 0f } == true
                PlayButton(
                    stringResource(if (resumable) R.string.resume_episode else R.string.play_episode, next.code),
                    state.nextProgress.takeIf { resumable },
                    actions.onPlay,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp), modifier = Modifier.padding(top = 16.dp)) {
                CircleAction(stringResource(R.string.my_list), myListIcon(state.inMyList), actions.onToggleMyList, state = myListState(state.inMyList))
                CollectionAction(state.collections) { picking = true }
                // Its episodes known: all of them watched, or all unwatched; a long series season by season.
                if (state.canMarkSeries()) WatchedAction(state.watched) { actions.onSetWatched(!state.watched) }
                state.trailer?.let { id -> CircleAction(trailerLabel(), Icons.Rounded.OndemandVideo, { actions.onTrailer(id) }) }
            }
        },
        content = { metrics ->
            if (state.versions.size > 1) {
                item(key = "versions") {
                    // The series' versions: the one picked shows its seasons.
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = metrics.gutter),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.testTag("versions"),
                    ) {
                        val keys = versionKeys(state.versions)
                        itemsIndexed(state.versions, key = { index, _ -> keys[index] }) { _, chip ->
                            val description = versionDescription(chip)
                            FilterChip(
                                selected = series.id in chip.members,
                                onClick = { actions.onVersion(chip.plays) },
                                label = { Text(chip.label) },
                                modifier = Modifier.testTag("version-${chip.id}").semantics { contentDescription = description },
                            )
                        }
                    }
                }
            }
            item { TextBlock(state.plot, state.details, metrics, actions, year = series.year, genre = state.details?.genre ?: series.genre) }
            peopleRow(state.details?.director ?: series.director, state.details?.cast ?: series.cast, state.faces, metrics, actions)
            state.error?.let { error -> item { PageMark(PageState.ERROR); Text(error, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = metrics.gutter)) } }
            if (state.seasons.size > 1) {
                item {
                    TvRow {
                        LazyRow(contentPadding = PaddingValues(horizontal = metrics.gutter), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(state.seasons, key = { it.number }) { item ->
                                FilterChip(selected = item.number == season?.number, onClick = { actions.onSeason(item.number) }, label = { Text(stringResource(R.string.season_number, item.number)) })
                            }
                        }
                    }
                }
            } else if (season != null) {
                item { Text(stringResource(R.string.episodes), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = metrics.gutter)) }
            }
            season?.takeIf { state.canMarkSeason(it) }?.let { current ->
                item(key = "seasonWatched") {
                    val watched = state.isSeasonWatched(current)
                    TextButton(
                        onClick = { actions.onSetSeasonWatched(current.number, !watched) },
                        modifier = Modifier.padding(horizontal = metrics.gutter).focusMemory("seasonWatched").testTag("seasonWatched"),
                    ) {
                        Icon(if (watched) Icons.Rounded.CheckCircle else Icons.Rounded.CheckCircleOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(if (watched) R.string.mark_season_unwatched else R.string.mark_season_watched))
                    }
                }
            }
            season?.let { current ->
                items(current.episodes, key = { it.id }) { episode ->
                    EpisodeRow(episode, state.episodeProgress[episode.id], metrics, onWatched = { actions.onSetEpisodeWatched(episode, it) }) { actions.onPlayEpisode(episode) }
                }
            }
            // After the episodes, which the page is for; an award opens the other series of the playlist that have it.
            if (state.awards.isNotEmpty()) item { AwardsBlock(state.awards, metrics) { actions.onBrowse(BrowseKind.AWARD, it) } }
            similarRow(state.similar, metrics, actions)
        },
    )
    if (picking) CollectionPicker(state.collections, actions.onToggleCollection, actions.onNewCollection, onDismiss = { picking = false })
}

private fun LazyListScope.similarRow(similar: List<ShowcaseItem>, metrics: ShelfMetrics, actions: DetailActions) {
    if (similar.isEmpty()) return
    item {
        Shelf(stringResource(R.string.more_like_this), metrics, modifier = Modifier.padding(top = 8.dp)) {
            items(similar, key = { it.key }) { PosterCard(it, metrics.posterWidth, onClick = { actions.onOpen(it) }) }
        }
    }
}

/**
 * The directors and the cast as round photos (TMDb's, with the viewer's token) over their initials, the names
 * beneath; each opens the titles of the playlist they took part in.
 */
private fun LazyListScope.peopleRow(director: String?, cast: String?, faces: Map<String, String>, metrics: ShelfMetrics, actions: DetailActions) {
    val directors = People.names(director)
    val actors = People.names(cast).filterNot { it in directors }
    if (directors.isEmpty() && actors.isEmpty()) return
    item {
        val directorLabel = stringResource(R.string.director)
        Column(Modifier.testTag("people")) {
            Text(
                stringResource(R.string.cast),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = metrics.gutter, end = metrics.gutter, bottom = 12.dp),
            )
            TvRow {
                LazyRow(contentPadding = PaddingValues(horizontal = metrics.gutter), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(directors, key = { "director:$it" }) { name ->
                        PersonCard(name, faces[TextNormalizer.normalize(name)], role = directorLabel) { actions.onPerson(name) }
                    }
                    items(actors, key = { "actor:$it" }) { name ->
                        PersonCard(name, faces[TextNormalizer.normalize(name)]) { actions.onPerson(name) }
                    }
                }
            }
        }
    }
}

/** A person of the credits: a round photo over their initials, the name and the [role] beneath. */
@Composable
private fun PersonCard(name: String, photoUrl: String?, role: String? = null, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Column(
        Modifier
            .width(80.dp)
            .pressScale(interaction)
            .focusFrame(RoundedCornerShape(12.dp))
            .focusMemory("person:$name")
            .clip(RoundedCornerShape(12.dp))
            .clickable(interactionSource = interaction, indication = LocalIndication.current, onClick = onClick)
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(72.dp).clip(CircleShape).background(OndoColors.SurfaceHigh), contentAlignment = Alignment.Center) {
            Text(initials(name), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = Color.White.copy(alpha = 0.85f))
            if (photoUrl != null) {
                AsyncImage(model = photoUrl, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
        }
        Text(
            name,
            style = MaterialTheme.typography.labelMedium,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 8.dp),
        )
        role?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1) }
    }
}

private fun initials(name: String): String =
    name.split(' ', '-').filter { it.isNotBlank() }.take(2).joinToString("") { it.first().uppercase() }

/** A small outlined tag for the format or the quality (MKV, 4K, 5.1…). */
@Composable
private fun Badge(text: String, color: Color, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Bold,
        color = color,
        maxLines = 1,
        modifier = modifier
            .border(1.dp, color.copy(alpha = 0.7f), RoundedCornerShape(4.dp))
            .padding(horizontal = 6.dp, vertical = 1.dp),
    )
}

/**
 * Facts of a title ("2024 · 1 h 52 · ★ 7.1") in grey, the format after them as a badge, then what the version is made
 * of ([specs]: "4K", "Dolby Vision", "5.1 AAC"), which a screen reader says in one sentence ([specDescription]).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Facts(
    facts: List<String>,
    badges: List<String>,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    specs: List<String> = emptyList(),
    specDescription: String = "",
) {
    if (facts.isEmpty() && badges.isEmpty() && specs.isEmpty()) return
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        if (facts.isNotEmpty()) Text(facts.joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = color, maxLines = 2)
        badges.forEach { Badge(it, color) }
        specs.forEachIndexed { index, text ->
            // The first says them all, in words ("4K, Dolby Vision, 5.1 surround sound"); the others say nothing more.
            val spoken = if (index == 0) specDescription.ifEmpty { specs.joinToString(", ") } else null
            Badge(text, color, Modifier.testTag("spec-$index").clearAndSetSemantics { spoken?.let { contentDescription = it } })
        }
    }
}

/** Artwork header (backdrop, else or while it loads the blurred poster), poster and title over its faded edge, then the page. */
@Composable
private fun DetailScaffold(
    title: String,
    posterUrl: String?,
    backdropUrl: String?,
    facts: List<String>,
    badges: List<String>,
    watched: Boolean,
    onBack: () -> Unit,
    onBackdropFailed: (String) -> Unit,
    actions: @Composable (ShelfMetrics) -> Unit,
    content: LazyListScope.(ShelfMetrics) -> Unit,
    specBadges: List<String> = emptyList(),
    specDescription: String = "",
) {
    val metrics = rememberShelfMetrics()
    val window = LocalWindowInfo.current.containerDpSize
    // A short landscape screen (a TV, a phone on its side): poster, title, facts and the buttons side by side in the
    // first screenful, Play in sight.
    val wide = window.height < 600.dp && window.width > window.height
    Box(Modifier.fillMaxSize().testTag("detail")) {
        LazyColumn(contentPadding = PaddingValues(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            if (wide) {
                item { WideHeader(title, posterUrl, backdropUrl, facts, badges, watched, metrics, onBackdropFailed, specBadges, specDescription) { actions(metrics) } }
                content(metrics)
                return@LazyColumn
            }
            item {
                Box {
                    Box(Modifier.fillMaxWidth().height(if (metrics.compact) 300.dp else 380.dp)) {
                        Backdrop(url = backdropUrl, posterUrl = posterUrl, title = title, modifier = Modifier.fillMaxSize(), onFailed = onBackdropFailed)
                        Box(
                            Modifier.fillMaxSize().background(
                                Brush.verticalGradient(
                                    0f to Color.Black.copy(alpha = 0.5f),
                                    0.3f to Color.Transparent,
                                    0.6f to Color.Black.copy(alpha = 0.45f),
                                    1f to OndoColors.Ink,
                                ),
                            ),
                        )
                    }
                    Row(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .offset(y = 90.dp)
                            .padding(horizontal = metrics.gutter),
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        Box(Modifier.width(if (metrics.compact) 112.dp else 168.dp)) {
                            Poster(url = posterUrl, title = title, modifier = Modifier.fillMaxWidth())
                            if (watched) WatchedBadge(Modifier.align(Alignment.TopStart))
                        }
                        Spacer(Modifier.width(16.dp))
                        Column(Modifier.padding(bottom = 4.dp)) {
                            Text(title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.ExtraBold, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            Facts(facts, badges, Modifier.padding(top = 6.dp), specs = specBadges, specDescription = specDescription)
                            if (watched) WatchedLine(Modifier.padding(top = 6.dp))
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(80.dp)) }
            item { Column(Modifier.padding(horizontal = metrics.gutter)) { actions(metrics) } }
            content(metrics)
        }
        IconButton(
            onClick = onBack,
            modifier = Modifier
                .windowInsetsPadding(WindowInsets.statusBars)
                .padding(8.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.35f)),
        ) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.back), tint = Color.White)
        }
    }
}

/** The header of a short landscape screen: artwork behind, the poster beside the title, facts and [actions]. */
@Composable
private fun WideHeader(
    title: String,
    posterUrl: String?,
    backdropUrl: String?,
    facts: List<String>,
    badges: List<String>,
    watched: Boolean,
    metrics: ShelfMetrics,
    onBackdropFailed: (String) -> Unit,
    specBadges: List<String>,
    specDescription: String,
    actions: @Composable () -> Unit,
) {
    Box(Modifier.fillMaxWidth()) {
        Backdrop(url = backdropUrl, posterUrl = posterUrl, title = title, modifier = Modifier.matchParentSize(), onFailed = onBackdropFailed)
        Box(
            Modifier
                .matchParentSize()
                .background(startToEndGradient(0f to Color.Black.copy(alpha = 0.75f), 0.6f to Color.Black.copy(alpha = 0.35f), 1f to Color.Black.copy(alpha = 0.2f)))
                .background(Brush.verticalGradient(0.55f to Color.Transparent, 1f to OndoColors.Ink)),
        )
        Row(
            modifier = Modifier
                .windowInsetsPadding(WindowInsets.statusBars)
                .padding(start = metrics.gutter, end = metrics.gutter, top = 56.dp, bottom = 16.dp),
        ) {
            Box(Modifier.width(150.dp)) {
                Poster(url = posterUrl, title = title, modifier = Modifier.fillMaxWidth())
                if (watched) WatchedBadge(Modifier.align(Alignment.TopStart))
            }
            Spacer(Modifier.width(24.dp))
            Column {
                Text(title, style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.ExtraBold, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Facts(facts, badges, Modifier.padding(top = 6.dp), color = Color.White.copy(alpha = 0.75f), specs = specBadges, specDescription = specDescription)
                if (watched) WatchedLine(Modifier.padding(top = 6.dp))
                Spacer(Modifier.height(16.dp))
                actions()
            }
        }
    }
}

@Composable
private fun PlayButton(title: String, progress: WatchProgress?, onClick: () -> Unit) {
    Column {
        Button(
            onClick = onClick,
            colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black),
            shape = RoundedCornerShape(8.dp),
            contentPadding = PaddingValues(vertical = 14.dp, horizontal = 24.dp),
            modifier = Modifier.widthIn(max = 420.dp).fillMaxWidth().focusMemory("detail-play", initial = true).testTag("detailPlay"),
        ) {
            Icon(Icons.Rounded.PlayArrow, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(title, fontWeight = FontWeight.SemiBold)
        }
        if (progress != null) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                Box(Modifier.width(200.dp)) { ProgressBar(progress.fraction) }
                Spacer(Modifier.width(10.dp))
                Text(timeLeftText(progress.minutesLeft), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Opens the collections; marked when one of them holds the item. */
@Composable
private fun CollectionAction(collections: List<CollectionChoice>, onClick: () -> Unit) {
    val held = collections.any { it.contains }
    CircleAction(stringResource(R.string.collection), if (held) Icons.Rounded.LibraryAddCheck else Icons.Rounded.LibraryAdd, onClick)
}

/** What TalkBack says after "My List": the check mark alone is visual only. */
@Composable
internal fun myListState(inMyList: Boolean): String = stringResource(if (inMyList) R.string.in_my_list else R.string.not_in_my_list)

/**
 * "Mark as watched" / "Mark as unwatched": the same state as watching it to the end (out of Continue watching), or
 * played from its start again. Its focus is remembered under one key whichever its label.
 */
@Composable
private fun WatchedAction(watched: Boolean, onClick: () -> Unit) {
    CircleAction(
        stringResource(if (watched) R.string.mark_unwatched else R.string.mark_watched),
        if (watched) Icons.Rounded.CheckCircle else Icons.Rounded.CheckCircleOutline,
        onClick,
        state = stringResource(if (watched) R.string.watched else R.string.not_watched),
        memoryKey = "action:watched",
        modifier = Modifier.testTag("detailWatched"),
    )
}

/** "Watched" with its check mark, under the facts of a watched title's page. */
@Composable
private fun WatchedLine(modifier: Modifier = Modifier) {
    Row(modifier.testTag("detailWatchedState"), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
        Text(stringResource(R.string.watched), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 6.dp))
    }
}

@Composable
private fun CircleAction(title: String, icon: ImageVector, onClick: () -> Unit, state: String? = null, memoryKey: String = "action:$title", modifier: Modifier = Modifier) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .focusFrame(RoundedCornerShape(12.dp))
            .focusMemory(memoryKey)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .semantics(mergeDescendants = true) { if (state != null) stateDescription = state }
            .padding(4.dp),
    ) {
        Box(Modifier.size(50.dp).clip(CircleShape).background(OndoColors.SurfaceHigh), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.drawnIcon(icon))
        }
        Text(title, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
    }
}

@Composable
private fun TextBlock(
    plot: String?,
    details: MediaDetails?,
    metrics: ShelfMetrics,
    actions: DetailActions,
    year: Int?,
    genre: String?,
) {
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.padding(horizontal = metrics.gutter).widthIn(max = 680.dp).animateContentSize()) {
        if (!plot.isNullOrBlank()) {
            Text(plot, style = MaterialTheme.typography.bodyMedium, maxLines = if (expanded) Int.MAX_VALUE else 4, overflow = TextOverflow.Ellipsis)
            if (plot.length > 220) {
                TextButton(onClick = { expanded = !expanded }, contentPadding = PaddingValues(0.dp)) {
                    Text(stringResource(if (expanded) R.string.less else R.string.more))
                }
            }
        }
        details?.director?.let { field -> Credit(stringResource(R.string.director), field, People.names(field).map { it to { actions.onPerson(it) } }) }
        details?.cast?.let { field -> Credit(stringResource(R.string.cast), field, People.names(field).map { it to { actions.onPerson(it) } }) }
        (genre ?: details?.genre)?.let { field ->
            Credit(stringResource(R.string.genre_label), field, UiMappers.genres(field).map { it to { actions.onBrowse(BrowseKind.GENRE, it) } })
        }
        (year ?: details?.releaseDate?.take(4)?.toIntOrNull())?.let { value ->
            Credit(stringResource(R.string.year_label), value.toString(), listOf(value.toString() to { actions.onBrowse(BrowseKind.YEAR, value.toString()) }))
        }
    }
}

/** A credit line whose values (names, genres, the year) open the titles of the playlist sharing them. */
@Composable
private fun Credit(label: String, value: String, links: List<Pair<String, () -> Unit>>) {
    val style = TextLinkStyles(SpanStyle(color = MaterialTheme.colorScheme.primary))
    Row(Modifier.padding(top = 8.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(110.dp))
        val text = if (links.isEmpty()) {
            AnnotatedString(value)
        } else {
            buildAnnotatedString {
                links.forEachIndexed { index, (text, open) ->
                    if (index > 0) append(", ")
                    withLink(LinkAnnotation.Clickable(text, style) { open() }) { append(text) }
                }
            }
        }
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("credit-$label"))
    }
}

@Composable
private fun EpisodeRow(episode: Episode, progress: WatchProgress?, metrics: ShelfMetrics, onWatched: (Boolean) -> Unit, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .focusFrame(RoundedCornerShape(12.dp), grow = 1.02f)
            .focusMemory("episode:${episode.id}")
            .clickable(onClick = onClick)
            .padding(horizontal = metrics.gutter, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.width(if (metrics.compact) 150.dp else 220.dp).aspectRatio(16f / 9f).clip(CardShape)) {
            Artwork(url = episode.posterUrl, title = episode.code, modifier = Modifier.fillMaxSize(), fallbackUrls = listOfNotNull(episode.stillUrl))
            Icon(
                Icons.Rounded.PlayArrow,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.align(Alignment.BottomStart).padding(6.dp).size(28.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.45f)).padding(4.dp),
            )
            if (progress != null && !progress.finished && progress.fraction > 0f) {
                Box(Modifier.align(Alignment.BottomCenter).padding(horizontal = 6.dp, vertical = 3.dp)) { ProgressBar(progress.fraction) }
            }
        }
        Column(Modifier.weight(1f)) {
            Text("${episode.number}. ${episode.title}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                episode.durationSeconds?.takeIf { it > 0 }?.let { Text(durationText(it, LocalConfiguration.current.locales[0]), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                if (progress?.finished == true) {
                    Icon(Icons.Rounded.CheckCircle, contentDescription = stringResource(R.string.watched), tint = Color.White, modifier = Modifier.padding(start = 6.dp).size(14.dp))
                }
            }
            episode.plot?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = if (metrics.compact) 2 else 3, overflow = TextOverflow.Ellipsis) }
        }
        // In sight on every row: the check mark marks the episode watched, or unwatched again (a D-pad reaches it).
        val watched = progress?.finished == true
        IconButton(
            onClick = { onWatched(!watched) },
            modifier = Modifier.focusMemory("episodeWatched:${episode.id}").testTag("episodeWatched-${episode.id}"),
        ) {
            Icon(
                if (watched) Icons.Rounded.CheckCircle else Icons.Rounded.CheckCircleOutline,
                contentDescription = stringResource(if (watched) R.string.mark_unwatched else R.string.mark_watched),
                tint = if (watched) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** "2 hr, 8 min" / "2 h et 8 min" / "45 min": hours and minutes in the language of the interface. */
fun durationText(seconds: Int, locale: java.util.Locale = java.util.Locale.getDefault()): String {
    val minutes = seconds / 60
    val format = android.icu.text.MeasureFormat.getInstance(locale, android.icu.text.MeasureFormat.FormatWidth.SHORT)
    val minute = android.icu.util.Measure(minutes % 60, android.icu.util.MeasureUnit.MINUTE)
    return if (minutes >= 60) format.formatMeasures(android.icu.util.Measure(minutes / 60, android.icu.util.MeasureUnit.HOUR), minute)
    else format.formatMeasures(android.icu.util.Measure(minutes, android.icu.util.MeasureUnit.MINUTE))
}
