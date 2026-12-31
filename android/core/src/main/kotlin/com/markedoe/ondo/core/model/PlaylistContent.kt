package com.markedoe.ondo.core.model

import kotlinx.serialization.Serializable

/**
 * Everything a playlist contains, as cached on disk. Two are equal only when they are the same object: the app's state
 * and the screens compare the catalogue they hold at every change, on the main thread, and title by title a large
 * catalogue against its nearly identical refresh took over a second. Compare their lists to compare what they hold.
 */
@Serializable
data class PlaylistContent(
    val channels: List<Channel> = emptyList(),
    val movies: List<Movie> = emptyList(),
    val series: List<Series> = emptyList(),
    val liveCategories: List<MediaCategory> = emptyList(),
    val movieCategories: List<MediaCategory> = emptyList(),
    val seriesCategories: List<MediaCategory> = emptyList(),
    /** Guide URLs advertised by the source (M3U `url-tvg`, Xtream `xmltv.php`). */
    val providerEpgUrls: List<String> = emptyList(),
    val account: AccountInfo? = null,
    /** When the content was downloaded, epoch millis (0 = unknown). */
    val fetchedAt: Long = 0L,
    /**
     * What each list came from (an Xtream panel's answer, by its action): a digest of the answer and of how it is read.
     * The same answer again is not read again. Empty for the sources read in one piece.
     */
    val digests: Map<String, String> = emptyMap(),
) {
    val isEmpty: Boolean
        get() = channels.isEmpty() && movies.isEmpty() && series.isEmpty()

    fun categories(type: ContentType): List<MediaCategory> = when (type) {
        ContentType.LIVE -> liveCategories
        ContentType.MOVIE -> movieCategories
        ContentType.SERIES -> seriesCategories
    }

    fun count(type: ContentType): Int = when (type) {
        ContentType.LIVE -> channels.size
        ContentType.MOVIE -> movies.size
        ContentType.SERIES -> series.size
    }

    /** Channels renamed / renumbered by the user. A renamed channel keeps its original name for guide matching. */
    fun applying(edits: Map<String, ChannelEdit>): PlaylistContent {
        if (edits.isEmpty()) return this
        return copy(
            channels = channels.map { channel ->
                val edit = edits[channel.id] ?: return@map channel
                var updated = channel
                val name = edit.name
                if (!name.isNullOrEmpty() && name != channel.name) {
                    updated = updated.copy(epgName = channel.epgName ?: channel.name, name = name)
                }
                if (edit.number != null) updated = updated.copy(number = edit.number)
                updated
            },
        )
    }

    /**
     * Whether the lists are the very ones of [other] (`PlaylistContent.reusing`): the same catalogue downloaded again, but
     * for its time and the account's figures. By identity: no title is compared.
     */
    fun holdsSameAs(other: PlaylistContent): Boolean =
        channels === other.channels && movies === other.movies && series === other.series &&
            liveCategories === other.liveCategories && movieCategories === other.movieCategories &&
            seriesCategories === other.seriesCategories && providerEpgUrls === other.providerEpgUrls

    override fun equals(other: Any?): Boolean = this === other

    override fun hashCode(): Int = System.identityHashCode(this)

    companion object {
        val EMPTY = PlaylistContent()
    }
}
