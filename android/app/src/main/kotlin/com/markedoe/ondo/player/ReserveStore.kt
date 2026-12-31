package com.markedoe.ondo.player

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.SharedMemory
import android.os.SystemClock
import androidx.annotation.RequiresApi
import com.markedoe.ondo.core.playback.ReadAheadRules
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/** A piece of the reserve, [SIZE] bytes at most: written by one thread while another reads what is already there. */
internal abstract class ReservePiece {
    @Throws(IOException::class)
    abstract fun write(at: Int, bytes: ByteArray, count: Int)

    @Throws(IOException::class)
    abstract fun read(at: Int, into: ByteArray, offset: Int, count: Int)

    /** Gives its room back; a call still under way ends first, a later one fails. */
    abstract fun release()

    open val onDisk: Boolean get() = false

    companion object {
        const val SIZE = 2 * 1024 * 1024
    }
}

/** Where the pieces of the reserve come from; asked by its own thread only. */
internal interface ReserveStore {
    /** The memory for a film that opens now; 0: none. */
    fun memoryBytes(): Long

    /** Whether the device still has memory for one more piece. */
    fun mayGrow(): Boolean

    fun memoryPiece(): ReservePiece?

    /** The room on disk now; 0: the disk is left alone. */
    fun diskBytes(): Long

    /** The disk's file opens, with nothing in it. */
    @Throws(IOException::class)
    fun openDisk(): Disk

    interface Disk {
        fun piece(slot: Int): ReservePiece

        fun close()
    }
}

/** The device's memory outside the app's own (`SharedMemory`, Android 8.1 and later), and a file of the cache folder. */
internal class DeviceReserve(private val context: Context, private val folder: File = context.cacheDir.resolve(FOLDER)) : ReserveStore {
    private var growsAt = 0L
    private var grows = true

    private fun memory(): ActivityManager.MemoryInfo? =
        context.getSystemService(ActivityManager::class.java)?.let { manager -> ActivityManager.MemoryInfo().also(manager::getMemoryInfo) }

    override fun memoryBytes(): Long {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) return 0
        val now = memory()?.takeUnless { it.lowMemory } ?: return 0
        return ReadAheadRules.memoryBytes(now.availMem, now.threshold)
    }

    override fun mayGrow(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now >= growsAt) {
            growsAt = now + ASKED_EVERY_MS
            grows = memory()?.let { !it.lowMemory && ReadAheadRules.mayGrow(it.availMem, it.threshold) } ?: false
        }
        return grows
    }

    override fun memoryPiece(): ReservePiece? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) return null
        return runCatching { SharedPiece() }.getOrNull()
    }

    override fun diskBytes(): Long = ReadAheadRules.diskBytes(context.cacheDir.usableSpace)

    override fun openDisk(): ReserveStore.Disk = ReserveFile(folder)

    companion object {
        const val FOLDER = "read-ahead"
        private const val ASKED_EVERY_MS = 1_000L
    }
}

@RequiresApi(Build.VERSION_CODES.O_MR1)
private class SharedPiece : ReservePiece() {
    private val memory = SharedMemory.create(null, SIZE)
    private val writing: ByteBuffer
    private val reading: ByteBuffer
    private val lock = ReentrantReadWriteLock()
    private var released = false

    init {
        try {
            writing = memory.mapReadWrite()
        } catch (error: Exception) {
            memory.close()
            throw error
        }
        reading = writing.duplicate()
    }

    // The lock: memory read once unmapped ends the app.
    override fun write(at: Int, bytes: ByteArray, count: Int) = lock.read {
        if (released) throw IOException("Released")
        writing.position(at)
        writing.put(bytes, 0, count)
        Unit
    }

    override fun read(at: Int, into: ByteArray, offset: Int, count: Int) = lock.read {
        if (released) throw IOException("Released")
        reading.position(at)
        reading.get(into, offset, count)
        Unit
    }

    override fun release() = lock.write {
        if (released) return@write
        released = true
        SharedMemory.unmap(writing)
        memory.close()
    }
}

/**
 * The file of the reserve. Its name goes as soon as it is open: Android frees its room when it is closed, or when the app
 * ends in any way, and nothing of a film can be found or copied. A file left by an end in between goes at the next opening.
 */
internal class ReserveFile(folder: File) : ReserveStore.Disk {
    // One place in the file for each of the two threads. No FileChannel: a jump interrupts the player's thread, which
    // would close it.
    private val writing: RandomAccessFile
    private val reading: RandomAccessFile

    init {
        folder.mkdirs()
        folder.listFiles()?.forEach(File::delete)
        val path = File(folder, "reserve")
        try {
            writing = RandomAccessFile(path, "rw")
            reading = try {
                RandomAccessFile(path, "r")
            } catch (error: IOException) {
                writing.close()
                throw error
            }
        } finally {
            path.delete()
        }
    }

    override fun piece(slot: Int): ReservePiece = object : ReservePiece() {
        private val start = slot.toLong() * SIZE
        override val onDisk: Boolean get() = true

        override fun write(at: Int, bytes: ByteArray, count: Int) = synchronized(writing) {
            writing.seek(start + at)
            writing.write(bytes, 0, count)
        }

        override fun read(at: Int, into: ByteArray, offset: Int, count: Int) = synchronized(reading) {
            reading.seek(start + at)
            reading.readFully(into, offset, count)
        }

        override fun release() = Unit
    }

    override fun close() {
        writing.close()
        reading.close()
    }
}
