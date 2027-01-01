import Foundation
import IPTVCore

/// The other sources of a film or an episode that stopped (docs/PLAYBACK-RECOVERY.md): what the player may ask the viewer
/// about, in order. Asking changes nothing the viewer chose (`chosenVersions`, `chosenSeriesVersions`): a switch is for
/// the playback only.
extension AppModel {
    /// At most this many other versions of a series are asked for their episodes.
    static let maxEpisodeVersions = 3

    /// The source `item` started from, and the others the viewer may be asked about when it stops, in order
    /// (`PlaybackAlternates`): a film's other streams and versions; an episode's same season and number in its series'
    /// other versions (their episodes as kept, else asked of the provider). Nil for anything else, and for a download.
    func playSources(for item: PlaybackItem) async -> (playing: PlaySource, others: [PlaySource])? {
        guard let playlist = activePlaylist, item.reference.playlistID == playlist.id, !item.isLive, !item.isCatchup,
              !item.streamURL.isFileURL else { return nil }
        let factory = PlaybackFactory(playlist: playlist, account: content.account)
        let failing = failingSources(of: playlist.id)
        switch item.reference.type {
        case .movie: return filmSources(item, factory: factory, failing: failing)
        case .series: return await episodeSources(item, factory: factory, failing: failing)
        case .live: return nil
        }
    }

    /// A source of what `item` plays (`sourceID` nil: the one it started) gave up with the network up: remembered for its
    /// playlist, on this device, so that it is asked about last for a while. It changes nothing by itself.
    func sourceFailed(_ item: PlaybackItem, sourceID: String?, now: Date = Date()) {
        let reference = item.reference
        guard reference.type != .live else { return }
        var memory = sourceMemory(of: reference.playlistID)
        memory.failed(Self.sourceKey(item, sourceID: sourceID), now: now.timeIntervalSince1970)
        _ = memory.failing(now: now.timeIntervalSince1970)
        saveSourceMemory(memory, of: reference.playlistID)
    }

    /// A source of what `item` plays (`sourceID` nil: the one it started) played well again (a minute in a row,
    /// `PlaybackRecovery.playedWell`): it no longer failed lately, and is asked about in its own place again.
    func sourceRecovered(_ item: PlaybackItem, sourceID: String?) {
        let reference = item.reference
        guard reference.type != .live else { return }
        var memory = sourceMemory(of: reference.playlistID)
        guard memory.recovered(Self.sourceKey(item, sourceID: sourceID)) else { return }
        saveSourceMemory(memory, of: reference.playlistID)
    }

    /// The id the memory of failing sources keeps `sourceID` under (nil: what `item` started).
    static func sourceKey(_ item: PlaybackItem, sourceID: String?) -> String {
        let reference = item.reference
        return sourceID ?? reference.episodeID.map { "\(reference.itemID)/\($0)" } ?? reference.itemID
    }

    private func saveSourceMemory(_ memory: SourceMemory, of playlistID: UUID) {
        sourceMemories[playlistID] = memory
        let store = cacheStore
        let entries = memory.entries
        let name = Self.failingSourcesName(playlistID)
        Task.detached(priority: .utility) { try? store.save(entries, name: name) }
    }

    static func failingSourcesName(_ playlistID: UUID) -> String { "failing-sources-\(playlistID.uuidString)" }

    /// The sources that failed lately for a playlist: read once from the device, kept half an hour (`SourceMemory`).
    private func sourceMemory(of playlistID: UUID) -> SourceMemory {
        if let known = sourceMemories[playlistID] { return known }
        let kept = cacheStore.load([String: Double].self, name: Self.failingSourcesName(playlistID)) ?? [:]
        let memory = SourceMemory(entries: kept)
        sourceMemories[playlistID] = memory
        return memory
    }

    func failingSources(of playlistID: UUID, now: Date = Date()) -> Set<String> {
        var memory = sourceMemory(of: playlistID)
        let failing = memory.failing(now: now.timeIntervalSince1970)
        sourceMemories[playlistID] = memory
        return failing
    }

    private static func sourceCandidate(id: String, chip: String, tags: [VersionTag], language: String, sameHeaders: Bool) -> SourceCandidate {
        let quality: Int
        if tags.contains(.uhd) {
            quality = 4
        } else if tags.contains(.fhd) {
            quality = 3
        } else if tags.contains(.hd) {
            quality = 2
        } else if tags.contains(.sd) {
            quality = 1
        } else {
            quality = 0
        }
        return SourceCandidate(id: id, chip: chip, language: language, quality: quality, sameHeaders: sameHeaders)
    }

    /// A chip's label for one of its streams: its place among them when it has several ("Full HD · French (stream 2)").
    private static func sourceLabel(_ label: String, place: Int?, of count: Int) -> String {
        guard count > 1, let place else { return label }
        return String(localized: "\(label) (stream \(place + 1))")
    }

