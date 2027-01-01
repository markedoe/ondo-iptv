package com.markedoe.ondo.core.library

import com.markedoe.ondo.core.HangGuard
import com.markedoe.ondo.core.model.Movie
import com.markedoe.ondo.core.model.Series
import com.markedoe.ondo.core.model.SpecSource
import com.markedoe.ondo.core.model.StreamSpecs
import com.markedoe.ondo.core.playback.TitleTracks
import com.markedoe.ondo.core.playback.TrackDefaults
import com.markedoe.ondo.core.playback.TrackPick
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Rule

/** The version played first is one the viewer understands: `fixtures/film-versions/language.json`, Apple's too. */
class VersionLanguagesTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    private class Case(json: JsonObject) {
        val name = json.text("name")!!
        val viewer = (json["viewer"] as? JsonObject)?.let { ViewerLanguage(it.text("audio")!!, it.text("subtitles")) }
        private val screen = json.text("screen").orEmpty().split(",")
        val support = PictureSupport(hdr = "hdr" in screen, dolbyVision = "dolbyVision" in screen, uhd = "uhd" in screen)
        val rows = json["rows"]!!.jsonArray.map { it.jsonObject }
        val plays = json["plays"]!!.jsonPrimitive.int
        val reason = DefaultReason.valueOf(json.text("reason")!!)
        val told = json["told"]!!.jsonPrimitive.int
        val inProgress = json["inProgress"]?.let { "v${it.jsonPrimitive.int}" }
        val chosen = json["chosen"]?.jsonArray.orEmpty().map { "v${it.jsonPrimitive.int}" }
        val measured = rows.any { "audio" in it }
        val movies = rows.mapIndexed { i, row -> Movie(id = "v$i", name = row.text("name")!!, categoryId = "$i", streamUrl = "http://stream.example.com/$i.mkv") }
        val series = rows.mapIndexed { i, row -> Series(id = "v$i", name = row.text("name")!!, categoryId = "$i") }
        fun categoryName(id: String): String? = rows[id.toInt()].text("category")
        fun specs(id: String): StreamSpecs? = rows[id.drop(1).toInt()].takeIf { "audio" in it }?.let {
            StreamSpecs(source = SpecSource.MEASURED, audioLanguages = it["audio"].texts(), subtitleLanguages = it["subtitles"].texts())
        }
    }

    private val cases = Json.parseToJsonElement(File("../../fixtures/film-versions/language.json").readText()).jsonObject["cases"]!!.jsonArray.map { Case(it.jsonObject) }

    @Test
    fun aFilmPlaysTheVersionTheViewerUnderstands() {
        for (case in cases) {
            val choice = FilmVersions.defaultChoice(case.movies, case.inProgress, case.chosen, case.support, case::categoryName, case.viewer, specs = case::specs)!!
            assertEquals("v${case.plays}" to case.reason, choice.first.id to choice.second, case.name)
        }
    }

    @Test
    fun aSeriesPlaysTheVersionTheViewerUnderstands() {
        for (case in cases.filterNot { it.measured }) {
            val shown = SeriesVersions.defaultVersion(case.series, case.inProgress, case.chosen, case.support, case::categoryName, case.viewer)
            assertEquals("v${case.plays}", shown?.id, case.name)
        }
    }

    @Test
    fun aPageTellsOfTheVersionInTheViewersLanguage() {
        for (case in cases) {
            assertEquals("v${case.told}", FilmVersions.told(case.movies.first(), case.movies, case::categoryName, case::specs, case.viewer).id, case.name)
        }
    }

    @Test
    fun theViewersLanguageIsTheProfilesElseTheApps() {
        assertEquals(ViewerLanguage("fr", "en"), ViewerLanguage.of(TrackDefaults("fre", "eng"), "de-DE"))
        assertEquals(ViewerLanguage("de", "en"), ViewerLanguage.of(TrackDefaults(null, "en"), "de-DE"))
        assertEquals(ViewerLanguage("pt"), ViewerLanguage.of(null, "pt-BR"))
        assertNull(ViewerLanguage.of(null, null))
        // Automatic sound with subtitles set; subtitles off.
        assertEquals(ViewerLanguage("fr", "en"), ViewerLanguage.of(TrackDefaults(null, "en"), "fr"))
        assertEquals(ViewerLanguage("en"), ViewerLanguage.of(TrackDefaults("en", null), "fr"))
    }

    /** What the viewer chose for the title goes first, part by part. */
    @Test
    fun whatTheTitleRemembersGoesBeforeTheProfile() {
        val profile = TrackDefaults("fr", "en")
        fun of(memory: TitleTracks) = ViewerLanguage.of(profile, "de", memory)
        assertEquals(ViewerLanguage("es", "en"), of(TitleTracks("k", audio = TrackPick("spa"))))
        assertEquals(ViewerLanguage("fr", "pt"), of(TitleTracks("k", subtitles = TrackPick("pt-BR"))))
        assertEquals(ViewerLanguage("fr"), of(TitleTracks("k", subtitlesOff = true)))
        assertEquals(ViewerLanguage("fr", "en"), of(TitleTracks("k", audio = TrackPick(label = "Track 1"))), "a track without a language says nothing")
    }

    /** A reading kept before the languages were read gets them, and they never make a stream's specs known. */
    @Test
    fun theLanguagesReadAreKeptWithTheSpecs() {
        assertEquals(listOf("en", "fr", "und"), VersionLanguages.measured(listOf("fra", "fr-CA", "en", null, "und")))
        assertNull(VersionLanguages.measured(emptyList()))
        val kept = MeasuredSpecs()
        kept.record("a", StreamSpecs(width = 1920, height = 1080))
        kept.record("a", StreamSpecs(width = 1920, height = 1080, audioLanguages = listOf("fr"), subtitleLanguages = listOf("en")))
        val read = MeasuredSpecs.decode(kept.encode())["a"]!!
        assertEquals(listOf("fr"), read.audioLanguages)
        assertEquals(listOf("en"), read.subtitleLanguages)
        assertEquals(true, StreamSpecs(audioLanguages = listOf("fr")).isEmpty)
    }

    /** Every language of Settings has a code of its own in the versions' names, and the sources tell two of them apart. */
    @Test
    fun everyLanguageOfferedHasACode() {
        for (language in com.markedoe.ondo.core.playback.TrackMemory.CHOICES) {
            assertEquals(listOf(language), VersionLanguages.ofCode(language.uppercase()), language)
        }
        assertEquals(emptyList(), VersionLanguages.ofCode("VIP"))
        val named = listOf("RU", "SE", "NO", "DK", "FI", "GR", "RO", "HU", "CZ", "JP", "KR", "EX-YU", "AL", "UA", "BG", "HR", "RS", "IL", "IR", "TH", "VN", "ID")
        for (code in named) assertEquals(true, VersionLanguages.ofCode(code).isNotEmpty(), code)
        val movies = named.mapIndexed { i, code -> Movie(id = "v$i", name = "$code - Sand Harbor", categoryId = "0", streamUrl = "http://stream.example.com/$i.mkv") }
        // Croatian and Serbian are also said by EX-YU: a key of its own all the same.
        assertEquals(named.size, FilmVersions.languageKeys(movies) { null }.toSet().size, "the sources tell them apart")
        assertEquals(emptySet(), named.filterTo(HashSet()) { PlotLanguage.isLanguageTag(it) }, "what hiding a tag hides is unchanged")
        // What the codes of the hidden languages say is the same here.
        for ((language, tags) in PlotLanguage.tags) for (tag in tags) assertEquals(listOf(language), VersionLanguages.ofCode(tag), tag)
    }

    /** "MULTI SUB" says several subtitles: no Multilingual chip. */
    @Test
    fun severalSubtitlesAreNotSeveralSounds() {
        for (name in listOf("Sand Harbor MULTI SUB", "Sand Harbor Multi-Subs", "Sand Harbor multi subtitles", "Sand Harbor MULTI SOUS-TITRES")) {
            assertEquals(emptyList(), FilmVersions.labelTags(name, null), name)
        }
        assertEquals(listOf(VersionTag.MULTI, VersionTag.VOSTFR), FilmVersions.labelTags("Sand Harbor MULTI SUB FR", null))
        assertEquals(listOf(VersionTag.MULTI), FilmVersions.labelTags("Sand Harbor MULTI AUDIO MULTI SUB", null))
    }

    private companion object {
        fun JsonObject.text(key: String): String? = this[key]?.jsonPrimitive?.contentOrNull
        fun JsonElement?.texts(): List<String>? = this?.jsonArray?.map { it.jsonPrimitive.content }
    }
}
