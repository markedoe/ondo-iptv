package com.markedoe.ondo.core.library

import com.markedoe.ondo.core.HangGuard
import com.markedoe.ondo.core.model.Movie
import com.markedoe.ondo.core.model.PlaylistContent
import com.markedoe.ondo.core.net.HttpClient
import com.markedoe.ondo.core.xtream.XtreamClient
import com.markedoe.ondo.core.model.XtreamCredentials
import com.markedoe.ondo.core.model.XtreamOutputFormat
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import org.junit.Rule

/** A playlist downloaded again keeps the objects of what did not change: never two copies of a catalogue in memory. */
class UnchangedTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    private fun film(id: Int, name: String = "Film $id", rating: Double? = null) =
        Movie(id = "x$id", name = name, categoryId = "movie-${id % 7}", streamUrl = "http://panel.example.com/movie/$id.mkv", rating = rating)

    /** The same titles again, as another download makes them: equal, none the same object. */
    private fun again(films: List<Movie>) = films.map { it.copy() }

    @Test
    fun theSameListIsThePreviousOne() {
        val before = List(1_000) { film(it) }
        assertSame(before, Unchanged(before) { it.id }.of(again(before)))
    }

    @Test
    fun onlyWhatChangedIsNew() {
        val before = List(1_000) { film(it) }
        val after = again(before).toMutableList()
        after.removeAt(500)
        after[10] = after[10].copy(rating = 7.5)
        after.add(300, film(5_000))
        after.add(film(3, name = "Moved to the end").copy(id = "x9999"))
        // Moved, as it was.
        after.add(0, after.removeAt(800))
        val kept = Unchanged(before) { it.id }.of(after)
        assertEquals(after, kept, "the new list, title by title")
        val old = before.associateBy { it.id }
        assertEquals(setOf("x10", "x5000", "x9999"), kept.filter { old[it.id] !== it }.map { it.id }.toSet())
        assertNotSame(before, kept)
    }

    /** A panel's answers, by action. */
    private class Panel(private val answers: MutableMap<String, String>) : HttpClient {
        operator fun set(action: String, answer: String) = answers.set(action, answer)

        override suspend fun get(url: String, headers: Map<String, String>): ByteArray =
            answers.getValue(url.substringAfter("action=", "").substringBefore('&')).encodeToByteArray()
    }

    private fun films(ids: Iterable<Int>) = ids.joinToString(",", "[", "]") { """{"stream_id":$it,"name":"Film $it (2020)","category_id":"1","container_extension":"mkv"}""" }

    private fun panel() = Panel(
        mutableMapOf(
            "" to """{"user_info":{"auth":1,"status":"Active","active_cons":"0"},"server_info":{}}""",
            "get_live_categories" to """[{"category_id":"1","category_name":"News"}]""",
            "get_vod_categories" to """[{"category_id":"1","category_name":"Films"}]""",
            "get_series_categories" to """[{"category_id":"1","category_name":"Series"}]""",
            "get_live_streams" to """[{"stream_id":1,"name":"Harbor News","category_id":"1"}]""",
            "get_vod_streams" to films(1..500),
            "get_series" to """[{"series_id":1,"name":"Harbor Lights","category_id":"1"}]""",
        ),
    )

    private suspend fun load(panel: Panel, previous: PlaylistContent = PlaylistContent.EMPTY, password: String = "demo") =
        XtreamClient(XtreamCredentials("http://panel.example.com", "demo", password), panel, previous = previous).fetchContent(XtreamOutputFormat.M3U8).reusing(previous)

    @Test
    fun aPanelsSameAnswerIsTheSameCatalogue() = runTest {
        val panel = panel()
        val first = load(panel)
        val second = load(panel, first)
        assertTrue(second.holdsSameAs(first), "nothing changed")
        assertEquals(first.digests, second.digests)
    }

    @Test
    fun aPanelsAnswerWithOneFilmLessKeepsTheOthers() = runTest {
        val panel = panel()
        val first = load(panel)
        panel["get_vod_streams"] = films((1..500) - 250)
        val second = load(panel, first)
        assertFalse(second.holdsSameAs(first))
        assertSame(first.series, second.series)
        assertSame(first.channels, second.channels)
        assertEquals(499, second.movies.size)
        assertTrue(second.movies.none { film -> first.movies.none { it === film } }, "a film made again")
        assertEquals(load(panel).movies, second.movies, "as read anew")
    }

    /** The same answer for another login is not the same titles: their addresses hold the login. */
    @Test
    fun anotherLoginIsReadAgain() = runTest {
        val panel = panel()
        val first = load(panel)
        val second = load(panel, first, password = "other")
        assertTrue(second.movies.all { "/other/" in it.streamUrl })
        assertTrue(second.channels.all { "/other/" in it.streamUrl })
    }
}
