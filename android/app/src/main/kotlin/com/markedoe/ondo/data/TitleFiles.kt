package com.markedoe.ondo.data

import android.os.Build
import com.markedoe.ondo.core.library.FilmVersions
import com.markedoe.ondo.core.library.TitleKeys
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

/**
 * What reading a catalogue's titles found, kept between two starts of the app next to the saved catalogue: reading them is
 * the long part of getting a large one ready (Home's rows wait for it). Two files for its movies, two for its series, for the
 * catalogue read last:
 *
 * - `titles-<kind>.bin`: each title's group of versions and the number the awards and TMDb's titles find it by, numbers
 *   only. Read back for the very same titles in the same order ([digest]): nothing is read from a name then.
 * - `titles-<kind>-keys.bin`: the words each title is grouped by, under a number of its name. After a refresh, only the
 *   names not in it are read ([TitleKeys.Known]).
 *
 * Kept from one version of the app to the next: only other rules ([TitleKeys.RULES]) or another version of Android, whose
 * character tables the words depend on, make them of no use. A file cut short or damaged is as none.
 */
class TitleFiles(private val folder: File, private val system: Int = Build.VERSION.SDK_INT) {
    enum class Kind(internal val file: String) { MOVIES("titles-movies"), SERIES("titles-series") }

    /** A catalogue's groups ([FilmVersions.groups]) and its titles' numbers ([TitleKeys.matches]). */
    class Found(val groups: IntArray, val matches: LongArray)

    private val lock = Any()

    /** One more each time the files are deleted: what was read before that is not written after it. */
    private var deletions = 0

    /** To give to [write]: the files as they are now. */
    fun ticket(): Int = synchronized(lock) { deletions }

    /** What was found for exactly the [count] titles of this [digest], or null. */
    fun read(kind: Kind, count: Int, digest: Long): Found? = reading(kind.file) { input ->
        if (input.readInt() != FilmVersions.LATEST_YEAR || input.readInt() != count || input.readLong() != digest) return@reading null
        var sum = 0L
        val groups = IntArray(count) { input.readInt().also { sum = sum * 31 + it } }
        val matches = LongArray(count) { input.readLong().also { sum = sum * 31 + it } }
        // The end of the file as it was written: one cut short, or mixed with another, is not read.
        if (input.readLong() != sum) null else Found(groups, matches)
    }

    /** The titles read for the catalogue before, whatever it was; null without any. */
    fun known(kind: Kind): TitleKeys.Known? = reading(kind.file + KEYS) { input ->
        val count = input.readInt()
        // No more rows than the file can hold (18 bytes each at least): a damaged count asks for no memory.
        if (count <= 0 || count > File(folder, kind.file + KEYS + EXTENSION).length() / 18) return@reading null
        var sum = 0L
        val names = LongArray(count)
        val matches = LongArray(count)
        val films = Array(count) { row ->
            names[row] = input.readLong()
            matches[row] = input.readLong()
            input.readUTF().also { sum = (sum * 31 + names[row]) * 31 + matches[row] + it.hashCode() }
        }
        if (input.readLong() != sum) null else TitleKeys.Known(names, films, matches)
    }

    /**
     * Keeps [groups] and what was read of the titles ([keys], [name] each one's). A failed write (disk full) keeps nothing;
     * neither does one whose [ticket] is from before the files were deleted.
     */
    fun write(kind: Kind, digest: Long, groups: IntArray, keys: TitleKeys, ticket: Int, name: (Int) -> String) {
        writing(kind.file, ticket) { output ->
            output.writeInt(FilmVersions.LATEST_YEAR)
            output.writeInt(groups.size)
            output.writeLong(digest)
            var sum = 0L
            for (group in groups) {
                output.writeInt(group)
                sum = sum * 31 + group
            }
            for (match in keys.matches) {
                output.writeLong(match)
                sum = sum * 31 + match
            }
            output.writeLong(sum)
        }
        // The one of the versions before.
        File(folder, "film-groups.bin").delete()
        writing(kind.file + KEYS, ticket) { output ->
            output.writeInt(groups.size)
            var sum = 0L
            for (row in groups.indices) {
                val hash = TitleKeys.hash(name(row))
                output.writeLong(hash)
                output.writeLong(keys.matches[row])
                output.writeUTF(keys.films[row])
                sum = (sum * 31 + hash) * 31 + keys.matches[row] + keys.films[row].hashCode()
            }
            output.writeLong(sum)
        }
    }

    /** Deletes them: their playlist is. */
    fun delete() = synchronized(lock) {
        deletions++
        for (kind in Kind.entries) for (part in listOf("", KEYS)) File(folder, kind.file + part + EXTENSION).delete()
        Unit
    }

    private fun <T> reading(file: String, block: (DataInputStream) -> T?): T? {
        val source = File(folder, file + EXTENSION)
        if (!source.isFile) return null
        return try {
            DataInputStream(source.inputStream().buffered(BUFFER)).use { input ->
                if (input.readInt() != MAGIC || input.readInt() != TitleKeys.RULES || input.readInt() != system) null else block(input)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun writing(file: String, ticket: Int, block: (DataOutputStream) -> Unit) {
        // Never a folder of its own: without the app's folder (storage cleared, a test's folder gone), nothing is kept.
        if (!folder.isDirectory) return
        val target = File(folder, file + EXTENSION)
        val temporary = File(folder, "$file$EXTENSION.tmp")
        try {
            DataOutputStream(temporary.outputStream().buffered(BUFFER)).use { output ->
                output.writeInt(MAGIC)
                output.writeInt(TitleKeys.RULES)
                output.writeInt(system)
                block(output)
            }
            synchronized(lock) {
                if (ticket != deletions) {
                    temporary.delete()
                } else if (!temporary.renameTo(target)) {
                    target.delete()
                    temporary.renameTo(target)
                }
            }
        } catch (_: Exception) {
            temporary.delete()
        }
    }

    companion object {
        private const val MAGIC = 0x4F54_4C31 // "OTL1"
        private const val KEYS = "-keys"
        private const val EXTENSION = ".bin"
        private const val BUFFER = 64 * 1024

        /**
         * 64 bits of what the grouping reads of each title, in the catalogue's order: another title, name, year or id is
         * another digest. Each field goes in after the ones before (never a sum of hash codes, where two changes can cancel
         * out), and no text is copied: it is worked out at every start.
         */
        inline fun digest(count: Int, fields: Digest.(Int) -> Unit): Long = Digest().also { digest -> repeat(count) { digest.fields(it) } }.value()
    }

    /** [digest]'s running value: FNV-1a over 64 bits, mixed at the end. */
    class Digest {
        private var hash = -0x340d631b7bdddcdbL

        fun number(value: Int?) {
            hash = (hash xor (value ?: -1).toLong()) * PRIME
            hash = hash xor (hash ushr 32)
        }

        fun text(value: String) {
            number(value.length)
            var h = hash
            for (c in value) h = (h xor c.code.toLong()) * PRIME
            hash = h xor (h ushr 32)
        }

        fun value(): Long {
            var h = hash
            h = (h xor (h ushr 33)) * -0xae502812aa7333L
            return h xor (h ushr 33)
        }

        private companion object {
            const val PRIME = 0x100000001b3L
        }
    }
}
