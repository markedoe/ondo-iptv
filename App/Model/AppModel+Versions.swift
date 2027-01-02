import AVFoundation
import Foundation
import IPTVCore
import VideoToolbox
#if canImport(UIKit)
import UIKit
#elseif canImport(AppKit)
import AppKit
#endif

/// A film's versions (4K, Dolby Vision, HD, VOSTFR…): grouped once per catalogue in `ContentIndex` (`FilmVersions`,
/// IPTVCore), each film once in the lists, its versions as badges on its page. Favourites, history and progress stay per
/// stream; a film's state comes from its versions. "Group versions" off (Settings): each stream as the playlist lists it.
extension AppModel {
    private static let noVersions = FilmVersions.none()
    private static let noShows = SeriesVersions.none()

    /// The versions of the active catalogue's series, or each series alone when Settings' "Group versions" is off.
    var shows: SeriesVersions { settings.groupVersions ? index.shows : Self.noShows }

    /// The versions of `series` the viewer can see (`series` itself, and the others not in a hidden, locked or kids'
    /// category), in catalogue order.
    func visibleVersions(of series: Series) -> [Series] {
        let versions = shows.versions(of: series)
        guard versions.count > 1 else { return versions }
        let excluded = exclusions
        var seen = Set<String>()
        return versions.filter { ($0.id == series.id || !excluded.contains($0)) && seen.insert($0.id).inserted }
    }

    /// The ids of `versions` the viewer watched an episode of, the one watched last first; of a tie, the first in
    /// catalogue order (as `versionWatchedLast`, which the series' check mark comes from).
    private func seriesInProgress(among versions: [Series]) -> [String] {
        guard versions.count > 1, let playlist = activePlaylist else { return [] }
        let ids = Set(versions.map(\.id))
        var latest: [String: Date] = [:]
        for entry in library.history where entry.reference.type == .series && entry.reference.playlistID == playlist.id && ids.contains(entry.reference.itemID) {
            if latest[entry.reference.itemID].map({ entry.lastWatchedAt > $0 }) ?? true { latest[entry.reference.itemID] = entry.lastWatchedAt }
        }
        var seen = Set<String>()
        let ordered = versions.enumerated().compactMap { index, version -> (String, Date, Int)? in
            guard seen.insert(version.id).inserted, let time = latest[version.id] else { return nil }
            return (version.id, time, index)
        }
        return ordered.sorted { $0.1 != $1.1 ? $0.1 > $1.1 : $0.2 < $1.2 }.map(\.0)
    }

    var seriesCategoryNames: [String: String] {
        Dictionary(content.seriesCategories.map { ($0.id, $0.name) }, uniquingKeysWith: { first, _ in first })
    }

    /// The version a series' card opens and its page shows first (`SeriesVersions.defaultVersion`, the films' rules): the
    /// one watched last, else the one chosen last on this device, else, of those in the viewer's language, the best for the
    /// screen, else the first.
    func defaultVersion(of series: Series, among known: [Series]? = nil) -> Series {
        let versions = known ?? visibleVersions(of: series)
        guard versions.count > 1 else { return series }
        let names = seriesCategoryNames
        return SeriesVersions.defaultVersion(
            versions, inProgress: seriesInProgress(among: versions).first, chosen: settings.chosenSeriesVersions,
            support: pictureSupport, categoryName: { names[$0] }, viewer: viewerLanguage(.series, versions: versions.map(\.id))
        ) ?? series
    }

    /// A series' chips (`SeriesVersions.choices`), in the app's language: each says what sets its version apart ("4K
    /// Dolby Vision", "Original, French subtitles"); the one picked shows its seasons. `versions`: the visible ones. The
    /// labels and members are worked out once per catalogue and set of versions (`seriesChoicesCache`): the page asks on
    /// every pass of its body; the member each shows is read here.
    func seriesVersionChoices(_ versions: [Series]) -> [SeriesVersionChoice] {
        guard versions.count > 1 else { return [] }
        let key = versions.map(\.id).joined(separator: "\u{1F}")
        let choices: [SeriesVersionChoice]
        if let known = seriesChoicesCache[key] {
            choices = known
        } else {
            let names = seriesCategoryNames
            choices = SeriesVersions.choices(versions, categoryName: { names[$0] }, words: Self.versionWords)
            seriesChoicesCache[key] = choices
        }
        let watching = seriesInProgress(among: versions)
        let chosen = settings.chosenSeriesVersions
        return choices.map { choice in
            var choice = choice
            if let member = (watching + chosen).lazy.compactMap({ id in choice.members.first { $0.id == id } }).first {
                choice.preferred = member
            }
            return choice
        }
    }

