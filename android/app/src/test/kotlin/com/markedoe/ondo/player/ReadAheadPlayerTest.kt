package com.markedoe.ondo.player

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.markedoe.ondo.HangGuard
import com.markedoe.ondo.OndoApplication
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** What the player's screen asks for through the reserve, and what it does not. */
@RunWith(RobolectricTestRunner::class)
@Config(application = OndoApplication::class, qualifiers = "w411dp-h891dp-xxhdpi")
class ReadAheadPlayerTest {
    @get:Rule(order = Int.MIN_VALUE) val hangGuard = HangGuard()

    /** Takes every request and answers none; says which threads of the app were asking meanwhile. */
    private val server = ServerSocket(0, 5, InetAddress.getLoopbackAddress())
    private val asked = java.util.Collections.synchronizedList(mutableListOf<Pair<String, Socket>>())
    private val app: OndoApplication = ApplicationProvider.getApplicationContext()

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val client = runCatching { server.accept() }.getOrNull() ?: break
                val input = client.getInputStream().bufferedReader()
                asked += generateSequence { input.readLine()?.takeIf(String::isNotEmpty) }.joinToString("\n") to client
            }
        }
    }

    @After
    fun close() = server.close()

    private fun request(file: String, live: Boolean) = PlayRequest(
        title = "Northern Lights", urls = listOf("http://127.0.0.1:${server.localPort}/$file"), isLive = live,
        headers = mapOf("User-Agent" to "Example/2", "Referer" to "http://example.com/"),
    )

    private fun readers() = Thread.getAllStackTraces().keys.filter { it.name == "Ondo:ReadAhead" }

    /** Those of films other tests left open are not counted. */
    private val before = readers().toSet()

    private fun reads() = (readers() - before).size

    private fun eventually(what: String, holds: () -> Boolean) {
        val until = System.currentTimeMillis() + 10_000
        while (!holds()) {
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(what, System.currentTimeMillis() < until)
            Thread.sleep(10)
        }
    }

    @Test
    fun aFilmIsReadAheadAndItsConnectionGoesWithIt() {
        val controller = Robolectric.buildActivity(PlayerActivity::class.java, PlayerActivity.intent(app, request("film.mkv", live = false))).setup()
        eventually("asked") { asked.size == 1 }
        val (head, client) = asked.single()
        assertTrue(head, "User-Agent: Example/2" in head && "Referer: http://example.com/" in head && "Accept-Encoding: identity" in head)
        assertEquals(1, reads())
        controller.get().finish()
        controller.pause()
        eventually("the connection is closed") { reads() == 0 && runCatching { client.getInputStream().read() }.getOrDefault(-1) == -1 }
        controller.stop().destroy()
    }

    @Test
    fun aChannelAndAnHlsFilmAreNot() {
        for ((file, live) in listOf("1.ts" to true, "film.m3u8" to false)) {
            asked.clear()
            val controller = Robolectric.buildActivity(PlayerActivity::class.java, PlayerActivity.intent(app, request(file, live))).setup()
            eventually("asked") { asked.isNotEmpty() }
            assertEquals(file, 0, reads())
            controller.get().finish()
            controller.pause().stop().destroy()
        }
    }

    /** The memory card only for a viewer who turned it on, whatever played before in the same screen. */
    @Test
    fun theCardIsForAViewerWhoAskedForIt() {
        for (asks in listOf(false, true)) {
            asked.clear()
            val controller = Robolectric.buildActivity(PlayerActivity::class.java, PlayerActivity.intent(app, request("film.mkv", live = false).copy(reserveOnCard = asks))).setup()
            eventually("asked") { asked.isNotEmpty() }
            val reserve = org.robolectric.util.ReflectionHelpers.callInstanceMethod<ReadAhead>(controller.get(), "getReadAhead")
            assertEquals(asks, checkNotNull(reserve.playing(null, 0)).card != null)
            controller.get().finish()
            controller.pause().stop().destroy()
        }
    }
}
