package com.markedoe.ondo.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import com.markedoe.ondo.core.library.FilmVersions
import com.markedoe.ondo.core.library.VersionTag
import com.markedoe.ondo.core.model.PictureRange
import com.markedoe.ondo.core.model.StreamSpecs
import com.markedoe.ondo.data.ItemKind
import com.markedoe.ondo.data.OndoState
import com.markedoe.ondo.diagnostics.StreamWords
import com.markedoe.ondo.diagnostics.Title
import com.markedoe.ondo.diagnostics.Word
import com.markedoe.ondo.ui.UiMappers

/**
 * What the app said of the title that plays next to what its stream really holds, for Live diagnostics
 * (`playback.match`, docs/DIAGNOSTICS.md). Off the main thread: it reads the catalogue.
 */
@OptIn(UnstableApi::class)
internal object PlaybackMatch {
    /**
     * [state] as it was before the player measured this stream: what the title's page showed. [why]: what chose the
     * sound and subtitles ("viewer", "remembered", "setting", "stream").
     */
    fun of(state: OndoState, request: PlayRequest, tracks: Tracks, why: String, switched: Boolean): Array<Pair<String, Any?>> {
        val parts = request.progressKey?.split('|').orEmpty()
        val id = parts.getOrNull(2).orEmpty()
        val movie = if (parts.getOrNull(1) == ItemKind.MOVIE.name) UiMappers.movie(state, id) else null
        val series = if (parts.getOrNull(1) == ItemKind.SERIES.name) UiMappers.series(state, id) else null
        val channel = request.channelId?.let { wanted -> state.content.channels.firstOrNull { it.id == wanted } }
        val versions = movie?.let { UiMappers.visibleVersions(state, it, UiMappers.filmsIfReady(state)) }.orEmpty()
        val name = movie?.name ?: series?.name ?: channel?.name ?: request.title
        val categoryId = movie?.categoryId ?: series?.categoryId ?: channel?.categoryId
        val category = with(state.content) { if (movie != null) movieCategories else if (series != null) seriesCategories else liveCategories }
            .firstOrNull { it.id == categoryId }?.name
        val place = versions.indexOfFirst { it.id == id }
        val tags = if (versions.size > 1 && place >= 0) {
            FilmVersions.labelTags(versions, FilmVersions.categoryNames(state.content.movieCategories))[place]
        } else {
            FilmVersions.labelTags(name, category)
        }
        val shown = movie?.let { UiMappers.streamSpecs(state, it.id) }
        val found = MeasuredTracks.specs(tracks)
        val audio = formats(tracks, C.TRACK_TYPE_AUDIO)
        val text = formats(tracks, C.TRACK_TYPE_TEXT)
        val choice = movie?.takeIf { versions.size > 1 }?.let { UiMappers.defaultChoice(state, it, versions) }
        return arrayOf(
            "title" to Title(request.title), "subtitle" to request.subtitle?.let { Title(it) }, "name" to Title(name), "category" to category?.let { Title(it) },
            "switched" to switched, "versions" to versions.size,
            "chip" to movie?.takeIf { versions.size > 1 }?.let { UiMappers.versionChoices(state, versions).firstOrNull { choice -> id in choice }?.label }?.let { Title(it) },
            "playsFirst" to choice?.let { it.first.id == id }, "firstWhy" to choice?.second,
            "shown" to movie?.let { UiMappers.specBadges(state, it, versions).first.map { badge -> Title(badge) } },
            "shownFrom" to movie?.let { UiMappers.specSource(state, it.id)?.name ?: "NAME" }?.let { Word(it) },
            "labels" to tags,
            "found" to found?.let {
                mapOf(
                    "width" to it.width, "height" to it.height, "quality" to it.resolution?.let(::Word), "range" to it.range, "codec" to it.videoCodec?.let(::Word),
                    "sound" to it.soundLayout?.let(::Word), "soundCodec" to it.audioCodec?.let(::Word), "atmos" to it.atmos, "dolbyVisionProfile" to it.dolbyVisionProfile,
                )
            },
            "audio" to audio.take(LISTED).map(::line), "audioTracks" to audio.size,
            "text" to text.take(LISTED).map(::line), "textTracks" to text.size,
            "tracksWhy" to Word(why),
            "mismatch" to mismatches(tags, shown, found, audio.map { it.format.language }, text.map { it.format.language }).map(::Word),
        )
    }

    private class Track(val format: Format, val selected: Boolean, val supported: Boolean)

