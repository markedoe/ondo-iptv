import SwiftUI
import IPTVCore

enum VideoAspect: String, Codable, CaseIterable, Identifiable {
    case fit, fill, stretch

    var id: String { rawValue }

    var label: LocalizedStringKey {
        switch self {
        case .fit: return "Fit"
        case .fill: return "Fill (crop)"
        case .stretch: return "Stretch"
        }
    }

    var systemImage: String {
        switch self {
        case .fit: return "rectangle.arrowtriangle.2.inward"
        case .fill: return "rectangle.arrowtriangle.2.outward"
        case .stretch: return "arrow.left.and.right.square"
        }
    }

    var next: VideoAspect {
        let all = Self.allCases
        return all[(all.firstIndex(of: self)! + 1) % all.count]
    }
}

enum PosterSort: String, Codable, CaseIterable, Identifiable {
    case playlist, name, recent, release, rating

    var id: String { rawValue }

    var label: LocalizedStringKey {
        switch self {
        case .playlist: return "Playlist order"
        case .name: return "Name"
        case .recent: return "Recently added"
        case .release: return "Release date"
        case .rating: return "Rating"
        }
    }
}

/// User preferences, persisted as JSON.
struct AppSettings: Codable, Equatable {
    var activePlaylistID: UUID?
    var showChannelNumbers = true
    var autoplayLastChannel = false
    var resumePlayback = true
    var autoRetryStreams = true
    var defaultAspect: VideoAspect = .fit
    var parentalControlEnabled = false
    var lockAdultCategoriesAutomatically = true
    var epgDaysAhead = 3
    var posterSort: PosterSort = .playlist
    /// The sound and subtitle languages the player learned before each profile had its own and each title kept its
    /// tracks (docs/TRACKS.md): read only as the main profile's languages until it sets some (`profileTrackDefaults`).
    var preferredAudioLanguage: String?
    var preferredSubtitleLanguage: String?
    var subtitlesEnabled = false
    var playerEngine: PlayerEngine = .automatic
    /// Seconds of buffer for live channels and for films and episodes; 0 is automatic (`PlaybackBuffer`).
    var liveBuffer = 0
    var vodBuffer = 0
    var activeProfileID: UUID?
    /// The profile ticked "Always open this profile": opened at launch without asking who is watching.
    var launchProfileID: UUID?
    var landscapeForLive = false
    var landscapeForVOD = true
    var hasCompletedOnboarding = false
    /// Minutes before the start of a programme a reminder is delivered.
    var reminderLeadMinutes = 2
    /// Addic7ed needs no account, and is searched only once the user turns it on. A new name: the former setting
    /// (`addic7edSubtitles`) was on by default, so it records no choice and is not read.
    var addic7edOptIn = false
    /// Languages of the last subtitle search (ISO 639-1), preferred first.
    var subtitleSearchLanguages: [String] = []
    /// Playlists whose "show only your languages?" suggestion was answered or dismissed.
    var dismissedTagSuggestions: Set<UUID> = []
    /// Newer awards and festival selections downloaded once a week (see `AwardsUpdate`).
    var updateAwards = true
    var awardsCheckedAt: Date?
    /// Movies the viewer has finished are left out where movies are browsed (not of search, My List or collections).
    var hideWatchedMovies = false
    /// A film's or a series' versions (4K, HD, VOSTFR…) shown as one title with its versions on its page (`FilmVersions`,
    /// `SeriesVersions`); off: each stream as the playlist lists it.
    var groupVersions = true
    /// The versions the viewer chose on movie pages, the latest first (`maxChosenVersions` at most): a film's page and
    /// card start from the one chosen last. Kept on this device only (settings are not synced).
    var chosenVersions: [String] = []
    static let maxChosenVersions = 200
    /// The versions the viewer chose on series pages, the latest first (`maxChosenVersions` at most): a series' page and
    /// card start from the one chosen last. Apart from `chosenVersions`: a series and a movie can share an id. This device
    /// only.
    var chosenSeriesVersions: [String] = []
    /// Sync with Ondo on the other devices of the local network (docs/SYNC.md): off until the viewer turns it on, on
    /// each device. The device's sync ID is kept apart (`SyncState`), not here.
    var syncOnLocalNetwork = false

    init() {}

