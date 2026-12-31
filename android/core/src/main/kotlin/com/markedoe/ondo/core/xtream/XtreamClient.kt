package com.markedoe.ondo.core.xtream

import com.markedoe.ondo.core.decodeToStringWithoutBom
import com.markedoe.ondo.core.library.EpisodeTitles
import com.markedoe.ondo.core.library.Unchanged
import com.markedoe.ondo.core.parseJsonOrNull
import com.markedoe.ondo.core.model.AccountInfo
import com.markedoe.ondo.core.model.CatchupInfo
import com.markedoe.ondo.core.model.Channel
import com.markedoe.ondo.core.model.ContentType
import com.markedoe.ondo.core.model.EpgProgram
import com.markedoe.ondo.core.model.Episode
import com.markedoe.ondo.core.model.HttpHeaders
import com.markedoe.ondo.core.model.MediaCategory
import com.markedoe.ondo.core.model.MediaDetails
import com.markedoe.ondo.core.model.Movie
import com.markedoe.ondo.core.model.PlaylistContent
import com.markedoe.ondo.core.model.ProviderInfo
import com.markedoe.ondo.core.model.Season
import com.markedoe.ondo.core.model.Series
import com.markedoe.ondo.core.model.SeriesDetails
import com.markedoe.ondo.core.model.XtreamCredentials
import com.markedoe.ondo.core.model.XtreamOutputFormat
import com.markedoe.ondo.core.net.Gzip
import com.markedoe.ondo.core.net.HttpClient
import com.markedoe.ondo.core.net.HttpException
import com.markedoe.ondo.core.net.Urls
import com.markedoe.ondo.core.nilIfBlank
import com.markedoe.ondo.core.parsing.TitleParser
import java.io.File
import java.net.URI
import java.security.MessageDigest
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement

/** Errors specific to Xtream panels, with messages meant for the user. */
sealed class XtreamException(message: String) : Exception(message) {
    /** The panel rejected the login (`auth: 0`). [serverMessage] is the panel's own explanation, if any. */
    class AuthenticationFailed(val serverMessage: String?) :
        XtreamException(serverMessage?.nilIfBlank() ?: "Login failed. Check the server address, username and password.")

    /** The login is valid but the subscription is not active (expired, banned…). */
    class AccountNotActive(val status: String) : XtreamException("The provider reports this account as “$status”.")

    /** The answer is not JSON shaped like an Xtream Codes panel's. */
    class InvalidResponse : XtreamException("The server did not answer like an Xtream Codes panel.")

    /**
     * A list of the catalogue that could not be read to its end: cut short, an error printed in the middle (PHP runs
     * out of memory on large catalogues), or a page in place of the list. Not a section the panel does not offer.
     */
    class BrokenList : XtreamException("The server sent an incomplete list. Try again later.")
}

/**
 * Client for the Xtream Codes `player_api.php` API. The catalogue's lists are downloaded into [downloadFolder] (the
 * system's temporary folder when null) and decoded from there one element at a time, then deleted.
 */