    private func filmSources(_ item: PlaybackItem, factory: PlaybackFactory, failing: Set<String>) -> (playing: PlaySource, others: [PlaySource])? {
        guard let movie = index.moviesByID[item.reference.itemID] else { return nil }
        // The versions the viewer can see: none from a hidden category.
        let versions = visibleVersions(of: movie)
        let choices = versionChoices(versions)
        let names = categoryNames
        let standard = Self.versionWords.standard
        func chip(_ id: String) -> VersionChoice? { choices.first { $0.contains(id) } }
        func label(_ id: String) -> String {
            guard let choice = chip(id) else { return standard }
            return Self.sourceLabel(choice.label, place: choice.members.firstIndex { $0.id == id }, of: choice.members.count)
        }
        let languages = Dictionary(
            zip(versions.map(\.id), FilmVersions.languageKeys(versions, categoryName: { names[$0] })), uniquingKeysWith: { first, _ in first }
        )
        func candidate(_ version: Movie) -> SourceCandidate {
            Self.sourceCandidate(id: version.id, chip: chip(version.id)?.label ?? standard,
                                 tags: FilmVersions.tags(name: version.name, categoryName: names[version.categoryID]), language: languages[version.id] ?? "",
                                 sameHeaders: version.headers == movie.headers)
        }
        let byID = Dictionary(versions.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        let others = PlaybackAlternates.of(playing: candidate(movie), candidates: versions.map(candidate), failing: failing).compactMap { found -> PlaySource? in
            guard let version = byID[found.id] else { return nil }
            let its = factory.item(for: version)
            return PlaySource(id: version.id, label: label(version.id), streamURL: its.streamURL, fallbackURLs: its.fallbackURLs, kind: found.kind)
        }
        let own = factory.item(for: movie)
        // A panel can give two rows one address: the address playing is no other source, and each other one once.
        var seen: Set<URL> = [own.streamURL]
        return (PlaySource(id: movie.id, label: label(movie.id), streamURL: own.streamURL, fallbackURLs: own.fallbackURLs),
                others.filter { seen.insert($0.streamURL).inserted })
    }

    private func episodeSources(_ item: PlaybackItem, factory: PlaybackFactory, failing: Set<String>) async -> (playing: PlaySource, others: [PlaySource])? {
        guard let episodeID = item.reference.episodeID, let series = index.seriesByID[item.reference.itemID] else { return nil }
        guard let episode = await knownEpisodes(of: series).first(where: { $0.id == episodeID }) else { return nil }
        let versions = visibleVersions(of: series)
        let choices = seriesVersionChoices(versions)
        let names = seriesCategoryNames
        let standard = Self.versionWords.standard
        func chip(_ id: String) -> SeriesVersionChoice? { choices.first { $0.contains(id) } }
        func label(_ id: String) -> String {
            guard let choice = chip(id) else { return standard }
            return Self.sourceLabel(choice.label, place: choice.members.firstIndex { $0.id == id }, of: choice.members.count)
        }
        let languages = Dictionary(
            zip(versions.map(\.id), SeriesVersions.languageKeys(versions, categoryName: { names[$0] })), uniquingKeysWith: { first, _ in first }
        )
        func candidate(_ show: Series, id: String, same: Episode) -> SourceCandidate {
            Self.sourceCandidate(id: id, chip: chip(show.id)?.label ?? standard,
                                 tags: FilmVersions.tags(name: show.name, categoryName: names[show.categoryID]), language: languages[show.id] ?? "",
                                 sameHeaders: same.headers == episode.headers)
        }
        // The same season and number only, in a version that has it: an episode without a number has no twin.
        var found: [(id: String, show: Series, episode: Episode)] = []
        if episode.number > 0 {
            for sibling in versions.filter({ $0.id != series.id }).prefix(Self.maxEpisodeVersions) {
                guard let same = await knownEpisodes(of: sibling).first(where: { $0.season == episode.season && $0.number == episode.number }) else { continue }
                found.append(("\(sibling.id)/\(same.id)", sibling, same))
            }
        }
        let ownID = "\(series.id)/\(episode.id)"
        let others = PlaybackAlternates.of(
            playing: candidate(series, id: ownID, same: episode),
            candidates: found.map { candidate($0.show, id: $0.id, same: $0.episode) }, failing: failing
        ).compactMap { alternate -> PlaySource? in
            guard let match = found.first(where: { $0.id == alternate.id }) else { return nil }
            let its = factory.item(for: match.episode, in: match.show)
            return PlaySource(id: match.id, label: label(match.show.id), streamURL: its.streamURL, fallbackURLs: its.fallbackURLs, kind: alternate.kind)
        }
        let own = factory.item(for: episode, in: series)
        var seen: Set<URL> = [own.streamURL]
        return (PlaySource(id: ownID, label: label(series.id), streamURL: own.streamURL, fallbackURLs: own.fallbackURLs),
                others.filter { seen.insert($0.streamURL).inserted })
    }

    /// The episodes of `series` as kept, else asked of the provider; none when it does not answer (no message: nobody
    /// asked for them).
    private func knownEpisodes(of series: Series) async -> [Episode] {
        if let kept = seriesDetailsCache[series.id]?.seasons.flatMap(\.episodes), !kept.isEmpty { return kept }
        if !series.episodes.isEmpty { return series.episodes }
        return (try? await details(for: series))?.seasons.flatMap(\.episodes) ?? []
    }
}
