import AVFoundation
import IPTVCore

/// A channel or a replay whose player should play and does not, without an error (docs/PLAYBACK-RECOVERY.md): what comes
/// next, with the same steps and times as Android's `StuckPlayer`. A film or an episode has its own watch, whatever the
/// cause (`PlaybackRecovery.progress`), and so has a channel VLC plays (`record`).
///
/// A pause, a seek, a slow start and a stream slow to come (nothing much ahead) are none of this.
struct StuckPlayer {
    /// What the player says of itself, twice a second.
    struct Sample {
        var clock: Double
        /// Where the picture is, in seconds.
        var position: Double
        /// Seconds loaded ahead of the picture; nil with VLC, which does not say.
        var ahead: Double?
        /// The player itself says it holds enough to play, or cannot hold more.
        var holdsEnough = false
    }

    enum Step: Equatable {
        /// A small seek in what is loaded: the decoders and the sound start again.
        case nudge
        /// The same address in a new player item.
        case newPlayer
        /// The next address, else the error.
        case giveUp
    }

    /// Nothing moved for this long, with enough ahead.
    static let firstLimit: Double = 8
    /// The same after a first step: what is known to be stuck is waited for less.
    static let nextLimit: Double = 5
    /// The picture stood still for this long and VLC does not say what it holds: as long as a film's.
    static let blindLimit = PlaybackRecovery.Rules().stallBound
    /// Less than this ahead may be the end of a segment that just came.
    static let enough: Double = 2
    /// The picture moved: more than this many seconds between two samples.
    private static let moved = 0.05
    /// So many samples moving in a row: it plays (a seek moves it once).
    private static let playsAgain = 6
    /// Samples further apart than this: the app was not running, nor the player.
    private static let maxGap: Double = 1

    private var last: Sample?
    private var still: Double = 0
    private var moves = 0
    private var movingSince: Double?
    private var played = false
    private var limit = StuckPlayer.firstLimit
    /// The steps made since the last minute of pictures.
    private(set) var steps = 0

    /// Paused, seeking, waiting to open again: the time so far says nothing of the player.
    mutating func interrupted() {
        last = nil
        still = 0
        moves = 0
        movingSince = nil
    }

    /// `seekable`: it can be moved in what is loaded. `reopens`: automatic reconnection is on; off, nothing is opened again.
    mutating func sample(_ now: Sample, seekable: Bool, reopens: Bool) -> Step? {
        let before = last
        last = now
        guard let before else { return nil }
        guard abs(now.position - before.position) <= Self.moved else {
            movedOn(at: now.clock)
            return nil
        }
        moves = 0
        movingSince = nil
        let gap = now.clock - before.clock
        guard let bound = bound(for: now) else {
            still = 0
            return nil
        }
        if gap <= Self.maxGap { still += gap }
        guard still >= bound else { return nil }
        still = 0
        limit = Self.nextLimit
        steps += 1
        if steps == 1, !(seekable && now.ahead != nil) { steps = 2 }
        if steps == 2, !reopens { steps = 3 }
        return steps == 1 ? .nudge : steps == 2 ? .newPlayer : .giveUp
    }

    private mutating func movedOn(at clock: Double) {
        still = 0
        moves += 1
        let since = movingSince ?? clock
        movingSince = since
        if moves >= Self.playsAgain {
            played = true
            limit = Self.firstLimit
        }
        if clock - since >= PlaybackRecovery.Rules().freshAfter { steps = 0 }
    }

    /// How long the picture may stand still, nil when there is nothing to play yet.
    private func bound(for sample: Sample) -> Double? {
        guard let ahead = sample.ahead else { return played ? Self.blindLimit : nil }
        return sample.holdsEnough && ahead >= Self.enough ? limit : nil
    }
}

extension PlayerController {
    /// How far a stuck player is moved.
    private static let nudgeSeconds: Double = 0.5

    /// Twice a second (PlayerController+Health).
    func sampleStuck() {
        guard let sample = stuckSample() else {
            stuckPlayer.interrupted()
            return
        }
        watchStuck(sample, seekable: player.currentItem?.seekableTimeRanges.isEmpty == false)
    }

    /// What the engine says, nil when nothing is to be watched: a film (`recovery`), a pause, a TV that plays, a wait before
    /// the next opening.
    private func stuckSample() -> StuckPlayer.Sample? {
        guard let item, isLive || item.isCatchup, state == .loading || state == .playing else { return nil }
        guard playsWhenReady, !isCasting, !isExternalPlaybackActive, !player.isExternalPlaybackActive else { return nil }
        if activeEngine == .vlc {
            // A channel is watched by `record`, and automatic reconnection off by `stallWatch`.
            guard !isLive, autoRetry, state == .playing else { return nil }
            return StuckPlayer.Sample(clock: clock, position: currentTime)
        }
        guard let playing = player.currentItem, playing !== heldItem else { return nil }
        // Where it is asked to be: a seek on its way to a place not loaded yet is a wait for data. A channel's clock starts
        // anywhere, unknown here before its first picture.
        let position = isLive && liveWindow?.contains(currentTime) != true ? playing.currentTime().seconds : pendingStart ?? currentTime
        guard position.isFinite else { return nil }
        let ranges = playing.loadedTimeRanges.map { ($0.timeRangeValue.start.seconds, $0.timeRangeValue.end.seconds) }
        return StuckPlayer.Sample(clock: clock, position: position, ahead: Self.ahead(of: position, in: ranges),
                                  holdsEnough: playing.isPlaybackLikelyToKeepUp || playing.isPlaybackBufferFull)
    }

    /// Seconds loaded without a hole from `position` on; the picture may stand just before the first of them.
    static func ahead(of position: Double, in ranges: [(Double, Double)]) -> Double {
        ranges.filter { $0.0 <= position + 0.5 && $0.1 > position && $0.1.isFinite }.map { $0.1 - position }.max() ?? 0
    }

    /// Does what `StuckPlayer` answers to `sample`.
    func watchStuck(_ sample: StuckPlayer.Sample, seekable: Bool) {
        guard let step = stuckPlayer.sample(sample, seekable: seekable, reopens: autoRetry) else { return }
        note("stuck with \(sample.ahead.map { "\(Int($0)) s" } ?? "?") ahead: \(step)")
        switch step {
        case .nudge:
            player.seek(to: CMTime(seconds: sample.position + Self.nudgeSeconds, preferredTimescale: 600), toleranceBefore: .zero, toleranceAfter: .zero)
            player.play()
            player.rate = isLive ? 1 : rate
            // The stall of a channel is counted from here again.
            if isLive, isBuffering { scheduleStallRecovery() }
        case .newPlayer:
            if isLive { liveReconnects.stopped() }
            keepPositionForFallback()
            closeForWait()
            loadCurrentCandidate()
        case .giveUp:
            leaveStuckAddress()
        }
    }

    /// The next address of a channel or a replay, else the error with Try Again.
    private func leaveStuckAddress() {
        // Its data came: neither the provider nor the network is at fault.
        let failure = (String(localized: "Playback failed."), ErrorAttribution.app)
        keepPositionForFallback()
        if autoRetry, let next = nextCandidate(from: candidateIndex + 1) {
            if isLive {
                reconnectLive(.stalled, failure: failure, at: next)
            } else {
                closeForWait()
                moveOn(to: next, after: failure)
            }
            return
        }
        if isLive {
            stopLive(.stalled, failure: failure)
            return
        }
        closeForWait()
        state = .failed(message: failure.0, attribution: failure.1)
    }
}
