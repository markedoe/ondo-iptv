package com.markedoe.ondo.core.model

import com.markedoe.ondo.core.HangGuard
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlinx.serialization.json.Json
import org.junit.Rule

/** What thousands of titles and programmes repeat is one text in memory once read, and the documents stay as they were. */
class SharedTextTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    private val json = Json { encodeDefaults = true }

    @Test
    fun aTextRepeatedIsReadAsOne() {
        val movies = List(50) { Movie(id = "$it", name = "Quiet Water $it", categoryId = "category ${it % 2}", streamUrl = "http://stream.example.com/$it", containerExtension = "mkv") }
        val read = json.decodeFromString<List<Movie>>(json.encodeToString(movies))
        assertEquals(movies, read)
        for (movie in read.drop(2)) {
            assertSame(read[movie.id.toInt() % 2].categoryId, movie.categoryId)
            assertSame(read[0].containerExtension, movie.containerExtension)
        }
        val programs = List(20) { EpgProgram(channelId = "one.example.com", title = "News $it", start = 1_000L * it, end = 1_000L * it + 900) }
        val guide = json.decodeFromString<List<EpgProgram>>(json.encodeToString(programs))
        assertEquals(programs, guide)
        for (program in guide) assertSame(guide[0].channelId, program.channelId)
    }

    @Test
    fun theDocumentsAreWrittenAsBefore() {
        val movie = Movie(id = "1", name = "Quiet Water", categoryId = "c \"1\"", streamUrl = "http://stream.example.com/1")
        val text = json.encodeToString(movie)
        assertEquals(true, """"categoryId":"c \"1\""""" in text, text)
        assertEquals(movie, json.decodeFromString<Movie>(text))
        assertEquals(null, json.decodeFromString<Movie>(text).containerExtension)
    }
}
