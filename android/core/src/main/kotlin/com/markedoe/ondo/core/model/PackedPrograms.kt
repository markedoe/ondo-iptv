package com.markedoe.ondo.core.model

import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.Buffer
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/**
 * A channel's programmes in a few arrays, each made an [EpgProgram] when it is asked for. A provider's guide holds more than
 * a hundred thousand of them, several objects each: on a TV they were a third of what the app keeps in memory, gone through at
 * each garbage collection though a screen shows a few dozen. A list like any other, never changed; its times are read without
 * making a programme ([startOf], [endOf]).
 */
class PackedPrograms private constructor(
    private val channelId: String,
    private val starts: LongArray,
    private val ends: LongArray,
    /** Where each programme's texts begin in [texts] after [base], and where the last one's end. */
    private val offsets: IntArray,
    /**
     * For each of a programme's texts, in the order of [textsOf]: its length plus one (0: none), then its UTF-8 bytes. An array
     * of this list's own, or a part of a file ([onDisk]). Read by position: several threads may.
     */
    private val texts: ByteBuffer,
    private val base: Int = 0,
) : AbstractList<EpgProgram>(), RandomAccess {
    override val size: Int get() = starts.size

    /** The last one made: what a channel shows now is asked for again and again. */
    @Volatile private var last: Made? = null

    private class Made(val index: Int, val program: EpgProgram)

    fun startOf(index: Int): Long = starts[index]
    fun endOf(index: Int): Long = ends[index]

    override fun get(index: Int): EpgProgram {
        if (index !in starts.indices) throw IndexOutOfBoundsException("$index of $size")
        last?.let { if (it.index == index) return it.program }
        val bytes = texts.duplicate()
        // By its parent: ByteBuffer has a `position` of its own only on recent versions of Android.
        val cursor: Buffer = bytes
        var at = base + offsets[index]
        fun text(): String? {
            var length = 0
            var shift = 0
            while (true) {
                val byte = bytes.get(at++).toInt()
                length = length or ((byte and 0x7F) shl shift)
                if (byte >= 0) break
                shift += 7
            }
            if (length == 0) return null
            val text = ByteArray(length - 1)
            cursor.position(at)
            bytes.get(text)
            at += text.size
            return String(text, Charsets.UTF_8)
        }
        return EpgProgram(
            channelId, starts[index], ends[index], title = text().orEmpty(), description = text(), subtitle = text(), category = text(),
            iconUrl = text(), episode = text(), rating = text(),
        ).also { last = Made(index, it) }
    }

    /** Whether its texts are in the app's memory, not in a file ([onDisk]). */
    val inMemory: Boolean get() = texts.hasArray()
    private val textBytes: Int get() = offsets[size]

    /** Packs programmes one by one as they are read; [build] gives them sorted by start, those of one start in their order. */
    class Builder(private val channelId: String) {
        private var count = 0
        private var starts = LongArray(8)
        private var ends = LongArray(8)
        private var offsets = IntArray(9)
        private var texts = ByteArray(512)
        private var used = 0
        private var sorted = true

        fun add(program: EpgProgram) {
            if (count == starts.size) {
                starts = starts.copyOf(count * 2)
                ends = ends.copyOf(count * 2)
                offsets = offsets.copyOf(count * 2 + 1)
            }
            if (count > 0 && program.start < starts[count - 1]) sorted = false
            starts[count] = program.start
            ends[count] = program.end
            for (text in textsOf(program)) write(text)
            count++
            offsets[count] = used
        }

        private fun write(text: String?) {
            val bytes = text?.encodeToByteArray()
            var length = if (bytes == null) 0 else bytes.size + 1
            val needed = used + 5 + (bytes?.size ?: 0)
            if (needed > texts.size) texts = texts.copyOf(maxOf(needed, texts.size + texts.size / 2))
            while (length > 0x7F) {
                texts[used++] = ((length and 0x7F) or 0x80).toByte()
                length = length ushr 7
            }
            texts[used++] = length.toByte()
            if (bytes != null) {
                bytes.copyInto(texts, used)
                used += bytes.size
            }
        }

        fun build(): PackedPrograms {
            if (sorted) return PackedPrograms(channelId, starts.copyOf(count), ends.copyOf(count), offsets.copyOf(count + 1), ByteBuffer.wrap(texts.copyOf(used)))
            val order = (0 until count).sortedBy { starts[it] }
            val sortedOffsets = IntArray(count + 1)
            val sortedTexts = ByteArray(used)
            var at = 0
            for ((place, index) in order.withIndex()) {
                texts.copyInto(sortedTexts, at, offsets[index], offsets[index + 1])
                at += offsets[index + 1] - offsets[index]
                sortedOffsets[place + 1] = at
            }
            return PackedPrograms(channelId, LongArray(count) { starts[order[it]] }, LongArray(count) { ends[order[it]] }, sortedOffsets, ByteBuffer.wrap(sortedTexts))
        }
    }

    companion object {
        private fun textsOf(program: EpgProgram): Array<String?> =
            arrayOf(program.title, program.description, program.subtitle, program.category, program.iconUrl, program.episode, program.rating)

        /**
         * [programs] packed, in their order; as they are when they are already, or cannot be (of several channels, or not
         * sorted by start: this list says neither).
         */
        fun of(programs: List<EpgProgram>): List<EpgProgram> {
            if (programs is PackedPrograms || programs.isEmpty()) return programs
            val channelId = programs.first().channelId
            val builder = Builder(channelId)
            var before = Long.MIN_VALUE
            for (program in programs) {
                if (program.channelId != channelId || program.start < before) return programs
                before = program.start
                builder.add(program)
            }
            return builder.build()
        }

        /**
         * [programs] with their texts, nearly all of what a guide weighs, in a file of [folder] read through a map of it: the
         * system keeps in memory the parts in use, apart from the app's own, and takes them back when it needs to. The file has
         * no name any more once it is mapped: nothing else writes, shortens or reads it, it goes with the last list that uses
         * it, and no start ever finds one. As they are when it cannot be written (a full disk).
         */
        fun onDisk(programs: Map<String, List<EpgProgram>>, folder: File): Map<String, List<EpgProgram>> {
            val moved = programs.values.filterIsInstance<PackedPrograms>().filter { it.inMemory }
            val bytes = moved.sumOf { it.textBytes.toLong() }
            if (bytes == 0L || bytes > Int.MAX_VALUE) return programs
            val map = try {
                folder.mkdirs()
                val file = File.createTempFile("guide-", ".texts", folder)
                try {
                    file.outputStream().buffered(1 shl 16).use { out -> for (list in moved) out.write(list.texts.array(), list.base, list.textBytes) }
                    FileInputStream(file).use { it.channel.map(FileChannel.MapMode.READ_ONLY, 0, bytes) }
                } finally {
                    file.delete()
                }
            } catch (_: IOException) {
                return programs
            }
            var at = 0
            return programs.mapValues { (_, list) ->
                if (list !is PackedPrograms || !list.inMemory) return@mapValues list
                PackedPrograms(list.channelId, list.starts, list.ends, list.offsets, map, at).also { at += list.textBytes }
            }
        }
    }
}

/**
 * The guide's programmes by channel, written as any map of lists (the documents of every version of the app read alike) and
 * packed channel by channel as they are read: the whole guide is never in memory as objects.
 */
internal object ProgramsSerializer : KSerializer<Map<String, List<EpgProgram>>> {
    private val lists = ListSerializer(EpgProgram.serializer())
    private val plain = MapSerializer(String.serializer(), lists)
    override val descriptor: SerialDescriptor = plain.descriptor

    override fun serialize(encoder: Encoder, value: Map<String, List<EpgProgram>>) = plain.serialize(encoder, value)

    override fun deserialize(decoder: Decoder): Map<String, List<EpgProgram>> = MapSerializer(String.serializer(), Packing).deserialize(decoder)

    private object Packing : KSerializer<List<EpgProgram>> {
        override val descriptor: SerialDescriptor = lists.descriptor
        override fun serialize(encoder: Encoder, value: List<EpgProgram>) = lists.serialize(encoder, value)
        override fun deserialize(decoder: Decoder): List<EpgProgram> = PackedPrograms.of(lists.deserialize(decoder))
    }
}
