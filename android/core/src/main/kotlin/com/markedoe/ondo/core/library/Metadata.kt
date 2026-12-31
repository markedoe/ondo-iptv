package com.markedoe.ondo.core.library

import com.markedoe.ondo.core.TextNormalizer
import com.markedoe.ondo.core.model.Movie
import com.markedoe.ondo.core.model.Series
import com.markedoe.ondo.core.parsing.TitleParser

// What TMDb answered about titles, kept on the device between launches (a SQLite file in the app): pages show it at
// once, and TMDb is only asked again for what is missing or old. Its credits are also a local index of people (who
// played in or made which title), and it keeps the image addresses that led nowhere. Everything in it can be fetched
// again: it is a cache. The same keys and lifetimes as on Apple devices.

/**
 * The keys of the store. A title's key does not depend on the playlist, so what TMDb said survives a change of
 * playlist or provider: `movie:603` when the provider gives the title's TMDb id, else the words of its title and its
 * year, `movie:sandstorm:2021` (the words [CatalogueMatcher] matches trending titles with).
 */
object MetadataKey {
    fun kind(series: Boolean): String = if (series) "series" else "movie"

    /** "movie:603", when [id] is a TMDb id. */
    fun tmdb(series: Boolean, id: String?): String? = id?.trim()?.toIntOrNull()?.takeIf { it > 0 }?.let { tmdb(series, it) }

    fun tmdb(series: Boolean, id: Int): String = kind(series) + ":" + id

    /**
     * "movie:sandstorm:2021" for "FR - Sandstorm (2021) 4K"; "movie:sandstorm:" without a year. The year is the list's,
     * else the one in the name. Null for a name without a word.
     */
    fun title(series: Boolean, name: String, year: Int?): String? {
        val words = CatalogueMatcher.key(name)
        if (words.isEmpty()) return null
        val known = year ?: TitleParser.splitYear(name).year
        return kind(series) + ":" + words + ":" + (known?.toString() ?: "")
    }

    /** The keys a title is read under (the first one found wins) and written under: its TMDb id's, then its title's. */
    fun all(series: Boolean, tmdbId: String?, name: String, year: Int?): List<String> = listOfNotNull(tmdb(series, tmdbId), title(series, name, year))

    /**
     * Whether what was kept under [foundKey], one of [keys] ([all]), is of the title they stand for now: kept under the
     * TMDb id its provider gives, or matched to that same id ([tmdbId]). Found under the title's words, and matched to
     * another one, it is of another title of that name.
     */
    fun isSameMatch(keys: List<String>, foundKey: String, tmdbId: Int?): Boolean {
        val wanted = keys.firstOrNull { key -> key.count { it == ':' } == 1 } ?: return true
        return foundKey == wanted || tmdbId == wanted.substringAfter(':').toIntOrNull()
    }

    /** A person's key: the name without case or accents, as the cast fields are matched. */
    fun person(name: String): String = TextNormalizer.normalize(name)

    /** A season of a series on TMDb ([TmdbClient.seasonEpisodes]): "tv:73375:3". */
    fun season(seriesTmdbId: Int, season: Int): String = "tv:$seriesTmdbId:$season"
}

/** How long what TMDb said is trusted. An older entry still shows while it is fetched again. */
object MetadataFreshness {
    /** A title TMDb knows. */
    const val FOUND_MS = 30L * 24 * 60 * 60 * 1000

    /** A title TMDb does not know: asked again sooner (TMDb grows, a provider fixes a title). */
    const val NOT_FOUND_MS = 7L * 24 * 60 * 60 * 1000

    /** An image address that led nowhere. */
    const val DEAD_IMAGE_MS = 7L * 24 * 60 * 60 * 1000

    /** A title kept before genres and recommendations, or its release date, were kept with it is asked again. */
    fun isFresh(title: TitleMetadata, now: Long): Boolean =
        !(title.found && (title.genres == null || title.releaseDate == null)) && isFresh(title.fetchedAt, if (title.found) FOUND_MS else NOT_FOUND_MS, now)

    /** Fetched less than [maxAge] ago. A date in the future (the clock was changed) is not trusted. */
    fun isFresh(fetchedAt: Long, maxAge: Long, now: Long): Boolean = now - fetchedAt in 0 until maxAge
}

