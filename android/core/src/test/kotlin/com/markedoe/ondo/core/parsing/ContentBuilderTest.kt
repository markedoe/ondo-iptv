package com.markedoe.ondo.core.parsing

import com.markedoe.ondo.core.Fixtures
import com.markedoe.ondo.core.HangGuard
import com.markedoe.ondo.core.MockHttpClient
import com.markedoe.ondo.core.library.PlaylistLoader
import com.markedoe.ondo.core.library.PlaylistLoaderException
import com.markedoe.ondo.core.model.CatchupInfo
import com.markedoe.ondo.core.model.ContentType
import com.markedoe.ondo.core.model.PlaylistContent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Rule

class ContentBuilderTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    private val loader = PlaylistLoader(MockHttpClient())

    private fun content(): PlaylistContent = loader.parse(Fixtures.bytes("sample.m3u"))

    /**
     * `fixtures/title-parser/episodes.json`, Apple's too: the episode each title names, or none. Double episodes
     * ("S01E01E02") and the Spanish and Portuguese words ("Temporada 1 Capítulo 2") were read as no episode.
     */
    @Test
    fun everyTitleOfTheSharedFixtureNamesItsEpisode() {
        val cases = Json.parseToJsonElement(java.io.File("../../fixtures/title-parser/episodes.json").readText())
            .jsonObject["cases"]!!.jsonArray.map { it.jsonObject }
        assertTrue(cases.isNotEmpty())
        for (case in cases) {
            val title = case["title"]!!.jsonPrimitive.content
            val expected = (case["episode"] as? JsonObject)?.let { o ->
                TitleParser.EpisodeInfo(
                    o["series"]!!.jsonPrimitive.content, o["season"]!!.jsonPrimitive.int, o["episode"]!!.jsonPrimitive.int,
                    o["episodeTitle"]!!.jsonPrimitive.content,
                )
            }
            assertEquals(expected, TitleParser.parseEpisode(title), title)
        }
    }

    @Test
    fun classification() {
        val content = content()
        assertEquals(listOf("TV1 HD", "Nation 2", "Stadia Sports 1", "Aria", "Wave Radio", "Hot channel", "TV1 HD"), content.channels.map { it.name })
        assertEquals(listOf("Lighthouse", "Dust Road Fury"), content.movies.map { it.name })
        assertEquals(2010, content.movies.first().year)
        assertEquals(1, content.series.size)
        assertEquals(2, content.providerEpgUrls.size)
    }

    @Test
    fun categoriesKeepOrderAndAreShared() {
        val content = content()
        assertEquals(listOf("France, TNT", "Sports", "Radio", "XXX Adults"), content.liveCategories.map { it.name })
        val tnt = content.liveCategories[0]
        assertEquals(4, content.channels.count { it.categoryId == tnt.id })
        assertTrue(content.liveCategories[3].looksAdult)
        assertFalse(tnt.looksAdult)
        assertEquals(content.liveCategories, content.categories(ContentType.LIVE))
    }

    @Test
    fun seriesGrouping() {
        val series = assertNotNull(content().series.firstOrNull())
        assertEquals("Copper Valley", series.name)
        assertEquals("http://img.example.com/copper.jpg", series.coverUrl)
        assertEquals(listOf("S01E01", "S01E02", "S02E01"), series.episodes.map { it.code })
        assertEquals("Pilot", series.episodes[0].title)
        assertEquals("Seven Bridges", series.episodes[2].title)
    }

    @Test
    fun seriesTakeTheirYearFromTheTitle() {
        val m3u = """
            #EXTM3U
            #EXTINF:-1 group-title="Series | Drama",The Archive (2025) S01E01
            http://example.com/a101.mp4
            #EXTINF:-1 group-title="Series | Drama",The Archive (2025) S01E02
            http://example.com/a102.mp4
        """.trimIndent()
        val content = loader.parse(m3u.toByteArray())
        assertEquals(1, content.series.size)
        val series = content.series.first()
        assertEquals("The Archive", series.name)
        assertEquals(2025, series.year)
        assertEquals(listOf("S01E01", "S01E02"), series.episodes.map { it.code })
    }

    @Test
    fun stableAndUniqueIds() {
        val first = content()
        val second = content()
        assertEquals(first.channels.map { it.id }, second.channels.map { it.id }, "ids must survive a reload (favourites)")
        assertEquals(first.channels.size, first.channels.map { it.id }.toSet().size, "duplicate URLs still get unique ids")
    }

    @Test
    fun episodesSharingAUrlGetUniqueIds() {
        val m3u = """
            #EXTM3U
            #EXTINF:-1 group-title="Series | Drama",Show S01E01
            http://example.com/same.mp4
            #EXTINF:-1 group-title="Series | Drama",Show S01E02
            http://example.com/same.mp4
        """.trimIndent()
        val episodes = assertNotNull(loader.parse(m3u.encodeToByteArray()).series.firstOrNull()).episodes
        assertEquals(listOf("S01E01", "S01E02"), episodes.map { it.code })
        assertEquals(2, episodes.map { it.id }.toSet().size, "progress is kept per episode")
    }

    @Test
    fun episodesSharingAUrlWithAChannelGetUniqueIdsAcrossTypes() {
        // Adaptation check: ids are unique across live, movie and series entries of a playlist.
        val m3u = """
            #EXTM3U
            #EXTINF:-1 tvg-type="live",Channel
            http://example.com/same.mp4
            #EXTINF:-1 tvg-type="movie",Movie
            http://example.com/same.mp4
            #EXTINF:-1 tvg-type="series",Show S01E01
            http://example.com/same.mp4
            #EXTINF:-1 tvg-type="series",Show S01E02
            http://example.com/same.mp4
        """.trimIndent()
        val content = loader.parse(m3u.encodeToByteArray())
        val ids = content.channels.map { it.id } + content.movies.map { it.id } + content.series.flatMap { s -> s.episodes.map { it.id } }
        assertEquals(4, ids.toSet().size)
        assertEquals(listOf(1, 2), content.series.single().episodes.map { it.number })
    }

    @Test
    fun catchupAttributes() {
        val channels = content().channels
        assertEquals(CatchupInfo(CatchupInfo.Mode.SHIFT, 2), channels[0].catchup, "header defaults apply")
        assertEquals(CatchupInfo.Mode.FLUSSONIC, channels[1].catchup?.mode)
        assertEquals(5, channels[1].catchup?.days)
        assertEquals(CatchupInfo.Mode.DEFAULT, channels[3].catchup?.mode)
        assertEquals("http://archive.example.com/aria?start={utc}&end={utcend}", channels[3].catchup?.source)
    }

    @Test
    fun catchupAttributeVariants() {
        fun info(vararg pairs: Pair<String, String>, url: String? = null) = M3uContentBuilder.catchupInfo(mapOf(*pairs), url)
        assertNull(info())
        assertEquals(CatchupInfo(CatchupInfo.Mode.APPEND, 7), info("catchup" to "append"), "type without days: one week")
        assertEquals(CatchupInfo(CatchupInfo.Mode.SHIFT, 3), info("timeshift" to "3"), "timeshift attribute")
        assertEquals(
            CatchupInfo(CatchupInfo.Mode.XTREAM, 3),
            info("tvg-rec" to "3", url = "http://h.example.com/live/u/p/1.ts"),
            "Xtream URLs fall back to Xtream timeshift",
        )
        assertEquals(CatchupInfo(CatchupInfo.Mode.XTREAM, 2), info("catchup-type" to "XC", "catchup-days" to " 2 "))
        assertEquals(CatchupInfo(CatchupInfo.Mode.SHIFT, 7), info("catchup" to "default"), "default without source")
        assertEquals(CatchupInfo(CatchupInfo.Mode.DEFAULT, 0, "http://x/{utc}"), info("catchup-source" to "http://x/{utc}"))
    }

    @Test
    fun xtreamStreamIdDetectedInPlainM3u() {
        val tv1 = content().channels[0]
        assertEquals(101, tv1.xtreamStreamId)
        assertEquals("TV1.fr", tv1.epgId)
        assertEquals("TV1", tv1.epgName)
    }

    @Test
    fun titleParser() {
        assertEquals("The Workshop (US)", TitleParser.parseEpisode("The Workshop (US) S03E12 Traveling Salesmen")?.seriesName)
        assertEquals(2, TitleParser.parseEpisode("Adrift 2x05")?.season)
        assertEquals(5, TitleParser.parseEpisode("Adrift 2x05")?.episode)
        assertEquals(3, TitleParser.parseEpisode("Dix sur dix Saison 2 Episode 3")?.episode)
        assertNull(TitleParser.parseEpisode("TV1 HD"))
        assertEquals("Sandstorm", TitleParser.splitYear("Sandstorm [2021]").name)
        assertEquals(2021, TitleParser.splitYear("Sandstorm [2021]").year)
        assertNull(TitleParser.splitYear("Lattice").year)
    }

    /**
     * A number at the end of a title later than next year cannot be its release year: it is part of the title, as in
     * "Star Runner 2049". The year after it still is one, and so are this year and next (a film announced for then).
     */
    @Test
    fun aNumberLaterThanNextYearIsPartOfTheTitle() {
        val thisYear = java.time.Year.now().value
        assertEquals(TitleParser.TitleAndYear("Star Runner 2049", null), TitleParser.splitYear("Star Runner 2049"))
        assertEquals(TitleParser.TitleAndYear("Star Runner 2049", 2017), TitleParser.splitYear("Star Runner 2049 (2017)"))
        assertEquals(TitleParser.TitleAndYear("Quiet Water", thisYear + 1), TitleParser.splitYear("Quiet Water (${thisYear + 1})"))
        assertEquals(TitleParser.TitleAndYear("Quiet Water", thisYear), TitleParser.splitYear("Quiet Water $thisYear"))
        assertEquals(TitleParser.TitleAndYear("Quiet Water ${thisYear + 2}", null), TitleParser.splitYear("Quiet Water ${thisYear + 2}"))
    }

    @Test
    fun titleParserUnicodeAndSeparators() {
        val accented = assertNotNull(TitleParser.parseEpisode("Dix sur dix - saison 2 - épisode 4 - Le final"))
        assertEquals("Dix sur dix", accented.seriesName)
        assertEquals(2, accented.season)
        assertEquals(4, accented.episode)
        assertEquals("Le final", accented.episodeTitle)
        val dotted = assertNotNull(TitleParser.parseEpisode("Show.Name.S1.E2"))
        assertEquals("Show.Name", dotted.seriesName)
        assertEquals("Episode 2", dotted.episodeTitle)
        assertNull(TitleParser.parseEpisode("S01E01"), "a series needs a name")
    }

    @Test
    fun anAmpersandLeftUnescapedInAnXspfPlaylistDoesNotStopIt() {
        val xspf = """<?xml version="1.0" encoding="UTF-8"?><playlist version="1" xmlns="http://xspf.org/ns/0/"><trackList>
            <track><location>http://example.com/live?id=1&token=a</location><title>News & Weather</title></track>
            <track><location>http://example.com/live?id=2</location><title>Sport</title></track>
            </trackList></playlist>"""
        val content = loader.parse(xspf.encodeToByteArray())
        assertEquals(listOf("News & Weather", "Sport"), content.channels.map { it.name })
        assertEquals("http://example.com/live?id=1&token=a", content.channels.first().streamUrl)
    }

    @Test
    fun xspfAndJson() {
        val xspf = loader.parse(Fixtures.bytes("sample.xspf"))
        assertEquals(listOf("Channel A", "Channel B"), xspf.channels.map { it.name })
        assertEquals("News", xspf.liveCategories.first().name)

        val json = loader.parse(Fixtures.bytes("sample.json"))
        assertEquals(listOf("JSON One"), json.channels.map { it.name })
        assertEquals("one.fr", json.channels.first().epgId)
        assertEquals(listOf("JSON Movie"), json.movies.map { it.name })
    }

    @Test
    fun aJsonListWithAStrayValueKeepsItsChannels() {
        val array = """[{"name":"One","url":"http://stream.example.com/1.m3u8"},null,"junk",{"name":"Two","url":"http://stream.example.com/2.m3u8"}]"""
        assertEquals(listOf("One", "Two"), JsonPlaylistParser.parse(array.encodeToByteArray()).entries.map { it.title })
        val wrapped = """{"channels":[7,{"name":"One","url":"http://stream.example.com/1.m3u8"}]}"""
        assertEquals(listOf("One"), JsonPlaylistParser.parse(wrapped.encodeToByteArray()).entries.map { it.title })
    }

    @Test
    fun aJsonPlaylistStartingWithAByteOrderMarkIsRead() {
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        assertEquals(listOf("JSON One"), loader.parse(bom + Fixtures.bytes("sample.json")).channels.map { it.name })
    }

    /** A list of addresses saved with a byte order mark (as some editors save UTF-8) keeps its first address. */
    @Test
    fun aPlainListStartingWithAByteOrderMarkKeepsItsFirstAddress() {
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        val list = "http://a.example.com/1.m3u8\nhttp://a.example.com/2.m3u8\n".encodeToByteArray()
        assertEquals(listOf("1.m3u8", "2.m3u8"), loader.parse(bom + list).channels.map { it.name })
    }

    @Test
    fun fileExtensionComesFromThePathNeverTheHost() {
        assertEquals("", ContentClassifier.fileExtension("http://stream.example.com"))
        assertEquals("", ContentClassifier.fileExtension("http://stream.example.com?id=1.2"))
        assertEquals("", ContentClassifier.fileExtension("http://stream.example.tv/"))
        assertEquals("ts", ContentClassifier.fileExtension("http://stream.example.com:8080/live/1.TS?token=a.b"))
        assertEquals("mkv", ContentClassifier.fileExtension("http://stream.example.com/films/dust-road.mkv#t=10"))
        assertEquals("mp4", ContentClassifier.fileExtension("file:///videos/clip.mp4"))
        assertEquals("", ContentClassifier.fileExtension("http://stream.example.com/stream"))
        assertEquals("mkv", ContentClassifier.fileExtension("/videos/clip.mkv"), "a path without a scheme")
    }

    @Test
    fun plainListAndGzippedPlaylists() {
        val plain = loader.parse("http://a.example.com/1.m3u8\n# comment\n\nhttp://a.example.com/2.m3u8\n".encodeToByteArray())
        assertEquals(listOf("1.m3u8", "2.m3u8"), plain.channels.map { it.name })

        val gzipped = java.io.ByteArrayOutputStream().also { out ->
            java.util.zip.GZIPOutputStream(out).use { it.write(Fixtures.bytes("sample.m3u")) }
        }.toByteArray()
        assertEquals(content().channels.map { it.id }, loader.parse(gzipped).channels.map { it.id })
    }

    @Test
    fun parseErrors() {
        assertFailsWith<PlaylistLoaderException.UnsupportedFormat> { loader.parse("<html>Forbidden</html>".encodeToByteArray()) }
        assertFailsWith<PlaylistLoaderException.EmptyPlaylist> { loader.parse("#EXTM3U\n".encodeToByteArray()) }
        assertFailsWith<PlaylistLoaderException.EmptyPlaylist> { loader.parse(ByteArray(0)) }
    }
}
