package com.markedoe.ondo.core.library

import com.markedoe.ondo.core.HangGuard
import com.markedoe.ondo.core.TextNormalizer
import com.markedoe.ondo.core.model.Movie
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule

/**
 * A catalogue's titles read once for everything that compares them, and only those a refresh changed: the same groups,
 * awards and TMDb matches as with every title read by each of them.
 */
class TitleKeysTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    private val movies = GeneratedCatalogue.movies(30_000, seed = 1)
    private val series = GeneratedCatalogue.series(12_000, seed = 2)

    private fun keys(movies: List<Movie>, known: TitleKeys.Known? = null) = TitleKeys.of(movies.size, known) { movies[it].name }

    private fun known(movies: List<Movie>, keys: TitleKeys = keys(movies)) =
        TitleKeys.Known(LongArray(movies.size) { TitleKeys.hash(movies[it].name) }, keys.films, keys.matches)

    @Test
    fun eachTitleIsReadOnceAndItsKeysAreTheRules() {
        val before = TitleKeys.reads
        val keys = keys(movies)
        assertEquals(movies.size.toLong(), TitleKeys.reads - before, "each title read once")
        val words = HashMap<Long, String>()
        for ((row, movie) in movies.withIndex()) {
            assertEquals(FilmVersions.titleKey(movie.name), keys.films[row], movie.name)
            // One number per key, and one key per number.
            val key = CatalogueMatcher.key(movie.name)
            assertEquals(key, words.getOrPut(keys.matches[row]) { key }, movie.name)
        }
        assertEquals(words.size, words.values.toSet().size)
    }

    @Test
    fun theGroupsAreTheSameWithTheKeysGiven() {
        assertContentEquals(FilmVersions.of(movies).groups(), FilmVersions.of(movies, titleKeys = keys(movies).films).groups())
        val shows = TitleKeys.of(series.size) { series[it].name }
        val grouped = SeriesVersions.of(series)
        val given = SeriesVersions.of(series, titleKeys = shows.films)
        assertContentEquals(grouped.groups(), given.groups())
        val restored = requireNotNull(SeriesVersions.restored(series, requireNotNull(grouped.groups())))
        assertEquals(grouped.distinct(series), restored.distinct(series))
        for (show in series.take(2_000)) assertEquals(grouped.versions(show), restored.versions(show), show.name)
    }

    /** After a refresh only the names it changed or brought are read, and the groups are those of the whole catalogue read anew. */
    @Test
    fun aRefreshReadsOnlyTheNamesItChanged() {
        var before = movies
        var known = known(before)
        for (round in 1..3) {
            val after = GeneratedCatalogue.refreshed(before, seed = round)
            val old = before.mapTo(HashSet()) { it.name }
            val changed = after.count { it.name !in old }
            assertTrue(changed in 1 until after.size / 10, "a refresh of a few names: $changed")
            val reads = TitleKeys.reads
            val keys = keys(after, known)
            assertEquals(changed.toLong(), TitleKeys.reads - reads, "only the names changed are read")
            val whole = keys(after)
            assertContentEquals(whole.films, keys.films)
            assertContentEquals(whole.matches, keys.matches)
            assertContentEquals(FilmVersions.of(after).groups(), FilmVersions.of(after, titleKeys = keys.films).groups())
            before = after
            known = known(after, keys)
        }
    }

    @Test
    fun awardsAndTmdbFindTheSameTitles() {
        val some = movies.shuffled(Random(3)).take(400)
        val shows = series.shuffled(Random(4)).take(200)
        val trending = some.map { TmdbItem(1, TmdbItem.MediaType.MOVIE, CatalogueMatcher.displayTitle(it.name), year = it.year) } +
            shows.map { TmdbItem(2, TmdbItem.MediaType.TV, CatalogueMatcher.displayTitle(it.name)) }
        val movieKeys = keys(movies).matches
        val seriesKeys = TitleKeys.of(series.size) { series[it].name }.matches
        val found = CatalogueMatcher.match(trending, movies, movieKeys, series, seriesKeys)
        assertTrue(found.isNotEmpty())
        assertEquals(CatalogueMatcher.match(trending, movies, series), found)
        // As the rule says it, title by title: each match has the item's own words.
        for (match in found) {
            val name = when (match) { is TrendingMatch.MovieMatch -> match.movie.name; is TrendingMatch.SeriesMatch -> match.series.name }
            assertEquals(CatalogueMatcher.key(match.trending.title), CatalogueMatcher.key(name))
        }

        val wanted = some.mapNotNull { MetadataKey.title(false, it.name, it.year) } + shows.mapNotNull { MetadataKey.title(true, it.name, null) }
        val titles = MetadataTitles(movies, movieKeys, series, seriesKeys)
        assertEquals(MetadataTitles(movies, series).match(wanted), titles.match(wanted))
        for (movie in some) {
            // Every title of the same words and a close year, in the catalogue's order.
            val expected = movies.filter { CatalogueMatcher.key(it.name) == CatalogueMatcher.key(movie.name) }.map { "m-${it.id}" }
            val matched = titles.match(listOfNotNull(MetadataKey.title(false, movie.name, movie.year))).map { it.id }
            assertEquals(expected.filter { it in matched }, matched, movie.name)
            assertTrue("m-${movie.id}" in matched, movie.name)
            if (some.indexOf(movie) > 20) break
        }
    }

    /** The short way for names in ASCII says what the long one does. */
    @Test
    fun asciiNamesAreNormalizedAsAnyOther() {
        fun reference(text: String): String = java.text.Normalizer.normalize(text.lowercase(), java.text.Normalizer.Form.NFKD)
            .map { if (it.isLetterOrDigit()) it else ' ' }.joinToString("").split(' ').filter { it.isNotEmpty() }.joinToString(" ")
        val random = Random(5)
        val characters = (0 until 128).map(Int::toChar)
        repeat(20_000) {
            val text = String(CharArray(random.nextInt(24)) { characters.random(random) })
            assertEquals(reference(text), TextNormalizer.normalize(text), text.map { it.code }.toString())
        }
    }
}
