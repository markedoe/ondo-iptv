import Foundation
import IPTVCore

extension AppModel {
    /// Saves a playlist edited in its form. A new address, login or format is checked with the provider first (the
    /// playlist is downloaded once, as when adding one): one the provider refuses is not saved, and the error is thrown.
    /// Not a refresh: it is checked and loaded while something plays too.
    func saveEditedPlaylist(_ playlist: Playlist) async throws {
        guard let previous = playlists.first(where: { $0.id == playlist.id }) else { return }
        guard Self.reachesProviderDifferently(previous, playlist) else {
            await updatePlaylist(playlist)
            return
        }
        let loader = self.loader
        let fresh = try await Task.detached { try await loader.load(playlist) }.value
        await updatePlaylist(playlist, checked: fresh)
    }

    // MARK: - When a playlist was last downloaded

    static let checksDocumentName = "playlist-checks"

    /// When the playlist was last downloaded, whether it had changed or not.
    func lastRefresh(of playlist: Playlist) -> Date? {
        [playlist.lastRefreshedAt, checkedUnchangedAt[playlist.id.uuidString]].compactMap { $0 }.max()
    }

    func needsRefresh(_ playlist: Playlist) -> Bool {
        var checked = playlist
        checked.lastRefreshedAt = lastRefresh(of: playlist)
        return checked.needsRefresh()
    }

    /// Downloaded and unchanged: the date moves, in a small document of its own, and nothing else does.
    func noteCheckedUnchanged(_ playlistID: UUID) {
        checkedUnchangedAt[playlistID.uuidString] = Date()
        try? userStore.save(checkedUnchangedAt, name: Self.checksDocumentName)
    }

    func forgetChecks(of playlistID: UUID) {
        guard checkedUnchangedAt.removeValue(forKey: playlistID.uuidString) != nil else { return }
        try? userStore.save(checkedUnchangedAt, name: Self.checksDocumentName, keepingPrevious: false)
    }

    /// Copies a user selected file into the container and returns its stored name.
    func importPlaylistFile(at url: URL) throws -> String {
        let accessing = url.startAccessingSecurityScopedResource()
        defer { if accessing { url.stopAccessingSecurityScopedResource() } }
        let name = UUID().uuidString + "-" + url.lastPathComponent
        let destination = AppPaths.importedPlaylist(name)
        try FileManager.default.copyItem(at: url, to: destination)
        return name
    }

    /// What the provider sees of a playlist: a change there needs the playlist downloaded again.
    static func reachesProviderDifferently(_ previous: Playlist, _ playlist: Playlist) -> Bool {
        previous.source != playlist.source || previous.headers != playlist.headers || previous.xtreamOutput != playlist.xtreamOutput
            || previous.xtreamForceM3U != playlist.xtreamForceM3U
    }
}
