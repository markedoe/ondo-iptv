package com.markedoe.ondo.player

import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.os.SharedMemory
import androidx.annotation.RequiresApi
import com.markedoe.ondo.core.playback.ReadAheadRules
import com.markedoe.ondo.core.playback.ReadAheadRules.Pressure
import java.io.IOException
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

    /** [read], by a third thread while the two others are at it. */
    @Throws(IOException::class)
    open fun readBeside(at: Int, into: ByteArray, count: Int) = read(at, into, 0, count)

    /** Gives its room back; a call still under way ends first, a later one fails. */
    abstract fun release()

    companion object {
        const val SIZE = 2 * 1024 * 1024
    }
}

/** Where the pieces of the reserve come from, and what the device says of itself; asked by the reserve's thread only. */
internal interface ReserveStore {
    /** The memory for a film, the [held] bytes it has already included; 0: none. */
    fun memoryBytes(held: Long): Long

    /** Whether the device still has memory to spare, whoever took it: the reserve holds some of it. */
    fun pressure(): Pressure

    /** The network counts what it carries (a phone's plan): little is read ahead. */
    fun isMetered(): Boolean

    /** One more piece; null when there is none to be had. */
    fun piece(): ReservePiece?
}

/** The device's memory outside the app's own (`SharedMemory`, Android 8.1 and later). */
internal class DeviceReserve(private val context: Context) : ReserveStore {
    private fun memory(): ActivityManager.MemoryInfo? =
        context.getSystemService(ActivityManager::class.java)?.let { manager -> ActivityManager.MemoryInfo().also(manager::getMemoryInfo) }

    override fun memoryBytes(held: Long): Long {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) return 0
        val now = memory()?.takeUnless { it.lowMemory } ?: return 0
        return ReadAheadRules.memoryBytes(now.availMem + held, now.threshold)
    }

    override fun pressure(): Pressure {
        val now = memory() ?: return Pressure.SHORT
        return ReadAheadRules.pressure(now.availMem, now.threshold, now.lowMemory)
    }

    override fun isMetered(): Boolean = context.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered == true

    override fun piece(): ReservePiece? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) return null
        return runCatching { SharedPiece() }.getOrNull()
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

    override fun readBeside(at: Int, into: ByteArray, count: Int) = lock.read {
        if (released) throw IOException("Released")
        writing.duplicate().apply { position(at) }.get(into, 0, count)
        Unit
    }

    override fun release() = lock.write {
        if (released) return@write
        released = true
        SharedMemory.unmap(writing)
        memory.close()
    }
}

/** Memory of the app itself: only for the few pieces a film needs to go through where there is no other. */
internal class HeapPiece : ReservePiece() {
    private val bytes = ByteArray(SIZE)

    override fun write(at: Int, bytes: ByteArray, count: Int) {
        bytes.copyInto(this.bytes, at, 0, count)
    }

    override fun read(at: Int, into: ByteArray, offset: Int, count: Int) {
        bytes.copyInto(into, offset, at, at + count)
    }

    override fun release() = Unit
}
