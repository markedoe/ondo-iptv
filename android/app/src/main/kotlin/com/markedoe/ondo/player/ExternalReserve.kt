package com.markedoe.ondo.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Environment
import androidx.core.content.ContextCompat
import com.markedoe.ondo.core.playback.ReadAheadRules
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** Where the reserve goes on once the memory is full, when the viewer asked for it; called by the card's own thread only. */
internal interface ReserveCard {
    /** A new file on the card; null without a card. [ejected] is called, from any thread, when the card is about to go. */
    fun open(ejected: () -> Unit): CardFile?
}

internal interface CardFile {
    /** What it may take, 0 when the card has too little left. */
    val room: Long

    @Throws(IOException::class)
    fun write(at: Long, bytes: ByteArray, count: Int)

    /** All of [count] bytes, or an error. */
    @Throws(IOException::class)
    fun read(at: Long, into: ByteArray, count: Int)

    /** Whether a write that failed did for lack of room. */
    fun isFull(): Boolean

    /** The file is closed and erased; from any thread, during a call too, which then fails. */
    fun close()
}

/** What the device has for the reserve outside its own storage. */
enum class CardStorage { NONE, NO_ROOM, READY }

/**
 * A microSD card, or another storage that can be taken out of the device: never the device's own, nor a card set up as a
 * part of it. Android says no more of what it is: a USB drive it lists among the app's folders is taken too.
 *
 * The file keeps its name while it is open: unlike the device's own storage, a card (FAT32, exFAT) has nothing to give
 * back the room of a nameless one after the app or the power went. One left that way is erased at the next use ([sweep]).
 */
internal class ExternalReserve(private val context: Context) : ReserveCard {
    override fun open(ejected: () -> Unit): CardFile? {
        sweep(context)
        val cache = folders(context).let { all -> all.firstOrNull { ReadAheadRules.cardBytes(it.usableSpace) > 0 } ?: all.firstOrNull() } ?: return null
        val folder = cache.resolve(FOLDER).apply { mkdirs() }
        val path = folder.resolve("film-${System.nanoTime()}")
        LIVE += path.path
        var file: NamedFile? = null
        return try {
            NamedFile(path, ReadAheadRules.cardBytes(cache.usableSpace)).also {
                file = it
                it.watch(context, cache, ejected)
            }
        } catch (error: Throwable) {
            file?.close()
            path.delete()
            LIVE -= path.path
            throw error
        }
    }

    private class NamedFile(private val path: File, override val room: Long) : CardFile {
        private val file = RandomAccessFile(path, "rw")
        private val closed = AtomicBoolean()

        @Volatile private var unwatch: () -> Unit = {}

        fun watch(context: Context, cache: File, ejected: () -> Unit) {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    val volume = intent.data?.path ?: return
                    if (!cache.path.startsWith("$volume/")) return
                    ejected()
                    // Android ends the apps that keep a file open on a card that goes; closing may wait for the card.
                    thread(name = "Ondo:CardGone", isDaemon = true) { close() }
                }
            }
            val goes = IntentFilter().apply {
                listOf(Intent.ACTION_MEDIA_EJECT, Intent.ACTION_MEDIA_UNMOUNTED, Intent.ACTION_MEDIA_REMOVED, Intent.ACTION_MEDIA_BAD_REMOVAL).forEach(::addAction)
                addDataScheme("file")
            }
            ContextCompat.registerReceiver(context, receiver, goes, ContextCompat.RECEIVER_NOT_EXPORTED)
            unwatch = { runCatching { context.unregisterReceiver(receiver) } }
            if (!isOurs(cache)) throw IOException("The card went")
        }

        override fun write(at: Long, bytes: ByteArray, count: Int) {
            file.seek(at)
            file.write(bytes, 0, count)
        }

        override fun read(at: Long, into: ByteArray, count: Int) {
            file.seek(at)
            file.readFully(into, 0, count)
        }

        override fun isFull() = path.parentFile.let { it != null && isOurs(it) && it.usableSpace < ReservePiece.SIZE }

        override fun close() {
            if (closed.getAndSet(true)) return
            unwatch()
            runCatching(file::close)
            runCatching(path::delete)
            LIVE -= path.path
        }
    }

    companion object {
        const val FOLDER = "read-ahead"

        /** The files open now: another screen of the app may have one. */
        private val LIVE: MutableSet<String> = Collections.synchronizedSet(HashSet())

        /** The app's cache folders on a storage of this kind. Never on the screen's thread: Android may make them. */
        private fun folders(context: Context): List<File> = runCatching { context.externalCacheDirs.filterNotNull().filter(::isOurs) }.getOrDefault(emptyList())

        /** Mounted, removable, and not the emulated storage, which is the device's own, a card set up as a part of it included. */
        private fun isOurs(folder: File): Boolean = runCatching {
            Environment.getExternalStorageState(folder) == Environment.MEDIA_MOUNTED &&
                Environment.isExternalStorageRemovable(folder) && !Environment.isExternalStorageEmulated(folder)
        }.getOrDefault(false)

        /** Never on the screen's thread. */
        fun storage(context: Context): CardStorage {
            val all = folders(context)
            return when {
                all.isEmpty() -> CardStorage.NONE
                all.none { ReadAheadRules.cardBytes(it.usableSpace) > 0 } -> CardStorage.NO_ROOM
                else -> CardStorage.READY
            }
        }

        /** Erases what an app stopped in the middle of a film left. Never on the screen's thread. */
        fun sweep(context: Context) {
            for (folder in folders(context)) {
                folder.resolve(FOLDER).listFiles()?.filter { it.path !in LIVE }?.forEach { runCatching(it::delete) }
            }
        }
    }
}