/** What TMDb said about a movie or a series; [found] false when TMDb answered without such a title. */
data class TitleMetadata(
    val key: String,
    /** "movie" or "series" ([MetadataKey.kind]). */
    val kind: String,
    val tmdbId: Int? = null,
    val backdropUrl: String? = null,
    /** The YouTube id of its trailer. */
    val trailerKey: String? = null,
    val voteAverage: Double? = null,
    val voteCount: Int? = null,
    val fetchedAt: Long,
    val found: Boolean = true,
    /** Its genres on TMDb, in the viewer's language; null when kept before genres were. */
    val genres: List<TmdbGenre>? = null,
    /** The titles TMDb recommends with it, in TMDb's order; null when kept before they were. */
    val related: List<RelatedTitle>? = null,
    /** Its title as a picture ([TmdbLogo.best]); null when it has none, or was kept before logos were. */
    val logoUrl: String? = null,
    /**
     * The date the carousel counts its release from ([TmdbTitleInfo.releaseDate]): empty when TMDb gives none, null when
     * kept before release dates were.
     */
    val releaseDate: String? = null,
) {
    /** "TMDb 7.3 (12,345)" needs both: a rating TMDb's users gave, and how many gave it. */
    val rating: TmdbRating?
        get() {
            if (!found) return null
            val average = voteAverage?.takeIf { it > 0 } ?: return null
            val votes = voteCount?.takeIf { it > 0 } ?: return null
            return TmdbRating(average, votes)
        }

    companion object {
        /** TMDb's answer under [key]; a null [info] is "not found". */
        fun of(key: String, series: Boolean, info: TmdbTitleInfo?, fetchedAt: Long) = TitleMetadata(
            key = key,
            kind = MetadataKey.kind(series),
            tmdbId = info?.tmdbId,
            backdropUrl = info?.backdropUrl,
            trailerKey = info?.trailerKey,
            voteAverage = info?.rating?.average,
            voteCount = info?.rating?.votes,
            fetchedAt = fetchedAt,
            found = info != null,
            genres = info?.genres,
            related = info?.related?.map { RelatedTitle(it.mediaType == TmdbItem.MediaType.TV, it.id, it.title, it.year) },
            logoUrl = info?.logoUrl,
            releaseDate = info?.let { it.releaseDate.orEmpty() },
        )
    }
}

/** What was kept of a title's overview, for the TMDb title it was matched to; [overview] null: never asked. */
data class KeptOverview(val tmdbId: Int?, val overview: TitleOverview?) {
    companion object {
        /** Of [kept] (by key), the overview of the title [keys] stand for ([MetadataKey.all]), asked for [language]; null: none kept. */
        fun of(keys: List<String>, kept: Map<String, KeptOverview>, language: String): TitleOverview? {
            val key = keys.firstOrNull { it in kept } ?: return null
            val found = kept.getValue(key)
            return found.overview?.takeIf { it.language == language && MetadataKey.isSameMatch(keys, key, found.tmdbId) }
        }
    }
}

/** A title TMDb recommends with another: enough to find it in a playlist ([MetadataTitles.match] of [keys]). */
data class RelatedTitle(val series: Boolean, val tmdbId: Int, val title: String, val year: Int?) {
    val keys: List<String> get() = MetadataKey.all(series, tmdbId.toString(), title, year)

    companion object {
        /** One line per title: "series<TAB>id<TAB>year<TAB>title", as the store keeps them. */
        fun encode(titles: List<RelatedTitle>): String =
            titles.joinToString("\n") { listOf(if (it.series) "tv" else "movie", it.tmdbId, it.year ?: "", it.title.replace('\t', ' ').replace('\n', ' ')).joinToString("\t") }

        fun decode(text: String?): List<RelatedTitle>? = text?.let {
            it.lines().mapNotNull { line ->
                val parts = line.split('\t', limit = 4)
                if (parts.size != 4) return@mapNotNull null
                val id = parts[1].toIntOrNull() ?: return@mapNotNull null
                RelatedTitle(parts[0] == "tv", id, parts[3], parts[2].toIntOrNull())
            }
        }
    }
}

/** TMDb's episodes of a season as the store keeps them: one "number<TAB>still<TAB>name<TAB>overview" per line. */
object EpisodeText {
    private fun field(text: String?): String = text.orEmpty().replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')

    fun encode(episodes: List<TmdbEpisode>): String =
        episodes.joinToString("\n") { listOf(it.number.toString(), field(it.stillPath), field(it.name), field(it.overview)).joinToString("\t") }

    fun decode(text: String?): List<TmdbEpisode> = text.orEmpty().lines().mapNotNull { line ->
        val parts = line.split('\t', limit = 4)
        val number = parts.getOrNull(0)?.toIntOrNull() ?: return@mapNotNull null
        fun part(index: Int) = parts.getOrNull(index)?.takeIf { it.isNotBlank() }
        TmdbEpisode(number, name = part(2), stillPath = part(1), overview = part(3))
    }
}

