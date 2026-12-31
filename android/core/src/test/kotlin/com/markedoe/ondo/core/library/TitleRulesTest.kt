package com.markedoe.ondo.core.library

import com.markedoe.ondo.core.HangGuard
import java.io.File
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule

/**
 * What the app keeps of a catalogue between two starts (its groups, its titles' keys) is read back whatever the version
 * of the app, as long as [TitleKeys.RULES] is the same: that number must change with the rules. This test has the digest
 * of the code of these rules; when it fails, the rules changed: add one to `TitleKeys.RULES`, then write the new digest.
 */
class TitleRulesTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    private val sources = "src/main/kotlin/com/markedoe/ondo/core"

    @Test
    fun theRulesNumberChangesWithTheRules() {
        val matcher = File("$sources/library/Tmdb.kt").readText().substringAfter("object CatalogueMatcher").substringBefore("\n}\n")
        val files = listOf("TextNormalizer.kt", "library/FilmVersions.kt", "library/SeriesVersions.kt", "library/TitleKeys.kt", "parsing/TitleParser.kt")
        val code = (files.map { File("$sources/$it").readText() } + matcher).joinToString("\n") { source ->
            source.lines().map { it.trim() }
                .filter { line -> line.isNotEmpty() && listOf("//", "/*", "*", "import ", "const val RULES").none(line::startsWith) }
                .joinToString("\n")
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(code.toByteArray()).take(8).joinToString("") { "%02x".format(it) }
        assertEquals("1:10ad5a2f7bb76531", "${TitleKeys.RULES}:$digest", "a rule changed: add one to TitleKeys.RULES, then write the new digest here")
    }
}
