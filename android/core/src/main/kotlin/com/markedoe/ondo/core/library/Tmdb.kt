package com.markedoe.ondo.core.library

import com.markedoe.ondo.core.TextNormalizer
import com.markedoe.ondo.core.model.Movie
import com.markedoe.ondo.core.model.Series
import com.markedoe.ondo.core.net.HttpClient
import com.markedoe.ondo.core.net.HttpException
import com.markedoe.ondo.core.net.Urls
import com.markedoe.ondo.core.parsing.TitleParser
import kotlin.math.abs
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** TMDb's rating of a title: its viewers' average vote out of 10, and how many voted. */
data class TmdbRating(val average: Double, val votes: Int)

/** One entry of TMDb's trending list. */
data class TmdbItem(
    val id: Int,
    val mediaType: MediaType,
    val title: String,
    val originalTitle: String? = null,
    val posterPath: String? = null,
    val backdropPath: String? = null,
    val overview: String? = null,
    val year: Int? = null,
    val voteAverage: Double? = null,
    val voteCount: Int? = null,
) {
    enum class MediaType { MOVIE, TV, PERSON, UNKNOWN }

    /** The average with the number of votes it comes from; null when nobody voted. */
    val rating: TmdbRating?
        get() {
            val average = voteAverage?.takeIf { it > 0 } ?: return null
            val votes = voteCount?.takeIf { it > 0 } ?: return null
            return TmdbRating(average, votes)
        }

    val posterUrl: String?
        get() = posterPath?.let { "https://image.tmdb.org/t/p/w342$it" }?.takeIf(Urls::isValidAbsolute)

    val backdropUrl: String?
        get() = backdropPath?.let { "https://image.tmdb.org/t/p/w1280$it" }?.takeIf(Urls::isValidAbsolute)

    companion object {
        /** `null` when the item has no integer `id` (the whole page is then rejected, as on Apple platforms). */
        internal fun from(json: JsonElement): TmdbItem? {
            val o = json as? JsonObject ?: return null
            val id = (o["id"] as? JsonPrimitive)?.takeIf { !it.isString && it !is JsonNull }?.content?.toIntOrNull() ?: return null
            val mediaType = when (string(o["media_type"])) {
                "movie" -> MediaType.MOVIE
                "tv" -> MediaType.TV
                "person" -> MediaType.PERSON
                else -> MediaType.UNKNOWN
            }
            val date = string(o["release_date"]) ?: string(o["first_air_date"])
            return TmdbItem(
                id = id,
                mediaType = mediaType,
                title = string(o["title"]) ?: string(o["name"]) ?: "",
                originalTitle = string(o["original_title"]) ?: string(o["original_name"]),
                posterPath = string(o["poster_path"]),
                backdropPath = string(o["backdrop_path"]),
                overview = string(o["overview"]),
                year = date?.take(4)?.toIntOrNull(),
                voteAverage = (o["vote_average"] as? JsonPrimitive)?.takeIf { !it.isString && it !is JsonNull }?.content?.toDoubleOrNull(),
                voteCount = (o["vote_count"] as? JsonPrimitive)?.takeIf { !it.isString && it !is JsonNull }?.content?.toIntOrNull(),
            )
        }

        private fun string(element: JsonElement?): String? =
            (element as? JsonPrimitive)?.takeIf { it.isString }?.content
    }
}

