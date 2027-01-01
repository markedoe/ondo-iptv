package com.markedoe.ondo.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.core.playback.ReadAheadRules.Pressure
import com.markedoe.ondo.player.ReadAhead.CardLoss
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The reserve that goes on on a memory card: 40 MB of memory, a film of 200, and cards of every kind. */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
class ReadAheadCardTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    @get:Rule val folder = TemporaryFolder()

    private val server = FilmServer().apply {
        length = 200L * MB
        bytesPerMs = 2 * MB
    }
    private val store = TestStore().apply { memory = 40L * MB }
    private val address: Uri = Uri.parse(server.address)
    private val card = TestCard { folder.newFile() }
    private val ahead = ReadAhead(store) { FilmConnection(it, FilmIdentity("Example/1", emptyMap())) }

    /** A card in a file, and what goes wrong with it. */
    private class TestCard(private val path: () -> File) : ReserveCard {
        @Volatile var room = 2_048L * MB
        @Volatile var absent = false

        /** At each block written or read: a wait, or an error. */
        @Volatile var onWrite: () -> Unit = {}
        @Volatile var onRead: () -> Unit = {}
        @Volatile var full = false
        @Volatile var spoils = false
        @Volatile var eject: () -> Unit = {}
        val opened = AtomicInteger()
        val open = AtomicInteger()
        val places: MutableList<Long> = java.util.Collections.synchronizedList(mutableListOf())
        val reads = AtomicInteger()

        override fun open(ejected: () -> Unit): CardFile? {
            if (absent) return null
            opened.incrementAndGet()
            open.incrementAndGet()
            val at = path()
            val file = RandomAccessFile(at, "rw")
            val outer = this
            return object : CardFile {
                private var closed = false
                override val room = outer.room

                init {
                    eject = {
                        ejected()
                        close()
                    }
                }

                override fun write(at: Long, bytes: ByteArray, count: Int) {
                    onWrite()
                    places += at
                    file.seek(at)
                    file.write(bytes, 0, count)
                }

                override fun read(at: Long, into: ByteArray, count: Int) {
                    onRead()
                    reads.incrementAndGet()
                    file.seek(at)
                    file.readFully(into, 0, count)
                    if (spoils) into[count / 2]++
                }

                override fun isFull() = full

                @Synchronized
                override fun close() {
                    if (closed) return
                    closed = true
                    file.close()
                    at.delete()
                    open.decrementAndGet()
                }
            }
        }
    }

    @After
    fun end() {
        card.onWrite = {}
        card.onRead = {}
        ahead.close()
        server.close()
        eventually("the memory is given back") { store.out.get() == 0 }
        eventually("the file is closed and erased") { card.open.get() == 0 && folder.root.list().isNullOrEmpty() }
    }

    private fun opened(at: Long = 0, from: DataSource = ahead.factory(DefaultHttpDataSource.Factory()).createDataSource()): DataSource =
        from.also { it.open(DataSpec.Builder().setUri(address).setPosition(at).build()) }

    private fun starts(): DataSource {
        ahead.keepOnCard(card)
        ahead.film(address)
        return opened()
    }

    /** Reads [count] bytes from [at] and checks each; the longest wait of a read, in ms. */
    private fun plays(source: DataSource, at: Long, count: Long): Long {
        val buffer = ByteArray(64 * 1024)
        var done = 0L
        var longest = 0L
        while (done < count) {
            val asked = System.nanoTime()
            val got = source.read(buffer, 0, minOf(buffer.size.toLong(), count - done).toInt())
            longest = maxOf(longest, (System.nanoTime() - asked) / 1_000_000)
            if (got == C.RESULT_END_OF_INPUT) fail("The film ends at ${at + done}")
            for (i in 0 until got) if (buffer[i] != FilmServer.byteAt(at + done + i)) fail("Another byte at ${at + done + i}")
            done += got
        }
        return longest
    }

    private fun playsToTheEnd(source: DataSource, at: Long = 0) {
        plays(source, at, server.length - at)
        assertEquals("the end of the film", C.RESULT_END_OF_INPUT, source.read(ByteArray(10), 0, 10))
        source.close()
    }

    private fun state() = checkNotNull(ahead.playing(null, 0))

    private fun loss() = state().card?.loss

    private fun eventually(what: String, within: Long = 15_000, holds: () -> Boolean) {
        val until = System.currentTimeMillis() + within
        while (!holds()) {
            if (System.currentTimeMillis() > until) fail("$what: ${ahead.playing(null, 0)}")
            Thread.sleep(5)
        }
    }

    private fun hasItAll() = eventually("the whole film is ahead") { state().aheadBytes == server.length }

    @Test
    fun offTheReserveIsTheMemoryAlone() {
        ahead.film(address)
        val source = opened()
        eventually("the memory is full") { state().aheadBytes == 40L * MB }
        Thread.sleep(300)
        assertEquals(40L * MB, state().aheadBytes)
        assertNull("nothing said of it", state().card)
        assertTrue(Thread.getAllStackTraces().keys.none { it.name == "Ondo:Card" })
        playsToTheEnd(source)
        assertEquals(0, card.opened.get())
    }

    @Test
    fun aFilmThatFitsInMemoryIsNotWritten() {
        server.length = 38L * MB
        val source = starts()
        hasItAll()
        playsToTheEnd(source)
        assertEquals("the memory comes first", 0, card.opened.get())
    }

    @Test
    fun beyondTheMemoryTheFilmIsOnTheCardInOrder() {
        val source = starts()
        hasItAll()
        val held = state()
        assertTrue("$held", held.memoryBytes <= 40L * MB)
        assertTrue("$held", checkNotNull(held.card).run { used && loss == null && bytes >= 140L * MB && writtenBytes >= bytes })
        assertEquals("each place after the one before: no hole for a card to fill", card.places.indices.map { it * 256L * 1024 }, card.places.toList())
        playsToTheEnd(source)
        assertEquals("asked once", listOf(0L), server.starts.toList())
        assertNull(loss())
    }

    /** More than the card has room for: its places serve again, in turn. */
    @Test
    fun aSmallRoomServesInTurns() {
        card.room = 60L * MB
        val source = starts()
        eventually("full") { state().aheadBytes >= 90L * MB }
        Thread.sleep(200)
        assertTrue("${state()}", state().aheadBytes <= 102L * MB)
        playsToTheEnd(source)
        assertNull(loss())
        assertTrue(card.places.max() < 60L * MB)
        assertEquals(1, server.starts.size)
    }

    /** The provider goes away for longer than the memory lasts. */
    @Test
    fun aCutLongerThanTheMemoryIsNotSeen() {
        server.lifeBytes = 180L * MB
        server.awayMs = 60_000
        val source = starts()
        eventually("read until the cut") { state().aheadBytes == 180L * MB }
        plays(source, 0, 178L * MB)
        assertEquals(0, state().shownCuts)
        assertNull(loss())
        source.close()
    }

    @Test
    fun aJumpIsServedByTheCard() {
        val source = starts()
        hasItAll()
        source.close()
        opened(at = 101L * MB + 7, from = source)
        val waited = plays(source, 101L * MB + 7, 20L * MB)
        source.close()
        // Back, in what is still there.
        opened(at = 119L * MB, from = source)
        playsToTheEnd(source, at = 119L * MB)
        assertEquals("nothing asked", 1, server.starts.size)
        assertTrue("waited $waited ms", waited < 500)
    }

    /** The card answers nothing for two seconds: a jump is for the provider, and the card serves again from there. */
    @Test
    fun aJumpDoesNotWaitForABusyCard() {
        val source = starts()
        hasItAll()
        val busyUntil = System.currentTimeMillis() + 2_000
        card.onRead = { Thread.sleep((busyUntil - System.currentTimeMillis()).coerceAtLeast(0)) }
        source.close()
        opened(at = 100L * MB, from = source)
        val waited = plays(source, 100L * MB, MB.toLong())
        assertTrue("waited $waited ms", waited < 1_500)
        assertEquals(listOf(0L, 100L * MB), server.starts.toList())
        playsToTheEnd(source, at = 101L * MB)
        assertNull("one wait is no reason to leave it", loss())
    }

    /** While it writes, the film plays; the card goes (or fails, or fills up), and every byte is still the film's. */
    private fun lost(why: CardLoss, trouble: () -> Unit) {
        val source = starts()
        eventually("on the card") { (state().card?.bytes ?: 0) >= 60L * MB }
        plays(source, 0, 3L * MB)
        trouble()
        playsToTheEnd(source, at = 3L * MB)
        assertEquals("nothing reached the player", 0, ahead.run { checkNotNull(playing(null, 0)) }.shownCuts)
        assertEquals(why, loss())
        assertEquals("one file, not tried again", 1, card.opened.get())
        eventually("closed at once") { card.open.get() == 0 }
    }

    @Test
    fun aCardTakenOutIsLeftAtOnce() = lost(CardLoss.EJECTED) {
        card.eject()
        assertEquals("no file is open on it", 0, card.open.get())
        assertEquals(0L, state().card?.bytes)
    }

    @Test
    fun aCardThatFailsToWriteIsLeft() = lost(CardLoss.FAILED) { card.onWrite = { throw IOException("Example") } }

    @Test
    fun aFullCardIsLeft() = lost(CardLoss.FULL) {
        card.full = true
        card.onWrite = { throw IOException("Example") }
    }

    @Test
    fun aCardThatFailsToReadIsLeft() = lost(CardLoss.FAILED) { card.onRead = { throw IOException("Example") } }

    /** A worn card gives back something else without an error. */
    @Test
    fun aCardThatGivesSomethingElseBackIsLeft() = lost(CardLoss.FAILED) { card.spoils = true }

    @Test
    fun aCardThatStopsAnsweringIsLeft() {
        val stuck = java.util.concurrent.CountDownLatch(1)
        val source = starts()
        eventually("on the card") { (state().card?.bytes ?: 0) >= 60L * MB }
        card.onWrite = { stuck.await() }
        card.onRead = { stuck.await() }
        plays(source, 0, 3L * MB)
        eventually("left") { loss() == CardLoss.SLOW }
        playsToTheEnd(source, at = 3L * MB)
        assertEquals(0, state().shownCuts)
        stuck.countDown()
    }

    /** Slower than the film is read: its pieces come from the provider, whose connection is asked again from there. */
    @Test
    fun aSlowCardIsLeft() {
        val source = starts()
        eventually("on the card") { (state().card?.bytes ?: 0) >= 60L * MB }
        Thread.sleep(3_100)
        card.onRead = { Thread.sleep(150) }
        playsToTheEnd(source)
        assertEquals(CardLoss.SLOW, loss())
        assertEquals(0, state().shownCuts)
    }

    @Test
    fun withoutACardOrRoomTheFilmPlaysFromTheMemory() {
        card.absent = true
        var source = starts()
        eventually("looked for") { loss() == CardLoss.ABSENT }
        playsToTheEnd(source)
        card.absent = false
        card.room = 0
        ahead.film(null)
        source = starts()
        eventually("looked for, for the next film") { loss() == CardLoss.FULL }
        playsToTheEnd(source)
        assertEquals(0, card.places.size)
    }

    @Test
    fun theFileGoesWithTheFilmAndBehindTheApp() {
        val source = starts()
        for (stop in listOf<() -> Unit>({ ahead.suspend(true) }, { ahead.forget() }, { ahead.film(Uri.parse(server.address + "?next")) }, { ahead.close() })) {
            source.close()
            ahead.suspend(false)
            ahead.film(address)
            opened(from = source)
            eventually("on the card") { card.open.get() == 1 && (state().card?.bytes ?: 0) >= 20L * MB }
            stop()
            eventually("erased") { card.open.get() == 0 && folder.root.list().isNullOrEmpty() }
            eventually("all of the memory") { store.out.get() == 0 }
        }
    }

    /** Back in the app, the film goes on, on the card again. */
    @Test
    fun backInTheAppTheFilmGoesOn() {
        val source = starts()
        hasItAll()
        plays(source, 0, 5L * MB)
        ahead.suspend(true)
        eventually("erased") { card.open.get() == 0 }
        ahead.suspend(false)
        eventually("on the card") { (state().card?.bytes ?: 0) >= 60L * MB }
        playsToTheEnd(source, at = 5L * MB)
        assertEquals(2, card.opened.get())
    }

    /** Android takes half of the memory: the card needs some of it to go through. */
    @Test
    fun aShortageLeavesTheCard() {
        val source = starts()
        eventually("on the card") { (state().card?.bytes ?: 0) >= 60L * MB }
        store.pressure = Pressure.SEVERE
        eventually("left") { loss() == CardLoss.MEMORY }
        playsToTheEnd(source)
    }

    private companion object {
        const val MB = 1024 * 1024
    }
}
