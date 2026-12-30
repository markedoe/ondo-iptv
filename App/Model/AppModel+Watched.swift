import Foundation
import IPTVCore

/// Watched titles: the badge on every thumbnail, the state and the "Mark as Watched" / "Mark as Unwatched" buttons of
/// the pages. Watched is the state the end of playback leaves (`HistoryEntry.isFinished`), kept in the open profile's
/// library: sync carries it like any position (docs/SYNC.md).
extension AppModel {
    /// The movies (each version of a film once one is) and the series (every episode known; a series of several versions,
    /// each version's key, once its version watched last is) watched in the active playlist, as `ShowcaseItem.id` keys.
    /// Made again only when the history, the catalogue or the known seasons change: a card asks it with one set lookup.
    var watchedKeys: Set<String> {
        // Read on every call, so that a view asking this is redrawn when they change.
        let history = library.history
        let movies = content.movies
        let series = content.series
        let revision = detailsRevision
        let playlist = activePlaylist?.id
        let grouped = settings.groupVersions
        let visibility = WatchedKeysCache.Visibility(
            hidden: library.hiddenCategoryKeys, tags: library.hiddenCategoryTags, words: library.hiddenCategoryWords,
            locked: lockedCategoryKeys, locks: isParentalControlActive, profile: activeProfile.id, plots: plotLanguages?.id
        )
        if let cached = watchedKeysCache, cached.playlist == playlist, cached.revision == revision, cached.grouped == grouped,
           cached.history == history, cached.movies == movies, cached.series == series, cached.visibility == visibility {
            return cached.keys
        }
        let watched = WatchedTitles(history: history, playlistID: playlist)
        var keys = Set(films.expand(watched.movies).map { "m-" + $0 })
        for seriesID in watched.episodes.keys {
            // Its seasons as known: the provider's, else the playlist's own episodes (an M3U playlist lists them).
            let known: [String]
            if let details = seriesDetailsCache[seriesID] {
                known = details.seasons.flatMap(\.episodes).map(\.id)
            } else if let episodes = index.seriesByID[seriesID]?.episodes, !episodes.isEmpty {
                known = episodes.map(\.id)
            } else {
                continue
            }
            if watched.isSeriesWatched(seriesID, episodeIDs: known) { keys.insert("s-" + seriesID) }
        }
        // A series of several versions is watched as its version watched last is: not as a film, whose versions are the
        // same content. A series' versions are other provider series, with their own episodes (one ahead, one with season
        // 1 only): one watched to its end says nothing of the others, unless it is the one the viewer is on. Among the
        // versions the viewer can see, as `defaultVersion(of:)` takes the one its card opens.
        let watchedSeries = keys.compactMap { $0.hasPrefix("s-") ? String($0.dropFirst(2)) : nil }
        let shows = self.shows
        if !watchedSeries.isEmpty, shows.isGrouped {
            let latest = Self.latestSeriesWatch(history, playlistID: playlist)
            let excluded = exclusions
            let groups: [(id: String, visible: [Series], all: [Series])] = watchedSeries.compactMap { id in
                guard let series = index.seriesByID[id], !excluded.contains(series) else { return nil }
                let all = shows.versions(of: series)
                let visible = all.filter { !excluded.contains($0) }
                return visible.count > 1 ? (id, visible, all) : nil
            }
            // A version watched to its end that is not the one watched last: not watched as the series.
            for group in groups where Self.versionWatchedLast(group.visible, latest: latest) != group.id { keys.remove("s-" + group.id) }
            // The one watched last, watched: the series is, every version's card.
            for group in groups where Self.versionWatchedLast(group.visible, latest: latest) == group.id {
                for version in group.all { keys.insert("s-" + version.id) }
            }
        }
        watchedKeysCache = WatchedKeysCache(
            playlist: playlist, revision: revision, grouped: grouped, history: history, movies: movies, series: series,
            visibility: visibility, keys: keys
        )
        return keys
    }

    /// The last time each series of the playlist was watched (its latest history entry), by series id.
    static func latestSeriesWatch(_ history: [HistoryEntry], playlistID: UUID?) -> [String: Date] {
        var latest: [String: Date] = [:]
        for entry in history where entry.reference.type == .series && entry.reference.playlistID == playlistID {
            if latest[entry.reference.itemID].map({ entry.lastWatchedAt > $0 }) ?? true { latest[entry.reference.itemID] = entry.lastWatchedAt }
        }
        return latest
    }

    /// The version of a series watched last (`versions`, its versions; `latest`, `latestSeriesWatch`): the one its card
    /// opens and its page shows (`defaultVersion(of:)`'s first rule), so the one whose state the series has. Nil when none
    /// was watched; the first in catalogue order of a tie.
    static func versionWatchedLast(_ versions: [Series], latest: [String: Date]) -> String? {
        var best: (id: String, at: Date)?
        for version in versions {
            guard let time = latest[version.id] else { continue }
            if best.map({ time > $0.at }) ?? true { best = (version.id, time) }
        }
        return best?.id
    }