    /// A version picked on a series' page, remembered on this device only: its card and page start from it.
    func rememberVersion(_ series: Series) {
        updateSettings { settings in
            guard settings.chosenSeriesVersions.first != series.id else { return }
            settings.chosenSeriesVersions = Array(([series.id] + settings.chosenSeriesVersions.filter { $0 != series.id }).prefix(AppSettings.maxChosenVersions))
        }
    }

    /// Whether a series is in My List: when one of its versions is.
    func isFavoriteSeries(_ series: Series) -> Bool {
        visibleVersions(of: series).contains { isFavorite(.series, id: $0.id) }
    }

    /// My List for a series: out of it, every version kept goes; into it, `version` (the one its page shows), else its
    /// default version.
    func toggleFavoriteSeries(_ series: Series, version: Series? = nil) {
        let versions = visibleVersions(of: series)
        let kept = versions.filter { isFavorite(.series, id: $0.id) }
        if kept.isEmpty {
            toggleFavorite(version ?? defaultVersion(of: series, among: versions))
        } else {
            for version in kept { toggleFavorite(version) }
        }
    }

    /// The versions of the active catalogue's films, or each stream alone when Settings' "Group versions" is off.
    var films: FilmVersions { settings.groupVersions ? index.films : Self.noVersions }

    /// The versions of `movie`'s film the viewer can see (`movie` itself, and the others not in a hidden, locked or kids'
    /// category), in catalogue order.
    func visibleVersions(of movie: Movie) -> [Movie] {
        let versions = films.versions(of: movie)
        guard versions.count > 1 else { return versions }
        let excluded = exclusions
        // A stream a panel lists twice (the same id) is one version.
        var seen = Set<String>()
        return versions.filter { ($0.id == movie.id || !excluded.contains($0)) && seen.insert($0.id).inserted }
    }

    /// The version a film's card plays and its page selects first (`FilmVersions.defaultVersion`): the one in progress,
    /// else the one chosen last on this device, else, of those in the viewer's language, the best for the screen, else the
    /// first.
    func defaultVersion(of movie: Movie, among known: [Movie]? = nil) -> Movie {
        defaultChoice(of: movie, among: known).movie
    }

    /// `defaultVersion(of:)` and why it is that one (`FilmVersions.defaultChoice`), for the player's title data.
    func defaultChoice(of movie: Movie, among known: [Movie]? = nil) -> (movie: Movie, reason: DefaultReason) {
        let versions = known ?? visibleVersions(of: movie)
        guard versions.count > 1 else { return (movie, .only) }
        let names = categoryNames
        // What the player measured, else the provider's: a Dolby Vision profile whose base layer this screen shows.
        var specs: [String: StreamSpecs] = [:]
        for version in versions { if let known = streamSpecs(for: version.id) { specs[version.id] = known } }
        return FilmVersions.defaultChoice(
            versions, inProgress: inProgress(among: versions).first, chosen: settings.chosenVersions, support: pictureSupport,
            categoryName: { names[$0] }, ranks: languageRanks(versions), specs: { specs[$0] }
        ) ?? (movie, .only)
    }

    /// The languages a title's `versions` (their ids) are chosen by: the sound and the subtitles chosen for it, else the
    /// open profile's (Settings, Player), else the app's (docs/TRACKS.md). Read at each choice, never kept with the groups,
    /// which every profile shares.
    func viewerLanguage(_ type: ContentType, versions: [String]) -> ViewerLanguage? {
        var memory: TitleTracks?
        if !library.titleTracks.isEmpty, let playlist = activePlaylist {
            let keys = versions.map { MediaReference(playlistID: playlist.id, type: type, itemID: $0).itemKey }
            memory = TrackMemory.remembered(library.titleTracks, keys: keys)
        }
        return ViewerLanguage(defaults: profileTrackDefaults, app: Locale.preferredLanguages.first, memory: memory)
    }

