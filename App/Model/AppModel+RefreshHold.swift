import Foundation
import IPTVCore

/// Nothing is refreshed while something plays (docs/PLAYBACK-RECOVERY.md, "Refreshes wait for playback"): a refresh
/// shares the provider's connection, the network, the processor and the memory with the stream. What was asked for
/// meanwhile, or stopped by the player, is written here and runs once, `delay` after playback has ended. Adding a
/// playlist or changing its address in its form is not a refresh: the viewer waits for it, and it goes on.
@MainActor
final class RefreshHold {
    /// What a refresh works on.
    enum Work: CaseIterable, Sendable { case catalogue, guide, metadata }

    /// Work that did not start, or was stopped, because something plays.
    struct Stopped: Error {}

    /// A catalogue being refreshed; `isShown` when the progress indicator turns for it.
    struct Download {
        var playlistID: UUID
        var isShown: Bool
    }

    /// How long after playback ends what waited starts (tests shorten it).
    var delay: Duration = .seconds(30)
    /// A player paused that long without interruption, or whose film ended, plays nothing any more (tests shorten it).
    var pauseLimit: Duration = .seconds(30 * 60)
    /// What has waited longer runs at the next end of a playback without `delay`: a viewer who always starts another
    /// title soon after would never let it run.
    static let overdueAfter: TimeInterval = 24 * 3_600
    var now: () -> Date = Date.init

    // MARK: What waits

    /// The playlists whose catalogue is to be downloaded, each once.
    var catalogues: [UUID] = []
    /// The playlist whose guide is to be downloaded, and whether even a recent one is.
    var guide: UUID?
    var guideIsForced = false
    /// Since when each catalogue and guide waits (`key`), until it has run to its end: kept between launches.
    var waitingSince: [String: Date] = [:]
    /// Keeps `waitingSince`.
    var save: (([String: Date]) -> Void)?
    static let documentName = "held-refreshes"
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
    /// Players are open and none plays any more (`AppModel.holdsRefreshes`): what waited runs, or did.
    var isAtRest = false
    /// Waits for the open players, all still, to reach `pauseLimit`.
    var restTask: Task<Void, Never>?

    func addCatalogue(_ playlistID: UUID) {
        if !catalogues.contains(playlistID) { catalogues.append(playlistID) }
        waits(Self.key(.catalogue, playlistID))
    }

    func addGuide(_ playlistID: UUID, isForced: Bool) {
        guideIsForced = isForced || (guide == playlistID && guideIsForced)
        guide = playlistID
        waits(Self.key(.guide, playlistID))
    }

    static func key(_ work: Work, _ playlistID: UUID) -> String { "\(work)|\(playlistID.uuidString)" }

    private func waits(_ key: String) {
        guard waitingSince[key] == nil else { return }
        waitingSince[key] = now()
        save?(waitingSince)
    }

    /// It ran to its end (or failed by itself), or its playlist is gone.
    func finished(_ work: Work, _ playlistID: UUID) {
        guard waitingSince.removeValue(forKey: Self.key(work, playlistID)) != nil else { return }
        save?(waitingSince)
    }

    /// Something that waits has done so for more than `overdueAfter`.
    var isOverdue: Bool {
        let waiting = catalogues.map { Self.key(.catalogue, $0) } + [guide.map { Self.key(.guide, $0) }].compactMap { $0 }
        return waiting.contains { waitingSince[$0].map { now().timeIntervalSince($0) > Self.overdueAfter } ?? false }
    }
}

extension PlayerController {
    /// It plays nothing any more: it gave up on an error, or has been paused, or at the end, for `limit`. Never while a
    /// Chromecast plays its title.
    func isAtRest(after limit: Duration) -> Bool {
        if isCasting { return false }
        if case .failed = state { return true }
        guard let stillSince else { return false }
        return stillSince.duration(to: .now) >= limit
    }
}

extension AppModel {
    /// Whether refreshes wait: a player is open and plays, opens, waits for its stream or was paused a moment ago. Not
    /// for a player that failed, nor one paused for more than `RefreshHold.pauseLimit`, wherever it shows.
    var holdsRefreshes: Bool {
        guard isPlayingAnything else { return false }
        let players = openPlayers
        return players.isEmpty || !players.allSatisfy { $0.isAtRest(after: refreshHold.pauseLimit) }
    }

