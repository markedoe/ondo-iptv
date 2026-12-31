package com.markedoe.ondo.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import com.markedoe.ondo.diagnostics.DiagEvent
import com.markedoe.ondo.diagnostics.DiagnosticsSink

/**
 * A live HLS channel whose address redirects: Media3 reloads the playlist from the address it was led to, never from the
 * channel's own (`DefaultHlsPlaylistTracker`: a playlist's address is the one after the redirects). That address may
 * hold for a while only: the server then refuses every reload (HTTP 406, 403…), and the channel stops once its buffer is
 * played. Here a refused reload (4xx) asks the channel's own address again, in the same request: the server leads to a
 * new address, the next reloads go to it, and the player sees neither an error nor a cut.
 *
 * One per player, over its HTTP source. Only playlists that were redirected are concerned; when the channel's own address
 * refuses too, its answer is the error, and each later try asks that address alone.
 */
@OptIn(UnstableApi::class)
internal class RedirectedPlaylists(private val http: DataSource.Factory, private val diagnostics: DiagnosticsSink = DiagnosticsSink.None) : DataSource.Factory {
    /** The address first asked, by each address it led to; the latest [KEPT] ones. */
    private val origins = object : LinkedHashMap<Uri, Uri>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Uri, Uri>?): Boolean = size > KEPT
    }

    /** Where each first address led last; none once that place refused. */
    private val places = HashMap<Uri, Uri>()

    override fun createDataSource(): DataSource = Source(http.createDataSource())

    @Synchronized private fun origin(uri: Uri): Uri? = origins[uri]

    @Synchronized private fun place(origin: Uri): Uri? = places[origin]

    @Synchronized private fun refused(origin: Uri) {
        places.remove(origin)
    }

    @Synchronized private fun led(origin: Uri, place: Uri) {
        origins[place] = origin
        places[origin] = place
        places.keys.retainAll(origins.values.toSet())
    }

    private inner class Source(private val http: DataSource) : DataSource {
        override fun open(dataSpec: DataSpec): Long {
            val origin = origin(dataSpec.uri) ?: return ask(dataSpec, dataSpec.uri)
            val place = place(origin)
            if (place != null) {
                try {
                    return ask(dataSpec.at(place), origin)
                } catch (error: HttpDataSource.InvalidResponseCodeException) {
                    if (error.responseCode !in 400..499) throw error
                    refused(origin)
                    http.close()
                    if (diagnostics.isOn) diagnostics.event(DiagEvent.PLAYLIST_ASKED_AGAIN, "http" to error.responseCode)
                }
            }
            return ask(dataSpec.at(origin), origin)
        }

        /** Asks [dataSpec]; a playlist found somewhere else than [origin] is remembered. */
        private fun ask(dataSpec: DataSpec, origin: Uri): Long {
            val length = http.open(dataSpec)
            val place = http.uri
            if (place != null && place != origin && (isPlaylist(origin) || isPlaylist(place))) led(origin, place)
            return length
        }

        private fun DataSpec.at(uri: Uri): DataSpec = if (uri == this.uri) this else withUri(uri)

        private fun isPlaylist(uri: Uri): Boolean = uri.path?.endsWith(".m3u8", ignoreCase = true) == true

        override fun addTransferListener(transferListener: TransferListener) = http.addTransferListener(transferListener)
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = http.read(buffer, offset, length)
        override fun getUri(): Uri? = http.uri
        override fun getResponseHeaders(): Map<String, List<String>> = http.responseHeaders
        override fun close() = http.close()
    }

    private companion object {
        const val KEPT = 16
    }
}
