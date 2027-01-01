package com.markedoe.ondo.core.library

import com.markedoe.ondo.core.TextNormalizer
import java.util.concurrent.atomic.AtomicLong

/**
 * What a catalogue's title is compared by, read from its name once for everything that needs it: the words its versions
 * are grouped by ([FilmVersions.titleKey]), and a number for the words TMDb's titles and the awards find it by
 * ([CatalogueMatcher.key]). Reading a name (its provider's tags taken out, its accents) is the long part of getting a
 * large catalogue ready; the rest compares what was read.
 */
class TitleKeys private constructor(
    /** Each title's [FilmVersions.titleKey], in catalogue order. */
    val films: Array<String>,
    /** Each title's [match], in catalogue order. */
    val matches: LongArray,
) {
    /**
     * Titles read before, by their name's [hash]: a name a refresh did not change is not read again. Numbers and the
     * words read, no name.
     */
    class Known(private val names: LongArray, private val films: Array<String>, private val matches: LongArray) {
        private val table = IntArray(FilmVersions.capacity(names.size))

        init {
            for (row in names.indices) table[slotOf(names[row])] = row + 1
        }

        private fun slotOf(name: Long): Int {
            val mask = table.size - 1
            var slot = FilmVersions.mix((name xor (name ushr 32)).toInt()) and mask
            while (table[slot] != 0 && names[table[slot] - 1] != name) slot = (slot + 1) and mask
            return slot
        }

        internal fun rowOf(name: Long): Int = table[slotOf(name)] - 1
        internal fun film(row: Int): String = films[row]
        internal fun match(row: Int): Long = matches[row]
    }

    companion object {
        /**
         * Changes with any rule that reads a name or groups titles (this file, [CatalogueMatcher], [FilmVersions],
         * [SeriesVersions], [Apostrophes], [TextNormalizer], the year of a title): what an app with other rules kept is not read back.
         * `TitleRulesTest` fails when one of them changes without it.
         */
        const val RULES = 4

        private val readCount = AtomicLong()

        /** How many titles of catalogues were read from their name (the tests: none for an unchanged catalogue). */
        val reads: Long get() = readCount.get()

        /** The keys of [count] titles named [name]; those of [known] are taken from it. */
        fun of(count: Int, known: Known? = null, name: (Int) -> String): TitleKeys {
            val matches = LongArray(count)
            var read = 0L
            val films = Array(count) { row ->
                val title = name(row)
                val before = known?.rowOf(hash(title)) ?: -1
                if (known != null && before >= 0) {
                    matches[row] = known.match(before)
                    known.film(before)
                } else {
                    read++
                    val shown = CatalogueMatcher.displayTitle(title)
                    matches[row] = hash(CatalogueMatcher.keyOfShown(shown))
                    Apostrophes.key(shown)
                }
            }
            readCount.addAndGet(read)
            return TitleKeys(films, matches)
        }

        /** Only the [match] of each of [count] titles. */
        internal fun matches(count: Int, name: (Int) -> String): LongArray = LongArray(count) { match(name(it)) }

        /** The number of a title's [CatalogueMatcher.key]; 0 for a name without a word. */
        internal fun match(name: String): Long = hash(CatalogueMatcher.key(name))

        /**
         * 64 bits of a text, 0 for an empty one: FNV-1a over its characters, then mixed. Two different titles among a
         * million have the same with a chance of about one in 30 million.
         */
        fun hash(text: String): Long {
            if (text.isEmpty()) return 0L
            var h = -0x340d631b7bdddcdbL
            for (c in text) h = (h xor c.code.toLong()) * 0x100000001b3L
            h = h xor (h ushr 33)
            h *= -0xae502812aa7333L
            h = h xor (h ushr 33)
            h *= -0x3b314601e57a13adL
            h = h xor (h ushr 33)
            return if (h == 0L) 1L else h
        }
    }
}
