package com.markedoe.ondo.diagnostics

import android.os.Process
import com.markedoe.ondo.core.library.CatalogueMatcher
import com.markedoe.ondo.core.library.CategoryTags
import com.markedoe.ondo.core.library.FilmVersions
import com.markedoe.ondo.core.library.SeriesVersions
import com.markedoe.ondo.core.library.TitleMetadata
import com.markedoe.ondo.core.library.VersionAspect
import com.markedoe.ondo.core.library.VersionTag
import com.markedoe.ondo.core.model.Channel
import com.markedoe.ondo.core.model.MediaCategory
import com.markedoe.ondo.core.model.Movie
import com.markedoe.ondo.core.model.PlaylistContent
import com.markedoe.ondo.core.model.Series
import com.markedoe.ondo.core.parsing.TitleParser
import com.markedoe.ondo.core.playback.Redaction
import com.markedoe.ondo.core.sync.SyncKey
import com.markedoe.ondo.data.OndoState
import com.markedoe.ondo.ui.UiMappers
import java.lang.ref.WeakReference
import java.util.EnumMap
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

/**
 * What the catalogue holds and what the app made of it, for Live diagnostics (docs/DIAGNOSTICS.md): counts and what is
 * missing, every category, the labels read from the names, the groups of versions that look wrong, films left apart that
 * may be one, then as many titles as [BUDGET] allows. Sent once a session starts and, without the titles, after each
 * refresh. Several titles an event, a few events a second; [pause] waits while the viewer scrolls or a video starts.
 */