/** Genres as the store keeps them: one "id<TAB>name" per line. */
object GenreText {
    fun encode(genres: List<TmdbGenre>): String = genres.joinToString("\n") { "${it.id}\t${it.name.replace('\t', ' ').replace('\n', ' ')}" }

    fun decode(text: String?): List<TmdbGenre>? = text?.let {
        it.lines().mapNotNull { line ->
            val parts = line.split('\t', limit = 2)
            val id = parts.getOrNull(0)?.toIntOrNull() ?: return@mapNotNull null
            parts.getOrNull(1)?.takeIf(String::isNotBlank)?.let { name -> TmdbGenre(id, name) }
        }
    }
}

/** A director or an actor of a title, in its order. */
data class CreditRecord(
    val personKey: String,
    val name: String,
    val role: Role,
    val position: Int,
    val photoUrl: String? = null,
) {
    enum class Role { DIRECTOR, CAST }

    companion object {
        /** TMDb's directors then its cast, in their order. */
        fun of(info: TmdbTitleInfo): List<CreditRecord> {
            fun records(people: List<TmdbPerson>, role: Role) = people.mapIndexedNotNull { position, person ->
                val key = MetadataKey.person(person.name)
                if (key.isEmpty()) null else CreditRecord(key, person.name, role, position, person.profileUrl)
            }
            return records(info.directors, Role.DIRECTOR) + records(info.cast, Role.CAST)
        }
    }
}

/** A person of the local index, with a photo when TMDb gave one and how many titles credit them. */
data class IndexedPerson(val name: String, val photoUrl: String?, val titleCount: Int)

/** Where [TitleMetadata], credits and dead image addresses are kept. Calls block: they run off the main thread. */
interface MetadataStore {
    /** The titles kept under these keys. */
    fun titles(keys: List<String>): Map<String, TitleMetadata>

    fun save(titles: List<TitleMetadata>)

    /**
     * The overviews of the titles kept under these keys, by key. Kept apart from the titles, once each (by TMDb id):
     * what is read of every title ([namedTitles]) never goes through them.
     */
    fun overviews(keys: List<String>): Map<String, KeptOverview>

    /** Keeps a title's overview, in place of the one kept before (in another language). */
    fun saveOverview(series: Boolean, tmdbId: Int, overview: TitleOverview, fetchedAt: Long)

    /** A title's directors then its cast, in their order. */
    fun credits(titleKey: String): List<CreditRecord>

    /** Replaces the credits kept under each key. */
    fun saveCredits(credits: List<CreditRecord>, titleKeys: List<String>)

    /** The keys of the titles that credit this person. */
    fun titleKeys(personKey: String): List<String>

    /** The titles of a genre (its name, [TextNormalizer.normalize]d), movies or series. */
    fun titlesOfGenre(genre: String, series: Boolean): List<TitleMetadata>

    /**
     * The titles TMDb found, kept under their name and year ([MetadataKey.title]) with what a poster and the carousel show
     * of them: the rating, the genres, the release date and the backdrop ([TitleMetadata.related] left out).
     */
    fun namedTitles(): List<TitleMetadata>

    /** A person's movies and series on TMDb (by [MetadataKey.person]), with when they were asked; null if never. */
    fun personWorks(personKey: String): Pair<Long, List<RelatedTitle>>?

    fun savePersonWorks(personKey: String, fetchedAt: Long, works: List<RelatedTitle>)

    /** TMDb's episodes of a season ([MetadataKey.season]), with when they were asked; null if never. */
    fun season(key: String): Pair<Long, List<TmdbEpisode>>?

    fun saveSeason(key: String, fetchedAt: Long, episodes: List<TmdbEpisode>)

    /** People whose name has every word of [query] starting one of its words, those credited most first. */
    fun people(query: String, limit: Int): List<IndexedPerson>

    /** Image addresses that led nowhere since [since]. */
    fun deadImages(since: Long): Set<String>

    fun markDeadImage(url: String, at: Long)

    fun removeAll()

    companion object {
        /** The words a people search looks for: none under three letters. */
        fun tokens(query: String): List<String>? {
            val normalized = TextNormalizer.normalize(query)
            val tokens = normalized.split(' ').filter { it.isNotEmpty() }
            return if (normalized.length < 3 || tokens.isEmpty()) null else tokens
        }

        /** Whether every token starts one of the words of a person's key. */
        fun matches(personKey: String, tokens: List<String>): Boolean {
            val words = personKey.split(' ')
            return tokens.all { token -> words.any { it.startsWith(token) } }
        }
    }
}