    // Tolerant decoding: new settings added in updates must not reset the others, and settings removed in updates
    // (the former "appearance" choice) are ignored when an older file still holds them.
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        let d = AppSettings()
        activePlaylistID = try c.decodeIfPresent(UUID.self, forKey: .activePlaylistID)
        showChannelNumbers = (try? c.decodeIfPresent(Bool.self, forKey: .showChannelNumbers)) ?? d.showChannelNumbers
        autoplayLastChannel = (try? c.decodeIfPresent(Bool.self, forKey: .autoplayLastChannel)) ?? d.autoplayLastChannel
        resumePlayback = (try? c.decodeIfPresent(Bool.self, forKey: .resumePlayback)) ?? d.resumePlayback
        autoRetryStreams = (try? c.decodeIfPresent(Bool.self, forKey: .autoRetryStreams)) ?? d.autoRetryStreams
        defaultAspect = (try? c.decodeIfPresent(VideoAspect.self, forKey: .defaultAspect)) ?? d.defaultAspect
        parentalControlEnabled = (try? c.decodeIfPresent(Bool.self, forKey: .parentalControlEnabled)) ?? d.parentalControlEnabled
        lockAdultCategoriesAutomatically = (try? c.decodeIfPresent(Bool.self, forKey: .lockAdultCategoriesAutomatically)) ?? d.lockAdultCategoriesAutomatically
        epgDaysAhead = (try? c.decodeIfPresent(Int.self, forKey: .epgDaysAhead)) ?? d.epgDaysAhead
        posterSort = (try? c.decodeIfPresent(PosterSort.self, forKey: .posterSort)) ?? d.posterSort
        preferredAudioLanguage = try? c.decodeIfPresent(String.self, forKey: .preferredAudioLanguage)
        preferredSubtitleLanguage = try? c.decodeIfPresent(String.self, forKey: .preferredSubtitleLanguage)
        subtitlesEnabled = (try? c.decodeIfPresent(Bool.self, forKey: .subtitlesEnabled)) ?? d.subtitlesEnabled
        playerEngine = (try? c.decodeIfPresent(PlayerEngine.self, forKey: .playerEngine)) ?? d.playerEngine
        liveBuffer = (try? c.decodeIfPresent(Int.self, forKey: .liveBuffer)) ?? d.liveBuffer
        vodBuffer = (try? c.decodeIfPresent(Int.self, forKey: .vodBuffer)) ?? d.vodBuffer
        activeProfileID = try? c.decodeIfPresent(UUID.self, forKey: .activeProfileID)
        launchProfileID = try? c.decodeIfPresent(UUID.self, forKey: .launchProfileID)
        landscapeForLive = (try? c.decodeIfPresent(Bool.self, forKey: .landscapeForLive)) ?? d.landscapeForLive
        landscapeForVOD = (try? c.decodeIfPresent(Bool.self, forKey: .landscapeForVOD)) ?? d.landscapeForVOD
        hasCompletedOnboarding = (try? c.decodeIfPresent(Bool.self, forKey: .hasCompletedOnboarding)) ?? d.hasCompletedOnboarding
        reminderLeadMinutes = (try? c.decodeIfPresent(Int.self, forKey: .reminderLeadMinutes)) ?? d.reminderLeadMinutes
        addic7edOptIn = (try? c.decodeIfPresent(Bool.self, forKey: .addic7edOptIn)) ?? d.addic7edOptIn
        subtitleSearchLanguages = (try? c.decodeIfPresent([String].self, forKey: .subtitleSearchLanguages)) ?? d.subtitleSearchLanguages
        dismissedTagSuggestions = (try? c.decodeIfPresent(Set<UUID>.self, forKey: .dismissedTagSuggestions)) ?? d.dismissedTagSuggestions
        updateAwards = (try? c.decodeIfPresent(Bool.self, forKey: .updateAwards)) ?? d.updateAwards
        awardsCheckedAt = try? c.decodeIfPresent(Date.self, forKey: .awardsCheckedAt)
        hideWatchedMovies = (try? c.decodeIfPresent(Bool.self, forKey: .hideWatchedMovies)) ?? d.hideWatchedMovies
        groupVersions = (try? c.decodeIfPresent(Bool.self, forKey: .groupVersions)) ?? d.groupVersions
        chosenVersions = (try? c.decodeIfPresent([String].self, forKey: .chosenVersions)) ?? d.chosenVersions
        chosenSeriesVersions = (try? c.decodeIfPresent([String].self, forKey: .chosenSeriesVersions)) ?? d.chosenSeriesVersions
        syncOnLocalNetwork = (try? c.decodeIfPresent(Bool.self, forKey: .syncOnLocalNetwork)) ?? d.syncOnLocalNetwork
    }
}