class XtreamClient(
    val credentials: XtreamCredentials,
    private val http: HttpClient,
    val headers: HttpHeaders = HttpHeaders.NONE,
    private val parsingDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val clock: () -> Long = System::currentTimeMillis,
    private val downloadFolder: File? = null,
    /** The catalogue the downloaded one replaces ([PlaylistLoader.load]): what did not change is taken from it. */
    private val previous: PlaylistContent = PlaylistContent.EMPTY,
) {
    /** The digest of each list of titles read, by its action ([PlaylistContent.digests]). */
    private val digests = java.util.concurrent.ConcurrentHashMap<String, String>()

    val urls: XtreamUrlBuilder = XtreamUrlBuilder(credentials)

    /**
     * A list of the catalogue (channels, movies, series, categories), element by element: a large panel's list is tens
     * of megabytes, and read whole it took several times that in memory (the bytes, the text, the JSON tree), more
     * than an entry-level TV gives an app. Elements [decode] rejects are dropped, as [lossyList] does.
     */
    private suspend fun <T> getList(action: String, decode: (JsonElement) -> T?): List<T> = download(action) { file ->
        // A cancelled load stops at the next read or element: a list nobody waits for is not read to its end.
        decodeList(file, checkActive = { ensureActive() }) { ensureActive(); decode(it) }
    }

    /**
     * A list of titles: the ones of [previous] that did not change are kept, one by one as they are read, so that a
     * refresh never holds a second copy of the catalogue. The very same answer as the last one is not read at all:
     * [known] is its list. [address]: a stream's, which the titles are made with (the server, the login, the format).
     */
    private suspend fun <T : Any> getTitles(action: String, address: String, known: List<T>, id: (T) -> String, decode: (JsonElement) -> T?): List<T> =
        download(action) { file ->
            // Of the answer and how it is read: another server, login, format, rule or year (a title's) is another digest.
            val sha = MessageDigest.getInstance("SHA-256")
            sha.update("$READING_RULES ${TitleParser.latestYear} $address ".encodeToByteArray())
            val unchanged = Unchanged(known, id)
            val seen = HashSet<String>()
            val titles = decodeList(
                file, checkActive = { ensureActive() }, digest = sha,
                known = {
                    val digest = sha.digest().joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }
                    digests[action] = digest
                    known.takeIf { it.isNotEmpty() && previous.digests[action] == digest }
                },
            ) { json ->
                ensureActive()
                // A panel listing a stream twice would break the lists (one key per row): its first is kept.
                decode(json)?.takeIf { seen.add(id(it)) }?.let(unchanged::of)
            }
            unchanged.list(titles)
        }

    private suspend fun <T> download(action: String, read: CoroutineScope.(File) -> List<T>): List<T> {
        val file = withContext(Dispatchers.IO) {
            downloadFolder?.mkdirs()
            File.createTempFile("xtream-", ".json", downloadFolder)
        }
        try {
            http.download(urls.apiUrl(action, emptyMap()), headers.toMap(), file)
            return withContext(parsingDispatcher) { read(file) }
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { file.delete() }
        }
    }

    private suspend fun getJson(action: String? = null, parameters: Map<String, String> = emptyMap()): JsonElement {
        val url = urls.apiUrl(action, parameters)
        val raw = http.get(url, headers.toMap())
        return withContext(parsingDispatcher) {
            val data = Gzip.gunzipIfNeeded(raw)
            if (data.isEmpty()) throw HttpException.EmptyResponse()
            // Not JSON, or nested deep enough to overflow the stack.
            parseJsonOrNull(data.decodeToStringWithoutBom()) ?: throw XtreamException.InvalidResponse()
        }
    }

    // Account

    /** Logs in and returns the account status. Throws [XtreamException] for refused or inactive accounts. */
    suspend fun authenticate(): AccountInfo {
        val root = getJson() as? kotlinx.serialization.json.JsonObject ?: throw XtreamException.InvalidResponse()
        val user = XtreamUserInfo.from(root["user_info"]) ?: throw XtreamException.InvalidResponse()
        if (!user.auth) throw XtreamException.AuthenticationFailed(user.message)
        val status = user.status ?: "Active"
        if (status.lowercase() != "active") throw XtreamException.AccountNotActive(status)
        val server = XtreamServerInfo.from(root["server_info"])
        return AccountInfo(
            username = user.username ?: credentials.username,
            status = status,
            isTrial = user.isTrial,
            expiresAt = user.expDate?.let { millis(it) },
            createdAt = user.createdAt?.let { millis(it) },
            activeConnections = user.activeConnections,
            maxConnections = user.maxConnections,
            allowedOutputFormats = user.allowedOutputFormats,
            message = user.message?.nilIfBlank(),
            serverTimeZone = server?.timezone,
            serverUrl = server?.url,
        )
    }

    // Catalogue

    private suspend fun categories(action: String, type: ContentType): List<MediaCategory> =
        getList(action, XtreamCategoryDto::from)
            .map { MediaCategory("${type.rawValue}-${it.id}", it.name, type) }

    suspend fun liveCategories(): List<MediaCategory> = categories("get_live_categories", ContentType.LIVE)

    suspend fun movieCategories(): List<MediaCategory> = categories("get_vod_categories", ContentType.MOVIE)

    suspend fun seriesCategories(): List<MediaCategory> = categories("get_series_categories", ContentType.SERIES)

    suspend fun liveStreams(format: XtreamOutputFormat): List<Channel> =
        getTitles("get_live_streams", urls.liveUrl(0, format), previous.channels, { it.id }) { json ->
            val dto = XtreamLiveStreamDto.from(json) ?: return@getTitles null
            Channel(
                id = "x${dto.streamId}",
                name = dto.name,
                number = dto.number,
                logoUrl = Urls.lenient(dto.icon),
                categoryId = "live-${dto.categoryId ?: "0"}",
                streamUrl = urls.liveUrl(dto.streamId, format),
                epgId = dto.epgChannelId,
                catchup = if (dto.tvArchive) CatchupInfo(CatchupInfo.Mode.XTREAM, maxOf(dto.tvArchiveDuration ?: 1, 1)) else null,
                xtreamStreamId = dto.streamId,
            )
        }

    suspend fun movies(): List<Movie> =
        getTitles("get_vod_streams", urls.movieUrl(0, null), previous.movies, { it.id }) { json ->
            val dto = XtreamVodStreamDto.from(json) ?: return@getTitles null
            val (name, yearInTitle) = TitleParser.splitYear(dto.name)
            Movie(
                id = "x${dto.streamId}",
                name = name,
                posterUrl = Urls.lenient(dto.icon),
                categoryId = "movie-${dto.categoryId ?: "0"}",
                streamUrl = urls.movieUrl(dto.streamId, dto.containerExtension),
                rating = dto.rating ?: dto.rating5?.times(2)?.takeIf { it.isFinite() },
                year = dto.year ?: yearInTitle,
                addedAt = dto.added,
                plot = dto.plot,
                xtreamStreamId = dto.streamId,
                containerExtension = dto.containerExtension,
                tmdbId = dto.tmdbId,
            )
        }

    suspend fun series(): List<Series> =
        getTitles("get_series", "", previous.series, { it.id }) { json ->
            val dto = XtreamSeriesDto.from(json) ?: return@getTitles null
            val (name, yearInTitle) = TitleParser.splitYear(dto.name)
            Series(
                id = "x${dto.seriesId}",
                name = name,
                coverUrl = Urls.lenient(dto.cover),
                categoryId = "series-${dto.categoryId ?: "0"}",
                plot = dto.plot,
                rating = dto.rating,
                year = dto.year ?: yearInTitle,
                genre = dto.genre,
                cast = dto.cast,
                director = dto.director,
                addedAt = dto.lastModified,
                xtreamSeriesId = dto.seriesId,
                tmdbId = dto.tmdbId,
            )
        }

    /**
     * Downloads the whole catalogue: account first, then the six lists, [CATALOGUE_REQUESTS] at a time (busy panels
     * refuse more requests at once, and count them against the address that may be playing a stream). A section the
     * panel does not offer is empty; any other failure fails the load (see [section]).
     */
    suspend fun fetchContent(format: XtreamOutputFormat): PlaylistContent {
        val account = authenticate()
        // Respect the panel's allowed formats: fall back to TS when HLS is not offered.
        val allowed = account.allowedOutputFormats.map { it.lowercase() }
        val effectiveFormat = if (allowed.isNotEmpty() && format.rawValue !in allowed) {
            if ("m3u8" in allowed) XtreamOutputFormat.M3U8 else XtreamOutputFormat.TS
        } else {
            format
        }
        return coroutineScope {
            val gate = Semaphore(CATALOGUE_REQUESTS)
            val liveCats = async { gate.withPermit { attempt { liveCategories() } } }
            val movieCats = async { gate.withPermit { attempt { movieCategories() } } }
            val seriesCats = async { gate.withPermit { attempt { seriesCategories() } } }
            val channels = async { gate.withPermit { attempt { liveStreams(effectiveFormat) } } }
            val movies = async { gate.withPermit { attempt { movies() } } }
            val series = async { gate.withPermit { attempt { series() } } }
            val resolvedChannels = section(channels.await()) { gate.withPermit { liveStreams(effectiveFormat) } }
            val resolvedMovies = section(movies.await()) { gate.withPermit { movies() } }
            val resolvedSeries = section(series.await()) { gate.withPermit { series() } }
            PlaylistContent(
                channels = resolvedChannels,
                movies = resolvedMovies,
                series = resolvedSeries,
                liveCategories = categoriesWithOrphans(section(liveCats.await()) { gate.withPermit { liveCategories() } }, resolvedChannels.map { it.categoryId }, ContentType.LIVE),
                movieCategories = categoriesWithOrphans(section(movieCats.await()) { gate.withPermit { movieCategories() } }, resolvedMovies.map { it.categoryId }, ContentType.MOVIE),
                seriesCategories = categoriesWithOrphans(section(seriesCats.await()) { gate.withPermit { seriesCategories() } }, resolvedSeries.map { it.categoryId }, ContentType.SERIES),
                providerEpgUrls = listOf(urls.xmltvUrl),
                account = account,
                fetchedAt = clock(),
                digests = digests.toMap(),
            )
        }
    }

    internal fun isMissingSection(error: Throwable): Boolean =
        (error is HttpException.BadStatus && error.code == 404) || error is HttpException.EmptyResponse ||
            error is XtreamException.InvalidResponse

    private suspend fun <T> attempt(block: suspend () -> List<T>): Result<List<T>> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    /**
     * One list of the catalogue. A section the panel does not offer (some disable VOD or series: 404, an
     * empty answer, JSON that is not a list) is empty. Any other failure (network, server error, refusal, a
     * list cut short or not JSON at all) is retried once on its own, as busy panels refuse parallel requests,
     * then thrown: a refresh that quietly lost a section would replace the saved catalogue with a partial one.
     */
    private suspend fun <T> section(first: Result<List<T>>, retry: suspend () -> List<T>): List<T> {
        val error = first.exceptionOrNull() ?: return first.getOrThrow()
        if (isMissingSection(error)) return emptyList()
        return try {
            retry()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (isMissingSection(e)) emptyList() else throw e
        }
    }

    // Details

    suspend fun movieDetails(streamId: Int): MediaDetails {
        val response = XtreamVodInfoResponse.from(getJson("get_vod_info", mapOf("vod_id" to streamId.toString())))
            ?: throw XtreamException.InvalidResponse()
        val info = response.info
        return MediaDetails(
            title = info?.name ?: response.movieData?.name ?: "",
            originalTitle = info?.originalName,
            plot = info?.plot,
            cast = info?.cast,
            director = info?.director,
            genre = info?.genre,
            releaseDate = info?.releaseDate,
            durationSeconds = info?.durationSecs,
            rating = info?.rating,
            posterUrl = Urls.lenient(info?.movieImage ?: info?.cover),
            backdropUrl = backdropUrl(info?.backdrops.orEmpty()),
            trailerYouTubeId = info?.youtubeTrailer,
            tmdbId = info?.tmdbId,
            streamSpecs = info?.streamSpecs,
            // Kept even when `info` is missing or empty (`[]`): the details were asked, and held no technical block.
            providerInfo = info?.providerInfo ?: ProviderInfo(),
        )
    }

    /** Seasons and episodes of a series; episodes may come as a dictionary by season or as arrays. */
    suspend fun seriesDetails(seriesId: Int): SeriesDetails {
        val response = XtreamSeriesInfoResponse.from(getJson("get_series_info", mapOf("series_id" to seriesId.toString())))
            ?: throw XtreamException.InvalidResponse()
        val info = response.info
        val details = MediaDetails(
            title = info?.name ?: "",
            plot = info?.plot,
            cast = info?.cast,
            director = info?.director,
            genre = info?.genre,
            releaseDate = info?.releaseDate,
            rating = info?.rating,
            posterUrl = Urls.lenient(info?.cover ?: info?.movieImage),
            backdropUrl = backdropUrl(info?.backdrops.orEmpty()),
            trailerYouTubeId = info?.youtubeTrailer,
            tmdbId = info?.tmdbId,
        )
        val seasonMeta = LinkedHashMap<Int, XtreamSeasonDto>()
        for (season in response.seasons) seasonMeta.putIfAbsent(season.seasonNumber, season)
        val seasons = response.episodes.keys.sorted().map { number ->
            val episodes = response.episodes[number].orEmpty().mapIndexed { index, dto ->
                val episodeNumber = dto.episodeNumber ?: (index + 1)
                Episode(
                    id = dto.id,
                    // Its own title, without the series' name, tags or code; else an English name of the core's own,
                    // which the app shows in its language (PlaceholderNames).
                    title = EpisodeTitles.clean(dto.title.orEmpty(), info?.name, episodeNumber),
                    season = number,
                    number = episodeNumber,
                    streamUrl = urls.episodeUrl(dto.id, dto.containerExtension),
                    posterUrl = Urls.lenient(dto.info?.movieImage ?: dto.info?.cover),
                    plot = dto.info?.plot,
                    durationSeconds = dto.info?.durationSecs,
                    releaseDate = dto.info?.releaseDate,
                    rating = dto.info?.rating,
                )
            }.sortedBy { it.number }
            val meta = seasonMeta[number]
            Season(
                number = number,
                name = meta?.name ?: "Season $number",
                episodes = episodes,
                coverUrl = Urls.lenient(meta?.cover),
                overview = meta?.overview,
            )
        }
        return SeriesDetails(details, seasons)
    }

    // Guide

    /** Now / next for one channel, without downloading the full XMLTV. */
    suspend fun shortEpg(streamId: Int, epgChannelId: String, limit: Int = 4): List<EpgProgram> =
        listings("get_short_epg", mapOf("stream_id" to streamId.toString(), "limit" to limit.toString()), epgChannelId)

    /** Full archive listing for one channel (used for catch-up when no XMLTV is available). */
    suspend fun fullEpg(streamId: Int, epgChannelId: String): List<EpgProgram> =
        listings("get_simple_data_table", mapOf("stream_id" to streamId.toString()), epgChannelId)

    private suspend fun listings(action: String, parameters: Map<String, String>, epgChannelId: String): List<EpgProgram> {
        val listings = XtreamEpgListingDto.listings(getJson(action, parameters)) ?: throw XtreamException.InvalidResponse()
        return listings.map {
            EpgProgram(
                channelId = epgChannelId,
                start = millis(it.start),
                end = millis(it.end),
                title = it.title,
                description = it.description,
            )
        }.sortedBy { it.start }
    }

    companion object {
        /** How many of the catalogue's lists are asked of the panel at once ([fetchContent]). */
        const val CATALOGUE_REQUESTS = 2

        /**
         * Changes with any rule that makes a title from the panel's answer (this file's lists, `XtreamDtos`, `LenientJson`,
         * the addresses, the year in a name): a list kept from other rules is read again though the answer is the same.
         * `TitleRulesTest` fails when one of them changes without it.
         */
        const val READING_RULES = 1

        /**
         * Items sometimes reference categories the panel does not list: add "Other" buckets for them. A category
         * listed twice is kept once (the first), as the lists of the app show one row per id.
         */
        internal fun categoriesWithOrphans(categories: List<MediaCategory>, itemCategoryIds: List<String>, type: ContentType): List<MediaCategory> {
            val result = categories.distinctBy { it.id }.toMutableList()
            val known = result.mapTo(HashSet()) { it.id }
            val added = LinkedHashSet<String>()
            for (id in itemCategoryIds) {
                if (id in known || !added.add(id)) continue
                // An English name of the core's own: the app shows it in its language (PlaceholderNames).
                result.add(MediaCategory(id, if (added.size == 1) "Other" else "Other ${added.size}", type))
            }
            return result
        }

        /**
         * The first backdrop that can be an image. Panels often list TMDb links missing their file
         * (`https://image.tmdb.org/t/p/w1280`, `…/w1280null`): the page would show nothing behind its title.
         */
        internal fun backdropUrl(backdrops: List<String>): String? =
            backdrops.asSequence().mapNotNull(Urls::lenient).firstOrNull { url ->
                val uri = runCatching { URI(url) }.getOrNull() ?: return@firstOrNull true
                uri.host?.endsWith("tmdb.org") != true || uri.path.orEmpty().substringAfterLast('/').contains('.')
            }

        /** Epoch [seconds] (positive, as decoded) in millis; too far to count in millis, the farthest time there is. */
        internal fun millis(seconds: Long): Long = if (seconds > Long.MAX_VALUE / 1000) Long.MAX_VALUE else seconds * 1000
    }
}
