#if TESTFLIGHT_DOWNLOADS || DEBUG
import AVFoundation
import IPTVCore
import Observation

/// The player's side of Live diagnostics (docs/DIAGNOSTICS.md): made when a player opens a stream while a session runs
/// (`LiveDiagnostics.diagnostics(for:)`), or when a session starts while one plays, never otherwise. It watches the controller's state, says once a second how the
/// playback goes, and is told the rest where it happens (errors, recovery, sources). It only reads values here: naming,
/// writing and sending them is the session's, off the main actor.
@MainActor
final class PlayerDiagnostics {
    let session: DiagnosticsSession
    private weak var controller: PlayerController?
    private var ticker: Task<Void, Never>?

    // What was last said of the player.
    private var state: DiagEvent.PlayerState?
    private var bufferingSince: Int?
    private var playWhenReady: Bool?
    private var isPlaying: Bool?
    private var videoSize: CGSize?
    private var trackCounts = [0, 0]
    private var bitrate = 0
    private var lostPictures = 0
    private var tickedAt: Int
    /// The entries of the item's error log already sent, and the item they are of.
    private weak var loggedItem: AVPlayerItem?
    private var loggedErrors = 0
    /// The try recovery is waiting to make.
    private var pendingTry: RecoveryAction?

    init(session: DiagnosticsSession, controller: PlayerController) {
        self.session = session
        self.controller = controller
        tickedAt = session.now
        // Only what happens from now on.
        lostPictures = controller.health.lostPictures
        loggedItem = controller.player.currentItem
        loggedErrors = loggedItem?.errorLog()?.events.count ?? 0
        session.record(.playerCreated)
        read()
        watch()
        ticker = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(1))
                guard !Task.isCancelled, let self, self.session.isOn else { return }
                self.tick()
            }
        }
    }

    /// The player closed, or the session is over: nothing is watched any more.
    func detach() {
        read()
        ticker?.cancel()
        ticker = nil
        if controller?.diagnostics === self { controller?.diagnostics = nil }
        controller = nil
    }

    // MARK: The screen

    var isInPictureInPicture: Bool { controller?.isPictureInPictureActive ?? false }
    /// Leaving the app may start picture in picture by itself.
    var mayStartPictureInPicture: Bool {
        guard let controller else { return false }
        return controller.isPictureInPictureActive || controller.canUsePictureInPicture
    }

    // MARK: Watched

    /// Hears of the next change of what the controller publishes, once; `changed` reads it and listens again.
    private func watch() {
        guard let controller else { return }
        withObservationTracking {
            _ = controller.state
            _ = controller.isBuffering
            _ = controller.videoResolution
            _ = controller.audioTracks.count
            _ = controller.subtitleTracks.count
        } onChange: { [weak self] in
            Task { @MainActor [weak self] in self?.changed() }
        }
    }

    private func changed() {
        guard controller != nil, session.isOn else { return }
        read()
        watch()
    }

    private static func state(of controller: PlayerController) -> DiagEvent.PlayerState {
        switch controller.state {
        case .idle, .failed: .idle
        case .loading: .buffering
        case .playing, .paused: controller.isBuffering ? .buffering : .ready
        case .ended: .ended
        }
    }

    /// Says what changed since the last time.
    private func read() {
        guard let controller else { return }
        let new = Self.state(of: controller)
        if new != state {
            let now = session.now
            if new == .buffering {
                bufferingSince = now
                session.record(.bufferingStart(position: controller.currentTime))
            } else if let since = bufferingSince {
                bufferingSince = nil
                session.record(.bufferingEnd(milliseconds: now - since, to: new))
            }
            session.record(.playerState(from: state, to: new))
            state = new
        }
        if controller.playsWhenReady != playWhenReady {
            playWhenReady = controller.playsWhenReady
            session.record(.playWhenReady(controller.playsWhenReady))
        }
        let playing = controller.state == .playing && !controller.isBuffering
        if playing != isPlaying {
            isPlaying = playing
            session.record(.isPlaying(playing))
        }
        if let size = controller.videoResolution, size != videoSize {
            videoSize = size
            session.record(.videoSize(width: Int(size.width), height: Int(size.height)))
        }
        let counts = [controller.audioTracks.count, controller.subtitleTracks.count]
        if counts != trackCounts {
            trackCounts = counts
            session.record(.tracks(audio: counts[0], subtitles: counts[1]))
        }
    }

    /// Once a second.
    private func tick() {
        guard let controller else {
            detach()
            return
        }
        read()
        let now = session.now
        let elapsed = now - tickedAt
        tickedAt = now
        // The count starts again with each item.
        let lost = controller.health.lostPictures
        if lost > lostPictures { session.record(.droppedFrames(lost - lostPictures, milliseconds: elapsed)) }
        lostPictures = lost
        let item = controller.activeEngine == .apple ? controller.player.currentItem : nil
        if let item { readLogs(of: item) }
        // Paused by the viewer: nothing moves, nothing to say each second.
        guard controller.playsWhenReady, let state, state == .ready || state == .buffering else { return }
        session.record(.stats(DiagEvent.Stats(
            state: state, playWhenReady: true, position: controller.currentTime,
            buffered: item.flatMap { Self.bufferedEnd(of: $0, from: controller.currentTime) }, receivedRate: controller.health.receivedRate()
        )))
    }

    /// Where the loaded range the picture is in ends.
    private static func bufferedEnd(of item: AVPlayerItem, from position: Double) -> Double? {
        item.loadedTimeRanges.map(\.timeRangeValue)
            .first { $0.start.seconds <= position + 0.5 && position <= CMTimeRangeGetEnd($0).seconds }
            .map { CMTimeRangeGetEnd($0).seconds }
    }

    /// The bitrate AVPlayer chose, and the errors it met without stopping (a segment refused, a list that is late).
    private func readLogs(of item: AVPlayerItem) {
        if let chosen = item.accessLog()?.events.last?.indicatedBitrate, chosen > 0, chosen < 1e12, Int(chosen) != bitrate {
            bitrate = Int(chosen)
            session.record(.formatChosen(bitrate: bitrate))
        }
        if item !== loggedItem {
            loggedItem = item
            loggedErrors = 0
        }
        let errors = item.errorLog()?.events ?? []
        // Its words (`errorComment`, the address) are never read.
        for event in errors.dropFirst(loggedErrors).suffix(20) {
            session.record(.loadError(ErrorCode(domain: ErrorCode.Domain(event.errorDomain), code: event.errorStatusCode),
                                      http: Self.http(event.errorStatusCode)))
        }
        loggedErrors = errors.count
    }

    private static func http(_ status: Int) -> Int? { (400...599).contains(status) ? status : nil }

    // MARK: Told

    /// The controller opens `url`, one of the item's addresses.
    func opened(_ item: PlaybackItem, url: URL, engine: DiagEvent.Engine, index: Int, of count: Int, at position: Double? = nil) {
        let content: DiagEvent.Content = if item.isCatchup {
            .replay
        } else if item.isLive {
            .live
        } else {
            item.reference.episodeID != nil ? .episode : .vod
        }
        session.record(.streamOpen(content: content, item: session.names.item(item.reference.itemKey), stream: session.names.stream(url),
                                   engine: engine, address: index + 1, addresses: max(count, 1), position: position ?? item.startPosition ?? 0))
    }

    /// AVPlayer failed: the numbers of its errors, never their messages.
    func failed(_ error: Error?, item: AVPlayerItem) {
        let http = (item.errorLog()?.events.last?.errorStatusCode).flatMap(Self.http)
        session.record(.playerError(ErrorCode.chain(error), http: http, position: controller?.currentTime ?? 0))
    }

    /// VLC failed: it does not say why.
    func vlcFailed() {
        session.record(.playerError([ErrorCode(domain: .vlc, code: 0)], http: nil, position: controller?.currentTime ?? 0))
    }

    func moved(from origin: Double, to target: Double) { session.record(.discontinuity(from: origin, to: target)) }

    func pictureMoved() { session.record(.firstFrame) }

    /// Recovery hears an error.
    func heard(_ fault: RecoveryFault) { session.record(.recoveryError(fault, phase: controller?.recovery?.phase)) }

    /// The samples saw a stall.
    func watchdog(_ action: RecoveryAction, receivedBytes: Int) {
        guard action.kind != .none else { return }
        session.record(.watchdog(action, position: controller?.currentTime ?? 0, receivedBytes: receivedBytes))
    }

    /// Recovery decided `action`.
    func decided(_ action: RecoveryAction) {
        guard action.kind != .none else { return }
        session.record(.recoveryDecision(action, phase: controller?.recovery?.phase, resume: controller?.recovery?.resumePosition))
    }

    /// `action` will be tried in `delay` seconds.
    func retries(_ action: RecoveryAction, in delay: Double) {
        pendingTry = action
        session.record(.recoveryRetry(action.kind, attempt: action.attempt, of: action.of, delay: delay, position: controller?.currentTime ?? 0))
    }

    /// A stream opens again; `retrying` when it is the try recovery waited for, not the viewer's.
    func opensAgain(retrying: Bool) {
        if retrying, let action = pendingTry {
            session.record(.recoveryStep(action.kind, attempt: action.attempt, position: controller?.currentTime ?? 0))
        }
        pendingTry = nil
    }

    /// What a live channel that stopped does; nothing for a film.
    func live(_ stop: LiveStop, _ step: DiagEvent.LiveStep, after delay: Double? = nil) {
        guard let controller, controller.isLive else { return }
        let (count, limit) = controller.liveCount
        session.record(.liveDecision(stop, step, after: delay, count: count, of: limit, played: controller.liveReconnects.played))
    }

    /// The questions about another source, and the changes.
    func source(_ event: DiagEvent) { session.record(event) }
}

extension PlayerController {
    /// A stream opens: told to the session of Live diagnostics from now on, when one runs.
    func attachDiagnostics() { diagnostics = LiveDiagnostics.shared.diagnostics(for: self) }

    /// A session of Live diagnostics starts while this player has a stream open: it is told of it as it is now.
    func followDiagnostics() {
        guard let item, candidates.indices.contains(candidateIndex) else { return }
        attachDiagnostics()
        #if os(iOS)
        let engine: DiagEvent.Engine = activeEngine == .vlc ? .vlc : remuxServer == nil ? .avPlayer : .remux
        #else
        let engine: DiagEvent.Engine = activeEngine == .vlc ? .vlc : .avPlayer
        #endif
        diagnostics?.opened(item, url: candidates[candidateIndex], engine: engine, index: candidateIndex, of: candidates.count, at: currentTime)
    }

    /// The player closed.
    func detachDiagnostics() {
        LiveDiagnostics.shared.closed(self)
        diagnostics?.detach()
    }
}
#endif