class ContentReport(
    private val sink: DiagnosticsSink,
    budget: Int = BUDGET,
    private val pause: suspend () -> Unit = {},
) {
    /** The characters this session may still send: the rest of the relay's room is the film's. */
    private var left = budget
    private var titlesSent = false

    /** How far the titles went, by kind: a refresh stops a report, and the next one goes on from there. */
    private val reached = HashMap<String, Int>()

    /** One title of any kind, for as long as it is looked at. */
    private class Row(val name: String, val picture: String?, val category: String, val year: Int?, val tmdbId: Int?, val metadata: String?)

    private class Kind(
        val name: String,
        val categories: List<MediaCategory>,
        val size: Int,
        val row: (Int) -> Row,
        /** Whether the app groups versions at all; each title is otherwise a group. */
        val grouped: Boolean,
        val groupCount: Int,
        val group: (Int) -> List<Row>,
    ) {
        /** A category's place in [categories]: how a title names it. */
        val places = HashMap<String, Int>().also { places -> categories.forEachIndexed { index, category -> places.putIfAbsent(category.id, index) } }

        fun tags(row: Row): List<VersionTag> = FilmVersions.labelTags(row.name, places[row.category]?.let { categories[it].name })
    }

    suspend fun send(state: OndoState, films: FilmVersions, shows: SeriesVersions, kept: Map<String, TitleMetadata>) {
        val content = state.content
        val hidden = UiMappers.hiddenCategoryIds(state)
        val kinds = listOf(
            kind("movies", content.movieCategories, content.movies, ::film, films.isGrouped, films.groupCount) { films.versions(it) },
            kind("series", content.seriesCategories, content.series, ::show, shows.isGrouped, shows.groupCount) { shows.versions(it) },
            kind("channels", content.liveCategories, content.channels, ::channel, false, 0) { emptyList() },
        )
        for (kind in kinds) {
            summary(kind, state, hidden, kept)
            categories(kind, hidden)
        }
        for (kind in kinds) if (kind.grouped) groups(kind, kept)
        if (titlesSent) return
        for (kind in kinds) titles(kind, several = true)
        for (kind in kinds) titles(kind, several = false)
        titlesSent = true
    }

    private fun film(movie: Movie) = Row(movie.name, movie.posterUrl, movie.categoryId, movie.year, movie.tmdbId, "m-" + movie.id)

    private fun show(series: Series) = Row(series.name, series.coverUrl, series.categoryId, series.year, series.tmdbId, "s-" + series.id)

    private fun channel(channel: Channel) = Row(channel.name, channel.logoUrl, channel.categoryId, null, null, null)

    private fun <T> kind(name: String, categories: List<MediaCategory>, items: List<T>, row: (T) -> Row, grouped: Boolean, groups: Int, versions: (Int) -> List<T>) = Kind(
        name, categories, items.size, { row(items[it]) },
        grouped = grouped,
        groupCount = if (grouped) groups else items.size,
        group = { index -> if (grouped) versions(index).map(row) else listOf(row(items[index])) },
    )

    /** How many, what each lacks, and the labels read from the names (or their category's): `content.summary`, `content.labels`. */
    private suspend fun summary(kind: Kind, state: OndoState, hidden: Set<String>, kept: Map<String, TitleMetadata>) {
        val used = HashSet<String>()
        val labels = EnumMap<VersionTag, Int>(VersionTag::class.java)
        val without = EnumMap<VersionAspect, Int>(VersionAspect::class.java)
        var withoutCategory = 0
        var withoutPicture = 0
        var withoutYear = 0
        var withoutId = 0
        var matched = 0
        var soundInName = 0
        for (index in 0 until kind.size) {
            if (index % STRETCH == 0) pause()
            val row = kind.row(index)
            if (row.category in kind.places) used += row.category else withoutCategory++
            if (row.picture.isNullOrBlank()) withoutPicture++
            if (row.year == null && TitleParser.splitYear(row.name).year == null) withoutYear++
            if (row.tmdbId == null) withoutId++
            if (row.metadata != null && kept[row.metadata]?.tmdbId != null) matched++
            if (SOUND.containsMatchIn(row.name)) soundInName++
            val tags = kind.tags(row)
            for (tag in tags) labels[tag] = (labels[tag] ?: 0) + 1
            for (aspect in NAMED) if (tags.none { it.aspect == aspect }) without[aspect] = (without[aspect] ?: 0) + 1
        }
        val vod = kind.name != "channels"
        event(
            DiagEvent.CONTENT_SUMMARY, "kind" to Word(kind.name), "playlist" to state.activePlaylist?.let { Title(it.name) }, "count" to kind.size,
            "categories" to kind.categories.size, "emptyCategories" to kind.categories.count { it.id !in used }, "hiddenCategories" to kind.categories.count { it.id in hidden },
            "withoutCategory" to withoutCategory, "withoutPicture" to withoutPicture, "withoutYear" to withoutYear.takeIf { vod },
            "withoutTmdbId" to withoutId.takeIf { vod }, "tmdbKept" to matched.takeIf { vod },
        )
        event(
            DiagEvent.CONTENT_LABELS, "kind" to Word(kind.name), "of" to kind.size, "found" to labels.entries.associate { it.key.name to it.value },
            "without" to without.entries.associate { it.key.name to it.value }, "soundInName" to soundInName,
        )
    }

    /** Every category: its name as given, the tag read from it, how many titles, whether it is hidden. */
    private suspend fun categories(kind: Kind, hidden: Set<String>) {
        val counts = HashMap<String, Int>()
        for (index in 0 until kind.size) {
            if (index % STRETCH == 0) pause()
            counts.merge(kind.row(index).category, 1, Int::plus)
        }
        val list = Batch(DiagEvent.CONTENT_CATEGORIES, kind)
        for (category in kind.categories) {
            list.add(listOf(Title(category.name), CategoryTags.tagOf(category.name)?.let { Title(it) } ?: "", counts[category.id] ?: 0, category.id in hidden))
        }
        list.send()
    }

    /** How large the groups of versions are, those that look wrong, and those that may be one film left apart. */
    private suspend fun groups(kind: Kind, kept: Map<String, TitleMetadata>) {
        val sizes = LinkedHashMap<String, Int>()
        val suspects = Batch(DiagEvent.CONTENT_SUSPECTS, kind)
        // Each group's title key, as a number: equal ones are next to each other once sorted.
        val keys = LongArray(kind.groupCount)
        for (index in 0 until kind.groupCount) {
            if (index % STRETCH == 0) pause()
            val rows = kind.group(index)
            sizes.merge(sizeName(rows.size), 1, Int::plus)
            keys[index] = (key(rows).hashCode().toLong() shl 32) or index.toLong()
            val why = suspicion(kind, rows, kept)
            if (why.isNotEmpty()) {
                suspects.add(buildList { add(Word(why.joinToString("+"))); add(rows.size); describe(kind, rows.take(LISTED)) })
            }
        }
        suspects.send()
        keys.sort()
        val apart = Batch(DiagEvent.CONTENT_APART, kind)
        for (place in 1 until keys.size) {
            if (place % STRETCH == 0) pause()
            if (keys[place] shr 32 != keys[place - 1] shr 32) continue
            val one = kind.group(keys[place - 1].toInt())
            val other = kind.group(keys[place].toInt())
            val same = key(one)
            if (!FilmVersions.groupable(same) || same != key(other)) continue
            val years = listOf(one, other).map { rows -> rows.firstNotNullOfOrNull(::year) }
            val (first, second) = years
            // Two films of one name, years apart: rightly two.
            if (first != null && second != null && abs(first - second) > 1) continue
            apart.add(buildList { add(Word(if (first == null || second == null) "undated" else "sameYear")); describe(kind, listOf(one.first(), other.first())) })
        }
        apart.send()
        event(
            DiagEvent.CONTENT_GROUPS, "kind" to Word(kind.name), "titles" to kind.size, "groups" to kind.groupCount, "sizes" to sizes,
            "suspects" to suspects.count, "apart" to apart.count,
        )
    }

    private fun key(rows: List<Row>): String = rows.first().let { FilmVersions.keyAndYear(it.name, it.year).first }

    private fun year(row: Row): Int? = FilmVersions.keyAndYear(row.name, row.year).second

    /** Why a group looks wrong: very many versions, different years, different films on TMDb, an episode among films. */
    private fun suspicion(kind: Kind, rows: List<Row>, kept: Map<String, TitleMetadata>): List<String> = buildList {
        if (rows.size > MANY) add("many")
        if (rows.size > 1) {
            val years = rows.mapNotNull(::year)
            if (years.isNotEmpty() && years.max() - years.min() > 1) add("years")
            if (rows.mapNotNullTo(HashSet()) { row -> row.tmdbId ?: row.metadata?.let { kept[it]?.tmdbId } }.size > 1) add("ids")
        }
        if (kind.name == "movies" && rows.any { TitleParser.parseEpisode(it.name) != null }) add("episode")
    }

    /** Each of [rows] in four places: its name, its year, its TMDb id, its category's place. */
    private fun MutableList<Any?>.describe(kind: Kind, rows: List<Row>) {
        for (row in rows) {
            add(Title(row.name, NAME_LENGTH))
            add(row.year ?: "")
            add(row.tmdbId ?: "")
            add(kind.places[row.category] ?: "")
        }
    }

    /**
     * The titles, those of [several] versions or alone: the name the app shows, then each version's own name, its labels
     * and its category's place. What the budget leaves out is said at the end.
     */
    private suspend fun titles(kind: Kind, several: Boolean) {
        if (kind.size == 0) return
        val list = Batch(DiagEvent.CONTENT_TITLES, kind)
        val place = kind.name + several
        var of = 0
        for (index in 0 until kind.groupCount) {
            if (index % STRETCH == 0) pause()
            val rows = kind.group(index)
            if ((rows.size > 1) != several) continue
            of++
            if (left <= 0 || of <= (reached[place] ?: 0)) continue
            val shown = CatalogueMatcher.displayTitle(rows.first().name)
            // The same as the first name, most often: not said twice.
            list.add(
                buildList {
                    add(if (shown == rows.first().name) "" else Title(shown, NAME_LENGTH))
                    for (row in rows.take(LISTED)) {
                        add(Title(row.name, NAME_LENGTH))
                        add(Word(kind.tags(row).joinToString(" ") { it.name }))
                        add(kind.places[row.category] ?: "")
                    }
                },
            )
            reached[place] = of
        }
        list.send()
        event(DiagEvent.CONTENT_TITLES, "kind" to Word(kind.name), "several" to several, "sent" to (reached[place] ?: 0), "of" to of)
    }

    private suspend fun event(type: DiagEvent, vararg fields: Pair<String, Any?>) {
        sink.event(type, *fields)
        // The player's own events go first: a few of these a second.
        delay(EVERY_MS)
        pause()
    }

    /** Lines of one kind gathered in events of [EVENT_LENGTH] at most (the relay takes 4 KiB). */
    private inner class Batch(private val type: DiagEvent, private val kind: Kind) {
        /** The lines the budget let go out. */
        var count = 0
            private set
        private var lines = ArrayList<List<Any?>>()
        private var length = 0

        suspend fun add(line: List<Any?>) {
            if (left <= 0) return
            val size = line.sumOf { bytes(it) } + 3
            if (length + size > EVENT_LENGTH) send()
            lines.add(line)
            length += size
            left -= size
            count++
        }

        suspend fun send() {
            if (lines.isEmpty()) return
            val full = lines
            lines = ArrayList()
            length = 0
            event(type, "kind" to Word(kind.name), "from" to count - full.size, "items" to full)
        }

        /** About what [value] takes in JSON. */
        private fun bytes(value: Any?): Int = when (value) {
            is Title -> value.text.take(value.max).toByteArray().size + 3
            is Word -> value.text.length + 3
            else -> value.toString().length + 3
        }
    }

    companion object {
        /** 2.5 MiB of the 8 MiB a session keeps: a three-hour film takes about 4. */
        const val BUDGET = 2_560 * 1024
        internal const val EVENT_LENGTH = 3_200
        private const val EVERY_MS = 300L
        private const val STRETCH = 200
        private const val MANY = 12

        /** The versions of a group that are listed. */
        private const val LISTED = 8
        private const val NAME_LENGTH = 100
        private const val START_AFTER_MS = 10_000L

        /** What a title's name can say of a version's picture and language. */
        private val NAMED = listOf(VersionAspect.QUALITY, VersionAspect.RANGE, VersionAspect.LANGUAGE, VersionAspect.SUBTITLES)

        /** A name that tells its sound, which the app does not read from names. */
        private val SOUND = Regex("""(?:^|[^0-9A-Za-z])(?:[257]\.1|ATMOS|DTS|E?AC-?3|DDP?|TRUEHD)(?:$|[^0-9A-Za-z])""", RegexOption.IGNORE_CASE)

        private fun sizeName(size: Int): String = when {
            size <= 3 -> size.toString()
            size <= 6 -> "4 to 6"
            size <= MANY -> "7 to $MANY"
            else -> "over $MANY"
        }

        /**
         * Reports the catalogue of [state] now and after each refresh, on a thread of the lowest priority, until what it
         * returns is called. It never groups the versions itself: it waits for the app to have done it.
         */
        fun watch(sink: DiagnosticsSink, state: () -> StateFlow<OndoState>, kept: suspend () -> Map<String, TitleMetadata>): () -> Unit {
            val executor = Executors.newSingleThreadExecutor { work ->
                Thread({
                    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                    work.run()
                }, "ondo-diag-content")
            }
            val scope = CoroutineScope(SupervisorJob() + executor.asCoroutineDispatcher())
            scope.launch {
                val states = state()
                val report = ContentReport(sink) {
                    yield()
                    while (Diag.busy) delay(1_000)
                }
                states.map { it.content }.distinctUntilChanged { old, new -> old === new }.collectLatest { content ->
                    if (content.isEmpty) return@collectLatest
                    delay(START_AFTER_MS)
                    try {
                        while (!ready(states.value)) delay(1_000)
                        report.pause()
                        val now = states.value
                        report.send(now, UiMappers.filmsIfReady(now), UiMappers.showsIfReady(now), kept())
                    } catch (canceled: CancellationException) {
                        throw canceled
                    } catch (error: Exception) {
                        // A report that fails is said, and stops nothing else.
                        sink.event(DiagEvent.CONTENT_SUMMARY, "failed" to Word(error.javaClass.name))
                    }
                }
            }
            return {
                scope.cancel()
                executor.shutdown()
            }
        }

        /** The versions are grouped, as far as they will be. */
        private fun ready(state: OndoState): Boolean = !state.settings.groupVersions ||
            ((state.content.movies.isEmpty() || UiMappers.filmsIfReady(state).isGrouped) && (state.content.series.isEmpty() || UiMappers.showsIfReady(state).isGrouped))
    }
}

/** What must never leave the device, of all the viewer's playlists and services: masked in every title sent. */
fun secretsOf(state: OndoState): List<String> {
    val addresses = state.playlists.flatMap { listOfNotNull(it.url, it.epgUrl) } + state.content.providerEpgUrls
    val logins = state.playlists.flatMap { listOf(it.username, it.password) } +
        // Addic7ed's record is "on" or "off", no key.
        (state.settings.serviceKeys + state.storedKeys).filter { it.service != SyncKey.ADDIC7ED }.map { it.value }
    return (Redaction.secretsOf(addresses, logins) + DiagnosticsSecrets.of(addresses)).distinct()
}

/**
 * The domains of the streams of each catalogue seen, read once for each: an earlier one's stay, for what still waits to be
 * sent. Off the main thread: it reads every address.
 */
class CatalogueHosts {
    private var seen = WeakReference<PlaylistContent>(null)
    private var known: Set<String> = emptySet()

    @Synchronized
    fun of(content: PlaylistContent): Set<String> {
        if (seen.get() !== content) {
            known = known + DiagnosticsSecrets.domains(content.channels.asSequence().map { it.streamUrl } + content.movies.asSequence().map { it.streamUrl })
            seen = WeakReference(content)
        }
        return known
    }
}
