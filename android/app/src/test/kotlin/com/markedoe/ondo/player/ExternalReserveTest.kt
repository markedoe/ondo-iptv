package com.markedoe.ondo.player

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.markedoe.ondo.HangGuard
import java.io.File
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowEnvironment

/** Where a film may be written: a card that can be taken out, never the device's own storage. */
@RunWith(RobolectricTestRunner::class)
class ExternalReserveTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val folder = TemporaryFolder()

    private val volumes = mutableListOf<File?>()
    private val context = object : ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
        override fun getExternalCacheDirs(): Array<File?> = volumes.toTypedArray()
    }
    private val reserve = ExternalReserve(context)
    private val files = mutableListOf<CardFile>()

    @After
    fun close() = files.forEach(CardFile::close)

    private fun volume(name: String, removable: Boolean = true, emulated: Boolean = false, state: String = Environment.MEDIA_MOUNTED, free: Long = 16L * GB): File {
        val cache = object : File(folder.newFolder(name), "Android/data/app/cache") {
            override fun getUsableSpace() = free
        }.apply { mkdirs() }
        ShadowEnvironment.setExternalStorageRemovable(cache, removable)
        ShadowEnvironment.setExternalStorageEmulated(cache, emulated)
        ShadowEnvironment.setExternalStorageState(cache, state)
        volumes += cache
        return cache
    }

    private fun open(ejected: () -> Unit = {}) = reserve.open(ejected)?.also(files::add)

    private fun written() = folder.root.walk().filter(File::isFile).toList()

    private fun tell(action: String, volume: String) {
        ApplicationProvider.getApplicationContext<Context>().sendBroadcast(Intent(action, Uri.fromFile(folder.root.resolve(volume))))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun eventually(what: String, holds: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!holds()) {
            assertTrue(what, System.currentTimeMillis() < until)
            Thread.sleep(5)
        }
    }

    @Test
    fun theDevicesOwnStorageIsNeverUsed() {
        volume("internal", removable = false, emulated = true)
        volume("fixed", removable = false)
        // A card set up as a part of the device.
        volume("adopted", removable = true, emulated = true)
        volume("gone", state = Environment.MEDIA_UNMOUNTED)
        volume("locked", state = Environment.MEDIA_MOUNTED_READ_ONLY)
        volumes += null
        assertEquals(CardStorage.NONE, ExternalReserve.storage(context))
        assertNull(open())
        assertEquals("nothing anywhere", emptyList<File>(), written())
    }

    @Test
    fun aCardWithRoomIsFoundAmongTheOthers() {
        volume("internal", removable = false, emulated = true)
        volume("small", free = GB)
        assertEquals(CardStorage.NO_ROOM, ExternalReserve.storage(context))
        assertEquals(0L, open()?.room)
        files.removeLast().close()
        volume("card", free = 6L * GB)
        assertEquals(CardStorage.READY, ExternalReserve.storage(context))
        assertEquals(6L * GB / 4, open()?.room)
        assertTrue(written().single().path.startsWith(folder.root.resolve("card").path + "/"))
    }

    @Test
    fun whatIsWrittenIsReadAndThenErased() {
        volume("card")
        val file = checkNotNull(open())
        val bytes = ByteArray(1_000) { it.toByte() }
        file.write(0, bytes, 1_000)
        file.write(1_000, bytes, 500)
        val back = ByteArray(500)
        file.read(1_000, back, 500)
        assertArrayEquals(bytes.copyOf(500), back)
        assertTrue("past the end", runCatching { file.read(1_400, back, 500) }.isFailure)
        file.close()
        assertEquals(emptyList<File>(), written())
        assertTrue("closed", runCatching { file.write(0, bytes, 1) }.isFailure)
    }

    @Test
    fun aCardThatGoesIsClosedAtOnce() {
        volume("card")
        for (action in listOf(Intent.ACTION_MEDIA_EJECT, Intent.ACTION_MEDIA_UNMOUNTED, Intent.ACTION_MEDIA_REMOVED, Intent.ACTION_MEDIA_BAD_REMOVAL)) {
            var told = 0
            val file = checkNotNull(open { told++ })
            tell(action, "other")
            // Another storage whose name begins the same.
            tell(action, "car")
            assertEquals(0, told)
            file.write(0, ByteArray(10), 10)
            tell(action, "card")
            assertEquals(action, 1, told)
            eventually("closed") { runCatching { file.write(0, ByteArray(10), 10) }.isFailure }
            eventually("erased") { written().isEmpty() }
            tell(action, "card")
            assertEquals("no longer listened to", 1, told)
        }
    }

    @Test
    fun whatAStoppedAppLeftIsErasedButNotTheFileInUse() {
        val card = volume("card")
        val left = card.resolve(ExternalReserve.FOLDER).apply { mkdirs() }.resolve("film-1").apply { writeText("left") }
        val other = card.resolve("other").apply { writeText("not ours") }
        assertNotNull(open())
        assertTrue(!left.exists() && other.exists())
        val used = written().single { it != other }
        left.writeText("left")
        ExternalReserve.sweep(context)
        assertTrue(!left.exists() && used.exists() && other.exists())
    }

    private companion object {
        const val GB = 1024L * 1024 * 1024
    }
}
