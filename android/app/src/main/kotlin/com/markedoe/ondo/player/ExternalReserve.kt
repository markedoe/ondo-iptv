package com.markedoe.ondo.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import androidx.core.content.ContextCompat
import com.markedoe.ondo.core.playback.ReadAheadRules
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.Collections
import kotlin.concurrent.thread

/** Where the reserve goes on once the memory is full, when the viewer asked for it; called by the card's own thread only. */
internal interface ReserveCard {
    /** A new file on the card; null without the card. [ejected] is called, from any thread, when the card is about to go. */
    @Throws(IOException::class)
    fun open(ejected: () -> Unit): CardFile?
}

/** The card went while it was opened. */
internal class CardGoneException : IOException()

internal interface CardFile {
    /** What it may take, 0 when the card has too little left. */
    val room: Long

    @Throws(IOException::class)
    fun write(at: Long, bytes: ByteArray, count: Int)

    /** All of [count] bytes, or an error. */
    @Throws(IOException::class)
    fun read(at: Long, into: ByteArray, count: Int)

    /** After an error: the card went, it is full, or null, it fails. */
    fun whyItFails(): ReadAhead.CardLoss?

    /** The file is closed and erased: at once, or as the call in progress ends, which is not waited for. From any thread. */
    fun close()
}

/** The storage for the reserve, as Settings shows it: the one chosen, or the one that would be. */
data class CardStorage(
    val state: State,
    /** What Android knows it by: kept with the settings, never shown nor sent. */
    val id: String? = null,
    /** Its name in Android's own words; shown, never sent. */
    val name: String? = null,
    /** Null when Android does not say. */
    val freeBytes: Long? = null,
) {
    /** None plugged in, the chosen one not there, too little room left on it, or ready. */
    enum class State { NONE, GONE, NO_ROOM, READY }
}

/**
 * A file closed from another thread than the one that uses it: while a call is in progress the closing is left to its end.
 * Otherwise the number of the descriptor could serve another file of the app before the call reaches the system. Nobody
 * waits: a call held by a card that does not answer holds the file all the same, closed or not.
 */
internal class CalledFile(private val shut: () -> Unit) {
    private var busy = false
    private var closed = false

    fun <T> use(call: () -> T): T {
        synchronized(this) {
            if (closed) throw IOException("Closed")
            busy = true
        }
        try {
            return call()
        } finally {
            val last = synchronized(this) {
                busy = false
                closed
            }
            if (last) shut()
        }
    }

    /** False when it was closed already. */
    fun close(): Boolean {
        val now = synchronized(this) {
            if (closed) return false
            closed = true
            !busy
        }
        if (now) shut()
        return true
    }
}

/**
 * The storage the viewer chose ([storageId]), a microSD card or a USB drive, and no other: never the device's own, nor a card
 * set up as a part of it. Android has no public way to tell a card from a drive; Settings shows its name for both.
 *
 * The file keeps its name while it is open: unlike the device's own storage, a card (FAT32, exFAT) has nothing to give
 * back the room of a nameless one after the app or the power went. One left that way is erased at the next use ([sweep]).
 */
internal class ExternalReserve(private val context: Context, private val storageId: String) : ReserveCard {
    override fun open(ejected: () -> Unit): CardFile? {
        sweep(context)
        val cache = folders(context).firstOrNull { it.first == storageId }?.second ?: return null
        val folder = cache.resolve(FOLDER)
        val path = folder.resolve("film-${System.nanoTime()}")
        LIVE += path.name
        var file: NamedFile? = null
        return try {
            folder.mkdirs()
            NamedFile(path, cache, ReadAheadRules.cardBytes(free(cache) ?: 0)).also {
                file = it
                it.watch(context, ejected)
            }
        } catch (error: Throwable) {
            file?.close()
            path.delete()
            LIVE -= path.name
            throw if (isOurs(cache)) error else CardGoneException()
        }
    }

    private class NamedFile(private val path: File, private val cache: File, override val room: Long) : CardFile {
        private val file = RandomAccessFile(path, "rw")
        private val called = CalledFile {
            runCatching(file::close)
            runCatching(path::delete)
            LIVE -= path.name
        }

        @Volatile private var unwatch: () -> Unit = {}