/** A store in memory (tests, or when the file cannot be opened: TMDb is then asked again at each launch). */
class InMemoryMetadataStore : MetadataStore {
    private val titles = HashMap<String, TitleMetadata>()
    private val credits = HashMap<String, List<CreditRecord>>()
    private val dead = HashMap<String, Long>()

    @Synchronized override fun titles(keys: List<String>): Map<String, TitleMetadata> = keys.mapNotNull { key -> titles[key]?.let { key to it } }.toMap()

    @Synchronized override fun save(titles: List<TitleMetadata>) {
        for (title in titles) this.titles[title.key] = title
    }

    @Synchronized override fun credits(titleKey: String): List<CreditRecord> = credits[titleKey].orEmpty()

    @Synchronized override fun saveCredits(credits: List<CreditRecord>, titleKeys: List<String>) {
        for (key in titleKeys) this.credits[key] = credits
    }

    @Synchronized override fun titleKeys(personKey: String): List<String> =
        credits.filterValues { list -> list.any { it.personKey == personKey } }.keys.sorted()

    private val works = HashMap<String, Pair<Long, List<RelatedTitle>>>()

    @Synchronized override fun personWorks(personKey: String): Pair<Long, List<RelatedTitle>>? = works[personKey]

    @Synchronized override fun savePersonWorks(personKey: String, fetchedAt: Long, works: List<RelatedTitle>) {
        this.works[personKey] = fetchedAt to works
    }

    private val overviews = HashMap<String, TitleOverview>()

    @Synchronized override fun overviews(keys: List<String>): Map<String, KeptOverview> = keys.mapNotNull { titles[it] }.associate { title ->
        title.key to KeptOverview(title.tmdbId, title.tmdbId?.let { overviews[title.kind + ":" + it] })
    }

    @Synchronized override fun saveOverview(series: Boolean, tmdbId: Int, overview: TitleOverview, fetchedAt: Long) {
        overviews[MetadataKey.tmdb(series, tmdbId)] = overview
    }

    private val seasons = HashMap<String, Pair<Long, List<TmdbEpisode>>>()

    @Synchronized override fun season(key: String): Pair<Long, List<TmdbEpisode>>? = seasons[key]

    @Synchronized override fun saveSeason(key: String, fetchedAt: Long, episodes: List<TmdbEpisode>) {
        seasons[key] = fetchedAt to episodes
    }

    @Synchronized override fun titlesOfGenre(genre: String, series: Boolean): List<TitleMetadata> =
        titles.values.filter { title -> title.kind == MetadataKey.kind(series) && title.genres.orEmpty().any { TextNormalizer.normalize(it.name) == genre } }

    @Synchronized override fun namedTitles(): List<TitleMetadata> =
        titles.values.filter { it.found && it.key.count { c -> c == ':' } == 2 }.map { it.copy(related = null) }

    @Synchronized override fun people(query: String, limit: Int): List<IndexedPerson> {
        val tokens = MetadataStore.tokens(query) ?: return emptyList()
        return credits.entries.flatMap { (title, list) -> list.map { title to it } }
            .filter { MetadataStore.matches(it.second.personKey, tokens) }
            .groupBy { it.second.personKey }
            .map { (_, entries) ->
                val first = entries.first().second
                IndexedPerson(first.name, entries.firstNotNullOfOrNull { it.second.photoUrl }, entries.map { it.first }.distinct().size)
            }
            .sortedWith(compareByDescending<IndexedPerson> { it.titleCount }.thenBy { it.name })
            .take(limit)
    }

    @Synchronized override fun deadImages(since: Long): Set<String> = dead.filterValues { it >= since }.keys

    @Synchronized override fun markDeadImage(url: String, at: Long) {
        dead[url] = at
    }

    @Synchronized override fun removeAll() {
        titles.clear()
        credits.clear()
        dead.clear()
        works.clear()
        seasons.clear()
        overviews.clear()
    }
}

/**
 * The catalogue's titles by the words of their names, to find those that title keys ([MetadataKey.title]) stand for:
 * the titles the store credits a person with. Built once per catalogue.
 */
