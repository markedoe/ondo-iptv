package com.markedoe.ondo.diagnostics

import com.markedoe.ondo.core.model.PlaylistContent
import com.markedoe.ondo.core.net.HttpClient
import com.markedoe.ondo.core.net.HttpException
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One refresh (the playlist downloaded, the saved catalogue read, the guide), from what asked for it to its end: how long
 * each step took, what was downloaded, how many titles came. Made only in a build with diagnostics ([start]); any thread.
 */
class RefreshRecord private constructor(private val kind: String, private val trigger: String) {
    private val startedAt = now()
    private var stepAt = startedAt
    private val fields = LinkedHashMap<String, Any?>()
    private val ended = AtomicBoolean()

    // The requests in flight, and the time during which there was at least one.
    private var active = 0
    private var activeSince = 0L
    private var downloadMs = 0L
    private var requests = 0
    private var bytes = 0L

    /** The step [name] is over: what it took since the one before. */
    @Synchronized
    fun step(name: String) {
        val at = now()
        fields[name + "Ms"] = at - stepAt
        stepAt = at
    }

    @Synchronized
    fun put(vararg values: Pair<String, Any?>) {
        fields += values
    }

    /** Downloaded and read ("downloadMs" says how much of it was the network's): [content] came. */
    fun loaded(content: PlaylistContent) {
        step("load")
        titles(content)
    }

    fun titles(content: PlaylistContent) = put(
        "channels" to content.channels.size, "movies" to content.movies.size, "series" to content.series.size,
        "categories" to content.liveCategories.size + content.movieCategories.size + content.seriesCategories.size,
    )

    /** Over, once: later calls say nothing. */
    fun end(result: String, error: Throwable? = null) {
        if (!ended.compareAndSet(false, true)) return
        val details = synchronized(this) {
            if (requests > 0) fields += listOf("downloadMs" to downloadMs, "requests" to requests, "bytes" to bytes)
            fields.toList().toTypedArray()
        }
        Diag.kept(
            DiagEvent.REFRESH_END, "refresh" to Word(kind), "trigger" to Word(trigger), "result" to Word(result), "totalMs" to now() - startedAt, *details,
            "cause" to error?.let { Word(it.javaClass.name) }, "http" to (error as? HttpException.BadStatus)?.code, "scrolling" to Diag.scrolling,
        )
    }

    /** [client], its downloads counted here. */
    fun http(client: HttpClient): HttpClient = object : HttpClient by client {
        override suspend fun get(url: String, headers: Map<String, String>): ByteArray = counted { client.get(url, headers).also { received(it.size.toLong()) } }

        override suspend fun download(url: String, headers: Map<String, String>, file: File) = counted {
            client.download(url, headers, file)
            received(file.length())
        }
    }

    private suspend fun <T> counted(request: suspend () -> T): T {
        requestStarted()
        try {
            return request()
        } finally {
            requestEnded()
        }
    }

    @Synchronized
    private fun requestStarted() {
        if (active == 0) activeSince = now()
        active++
        requests++
    }

    @Synchronized
    private fun requestEnded() {
        active--
        if (active == 0) downloadMs += now() - activeSince
    }

    @Synchronized
    private fun received(size: Long) {
        bytes += size
    }

    private fun now(): Long = System.nanoTime() / 1_000_000L

    companion object {
        /** A refresh of [kind] starts, asked by [trigger]; null in an ordinary build. */
        fun start(kind: String, trigger: String, playing: Boolean): RefreshRecord? {
            if (!Diag.keeps) return null
            Diag.kept(DiagEvent.REFRESH_START, "refresh" to Word(kind), "trigger" to Word(trigger), "playing" to playing, "scrolling" to Diag.scrolling)
            return RefreshRecord(kind, trigger)
        }
    }
}