        fun watch(context: Context, ejected: () -> Unit) {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    val volume = intent.data?.path ?: return
                    if (!cache.path.startsWith("$volume/")) return
                    // Android tells of the same card several times in a row, and closing takes a moment.
                    unwatch()
                    ejected()
                    // Android ends the apps that keep a file open on a card that goes; closing may wait for the card.
                    thread(name = "Ondo:CardGone", isDaemon = true) { close() }
                }
            }
            val goes = IntentFilter().apply {
                listOf(Intent.ACTION_MEDIA_EJECT, Intent.ACTION_MEDIA_UNMOUNTED, Intent.ACTION_MEDIA_REMOVED, Intent.ACTION_MEDIA_BAD_REMOVAL).forEach(::addAction)
                addDataScheme("file")
            }
            unwatch = { runCatching { context.unregisterReceiver(receiver) } }
            ContextCompat.registerReceiver(context, receiver, goes, ContextCompat.RECEIVER_NOT_EXPORTED)
            if (!isOurs(cache)) throw CardGoneException()
        }

        override fun write(at: Long, bytes: ByteArray, count: Int) = called.use {
            file.seek(at)
            file.write(bytes, 0, count)
        }

        override fun read(at: Long, into: ByteArray, count: Int) = called.use {
            file.seek(at)
            file.readFully(into, 0, count)
        }

        override fun whyItFails() = when {
            !isOurs(cache) -> ReadAhead.CardLoss.EJECTED
            (free(cache) ?: Long.MAX_VALUE) < ReservePiece.SIZE -> ReadAhead.CardLoss.FULL
            else -> null
        }

        override fun close() {
            called.close()
            // Each time: the card may go, and close it, while [watch] is still under way.
            unwatch()
        }
    }

    // All below: never on the screen's thread.
    companion object {
        const val FOLDER = "read-ahead"

        /** The names of the files open now: another screen of the app may have one. Not their paths: Android may give two for one storage. */
        private val LIVE: MutableSet<String> = Collections.synchronizedSet(HashSet())

        /** The app's cache folders on a storage of this kind, each with what its storage is known by. Android makes the folders. */
        private fun folders(context: Context): List<Pair<String, File>> = runCatching {
            val manager = context.getSystemService(StorageManager::class.java)
            context.externalCacheDirs.filterNotNull().filter(::isOurs).map { id(manager.getStorageVolume(it), it.path.substringBefore("/Android/")) to it }
        }.getOrDefault(emptyList())

        /** The same storages, without a folder made on any: where each begins. */
        private fun volumes(context: Context): List<Pair<StorageVolume, File>> = runCatching {
            context.getSystemService(StorageManager::class.java).storageVolumes
                .filter { it.state == Environment.MEDIA_MOUNTED && it.isRemovable && !it.isEmulated }
                .mapNotNull { volume ->
                    val root = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) volume.directory else volume.uuid?.let { File("/storage", it) }
                    // One Android keeps from apps is listed all the same, under the system's own folder.
                    root?.takeIf { it.exists() && !it.path.startsWith("/mnt/media_rw/") }?.let { volume to it }
                }
        }.getOrDefault(emptyList())

        private fun id(volume: StorageVolume?, root: String): String = volume?.uuid ?: root

        /** Mounted, removable, and not the emulated storage, which is the device's own, a card set up as a part of it included. */
        private fun isOurs(folder: File): Boolean = runCatching {
            Environment.getExternalStorageState(folder) == Environment.MEDIA_MOUNTED &&
                Environment.isExternalStorageRemovable(folder) && !Environment.isExternalStorageEmulated(folder)
        }.getOrDefault(false)

        private fun free(folder: File): Long? = runCatching { StatFs(folder.path).availableBytes }.getOrNull()

        /** The storage [chosen]; or, with none, the one a viewer who turns the setting on would use, on which nothing is made. */
        fun storage(context: Context, chosen: String?): CardStorage {
            val found = if (chosen != null) {
                val folder = folders(context).firstOrNull { it.first == chosen }?.second ?: return CardStorage(CardStorage.State.GONE)
                listOf(described(context, context.getSystemService(StorageManager::class.java).getStorageVolume(folder), chosen, free(folder)))
            } else {
                volumes(context).map { (volume, root) -> described(context, volume, id(volume, root.path), free(root)) }
            }
            return found.firstOrNull { it.state == CardStorage.State.READY } ?: found.firstOrNull() ?: CardStorage(CardStorage.State.NONE)
        }

        private fun described(context: Context, volume: StorageVolume?, id: String, free: Long?) = CardStorage(
            if (free != null && ReadAheadRules.cardBytes(free) == 0L) CardStorage.State.NO_ROOM else CardStorage.State.READY,
            id, volume?.getDescription(context), free,
        )

        /** Erases what an app stopped in the middle of a film left, and makes nothing. */
        fun sweep(context: Context) {
            for ((_, root) in volumes(context)) {
                root.resolve("Android/data/${context.packageName}/cache/$FOLDER").listFiles()?.filter { it.name !in LIVE }?.forEach { runCatching(it::delete) }
            }
        }
    }
}
