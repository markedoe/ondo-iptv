import Foundation
import IPTVCore

/// What each profile saw of Home's carousel (`CarouselMemory`): on this device only, never synced, in a document of its own
/// (`carousel-<library>`), read once then kept at hand, written off the main thread, gone with the profile.
final class CarouselMemories {
    private let store: FileStore
    /// One write at a time, in their order.
    private let queue = DispatchQueue(label: "Ondo.CarouselMemories", qos: .utility)
    private var memories: [UUID: CarouselMemory] = [:]
    /// The playlist whose carousel was picked last, and `TMDbMetadata.carouselRevision` as it was first: what the store
    /// kept of its titles is read once that revision has moved.
    private var playlist: UUID?
    private var firstRevision = 0

    init(store: FileStore) {
        self.store = store
    }

    static func document(_ profile: Profile) -> String { "carousel-" + profile.libraryDocumentName }

    func memory(of profile: Profile) -> CarouselMemory {
        if let known = memories[profile.id] { return known }
        let read = store.load(CarouselMemory.self, name: Self.document(profile)) ?? CarouselMemory()
        memories[profile.id] = read
        return read
    }

    /// Changes what `profile` saw, at once, and writes it when it is something new.
    func update(_ profile: Profile, _ change: (CarouselMemory) -> CarouselMemory) {
        let before = memory(of: profile)
        let after = change(before)
        guard after != before else { return }
        memories[profile.id] = after
        let store = store
        queue.async { try? store.save(after, name: Self.document(profile), keepingPrevious: false) }
    }

    /// The profile is deleted: its document too, after any write under way.
    func remove(_ profile: Profile) {
        memories[profile.id] = nil
        let store = store
        queue.async { store.remove(name: Self.document(profile)) }
    }

    /// `old` has another ID now (`new`).
    func rename(_ old: Profile, to new: Profile) {
        let known = memory(of: old)
        remove(old)
        update(new) { _ in known }
    }

    /// Waits for the writes under way.
    func flush() { queue.sync {} }

    /// Whether what the store kept of `playlist`'s titles was read, `revision` being `TMDbMetadata.carouselRevision`: a
    /// carousel picked before is not the day's yet.
    func isWhole(playlist id: UUID, revision: Int) -> Bool {
        if playlist != id {
            firstRevision = playlist == nil ? 0 : revision
            playlist = id
        }
        return revision > firstRevision
    }
}

extension AppModel {
    /// Home comes on screen, or Ondo to the front: its carousel is that day's from now on. While it stays there, midnight
    /// does not change it under the viewer.
    func startCarouselDay(now: Date = .now) {
        let today = RecentReleases.today(now)
        if carouselDay != today { carouselDay = today }
    }

    /// This title's page of the carousel was seen (`CarouselRotation.seenSeconds`): the next days' go by it, never the one
    /// on screen.
    func carouselSeen(_ item: ShowcaseItem, now: Date = .now) {
        guard isReady else { return }
        let released = releaseDay(of: item)
        let today = RecentReleases.today(now)
        carousels.update(activeProfile) {
            $0.seeing(Self.carouselIdentity(item), released: released, series: item.contentType == .series, today: today)
        }
    }

    /// What is in Continue Watching, in any of its versions (their keys, `ShowcaseItem.id`), and the day it was last watched.
    func carouselInProgress() -> [String: Int] {
        guard let playlist = activePlaylist else { return [:] }
        var result: [String: Int] = [:]
        for entry in library.continueWatching(playlistID: playlist.id) {
            let id = entry.reference.itemID
            let keys: [String]
            switch entry.reference.type {
            case .movie: keys = films.expand([id]).map { "m-" + $0 }
            case .series: keys = shows.expand([id]).map { "s-" + $0 }
            case .live: keys = []
            }
            // The latest comes first.
            for key in keys where result[key] == nil { result[key] = RecentReleases.today(entry.lastWatchedAt) }
        }
        return result
    }

    /// The first genre the provider gives a title, by its key whatever the language it is written in (`Genres`).
    func carouselGenre(of item: ShowcaseItem) -> String? {
        switch item {
        case .movie(let movie): return Genres.keys(movieDetailsCache[movie.id]?.genre).first
        case .series(let series): return Genres.keys(seriesDetailsCache[series.id]?.info.genre ?? series.genre).first
        }
    }
}
