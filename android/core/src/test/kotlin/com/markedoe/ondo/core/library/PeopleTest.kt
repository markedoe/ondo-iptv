package com.markedoe.ondo.core.library

import com.markedoe.ondo.core.HangGuard
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule

/** Same cases as IPTVCore's PeopleTests. */
class PeopleTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @Test
    fun namesAreSplitCleanedAndKeptOnce() {
        assertEquals(
            listOf("Ada Vance", "Tom Reyes", "Lena Moss", "Jo Park"),
            People.names("Ada Vance, Tom Reyes (voice), Lena Moss / Ada Vance; Jo Park..."),
        )
        assertEquals(emptyList(), People.names("N/A"))
        assertEquals(emptyList(), People.names(null))
    }

    @Test
    fun aFieldNamesAPersonWhateverTheAccents() {
        assertTrue(People.mentions("Lena Moss, Élodie Marçeau", "elodie marceau"))
        assertFalse(People.mentions("Lena Mossberg", "Lena Moss"))
    }

    /** A field that does not hold the name is not cut into its names: the answer is the same as reading each. */
    @Test
    fun aPersonIsFoundInAFieldAsAmongItsNames() {
        val fields = listOf(
            null, "", "Lena Moss", "Tom Reyes, LENA MOSS", "Lena (voice) Moss", "Lena [as Mara] Moss (uncredited), Ada", "Lena\u00a0Moss", "Léna Moss…",
            "Lena, Moss", "Lena Mossberg", "Helena Moss", "Lena-Moss", "Lena Moss Reyes", "Reyes / Lena Moss.", "Moss Lena", "(Lena Moss)",
        )
        for (name in listOf("Lena Moss", "léna moss", "Moss", "", "(voice)")) {
            val key = com.markedoe.ondo.core.TextNormalizer.normalize(name)
            val person = People.Person(name)
            for (field in fields) {
                val expected = key.isNotEmpty() && People.names(field).any { com.markedoe.ondo.core.TextNormalizer.normalize(it) == key }
                assertEquals(expected, person.isIn(field), "\"$name\" in \"$field\"")
            }
        }
    }

    @Test
    fun peopleAreFoundByName() {
        val index = PeopleIndex(listOf("Ada Vance, Tom Reyes", "Ada Vance (voice)", "Lena Moss", null, "Éva Adams, Tomás Ruiz"))
        assertEquals(listOf("Ada Vance", "Éva Adams"), index.names("ada"), "names starting with the query first")
        assertEquals(listOf("Tomás Ruiz"), index.names("TOMAS"), "accents and case ignored")
        assertEquals(listOf("Ada Vance"), index.names("vance ad"), "every word, in any order")
        assertEquals(emptyList(), index.names("to"), "three letters at least")
        assertEquals(listOf("Éva Adams"), index.names("eva"))
    }
}