    private var openPlayers: [PlayerController] { (sessions.values.map { $0 } + multiview.tiles).map(\.controller) }

    /// Every player opened tells when it plays, stops or fails.
    func followPlayback(of session: PlaybackSession) {
        session.controller.onStateChange = { [weak self] in self?.playbackChanged() }
    }

    /// An open player changed state, or was still for long enough: what waited runs once none plays any more, and stops as
    /// soon as one does again.
    private func playbackChanged() {
        guard isPlayingAnything else { return }
        if holdsRefreshes {
            // Or a refresh started just as the pause reached the limit.
            if refreshHold.isAtRest || !refreshHold.running.isEmpty { playbackOpened() }
            waitForRest()
        } else if !refreshHold.isAtRest {
            playbackClosed()
        }
    }

    /// When the open players are all still: looks again once the last one has been for `pauseLimit`.
    private func waitForRest() {
        let hold = refreshHold
        hold.restTask?.cancel()
        hold.restTask = nil
        var latest: ContinuousClock.Instant?
        for player in openPlayers where !player.isAtRest(after: hold.pauseLimit) {
            guard !player.isCasting, let since = player.stillSince else { return }
            latest = max(latest ?? since, since)
        }
        guard let latest else { return }
        let end = latest.advanced(by: hold.pauseLimit)
        hold.restTask = Task { [weak self] in
            try? await Task.sleep(until: end, clock: .continuous)
            guard !Task.isCancelled else { return }
            self?.playbackChanged()
        }
    }

    /// Runs `work` off the main thread, unless something plays, and stops it when something starts to: it then throws
    /// `RefreshHold.Stopped` and its result is dropped. Every download, reading and saving of a refresh goes through
    /// here. `stopsWithCaller`: cancelling the caller's task cancels the work too.
    func untilPlayback<T: Sendable>(
        _ kind: RefreshHold.Work, priority: TaskPriority? = nil, stopsWithCaller: Bool = false,
        _ work: @escaping @Sendable () async throws -> T
    ) async throws -> T {
        guard !holdsRefreshes else { throw RefreshHold.Stopped() }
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

    /// The last player closed, or none plays any more: what waited starts after `RefreshHold.delay` (at once when it is
    /// overdue), unless something plays again (the next title, another channel). The playlist sync changed opens now,
    /// once no player is open.
    func playbackClosed() {
        guard !holdsRefreshes else {
            waitForRest()
            return
        }
        if activatesAfterPlayback, !isPlayingAnything {
            Task {
                guard !isPlayingAnything, activatesAfterPlayback else { return }
                activatesAfterPlayback = false
                await followSyncedContent()
            }
        }
        let hold = refreshHold
        hold.task?.cancel()
        hold.restTask?.cancel()
        hold.restTask = nil
        hold.isAtRest = isPlayingAnything
        hold.isResting = true
        let delay = hold.isOverdue ? .zero : hold.delay
        hold.task = Task { [weak self] in
            try? await Task.sleep(for: delay)
            guard !Task.isCancelled else { return }
            hold.isResting = false
            await self?.runHeldRefreshes()
        }
    }

    private func runHeldRefreshes() async {
        let hold = refreshHold
        guard !holdsRefreshes else { return }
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
        guard !Task.isCancelled, !holdsRefreshes else { return }
        if let guide = hold.guide {
            hold.guide = nil
            if let playlist = activePlaylist, playlist.id == guide { loadEPG(for: playlist, force: hold.guideIsForced) }
        }
        while !Task.isCancelled, !holdsRefreshes, let id = hold.catalogues.first {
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
        if holdsRefreshes { bannerMessage = String(localized: "Updates wait until playback ends.") }
    }

    // MARK: - Metadata

    /// The background metadata of a screen waits: something plays (or it just ended), or the app is in the background.
    /// Its task runs again when it no longer does.
    func screenMetadataWaits() -> Bool {
        guard holdsRefreshes || refreshHold.pausesMetadata || tmdbMetadata.isPaused else { return false }
        refreshHold.screensAsked = true
        return true
    }

    /// A page the viewer opens waits only while something plays, not for the moment after it.
    var pageMetadataWaits: Bool {
        holdsRefreshes || (tmdbMetadata.isPaused && !refreshHold.isResting)
    }
}
