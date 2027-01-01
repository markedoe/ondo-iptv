package com.markedoe.ondo.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource.HttpDataSourceException
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
import androidx.media3.datasource.HttpUtil
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.NoRouteToHostException
import java.net.URL
import java.util.zip.GZIPInputStream

/** One request of a film, from a byte to the end. Used by one thread, but for [abort]. */
internal interface FilmStream {
    /** Asks the server; the failures are those of Media3's own HTTP source. */
    fun open(): Opened

    /** Passes over what comes before the byte asked for, when the server sends it all the same; [passed] is told of it. */
    fun skip(scratch: ByteArray, passed: (Int) -> Unit)

    /** At most [most] bytes, as soon as some are there; -1 at the end of the film. */
    fun read(buffer: ByteArray, most: Int): Int

    fun close()

    /** Ends a call in progress, from any thread: it fails at once. */
    fun abort()

    /**
     * [total] is the whole file's length, -1 when the server does not say; [ranged]: it starts at the byte asked for;
     * [resumable]: the server gives the film from any byte, or says it does.
     */
    class Opened(val total: Long, val ranged: Boolean, val uri: Uri, val headers: Map<String, List<String>>, val resumable: Boolean = false)
}

/** How a film is asked for: the player's identity and the playlist's headers. */
internal class FilmIdentity(val userAgent: String, val headers: Map<String, String>)

/**
 * The request Media3's `DefaultHttpDataSource` makes (same stack, same headers, redirects followed between http and
 * https), so that a server sees no difference, with what that class lacks: it can be ended from another thread. A read
 * waiting for a silent server otherwise holds the account's one connection for 20 s after a jump or a change of film.
 */
@OptIn(UnstableApi::class)
internal class FilmConnection(private val spec: DataSpec, private val identity: FilmIdentity) : FilmStream {
    @Volatile private var connection: HttpURLConnection? = null

    @Volatile private var aborted = false
    private var input: InputStream? = null

    /** The bytes this answer still has to give; -1 when it does not say. */
    private var left = -1L
    private var toSkip = 0L

    override fun open(): FilmStream.Opened = try {
        ask()
    } catch (error: HttpDataSourceException) {
        close()
        throw error
    } catch (error: IOException) {
        close()
        throw HttpDataSourceException.createForIOException(error, spec, HttpDataSourceException.TYPE_OPEN)
    } catch (error: Exception) {
        // An address or a header the system refuses: an error of the film, as any other.
        close()
        throw HttpDataSourceException.createForIOException(IOException(error), spec, HttpDataSourceException.TYPE_OPEN)
    }