    /// How well the viewer understands each of a film's `versions` (`FilmVersions.languageRanks`), worked out once per
    /// catalogue, language and tracks read (`versionRanksCache`): a film's page asks on every pass of its body.
    private func languageRanks(_ versions: [Movie]) -> [Int]? {
        guard let viewer = viewerLanguage(.movie, versions: versions.map(\.id)) else { return nil }
        var key = viewer.audio + "|" + (viewer.subtitles ?? "")
        for version in versions {
            let specs = streamSpecs(for: version.id)
            key += "\u{1F}" + version.id
            if let audio = specs?.audioLanguages { key += "\u{1E}" + audio.joined(separator: ",") }
            if let subtitles = specs?.subtitleLanguages { key += "\u{1D}" + subtitles.joined(separator: ",") }
        }
        if let known = versionRanksCache[key] { return known }
        let names = categoryNames
        let ranks = FilmVersions.languageRanks(versions, categoryName: { names[$0] }, specs: { self.streamSpecs(for: $0) }, viewer: viewer)
        versionRanksCache[key] = ranks
        return ranks
    }

    /// The version whose name, poster and description from the provider `movie`'s page shows (`FilmVersions.told`).
    func toldMovie(of movie: Movie, among versions: [Movie]) -> Movie {
        guard versions.count > 1, let ranks = languageRanks(versions) else { return movie }
        return FilmVersions.told(movie, versions: versions, ranks: ranks)
    }

    /// The provider's details of the version that tells of a film, with its id; nil `details`: it gave none.
    struct ToldDetails {
        let id: String
        let details: MediaDetails?
    }

    /// The details the page of `movie` shows when `told` tells of the film. `loaded`: what was read for the version that told
    /// of it then; another version's are never shown. A version without details leaves those of the one opened.
    static func shownDetails(of movie: Movie, own: MediaDetails?, told: Movie, loaded: ToldDetails?) -> MediaDetails? {
        guard told.id != movie.id else { return own }
        guard let loaded, loaded.id == told.id else { return toldDetails(own: own, told: nil) }
        return loaded.details == nil ? own : toldDetails(own: own, told: loaded.details)
    }

    /// The details a film's page shows when another version than the one opened tells of it: `told`'s; what they lack, and
    /// everything until they are loaded, from `own`, but for what is written in its language (genre, description, poster).
    static func toldDetails(own: MediaDetails?, told: MediaDetails?) -> MediaDetails? {
        guard var details = told else {
            var waiting = own
            waiting?.plot = nil
            waiting?.genre = nil
            waiting?.posterURL = nil
            return waiting
        }
        details.cast = details.cast ?? own?.cast
        details.director = details.director ?? own?.director
        details.releaseDate = details.releaseDate ?? own?.releaseDate
        details.rating = details.rating ?? own?.rating
        details.durationSeconds = details.durationSeconds ?? own?.durationSeconds
        details.backdropURL = details.backdropURL ?? own?.backdropURL
        details.trailerYouTubeID = details.trailerYouTubeID ?? own?.trailerYouTubeID
        return details
    }

    /// The entry `version`'s Play goes on from and its page shows: its own, or that of the version of the same film and
    /// length watched last (`sharedResume`). `versions`: the film's visible ones.
    func resumeEntry(of version: Movie, among versions: [Movie]) -> HistoryEntry? {
        sharedResume(of: version, among: versions) ?? progress(movie: version)
    }

    /// The entry of another of the film's `versions` that `version` goes on from (`SharedResume.source`), nil when it keeps
    /// its own. The lengths: the player's, kept with the progress, else the provider's details already read. No request,
    /// and nothing is kept of it.
    func sharedResume(of version: Movie, among versions: [Movie]) -> HistoryEntry? {
        let others = othersInProgress(version, among: versions)
        guard let places = self.places(of: version, others) else { return nil }
        _ = detailsRevision  // redraw the page when a length arrives
        let own = progress(movie: version).flatMap { $0.isStarted ? $0 : nil }
        return SharedResume.source(length: filmLength(version.id, own), ownWatchedAt: places.ownWatchedAt,
                                   ownPosition: places.ownPosition, others: places.others)
            .map { others[$0] }
    }

