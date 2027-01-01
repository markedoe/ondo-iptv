package com.markedoe.ondo.core.library

import com.markedoe.ondo.core.HangGuard
import com.markedoe.ondo.core.model.Movie
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Rule

/** A title is one whatever its apostrophes: `fixtures/film-versions/apostrophes.json`, Apple's too. */
class ApostrophesTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    private val fixture = Json.parseToJsonElement(File("../../fixtures/film-versions/apostrophes.json").readText()).jsonObject
    private fun titles(key: String) = fixture[key]!!.jsonArray.map { list -> list.jsonArray.map { it.jsonPrimitive.content } }

    private fun movies(names: List<String>, tmdbId: Int? = null) = names.mapIndexed { i, name ->
        Movie(id = "$i", name = name, categoryId = "c", streamUrl = "http://stream.example.com/$i.mkv", year = 2021, tmdbId = tmdbId)
    }

    @Test
    fun aTitleIsOneWhateverItsApostrophes() {
        val wrong = titles("same").flatMap { names -> names.filter { FilmVersions.titleKey(it) != FilmVersions.titleKey(names.first()) }.map { it to FilmVersions.titleKey(it) } }
        assertEquals(emptyList(), wrong)
        for (names in titles("same")) {
            val movies = movies(names)
            assertEquals(1, FilmVersions.of(movies).groupCount, names.first())
            assertEquals(FilmVersions.titleKey(names.first()), TitleKeys.of(1) { names.last() }.films.single())
        }
    }

    @Test
    fun titlesThatAreOtherWordsStayApart() {
        for ((a, b) in titles("apart")) {
            assertNotEquals(FilmVersions.titleKey(a), FilmVersions.titleKey(b))
            assertEquals(2, FilmVersions.of(movies(listOf(a, b))).groupCount, "$a, $b")
        }
    }

    /** One TMDb id and the same letters: one film even where the dropped apostrophe makes another word. */
    @Test
    fun oneTmdbIdJoinsTheFormsThatAreOtherWords() {
        for (names in listOf(listOf("We'll Cross", "Well Cross"), listOf("L'Ion", "Lion"))) {
            assertEquals(1, FilmVersions.of(movies(names, tmdbId = 7)).groupCount, names.first())
        }
        assertEquals(2, FilmVersions.of(movies(listOf("Sand 1 2", "Sand 12"), tmdbId = 7)).groupCount)
    }

    /** The chips do not tell two copies apart by an apostrophe. */
    @Test
    fun anApostropheIsNoChip() {
        for (names in titles("same")) {
            val plain = names.filterNot { "4K" in it }
            val choices = FilmVersions.choices(movies(plain), { null })
            assertEquals(listOf("Standard"), choices.map { it.label }, plain.first())
        }
        val two = FilmVersions.choices(movies(listOf("Don't Wake the Harbor 4K", "Dont Wake the Harbor Extended 4K", "Don t Wake the Harbor 4K 2")), { null })
        assertEquals(emptyList(), two.map { it.label }.filter { "on" in it.lowercase() }, two.toString())
    }
}
