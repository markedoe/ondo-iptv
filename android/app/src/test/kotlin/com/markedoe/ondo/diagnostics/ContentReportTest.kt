package com.markedoe.ondo.diagnostics

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.core.library.FilmVersions
import com.markedoe.ondo.core.library.SeriesVersions
import com.markedoe.ondo.core.library.VersionTag
import com.markedoe.ondo.core.model.ContentType
import com.markedoe.ondo.core.model.MediaCategory
import com.markedoe.ondo.core.model.Movie
import com.markedoe.ondo.core.model.PictureRange
import com.markedoe.ondo.core.model.PlaylistContent
import com.markedoe.ondo.core.model.StreamSpecs
import com.markedoe.ondo.data.OndoState
import com.markedoe.ondo.player.PlaybackMatch
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** What Live diagnostics says of the catalogue and of a title against its stream (docs/DIAGNOSTICS.md), on invented titles. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ContentReportTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    private val events = ArrayList<JsonObject>()
    private val sink = object : DiagnosticsSink {
        override val isOn: Boolean get() = true

        override fun event(type: DiagEvent, vararg fields: Pair<String, Any?>) {
            events += DiagnosticsJson.event(DiagnosticsEvent(0, type, fields))
        }
    }

    private fun of(type: DiagEvent, kind: String = "movies") =
        events.filter { it["type"]!!.jsonPrimitive.content == type.wire && it["kind"]?.jsonPrimitive?.content == kind }

    private fun items(type: DiagEvent): List<JsonArray> = of(type).flatMap { it["items"]?.jsonArray.orEmpty() }.map { it.jsonArray }

    private fun JsonObject.number(name: String): Int = getValue(name).jsonPrimitive.int

    private fun JsonArray.word(place: Int): String = this[place].jsonPrimitive.content

    private fun movie(index: Int, name: String, category: String = "1", year: Int? = null) =
        Movie(id = "$index", name = name, categoryId = category, streamUrl = "https://example.com/$index.mkv", year = year)

    private fun state(movies: List<Movie>) = OndoState(
        content = PlaylistContent(movies = movies, movieCategories = listOf(MediaCategory("1", "FR - Films", ContentType.MOVIE), MediaCategory("2", "Empty shelf", ContentType.MOVIE))),
    )

    private suspend fun ContentReport.send(state: OndoState) = send(state, FilmVersions.of(state.content.movies), SeriesVersions.none(), emptyMap())

    @Test
    fun theCatalogueIsCountedAndItsDoubtfulGroupsAreListed() = runTest {
        val state = state(
            listOf(
                movie(0, "Quiet Harbor (2019) MULTI", year = 2019), movie(1, "Quiet Harbor (2019) 4K", year = 2019),
                // Without a year: left apart from the two above.
                movie(2, "Quiet Harbor"),
                movie(3, "Lantern Road S01E02"),
                movie(4, "Copper Valley (2020)", category = "gone"),
            ),
        )
        ContentReport(sink).send(state)
        val summary = of(DiagEvent.CONTENT_SUMMARY).single()
        assertEquals(5, summary.number("count"))
        assertEquals(1, summary.number("emptyCategories"))
        assertEquals(1, summary.number("withoutCategory"))
        assertEquals(5, summary.number("withoutPicture"))
        assertEquals(2, summary.number("withoutYear"))
        val labels = of(DiagEvent.CONTENT_LABELS).single()
        assertEquals(1, labels["found"]!!.jsonObject.number("UHD"))
        assertEquals(4, labels["without"]!!.jsonObject.number("QUALITY"))
        val category = items(DiagEvent.CONTENT_CATEGORIES).first()
        assertEquals(listOf("FR - Films", "FR", "4", "false"), (0..3).map { category.word(it) })
        assertEquals(listOf("episode"), items(DiagEvent.CONTENT_SUSPECTS).map { it.word(0) })
        val apart = items(DiagEvent.CONTENT_APART).single()
        assertEquals("undated", apart.word(0))
        assertEquals(setOf("Quiet Harbor (2019) MULTI", "Quiet Harbor"), setOf(apart.word(1), apart.word(5)))
        assertEquals(4, of(DiagEvent.CONTENT_GROUPS).single().number("groups"))
        // The group first, then the titles alone, each with its labels.
        val titles = items(DiagEvent.CONTENT_TITLES)
        assertEquals(4, titles.size)
        assertEquals("Quiet Harbor (2019) 4K", titles[0].word(4))
        assertTrue("UHD" in titles[0].word(5))
    }

    @Test
    fun theTitlesStopAtTheBudgetAndAreSentOnce() = runTest {
        val state = state(List(3_000) { movie(it, "Harbor number $it lights مدينة (2019)") })
        val report = ContentReport(sink, budget = 40_000)
        report.send(state)
        val end = of(DiagEvent.CONTENT_TITLES).last()
        assertEquals(3_000, end.number("of"))
        assertTrue("some, not all", end.number("sent") in 100..2_000)
        val sent = events.sumOf { it.toString().toByteArray().size }
        assertTrue("$sent bytes", sent < 60_000)
        for (event in events) assertTrue("an event the relay takes", event.toString().length <= 4_096)
        events.clear()
        report.send(state)
        assertTrue("after a refresh: the counts, not the titles", of(DiagEvent.CONTENT_SUMMARY).isNotEmpty() && of(DiagEvent.CONTENT_TITLES).isEmpty())
    }

    @Test
    fun anEventTooLargeForTheRelayDoesNotLoseItsBatch() {
        val large = DiagnosticsEvent(1, DiagEvent.CONTENT_TITLES, arrayOf("items" to List(100) { Title("Harbor ".repeat(20)) }))
        val batch = DiagnosticsJson.batch(listOf(large, DiagnosticsEvent(2, DiagEvent.STATS, arrayOf("loads" to 3))))
        assertFalse(batch.contains("Harbor"))
        assertEquals("""{"v":1,"events":[{"t":1,"type":"content.titles","tooLong":true},{"t":2,"type":"stats","loads":3}]}""", batch)
    }

    private fun specs(width: Int, range: PictureRange? = null, codec: String? = null, channels: Int? = null) =
        StreamSpecs(width = width, height = width * 9 / 16, range = range, videoCodec = codec, channels = channels)

    @Test
    fun aTitleThatSaysMoreThanItsStreamHoldsIsAMismatch() {
        val found = specs(1920, PictureRange.SDR, "H.264", channels = 2)
        assertEquals(
            listOf("quality", "range", "codec", "sound", "language", "subtitles"),
            PlaybackMatch.mismatches(
                listOf(VersionTag.UHD, VersionTag.HDR, VersionTag.HEVC, VersionTag.VFF, VersionTag.VOSTFR), StreamSpecs(channels = 6), found, listOf("en"), listOf("en"),
            ),
        )
        assertEquals(listOf("qualityUnsaid", "rangeUnsaid"), PlaybackMatch.mismatches(emptyList(), null, specs(3840, PictureRange.HDR10), listOf("fr"), emptyList()))
        assertEquals(listOf("languageUnknown"), PlaybackMatch.mismatches(listOf(VersionTag.VF), null, found, listOf(null, "und"), emptyList()))
        assertEquals(listOf("multi"), PlaybackMatch.mismatches(listOf(VersionTag.MULTI), null, found, listOf("fr"), emptyList()))
    }

    @Test
    fun aTitleThatSaysWhatItsStreamHoldsIsNoMismatch() {
        val found = specs(3840, PictureRange.DOLBY_VISION, "HEVC", channels = 6)
        val tags = listOf(VersionTag.UHD, VersionTag.DOLBY_VISION, VersionTag.HEVC, VersionTag.MULTI, VersionTag.VFF)
        assertEquals(emptyList<String>(), PlaybackMatch.mismatches(tags, found, found, listOf("fr-FR", "en"), listOf("fr")))
        // HD is said of either.
        assertEquals(emptyList<String>(), PlaybackMatch.mismatches(listOf(VersionTag.HD), null, specs(1920), emptyList(), emptyList()))
    }
}
