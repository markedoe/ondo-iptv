package com.markedoe.ondo.player

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.Looper
import android.os.storage.StorageManager
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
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
import org.robolectric.shadows.ShadowStatFs
import org.robolectric.shadows.StorageVolumeBuilder

/** Where a film may be written: a card that can be taken out, never the device's own storage. */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
class ExternalReserveTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val folder = TemporaryFolder()

    private val volumes = mutableListOf<File?>()
    private val context = object : ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
        /** As Android does, the folders are made. */
        override fun getExternalCacheDirs(): Array<File?> = volumes.onEach { it?.mkdirs() }.toTypedArray()
    }
    private val storages = shadowOf(context.getSystemService(StorageManager::class.java))
    private val files = mutableListOf<CardFile>()

    @After
    fun close() = files.forEach(CardFile::close)

    /** A storage of the device, and the app's cache folder on it, not made yet. */
    private fun volume(name: String, removable: Boolean = true, emulated: Boolean = false, state: String = Environment.MEDIA_MOUNTED, free: Long = 16L * GB): File {
        val root = folder.newFolder(name)
        val cache = root.resolve("Android/data/${context.packageName}/cache")
        for (at in listOf(root, cache)) ShadowStatFs.registerStats(at, (free / 4_096).toInt() * 2, (free / 4_096).toInt(), (free / 4_096).toInt())
        storages.addStorageVolume(
            StorageVolumeBuilder(name, root, "Example $name", android.os.Process.myUserHandle(), state).setIsRemovable(removable).setIsEmulated(emulated).setFsUuid("id-$name").build(),
        )
        ShadowEnvironment.setExternalStorageRemovable(cache, removable)
        ShadowEnvironment.setExternalStorageEmulated(cache, emulated)
        ShadowEnvironment.setExternalStorageState(cache, state)
        volumes += cache
        return cache
    }

    private fun open(name: String = "card", ejected: () -> Unit = {}) = ExternalReserve(context, "id-$name").open(ejected)?.also(files::add)

    private fun found(chosen: String? = null) = ExternalReserve.storage(context, chosen)

    private fun written() = folder.root.walk().filter(File::isFile).toList()

    private fun tell(action: String, volume: String) {
        ApplicationProvider.getApplicationContext<Context>().sendBroadcast(Intent(action, Uri.fromFile(folder.root.resolve(volume))))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun eventually(what: String, holds: () -> Boolean) {
        val until = System.currentTimeMillis() + 15_000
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
        assertEquals(CardStorage(CardStorage.State.NONE), found())
        for (name in listOf("internal", "fixed", "adopted", "gone", "locked")) {
            assertNull(name, open(name))
            assertEquals(name, CardStorage.State.GONE, found("id-$name").state)
        }
        assertEquals("nothing anywhere", emptyList<File>(), written())
    }

    @Test
    fun aCardWithRoomIsFoundAmongTheOthers() {
        volume("internal", removable = false, emulated = true)
        volume("small", free = GB)
        assertEquals(CardStorage(CardStorage.State.NO_ROOM, "id-small", "Example small", GB), found())
        assertEquals(0L, open("small")?.room)
        files.removeLast().close()
        volume("card", free = 6L * GB)
        assertEquals("the one with room, by the name Android gives it", CardStorage(CardStorage.State.READY, "id-card", "Example card", 6L * GB), found())
        assertEquals(6L * GB / 4, open()?.room)
        assertTrue(written().single().path.startsWith(folder.root.resolve("card").path + "/"))
    }

    /** The storage used is the one shown when the setting was turned on: another one is never written to in its place. */
    @Test
    fun onlyTheStorageChosenIsUsed() {
        volume("other")
        assertEquals(CardStorage.State.GONE, found("id-card").state)
        assertNull(open("card"))
        assertEquals(emptyList<File>(), written())
        volume("card", free = GB)
        assertEquals(CardStorage(CardStorage.State.NO_ROOM, "id-card", "Example card", GB), found("id-card"))
        assertEquals(0L, open("card")?.room)
        assertTrue(written().single().path.startsWith(folder.root.resolve("card").path + "/"))
    }

    /** The setting off, Settings opened: what it would use is found, and nothing is made there. */
    @Test
    fun lookingMakesNothing() {
        volume("card")
        assertEquals(CardStorage.State.READY, found().state)
        ExternalReserve.sweep(context)
        assertEquals(emptyList<String>(), folder.root.resolve("card").list().orEmpty().toList())
    }

    @Test
    fun aCardThatGoesWhileItIsOpenedIsNoFailure() {
        val card = volume("card")
        // Mounted when it is looked for, and no longer when its file is.
        val going = object : ContextWrapper(context) {
            override fun registerReceiver(receiver: android.content.BroadcastReceiver?, filter: android.content.IntentFilter?, flags: Int): Intent? {
                ShadowEnvironment.setExternalStorageState(card, Environment.MEDIA_UNMOUNTED)
                return super.registerReceiver(receiver, filter, flags)
            }

            override fun registerReceiver(receiver: android.content.BroadcastReceiver?, filter: android.content.IntentFilter?, permission: String?, handler: android.os.Handler?, flags: Int): Intent? {
                ShadowEnvironment.setExternalStorageState(card, Environment.MEDIA_UNMOUNTED)
                return super.registerReceiver(receiver, filter, permission, handler, flags)
            }
        }
        assertTrue(runCatching { ExternalReserve(going, "id-card").open {} }.exceptionOrNull() is CardGoneException)
        assertEquals(emptyList<File>(), written())
    }

    @Test
    fun anErrorIsTheCardsOnlyWhileItIsThereAndHasRoom() {
        val card = volume("card")
        val file = checkNotNull(open())
        assertNull(file.whyItFails())
        ShadowStatFs.registerStats(card, 100, 0, 0)
        assertEquals(ReadAhead.CardLoss.FULL, file.whyItFails())
        ShadowEnvironment.setExternalStorageState(card, Environment.MEDIA_BAD_REMOVAL)
        assertEquals(ReadAhead.CardLoss.EJECTED, file.whyItFails())
    }

    /** Android gives the app's folder under one path and the storage under another: the file in use is known all the same. */
    @Test
    fun theFileInUseIsNotErasedUnderAnotherPath() {
        volume("card")
        val other = folder.root.resolve("other-name")
        java.nio.file.Files.createSymbolicLink(other.toPath(), folder.root.resolve("card").toPath())
        val cache = other.resolve("Android/data/${context.packageName}/cache")
        ShadowEnvironment.setExternalStorageRemovable(cache, true)
        ShadowEnvironment.setExternalStorageEmulated(cache, false)
        ShadowEnvironment.setExternalStorageState(cache, Environment.MEDIA_MOUNTED)
        volumes[0] = cache
        val file = checkNotNull(ExternalReserve(context, other.path).open {}).also(files::add)
        fun here() = folder.root.resolve("card").walk().count(File::isFile)
        file.write(0, ByteArray(10), 10)
        ExternalReserve.sweep(context)
        assertEquals("still there", 1, here())
        file.close()
        assertEquals(0, here())
    }

    /** The card goes, and its file is closed, before the one who opens it knows. */
    @Test
    fun nobodyListensOnceTheCardWentAtTheOpening() {
        val card = volume("card")
        val listening = ArrayList<android.content.BroadcastReceiver>()
        fun goes(receiver: android.content.BroadcastReceiver) {
            listening += receiver
            ShadowEnvironment.setExternalStorageState(card, Environment.MEDIA_UNMOUNTED)
            receiver.onReceive(context, Intent(Intent.ACTION_MEDIA_EJECT, Uri.fromFile(folder.root.resolve("card"))))
            eventually("closed") { written().isEmpty() }
            Thread.sleep(50)
        }
        val going = object : ContextWrapper(context) {
            override fun registerReceiver(receiver: android.content.BroadcastReceiver?, filter: android.content.IntentFilter?, flags: Int): Intent? =
                super.registerReceiver(receiver, filter, flags).also { goes(checkNotNull(receiver)) }

            override fun registerReceiver(receiver: android.content.BroadcastReceiver?, filter: android.content.IntentFilter?, permission: String?, handler: android.os.Handler?, flags: Int): Intent? =
                super.registerReceiver(receiver, filter, permission, handler, flags).also { goes(checkNotNull(receiver)) }

            override fun unregisterReceiver(receiver: android.content.BroadcastReceiver) {
                super.unregisterReceiver(receiver)
                listening -= receiver
            }
        }
        var told = 0
        assertTrue(runCatching { ExternalReserve(going, "id-card").open { told++ } }.exceptionOrNull() is CardGoneException)
        assertEquals(1, told)
        assertEquals("no longer listened to", 0, listening.size)
    }

    /** Closed during a call: nobody waits, and the file closes as the call ends, never under it. */
    @Test
    fun aFileIsNotClosedUnderACall() {
        val shut = java.util.concurrent.atomic.AtomicInteger()
        val called = CalledFile { shut.incrementAndGet() }
        val inside = java.util.concurrent.CountDownLatch(1)
        val goes = java.util.concurrent.CountDownLatch(1)
        val call = kotlin.concurrent.thread {
            called.use {
                inside.countDown()
                goes.await()
            }
        }
        inside.await()
        assertTrue(called.close())
        assertEquals(0, shut.get())
        assertTrue("closed once", !called.close())
        assertTrue(runCatching { called.use { } }.isFailure)
        goes.countDown()
        call.join(5_000)
        assertEquals(1, shut.get())
        val free = CalledFile { shut.incrementAndGet() }
        free.use { }
        assertTrue(free.close())
        assertEquals("at once", 2, shut.get())
    }

    /** Two screens of the app, each with its film on the same card: neither erases the other's file. */
    @Test
    fun twoPlayersShareACard() {
        volume("card")
        val length = 90L * 1024 * 1024
        val stores = List(2) { TestStore().apply { memory = 40L * 1024 * 1024 } }
        val servers = List(2) {
            FilmServer().apply {
                this.length = length
                bytesPerMs = 2 * 1024 * 1024
            }
        }
        val players = stores.map { store -> ReadAhead(store) { FilmConnection(it, FilmIdentity("Example/1", emptyMap())) } }
        try {
            val sources = players.indices.map { i ->
                val address = Uri.parse(servers[i].address)
                players[i].keepOnCard(ExternalReserve(context, "id-card"))
                players[i].film(address)
                val source = players[i].factory(DefaultHttpDataSource.Factory()).createDataSource()
                source.open(DataSpec(address))
                // All of it before the other opens: the app has one connection at a time.
                eventually("all ahead") { players[i].playing(null, 0)?.aheadBytes == length }
                source
            }
            assertEquals(2, written().size)
            val buffer = ByteArray(64 * 1024)
            var at = 0L
            while (at < length) {
                for (source in sources) {
                    var done = 0
                    while (done < buffer.size) done += source.read(buffer, done, buffer.size - done)
                    for (i in buffer.indices) if (buffer[i] != FilmServer.byteAt(at + i)) throw AssertionError("Another byte at ${at + i}")
                }
                at += buffer.size
            }
            assertEquals("each from its own file, nothing asked again", listOf(1, 1), servers.map { it.starts.size })
            players[0].close()
            eventually("its own file only") { written().size == 1 }
        } finally {
            players.forEach(ReadAhead::close)
            servers.forEach(FilmServer::close)
        }
        eventually("erased") { written().isEmpty() && stores.all { it.out.get() == 0 } }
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
            val file = checkNotNull(open("card") { told++ })
            tell(action, "other")
            // Another storage whose name begins the same.
            tell(action, "car")
            assertEquals(0, told)
            file.write(0, ByteArray(10), 10)
            tell(action, "card")
            // Told again at once, the file not closed yet.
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
