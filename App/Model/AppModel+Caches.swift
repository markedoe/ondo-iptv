import Foundation
import IPTVCore

/// The caches: their size and Clear Cache (Settings), and the movie and series details kept between launches.
extension AppModel {
    // MARK: - Size and Clear Cache

    /// The playlist and guide caches, the artwork and TMDb's answers, as Settings shows them. Walks folders: off the
    /// main thread.
    func cacheSize() async -> Int64 {
        let store = cacheStore
        let metadata = metadataStore
        return await Task.detached(priority: .utility) { store.diskUsage() + Artwork.diskUsage() + metadata.diskUsage() }.value
    }

    func clearCaches() async {
        await forgetStoredDetails()
        await forgetTMDbMetadata()
        for playlist in playlists {
            cacheStore.remove(name: "epg-\(playlist.id.uuidString)")
            cacheStore.remove(name: DetailsArchive.documentName(for: playlist.id))
            if playlist.id != activePlaylist?.id { cacheStore.remove(name: "content-\(playlist.id.uuidString)") }
        }
        Artwork.clearCaches()
        loadEPG(force: true)
    }

    // MARK: - Details kept between launches

    // One document per playlist (`DetailsArchive`, with the caches): Home's backdrops, the pages and their episode
    // thumbnails show at once instead of waiting for the provider. A copy that is too old is fetched again, and
    // still shown when the provider cannot be reached.

    /// The details in memory now belong to `playlistID` (a playlist opens or is added): details fetched in the last
    /// moments are saved to the previous playlist's document first.
    func startDetails(for playlistID: UUID) {
        saveStoredDetailsNow()
        storedDetailsLoad?.cancel()
        storedDetailsLoad = nil
        detailsPlaylistID = playlistID
        movieDetailsCache = [:]
        seriesDetailsCache = [:]
        movieDetailsFetchedAt = [:]
        seriesDetailsFetchedAt = [:]
        emptySeriesAsked = []
        versionFetchedIDs = []
        failedVersionIDs = []
        detailsFailures = [:]
    }

    /// Reads the playlist's document in the background when it opens. `details(for:)` waits for it, so Home's
    /// prefetch finds what is on disk instead of asking the provider again.
    func loadStoredDetails(for playlist: Playlist) {
        storedDetailsLoad?.cancel()
        let store = cacheStore
        let name = DetailsArchive.documentName(for: playlist.id)
        // After the last write: reopening the same playlist must read the details just saved.
        let write = storedDetailsWrite
        storedDetailsLoad = Task {
            await write?.value
            let archive = await Task.detached(priority: .userInitiated) { store.load(DetailsArchive.self, name: name) }.value
            guard let archive, !Task.isCancelled, detailsPlaylistID == playlist.id else { return }
            // A title fetched while the document was read has the newer details. Details kept before the app read the
            // provider's technical blocks (no `providerInfo`) keep their date, so they are saved again as they are;
            // `details(for:)` and `loadVersionDetails` ask for them again.
            for (id, entry) in archive.movies where movieDetailsCache[id] == nil {
                movieDetailsCache[id] = entry.value
                movieDetailsFetchedAt[id] = entry.fetchedAt
            }
            for (id, entry) in archive.versions where movieDetailsCache[id] == nil {
                movieDetailsCache[id] = entry.value
                movieDetailsFetchedAt[id] = entry.fetchedAt
                versionFetchedIDs.insert(id)
            }
            for (id, entry) in archive.series where seriesDetailsCache[id] == nil {
                seriesDetailsCache[id] = entry.value
                seriesDetailsFetchedAt[id] = entry.fetchedAt
            }
            detailsRevision += 1
            // A TMDb id in the details: the posters' scores follow the title page's keys.
            updatePosterScores()
            // Their cast and directors join the local people index (those of the catalogue already on screen).
            var named: [(item: ShowcaseItem, details: MediaDetails)] = []
            for (id, entry) in archive.movies {
                if let movie = index.moviesByID[id] { named.append((.movie(movie), entry.value)) }
            }
            for (id, entry) in archive.series {
                if let show = index.seriesByID[id] { named.append((.series(show), entry.value.info)) }
            }
            indexProviderPeople(named)
        }
        // Then what the player measured: a Continue Watching card names its version as the film's page does.
        Task {
            await storedDetailsLoaded()
            await loadMeasuredSpecs()
        }
    }

    /// Waits until the open playlist's document has been read.
    func storedDetailsLoaded() async {
        await storedDetailsLoad?.value
    }

    /// Saves a moment after the last fetch: titles fetched together make one write.
    func scheduleStoredDetailsSave() {
        storedDetailsSave?.cancel()
        storedDetailsSave = Task {
            try? await Task.sleep(for: .seconds(2))
            guard !Task.isCancelled else { return }
            saveStoredDetailsNow()
        }
    }

    /// Writes a pending save at once: the app leaves the screen, or another playlist opens.
    func saveStoredDetailsNow() {
        guard let pending = storedDetailsSave else { return }
        pending.cancel()
        storedDetailsSave = nil
        // The playlist was deleted meanwhile: its details go with it.
        guard let playlistID = detailsPlaylistID, playlists.contains(where: { $0.id == playlistID }) else { return }
        var archive = DetailsArchive()
        for (id, date) in movieDetailsFetchedAt {
            guard let details = movieDetailsCache[id] else { continue }
            if versionFetchedIDs.contains(id) {
                archive.versions[id] = .init(value: details, fetchedAt: date)
            } else {
                archive.movies[id] = .init(value: details, fetchedAt: date)
            }
        }
        for (id, date) in seriesDetailsFetchedAt {
            if let details = seriesDetailsCache[id] { archive.series[id] = .init(value: details, fetchedAt: date) }
        }
        let store = cacheStore
        let name = DetailsArchive.documentName(for: playlistID)
        // One write after the other: the last details are the ones on disk.
        let previous = storedDetailsWrite
        let document = archive
        storedDetailsWrite = Task.detached(priority: .utility) {
            await previous?.value
            try? store.save(document.trimmed(), name: name)
        }
    }

    /// Clear Cache removes the documents. The titles on screen keep their details; only those fetched again are saved.
    func forgetStoredDetails() async {
        storedDetailsSave?.cancel()
        storedDetailsSave = nil
        await storedDetailsWrite?.value
        movieDetailsFetchedAt = [:]
        seriesDetailsFetchedAt = [:]
    }
}