    func isWatched(_ item: ShowcaseItem) -> Bool {
        watchedKeys.contains(item.id)
    }

    func isWatched(episode: Episode, in series: Series) -> Bool {
        progress(episode: episode, in: series)?.isFinished == true
    }

    /// Marks a film watched (the version its page shows, else its default one) or, unwatched, every version watched.
    func setWatched(_ watched: Bool, movie: Movie, version: Movie? = nil, duration: Int? = nil) {
        guard let playlist = activePlaylist else { return }
        if watched {
            let stream = version ?? defaultVersion(of: movie)
            let time = syncStamp()
            updateLibrary {
                $0.markWatched(HistoryEntry(
                    reference: MediaReference(playlistID: playlist.id, type: .movie, itemID: stream.id),
                    title: stream.name, imageURL: stream.posterURL, duration: Double(duration ?? 0)
                ), now: time)
            }
        } else {
            let time = syncStamp()
            // Every version, those of a hidden category too: the badge counts them all (`watchedKeys`).
            let versions = films.versions(of: movie) + [movie]
            updateLibrary { library in
                for stream in versions {
                    library.markUnwatched(MediaReference(playlistID: playlist.id, type: .movie, itemID: stream.id), now: time)
                }
            }
        }
        syncSoon()
    }

    /// Marks episodes of `series` watched or unwatched, in their order (`UserLibrary.markEpisodes`): watched, the last one
    /// is the latest, so Continue Watching goes on after it as after playback; unwatched, Play starts again at the first;
    /// never behind a later episode the viewer is watching. At most `UserLibrary.bulkMarkLimit` at once.
    func setWatched(_ watched: Bool, episodes: [Episode], in series: Series) {
        guard let playlist = activePlaylist, !episodes.isEmpty, episodes.count <= UserLibrary.bulkMarkLimit else { return }
        var seen = Set<String>()
        let entries = episodes.filter { seen.insert($0.id).inserted }.map { episode in
            HistoryEntry(
                reference: MediaReference(playlistID: playlist.id, type: .series, itemID: series.id, episodeID: episode.id),
                title: series.name, subtitle: "\(episode.code) · \(episode.title)", imageURL: episode.posterURL ?? series.coverURL,
                duration: Double(episode.durationSeconds ?? 0)
            )
        }
        let order = episodeOrder(of: series)
        let stamps = entries.map { _ in syncStamp() }
        updateLibrary { $0.markEpisodes(entries, watched: watched, order: order, stamps: stamps) }
        syncSoon()
    }

    /// Every episode of `series` in season order: its seasons as known, else the playlist's own list.
    func episodeOrder(of series: Series) -> [String] {
        if let details = seriesDetailsCache[series.id] { return details.seasons.flatMap(\.episodes).map(\.id) }
        return series.episodes.sorted { ($0.season, $0.number) < ($1.season, $1.number) }.map(\.id)
    }

    /// Whether a page offers to mark `count` episodes at once (a series, a season): not past `UserLibrary.bulkMarkLimit`.
    static func canMarkAtOnce(_ count: Int) -> Bool {
        (1...UserLibrary.bulkMarkLimit).contains(count)
    }

    /// The whole series as its page shows it: every episode of that version's seasons as known, when there are no more
    /// than `UserLibrary.bulkMarkLimit`. Another version's episodes are its own (the page's state is this version's,
    /// `isWatched(series:details:)`): never marked or unmarked from here.
    func setWatched(_ watched: Bool, series: Series, details: SeriesDetails) {
        var seen = Set<String>()
        let episodes = details.seasons.flatMap(\.episodes).filter { seen.insert($0.id).inserted }
        setWatched(watched, episodes: episodes, in: series)
    }

    /// A series' page: watched once every episode of the version it shows is; never through another version, whose
    /// episodes are not these.
    func isWatched(series: Series, details: SeriesDetails) -> Bool {
        WatchedTitles(history: library.history, playlistID: activePlaylist?.id)
            .isSeriesWatched(series.id, episodeIDs: details.seasons.lazy.flatMap(\.episodes).map(\.id))
    }

    /// A film's page: watched once one of its versions is.
    func isWatchedFilm(_ movie: Movie) -> Bool {
        films.versions(of: movie).contains { progress(movie: $0)?.isFinished == true }
    }
}

/// What `watchedKeys` was made from, and its result.
struct WatchedKeysCache {
    let playlist: UUID?
    let revision: Int
    let grouped: Bool
    let history: [HistoryEntry]
    let movies: [Movie]
    let series: [Series]
    /// What hides a version (`exclusions`), as it is stored: cheap to compare on every card's call.
    let visibility: Visibility
    let keys: Set<String>

    struct Visibility: Equatable {
        let hidden: Set<String>
        let tags: [String: Date]
        let words: [String: Date]
        let locked: Set<String>
        let locks: Bool
        let profile: UUID
        let plots: UUID?
    }
}
