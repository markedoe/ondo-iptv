package com.markedoe.ondo.data

import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.core.library.FilmVersions
import com.markedoe.ondo.core.library.SeriesVersions
import com.markedoe.ondo.core.library.TitleKeys
import com.markedoe.ondo.core.model.Movie
import com.markedoe.ondo.core.model.Series
import com.markedoe.ondo.ui.CatalogueTitles
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Random
import java.util.concurrent.CancellationException

/**
 * What was read of a catalogue's titles, kept between two starts ([TitleFiles], [CatalogueTitles]): an unchanged catalogue
 * reads none of its names again, a changed one only the names that changed, and both give what reading them all gives.
 */
class TitleFilesTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val folder = TemporaryFolder()

    @Before
    fun kept() = nextStart()

    @After
    fun nothingKept() {
        CatalogueTitles.files = null
        CatalogueTitles.forget()
    }

    /** The app starts again: nothing in memory, the files as they are. */
    private fun nextStart(system: Int = 30) {
        CatalogueTitles.forget()
        CatalogueTitles.files = TitleFiles(folder.root, system)
    }

    private val words = listOf("Harbour", "Quiet", "Water", "Glass", "City", "Long", "Road", "Été", "Señor", "Winter", "Paper", "Moon", "Silent", "River", "Zürich", "Night")
    private val tags = listOf("", "FR - ", "|EN| ", "4K | ", "[ES] ", "VOSTFR ")

    private fun movies(count: Int, seed: Long = 7): List<Movie> {
        val random = Random(seed)
        return List(count) { index ->
            val title = List(1 + random.nextInt(3)) { words[random.nextInt(words.size)] }.joinToString(" ") + " " + random.nextInt(count / 6)
            val year = (1990 + random.nextInt(35)).takeIf { random.nextInt(4) > 0 }
            Movie(
                id = "m$index", name = tags[random.nextInt(tags.size)] + title + if (random.nextInt(3) == 0) " (${year ?: 2001})" else "", categoryId = "c${random.nextInt(40)}",
                streamUrl = "http://stream.example.com/$index.mp4", year = year, tmdbId = (1 + random.nextInt(count)).takeIf { random.nextInt(3) == 0 },
            )
        }
    }

    private fun Movie.asSeries() = Series(id = "s$id", name = name, categoryId = categoryId, year = year, tmdbId = tmdbId)

    /** Read whole, without anything kept: what everything else must equal. */
    private fun assertAsReadWhole(movies: List<Movie>, series: List<Series>) {
        val films = CatalogueTitles.films(movies)
        val shows = CatalogueTitles.shows(series)
        assertArrayEquals("films", FilmVersions.of(movies).groups(), films.versions.groups())
        assertArrayEquals("series", SeriesVersions.of(series).groups(), shows.versions.groups())
        assertArrayEquals("films' numbers", TitleKeys.of(movies.size) { movies[it].name }.matches, films.matches)
        assertArrayEquals("series' numbers", TitleKeys.of(series.size) { series[it].name }.matches, shows.matches)
    }

    /** How many names the block reads. */
    private fun reads(block: () -> Unit): Long = TitleKeys.reads.let { before -> block(); TitleKeys.reads - before }

    @Test
    fun anUnchangedCatalogueReadsNoTitleAtTheNextStartAndAChangedOneOnlyWhatChanged() {
        val movies = movies(30_000)
        val series = movies(9_000, seed = 11).map { it.asSeries() }
        assertEquals("the first start reads them all", 39_000L, reads { CatalogueTitles.films(movies); CatalogueTitles.shows(series) })

        // The next start: other objects, the same titles.
        nextStart()
        val moviesAgain = movies.map { it.copy() }
        val seriesAgain = series.map { it.copy() }
        assertEquals("no title read again", 0L, reads { CatalogueTitles.films(moviesAgain); CatalogueTitles.shows(seriesAgain) })
        assertAsReadWhole(moviesAgain, seriesAgain)

        // A refresh: titles gone, renamed, filed elsewhere, of another year or id, moved, and new ones.
        fun changed(list: List<Movie>, seed: Long): List<Movie> {
            val random = Random(seed)
            val rest = list.mapNotNull { movie ->
                when (random.nextInt(200)) {
                    0 -> null
                    1 -> movie.copy(name = "${movie.name} Return ${movie.id}")
                    2 -> movie.copy(categoryId = "c-other")
                    3 -> movie.copy(year = 1980)
                    4 -> movie.copy(tmdbId = 5)
                    else -> movie
                }
            }
            val added = List(100) { Movie(id = "n$it", name = "FR - Brand New $it", categoryId = "c1", streamUrl = "", year = 2024) }
            return rest.takeLast(500) + added + rest.dropLast(500)
        }
        val changedMovies = changed(movies, 3)
        val changedSeries = changed(movies(9_000, seed = 11), 5).map { it.asSeries() }
        val newNames = (changedMovies.map { it.name } - movies.mapTo(HashSet()) { it.name }).size + (changedSeries.map { it.name } - series.mapTo(HashSet()) { it.name }).size
        assertTrue("some titles changed", newNames in 200..1_000)
        assertEquals("only the new names are read", newNames.toLong(), reads { CatalogueTitles.films(changedMovies); CatalogueTitles.shows(changedSeries) })
        assertAsReadWhole(changedMovies, changedSeries)

        nextStart()
        assertEquals("kept in their turn", 0L, reads { CatalogueTitles.films(changedMovies.map { it.copy() }); CatalogueTitles.shows(changedSeries.map { it.copy() }) })
    }

    /** Whatever the grouping reads makes another catalogue; what it does not read (the category, the address) does not. */
    @Test
    fun anotherTitleIsGroupedAgainAndAnotherCategoryIsNot() {
        val movies = listOf(
            Movie("m1", "FR - Quiet Water", categoryId = "c", streamUrl = "", year = 2021), Movie("m2", "EN - Quiet Water", categoryId = "c", streamUrl = "", year = 2021),
            Movie("m3", "Long Road", categoryId = "c", streamUrl = "", year = 2020),
        )
        fun groupings(list: List<Movie>): Int {
            nextStart()
            CatalogueTitles.films(movies)
            CatalogueTitles.forget()
            val before = CatalogueTitles.filmGroupings.get()
            assertArrayEquals(FilmVersions.of(list).groups(), CatalogueTitles.films(list).versions.groups())
            return CatalogueTitles.filmGroupings.get() - before
        }
        fun with(row: Int, change: (Movie) -> Movie) = movies.mapIndexed { index, movie -> if (index == row) change(movie) else movie.copy() }
        assertEquals("the same", 0, groupings(with(0) { it }))
        assertEquals("another category", 0, groupings(with(0) { it.copy(categoryId = "d", streamUrl = "http://stream.example.com/1") }))
        assertEquals("another name", 1, groupings(with(0) { it.copy(name = "FR - Still Water") }))
        assertEquals("another year", 1, groupings(with(1) { it.copy(year = 2019) }))
        assertEquals("another TMDb id", 1, groupings(with(1) { it.copy(tmdbId = 603) }))
        assertEquals("another stream", 1, groupings(with(1) { it.copy(id = "m9") }))
        assertEquals("another order", 1, groupings(movies.reversed()))
        assertEquals("one less", 1, groupings(movies.drop(1)))
        // Two changes a sum of hash codes would cancel out.
        assertEquals("m1".hashCode() * 31L + "FR - Quiet Water".hashCode(), "m2".hashCode() * 31L + "FR - Quiet Watdr".hashCode())
        assertEquals("two changes at once", 1, groupings(with(0) { it.copy(id = "m2", name = "FR - Quiet Watdr") }))
    }

    @Test
    fun aDamagedFileOrAnotherSystemReadsTheTitlesAgain() {
        val movies = movies(600)
        CatalogueTitles.films(movies)
        fun readsNow(system: Int = 30): Long {
            nextStart(system)
            val list = movies.map { it.copy() }
            return reads { CatalogueTitles.films(list) }.also { assertArrayEquals(FilmVersions.of(movies).groups(), CatalogueTitles.films(list).versions.groups()) }
        }
        val names = movies.size.toLong()
        assertEquals("another version of Android", names, readsNow(system = 31))
        assertEquals("kept for that one", 0L, readsNow(system = 31))
        val result = File(folder.root, "titles-movies.bin")
        val keys = File(folder.root, "titles-movies-keys.bin")
        result.writeBytes(result.readBytes().let { it.copyOf(it.size - 3) })
        assertEquals("the groups cut short: made again from the words kept", 0L, readsNow(system = 31))
        result.delete()
        keys.writeBytes(keys.readBytes().let { it.copyOf(it.size / 2) })
        assertEquals("both gone", names, readsNow(system = 31))
        result.delete()
        // A count no file of this size holds.
        keys.writeBytes(keys.readBytes().also { it[12] = 0x7F })
        assertEquals("a damaged count", names, readsNow(system = 31))
    }

    /** The work stops when asked (the player opens), nothing half made is kept, and the next to ask makes it. */
    @Test
    fun stoppedOnTheWayItIsMadeByTheNextToAsk() {
        val movies = movies(5_000)
        var checks = 0
        try {
            CatalogueTitles.films(movies) { if (++checks == 5) throw CancellationException("stopped") }
            fail("not stopped")
        } catch (_: CancellationException) {
        }
        assertNull(CatalogueTitles.filmsIfReady(movies))
        assertEquals("nothing written", emptyList<String>(), folder.root.list().orEmpty().toList())
        assertArrayEquals(FilmVersions.of(movies).groups(), CatalogueTitles.films(movies).versions.groups())
        assertNotNull(CatalogueTitles.filmsIfReady(movies))
    }

    /** A playlist deleted takes them away; what was being read then is not written after it. */
    @Test
    fun deletedWithThePlaylistTheyDoNotComeBack() {
        val files = TitleFiles(folder.root, 30)
        CatalogueTitles.files = files
        val movies = movies(600)
        CatalogueTitles.films(movies)
        assertEquals(setOf("titles-movies.bin", "titles-movies-keys.bin"), folder.root.list().orEmpty().toSet())
        CatalogueTitles.forget()
        AppStore(folder.root, titles = files).deleteContent("p1")
        assertFalse(folder.root.list().orEmpty().any { it.startsWith("titles-") })
        // Deleted while the names are read.
        var deleted = false
        CatalogueTitles.films(movies.toList()) { if (!deleted) files.delete().also { deleted = true } }
        assertFalse("written after the playlist was deleted", folder.root.list().orEmpty().any { it.startsWith("titles-") })
    }

    @Test
    fun withoutTheAppsFolderNothingIsKept() {
        val gone = File(folder.root, "gone")
        CatalogueTitles.files = TitleFiles(gone, 30)
        CatalogueTitles.films(movies(100, seed = 2))
        assertFalse("the folder is not made for it", gone.exists())
    }
}