class MetadataTitles(
    private val movies: List<Movie>,
    movieKeys: LongArray,
    private val series: List<Series>,
    seriesKeys: LongArray,
) {
    /** Every title of the catalogue read for it. [movieKeys] and [seriesKeys]: read once per catalogue ([TitleKeys.match]). */
    constructor(movies: List<Movie>, series: List<Series>) :
        this(movies, TitleKeys.matches(movies.size) { movies[it].name }, series, TitleKeys.matches(series.size) { series[it].name })

    // Numbers, not a map of words: a map entry, a list and a string per title were a good part of a TV's memory.
    private val movieRows = RowsByKey(movieKeys)
    private val seriesRows = RowsByKey(seriesKeys)

    /** The movies and series these keys stand for, each once; a movie's year one apart at most when both are known. */
    fun match(keys: Collection<String>): List<TrendingMatch> {
        val result = LinkedHashMap<String, TrendingMatch>()
        for (key in keys) {
            val wanted = parse(key) ?: continue
            if (wanted.series) {
                seriesRows.forEach(wanted.words) { row ->
                    val show = series[row]
                    result.getOrPut("s" + show.id) { TrendingMatch.SeriesMatch(show, TmdbItem(0, TmdbItem.MediaType.TV, show.name, year = show.year)) }
                }
            } else {
                movieRows.forEach(wanted.words) { row ->
                    val movie = movies[row]
                    val year = movie.year ?: TitleParser.splitYear(movie.name).year
                    if (wanted.year != null && year != null && !CatalogueMatcher.closeYears(wanted.year, year)) return@forEach
                    result.getOrPut("m" + movie.id) { TrendingMatch.MovieMatch(movie, TmdbItem(0, TmdbItem.MediaType.MOVIE, movie.name, year = year)) }
                }
            }
        }
        return result.values.toList()
    }

    /**
     * The titles of these works of TMDb (its id, the keys of its titles, the viewer's language first), each once, in the
     * works' order, with the work it is ([TrendingMatch.trending]'s id): the one of the closest year, 0 (none) when two are
     * as close or when a series' year is another's. A work of id 0 (TMDb's not known) finds titles and says nothing of them.
     */
    fun matchWorks(works: List<Pair<Int, Collection<String>>>): List<TrendingMatch> {
        class Found(val match: TrendingMatch, var work: Int = 0, var distance: Int = Int.MAX_VALUE)
        val found = LinkedHashMap<String, Found>()
        for ((work, keys) in works) for (key in keys) {
            val year = parse(key)?.year
            for (match in match(listOf(key))) {
                val own = match.trending.year
                val far = year != null && own != null && !CatalogueMatcher.closeYears(year, own)
                val known = found.getOrPut(match.id) { Found(match) }
                if (work == 0 || far) continue
                val distance = if (year != null && year == own) 0 else 1
                if (distance < known.distance) {
                    known.work = work
                    known.distance = distance
                } else if (distance == known.distance && work != known.work) {
                    known.work = 0
                }
            }
        }
        return found.values.map { it.match.of(it.work) }
    }

    private fun TrendingMatch.of(work: Int): TrendingMatch = when (this) {
        is TrendingMatch.MovieMatch -> copy(trending = trending.copy(id = work))
        is TrendingMatch.SeriesMatch -> copy(trending = trending.copy(id = work))
    }

    /** The rows of each key, in catalogue order: open addressing to a key's first row, then each row's next one. */
    private class RowsByKey(private val keys: LongArray) {
        private val first = IntArray(FilmVersions.capacity(keys.size)) { -1 }
        private val next = IntArray(keys.size) { -1 }

        init {
            // From the last row to the first: each key's chain is then in catalogue order.
            for (row in keys.indices.reversed()) {
                val slot = slotOf(keys[row])
                next[row] = first[slot]
                first[slot] = row
            }
        }

        private fun slotOf(key: Long): Int {
            val mask = first.size - 1
            var slot = FilmVersions.mix((key xor (key ushr 32)).toInt()) and mask
            while (first[slot] >= 0 && keys[first[slot]] != key) slot = (slot + 1) and mask
            return slot
        }

        inline fun forEach(words: String, action: (Int) -> Unit) {
            var row = first[slotOf(TitleKeys.hash(words))]
            while (row >= 0) {
                action(row)
                row = next[row]
            }
        }
    }

    private class Wanted(val series: Boolean, val words: String, val year: Int?)

    /** "movie:sandstorm:2021" -> movie "sandstorm" 2021; a TMDb id key ("movie:603") stands for no catalogue title. */
    private fun parse(key: String): Wanted? {
        val parts = key.split(':')
        if (parts.size != 3 || parts[1].isEmpty()) return null
        val series = when (parts[0]) {
            "movie" -> false
            "series" -> true
            else -> return null
        }
        return Wanted(series, parts[1], parts[2].toIntOrNull())
    }
}
