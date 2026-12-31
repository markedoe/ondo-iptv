package com.markedoe.ondo.core.library

import com.markedoe.ondo.core.HangGuard
import com.markedoe.ondo.core.MockHttpClient
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest
import org.junit.Rule

/** What a title is about: TMDb's text in the viewer's language, the provider's, TMDb's English one, in that order. */
class TitleOverviewTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @Test
    fun theLanguageAsTmdbNamesIt() {
        val expected = mapOf(
            "en" to "en-US", "en-GB" to "en-GB", "fr" to "fr-FR", "fr-CH" to "fr-FR", "fr-CA" to "fr-CA",
            "es" to "es-ES", "es-419" to "es-MX", "es-AR" to "es-MX", "es-ES" to "es-ES",
            "pt" to "pt-BR", "pt-PT" to "pt-BR", "pt-BR" to "pt-BR",
            "zh" to "zh-CN", "zh-Hans-CN" to "zh-CN", "zh-Hans" to "zh-CN", "ar" to "ar-SA", "ar-EG" to "ar-SA", "hi-IN" to "hi-IN", "hi" to "hi-IN",
            "de-DE" to "de-DE", "de" to "de", "" to "en-US", "und" to "en-US",
        )
        assertEquals(expected, expected.mapValues { TmdbLanguage.of(it.key) })
    }

    @Test
    fun theViewersLanguageThenEnglishMarkedSo() {
        val all = listOf("en-US" to "A keeper.", "pt-PT" to "Um faroleiro.", "zh-TW" to "\u71c8", "fr-FR" to " Un gardien. ", "es-ES" to "")
        assertEquals(TitleOverview("fr-FR", "Un gardien."), TitleOverview.of("fr-FR", all))
        assertEquals(TitleOverview("pt-BR", "Um faroleiro."), TitleOverview.of("pt-BR", all), "the same language, from another country")
        assertEquals(TitleOverview("zh-CN", "A keeper.", english = true), TitleOverview.of("zh-CN", all), "not Traditional for Simplified")
        assertEquals(TitleOverview("es-ES", "A keeper.", english = true), TitleOverview.of("es-ES", all), "an empty text is none")
        assertEquals(TitleOverview("en-US", "A keeper."), TitleOverview.of("en-US", all), "English is an English viewer's own")
        assertEquals(TitleOverview("fr-FR", ""), TitleOverview.of("fr-FR", emptyList()))
    }

    @Test
    fun whoseTextShows() {
        val own = TitleOverview("fr-FR", "Un gardien.")
        val english = TitleOverview("fr-FR", "A keeper.", english = true)
        assertEquals(ShownPlot("Un gardien.", ShownPlot.Source.TMDB), ShownPlot.of("From the list", own))
        assertEquals(ShownPlot("From the list", ShownPlot.Source.PROVIDER), ShownPlot.of(" From the list ", english), "the provider's before TMDb's English one")
        assertEquals(ShownPlot("A keeper.", ShownPlot.Source.TMDB_ENGLISH), ShownPlot.of("  ", english))
        assertEquals(ShownPlot("From the list", ShownPlot.Source.PROVIDER), ShownPlot.of("From the list", TitleOverview("fr-FR", "")))
        assertNull(ShownPlot.of(null, null))
    }

    /** The text changes once at most, as the page opens; never while it is being read, never to nothing. */
    @Test
    fun aTextBeingReadStays() {
        var now = 0L
        val provider = ShownPlot("From the list", ShownPlot.Source.PROVIDER)
        val tmdb = ShownPlot("Un gardien.", ShownPlot.Source.TMDB)
        val english = ShownPlot("A keeper.", ShownPlot.Source.TMDB_ENGLISH)

        val quick = SteadyPlot { now }
        assertNull(quick.next(null))
        now = 60_000
        assertEquals("From the list", quick.next(provider), "the first text shows however late it comes")
        now += 500
        assertEquals("Un gardien.", quick.next(tmdb))
        assertEquals("Un gardien.", quick.next(provider), "never back")
        assertEquals("Un gardien.", quick.next(null))

        val slow = SteadyPlot { now }
        slow.next(provider)
        now += SteadyPlot.CHANGES_FOR_MS
        assertEquals("From the list", slow.next(tmdb), "read by now")

        val twice = SteadyPlot { now }
        twice.next(english)
        assertEquals("From the list", twice.next(provider))
        assertEquals("From the list", twice.next(tmdb), "one change, not two")
    }

    /** One request brings a title's details and its overview in every language. */
    @Test
    fun theOverviewComesWithTheTitle() = runTest {
        val http = MockHttpClient()
        http.routes["https://api.themoviedb.org/3/movie/5?append_to_response=credits,videos,recommendations,images,translations&include_video_language=pt,en,null&include_image_language=pt,en,null&language=pt-BR&api_key=KEY"] =
            ("""{"id":5,"title":"Quiet Water","overview":"","translations":{"translations":[""" +
                """{"iso_639_1":"en","iso_3166_1":"US","data":{"overview":"A keeper."}},{"iso_639_1":"pt","iso_3166_1":"BR","data":{"overview":"Um faroleiro."}},{"iso_639_1":"de"}]}}""").encodeToByteArray()
        assertEquals(TitleOverview("pt-BR", "Um faroleiro."), TmdbClient("KEY", http, language = "pt-BR").titleInfo(false, "5", "Quiet Water", 2021)?.overview)
        assertEquals(1, http.requested.size)
    }

    /** Kept for one language and one TMDb title: another language, or the title matched to another one, has none. */
    @Test
    fun aKeptOverviewIsOfItsLanguageAndItsMatch() {
        val store = InMemoryMetadataStore()
        val named = MetadataKey.all(false, null, "Quiet Water", 2021)
        store.save(listOf(TitleMetadata(named.single(), "movie", 5, fetchedAt = 1L)))
        fun kept(keys: List<String>, language: String = "fr-FR") = KeptOverview.of(keys, store.overviews(keys), language)
        assertNull(kept(named), "never asked")
        val overview = TitleOverview("fr-FR", "Un gardien.")
        store.saveOverview(false, 5, overview, 1L)
        assertEquals(overview, kept(named))
        assertNull(kept(named, "es-ES"))
        assertEquals(overview, kept(MetadataKey.all(false, "5", "Quiet Water", 2021)))
        assertNull(kept(MetadataKey.all(false, "6", "Quiet Water", 2021)), "the provider now says it is another title")
        store.removeAll()
        assertNull(kept(named))
    }
}
