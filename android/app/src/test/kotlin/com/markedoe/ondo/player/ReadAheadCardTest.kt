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
        @Volatile var goes = false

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
            if (goes) throw CardGoneException()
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

                override fun whyItFails() = CardLoss.FULL.takeIf { full }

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

    /** What a card that does not answer waits for; the end of the test at the latest. */
    private val stuck = java.util.concurrent.CountDownLatch(1)

    @After
    fun end() {
        stuck.countDown()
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
        // Once: it still writes.
        val places = card.places.toList()
        assertTrue("$held", held.memoryBytes <= 40L * MB)
        assertTrue("$held", checkNotNull(held.card).run { used && loss == null && bytes >= 140L * MB && writtenBytes >= bytes })
        assertEquals("each place after the one before: no hole for a card to fill", places.indices.map { it * 256L * 1024 }, places)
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

    /** The film plays at [rate] bytes a second as on a screen whose own buffer has [bufferedMs]; the longest wait of a read. */
    private fun playsAt(source: DataSource, at: Long, count: Long, rate: Long, bufferedMs: Long): Long {
        val buffer = ByteArray(64 * 1024)
        val durationMs = server.length * 1_000 / rate
        val began = System.nanoTime()
        var done = 0L
        var longest = 0L
        var told = 0L
        while (done < count) {
            val asked = System.nanoTime()
            val got = source.read(buffer, 0, minOf(buffer.size.toLong(), count - done).toInt())
            longest = maxOf(longest, (System.nanoTime() - asked) / 1_000_000)
            for (i in 0 until got) if (buffer[i] != FilmServer.byteAt(at + done + i)) fail("Another byte at ${at + done + i}")
            done += got
            val now = (System.nanoTime() - began) / 1_000_000
            if (now - told > 500) {
                told = now
                ahead.playing(durationMs, bufferedMs)
            }
            val due = done * 1_000 / rate - now
            if (due > 0) Thread.sleep(due)
        }
        return longest
    }

    /** 32 MB of memory and a film of 65 Mbit/s: a card that stops answering is seen before its pieces are to be played. */
    @Test
    fun withLittleMemoryAStuckCardIsSeenInTime() {
        store.memory = 32L * MB
        val rate = 65_000_000L / 8
        ahead.keepOnCard(card)
        ahead.film(address)
        val source = opened()
        ahead.playing(server.length * 1_000 / rate, 2_000)
        eventually("on the card") { (ahead.playing(server.length * 1_000 / rate, 2_000)?.card?.bytes ?: 0) >= 40L * MB }
        card.onWrite = { stuck.await() }
        card.onRead = { stuck.await() }
        // The provider takes its time to answer.
        server.answerMs = 1_000
        val waited = playsAt(source, 0, 60L * MB, rate, 2_000)
        assertEquals(CardLoss.SLOW, loss())
        assertTrue("waited $waited ms", waited < 300)
        stuck.countDown()
        source.close()
    }

    /** Too little in memory to see it in time: nothing goes to the card. */
    @Test
    fun aFilmTooHeavyForTheMemoryDoesNotGoToTheCard() {
        store.memory = 32L * MB
        val durationMs = server.length * 1_000 / (12L * MB)
        ahead.keepOnCard(card)
        ahead.film(address)
        val source = opened()
        ahead.playing(durationMs, 0)
        eventually("the memory is full") { checkNotNull(ahead.playing(durationMs, 0)).aheadBytes == 32L * MB }
        Thread.sleep(500)
        assertEquals(0, card.opened.get())
        source.close()
    }

    /** One piece lost, several read after it: those are not asked for again. */
    @Test
    fun whatIsReadPastALostPieceIsKept() {
        card.onWrite = { if (card.places.size >= 8) stuck.await() }
        val source = starts()
        eventually("one piece on the card, the rest full") { state().run { card?.bytes == 2L * MB && aheadBytes == 42L * MB } }
        card.eject()
        val lost = state().aheadBytes
        playsToTheEnd(source)
        assertEquals("the piece, then what follows the rest", listOf(0L, lost, 42L * MB), server.starts.toList())
        assertEquals(0, state().shownCuts)
        stuck.countDown()
    }

    /** What a lost card held cannot be asked of it again: the card is not used, and the film plays as without one. */
    @Test
    fun aServerThatDoesNotResumeIsNotForTheCard() {
        server.ranges = false
        val source = starts()
        eventually("the memory is full") { state().aheadBytes == 40L * MB }
        Thread.sleep(300)
        card.eject()
        playsToTheEnd(source)
        assertEquals(1, server.starts.size)
        assertEquals(0, card.opened.get())
    }

    /** It says nothing of it, and does it: known from the first jump. */
    @Test
    fun aServerThatResumedIsForTheCard() {
        server.saysRanges = false
        val source = starts()
        eventually("the memory is full") { state().aheadBytes == 40L * MB }
        Thread.sleep(300)
        assertEquals(0, card.opened.get())
        source.close()
        opened(at = 100L * MB, from = source)
        eventually("the rest is ahead") { state().aheadBytes == 100L * MB }
        assertEquals(1, card.opened.get())
        playsToTheEnd(source, at = 100L * MB)
    }

    /** The card of the film before answers nothing: the next one's connection is closed all the same once its memory is full. */
    @Test
    fun aCardHeldByTheFilmBeforeDoesNotKeepTheNextConnection() {
        val writing = java.util.concurrent.CountDownLatch(1)
        card.onWrite = {
            writing.countDown()
            stuck.await()
        }
        val source = starts()
        eventually("writing") { writing.count == 0L }
        source.close()
        val next = Uri.parse(server.address + "?next")
        server.lifeBytes = 6L * MB
        ahead.film(next)
        source.open(DataSpec(next))
        // A light film, from a provider that cuts: read in turns.
        val durationMs = server.length * 1_000 / (300 * 1024L)
        eventually("cut, and full") { checkNotNull(ahead.playing(durationMs, 0)).run { hiddenCuts >= 2 && aheadBytes >= 38L * MB } }
        eventually("the connection rests", within = 3_000) { !checkNotNull(ahead.playing(durationMs, 0)).connected }
        stuck.countDown()
        source.close()
    }

    /** The setting is turned off while the film plays. */
    @Test
    fun turnedOffTheFileGoesAndTheFilmPlaysOn() {
        val source = starts()
        eventually("on the card") { (state().card?.bytes ?: 0) >= 60L * MB }
        ahead.keepOnCard(null)
        eventually("erased") { card.open.get() == 0 && folder.root.list().isNullOrEmpty() }
        val written = card.places.size
        playsToTheEnd(source)
        assertEquals(0, state().shownCuts)
        assertEquals("nothing more is written", written, card.places.size)
    }

    @Test
    fun aCardThatGoesWhileItIsOpenedIsTriedForTheNextFilm() {
        card.goes = true
        var source = starts()
        eventually("gone") { loss() == CardLoss.EJECTED }
        playsToTheEnd(source)
        card.goes = false
        ahead.film(null)
        source = starts()
        eventually("used") { (state().card?.bytes ?: 0) > 0 }
        source.close()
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

    /** The card pauses for 1.4 s, as a cheap one does: a jump is for the provider, and the card is not left for it. */
    @Test
    fun aJumpDoesNotWaitForABusyCard() {
        // A heavy film: all of the memory is two seconds of it.
        val durationMs = server.length / (20L * MB) * 1_000
        val source = starts()
        hasItAll()
        val busy = java.util.concurrent.atomic.AtomicBoolean(true)
        card.onRead = { if (busy.getAndSet(false)) Thread.sleep(1_400) }
        source.close()
        ahead.playing(durationMs, 0)
        opened(at = 100L * MB, from = source)
        val waited = plays(source, 100L * MB, MB.toLong())
        assertTrue("waited $waited ms", waited < 1_200)
        assertEquals(listOf(0L, 100L * MB), server.starts.toList())
        val until = System.currentTimeMillis() + 1_500
        while (System.currentTimeMillis() < until) {
            assertNull("one pause is no reason to leave it", checkNotNull(ahead.playing(durationMs, 0)).card?.loss)
            Thread.sleep(20)
        }
        playsToTheEnd(source, at = 101L * MB)
        assertNull(loss())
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
