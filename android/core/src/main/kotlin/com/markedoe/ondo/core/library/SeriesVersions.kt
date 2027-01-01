package com.markedoe.ondo.core.library

import com.markedoe.ondo.core.model.Movie
import com.markedoe.ondo.core.model.Series

/**
 * One chip of a series' page ([SeriesVersions.choices]): versions that read the same (the same chip tags and the same
 * name once normalised: a panel filing one series under two categories) are one choice, which shows [preferred]'s
 * seasons.
 */
data class SeriesVersionChoice(
    /** What its chip says. */
    val label: String,
    /** Its versions, in catalogue order. */
    val members: List<Series>,
    /** The member whose seasons it shows: the one in progress, else the one chosen last, else the first. */
    val preferred: Series,
) {
    /** Its first member's id: the same whichever member it shows (the chip's key, focus and test tag). */
    val id: String get() = members.first().id

    operator fun contains(id: String): Boolean = members.any { it.id == id }
}

/**
 * The same series' versions in one playlist (MULTI VFF, VOSTFR, 4K Dolby Vision…), grouped so that lists show each
 * series once and its page offers the versions. The rules of [FilmVersions] (the provider's TMDb id when its list gives
 * one; else the title without the provider's tags and the same year, no year of tolerance), run over stand-ins of the
 * series that never leave this class, with one more for series ([FilmVersions.of]'s `undated`): a series listed without
 * a year joins its title's group when the title has exactly one. A derivation of the catalogue, built once per load off the main thread;
 * favourites, history and progress stay per series id. The same rules and tests as Apple's `SeriesVersions` (IPTVCore);
 * docs/VERSIONS.md.
 */