    private fun ask(): FilmStream.Opened {
        val answer = follow()
        val status = answer.responseCode
        val headers = answer.headerFields.filterKeys { it != null }
        val uri = Uri.parse(answer.url.toString())
        val contentRange = answer.getHeaderField("Content-Range")
        if (status !in 200..299) {
            if (status == 416 && spec.position == HttpUtil.getDocumentSize(contentRange)) {
                left = 0
                return FilmStream.Opened(spec.position, true, uri, headers)
            }
            // The start of the error page, for its message: some never end.
            val body = runCatching {
                answer.errorStream?.use { page -> ByteArray(ERROR_BYTES).let { it.copyOf(page.read(it).coerceAtLeast(0)) } }
            }.getOrNull()
            val cause = if (status == 416) DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE) else null
            throw InvalidResponseCodeException(status, answer.responseMessage, cause, headers, spec, body ?: ByteArray(0))
        }
        // Packed although it was asked not to be: unpacked, as Media3 does, and its length is not the film's.
        val packed = "gzip".equals(answer.getHeaderField("Content-Encoding"), ignoreCase = true)
        input = if (packed) GZIPInputStream(answer.inputStream) else answer.inputStream
        // Where the answer starts: not always where it was asked to.
        val first = when (status) {
            200 -> 0
            else -> contentRange?.let(RANGE_START::find)?.groupValues?.get(1)?.toLongOrNull() ?: spec.position
        }
        if (first > spec.position) throw IOException("Asked for ${spec.position}, given $first")
        toSkip = spec.position - first
        val ranged = toSkip == 0L
        left = if (packed) UNKNOWN else HttpUtil.getContentLength(answer.getHeaderField("Content-Length"), contentRange)
        val total = when {
            left == UNKNOWN -> UNKNOWN
            else -> maxOf(first + left, HttpUtil.getDocumentSize(contentRange))
        }
        val resumable = contentRange != null || "bytes".equals(answer.getHeaderField("Accept-Ranges")?.trim(), ignoreCase = true)
        return FilmStream.Opened(total, ranged, uri, headers, resumable && !packed)
    }

    private fun follow(): HttpURLConnection {
        var url = URL(spec.uri.toString())
        repeat(MAX_REDIRECTS + 1) {
            val answer = connect(url)
            if (answer.responseCode !in REDIRECTS) return answer
            val location = answer.getHeaderField("Location") ?: throw IOException("Redirect without a place")
            answer.disconnect()
            url = URL(url, location)
            if (url.protocol != "http" && url.protocol != "https") throw IOException("Redirect to another protocol")
        }
        throw NoRouteToHostException("Too many redirects")
    }

    private fun connect(url: URL): HttpURLConnection {
        val asked = url.openConnection() as HttpURLConnection
        asked.connectTimeout = CONNECT_TIMEOUT_MS
        asked.readTimeout = READ_TIMEOUT_MS
        (identity.headers + spec.httpRequestHeaders).forEach { (name, value) -> asked.setRequestProperty(name, value) }
        HttpUtil.buildRangeRequestHeader(spec.position, C.LENGTH_UNSET.toLong())?.let { asked.setRequestProperty("Range", it) }
        asked.setRequestProperty("User-Agent", identity.userAgent)
        asked.setRequestProperty("Accept-Encoding", "identity")
        asked.instanceFollowRedirects = false
        connection = asked
        if (aborted) throw closed()
        asked.connect()
        return asked
    }

    override fun skip(scratch: ByteArray, passed: (Int) -> Unit) {
        while (toSkip > 0) {
            val count = receive(scratch, toSkip)
            if (count < 0) {
                throw HttpDataSourceException(spec, PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE, HttpDataSourceException.TYPE_OPEN)
            }
            toSkip -= count
            passed(count)
        }
    }

    override fun read(buffer: ByteArray, most: Int): Int = receive(buffer, most.toLong())

    private fun receive(buffer: ByteArray, most: Long): Int {
        if (left == 0L) return -1
        try {
            val stream = input
            if (aborted || stream == null) throw closed()
            val count = stream.read(buffer, 0, minOf(most, buffer.size.toLong(), if (left > 0) left else Long.MAX_VALUE).toInt())
            if (count < 0 && left > 0) throw EOFException("Cut with $left bytes to come")
            if (count > 0 && left > 0) left -= count
            return count
        } catch (error: Exception) {
            // A connection ended from another thread fails in ways of its own.
            throw HttpDataSourceException.createForIOException(error as? IOException ?: IOException(error), spec, HttpDataSourceException.TYPE_READ)
        }
    }

    /** The connection first: closing the stream alone reads on for a moment, to keep it for another request. */
    override fun close() {
        runCatching { connection?.disconnect() }
        runCatching { input?.close() }
        input = null
        connection = null
    }

    override fun abort() {
        aborted = true
        runCatching { connection?.disconnect() }
    }

    private fun closed() = IOException("Closed")

    private companion object {
        const val UNKNOWN = -1L
        const val CONNECT_TIMEOUT_MS = 15_000
        const val READ_TIMEOUT_MS = 20_000
        const val MAX_REDIRECTS = 20
        const val ERROR_BYTES = 4_096
        val RANGE_START = Regex("""bytes\s+(\d+)-""", RegexOption.IGNORE_CASE)
        val REDIRECTS = setOf(300, 301, 302, 303, 307, 308)
    }
}
