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

    /**
     * The same for the lists of titles a panel sends: the same answer is not read again, unless it is read otherwise
     * (`XtreamClient.READING_RULES`).
     */
    @Test
    fun theReadingRulesNumberChangesWithTheReading() {
        val client = File("$sources/xtream/XtreamClient.kt").readText().substringAfter("// Catalogue\n").substringBefore("suspend fun fetchContent")
        val files = listOf("xtream/XtreamDtos.kt", "xtream/LenientJson.kt", "xtream/XtreamUrlBuilder.kt", "parsing/TitleParser.kt", "model/Movie.kt", "model/Series.kt", "model/Channel.kt", "net/Urls.kt")
        assertEquals("1:ada7c823616aae01", "${com.markedoe.ondo.core.xtream.XtreamClient.READING_RULES}:${digest(files, client)}", "the reading changed: add one to READING_RULES, then write the new digest here")
    }

    @Test
    fun theRulesNumberChangesWithTheRules() {
        val matcher = File("$sources/library/Tmdb.kt").readText().substringAfter("object CatalogueMatcher").substringBefore("\n}\n")
        val files = listOf("TextNormalizer.kt", "library/FilmVersions.kt", "library/Apostrophes.kt", "library/SeriesVersions.kt", "library/TitleKeys.kt", "parsing/TitleParser.kt")
        assertEquals("3:8c1d3d5fd73a0ab6", "${TitleKeys.RULES}:${digest(files, matcher)}", "a rule changed: add one to TitleKeys.RULES, then write the new digest here")
    }

    private fun digest(files: List<String>, more: String): String {
        val code = (files.map { File("$sources/$it").readText() } + more).joinToString("\n") { source ->
            source.lines().map { it.trim() }
                .filter { line -> line.isNotEmpty() && listOf("//", "/*", "*", "import ", "const val RULES").none(line::startsWith) }
                .joinToString("\n")
        }
        return MessageDigest.getInstance("SHA-256").digest(code.toByteArray()).take(8).joinToString("") { "%02x".format(it) }
    }
}