class SeriesVersions private constructor(
    private val series: List<Series>,
    /** The grouping of [series]' stand-ins; each stand-in's [Movie.xtreamStreamId] is its row in [series]. */
    private val films: FilmVersions,
) {
    /** Whether versions are grouped at all ("Group versions" on, a catalogue with series). */
    val isGrouped: Boolean get() = films.isGrouped

    val groupCount: Int get() = films.groupCount

    /** Each series' group, in the catalogue's order (null when nothing is grouped), for [restored]. */
    fun groups(): IntArray? = films.groups()

    private fun back(standIn: Movie): Series = series[standIn.xtreamStreamId!!]

    /** The group of a series (its first row), or -1 when the catalogue does not list it. */
    fun groupOf(id: String): Int = films.groupOf(id)

    /** The group of [show] (by its id), or -1. */
    fun groupOf(show: Series): Int = films.groupOf(show.id)

    /** The series of a group, in catalogue order. */
    fun versions(group: Int): List<Series> = films.versions(group).map(::back)

    /** The versions of [show], [show] among them, in catalogue order; [show] alone when it has none. */
    fun versions(show: Series): List<Series> {
        val group = groupOf(show)
        if (!isGrouped || group < 0) return listOf(show)
        val found = versions(group)
        // A series built from a saved entry (not the catalogue's object) stands for its own row.
        return found.map { if (it.id == show.id) show else it }
    }

    /** Whether [show] has another version. */
    fun hasVersions(show: Series): Boolean {
        if (!isGrouped) return false
        val group = groupOf(show)
        return group >= 0 && films.versions(group).size > 1
    }

    /**
     * [list] with each series once: the first of its versions in [list] stands for it (a category's list keeps the first
     * of that category). Unchanged when nothing is grouped.
     */
    fun distinct(list: List<Series>): List<Series> {
        if (!isGrouped || list.size < 2) return list
        val seen = java.util.BitSet(groupCount)
        val result = ArrayList<Series>(list.size)
        for (show in list) {
            val group = groupOf(show)
            if (group < 0) {
                result.add(show)
            } else if (!seen[group]) {
                seen.set(group)
                result.add(show)
            }
        }
        return if (result.size == list.size) list else result
    }

    /** [ids] with the other versions of their series: a series is watched, or in My List, when one of its versions is. */
    fun expand(ids: Set<String>): Set<String> = films.expand(ids)

    companion object {
        /** Each series alone: "Group versions" off, exactly as before. */
        fun none(series: List<Series> = emptyList()): SeriesVersions =
            if (series.isEmpty()) NONE else SeriesVersions(series, FilmVersions.none(standIns(series)))

        /** Nothing grouped, one instance. */
        val NONE: SeriesVersions by lazy { SeriesVersions(emptyList(), FilmVersions.NONE) }

        /**
         * A film of [FilmVersions] for each series, its row in [list] as [Movie.xtreamStreamId]: the grouping reads its
         * id, name, category and year. Never shown, played or kept.
         */
        private fun standIns(list: List<Series>): List<Movie> =
            list.mapIndexed { index, show ->
                Movie(id = show.id, name = show.name, categoryId = show.categoryId, streamUrl = "", year = show.year, xtreamStreamId = index, tmdbId = show.tmdbId)
            }

        /** A series' year: its own, or the one its name ends with ("Harbour Lights 2024"). */
        private fun yearOf(show: Series): Int? = FilmVersions.keyAndYear(show.name, show.year).second

        /**
         * The versions of [series] (one playlist's). [grouped] false ("Group versions" off): each series alone, the
         * catalogue exactly as it is. [titleKeys]: each series' [FilmVersions.titleKey], when read already.
         */
        fun of(series: List<Series>, grouped: Boolean = true, titleKeys: Array<String>? = null): SeriesVersions {
            if (!grouped || series.isEmpty()) return none(series)
            return SeriesVersions(series, FilmVersions.of(standIns(series), undated = true, titleKeys = titleKeys))
        }

        /** The versions of [series] from the groups of an earlier grouping of the same ones ([FilmVersions.restored]). */
        fun restored(series: List<Series>, groups: IntArray): SeriesVersions? =
            FilmVersions.restored(standIns(series), groups)?.let { SeriesVersions(series, it) }

        /**
         * A series' chips, as a film's ([FilmVersions.choices]): what sets each version apart in [words] ("4K Dolby
         * Vision", "Original, French subtitles"), read from its name and its category's ([categoryName]: the series
         * categories' names). Versions that read the same are one chip, which shows its member in progress
         * ([inProgress], most recent first), else the one chosen last ([chosen]), else its first. Versions of different
         * years are never one chip, and when the chips' years differ (a series listed without a year next to one with a
         * year) each chip with a year says it ("Standard · 2024"), so that every version stays reachable. Empty without
         * versions.
         */
        fun choices(
            versions: List<Series>,
            categoryName: (String) -> String?,
            words: VersionWords = VersionWords(),
            inProgress: List<String> = emptyList(),
            chosen: List<String> = emptyList(),
        ): List<SeriesVersionChoice> {
            if (versions.isEmpty()) return emptyList()
            val split = FilmVersions.choices(standIns(versions), categoryName, words, inProgress, chosen).flatMap { choice ->
                choice.members.map { versions[it.xtreamStreamId!!] }.groupBy(::yearOf).map { (year, members) -> Triple(choice.label, year, members) }
            }
            val dated = split.mapTo(HashSet()) { it.second }.size > 1
            return split.map { (label, year, members) ->
                val shown = if (dated && year != null) "$label · $year" else label
                SeriesVersionChoice(shown, members, preferred(members, inProgress, chosen))
            }
        }

        /** [FilmVersions.languageKeys] of a series' [versions]. */
        fun languageKeys(versions: List<Series>, categoryName: (String) -> String?): List<String> = FilmVersions.languageKeys(standIns(versions), categoryName)

        /** The member a chip shows: the one in progress, else the one chosen last, else the first. */
        private fun preferred(members: List<Series>, inProgress: List<String>, chosen: List<String>): Series {
            inProgress.firstNotNullOfOrNull { id -> members.firstOrNull { it.id == id } }?.let { return it }
            chosen.firstNotNullOfOrNull { id -> members.firstOrNull { it.id == id } }?.let { return it }
            return members.first()
        }

        /**
         * The version a series' card opens and its page selects first, as a film's ([FilmVersions.defaultChoice]): the one
         * in progress ([inProgress]); else the one the viewer chose last ([chosen], most recent first); else, of those the
         * [viewer] understands best, the one that suits the screen best (its name's tags: a 4K version on a 4K screen);
         * else the first.
         */
        fun defaultVersion(
            versions: List<Series>,
            inProgress: String?,
            chosen: List<String>,
            support: PictureSupport,
            categoryName: (String) -> String?,
            viewer: ViewerLanguage? = null,
        ): Series? {
            val standIn = FilmVersions.defaultChoice(standIns(versions), inProgress, chosen, support, categoryName, viewer = viewer)?.first ?: return null
            return versions[standIn.xtreamStreamId!!]
        }
    }
}
