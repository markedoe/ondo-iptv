import Foundation
import IPTVCore

/// Nothing is refreshed while something plays (docs/PLAYBACK-RECOVERY.md, "Refreshes wait for playback"): a refresh
/// shares the provider's connection, the network, the processor and the memory with the stream. What was asked for
/// meanwhile, or stopped by the player, is written here and runs once, `delay` after playback has ended.
@MainActor
final class RefreshHold {
    /// What a refresh works on.
    enum Work: CaseIterable, Sendable { case catalogue, guide, metadata }

    /// Work that did not start, or was stopped, because something plays.
    struct Stopped: LocalizedError {
        var errorDescription: String? {
            String(localized: "A playlist cannot be loaded while something plays. Close the player, then try again.")
        }
    }

    /// A catalogue being refreshed; `isShown` when the progress indicator turns for it.
    struct Download {
        var playlistID: UUID
        var isShown: Bool
    }

    /// How long after playback ends what waited starts (tests shorten it).
    var delay: Duration = .seconds(30)

    // MARK: What waits

    /// The playlists whose catalogue is to be downloaded, each once.
    var catalogues: [UUID] = []
    /// The playlist whose guide is to be downloaded, and whether even a recent one is.
    var guide: UUID?
    var guideIsForced = false
    /// The titles whose kept details are old ("movie|<id>", "series|<id>").
    var details: [String: ShowcaseItem] = [:]
    /// The seasons to ask TMDb about ("<series id>|<season>").
    var seasons: [String: (series: Series, number: Int)] = [:]
    /// A screen's own metadata (Home's trending titles, carousel and details, a grid's ratings) was not asked for:
    /// its task runs again (`TMDbMetadata.resumeRevision`).
    var screensAsked = false
    /// Where the awards are to be updated from.
    var awards: URL?
    /// TMDb's background requests are stopped until what waited runs.
    var pausesMetadata = false

    // MARK: What runs

    /// The work under way, by a number of its own: how to stop it (`AppModel.untilPlayback`).
    var running: [UUID: () -> Void] = [:]
    var downloads: [UUID: Download] = [:]
    var guideDownload: (id: UUID, playlistID: UUID, isForced: Bool)?
    /// How many pieces of work started, of each kind: for tests.
    var starts: [Work: Int] = [:]
    #if DEBUG
    /// Tests only: runs as soon as a piece of work has started (to start playback at that very step).
    var onStart: ((Work) -> Void)?
    #endif

    // MARK: After playback

    /// Runs what waited; replaced each time playback ends, cancelled when it starts.
    var task: Task<Void, Never>?
    /// Playback has ended and `delay` is not over.
    var isResting = false

    func addCatalogue(_ playlistID: UUID) {
        if !catalogues.contains(playlistID) { catalogues.append(playlistID) }
    }

    func addGuide(_ playlistID: UUID, isForced: Bool) {
        guideIsForced = isForced || (guide == playlistID && guideIsForced)
        guide = playlistID
    }
}

extension AppModel {
    /// Runs `work` off the main thread, unless something plays, and stops it when something starts to: it then throws
    /// `RefreshHold.Stopped` and its result is dropped. Every download, reading and saving of a refresh goes through
    /// here. `stopsWithCaller`: cancelling the caller's task cancels the work too.
    func untilPlayback<T: Sendable>(
        _ kind: RefreshHold.Work, priority: TaskPriority? = nil, stopsWithCaller: Bool = false,
        _ work: @escaping @Sendable () async throws -> T
    ) async throws -> T {
        guard !isPlayingAnything else { throw RefreshHold.Stopped() }
        let hold = refreshHold
        let id = UUID()
        let task = Task.detached(priority: priority) { try await work() }
        hold.starts[kind, default: 0] += 1
        hold.running[id] = { task.cancel() }
        #if DEBUG
        hold.onStart?(kind)
        #endif
        let result = await withTaskCancellationHandler {
            await task.result
        } onCancel: {
            if stopsWithCaller { task.cancel() }
        }
        // Taken out by `playbackOpened`: stopped, even if it had just finished.
        guard hold.running.removeValue(forKey: id) != nil else { throw RefreshHold.Stopped() }
        return try result.get()
    }

    /// The last player closed: the playlist sync changed opens now, and what waited starts after `RefreshHold.delay`,
    /// unless something plays again (the next title, another channel).
    func playbackClosed() {
        guard !isPlayingAnything else { return }
        if activatesAfterPlayback {
            Task {
                guard !isPlayingAnything, activatesAfterPlayback else { return }
                activatesAfterPlayback = false
                await followSyncedContent()
            }
        }
        let hold = refreshHold
        hold.task?.cancel()
        hold.isResting = true
        let delay = hold.delay
        hold.task = Task { [weak self] in
            try? await Task.sleep(for: delay)
            guard !Task.isCancelled else { return }
            hold.isResting = false
            await self?.runHeldRefreshes()
        }
    }

    private func runHeldRefreshes() async {
        let hold = refreshHold
        guard !isPlayingAnything else { return }
        hold.pausesMetadata = false
        resumeMetadataPrefetch()
        if let url = hold.awards {
            hold.awards = nil
            Task { await updateAwardsIfNeeded(from: url) }
        }
        let details = hold.details.values.map { $0 }
        hold.details = [:]
        if !details.isEmpty {
            Task {
                // Those that find a player open again are held again.
                for item in details { _ = await loadDetails(for: item) }
            }
        }
        // The open playlist first, then its guide, then the others. A playback that starts meanwhile stops the one under
        // way and cancels this task: the rest keeps waiting.
        if let playlist = activePlaylist, hold.catalogues.contains(playlist.id) {
            await refreshContent(of: playlist, silent: !content.isEmpty)
        }
        guard !Task.isCancelled, !isPlayingAnything else { return }
        if let guide = hold.guide {
            hold.guide = nil
            if let playlist = activePlaylist, playlist.id == guide { loadEPG(for: playlist, force: hold.guideIsForced) }
        }
        while !Task.isCancelled, !isPlayingAnything, let id = hold.catalogues.first {
            hold.catalogues.removeFirst()
            guard let playlist = playlists.first(where: { $0.id == id }) else { continue }
            if id == activePlaylist?.id {
                await refreshContent(of: playlist, silent: !content.isEmpty)
            } else {
                await prefetchCatalogue(of: playlist)
            }
        }
    }

    /// The refresh of the guide the viewer asks for.
    func refreshGuide() {
        noteRefreshWaits()
        loadEPG(force: true)
    }

    /// Told to the viewer who asks for a refresh while something plays (picture in picture, a Mac's player window).
    func noteRefreshWaits() {
        if isPlayingAnything { bannerMessage = String(localized: "Updates wait until playback ends.") }
    }

    // MARK: - Metadata

    /// The background metadata of a screen waits: something plays (or it just ended), or the app is in the background.
    /// Its task runs again when it no longer does.
    func screenMetadataWaits() -> Bool {
        guard isPlayingAnything || refreshHold.pausesMetadata || tmdbMetadata.isPaused else { return false }
        refreshHold.screensAsked = true
        return true
    }

    /// A page the viewer opens waits only while something plays, not for the moment after it.
    var pageMetadataWaits: Bool {
        isPlayingAnything || (tmdbMetadata.isPaused && !refreshHold.isResting)
    }
}
