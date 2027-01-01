import SwiftUI
import IPTVCore
import Observation

enum LoadPhase: Equatable {
    case idle
    case loading(String)
    /// Nothing to show yet: it is downloaded once playback ends (`RefreshHold`).
    case waiting(String)
    case loaded
    case failed(message: String, attribution: ErrorAttribution)

    var isLoading: Bool {
        if case .loading = self { return true }
        return false
    }
}

extension ErrorAttribution {
    var label: String {
        switch self {
        case .provider: return String(localized: "Problem on the provider's side")
        case .network: return String(localized: "Network problem")
        case .app: return String(localized: "Problem in the app")
        }
    }

    var systemImage: String {
        switch self {
        case .provider: return "server.rack"
        case .network: return "wifi.exclamationmark"
        case .app: return "exclamationmark.triangle"
        }
    }
}

/// Lookup tables built off the main thread whenever a catalogue is loaded.
struct ContentIndex: Sendable {
    var channelsByCategory: [String: [Channel]] = [:]
    var moviesByCategory: [String: [Movie]] = [:]
    var seriesByCategory: [String: [Series]] = [:]
    var channelsByID: [String: Channel] = [:]
    var moviesByID: [String: Movie] = [:]
    var seriesByID: [String: Series] = [:]
    /// Versions of the same channel ("TV1 HD", "FR: TV1 FHD"…) for automatic failover.
    var channelsByMatchKey: [String: [Channel]] = [:]
    /// Channel id -> its key in `channelsByMatchKey` (channels that have other versions only): a zapping queue of
    /// thousands of channels is built without normalising every name.
    var matchKeyByChannelID: [String: String] = [:]
    var search = SearchEngine(content: .empty)
    /// The versions of the catalogue's films (4K, HD, VOSTFR…), grouped once per catalogue (`FilmVersions`).
    var films = FilmVersions.none()
    /// The versions of the catalogue's series (MULTI VFF, 4K, VOSTFR…), grouped once per catalogue (`SeriesVersions`).
    var shows = SeriesVersions.none()
    /// The language tag each title's and channel's own name starts with ("|PT| …"), for hidden languages.
    var titleTags = TitleTags()

    init() {}