    /// What the player compares once it has read the length of the film `item` plays (`SharedResume.offer`): the places of
    /// its other visible versions. Nil without any, or when it starts from one of them already (`sharedResume`).
    func placesElsewhere(for item: PlaybackItem) -> SharedResume.Elsewhere? {
        guard item.reference.type == .movie, item.reference.playlistID == activePlaylist?.id,
              let movie = index.moviesByID[item.reference.itemID] else { return nil }
        let versions = visibleVersions(of: movie)
        guard sharedResume(of: movie, among: versions) == nil else { return nil }
        return places(of: movie, othersInProgress(movie, among: versions))
    }

    private func places(of version: Movie, _ others: [HistoryEntry]) -> SharedResume.Elsewhere? {
        guard !others.isEmpty else { return nil }
        let own = progress(movie: version).flatMap { $0.isStarted ? $0 : nil }
        return SharedResume.Elsewhere(
            ownWatchedAt: own?.lastWatchedAt, ownPosition: own.flatMap { $0.isFinished ? nil : $0.position },
            others: others.map {
                SharedResume.Watched(position: $0.position, length: filmLength($0.reference.itemID, $0), watchedAt: $0.lastWatchedAt, resumable: true)
            })
    }

    /// None when films are not resumed (the setting).
    private func othersInProgress(_ version: Movie, among versions: [Movie]) -> [HistoryEntry] {
        guard versions.count > 1, settings.resumePlayback else { return [] }
        return versions.filter { $0.id != version.id }.compactMap { progress(movie: $0) }.filter(\.isResumable)
    }

    /// The player's length, kept with the progress, else the provider's.
    private func filmLength(_ id: String, _ entry: HistoryEntry?) -> Double? {
        SharedResume.length(measured: entry?.duration, provider: movieDetailsCache[id]?.durationSeconds)
    }

    /// The entries of the film's other versions in progress, which the Continue Watching card of `entry` stands for too
    /// (`continueWatching`).
    func behindCard(_ entry: HistoryEntry) -> [HistoryEntry] {
        guard entry.reference.type == .movie, entry.reference.playlistID == activePlaylist?.id,
              let movie = index.moviesByID[entry.reference.itemID] else { return [] }
        return films.versions(of: movie).filter { $0.id != movie.id }.compactMap { progress(movie: $0) }.filter(\.isResumable)
    }

    /// The ids of `versions` that can be resumed, the one watched last first.
    private func inProgress(among versions: [Movie]) -> [String] {
        versions.compactMap { version -> (id: String, watched: Date)? in
            guard let entry = progress(movie: version), entry.isResumable else { return nil }
            return (version.id, entry.lastWatchedAt)
        }.sorted { $0.watched > $1.watched }.map(\.id)
    }

    /// A film's chips (`FilmVersions.choices`), in their order, in the app's language: versions that play the same thing
    /// are one ("Standard", "4K Dolby Vision"), which plays the member in progress, else the one chosen last, else its
    /// first. `versions`: the film's visible ones. The chips' labels and members are worked out once per catalogue and
    /// set of versions (`versionChoicesCache`, emptied with each catalogue), in words read once (`versionWords`): a
    /// film's page and its Continue Watching card ask on every pass of their body; the member each plays is read here.
    func versionChoices(_ versions: [Movie]) -> [VersionChoice] {
        guard versions.count > 1 else { return versions.map { VersionChoice(label: Self.versionWords.standard, members: [$0], preferred: $0) } }
        // What is known of each version's stream (AppModel+StreamSpecs) is part of what the chips say.
        let specs = Dictionary(versions.map { ($0.id, streamSpecs(for: $0.id)) }, uniquingKeysWith: { first, _ in first })
        let key = versions.map { version in
            // Measured or not: a range the provider gives does not overrule the name (`StreamSpecs.labelled`).
            version.id + "\u{1E}" + ((specs[version.id] ?? nil)?.source == .measured ? "m" : "") + (FilmVersions.specKey(specs[version.id] ?? nil)?.map { $0 ?? "" }.joined(separator: "\u{1D}") ?? "")
        }.joined(separator: "\u{1F}")
        let choices: [VersionChoice]
        if let known = versionChoicesCache[key] {
            choices = known
        } else {
            let names = categoryNames
            choices = FilmVersions.choices(versions, categoryName: { names[$0] }, words: Self.versionWords, specs: { specs[$0] ?? nil })
            versionChoicesCache[key] = choices
        }
        let watching = inProgress(among: versions)
        let chosen = settings.chosenVersions
        return choices.map { choice in
            var choice = choice
            choice.preferred = FilmVersions.preferred(choice.members, inProgress: watching, chosen: chosen) ?? choice.preferred
            return choice
        }
    }

