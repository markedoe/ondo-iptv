package com.markedoe.ondo.data

import com.markedoe.ondo.core.sync.SyncKey
import com.markedoe.ondo.core.sync.SyncRows
import kotlinx.serialization.Serializable

/** A playlist as the user configured it (credentials stay in the app's private storage). */
@Serializable
data class SavedPlaylist(
    val id: String,
    val name: String,
    /** M3U link, or the Xtream server address. */
    val url: String,
    val username: String? = null,
    val password: String? = null,
    val epgUrl: String? = null,
    val addedAt: Long = 0,
    /** When it was added or last edited, for sync; 0 for playlists saved before sync (then [addedAt]). */
    val updatedAt: Long = 0,
) {
    val isXtream: Boolean get() = username != null && password != null
}

/** Order of the movie and series grids. */
@Serializable
enum class PosterSort { PLAYLIST, NAME, RECENT, RELEASE, RATING }

/** How the picture fills the screen: whole with bars, cropped to fill, or stretched. */
@Serializable
enum class VideoScale { FIT, FILL, STRETCH }

/** How large subtitles are, against the size Android's caption settings give them. */
@Serializable
enum class SubtitleSize(val scale: Float) { SMALL(0.75f), NORMAL(1f), LARGE(1.3f), EXTRA_LARGE(1.6f) }

/** Versions remembered at most in [AppSettings.chosenVersions]. */
const val MAX_CHOSEN_VERSIONS = 200

@Serializable
data class AppSettings(
    val activePlaylistId: String? = null,
    /** Categories that look adult (see `AdultContentDetector`) are hidden unless this is on. */
    val showAdultCategories: Boolean = false,
    val posterSort: PosterSort = PosterSort.PLAYLIST,
    /** Playlists whose "show only your languages?" suggestion was answered or dismissed. */
    val dismissedTagSuggestions: Set<String> = emptySet(),
    /** Newer awards and festival selections downloaded once a week (see [AwardsDownload]). */
    val updateAwards: Boolean = true,
    val awardsCheckedAt: Long = 0,
    /** While Ondo is open, what TMDb says about the new and best rated titles is fetched ahead (see `OndoViewModel.prepareAhead`). */
    val prepareAhead: Boolean = false,
    /** Seconds the player gathers before it shows a live channel, and a movie or an episode; 0 is automatic (see `PlaybackBuffer`). */
    val liveBuffer: Int = 0,
    val vodBuffer: Int = 0,
    /** On a TV before Android 12, the screen follows a film's frame rate (`FrameRateMatching`): it goes black a moment. */
    val matchFrameRate: Boolean = false,
    /**
     * The external storage a film's reserve goes on on once the memory is full, which wears it (`CardStorage.id`); null: none,
     * the setting is off. This device only.
     */
    val reserveStorage: String? = null,
    /** Hours after which the playlist in use is downloaded again when Ondo opens or comes back; 0: only when asked. */
    val autoRefreshHours: Int = 24,
    /** Movies finished (see [WatchEntry.isFinished]) left out where the viewer browses movies; search and My List keep them. */
    val hideWatchedMovies: Boolean = false,
    /**
     * A film's or a series' versions (4K, HD, VOSTFR…) shown as one title with its versions on its page (`FilmVersions`,
     * `SeriesVersions`); off: each stream as the playlist lists it.
     */
    val groupVersions: Boolean = true,
    /**
     * The versions the viewer chose on movie pages, the latest first ([MAX_CHOSEN_VERSIONS] at most): a film's page and
     * card play the one chosen last. Kept on this device only (sync does not carry settings).
     */
    val chosenVersions: List<String> = emptyList(),
    /**
     * The versions the viewer chose on series pages, the latest first ([MAX_CHOSEN_VERSIONS] at most): a series' card and
     * page open the one chosen last. Apart from [chosenVersions]: a series and a movie can share an id. This device only.
     */
    val chosenSeriesVersions: List<String> = emptyList(),
    /** Sync with Ondo on other devices of the local network (docs/SYNC.md); off until the viewer turns it on. */
    val syncOnLocalNetwork: Boolean = false,
    /** This installation's ID for sync, made once. */
    val syncDeviceId: String = "",
    /** The latest time sync dated or received here (`SyncClock.last`, docs/SYNC.md "Clocks"); 0 before any. */
    val syncClock: Long = 0,
    /**
     * The sound and subtitle languages the player learned from the viewer's choices before each profile had its own and
     * each title kept its tracks (docs/TRACKS.md): read only as the main profile's languages until it sets some.
     */
    val preferredAudioLanguage: String? = null,
    val preferredSubtitleLanguage: String? = null,
    val subtitlesOn: Boolean = false,
    /** The aspect ratio last chosen in the player, kept for the next videos. */
    val videoScale: VideoScale = VideoScale.FIT,
    /** The subtitle size last chosen in the player, kept for the next videos. */
    val subtitleSize: SubtitleSize = SubtitleSize.NORMAL,
    /**
     * The keys of outside services saved in Settings (the viewer's TMDb token), each with the time it was saved; sync
     * carries them (docs/SYNC.md), the keys of services this version does not know included.
     */
    val serviceKeys: List<SyncKey> = emptyList(),
    /**
     * Where the order of the rows was kept before it was each profile's ([LibraryState.rowOrders]): read once, moved to the
     * main profile's library with its time (docs/PROFILES.md, "Migration"), then emptied.
     */
    val rowOrders: List<SyncRows> = emptyList(),
    /** The profile open now (docs/PROFILES.md); null: the main one. */
    val activeProfileId: String? = null,
    /** The profile ticked "Always open this profile": opened at launch without asking who is watching. */
    val launchProfileId: String? = null,
    /** Wrong profile PINs in a row, and the time before which no PIN is checked ([com.markedoe.ondo.core.model.Profile.pinDelayMs]). */
    val pinFailures: Int = 0,
    val pinRetryAt: Long = 0,
    /** The one-time match of profiles of the same name made apart was done (the first profiles received by sync). */
    val profilesMatched: Boolean = false,
) {
    /** The viewer's TMDb token (or API Key), typed here or arrived by sync. */
    val tmdbToken: String?
        get() = serviceKeys.firstOrNull { it.service == SyncKey.TMDB }?.value?.takeIf { it.isNotBlank() }
}