    /// The build of a refresh stopped by playback ends early: its task is cancelled, and what it made is dropped
    /// (`AppModel.untilPlayback`).
    init(content: PlaylistContent) {
        channelsByCategory = Dictionary(grouping: content.channels, by: \.categoryID)
        moviesByCategory = Dictionary(grouping: content.movies, by: \.categoryID)
        seriesByCategory = Dictionary(grouping: content.series, by: \.categoryID)
        if Task.isCancelled { return }
        channelsByID = Dictionary(content.channels.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        moviesByID = Dictionary(content.movies.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        seriesByID = Dictionary(content.series.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        if Task.isCancelled { return }
        channelsByMatchKey = Dictionary(grouping: content.channels, by: { TextNormalizer.channelMatchKey($0.name) })
            .filter { $0.value.count > 1 && !$0.key.isEmpty }
        for (key, versions) in channelsByMatchKey {
            for channel in versions { matchKeyByChannelID[channel.id] = key }
        }
        if Task.isCancelled { return }
        search = SearchEngine(content: content)
        if Task.isCancelled { return }
        films = FilmVersions.of(content.movies)
        if Task.isCancelled { return }
        shows = SeriesVersions.of(content.series)
        if Task.isCancelled { return }
        titleTags = TitleTags(content: content)
    }
}

/// Global app state: playlists, the active catalogue, guide, library and playback sessions.
@MainActor
@Observable
final class AppModel {
    @ObservationIgnored let userStore: FileStore
    @ObservationIgnored let cacheStore: FileStore
    @ObservationIgnored let secrets: SecretStore
    @ObservationIgnored let reminderScheduler: ReminderScheduling
    /// The latest reminder sync; the next one waits for it (see `syncReminders`).
    @ObservationIgnored var reminderSync: Task<Void, Never>?
    @ObservationIgnored let http: URLSessionHTTPClient
    @ObservationIgnored let loader: PlaylistLoader

    private(set) var isReady = false
    private(set) var playlists: [Playlist] = []
    private(set) var settings = AppSettings()
    private(set) var library = UserLibrary()
    /// The collections shared with every profile (docs/PROFILES.md, "Shared lists"), apart from any profile's library: the
    /// same for every profile. Its document is `householdDocumentName`; what was deleted among them is in `sync.json`.
    var household = UserLibrary()
    /// Set by the profile actions and by sync (`AppModel+Sync`).
    var profiles: [Profile] = []
    /// Category locks are device-wide (parental control), not per profile.
    private(set) var lockedCategoryKeys: Set<String> = []
    /// "Who's watching?" screen at launch when several profiles exist.
    var needsProfileSelection = false

    private(set) var content = PlaylistContent.empty
    /// The playlist `content` belongs to, nil without a catalogue. Not always the active one: that one changes first (its
    /// catalogue is being read, or waits for playback to end).
    private(set) var contentPlaylistID: UUID?
    /// The catalogue as loaded, before the user's channel edits (kept to undo them).
    @ObservationIgnored private(set) var rawContent = PlaylistContent.empty
    private(set) var index = ContentIndex()
    /// What the hidden languages leave out by name, kept per catalogue (`TitleTags.id`) and hidden tags (`exclusions`),
    /// with or without the titles described in them (`plotLanguages`, once built).
    @ObservationIgnored var hiddenByNameCache: (id: UUID, tags: Set<String>, withPlots: Bool, hidden: HiddenTitles)? = nil
    /// The titles of categories of no language by the language of their description, for the catalogue `TitleTags.id`:
    /// built off the main actor, and only once a hidden language needs it (`buildPlotLanguages`); the catalogue shows
    /// without waiting for it.
    var plotLanguages: (id: UUID, index: PlotLanguageIndex)? = nil
    @ObservationIgnored var plotLanguagesTask: Task<Void, Never>?
    @ObservationIgnored var plotLanguagesTaskID: UUID?
    /// Language and country tags of the catalogue's categories ("|PT| Filmes").
    private(set) var categoryTags = CategoryTagIndex()
    /// Awards and festival selections of the catalogue's movies, by movie id (bundled data, matched on the device).
    var movieAwards: [String: [AwardsCatalogue.Entry]] = [:]
    /// TV series awards of the catalogue's series, by series id (matched among awarded series only, never films).
    var seriesAwards: [String: [AwardsCatalogue.Entry]] = [:]
    @ObservationIgnored var awardsTask: Task<Void, Never>?
    /// Actors and directors of the series lists (movie lists give no cast), for search: built once the catalogue is
    /// on screen (`apply`). Read when a search runs, so not observed.
    @ObservationIgnored var peopleIndex = PeopleIndex()
    @ObservationIgnored var peopleTask: Task<Void, Never>?
    /// The catalogue's movies and series by their title key (`MetadataKey.title`): the titles of the local people index
    /// that this playlist has. Built with `peopleIndex`.
    @ObservationIgnored var catalogueByMetadataKey: [String: [ShowcaseItem]] = [:]
    /// TMDb's answers and the people index, kept between launches (AppModel+TMDbMetadata).
    @ObservationIgnored let metadataStore: any MetadataStoring
    /// What the screens show of it: titles read from the store or fetched, people's photos, the prefetch queue.
    let tmdbMetadata = TMDbMetadata()
    /// The optional tips of Settings, through the App Store (they unlock nothing), in every edition.
    let tips = TipJar(store: AppModel.tipStore)
    private(set) var epg = EPGIndex.empty
    private(set) var phase: LoadPhase = .idle
    private(set) var epgPhase: LoadPhase = .idle
    private(set) var isRefreshing = false
    /// Non-blocking error shown as a banner when a refresh fails but cached data is available.
    var bannerMessage: String?
    var isParentalUnlocked = false
    /// The Live TV category chosen this session (My List, All, Recently Watched or a category); nil until the viewer
    /// chooses one, and again after a profile or playlist change: Live TV then opens on `liveLandingID`.
    var liveChoiceID: String?

    /// Drives the full-screen player on iOS and the player windows on macOS.
    var playbackRequest: PlaybackSession?
    /// Channels watched side by side (iPad / Mac).
    let multiview = Multiview()
    /// Sync with Ondo on the other devices of the local network (AppModel+Sync, LocalSync); off until turned on.
    let localSync = LocalSync()
    /// This device's sync ID, playlist edit times and deletions (`sync.json`).
    @ObservationIgnored var syncState = SyncState()
    /// This device's clock for sync (docs/SYNC.md, "Clocks"): every change sync carries is dated by `syncStamp`.
    @ObservationIgnored var syncClock = SyncClock()
    /// The app is on screen (not in the background): sync runs only then.
    @ObservationIgnored var isInForeground = true
    /// Shows the multiview screen (full-screen cover on iPad, a window on Mac).
    var isMultiviewPresented = false
    /// Session kept alive while playing in Picture in Picture with the player UI closed.
    var pictureInPictureSession: PlaybackSession?
    /// Playback of a locked category reached without going through its lock (a reminder, a download, the last
    /// channel at launch): it waits for the parental PIN.
    var pendingLockedPlayback: PendingPlayback?
    /// "Play last channel at launch" waits for the profile to be chosen ("Who's watching?").
    @ObservationIgnored var autoplayPending = false
    @ObservationIgnored var sessions: [UUID: PlaybackSession] = [:]
    /// The rating prompt (docs/RATING.md, AppModel+RatePrompt): a title watched to the end and an error since the viewer
    /// was last back on a page, what this device keeps (read at the first title finished, nil until then), its read and
    /// the changes waiting for it, its writes, the clock, and each moment the root view may ask for the system's prompt.
    @ObservationIgnored var ratePromptFinishedTitle = false
    @ObservationIgnored var ratePromptFailed = false
    @ObservationIgnored var ratePromptState: RatePromptState?
    @ObservationIgnored var ratePromptLoad: Task<Void, Never>?
    @ObservationIgnored var ratePromptPendingChanges: [(RatePromptState) -> RatePromptState] = []
    @ObservationIgnored var ratePromptSave: Task<Void, Never>?
    @ObservationIgnored var ratePromptClock: () -> Date = Date.init
    var ratePromptMoment = 0
    /// Where other devices left an item playing here, received during its playback (by `playbackKey`): applied once
    /// it no longer plays, when it is the later (`applyParkedProgress`).
    @ObservationIgnored var parkedProgress: [String: HistoryEntry] = [:]
    /// The libraries of the profiles not open, by profile, as saved (docs/PROFILES.md): sync reads them from here.
    @ObservationIgnored var otherLibraries: [UUID: UserLibrary] = [:] {
        didSet { otherLibrariesGeneration &+= 1 }
    }
    /// Counts the changes of `otherLibraries`: a merge made in the background is kept only if none happened meanwhile
    /// (a progress save for a profile not open, a playlist deleted), as on Android.
    @ObservationIgnored private(set) var otherLibrariesGeneration = 0
    #if DEBUG
    /// Tests only: runs once a background merge is made, before it is kept (to change the data meanwhile).
    @ObservationIgnored var afterSyncMerge: (() -> Void)?
    #endif
    /// The profile each item played was started in (`playbackKey`): its progress goes there, whichever profile is open
    /// when it is saved, and nowhere once that profile is deleted.
    @ObservationIgnored var playbackProfiles: [String: UUID] = [:]
    /// Sync made another playlist the one in use (or left none) while something played: it is opened once playback ends
    /// (`playbackClosed`, `followSyncedContent`), never under the player.
    @ObservationIgnored var activatesAfterPlayback = false

    /// Also used by sync (`AppModel+Sync`), when a profile deleted elsewhere goes.
    @ObservationIgnored let libraryWriter: LibraryWriter
    /// What `bootstrap()` read from disk, before sync or the viewer changed anything (the diagnostic report).
    @ObservationIgnored private(set) var loadedAtLaunch: LaunchCounts?
    @ObservationIgnored private var epgTask: Task<Void, Never>?
    @ObservationIgnored var movieDetailsCache: [String: MediaDetails] = [:]
    /// The chips of the films' versions by their ids, worked out once per catalogue (AppModel+Versions).
    @ObservationIgnored var versionChoicesCache: [String: [VersionChoice]] = [:]
    /// How well the viewer understands the films' versions, by their ids and the viewer's language (AppModel+Versions).
    @ObservationIgnored var versionRanksCache: [String: [Int]] = [:]
    /// What the screen shows, once read (AppModel+Versions, `pictureSupport`), and how many times it changed since.
    @ObservationIgnored var readSupport: PictureSupport?
    var screenRevision = 0
    /// The chips of the series' versions by their ids, worked out once per catalogue (AppModel+Versions).
    @ObservationIgnored var seriesChoicesCache: [String: [SeriesVersionChoice]] = [:]
    /// Each series once in a list (`series(in:sort:)`), by catalogue, category, exclusions and order: kept apart from
    /// `sortedListCache`, so that the Series tab's rows never push the sorted lists of the grids out of it.
    @ObservationIgnored var distinctSeriesCache: [String: [Series]] = [:]
    @ObservationIgnored var movieDetailsInFlight: [String: Task<MediaDetails?, Never>] = [:]
    /// The provider's details asked for movies since the app started (a page, Home's prefetch, a film's versions): for tests.
    @ObservationIgnored var movieDetailRequests = 0
    /// What the player measured of the films it played (AppModel+StreamSpecs), read from the device behind a
    /// playlist's opening; observed: a card and a page show it once read.
    var measuredSpecs = MeasuredSpecs()
    /// Counts the changes of `measuredSpecs` (a reading of a stream measured before included): the player's title data
    /// follows it.
    var measuredSpecsRevision = 0
    @ObservationIgnored var measuredSpecsLoad: Task<Void, Never>?
    @ObservationIgnored var measuredSpecsWrite: Task<Void, Never>?
    /// The movies whose details a film's page asked as another version (AppModel+StreamSpecs): kept apart on disk.
    @ObservationIgnored var versionFetchedIDs: Set<String> = []
    /// The versions whose details the provider refused or could not give this session: not asked again until a restart.
    @ObservationIgnored var failedVersionIDs: Set<String> = []
    /// How the provider's details of a movie failed this session, by id ("HTTP 404", "timeout": `detailsFailureCode`), for
    /// the title data panel; gone once they come. Observed: the panel follows it.
    var detailsFailures: [String: String] = [:]
    /// The tags of the films' versions' names by their ids, worked out once per catalogue (AppModel+StreamSpecs).
    @ObservationIgnored var versionTagsCache: [String: [String: [VersionTag]]] = [:]
    /// TMDb backdrops and dead provider backdrops (AppModel+Backdrops).
    let backdrops = BackdropStore()
    @ObservationIgnored var seriesDetailsCache: [String: SeriesDetails] = [:]
    /// The sources that failed lately, per playlist, on this device only (AppModel+Sources).
    @ObservationIgnored var sourceMemories: [UUID: SourceMemory] = [:]
    /// The refreshes that wait for playback to end, and those under way (AppModel+RefreshHold).
    @ObservationIgnored let refreshHold = RefreshHold()
    /// What each title is tagged with for the selections, worked out once per catalogue and what is known of it
    /// (AppModel+Selections).
    @ObservationIgnored var selectionTagsCache: SelectionTags?
    /// The watched titles' keys and what they were made from (`AppModel.watchedKeys`).
    @ObservationIgnored var watchedKeysCache: WatchedKeysCache?
    /// TMDb's score of each title TMDb rated, by `ShowcaseItem.id`, as written on its poster ("7.8", "7,8" in French):
    /// worked out off the main thread (AppModel+PosterScores) and given to the cards through the environment
    /// (`PosterScoresProvider`).
    var posterScores: [String: String] = [:]
    @ObservationIgnored let posterScoreState = PosterScoreState()
    /// The selections' rows of titles worked out, by what they depend on (AppModel+Selections).
    @ObservationIgnored var selectionTitlesCache: [String: [ShowcaseItem]] = [:]
    /// The day the selections' rows are picked for: set again when the date changes (`RootView`), so they are drawn anew.
    var selectionToday = AppModel.selectionDay(Date())
    /// The device's date when Home came on screen (`startCarouselDay`): its carousel is of that day (`carouselToday`).
    var carouselDay = RecentReleases.today(.now)
    /// What goes with it: its clock, the day once checked, the title on screen (AppModel+Carousel).
    @ObservationIgnored var carouselScreen = CarouselScreen()
    /// What each profile saw of Home's carousel (AppModel+Carousel).
    @ObservationIgnored let carousels: CarouselMemories
    /// When each title's details came from the provider: those are the ones kept on disk (AppModel+StoredDetails).
    @ObservationIgnored var movieDetailsFetchedAt: [String: Date] = [:]
    @ObservationIgnored var seriesDetailsFetchedAt: [String: Date] = [:]
    /// The series the provider gave no episode for since the playlist opened: not asked again at each opening of theirs.
    @ObservationIgnored var emptySeriesAsked: Set<String> = []
    /// The playlist whose details are in memory, the reading of its document, the pending save and the last write.
    @ObservationIgnored var detailsPlaylistID: UUID?
    @ObservationIgnored var storedDetailsLoad: Task<Void, Never>?
    @ObservationIgnored var storedDetailsSave: Task<Void, Never>?
    @ObservationIgnored var storedDetailsWrite: Task<Void, Never>?
    /// Subtitle services built from the saved keys; rebuilt when a key changes (OpenSubtitles keeps its
    /// signed-in session in its client, so it lives as long as the credentials).
    @ObservationIgnored var subtitleProviders: [any SubtitleProvider]?
    /// Services whose key is being checked: sync leaves their fields alone until the check ends (the save then dates
    /// them after what sync brought).
    @ObservationIgnored var subtitleChecksInFlight: Set<SubtitleService> = []
    /// Changes when sync saved or removed a subtitle service's key: Settings shows the fields again.
    var subtitleCredentialsRevision = 0
    /// Episodes are being fetched before a series starts ("Resume" on a series): shown, so the tap visibly
    /// did something while the provider answers.
    var isPreparingPlayback = false
    /// When each playlist (by ID) was last downloaded and found unchanged (AppModel+Playlists): apart from `playlists`,
    /// which every screen reads and whose document holds everything else.
    var checkedUnchangedAt: [String: Date] = [:]
    /// Bumped when details arrive. The caches are not observed (one change per entry would redraw every
    /// list); screens that show cached details (hero, continue watching) read this instead, so a backdrop
    /// or a plot that arrives after them appears.
    var detailsRevision = 0
    /// Bumped when the open profile's rows or selections change (here or by sync): they are kept in `syncState`, which is
    /// not observed, so the screens that show them read this (`profileRowOrders`, `profileSelections`).
    var rowsRevision = 0
    @ObservationIgnored private var shortEPGRequested = Set<String>()
    /// Playlist channels per guide channel, rebuilt when the catalogue or the guide changes.
    @ObservationIgnored var channelsByGuideIDCache: (key: String, map: [String: [Channel]], guideIDs: [String: String])?
    /// Sorted movie and series lists, by catalogue, category and order (AppModel+Browse), the last 16 used.
    @ObservationIgnored var sortedListCache = RecentCache<Any>(capacity: 16)
    /// How many times a whole list was sorted for `sortedListCache` (each takes a moment on a large catalogue).
    @ObservationIgnored var listSorts = 0

    /// Cached so parental checks in long lists do not hit the keychain.
    private(set) var hasParentalPIN = false
    /// Trending titles (TMDb) that exist in the active catalogue (set by `loadTrending`, and by the tests).
    var trending: [TrendingMatch] = []
    private(set) var hasTMDbKey = false
    /// TMDb answered 401 to a call made with the saved key (one that came by sync is used as it comes): Settings says
    /// TMDb refused it.
    private(set) var isTMDbKeyRefused = false
    @ObservationIgnored private var trendingLoadedFor: (playlist: UUID, date: Date)?

    /// - Parameters:
    ///   - storageRoot: directory for user data and caches (tests use a temporary one).
    ///   - secrets: where passwords, tokens and PIN hashes are stored.
    ///   - reminderScheduler: delivers programme reminders (system notifications by default).
    init(storageRoot: URL? = nil, secrets: SecretStore = KeychainSecretStore(), reminderScheduler: ReminderScheduling? = nil) {
        userStore = FileStore(directory: storageRoot?.appendingPathComponent("Support", isDirectory: true) ?? AppPaths.support)
        cacheStore = FileStore(directory: storageRoot?.appendingPathComponent("Caches", isDirectory: true) ?? AppPaths.caches, disposable: true)
        libraryWriter = LibraryWriter(store: userStore)
        carousels = CarouselMemories(store: userStore)
        metadataStore = Self.openMetadataStore(in: (storageRoot?.appendingPathComponent("Support", isDirectory: true) ?? AppPaths.support)
            .appendingPathComponent("Metadata", isDirectory: true))
        self.secrets = secrets
        #if DEBUG  // only in test builds: UI tests must never hit the system permission prompt
        let isUITest = ProcessInfo.processInfo.arguments.contains { $0.hasPrefix("-uitest") }
        self.reminderScheduler = reminderScheduler ?? (isUITest ? InMemoryReminderScheduler() : UserNotificationReminderScheduler())
        #else
        self.reminderScheduler = reminderScheduler ?? UserNotificationReminderScheduler()
        #endif
        let client = URLSessionHTTPClient()
        http = client
        loader = PlaylistLoader(http: client, localFileURL: { AppPaths.importedPlaylist($0) })
        localSync.model = self
    }

    // MARK: - Startup

    func bootstrap() async {
        guard !isReady else { return }
        #if DEBUG  // only in test builds: an argument must not be able to wipe a user's data
        if ProcessInfo.processInfo.arguments.contains("-uitest-reset") {
            // UI tests start from a clean install.
            for directory in [userStore.directory, cacheStore.directory] {
                let files = (try? FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil)) ?? []
                for file in files { try? FileManager.default.removeItem(at: file) }
            }
            try? FileManager.default.createDirectory(at: AppPaths.importedPlaylists, withIntermediateDirectories: true)
        }
        #endif
        settings = userStore.load(AppSettings.self, name: "settings") ?? AppSettings()
        profiles = userStore.load([Profile].self, name: "profiles") ?? []
        if profiles.isEmpty {
            // Before profiles, the library was the main profile's: it keeps its document (docs/PROFILES.md).
            profiles = [Profile.main(name: String(localized: "Me"))]
        }
        // "Always open this profile": that one opens, without asking who is watching.
        let launchProfile = profiles.first { $0.id == settings.launchProfileID }
        if let launchProfile { settings.activeProfileID = launchProfile.id }
        library = userStore.load(UserLibrary.self, name: activeProfile.libraryDocumentName) ?? UserLibrary()
        // The other profiles' libraries are kept at hand, read once here: sync carries them all, and reading them at each
        // session would decode them on the main actor (docs/PROFILES.md, "Sync").
        otherLibraries = Dictionary(profiles.filter { $0.id != activeProfile.id }.map { profile in
            (profile.id, userStore.load(UserLibrary.self, name: profile.libraryDocumentName) ?? UserLibrary())
        }, uniquingKeysWith: { first, _ in first })
        household = userStore.load(UserLibrary.self, name: Self.householdDocumentName) ?? UserLibrary()
        if let locks = userStore.load(Set<String>.self, name: "parental-locks") {
            lockedCategoryKeys = locks
        } else {
            // Migration: locks used to live in the (single) library.
            lockedCategoryKeys = library.lockedCategoryKeys
        }
        needsProfileSelection = profiles.count > 1 && launchProfile == nil
        playlists = (userStore.load([Playlist].self, name: "playlists") ?? []).map(withStoredPassword)
        refreshHold.waitingSince = userStore.load([String: Date].self, name: RefreshHold.documentName) ?? [:]
        refreshHold.save = { [userStore] in try? userStore.save($0, name: RefreshHold.documentName) }
        checkedUnchangedAt = userStore.load([String: Date].self, name: Self.checksDocumentName) ?? [:]
        loadedAtLaunch = LaunchCounts(hiddenCategoryTags: library.hiddenCategoryTags.count,
                                      dismissedTagSuggestions: settings.dismissedTagSuggestions.count, playlists: playlists.count)
        hasParentalPIN = secrets.get(Keychain.parentalPINKey) != nil
        hasTMDbKey = secrets.get(Keychain.tmdbKey) != nil
        loadSyncState()
        // Every document is read before the first suspension: nothing can write over one in between (a second window
        // calling `bootstrap()` too returns here).
        isReady = true
        refreshLocalSync()
        // The screens wait for the catalogue that opens below, not show an empty one meanwhile.
        if activePlaylist != nil { phase = .loading(String(localized: "Opening playlist…")) }
        await loadDeadImages()
        #if DEBUG
        if UITestFixture.isEnabled, playlists.isEmpty, let fixture = try? UITestFixture.makePlaylist() {
            try? await addPlaylist(fixture)
            await UITestFixture.decorate(self)
            return
        }
        #endif
        updateLibrary { $0.pruneReminders(endedBefore: Date()) }
        scheduleReminderSync()
        if let playlist = activePlaylist {
            await activate(playlist)
            if settings.autoplayLastChannel {
                // With several profiles, the channel is the chosen profile's, once it is chosen.
                if needsProfileSelection { autoplayPending = true } else { autoplayLastChannel() }
            }
        }
    }

    var activePlaylist: Playlist? {
        playlists.first { $0.id == settings.activePlaylistID } ?? playlists.first
    }

    var isXtream: Bool { activePlaylist?.source.xtreamCredentials != nil }

    // MARK: - Persistence

    private func withStoredPassword(_ playlist: Playlist) -> Playlist {
        guard let secret = playlist.source.secret, secret.isEmpty,
              let stored = secrets.get(Keychain.passwordKey(for: playlist.id)) else { return playlist }
        var copy = playlist
        copy.source = playlist.source.withSecret(stored)
        return copy
    }

    /// Nothing is written before `bootstrap()` has read the documents (as `flush()`), here or in the other saves: the
    /// empty or default values in memory would replace the user's.
    /// - Parameter keepingPrevious: false once a playlist was deleted: no previous version keeps its login.
    private func savePlaylists(keepingPrevious: Bool = true) {
        guard isReady else { return }
        // Passwords live in the keychain, not in the JSON file (unless the keychain is unavailable,
        // in which case dropping them would lose the login).
        let sanitized = playlists.map { playlist -> Playlist in
            guard let secret = playlist.source.secret,
                  secrets.set(secret, for: Keychain.passwordKey(for: playlist.id))
            else { return playlist }
            var copy = playlist
            copy.source = playlist.source.withSecret("")
            return copy
        }
        try? userStore.save(sanitized, name: "playlists", keepingPrevious: keepingPrevious)
    }

    func updateSettings(_ change: (inout AppSettings) -> Void) {
        var updated = settings
        change(&updated)
        guard updated != settings else { return }
        settings = updated
        guard isReady else { return }
        try? userStore.save(settings, name: "settings")
    }

    func updateLibrary(_ change: (inout UserLibrary) -> Void) {
        change(&library)
        guard isReady else { return }
        // Written a moment later, off the main thread, a burst of changes at once.
        libraryWriter.schedule(library, name: activeProfile.libraryDocumentName)
    }

    /// Flushes pending writes (app going to background, profile switch). Nothing before `bootstrap()` has read the
    /// documents: the scene can leave `.active` (or start `.inactive`) before the root view's task runs, and the
    /// settings and library in memory are then the defaults, which would be written over the user's.
    func flush() {
        guard isReady else { return }
        saveStoredDetailsNow()
        libraryWriter.schedule(library, name: activeProfile.libraryDocumentName)
        libraryWriter.flush()
        try? userStore.save(settings, name: "settings")
    }

    // MARK: - Profiles

    var activeProfile: Profile {
        profiles.first { $0.id == settings.activeProfileID } ?? profiles.first ?? Profile(id: Profile.defaultID, name: "")
    }

    func saveProfiles() {
        guard isReady else { return }
        try? userStore.save(profiles, name: "profiles")
    }

    func switchProfile(to profile: Profile) {
        guard profiles.contains(where: { $0.id == profile.id }) else { return }
        flush()
        // The profile left joins the others kept at hand; the other's comes out (its document is as kept).
        let left = activeProfile.id
        let opened = otherLibraries.removeValue(forKey: profile.id)
            ?? (userStore.load(UserLibrary.self, name: profile.libraryDocumentName) ?? UserLibrary())
        if left != profile.id {
            otherLibraries[left] = library
            liveChoiceID = nil
        }
        updateSettings { $0.activeProfileID = profile.id }
        library = opened
        if isReady { advanceSyncClockToStoredData() }
        isParentalUnlocked = false
        needsProfileSelection = false
        scheduleReminderSync()
        refreshLocalSync()
        if autoplayPending {
            autoplayPending = false
            autoplayLastChannel()
        }
    }

    func verifyPIN(_ pin: String, for profile: Profile, now: Date = Date()) -> Bool {
        guard let hash = profile.pinHash else { return true }
        return checkPIN(pin, against: hash, now: now)
    }

    @discardableResult
    func addProfile(name: String, colorIndex: Int, symbol: String, isKids: Bool, pin: String?) -> Profile {
        let profile = Profile(name: name, colorIndex: colorIndex, symbol: symbol, isKids: isKids, pinHash: pin.map(Keychain.hash(pin:)),
                              updatedAt: syncStamp().syncMilliseconds)
        profiles.append(profile)
        otherLibraries[profile.id] = UserLibrary()
        saveProfiles()
        syncSoon()
        return profile
    }

    func updateProfile(_ profile: Profile) {
        guard let position = profiles.firstIndex(where: { $0.id == profile.id }) else { return }
        var changed = profile
        var withoutPIN = profile
        withoutPIN.pinHash = profiles[position].pinHash
        withoutPIN.updatedAt = profiles[position].updatedAt
        // A new PIN alone is no change for sync: it stays on this device (docs/PROFILES.md, "PIN").
        if withoutPIN != profiles[position] { changed.updatedAt = syncStamp().syncMilliseconds } else { changed.updatedAt = profiles[position].updatedAt }
        profiles[position] = changed
        saveProfiles()
        syncSoon()
    }

    /// Ticks or unticks "Always open this profile" (nil: ask who is watching at launch).
    func setLaunchProfile(_ profile: Profile?) {
        updateSettings { $0.launchProfileID = profile.flatMap { candidate in profiles.contains { $0.id == candidate.id } ? candidate.id : nil } }
    }

    /// Whether `profile` can be deleted: never the main one (its data predates profiles, and an older device without
    /// profiles is matched with it), nor the last one.
    func canDelete(_ profile: Profile) -> Bool {
        !profile.isMain && profiles.count > 1 && profiles.contains { $0.id == profile.id }
    }

    func deleteProfile(_ profile: Profile) {
        guard canDelete(profile) else { return }
        if settings.launchProfileID == profile.id { updateSettings { $0.launchProfileID = nil } }
        let wasActive = settings.activeProfileID == profile.id || activeProfile.id == profile.id
        profiles.removeAll { $0.id == profile.id }
        saveProfiles()
        // Its deletion travels, dated; its data goes with it (docs/SYNC.md, "Profiles").
        let id = profile.id.uuidString.lowercased()
        syncState.deleted[SyncProfile.keyPrefix + id] = syncStamp().syncMilliseconds
        syncState.profileStates[id] = nil
        saveSyncState()
        syncSoon()
        // A pending save of the deleted profile's library would write its file again.
        libraryWriter.discard(name: profile.libraryDocumentName)
        userStore.remove(name: profile.libraryDocumentName)
        carousels.remove(profile)
        otherLibraries[profile.id] = nil
        if wasActive, let first = profiles.first(where: \.isMain) ?? profiles.first {
            library = otherLibraries.removeValue(forKey: first.id)
                ?? (userStore.load(UserLibrary.self, name: first.libraryDocumentName) ?? UserLibrary())
            updateSettings { $0.activeProfileID = first.id }
            liveChoiceID = nil
            if isReady { advanceSyncClockToStoredData() }
            refreshLocalSync()
        }
    }

    // MARK: - Trending (TMDb)

    /// Saves the viewer's TMDb token (once TMDb accepted it), or removes it with nil: other devices get the change by
    /// sync, dated now.
    func setTMDbCredential(_ value: String?, now: Date = Date()) {
        let trimmed = value?.trimmingCharacters(in: .whitespacesAndNewlines)
        let saved = trimmed?.isEmpty == false ? trimmed : nil
        guard storeTMDbCredential(saved) else { return }
        let time = syncStamp(now).syncMilliseconds
        if saved == nil {
            syncState.tmdbKeyUpdatedAt = nil
            syncState.deleted["key:" + SyncKey.tmdb] = time
        } else {
            syncState.tmdbKeyUpdatedAt = time
        }
        saveSyncState(now: now)
        syncSoon()
    }

    /// Writes the TMDb key to the keychain (nil removes it) and refreshes what depends on it; sync calls it without
    /// dating the key again. False when the keychain refused the write.
    @discardableResult
    func storeTMDbCredential(_ value: String?) -> Bool {
        let stored = secrets.set(value, for: Keychain.tmdbKey)
        hasTMDbKey = secrets.get(Keychain.tmdbKey) != nil
        isTMDbKeyRefused = false
        trendingLoadedFor = nil
        if !hasTMDbKey { trending = [] }
        tmdbCredentialChanged()
        return stored
    }

    /// A call to TMDb made with `credential` failed: a 401 for the key still saved means TMDb refuses it now.
    func noteTMDbFailure(_ error: Error, credential: String) {
        switch error {
        case HTTPClientError.badStatus(401):
            if credential == secrets.get(Keychain.tmdbKey) { isTMDbKeyRefused = true }
        default:
            break
        }
    }

    /// What Home's request for the trending titles follows: the catalogue, the playlist's last refresh even without a
    /// change, and TMDb's token and pauses.
    var trendingKey: String {
        let refreshed = activePlaylist.flatMap { lastRefresh(of: $0) }?.timeIntervalSince1970 ?? 0
        return "\(content.fetchedAt.timeIntervalSince1970)-\(refreshed)-\(hasTMDbKey)-\(tmdbMetadata.resumeRevision)"
    }

    func loadTrending(force: Bool = false) async {
        guard let playlist = activePlaylist, let credential = secrets.get(Keychain.tmdbKey),
              !content.movies.isEmpty || !content.series.isEmpty else {
            trending = []
            return
        }
        if !force, let loaded = trendingLoadedFor, loaded.playlist == playlist.id, Date().timeIntervalSince(loaded.date) < 6 * 3600 {
            return
        }
        guard !screenMetadataWaits() else { return }
        let language = tmdbLanguage
        let client = TMDbClient(credential: credential, http: http, language: language)
        let items: [TMDbItem]
        do {
            items = try await untilPlayback(.metadata, stopsWithCaller: true) { try await client.trending() }
        } catch is RefreshHold.Stopped {
            refreshHold.screensAsked = true
            return
        } catch {
            noteTMDbFailure(error, credential: credential)
            return
        }
        let movies = content.movies
        let series = content.series
        let matches = await Task.detached { CatalogueMatcher.match(items, movies: movies, series: series) }.value
        let excluded = exclusions
        let shown = matches.filter { match in
            switch match {
            case .movie(let movie, _): return !excluded.contains(movie)
            case .series(let series, _): return !excluded.contains(series)
            }
        }
        // Home draws again only for other titles.
        if shown != trending { trending = shown }
        trendingLoadedFor = (playlist.id, Date())
    }

    // MARK: - Playlists

    /// Downloads the playlist once to validate it, then saves and activates it. Not a refresh: the viewer waits for the
    /// answer, so it goes on while something plays; only its guide waits for playback to end.
    func addPlaylist(_ playlist: Playlist) async throws {
        let loader = self.loader
        let fresh = try await Task.detached { try await loader.load(playlist) }.value
        var stored = playlist
        stored.lastRefreshedAt = Date()
        playlists.append(stored)
        savePlaylists()
        notePlaylistChangedForSync(stored.id)
        await keepContentCache(fresh, for: stored.id)
        if settings.lockAdultCategoriesAutomatically {
            lockAdultCategories(playlistID: stored.id, content: fresh)
        }
        startDetails(for: stored.id)
        updateSettings { $0.activePlaylistID = stored.id; $0.hasCompletedOnboarding = true }
        // The guide on screen is the previous playlist's: it would stay as long as the new one waits.
        epgTask?.cancel()
        epg = .empty
        epgPhase = .idle
        await apply(fresh, for: stored)
        phase = .loaded
        loadEPG(for: stored, force: true)
    }

    /// Saves a changed playlist. `fresh` is its content when it was just downloaded with these settings.
    /// `recordsSyncChange` is false when the change comes from sync, which keeps the other device's edit time.
    func updatePlaylist(_ playlist: Playlist, checked fresh: PlaylistContent? = nil, recordsSyncChange: Bool = true) async {
        guard let position = playlists.firstIndex(where: { $0.id == playlist.id }) else { return }
        let previous = playlists[position]
        var playlist = playlist
        if fresh != nil {
            playlist.lastRefreshedAt = Date()
        } else if Self.reachesProviderDifferently(previous, playlist) {
            // The catalogue kept is the old address's: due until the new one's is here, even if the app is closed first.
            playlist.lastRefreshedAt = nil
            forgetChecks(of: playlist.id)
        }
        playlists[position] = playlist
        savePlaylists()
        if recordsSyncChange { notePlaylistEditedForSync(from: previous, to: playlist) }
        if let fresh {
            await keepContentCache(fresh, for: playlist.id)
            if settings.lockAdultCategoriesAutomatically {
                lockAdultCategories(playlistID: playlist.id, content: fresh)
            }
        }
        guard playlist.id == activePlaylist?.id else { return }
        if previous.channelEdits != playlist.channelEdits, fresh == nil, contentPlaylistID == playlist.id {
            await apply(rawContent, for: playlist)
        }
        if previous.epgChannelOverrides != playlist.epgChannelOverrides {
            epg.overrides = playlist.epgChannelOverrides
            // A guide channel nothing matched before has no programmes loaded yet.
            let added = Set(playlist.epgChannelOverrides.values).subtracting(previous.epgChannelOverrides.values)
            if added.contains(where: { !$0.isEmpty && (epg.data.programs[$0] ?? []).isEmpty }) {
                loadEPG(for: playlist, force: true)
            }
        }
        if Self.reachesProviderDifferently(previous, playlist) {
            if let fresh {
                await apply(fresh, for: playlist)
                phase = .loaded
            } else {
                // While something plays here (changed on another device): it waits, with its guide, for playback to end.
                await refreshContent(of: playlist, silent: false)
            }
            loadEPG(for: playlist, force: true)
        } else if previous.epgURLs != playlist.epgURLs || previous.useProviderEPG != playlist.useProviderEPG
                    || previous.epgTimeShiftHours != playlist.epgTimeShiftHours {
            loadEPG(for: playlist, force: true)
        }
    }

    /// `recordsSyncDeletion` is false when sync deletes it: the deletion keeps the time it was made elsewhere.
    func deletePlaylist(_ playlist: Playlist, recordsSyncDeletion: Bool = true) async {
        playlists.removeAll { $0.id == playlist.id }
        savePlaylists(keepingPrevious: false)
        notePlaylistDeletedForSync(playlist, recordsDeletion: recordsSyncDeletion)
        secrets.set(nil, for: Keychain.passwordKey(for: playlist.id))
        cacheStore.remove(name: "content-\(playlist.id.uuidString)")
        cacheStore.remove(name: "epg-\(playlist.id.uuidString)")
        cacheStore.remove(name: Self.failingSourcesName(playlist.id))
        sourceMemories[playlist.id] = nil
        forgetChecks(of: playlist.id)
        refreshHold.finished(.catalogue, playlist.id)
        refreshHold.finished(.guide, playlist.id)
        await storedDetailsWrite?.value
        cacheStore.remove(name: DetailsArchive.documentName(for: playlist.id))
        if case .local(let fileName) = playlist.source {
            try? FileManager.default.removeItem(at: AppPaths.importedPlaylist(fileName))
        }
        updateLibrary { $0.removeData(for: playlist.id) }
        // Every profile's entries of the playlist go with it. Written at once: the writer keeps one pending library,
        // the open profile's (the others have none pending: a switch flushes it).
        for profile in profiles where profile.id != activeProfile.id {
            guard var other = otherLibraries[profile.id] else { continue }
            other.removeData(for: playlist.id)
            guard other != otherLibraries[profile.id] else { continue }
            otherLibraries[profile.id] = other
            try? userStore.save(other, name: profile.libraryDocumentName)
        }
        // And those of the shared collections.
        var shared = household
        shared.removeData(for: playlist.id)
        if shared != household {
            household = shared
            try? userStore.save(shared, name: Self.householdDocumentName)
        }
        if settings.activePlaylistID == playlist.id || activePlaylist == nil {
            updateSettings { $0.activePlaylistID = playlists.first?.id }
            if !recordsSyncDeletion, isPlayingAnything {
                // Deleted on another device while something plays here: nothing is reloaded under the player.
                activatesAfterPlayback = true
            } else if let next = activePlaylist {
                await activate(next)
            } else {
                showNoPlaylist()
            }
        }
    }

    /// No playlist left: an empty catalogue and guide.
    private func showNoPlaylist() {
        content = .empty
        contentPlaylistID = nil
        rawContent = .empty
        index = ContentIndex()
        posterScores = [:]
        dropCatalogueCaches()
        peopleIndex = PeopleIndex()
        categoryTags = CategoryTagIndex()
        movieAwards = [:]
        seriesAwards = [:]
        epg = .empty
        phase = .idle
        epgPhase = .idle
    }

    /// The catalogue in memory changed: what was worked out from the one before goes at once. Their keys name the
    /// catalogue, so they would not be read again, but they kept its lists in memory beside the new one's until as many
    /// others had come.
    private func dropCatalogueCaches() {
        versionChoicesCache = [:]
        versionRanksCache = [:]
        seriesChoicesCache = [:]
        distinctSeriesCache = [:]
        versionTagsCache = [:]
        sortedListCache.removeAll()
        selectionTagsCache = nil
        selectionTitlesCache = [:]
        channelsByGuideIDCache = nil
    }

    /// Playback ended after sync changed the playlist in use (`activatesAfterPlayback`): the one in use now opens.
    func followSyncedContent() async {
        guard let playlist = activePlaylist else {
            showNoPlaylist()
            return
        }
        await activate(playlist)
    }

    func movePlaylists(fromOffsets source: IndexSet, toOffset destination: Int) {
        playlists.move(fromOffsets: source, toOffset: destination)
        savePlaylists()
    }

    // MARK: - Catalogue

    func activate(_ playlist: Playlist, forceRefresh: Bool = false) async {
        // By the catalogue on screen too: when the open playlist is deleted, the next one is active before it opens here.
        let isAnother = activePlaylist?.id != playlist.id || contentPlaylistID != playlist.id
        let switching = content.isEmpty || isAnother || index.channelsByID.isEmpty
        if isAnother { liveChoiceID = nil }
        startDetails(for: playlist.id)
        updateSettings { $0.activePlaylistID = playlist.id }
        loadStoredDetails(for: playlist)
        shortEPGRequested = []
        isParentalUnlocked = false

        var hasCache = false
        if switching || forceRefresh {
            phase = .loading(String(localized: "Opening playlist…"))
            epgTask?.cancel()  // the previous playlist's guide must not land on this one
            epg = .empty
            epgPhase = .idle
            let store = cacheStore
            let name = "content-\(playlist.id.uuidString)"
            let cached = await Task.detached { store.load(PlaylistContent.self, name: name) }.value
            // Another playlist was opened meanwhile: that activation owns the screen now.
            guard activePlaylist?.id == playlist.id else { return }
            if let cached, !cached.isEmpty {
                await apply(cached, for: playlist)
                phase = .loaded
                hasCache = true
            } else {
                content = .empty
                contentPlaylistID = nil
                rawContent = .empty
                index = ContentIndex()
                posterScores = [:]
                dropCatalogueCaches()
                peopleIndex = PeopleIndex()
                categoryTags = CategoryTagIndex()
                movieAwards = [:]
                seriesAwards = [:]
            }
        } else {
            hasCache = !content.isEmpty
        }

        if hasCache && !forceRefresh && needsRefresh(playlist) {
            // The cached catalogue is on screen: its guide and the last channel do not wait for the daily
            // refresh, which goes on behind; it waits while something plays, and for the moment after.
            loadEPG(for: playlist, force: false)
            if refreshHold.isResting {
                refreshHold.addCatalogue(playlist.id)
            } else {
                Task { await refreshContent(of: playlist, silent: true) }
            }
            return
        }
        if forceRefresh || !hasCache || needsRefresh(playlist) {
            await refreshContent(of: playlist, silent: hasCache)
        }
        guard activePlaylist?.id == playlist.id else { return }
        loadEPG(for: playlist, force: false)
    }

    /// Something plays from now on (film, episode, channel, replay; paused, in picture in picture or heard behind the
    /// app included): every refresh under way stops, its memory goes with it, and it waits for playback to end like
    /// those asked for meanwhile. What is on screen and on disk stays as it was before that refresh, whole. The progress
    /// indicators stop.
    func playbackOpened() {
        let hold = refreshHold
        hold.task?.cancel()
        hold.task = nil
        hold.isResting = false
        hold.isAtRest = false
        hold.restTask?.cancel()
        hold.restTask = nil
        let running = hold.running.values.map { $0 }
        hold.running = [:]
        for stop in running { stop() }
        let downloads = hold.downloads.values.map { $0 }
        hold.downloads = [:]
        for download in downloads { holdCatalogue(of: download.playlistID) }
        if isRefreshing { isRefreshing = false }
        if let guide = hold.guideDownload {
            hold.guideDownload = nil
            holdGuide(of: guide.playlistID, isForced: guide.isForced)
        }
        hold.pausesMetadata = true
        pauseMetadataPrefetch()
    }

    /// The playlist's catalogue is downloaded once playback ends; the one on screen stays, and without one the screen
    /// says what it waits for instead of turning a progress indicator.
    private func holdCatalogue(of playlistID: UUID) {
        refreshHold.addCatalogue(playlistID)
        guard activePlaylist?.id == playlistID else { return }
        if content.isEmpty {
            phase = .waiting(String(localized: "This playlist loads once playback ends."))
        } else if phase != .loaded {
            phase = .loaded
        }
    }

    private func holdGuide(of playlistID: UUID, isForced: Bool) {
        refreshHold.addGuide(playlistID, isForced: isForced)
        guard activePlaylist?.id == playlistID else { return }
        // Without a guide kept, the screens say that it waits, not that the provider has none.
        let shown: LoadPhase = epg.isEmpty ? .waiting(String(localized: "The TV guide loads once playback ends.")) : .loaded
        if epgPhase != shown { epgPhase = shown }
    }

    func refreshActivePlaylist() async {
        guard let playlist = activePlaylist else { return }
        noteRefreshWaits()
        await refreshContent(of: playlist, silent: !content.isEmpty)
        loadEPG(for: playlist, force: true)
    }

    /// Downloads the playlist's catalogue again, unless something plays, whoever asks: it then waits (`RefreshHold`), as
    /// one that playback stops on the way. Nothing is shown or kept of it before it is whole.
    func refreshContent(of playlist: Playlist, silent: Bool) async {
        guard !holdsRefreshes else {
            holdCatalogue(of: playlist.id)
            return
        }
        let hold = refreshHold
        hold.catalogues.removeAll { $0 == playlist.id }
        let id = UUID()
        hold.downloads[id] = RefreshHold.Download(playlistID: playlist.id, isShown: true)
        isRefreshing = true
        defer {
            hold.downloads[id] = nil
            isRefreshing = hold.downloads.values.contains(where: \.isShown)
        }
        if !silent { phase = .loading(String(localized: "Downloading playlist…")) }
        do {
            let loader = self.loader
            let fresh = try await untilPlayback(.catalogue) { try await loader.load(playlist) }
            // Unchanged since the last load (most daily refreshes): nothing to save, to build or to redraw.
            var change = PlaylistContent.Change.catalogue
            if contentPlaylistID == playlist.id {
                let current = rawContent
                change = try await untilPlayback(.catalogue, priority: .utility) { fresh.change(since: current) }
            }
            // Deleted meanwhile: nothing to keep (Clear Cache only knows the playlists there are).
            guard playlists.contains(where: { $0.id == playlist.id }) else { return }
            if change != .nothing { try await saveContentCache(fresh, for: playlist.id) }
            if settings.lockAdultCategoriesAutomatically {
                lockAdultCategories(playlistID: playlist.id, content: fresh)
            }
            if activePlaylist?.id == playlist.id {
                switch change {
                case .nothing: break
                case .account:
                    rawContent.account = fresh.account
                    content.account = fresh.account
                case .catalogue: try await apply(fresh, for: playlist, stopsForPlayback: true)
                }
            }
            // Refreshed once it is on screen: one stopped before stays due.
            hold.finished(.catalogue, playlist.id)
            if change == .nothing {
                noteCheckedUnchanged(playlist.id)
            } else if let position = playlists.firstIndex(where: { $0.id == playlist.id }) {
                playlists[position].lastRefreshedAt = Date()
                savePlaylists()
            }
            guard activePlaylist?.id == playlist.id else { return }
            // Set only when it changes: every screen reads it.
            if phase != .loaded { phase = .loaded }
        } catch is RefreshHold.Stopped {
            // `playbackOpened` has put it with what waits.
            if holdsRefreshes { holdCatalogue(of: playlist.id) }
        } catch {
            hold.finished(.catalogue, playlist.id)
            let attribution = ErrorAttribution.classify(error)
            let message = error.localizedDescription
            if content.isEmpty {
                phase = .failed(message: message, attribution: attribution)
            } else {
                bannerMessage = String(localized: "Could not refresh the playlist: \(message)")
                phase = .loaded
            }
        }
    }

    /// A catalogue already on the device or just downloaded: always applied.
    private func apply(_ newContent: PlaylistContent, for playlist: Playlist) async {
        try? await apply(newContent, for: playlist, stopsForPlayback: false)
    }

    /// `stopsForPlayback`: a refresh, whose build stops when something plays (`RefreshHold.Stopped`); the catalogue on
    /// screen is replaced at once, at the end, or not at all.
    private func apply(_ newContent: PlaylistContent, for playlist: Playlist, stopsForPlayback: Bool) async throws {
        let edits = playlist.channelEdits
        let build: @Sendable () -> (PlaylistContent, ContentIndex, CategoryTagIndex) = {
            // The names IPTVCore gives in English where the provider gives none read in the app's language on screen,
            // in search and in the lists; `rawContent` and the saved catalogue keep IPTVCore's.
            let edited = PlaceholderNames.app().renaming(newContent.applying(edits))
            return (edited, ContentIndex(content: edited), CategoryTagIndex(content: edited))
        }
        let made: (PlaylistContent, ContentIndex, CategoryTagIndex)
        if stopsForPlayback {
            made = try await untilPlayback(.catalogue) { build() }
        } else {
            made = await Task.detached { build() }.value
        }
        let (edited, built, tags) = made
        // While the catalogue was being built, another playlist may have been opened (its catalogue must
        // not be replaced by this one), or this one edited (build again with the current edits).
        guard let current = activePlaylist, current.id == playlist.id else { return }
        guard current.channelEdits == edits else {
            try await apply(newContent, for: current, stopsForPlayback: stopsForPlayback)
            return
        }
        rawContent = newContent
        content = edited
        if contentPlaylistID != playlist.id { contentPlaylistID = playlist.id }
        index = built
        dropCatalogueCaches()
        categoryTags = tags
        // The posters' TMDb scores, from what the device kept, at once.
        updatePosterScores(now: true)
        // The cast and directors for search, and the awards, once the catalogue is on screen: each takes a moment on
        // a large playlist.
        buildPeopleIndex(from: edited, for: playlist)
        awardsTask?.cancel()
        awardsTask = Task {
            let awards = await Task.detached { [catalogue = AwardsCatalogue.current] in
                (catalogue.match(edited.movies), catalogue.matchSeries(edited.series))
            }.value
            guard !Task.isCancelled, activePlaylist?.id == playlist.id else { return }
            movieAwards = awards.0
            seriesAwards = awards.1
        }
    }

    /// Written whole or not at all: stopped by playback, the catalogue kept before stays.
    private func saveContentCache(_ content: PlaylistContent, for id: UUID) async throws {
        let store = cacheStore
        let name = "content-\(id.uuidString)"
        try await untilPlayback(.catalogue, priority: .utility) {
            do {
                try store.save(content, name: name, stopsWhenCancelled: true)
            } catch is CancellationError {
                throw CancellationError()
            } catch {
                // A full disk: the catalogue is still shown, and downloaded again at the next launch.
            }
        }
    }

    /// Keeps the catalogue of a playlist just added or edited, whatever plays; a refresh of it that waited is done.
    private func keepContentCache(_ content: PlaylistContent, for id: UUID) async {
        refreshHold.catalogues.removeAll { $0 == id }
        refreshHold.finished(.catalogue, id)
        let store = cacheStore
        let name = "content-\(id.uuidString)"
        // A full disk: the catalogue is still shown, and downloaded again at the next launch.
        await Task.detached(priority: .utility) { try? store.save(content, name: name) }.value
    }

    // MARK: - Guide

    func loadEPG(for playlist: Playlist? = nil, force: Bool) {
        guard let playlist = playlist ?? activePlaylist else { return }
        // Something plays and the guide is on screen: nothing to read, it waits.
        if holdsRefreshes, !epg.isEmpty, playlist.id == activePlaylist?.id {
            holdGuide(of: playlist.id, isForced: force)
            return
        }
        epgTask?.cancel()
        let store = cacheStore
        let name = "epg-\(playlist.id.uuidString)"
        let content = self.content
        let daysAhead = settings.epgDaysAhead
        epgTask = Task {
            epgPhase = .loading(String(localized: "Loading TV guide…"))
            let cached = await Task.detached { store.load(EPGData.self, name: name) }.value
            let overrides = playlist.epgChannelOverrides
            if let cached, !Task.isCancelled {
                let index = await Task.detached { EPGIndex(data: cached, overrides: overrides) }.value
                guard !Task.isCancelled else { return }
                epg = index
            }
            let isStale = cached.map { Date().timeIntervalSince($0.fetchedAt) > 6 * 3600 } ?? true
            guard force || isStale else {
                refreshHold.finished(.guide, playlist.id)
                epgPhase = .loaded
                return
            }
            // The guide kept shows while something plays, whoever asks for a newer one; unasked, also for the moment after.
            if holdsRefreshes || (!force && cached != nil && refreshHold.isResting) {
                holdGuide(of: playlist.id, isForced: force)
                return
            }
            await downloadGuide(for: playlist, content: content, daysAhead: daysAhead, force: force, hasKept: cached != nil)
        }
    }

    /// The guide's download, in `epgTask`: opening another playlist cancels it, and playback stops it (it then waits).
    private func downloadGuide(for playlist: Playlist, content: PlaylistContent, daysAhead: Int, force: Bool, hasKept: Bool) async {
        let hold = refreshHold
        if hold.guide == playlist.id { hold.guide = nil }
        let id = UUID()
        hold.guideDownload = (id, playlist.id, force)
        defer { if hold.guideDownload?.id == id { hold.guideDownload = nil } }
        let store = cacheStore
        let loader = self.loader
        let name = "epg-\(playlist.id.uuidString)"
        let overrides = playlist.epgChannelOverrides
        let daysBack = min(max(content.channels.compactMap { $0.catchup?.days }.max() ?? 1, 1), 14)
        let window = EPGFilter.standard(daysBack: daysBack, daysAhead: daysAhead)
        do {
            let result = try await untilPlayback(.guide, stopsWithCaller: true) {
                let result = await loader.loadEPG(for: playlist, content: content, window: window)
                // Stopped between two sources: what the first gave is not the guide.
                try Task.checkCancellation()
                return result
            }
            guard !Task.isCancelled, activePlaylist?.id == playlist.id else { return }
            if !result.data.programs.isEmpty {
                let data = result.data
                epg = try await untilPlayback(.guide) { EPGIndex(data: data, overrides: overrides) }
                epgPhase = .loaded
                try await untilPlayback(.guide, priority: .utility) { _ = try? store.save(data, name: name, stopsWhenCancelled: true) }
            } else if let failure = result.failures.values.first, !hasKept {
                epgPhase = .failed(message: failure.localizedDescription, attribution: ErrorAttribution.classify(failure))
            } else {
                epgPhase = .loaded
            }
            hold.finished(.guide, playlist.id)
        } catch is RefreshHold.Stopped {
            // `playbackOpened` has put it with what waits.
            if holdsRefreshes, !Task.isCancelled { holdGuide(of: playlist.id, isForced: force) }
        } catch {
            // Another playlist was opened: its own guide follows.
        }
    }

    /// Xtream accounts: fetch now/next on demand for channels the XMLTV guide does not cover.
    func ensureGuide(for channel: Channel) async {
        guard epg.programs(for: channel).isEmpty,
              let streamID = channel.xtreamStreamID,
              let credentials = activePlaylist?.source.xtreamCredentials,
              shortEPGRequested.insert(channel.id).inserted else { return }
        let client = XtreamClient(credentials: credentials, http: http, headers: activePlaylist?.headers ?? .none)
        let guideID = channel.epgID ?? channel.id
        guard let programs = try? await client.shortEPG(streamID: streamID, epgChannelID: guideID, limit: 6), !programs.isEmpty else { return }
        epg.insert(programs, for: channel)
    }

    /// Full archive listing of a channel (catch-up screen).
    func archivePrograms(for channel: Channel) async -> [EPGProgram] {
        let fromGuide = epg.programs(for: channel)
        if !fromGuide.isEmpty { return fromGuide }
        guard let streamID = channel.xtreamStreamID, let credentials = activePlaylist?.source.xtreamCredentials else { return [] }
        let client = XtreamClient(credentials: credentials, http: http, headers: activePlaylist?.headers ?? .none)
        let programs = (try? await client.fullEPG(streamID: streamID, epgChannelID: channel.epgID ?? channel.id)) ?? []
        if !programs.isEmpty { epg.insert(programs, for: channel) }
        return programs
    }

    func logoURL(for channel: Channel) -> URL? {
        if let logo = channel.logoURL { return logo }
        if let id = guideIDsByChannelID()[channel.id] { return epg.data.channels[id]?.iconURL }
        return index.channelsByID[channel.id] == nil ? epg.iconURL(for: channel) : nil
    }

}

/// Categories and parental control.
extension AppModel {
    var isParentalControlActive: Bool {
        if activeProfile.isKids { return !isParentalUnlocked }
        return settings.parentalControlEnabled && hasParentalPIN && !isParentalUnlocked
    }

    /// Whether the open profile may change what it hides: a Kids profile only once a parent unlocked it, where one can
    /// (docs/PROFILES.md, "Kids"), as its screens ask.
    var canChangeHiddenCategories: Bool {
        !(activeProfile.isKids && settingsNeedParentalUnlock)
    }

    /// Whether the settings that could weaken parental control (the control itself, profiles, backups) must
    /// be unlocked first. A kids profile on a device where no parent can unlock (no PIN, no other profile)
    /// stays editable, or nobody could ever leave it.
    var settingsNeedParentalUnlock: Bool {
        guard isParentalControlActive else { return false }
        return hasParentalPIN || profiles.contains { !$0.isKids }
    }

    private func saveLocks() {
        guard isReady else { return }
        try? userStore.save(lockedCategoryKeys, name: "parental-locks")
    }

    private func lockAdultCategories(playlistID: UUID, content: PlaylistContent) {
        let before = lockedCategoryKeys
        for category in content.liveCategories + content.movieCategories + content.seriesCategories where category.looksAdult {
            lockedCategoryKeys.insert(UserLibrary.categoryKey(playlistID: playlistID, categoryID: category.id))
        }
        if lockedCategoryKeys != before { saveLocks() }
    }

    /// Whether the category is configured as locked (regardless of the current unlock state).
    func isLockConfigured(_ category: MediaCategory) -> Bool {
        guard let playlist = activePlaylist else { return false }
        return lockedCategoryKeys.contains(UserLibrary.categoryKey(playlistID: playlist.id, categoryID: category.id))
    }

    func isLocked(_ category: MediaCategory) -> Bool {
        isLocked(categoryID: category.id)
    }

    func isLocked(categoryID: String) -> Bool {
        guard isParentalControlActive, let playlist = activePlaylist else { return false }
        return lockedCategoryKeys.contains(UserLibrary.categoryKey(playlistID: playlist.id, categoryID: categoryID))
    }

    /// Categories shown in browse screens (hidden ones removed, empty ones skipped).
    func categories(for type: ContentType) -> [MediaCategory] {
        content.categories(for: type).filter { category in
            !isHidden(category) && count(in: category) > 0 && !isHiddenForKids(category)
        }
    }

    /// Kids profiles do not even see locked or adult-looking categories.
    func isHiddenForKids(_ category: MediaCategory) -> Bool {
        activeProfile.isKids && !isParentalUnlocked && (isLockConfigured(category) || category.looksAdult)
    }

    func setHidden(_ hidden: Bool, category: MediaCategory) {
        guard canChangeHiddenCategories, let playlist = activePlaylist else { return }
        let now = syncStamp()
        updateLibrary { $0.setHidden(hidden, playlistID: playlist.id, categoryID: category.id, now: now) }
        syncSoon()
    }

    /// Hide All, Show All: one change; several shown again leave one marker for each type (`UserLibrary.setHidden`).
    func setHidden(_ hidden: Bool, categories: [MediaCategory]) {
        guard canChangeHiddenCategories, let playlist = activePlaylist, !categories.isEmpty else { return }
        let now = syncStamp()
        let after = syncStamp()
        updateLibrary { $0.setHidden(hidden, playlistID: playlist.id, categoryIDs: categories.map(\.id), now: now, after: after) }
        syncSoon()
    }

    func setLocked(_ locked: Bool, category: MediaCategory) {
        guard let playlist = activePlaylist else { return }
        let key = UserLibrary.categoryKey(playlistID: playlist.id, categoryID: category.id)
        if locked { lockedCategoryKeys.insert(key) } else { lockedCategoryKeys.remove(key) }
        saveLocks()
    }

    func setParentalPIN(_ pin: String?) {
        secrets.set(pin.map(Keychain.hash(pin:)), for: Keychain.parentalPINKey)
        hasParentalPIN = pin != nil
        updateSettings { $0.parentalControlEnabled = pin != nil }
        isParentalUnlocked = false
    }

    /// Unlocks parental control for this session. Without a PIN nothing can unlock it.
    func verifyParentalPIN(_ pin: String, now: Date = Date()) -> Bool {
        guard let stored = secrets.get(Keychain.parentalPINKey) else { return false }
        let ok = checkPIN(pin, against: stored, now: now)
        if ok { isParentalUnlocked = true }
        return ok
    }

    /// When the next PIN may be tried, if wrong PINs made it wait.
    func pinRetryDate(now: Date = Date()) -> Date? {
        guard let raw = secrets.get(Keychain.pinRetryKey), let seconds = TimeInterval(raw) else { return nil }
        let date = Date(timeIntervalSince1970: seconds)
        return date > now ? date : nil
    }

    /// Wait imposed after `failures` wrong PINs in a row: none for the first four, then 30 s, doubling up to
    /// an hour, so a 4-digit PIN cannot be found by trying them all.
    static func pinDelay(afterFailures failures: Int) -> TimeInterval? {
        guard failures >= 5 else { return nil }
        return min(30 * pow(2, Double(min(failures - 5, 12))), 3600)
    }

    /// Compares a PIN with its hash, refusing while a wait is running. The count of wrong PINs is kept with
    /// the secrets, so relaunching the app does not reset it.
    private func checkPIN(_ pin: String, against hash: String, now: Date) -> Bool {
        guard pinRetryDate(now: now) == nil else { return false }
        if Keychain.hash(pin: pin) == hash {
            secrets.set(nil, for: Keychain.pinFailuresKey)
            secrets.set(nil, for: Keychain.pinRetryKey)
            return true
        }
        let failures = (secrets.get(Keychain.pinFailuresKey).flatMap(Int.init) ?? 0) + 1
        secrets.set(String(failures), for: Keychain.pinFailuresKey)
        if let delay = Self.pinDelay(afterFailures: failures) {
            secrets.set(String(now.addingTimeInterval(delay).timeIntervalSince1970), for: Keychain.pinRetryKey)
        }
        return false
    }

    func lockParentalControl() {
        isParentalUnlocked = false
    }
}

/// Backups (export and restore).
extension AppModel {
    func exportBackup() throws -> Data {
        // Category locks are kept for the whole device, outside the profile's library: they travel with it.
        var archived = library
        archived.lockedCategoryKeys.formUnion(lockedCategoryKeys)
        return try BackupArchive(playlists: playlists, library: archived).encoded()
    }

    func importBackup(_ data: Data) async throws {
        let archive = try BackupArchive.decode(data)
        var restored: [Playlist] = []
        for playlist in archive.playlists where !playlists.contains(where: { $0.id == playlist.id }) {
            playlists.append(playlist)
            restored.append(playlist)
        }
        savePlaylists()
        notePlaylistsRestoredForSync(restored)
        // The same merge as between devices: favourites, lists, history, reminders and hidden channels,
        // with deletions respected.
        updateLibrary { $0 = $0.merged(with: archive.library) }
        // A restore adds the backup's locks, it never removes one.
        let locks = lockedCategoryKeys.union(archive.library.lockedCategoryKeys)
        if locks != lockedCategoryKeys {
            lockedCategoryKeys = locks
            saveLocks()
        }
        scheduleReminderSync()
        updateSettings { $0.hasCompletedOnboarding = true }
        if let playlist = activePlaylist {
            await activate(playlist)
        }
    }
}

extension AppModel {
    func count(in category: MediaCategory) -> Int {
        switch category.type {
        case .live: return index.channelsByCategory[category.id]?.count ?? 0
        case .movie: return index.moviesByCategory[category.id]?.count ?? 0
        case .series: return index.seriesByCategory[category.id]?.count ?? 0
        }
    }

    /// What every list of titles leaves out: the excluded categories (`excludedCategoryIDs`), and the titles and
    /// channels whose own name carries a language hidden as a whole ("|PT| …" in "Concerts"). Continue watching keeps
    /// the titles already started (it does not use this).
    var exclusions: TitleExclusions {
        TitleExclusions(categoryIDs: excludedCategoryIDs, byName: hiddenByName)
    }

    /// The titles and channels whose own name carries a hidden language, and the titles of categories of no language
    /// described in one (`PlotLanguage.hiddenLanguages`: none of its tags in the catalogue kept, never English), built
    /// once per catalogue and hidden tags. The descriptions are read off the main actor, once a hidden language needs
    /// them (`buildPlotLanguages`): until then, the titles hidden by name only.
    var hiddenByName: HiddenTitles {
        guard activePlaylist != nil else { return HiddenTitles() }
        let tags = hiddenTags
        guard !tags.isEmpty else { return HiddenTitles() }
        let titleTags = index.titleTags
        let languages: Set<String> = PlotLanguage.hiddenLanguages(tags, catalogueTags: Set(categoryTags.categories.keys))
        var plots: PlotLanguageIndex?
        if !languages.isEmpty {
            if let built = plotLanguages, built.id == titleTags.id {
                plots = built.index
            } else {
                buildPlotLanguages(for: titleTags.id)
            }
        }
        let withPlots = plots != nil
        if let cached = hiddenByNameCache, cached.id == titleTags.id, cached.tags == tags, cached.withPlots == withPlots {
            return cached.hidden
        }
        var hidden = titleTags.hidden(by: tags)
        if let plots {
            let described = plots.hidden(languages)
            hidden.movieIDs.formUnion(described.movieIDs)
            hidden.seriesIDs.formUnion(described.seriesIDs)
        }
        hiddenByNameCache = (titleTags.id, tags, withPlots, hidden)
        return hidden
    }

    /// Reads the descriptions of the catalogue `id` (`PlotLanguageIndex`) off the main actor, once; the lists follow
    /// when it is done.
    func buildPlotLanguages(for id: UUID) {
        guard plotLanguagesTaskID != id else { return }
        plotLanguagesTaskID = id
        let content = self.content
        plotLanguagesTask = Task { [weak self] in
            let built = await Task.detached(priority: .userInitiated) { PlotLanguageIndex(content: content) }.value
            guard let self, self.index.titleTags.id == id else { return }
            self.plotLanguages = (id, built)
        }
    }

    /// Category ids excluded from aggregated lists (search, home, "all channels").
    var excludedCategoryIDs: Set<String> {
        guard activePlaylist != nil else { return [] }
        var excluded = Set<String>()
        for category in content.liveCategories + content.movieCategories + content.seriesCategories {
            if isHidden(category) || isLocked(category) || isHiddenForKids(category) {
                excluded.insert(category.id)
            }
        }
        return excluded
    }
}

/// Playlists that sync brings (AppModel+Sync).
extension AppModel {
    /// Playlists another device has (sync): saved like an added playlist, their catalogue downloaded in the background,
    /// without opening them, unless this device had no playlist open.
    func addSyncedPlaylists(_ added: [Playlist]) async {
        // Not those another session added while this one waited for a download (sync turned off and on meanwhile).
        let known = Set(playlists.map(\.id))
        let added = added.filter { !known.contains($0.id) }
        guard !added.isEmpty else { return }
        let hadPlaylist = activePlaylist != nil
        playlists.append(contentsOf: added)
        savePlaylists()
        let opened = hadPlaylist ? nil : activePlaylist
        for playlist in added where playlist.id != opened?.id {
            Task { await prefetchCatalogue(of: playlist) }
        }
        if let opened {
            updateSettings { $0.activePlaylistID = opened.id; $0.hasCompletedOnboarding = true }
            await activate(opened)
        }
    }

    /// A playlist that turned out to be another one (the same account added on two devices) leaves its place to it:
    /// this device's parental locks, hidden categories and hidden channels move to the one that stays.
    func carryDeviceSettings(from old: UUID, to new: UUID) {
        let oldPrefix = old.uuidString + "|"
        func moved(_ key: String) -> String? {
            key.hasPrefix(oldPrefix) ? new.uuidString + "|" + String(key.dropFirst(oldPrefix.count)) : nil
        }
        let locks = lockedCategoryKeys.union(lockedCategoryKeys.compactMap(moved))
        if locks != lockedCategoryKeys {
            lockedCategoryKeys = locks
            saveLocks()
        }
        // The answer to "show only your languages?" goes with the playlist: the card is not offered again.
        if settings.dismissedTagSuggestions.contains(old) {
            updateSettings { $0.dismissedTagSuggestions.insert(new) }
        }
        updateLibrary { library in
            library.hiddenCategoryKeys.formUnion(library.hiddenCategoryKeys.compactMap(moved))
            // With the time each was hidden: sync carries it (docs/SYNC.md, "Hidden categories").
            for (key, date) in library.categoryHiddenAt {
                if let key = moved(key) { library.categoryHiddenAt[key] = max(library.categoryHiddenAt[key] ?? date, date) }
            }
            for (key, date) in library.hiddenChannels {
                if let key = moved(key) { library.hiddenChannels[key] = date }
            }
        }
    }

    /// Downloads a playlist that is not open, as adding it does: its catalogue is ready when it is opened, and its
    /// adult categories are locked like those of any added playlist.
    /// While something plays, it waits.
    func prefetchCatalogue(of playlist: Playlist) async {
        guard !holdsRefreshes else {
            refreshHold.addCatalogue(playlist.id)
            return
        }
        let hold = refreshHold
        let id = UUID()
        hold.downloads[id] = RefreshHold.Download(playlistID: playlist.id, isShown: false)
        defer { hold.downloads[id] = nil }
        let loader = self.loader
        do {
            let fresh = try await untilPlayback(.catalogue) { try await loader.load(playlist) }
            // Deleted meanwhile: nothing to keep.
            guard playlists.contains(where: { $0.id == playlist.id }) else { return }
            try await saveContentCache(fresh, for: playlist.id)
            if settings.lockAdultCategoriesAutomatically {
                lockAdultCategories(playlistID: playlist.id, content: fresh)
            }
        } catch {
            // Stopped by playback, it waits already (`playbackOpened`); failed, opening the playlist downloads it.
            if !(error is RefreshHold.Stopped) {
                hold.finished(.catalogue, playlist.id)
            } else if holdsRefreshes {
                hold.addCatalogue(playlist.id)
            }
            return
        }
        hold.finished(.catalogue, playlist.id)
        guard let position = playlists.firstIndex(where: { $0.id == playlist.id }) else { return }
        playlists[position].lastRefreshedAt = Date()
        savePlaylists()
    }
}