    /// The other streams of `movie`'s chip, tried in turn when it fails to start (`VersionChoice.playOrder`): the
    /// versions that play the same thing, visible ones of the same headers only. Empty when its chip has one stream.
    func fallbacks(for movie: Movie) -> [Movie] {
        let versions = visibleVersions(of: movie)
        guard versions.count > 1, let choice = versionChoices(versions).first(where: { $0.contains(movie.id) }) else { return [] }
        return choice.playOrder.filter { $0.id != movie.id && $0.headers == movie.headers }
    }

    /// The words of the chips in the app's language, read once.
    static let versionWords = VersionWords.app()

    var categoryNames: [String: String] {
        Dictionary(content.movieCategories.map { ($0.id, $0.name) }, uniquingKeysWith: { first, _ in first })
    }

    /// `items` with each film once and each series once: the first of its versions stands for it.
    func distinctTitles(_ items: [ShowcaseItem]) -> [ShowcaseItem] {
        let films = self.films
        let shows = self.shows
        guard films.isGrouped || shows.isGrouped, items.count > 1 else { return items }
        var seen = Set<Int>()
        var seenSeries = Set<Int>()
        return items.filter { item in
            switch item {
            case .movie(let movie):
                guard let group = films.group(of: movie) else { return true }
                return seen.insert(group).inserted
            case .series(let series):
                guard let group = shows.group(of: series) else { return true }
                return seenSeries.insert(group).inserted
            }
        }
    }

    /// What a Continue Watching card says of its stream when its film has several versions: its chip ("4K Dolby Vision",
    /// "Standard"); nil for a film of one version, a series or a channel. Continue Watching stays per stream.
    func versionLabel(for entry: HistoryEntry) -> String? {
        guard entry.reference.type == .movie, let movie = index.moviesByID[entry.reference.itemID] else { return nil }
        _ = detailsRevision  // redraw the card when details arrive, as the page
        let versions = visibleVersions(of: movie)
        guard versions.count > 1 else { return nil }
        let choices = versionChoices(versions)
        guard choices.count > 1 else { return nil }
        return choices.first { $0.contains(movie.id) }?.label
    }

    /// Whether a film is in My List: when one of its versions is.
    func isFavoriteFilm(_ movie: Movie) -> Bool {
        visibleVersions(of: movie).contains { isFavorite(.movie, id: $0.id) }
    }

    /// My List for a film: out of it, every version kept goes; into it, `version` (the one its page selects), else the
    /// film's default version. Each stream is kept as before.
    func toggleFavoriteFilm(_ movie: Movie, version: Movie? = nil) {
        let versions = visibleVersions(of: movie)
        let kept = versions.filter { isFavorite(.movie, id: $0.id) }
        if kept.isEmpty {
            toggleFavorite(version ?? defaultVersion(of: movie, among: versions))
        } else {
            for stream in kept { toggleFavorite(stream) }
        }
    }

    /// A film's card: its default version plays.
    func playFilm(_ movie: Movie) {
        play(defaultVersion(of: movie))
    }

    /// A version picked on a film's page, remembered on this device only (settings are not synced): its card and page
    /// start from it.
    func rememberVersion(_ movie: Movie) {
        updateSettings { settings in
            guard settings.chosenVersions.first != movie.id else { return }
            settings.chosenVersions = Array(([movie.id] + settings.chosenVersions.filter { $0 != movie.id }).prefix(AppSettings.maxChosenVersions))
        }
    }

    /// What the screen shows, for the version of a title that plays first: HDR (AVFoundation), Dolby Vision (a hardware
    /// decoder for it on an HDR screen), and a 4K screen (its native size: a Mac's 4K or 5K display; no iPhone nor iPad is).
    /// Read once, and again when the screen changes (`screenChanged`).
    var pictureSupport: PictureSupport {
        _ = screenRevision  // redraw the page when it changes
        if let readSupport { return readSupport }
        let read = Self.support(of: Self.screen)
        readSupport = read
        return read
    }

