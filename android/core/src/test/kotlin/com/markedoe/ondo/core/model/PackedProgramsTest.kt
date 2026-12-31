package com.markedoe.ondo.core.model

import com.markedoe.ondo.core.HangGuard
import com.markedoe.ondo.core.epg.EpgIndex
import com.markedoe.ondo.core.epg.XmltvParser
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.junit.Rule

/** A guide's programmes packed say what they said as objects, wherever they come from. */
class PackedProgramsTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    private val hour = 3_600_000L
    private val texts = listOf("Evening News", "", "Journal du soir à 20 h", "أخبار المساء", "晚间新闻", "Night 🌙", "x".repeat(127), "y".repeat(128), "é".repeat(9_000))

    private fun programs(channel: String, count: Int, random: Random): List<EpgProgram> {
        fun text() = texts[random.nextInt(texts.size)].takeIf { random.nextInt(3) > 0 }
        // Overlaps, gaps, and several at one start.
        return List(count) {
            val start = random.nextLong(200) * hour / 4
            EpgProgram(channel, start, start + (1 + random.nextLong(12)) * hour / 4, text().orEmpty(), text(), text(), text(), text(), text(), text())
        }.sortedBy { it.start }
    }

    @Test
    fun aPackedListIsTheListItWasMadeOf() {
        val random = Random(3)
        for (count in listOf(1, 7, 8, 9, 200)) {
            val list = programs("news.example", count, random)
            val packed = PackedPrograms.of(list)
            assertIs<PackedPrograms>(packed)
            assertEquals(list, packed)
            assertEquals(list.reversed(), packed.reversed())
            assertEquals(packed, list)
            assertEquals(list.hashCode(), packed.hashCode())
            assertFailsWith<IndexOutOfBoundsException> { packed[count] }
            assertFailsWith<IndexOutOfBoundsException> { packed[-1] }
            assertSame(packed, PackedPrograms.of(packed))
            // Read out of order: sorted by start, those of one start in the order they came.
            val shuffled = list.shuffled(random)
            assertEquals(shuffled.sortedBy { it.start }, PackedPrograms.Builder("news.example").also { shuffled.forEach(it::add) }.build())
        }
        // What it cannot say stays as it is.
        val two = programs("a", 3, random) + programs("b", 3, random)
        assertSame(two, PackedPrograms.of(two))
    }

    @Test
    fun theIndexAnswersAsWithObjects() {
        val random = Random(5)
        val lists = (0 until 20).associate { "c$it.example" to programs("c$it.example", 1 + random.nextInt(60), random) }
        val plain = EpgIndex(EpgData(programs = lists))
        val packed = EpgIndex(EpgData(programs = lists.mapValues { PackedPrograms.of(it.value) }))
        val window = TimeWindow(10 * hour, 30 * hour)
        for (id in lists.keys) {
            val channel = Channel(id, id, categoryId = "news", streamUrl = "http://example.com/$id.ts", epgId = id)
            assertEquals(plain.programs(channel, window), packed.programs(channel, window))
            for (step in -2L..220L) {
                val now = step * hour / 4 + 1
                assertEquals(plain.current(channel, now), packed.current(channel, now))
                assertEquals(plain.upcoming(channel, now, 4), packed.upcoming(channel, now, 4))
            }
        }
        assertEquals(plain.searchPrograms("news", window), packed.searchPrograms("news", window))
        assertEquals(plain.data.programCount, packed.data.programCount)
    }

    /** The document kept on the device is the one of the versions before, both ways: an update loses no guide. */
    @Test
    fun theDocumentIsTheOneOfTheVersionsBefore() {
        val json = Json { encodeDefaults = false }
        val before = MapSerializer(String.serializer(), ListSerializer(EpgProgram.serializer()))
        val lists = mapOf("news.example" to programs("news.example", 50, Random(8)), "none.example" to emptyList())
        val written = """{"programs":${json.encodeToString(before, lists)},"fetchedAt":12}"""
        val read = json.decodeFromString(EpgData.serializer(), written)
        assertEquals(EpgData(programs = lists, fetchedAt = 12), read)
        assertIs<PackedPrograms>(read.programs.getValue("news.example"))
        assertEquals(written, json.encodeToString(EpgData.serializer(), read))
    }

    /** Whatever a guide comes from (read, merged, pruned), no list of programme objects stays. */
    @Test
    fun noListOfObjectsStays() {
        fun guide(first: Int) = XmltvParser().parseGuide(
            buildString {
                append("<tv>")
                for (i in listOf(3, 1, 2)) append("""<programme channel="news.example" start="202501010${first + i}0000 +0000" stop="202501010${first + i}3000 +0000"><title>Show $i</title></programme>""")
                append("</tv>")
            }.encodeToByteArray(),
        )
        val merged = guide(0).merged(guide(4))
        for (data in listOf(guide(0), merged, merged.pruned(merged.allPrograms[1].end))) {
            for (list in data.programs.values) assertIs<PackedPrograms>(list)
            assertEquals(data.allPrograms.sortedBy { it.start }, data.allPrograms)
        }
        assertEquals(6, merged.programCount)
        assertEquals(5, merged.pruned(merged.allPrograms[1].end).programCount)
    }

    /** The texts in a file say the same, which nothing on the device can change under them; a disk that refuses changes nothing. */
    @Test
    fun theTextsInAFileSayTheSame() {
        val folder = Files.createTempDirectory("guide").toFile()
        try {
            val random = Random(11)
            val lists = (0 until 30).associate { "c$it.example" to programs("c$it.example", random.nextInt(80), random) }
            val data = EpgData(programs = lists.mapValues { PackedPrograms.of(it.value) }, fetchedAt = 5)
            val moved = data.onDisk(folder)
            assertEquals(emptyList(), folder.list().orEmpty().toList(), "no file left behind")
            System.gc()
            assertEquals(lists, moved.programs)
            assertEquals(5, moved.fetchedAt)
            assertSame(moved.programs, moved.onDisk(folder).programs, "moved once")
            // Programmes fetched for one channel join it.
            val more = moved.merged(EpgData(programs = mapOf("new.example" to PackedPrograms.of(programs("new.example", 5, random)))))
            val again = more.onDisk(folder)
            assertEquals(more.programs, again.programs)
            // From several threads at once.
            val all = moved.programs.values.toList()
            val expected = lists.values.toList()
            val right = AtomicInteger()
            List(8) {
                thread {
                    if ((0 until 50).all { all.indices.all { list -> all[list].indices.reversed().all { i -> all[list][i] == expected[list][i] } } }) right.incrementAndGet()
                }
            }.forEach { it.join() }
            assertEquals(8, right.get())

            val notAFolder = File(folder, "file").apply { writeText("x") }
            assertSame(data.programs, data.onDisk(notAFolder).programs)
        } finally {
            folder.deleteRecursively()
        }
    }
}
