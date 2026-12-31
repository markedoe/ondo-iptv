package com.markedoe.ondo.core.model

import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/**
 * A short text that thousands of a saved document's entries repeat (a title's category, a programme's channel): written
 * as any text, read back as one object for all of them rather than one each, which stayed in a TV's memory.
 */
object SharedText : KSerializer<String> {
    override val descriptor = PrimitiveSerialDescriptor("com.markedoe.ondo.SharedText", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: String) = encoder.encodeString(value)

    override fun deserialize(decoder: Decoder): String = shared(decoder.decodeString())

    /** The last texts read, by hash: two that fall on one place replace each other. Any thread: a lost one is read again. */
    private val recent = arrayOfNulls<String>(1024)

    internal fun shared(text: String): String {
        if (text.length > MAX_LENGTH) return text
        val slot = text.hashCode().let { it xor (it ushr 16) } and (recent.size - 1)
        recent[slot]?.let { if (it == text) return it }
        recent[slot] = text
        return text
    }

    private const val MAX_LENGTH = 64
}
