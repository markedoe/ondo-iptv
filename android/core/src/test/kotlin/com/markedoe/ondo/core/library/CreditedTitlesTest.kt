package com.markedoe.ondo.core.library

import com.markedoe.ondo.core.HangGuard
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule

/** A person's titles, one per work of TMDb's credits. */
class CreditedTitlesTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    private class Title(val id: String, val tmdb: Int? = null)

    private fun shown(titles: List<Title>, works: List<Pair<String, Int>>, versions: Map<String, List<Title>> = emptyMap()) =
        CreditedTitles.oncePerWork(titles, { versions[it.id] ?: listOf(it) }, Title::id, Title::tmdb, works.toMap(LinkedHashMap())).map { it.id }

    @Test
    fun aFilmListedOncePerLanguageShowsOnceInTheViewersLanguage() {
        val list = listOf(Title("en"), Title("other"), Title("fr", 7))
        assertEquals(listOf("other", "fr"), shown(list, listOf("fr" to 7, "en" to 7, "other" to 8)))
        assertEquals(listOf("en", "other"), shown(list, listOf("en" to 7, "fr" to 7)), "in the order TMDb's titles name them")
    }

    @Test
    fun whatIsInDoubtStays() {
        assertEquals(listOf("a", "b"), shown(listOf(Title("a"), Title("b")), listOf("a" to 0, "b" to 0)), "of no known work")
        assertEquals(listOf("a", "b"), shown(listOf(Title("a", 7), Title("b", 9)), listOf("a" to 7, "b" to 7)), "the provider says two titles")
        assertEquals(listOf("a", "b"), shown(listOf(Title("a"), Title("b")), emptyList()))
    }

    /** The version credited can be another than the one that stands for its film. */
    @Test
    fun anyVersionOfATitleTellsItsWork() {
        val fr = Title("fr")
        assertEquals(listOf("en"), shown(listOf(Title("en"), fr), listOf("en" to 7, "fr-4k" to 7), mapOf("fr" to listOf(fr, Title("fr-4k")))))
    }
}