    private fun formats(tracks: Tracks, type: Int): List<Track> = tracks.groups.filter { it.type == type }.flatMap { group ->
        (0 until group.length).map { Track(group.getTrackFormat(it), group.isTrackSelected(it), group.isTrackSupported(it)) }
    }

    /** A track's language, codec, channels (a sound's), what it is, and the provider's own name of it. */
    private fun line(track: Track): List<Any?> = with(track.format) {
        listOf(
            StreamWords.language(language).orEmpty(),
            Title(TrackChoices.codec(sampleMimeType) ?: TrackChoices.subtitleFormat(this) ?: StreamWords.mime(sampleMimeType).orEmpty()),
            channelCount.takeIf { it > 0 } ?: "",
            Word(
                listOfNotNull(
                    "selected".takeIf { track.selected },
                    "unsupported".takeIf { !track.supported },
                    "default".takeIf { selectionFlags and C.SELECTION_FLAG_DEFAULT != 0 },
                    "forced".takeIf { selectionFlags and C.SELECTION_FLAG_FORCED != 0 },
                    "commentary".takeIf { roleFlags and C.ROLE_FLAG_COMMENTARY != 0 },
                ).joinToString(" "),
            ),
            Title(label.orEmpty(), NAME_LENGTH),
        )
    }

    /**
     * Where [tags] (read from the name) or [shown] (measured before, or the provider's) disagree with what was [found].
     * "Unsaid": found, and nothing said it. A language the stream does not name is no disagreement ("languageUnknown").
     */
    fun mismatches(tags: List<VersionTag>, shown: StreamSpecs?, found: StreamSpecs?, audio: List<String?>, text: List<String?>): List<String> = buildList {
        val quality = found?.resolution
        if (quality != null) {
            val said = when {
                VersionTag.UHD in tags -> setOf("4K")
                VersionTag.FHD in tags -> setOf("1080p")
                // Providers say HD for either.
                VersionTag.HD in tags -> setOf("720p", "1080p")
                VersionTag.SD in tags -> setOf("SD")
                else -> null
            }
            if (said != null && quality !in said) add("quality")
            if (shown?.resolution != null && shown.resolution != quality) add("qualityShown")
            if (said == null && shown?.resolution == null && quality == "4K") add("qualityUnsaid")
        }
        val range = found?.range
        if (range != null) {
            val wide = range != PictureRange.SDR
            if (VersionTag.DOLBY_VISION in tags && range != PictureRange.DOLBY_VISION || VersionTag.HDR in tags && !wide) add("range")
            if (shown?.range != null && shown.range != range) add("rangeShown")
            if (wide && shown?.range == null && VersionTag.HDR !in tags && VersionTag.DOLBY_VISION !in tags) add("rangeUnsaid")
        }
        if (found?.videoCodec != null && VersionTag.HEVC in tags && found.videoCodec != "HEVC") add("codec")
        if (shown?.channels != null && found?.channels != null && shown.channels != found.channels) add("sound")
        if (shown?.atmos == true && found != null && !found.atmos) add("atmos")
        if (audio.isNotEmpty()) {
            val spoken = languages(audio)
            val said = tags.mapNotNullTo(HashSet()) { LANGUAGES[it] }
            if (said.isNotEmpty() && spoken.isEmpty()) add("languageUnknown")
            if (said.isNotEmpty() && spoken.isNotEmpty() && said.none { it in spoken }) add("language")
            if (VersionTag.MULTI in tags && audio.size < 2) add("multi")
        }
        // They may be in the picture itself.
        if (VersionTag.VOSTFR in tags && "fr" !in languages(text) || VersionTag.VOST in tags && text.isEmpty()) add("subtitles")
    }

    private fun languages(tracks: List<String?>): Set<String> =
        tracks.mapNotNullTo(HashSet()) { language -> language?.substringBefore('-')?.lowercase()?.takeIf { it.isNotBlank() && it != C.LANGUAGE_UNDETERMINED } }

    private val LANGUAGES = mapOf(
        VersionTag.VF to "fr", VersionTag.VFF to "fr", VersionTag.VFQ to "fr", VersionTag.VFI to "fr", VersionTag.ENGLISH to "en", VersionTag.SPANISH to "es",
        VersionTag.GERMAN to "de", VersionTag.ITALIAN to "it", VersionTag.PORTUGUESE to "pt", VersionTag.ARABIC to "ar",
    )

    /** The tracks of a type that are listed, and how much of a track's name: an event holds 4 KiB. */
    private const val LISTED = 10
    private const val NAME_LENGTH = 30
}
