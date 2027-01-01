package com.markedoe.ondo.core.library

import com.markedoe.ondo.core.HangGuard
import com.markedoe.ondo.core.model.Movie
import com.markedoe.ondo.core.model.Series
import com.markedoe.ondo.core.model.SpecSource
import com.markedoe.ondo.core.model.StreamSpecs
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Rule

/** The version played first has the screen's resolution: `fixtures/film-versions/screen.json`, Apple's too. */
class VersionForScreenTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    private class Case(json: JsonObject) {
        val name = json["name"]!!.jsonPrimitive.content
        private val screen = json["screen"]!!.jsonPrimitive.content.split(",")
        val support = PictureSupport(hdr = "hdr" in screen, dolbyVision = "dolbyVision" in screen, uhd = "uhd" in screen)
        private val rows = json["rows"]!!.jsonArray.map { it.jsonObject }
        private val names = rows.map { it["name"]!!.jsonPrimitive.content }
        val plays = names[json["plays"]!!.jsonPrimitive.int]
        val movies = names.mapIndexed { i, name -> Movie(id = "$i", name = name, categoryId = "c", streamUrl = "http://stream.example.com/$i.mkv") }
        val series = names.mapIndexed { i, name -> Series(id = "$i", name = name, categoryId = "c") }
        val sized = rows.any { "width" in it }
        fun specs(id: String): StreamSpecs? = rows[id.toInt()].takeIf { "width" in it }?.let {
            StreamSpecs(width = it["width"]!!.jsonPrimitive.int, height = it["height"]!!.jsonPrimitive.int, source = SpecSource.valueOf(it["source"]!!.jsonPrimitive.content))
        }
    }

    private val cases = Json.parseToJsonElement(File("../../fixtures/film-versions/screen.json").readText()).jsonObject["cases"]!!.jsonArray.map { Case(it.jsonObject) }

    @Test
    fun aFilmPlaysTheVersionOfTheScreensResolution() {
        val wrong = cases.associateWith { case -> FilmVersions.defaultVersion(case.movies, null, emptyList(), case.support, { null }) { case.specs(it) }!!.name }
            .filter { (case, played) -> played != case.plays }.map { (case, played) -> "${case.name}: $played" }
        assertEquals(emptyList(), wrong)
    }

    @Test
    fun aSeriesPlaysTheVersionOfTheScreensResolution() {
        val wrong = cases.filterNot { it.sized }.associateWith { case -> SeriesVersions.defaultVersion(case.series, null, emptyList(), case.support, { null })!!.name }
            .filter { (case, played) -> played != case.plays }.map { (case, played) -> "${case.name}: $played" }
        assertEquals(emptyList(), wrong)
    }
}