/** Minimal TMDb client. Accepts a v3 API key or a v4 read access token (longer than 40 characters). */
class TmdbClient(
    credential: String,
    private val http: HttpClient,
    val language: String = "en-US",
) {
    val credential: String = credential.trim()

    private val usesBearerToken: Boolean
        get() = credential.length > 40

    /** GET on the v3 API: the key goes in the query, a v4 token in the Authorization header (never in the address). */
    private suspend fun get(path: String, query: List<Pair<String, String>> = emptyList()): JsonElement {
        val items = query + ("language" to language) + if (usesBearerToken) emptyList() else listOf("api_key" to credential)
        val url = "https://api.themoviedb.org/3/$path?" + Urls.query(items)
        val headers = if (usesBearerToken) {
            mapOf("Authorization" to "Bearer $credential", "Accept" to "application/json")
        } else {
            mapOf("Accept" to "application/json")
        }
        return try {
            Json.parseToJsonElement(http.get(url, headers).decodeToString())
        } catch (e: IllegalArgumentException) {
            throw SerializationException("Not a TMDb answer: ${e.message}")
        }
    }

    /**
     * Asks TMDb whether it accepts the key or token (`/authentication`), before it is saved: false when TMDb refuses it
     * (401, or its own `{"success": false}`); a network failure, or an answer that is not TMDb's, throws.
     */
    suspend fun isAccepted(): Boolean {
        val answer = try {
            get("authentication")
        } catch (e: HttpException.BadStatus) {
            if (e.code == 401) return false
            throw e
        }
        val success = ((answer as? JsonObject)?.get("success") as? JsonPrimitive)?.takeIf { !it.isString && it !is JsonNull }
            ?: throw SerializationException("Not a TMDb answer")
        return success.content.toBooleanStrictOrNull() ?: throw SerializationException("Not a TMDb answer")
    }

    /** Trending movies and series (people are filtered out). */
    suspend fun trending(window: String = "week"): List<TmdbItem> =
        results(get("trending/all/$window")).filter { it.mediaType == TmdbItem.MediaType.MOVIE || it.mediaType == TmdbItem.MediaType.TV }

    /** TMDb's search results with this title (and a year one apart at most, when known), in TMDb's order. */
    private suspend fun sameTitle(kind: String, title: String, year: Int?): Sequence<TmdbItem> {
        val key = CatalogueMatcher.key(title)
        if (key.isEmpty()) return emptySequence()
        return results(get("search/$kind", listOf("query" to CatalogueMatcher.searchQuery(title))))
            .asSequence()
            .filter { item ->
                listOfNotNull(item.title, item.originalTitle).map(CatalogueMatcher::key).contains(key) &&
                    (year == null || item.year == null || CatalogueMatcher.closeYears(year, item.year))
            }
    }

    /**
     * Everything the app shows of a title from TMDb, in one call: its backdrop, trailer ([TmdbVideo.best]), rating, directors
     * and first billed cast. By the TMDb id the provider gave, else the first search result with the same title (and a year
     * one apart at most, when known). Null when TMDb has no such title; a failed request throws.
     */
    suspend fun titleInfo(series: Boolean, tmdbId: String?, title: String, year: Int?): TmdbTitleInfo? {
        val kind = if (series) "tv" else "movie"
        tmdbId?.trim()?.toIntOrNull()?.takeIf { it > 0 }?.let { id ->
            try {
                return infoOf(kind, id)
            } catch (e: HttpException.BadStatus) {
                // An id TMDb does not know (a provider's mistake): searched by title instead.
                if (e.code != 404) throw e
            } catch (e: SerializationException) {
                // Not a title's page: searched by title instead.
            }
        }
        val match = sameTitle(kind, title, year).firstOrNull() ?: return null
        return infoOf(kind, match.id).let { it.copy(backdropUrl = it.backdropUrl ?: match.backdropUrl, rating = it.rating ?: match.rating) }
    }

    private suspend fun infoOf(kind: String, id: Int): TmdbTitleInfo {
        val viewer = language.substringBefore('-').lowercase()
        // Videos and logos in the viewer's language, in English, and without a language.
        val languages = listOf(viewer, "en", "null").distinct().joinToString(",")
        val series = kind == "tv"
        // Credits, videos, logos and the titles TMDb recommends with it: one request. A series' `credits` are only its
        // latest season's: its `aggregate_credits` have the cast of every season (a page of an earlier one names them).
        // `translations`: its overview in every language, so that the English one needs no request of its own.
        val credits = if (series) "aggregate_credits" else "credits"
        val details = get(
            "$kind/$id",
            listOf("append_to_response" to "$credits,videos,recommendations,images,translations", "include_video_language" to languages, "include_image_language" to languages),
        ) as? JsonObject
            ?: throw SerializationException("Not a TMDb answer")
        val item = TmdbItem.from(details) ?: throw SerializationException("TMDb title without id")
        val people = details[credits] as? JsonObject
        fun part(name: String) = (people?.get(name) as? JsonArray).orEmpty()
        fun persons(list: List<JsonElement>) = list.mapNotNull { TmdbPerson.from(it) }.filter { it.name.isNotBlank() }.distinctBy { it.id }
        // A series' crew names its jobs in a list (`jobs: [{job}]`), a movie's in `job`.
        fun isDirector(person: JsonElement): Boolean {
            val o = person as? JsonObject ?: return false
            if ((o["job"] as? JsonPrimitive)?.content == "Director") return true
            return (o["jobs"] as? JsonArray).orEmpty().any { ((it as? JsonObject)?.get("job") as? JsonPrimitive)?.content == "Director" }
        }
        // A series' makers are its creators (`created_by`): the episodes' directors are not the series'.
        val creators = if (series) persons((details["created_by"] as? JsonArray).orEmpty()) else emptyList()
        val directors = creators.ifEmpty { persons(part("crew").filter(::isDirector)) }
        val cast = persons(
            part("cast").withIndex().sortedWith(compareBy({ order(it.value) }, { it.index })).map { it.value },
        ).take(if (series) TmdbTitleInfo.SERIES_CAST_LIMIT else TmdbTitleInfo.CAST_LIMIT)
        val videos = ((details["videos"] as? JsonObject)?.get("results") as? JsonArray).orEmpty().mapNotNull { TmdbVideo.from(it) }
        val genres = (details["genres"] as? JsonArray).orEmpty().mapNotNull { TmdbGenre.from(it) }
        val ownType = if (kind == "tv") TmdbItem.MediaType.TV else TmdbItem.MediaType.MOVIE
        // A recommendation without its type is of the title's own.
        val related = (((details["recommendations"] as? JsonObject)?.get("results")) as? JsonArray).orEmpty()
            .mapNotNull { TmdbItem.from(it)?.let { found -> if (found.mediaType == TmdbItem.MediaType.UNKNOWN) found.copy(mediaType = ownType) else found } }
            .filter { (it.mediaType == TmdbItem.MediaType.MOVIE || it.mediaType == TmdbItem.MediaType.TV) && it.title.isNotBlank() }
            .take(TmdbTitleInfo.RELATED_LIMIT)
        val logos = ((details["images"] as? JsonObject)?.get("logos") as? JsonArray).orEmpty().mapNotNull { TmdbLogo.from(it) }
        return TmdbTitleInfo(
            item.id, item.backdropUrl, TmdbVideo.best(videos, viewer)?.key, item.rating, directors, cast, genres, related, TmdbLogo.best(logos, viewer)?.url,
            releaseDate = releaseDate(details, series),
            overview = overview(details, item.overview),
        )
    }

    /** What the title is about ([TitleOverview.of]); without translations in the answer, its own text, in the language asked. */
    private fun overview(details: JsonObject, own: String?): TitleOverview {
        val translations = ((details["translations"] as? JsonObject)?.get("translations") as? JsonArray).orEmpty().mapNotNull { element ->
            val o = element as? JsonObject ?: return@mapNotNull null
            fun string(json: JsonObject, key: String) = (json[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val spoken = string(o, "iso_639_1")?.lowercase() ?: return@mapNotNull null
            val text = (o["data"] as? JsonObject)?.let { string(it, "overview") } ?: return@mapNotNull null
            "$spoken-${string(o, "iso_3166_1").orEmpty().uppercase()}" to text
        }
        return TitleOverview.of(language, translations.ifEmpty { listOf(language to own.orEmpty()) })
    }

    /**
     * The date the carousel counts a title's release from ([RecentReleases]): a movie's `release_date`; for a series, its
     * latest episode's (`last_episode_to_air`, `last_air_date`), else its latest season's, else its first (`first_air_date`).
     * A full date only; null when TMDb gives none.
     */
    private fun releaseDate(details: JsonObject, series: Boolean): String? {
        fun date(element: JsonElement?) = (element as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { RecentReleases.epochDay(it) != null }
        if (!series) return date(details["release_date"])
        val latest = listOfNotNull(date((details["last_episode_to_air"] as? JsonObject)?.get("air_date")), date(details["last_air_date"])).maxOrNull()
        val season = (details["seasons"] as? JsonArray).orEmpty().mapNotNull { date((it as? JsonObject)?.get("air_date")) }.maxOrNull()
        return latest ?: season ?: date(details["first_air_date"])
    }

    /** A person's place in a title's billing (`order`); unbilled last. */
    private fun order(person: JsonElement): Int =
        ((person as? JsonObject)?.get("order") as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toIntOrNull() ?: Int.MAX_VALUE

    /**
     * The episodes TMDb knows of season [season] of series [seriesId] (`/tv/{id}/season/{n}`): their number, name, still
     * and overview, in the viewer's language. One request for a whole season. Empty when TMDb has no such season (404).
     */
    suspend fun seasonEpisodes(seriesId: Int, season: Int): List<TmdbEpisode> {
        val answer = try {
            get("tv/$seriesId/season/$season")
        } catch (e: HttpException.BadStatus) {
            if (e.code == 404) return emptyList()
            throw e
        }
        val page = answer as? JsonObject ?: throw SerializationException("Not a TMDb answer")
        val episodes = page["episodes"] as? JsonArray ?: throw SerializationException("TMDb season without episodes")
        return episodes.mapNotNull { TmdbEpisode.from(it) }.distinctBy { it.number }
    }

    /** TMDb's genres of movies or series, in the viewer's language. */
    suspend fun genres(series: Boolean): List<TmdbGenre> {
        val page = get(if (series) "genre/tv/list" else "genre/movie/list") as? JsonObject ?: throw SerializationException("Not a TMDb answer")
        return (page["genres"] as? JsonArray).orEmpty().mapNotNull { TmdbGenre.from(it) }
    }

    /** The most popular movies or series of a genre, a page (20) at a time. */
    suspend fun discover(series: Boolean, genreId: Int, page: Int): List<TmdbItem> {
        val type = if (series) TmdbItem.MediaType.TV else TmdbItem.MediaType.MOVIE
        return results(get(if (series) "discover/tv" else "discover/movie", listOf("with_genres" to genreId.toString(), "sort_by" to "popularity.desc", "page" to page.toString())))
            .map { if (it.mediaType == TmdbItem.MediaType.UNKNOWN) it.copy(mediaType = type) else it }
    }

    /** The people TMDb finds for a search (actors, directors…), the most popular first. */
    suspend fun people(query: String): List<TmdbPerson> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        return persons(get("search/person", listOf("query" to trimmed))).sortedByDescending { it.popularity }
    }

    /** The person TMDb knows best by this name (its most popular match), if any. */
    suspend fun person(name: String): TmdbPerson? {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return null
        return persons(get("search/person", listOf("query" to trimmed))).maxByOrNull { it.popularity }
    }

    /** Movies and series a person played in or worked on (directing, writing…), newest first, each once. */
    suspend fun credits(personId: Int): List<TmdbItem> {
        val credits = get("person/$personId/combined_credits") as? JsonObject ?: throw SerializationException("Not a TMDb answer")
        fun part(name: String) = (credits[name] as? JsonArray)?.map { TmdbItem.from(it) ?: throw SerializationException("TMDb item without id") }.orEmpty()
        val seen = HashSet<String>()
        return (part("cast") + part("crew"))
            .filter { (it.mediaType == TmdbItem.MediaType.MOVIE || it.mediaType == TmdbItem.MediaType.TV) && seen.add("${it.mediaType}-${it.id}") }
            .sortedByDescending { it.year ?: Int.MIN_VALUE }
    }

    private fun results(page: JsonElement): List<TmdbItem> {
        val results = (page as? JsonObject)?.get("results") as? JsonArray ?: throw SerializationException("TMDb response without results")
        return results.map { TmdbItem.from(it) ?: throw SerializationException("TMDb item without id") }
    }

    private fun persons(page: JsonElement): List<TmdbPerson> {
        val results = (page as? JsonObject)?.get("results") as? JsonArray ?: throw SerializationException("TMDb response without results")
        return results.map { TmdbPerson.from(it) ?: throw SerializationException("TMDb person without id") }
    }
}

/** What TMDb says about a title ([TmdbClient.titleInfo]). */
data class TmdbTitleInfo(
    val tmdbId: Int,
    val backdropUrl: String?,
    /** The YouTube key of its trailer. */
    val trailerKey: String?,
    val rating: TmdbRating?,
    val directors: List<TmdbPerson>,
    /** The first billed, [CAST_LIMIT] at most ([SERIES_CAST_LIMIT] for a series, every season's). */
    val cast: List<TmdbPerson>,
    /** Its genres, named in the viewer's language. */
    val genres: List<TmdbGenre> = emptyList(),
    /** The titles TMDb recommends with it, [RELATED_LIMIT] at most. */
    val related: List<TmdbItem> = emptyList(),
    /** Its title as a picture, its logo ([TmdbLogo.best]). */
    val logoUrl: String? = null,
    /** "2026-11-02": a movie's release, a series' latest episode or season ([TmdbClient.titleInfo]); null when TMDb gives none. */
    val releaseDate: String? = null,
    /** What it is about, in the language asked; null when not read. */
    val overview: TitleOverview? = null,
) {
    companion object {
        const val CAST_LIMIT = 20

        /**
         * A series' cast is every season's (`aggregate_credits`): more of it is kept, so that the actors a provider
         * names for an earlier season find their photos.
         */
        const val SERIES_CAST_LIMIT = 60
        const val RELATED_LIMIT = 20
    }
}

/** An episode on TMDb ([TmdbClient.seasonEpisodes]): its number in its season, its name, still and overview. */
data class TmdbEpisode(val number: Int, val name: String? = null, val stillPath: String? = null, val overview: String? = null) {
    val stillUrl: String?
        get() = stillPath?.let { "https://image.tmdb.org/t/p/w300$it" }?.takeIf(Urls::isValidAbsolute)

    companion object {
        internal fun from(json: JsonElement): TmdbEpisode? {
            val o = json as? JsonObject ?: return null
            val number = (o["episode_number"] as? JsonPrimitive)?.takeIf { !it.isString && it !is JsonNull }?.content?.toIntOrNull() ?: return null
            fun string(key: String) = (o[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
            return TmdbEpisode(number, string("name"), string("still_path"), string("overview"))
        }
    }
}

/** A genre on TMDb: its id, and its name in the viewer's language. */
data class TmdbGenre(val id: Int, val name: String) {
    companion object {
        internal fun from(json: JsonElement): TmdbGenre? {
            val o = json as? JsonObject ?: return null
            val id = (o["id"] as? JsonPrimitive)?.takeIf { !it.isString && it !is JsonNull }?.content?.toIntOrNull() ?: return null
            val name = (o["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim().orEmpty()
            return if (name.isEmpty()) null else TmdbGenre(id, name)
        }
    }
}

/** A person on TMDb (actor, director…). */
data class TmdbPerson(
    val id: Int,
    val name: String,
    /** "Acting", "Directing"… */
    val department: String? = null,
    val profilePath: String? = null,
    val popularity: Double = 0.0,
) {
    val profileUrl: String?
        get() = profilePath?.let { "https://image.tmdb.org/t/p/w185$it" }?.takeIf(Urls::isValidAbsolute)

    companion object {
        internal fun from(json: JsonElement): TmdbPerson? {
            val o = json as? JsonObject ?: return null
            val id = (o["id"] as? JsonPrimitive)?.takeIf { !it.isString && it !is JsonNull }?.content?.toIntOrNull() ?: return null
            fun string(key: String) = (o[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
            return TmdbPerson(
                id = id,
                name = string("name").orEmpty(),
                department = string("known_for_department"),
                profilePath = string("profile_path"),
                popularity = (o["popularity"] as? JsonPrimitive)?.takeIf { !it.isString && it !is JsonNull }?.content?.toDoubleOrNull() ?: 0.0,
            )
        }
    }
}

/** A trending title found in the user's catalogue. */
sealed interface TrendingMatch {
    val trending: TmdbItem
    val id: String

    data class MovieMatch(val movie: Movie, override val trending: TmdbItem) : TrendingMatch {
        override val id: String
            get() = "m-" + movie.id
    }

    data class SeriesMatch(val series: Series, override val trending: TmdbItem) : TrendingMatch {
        override val id: String
            get() = "s-" + series.id
    }
}

/** Finds which trending titles exist in the user's catalogue (`"FR - Sandstorm (2021) 4K"` <-> `"Sandstorm"`). */
object CatalogueMatcher {
    private val bracketed = Regex("""\[[^\]]*]""")

    /**
     * A provider's tag between bars, before or after the name: "|FR-4K DV| MobLand", "MobLand |MULTI|". A bar followed
     * by a space only separates parts of the name: "FR | Sandstorm | 4K" keeps "Sandstorm".
     */
    private val barred = Regex("""\|[^|\s][^|]{0,23}\|""")
    private val parenthesized = Regex("""\([^)]*\)""")

    internal fun key(title: String): String = words(title).joinToString("")

    /** The words to search a title with: `"FR - Sandstorm (2021) 4K"` -> `"sandstorm"`. */
    internal fun searchQuery(title: String): String = words(title).joinToString(" ")

    /** Release years one apart at most (release dates differ between countries), however absurd the one a panel sent. */
    internal fun closeYears(a: Int, b: Int): Boolean = abs(a.toLong() - b.toLong()) <= 1

    /**
     * Words after a title that name a copy's language or version, not the film ("Sandstorm VF", "Sandstorm VOSTFR",
     * "Sandstorm EN", "EN - Sandstorm"). Only at either end, and never the whole title ("Vost" stays "Vost").
     */
    private val versionWords = setOf(
        "vf", "vff", "vfq", "vfi", "vo", "vost", "vostfr", "vosta", "stfr", "subfr", "frsub", "truefrench", "french", "english",
        "subbed", "dubbed", "dub", "sub", "dual", "en", "eng", "fr", "es", "esp", "de", "ger", "ita", "pt", "br", "ar", "tr", "nl", "pl",
    )

    /**
     * The film a catalogue title stands for, whatever its copy: `"FR - Sandstorm (2021) 4K"`, `"Sandstorm VOSTFR"` and
     * `"Sandstorm [MULTI]"` -> `"sandstorm"`. Empty when nothing is left of the title.
     */
    fun filmKey(title: String): String {
        val words = words(title).toMutableList()
        while (words.size > 1 && words.last() in versionWords) words.removeAt(words.size - 1)
        while (words.size > 1 && words.first() in versionWords) words.removeAt(0)
        return words.joinToString("")
    }

    /**
     * Whether two catalogue titles are copies of one film (another language, another quality): the same [filmKey] and
     * release years one apart at most, when both are known (from the field, else from the title). A remake of another
     * year is another film.
     */
    fun isSameFilm(a: String, aYear: Int?, b: String, bYear: Int?): Boolean {
        val key = filmKey(a)
        if (key.isEmpty() || key != filmKey(b)) return false
        val first = aYear ?: TitleParser.splitYear(a).year
        val second = bYear ?: TitleParser.splitYear(b).year
        return first == null || second == null || closeYears(first, second)
    }

    /** Words of a copy's quality or edition, never the film's, in a provider's title ("Sandstorm MULTI 4K"). */
    private val qualityWords = setOf("multi", "4k", "uhd", "fhd", "hd", "sd", "hdr", "dv", "hevc", "x265", "h265", "1080p", "720p", "2160p", "vfq", "imax")

    /**
     * A copy's codec, source or rip ("x264", "WEB-DL", "BluRay"), and languages and forms no chip names ("HINDI",
     * "SUBFRENCH", "HDR10+"): the provider's words, never the film's.
     */
    private val releaseWords = setOf(
        "x264", "h264", "avc", "web-dl", "webdl", "webrip", "web-rip", "hdrip", "bdrip", "brrip", "bluray", "blu-ray",
        "dvdrip", "hdtv", "remux", "60fps", "50fps", "hq", "lq", "hdr10+", "subfrench", "hindi", "latino",
    )

    /**
     * Every word of the providers' tags: the ones above and every word a version's chip reads ([FilmVersions.TAG_WORDS],
     * its copies' markers and its languages' codes), so a word that gives a chip is never part of the title the versions
     * are grouped by.
     */
    private val tagWords: Set<String> = versionWords + qualityWords + releaseWords + FilmVersions.TAG_WORDS.keys +
        FilmVersions.SOURCE_WORDS.keys + FilmVersions.SOURCE_CAPS.keys

    /** Copies' markers that are also words or letters of titles ("Cam", "Ts"): tags only in capitals, as the chips read them. */
    private val capitalsOnly: Set<String> = FilmVersions.SOURCE_CAPS.keys

    /**
     * Tags that are as often a title's own end ("Piranha 3D", "IT"): tags only in capitals and set apart by a
     * provider's delimiter ("Dune - 3D", "Dune (IT)"), never a title's last or first word alone.
     */
    private val delimitedOnly = setOf("3d", "it", "ru")

    /**
     * The language and country codes providers put before a name and a dash or a bar ("RU - Dune", "GR | Dune",
     * "EX-YU - Dune"). Not the codes of countries whose shows are remade under one name ("US - The Office", "UK - The
     * Office": two series), nor letters of titles ("DC - Titans"); "IT" is a title too ("IT - Welcome to Derry"): it stays
     * in the title, and only rule A, with one TMDb id, reads past it ([FilmVersions.of]).
     */
    private val prefixCodes = setOf(
        "fr", "en", "de", "es", "pt", "br", "nl", "pl", "ru", "tr", "ar", "gr", "in", "se", "no", "dk", "fi", "ro", "al",
        "hu", "cz", "sk", "bg", "hr", "rs", "si", "ba", "mk", "ua", "il", "ir", "pk", "af", "kr", "jp", "cn", "th", "vn",
        "ph", "ku", "be", "ch", "at", "lt", "lv", "ee", "ma", "dz", "tn", "eg", "sa", "ae", "iq", "lb", "bd", "mx", "ex", "yu",
    )

    /**
     * The sound's words a provider adds ("DTS 5.1", "DD+ 5.1", "Atmos 7.1", "(TrueHD Atmos)", "- Atmos"). Never tags
     * alone: "Into the Atmos" and "Atmos" are titles. Taken out only two together ([isSoundPair]), in brackets or after
     * a separator; a short one (three letters at most) only in capitals, like the other tags.
     */
    private val soundWords = setOf("atmos", "truehd", "dts", "dts-hd", "dtshd", "dtsx", "ddp", "dd+", "dd", "eac3", "ac3", "aac")

    /** Channel layouts a provider writes next to a sound word ("DTS 5.1"); never taken out alone ("Studio 5.1"). */
    private val soundLayouts = setOf("2.0", "5.1", "7.1")

    /** One of [soundWords], written as a tag. */
    internal fun isSoundWord(word: String): Boolean {
        val lower = word.lowercase()
        return lower in soundWords && (word.length > 3 || word == word.uppercase())
    }

    /** Two words of the provider's about the sound: a sound word with another one or with a layout, in either order. */
    internal fun isSoundPair(a: String, b: String): Boolean =
        (isSoundWord(a) && (isSoundWord(b) || b in soundLayouts)) || (a in soundLayouts && isSoundWord(b))

    /**
     * Tags that are also words of titles ("French Kiss", "Johnny English", "Dual"): tags only in capitals, like the short
     * ones.
     */
    private val wordLikeTags = setOf("french", "english", "dubbed", "subbed", "dual", "hindi", "latino") + FilmVersions.TITLE_LIKE

    /**
     * A tag of the provider's, not a word of the film's: a language or version, a quality, a codec or a source
     * ([tagWords]). A short one (three letters at most) only in capitals; one that is also a word ([wordLikeTags]) in
     * capitals or [delimited] (after a provider's delimiter, in brackets): "FR", "VF" and "FRENCH" are tags, "De" in
     * "De Gaulle" and "French" in "French Kiss" are words, "Dune - Italiano" is "Dune". [capitalsOnly] and
     * [delimitedOnly] words as they say.
     */
    private fun isTag(word: String, delimited: Boolean = false, first: Boolean = false, allCapitals: Boolean = false): Boolean {
        // Longer than every tag in ASCII: a word of the title, without a copy of it in another case.
        if (word.length > longestTag && word.all { it.code < 0x80 }) return false
        val lower = word.lowercase()
        val capitals = isCapitals(word)
        if (lower in delimitedOnly) return delimited && capitals
        if (lower !in tagWords) return false
        return when {
            lower in capitalsOnly || word.length <= 3 -> capitals
            // A title's first word ("French Kiss", "HINDI MEDIUM"), or a title all in capitals ("THE GOOD GERMAN"): a
            // word, unless a delimiter sets it apart.
            lower in wordLikeTags -> delimited || capitals && !first && !allCapitals
            else -> true
        }
    }

    private val longestTag: Int = (tagWords + delimitedOnly).maxOf { it.length }

    /** [text] is the same in capitals; most are told by their first small letter, without a copy of the text. */
    private fun isCapitals(text: String): Boolean = text.none { it in 'a'..'z' } && text == text.uppercase()

    /** One of [prefixCodes] in capitals ("RU", "EX"): before a name and a delimiter, the provider's. */
    private fun isPrefixCode(word: String): Boolean = word.length in 2..3 && word.all { it in 'A'..'Z' } && word.lowercase() in prefixCodes

    /**
     * Whether a word (lowercase) is one of the providers' tag words, a language, a version, a quality, a codec or a
     * source; not those that are also words of titles in any case ("italian", "cam", "3d").
     */
    fun isTagWord(lower: String): Boolean =
        lower in versionWords || lower in qualityWords || lower in releaseWords ||
            (lower in tagWords && lower !in FilmVersions.TITLE_LIKE && lower !in capitalsOnly && lower !in delimitedOnly)

    /** "Dolby Vision" written out, a quality tag of two words ("The Body 4K DOLBY VISION"); never one word alone. */
    internal fun isVisionPair(a: String, b: String): Boolean = a.equals("dolby", ignoreCase = true) && b.equals("vision", ignoreCase = true)

    private val leadingTag = Regex("""^\s*([\p{L}\p{N}]{2,8}(?:[-+ ][\p{L}\p{N}]{1,6})?)\s*[-:|·]\s+""")
    private val parenthesizedYear = Regex("""\(\s*\d{4}\s*\)""")
    private val whitespace = Regex("""\s+""")
    private val separators = " -:|·_.,"

    /** What sets the provider's sound words apart from a title ("Sand Harbor - Atmos"); not ":", which subtitles use. */
    private const val soundSeparators = "-|·"

    /**
     * A provider's title as people read it, its case kept: without the provider's tags around the name.
     * `"|FR| Le Transport"`, `"[FR] Le Transport"`, `"FR - Le Transport"`, `"STFR| Le Transport"`, `"Le Transport VFF"`,
     * `"Le Transport (MULTI) (2021)"` -> `"Le Transport"`. The title as it is when nothing would be left of it.
     */
    fun displayTitle(title: String): String {
        // Each pattern only where its first character is (the same result, without a regular expression per title of a
        // whole catalogue: FilmVersions cleans every title).
        var name = title
        if ('[' in name) name = name.replace(bracketed, " ")
        if ('|' in name) name = name.replace(barred, " ")
        if ('(' in name) {
            name = name.replace(parenthesizedYear, " ")
            // "(MULTI)", "(VOSTFR 4K)": a group of tags only.
            name = name.replace(parenthesized) { group ->
                val words = group.value.trim('(', ')').split(' ', '-', '/').filter { it.isNotBlank() }
                // "(TrueHD Atmos)", "(Atmos 4K)": the sound's words count in brackets; a layout alone does not ("(5.1)").
                val tags = words.all { isTag(it, true) || isSoundWord(it) || it in soundLayouts } && words.any { isTag(it, true) || isSoundWord(it) }
                if (words.isNotEmpty() && tags) " " else group.value
            }
        }
        // "FR - ", "FR-4K: ", "EN | ", "STFR| " before the name; "ST FR - ", "FR SUB | " are one tag in two words. A
        // provider's language or country code before a dash or a bar ("RU - ", "GR | "), not before a colon; "IT - "
        // stays ("IT - Welcome to Derry", "IT: Chapter Two" are titles).
        if (mayHaveLeadingTag(name)) leadingTag.find(name)?.let { match ->
            val words = match.groupValues[1].split(' ', '-', '+').filter { it.isNotBlank() }
            val delimited = match.value.trimEnd().last() != ':'
            val tags = words.all { it != "IT" && (isTag(it, delimited) || delimited && isPrefixCode(it)) }
            if (tags || isTag(words.joinToString(""))) name = name.substring(match.range.last + 1)
        }
        // A title all in capitals ("THE GOOD GERMAN"): its words that are also tags need a delimiter.
        val allCapitals = isCapitals(name) && name.any { it.isLetter() }
        val raw = name.split(' ')
        val words = ArrayList<String>(raw.size)
        // Whether a separator stands before each word kept ("Sand Harbor - Atmos", "Sand Harbor |Atmos").
        val afterSeparator = ArrayList<Boolean>(raw.size)
        var separator = false
        for (token in raw) {
            val word = trimSeparators(token)
            if (word.isEmpty()) {
                if (token.any { it in soundSeparators }) separator = true
                continue
            }
            words.add(word)
            afterSeparator.add(separator || token.first() in soundSeparators)
            separator = token.last() in soundSeparators
        }
        while (words.size > 1) {
            val last = words.size - 1
            when {
                isTag(words[last], afterSeparator[last], allCapitals = allCapitals) -> removeLast(words, afterSeparator, 1)
                words.size > 2 && isSoundPair(words[last - 1], words[last]) -> removeLast(words, afterSeparator, 2)
                words.size > 2 && isVisionPair(words[last - 1], words[last]) -> removeLast(words, afterSeparator, 2)
                isSoundWord(words[last]) && afterSeparator[last] -> removeLast(words, afterSeparator, 1)
                else -> break
            }
        }
        while (words.size > 1) {
            when {
                // A delimiter after it sets it apart ("PORTUGUESE - Dune"); "IT - " stays, as above.
                words[0] != "IT" && isTag(words[0], afterSeparator[1], first = true) -> { words.removeAt(0); afterSeparator.removeAt(0) }
                words.size > 2 && (isSoundPair(words[0], words[1]) || isVisionPair(words[0], words[1])) -> repeat(2) { words.removeAt(0); afterSeparator.removeAt(0) }
                else -> break
            }
        }
        // The separators inside the name stay: only the words' own edges were trimmed above.
        var cleaned = trimSeparators(rebuild(name, words))
        if ("  " in cleaned || cleaned.any { it in "\t\n\u000B\u000C\r" }) cleaned = cleaned.replace(whitespace, " ")
        return cleaned.ifEmpty { title.trim() }
    }

    /** Whether [leadingTag] can match: a delimiter with a character after it that no word has. */
    private fun mayHaveLeadingTag(name: String): Boolean {
        for (i in 0 until name.length - 1) if (name[i] in "-:|·" && !name[i + 1].isLetterOrDigit()) return true
        return false
    }

    /** [text] without the [separators] at its ends. */
    private fun trimSeparators(text: String): String {
        var start = 0
        var end = text.length
        while (start < end && text[start] in separators) start++
        while (end > start && text[end - 1] in separators) end--
        return if (start == 0 && end == text.length) text else text.substring(start, end)
    }

    private fun removeLast(words: MutableList<String>, afterSeparator: MutableList<Boolean>, count: Int) {
        repeat(count) {
            words.removeAt(words.size - 1)
            afterSeparator.removeAt(afterSeparator.size - 1)
        }
    }

    /** [name] from its first kept word to its last ([words], in order), with what lies between them as it was. */
    private fun rebuild(name: String, words: List<String>): String {
        if (words.isEmpty()) return ""
        val start = name.indexOf(words.first())
        var end = start
        for (word in words) end = name.indexOf(word, end) + word.length
        return if (start < 0 || end < start) words.joinToString(" ") else name.substring(start, end)
    }

    private fun words(title: String): List<String> = wordsOf(displayTitle(title))

    /** [key] of a title whose [displayTitle] is [shown]: read once for its two keys ([TitleKeys]). */
    internal fun keyOfShown(shown: String): String = wordsOf(shown).joinToString("")

    private fun wordsOf(shown: String): List<String> {
        // The provider's tags around the name, as [displayTitle] leaves them out ("STFR| The Florist", "Sandstorm VOSTFR"):
        // the same title as TMDb's.
        // Remove bracketed tags: [MULTI], (VOSTFR)…
        // Each pattern only where its first character is, as in [displayTitle].
        var name = shown
        if ('[' in name) name = name.replace(bracketed, " ")
        if ('|' in name) name = name.replace(barred, " ")
        name = TitleParser.splitYear(name).name
        if ('(' in name) name = name.replace(parenthesized, " ")
        return TextNormalizer.channelMatchWords(name)
    }

    /** [match] with every title of the catalogue read for it. */
    fun match(trending: List<TmdbItem>, movies: List<Movie>, series: List<Series>): List<TrendingMatch> =
        match(trending, movies, TitleKeys.matches(movies.size) { movies[it].name }, series, TitleKeys.matches(series.size) { series[it].name })

    /**
     * Matches in trending order; a catalogue item is used once. Movies must be within one year when both are known.
     * [movieKeys] and [seriesKeys]: each title's key ([TitleKeys.match]), read once per catalogue: none is read here.
     */
    fun match(trending: List<TmdbItem>, movies: List<Movie>, movieKeys: LongArray, series: List<Series>, seriesKeys: LongArray): List<TrendingMatch> {
        // Only what is asked for is indexed: a few dozen titles, not the whole catalogue.
        val wanted = HashSet<Long>()
        for (item in trending) for (title in listOfNotNull(item.title, item.originalTitle)) TitleKeys.match(title).takeIf { it != 0L }?.let(wanted::add)
        val movieIndex = HashMap<Long, MutableList<Movie>>()
        for (i in movies.indices) if (movieKeys[i] in wanted) movieIndex.getOrPut(movieKeys[i]) { ArrayList() }.add(movies[i])
        val seriesIndex = HashMap<Long, Series>()
        for (i in series.indices) if (seriesKeys[i] in wanted) seriesIndex.putIfAbsent(seriesKeys[i], series[i])

        val result = ArrayList<TrendingMatch>()
        val used = HashSet<String>()
        for (item in trending) {
            val keys = listOfNotNull(item.title, item.originalTitle).map(TitleKeys::match).filter { it != 0L }.toCollection(LinkedHashSet())
            when (item.mediaType) {
                TmdbItem.MediaType.MOVIE -> {
                    val best = keys.flatMap { movieIndex[it].orEmpty() }.firstOrNull { movie ->
                        val a = movie.year
                        val b = item.year
                        a == null || b == null || closeYears(a, b)
                    }
                    if (best != null && used.add("m" + best.id)) result.add(TrendingMatch.MovieMatch(best, item))
                }

                TmdbItem.MediaType.TV -> {
                    val show = keys.firstNotNullOfOrNull { seriesIndex[it] }
                    if (show != null && used.add("s" + show.id)) result.add(TrendingMatch.SeriesMatch(show, item))
                }

                else -> Unit
            }
        }
        return result
    }
}

/** A video TMDb lists for a movie or a series (trailers, teasers, clips…). */
data class TmdbVideo(
    val key: String,
    val site: String,
    val type: String,
    val official: Boolean = false,
    /** ISO 639-1 language of the video, when TMDb gives one. */
    val language: String? = null,
) {
    companion object {
        private val YOUTUBE_KEY = Regex("[A-Za-z0-9_-]{11}")

        internal fun from(json: JsonElement): TmdbVideo? {
            val o = json as? JsonObject ?: return null
            fun string(name: String) = (o[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
            return TmdbVideo(
                key = string("key") ?: return null,
                site = string("site").orEmpty(),
                type = string("type").orEmpty(),
                official = (o["official"] as? JsonPrimitive)?.content?.toBooleanStrictOrNull() ?: false,
                language = string("iso_639_1")?.lowercase(),
            )
        }

        /**
         * The trailer to show: YouTube only, a trailer before a teaser, in the viewer's [language] before English before
         * the others, an official one first. Null when there is no trailer or teaser on YouTube.
         */
        fun best(videos: List<TmdbVideo>, language: String): TmdbVideo? = videos
            .filter { it.site.equals("YouTube", ignoreCase = true) && it.type in TRAILER_TYPES && YOUTUBE_KEY.matches(it.key) }
            .sortedWith(
                compareBy<TmdbVideo> { if (it.type == "Trailer") 0 else 1 }
                    .thenBy { when (it.language) { language -> 0; "en" -> 1; else -> 2 } }
                    .thenBy { if (it.official) 0 else 1 },
            )
            .firstOrNull()

        private val TRAILER_TYPES = setOf("Trailer", "Teaser")
    }
}

/** A title's logo on TMDb: its title drawn as a picture, in a [language] (ISO 639-1) or in none (no words). */
data class TmdbLogo(val path: String, val language: String?) {
    val url: String? get() = "https://image.tmdb.org/t/p/w500$path".takeIf(Urls::isValidAbsolute)

    companion object {
        internal fun from(json: JsonElement): TmdbLogo? {
            val o = json as? JsonObject ?: return null
            fun string(name: String) = (o[name] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
            val path = string("file_path")?.takeIf { it.startsWith("/") } ?: return null
            return TmdbLogo(path, string("iso_639_1"))
        }

        /**
         * The logo to show for a viewer reading [language]: one in that language, else in English, else one without a
         * language; TMDb's order within each (the best voted first). Pictures only that the app decodes (PNG): an SVG
         * is left out.
         */
        fun best(logos: List<TmdbLogo>, language: String): TmdbLogo? {
            val usable = logos.filter { it.path.endsWith(".png", ignoreCase = true) && it.url != null }
            return listOf(language.substringBefore('-').lowercase(), "en", null).distinct()
                .firstNotNullOfOrNull { wanted -> usable.firstOrNull { it.language?.lowercase() == wanted } }
        }
    }
}