    /// A display plugged in or out, or the window on another one (Mac): the screen is read again, and a page open follows.
    func screenChanged() {
        // Not read yet: nothing chosen by it.
        guard let before = readSupport else { return }
        Self.screen = Self.readScreen()
        let now = Self.support(of: Self.screen)
        guard now != before else { return }
        readSupport = now
        screenRevision &+= 1
    }

    /// What the versions are chosen for on a screen.
    static func support(of screen: TitleData.Screen) -> PictureSupport {
        PictureSupport(hdr: screen.hdr10 == true, dolbyVision: screen.dolbyVision == true, uhd: max(screen.width, screen.height) >= 3840)
    }

    /// What the title data panel shows of this screen: its size, HDR (HDR10 and HLG on Apple's screens), Dolby Vision and a
    /// decoder for it; HDR10+ is not read.
    private(set) static var screen: TitleData.Screen = readScreen()

    private static func readScreen() -> TitleData.Screen {
        let hdr = AVPlayer.eligibleForHDRPlayback
        let decoder = VTIsHardwareDecodeSupported(kCMVideoCodecType_DolbyVisionHEVC)
        #if canImport(UIKit)
        let size = UIScreen.main.nativeBounds.size
        #elseif canImport(AppKit)
        let size = NSScreen.main.map { $0.convertRectToBacking($0.frame).size } ?? .zero
        #else
        let size = CGSize.zero
        #endif
        let long = Int(max(size.width, size.height))
        let short = Int(min(size.width, size.height))
        return TitleData.Screen(width: long, height: short, hdr10: hdr, hdr10Plus: nil, hlg: hdr, dolbyVision: hdr && decoder, dolbyVisionDecoder: decoder)
    }

    /// `screen` with the sound output of the moment (headphones, AirPlay, a receiver over HDMI): its channels at most
    /// and Spatial Audio, read from `AVAudioSession` (cheap property reads) on iPhone and iPad; the Mac has none.
    static func screenWithSound() -> TitleData.Screen {
        var screen = Self.screen
        #if os(iOS)
        let session = AVAudioSession.sharedInstance()
        screen.outputChannels = session.maximumOutputNumberOfChannels
        screen.spatialAudio = session.currentRoute.outputs.contains { $0.isSpatialAudioEnabled }
        #endif
        return screen
    }

    /// This build's version and number: "2.0.0 (1086)".
    static let appVersion: String = {
        let info = Bundle.main.infoDictionary
        let version = info?["CFBundleShortVersionString"] as? String ?? "–"
        let build = info?["CFBundleVersion"] as? String ?? "–"
        return "\(version) (\(build))"
    }()
}

extension VersionWords {
    /// The words of a film version's chip in the app's language (`bundle`: another language's, for tests).
    static func app(bundle: Bundle = .main) -> VersionWords {
        var words = VersionWords()
        words.standard = String(localized: "Standard", bundle: bundle)
        words.numbered = { number in String(localized: "Version \(number)", bundle: bundle) }
        words.fullHD = String(localized: "Full HD", bundle: bundle)
        words.hd = String(localized: "HD", bundle: bundle)
        words.sd = String(localized: "SD", bundle: bundle)
        words.multilingual = String(localized: "Multilingual", bundle: bundle)
        words.french = String(localized: "French", bundle: bundle)
        words.frenchFrance = String(localized: "French (France)", bundle: bundle)
        words.frenchQuebec = String(localized: "French (Quebec)", bundle: bundle)
        words.frenchInternational = String(localized: "French (international)", bundle: bundle)
        words.original = String(localized: "Original language", bundle: bundle)
        words.english = String(localized: "English", bundle: bundle)
        words.spanish = String(localized: "Spanish", bundle: bundle)
        words.german = String(localized: "German", bundle: bundle)
        words.italian = String(localized: "Italian", bundle: bundle)
        words.portuguese = String(localized: "Portuguese", bundle: bundle)
        words.arabic = String(localized: "Arabic", bundle: bundle)
        words.frenchSubtitles = String(localized: "Original, French subtitles", bundle: bundle)
        words.subtitled = String(localized: "Original, subtitled", bundle: bundle)
        words.cinemaCopy = { marker in String(localized: "Cinema copy (\(marker))", bundle: bundle) }
        return words
    }
}
