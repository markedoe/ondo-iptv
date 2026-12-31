import Foundation
import IPTVCore

/// Why a live channel stopped, in the words of Android's `LiveRecovery` (`stalled` is Apple's own).
enum LiveStop: String, Sendable {
    case ended, stalled, failed
    /// `LiveReconnects.stillLimit` without a moving picture.
    case tooLong
}

/// The reconnections a live channel makes by itself (the provider closed it, it stalled, it failed after opening): the
/// first at once (a short drop costs the viewer nothing), then each, whatever the address it opens, after a longer wait
/// than the one before (a provider that refuses a second connection is not asked faster because the channel has two
/// addresses): `baseDelay` of `PlaybackRecovery` doubled each time, at most `longestWait`, times a jitter so
/// that many players do not come back to a provider at the same instant. At most `limit` in a row for an address of the
/// channel, `totalLimit` for all of them: then the error with Try Again. An address closed `closes` times gives way to
/// the channel's next one, and has its closes from nothing when its turn comes again. Once the channel stopped,
/// `stillLimit` without a moving picture ends it all, however long each opening takes. The same numbers as Android's
/// `LiveReconnects` and `LiveRecovery`. They are forgotten after `freshAfter` of pictures moving in a row, not when the
/// stream opens: a provider that answers a channel with a short clip, an empty body or a list that ends opens it each
/// time. A channel keeps its own behaviour otherwise (no film recovery ladder, no other source).
struct LiveReconnects {
    /// Reconnections in a row without a good stretch of playback.
    static let limit = 5
    /// The same for a channel with several addresses, all of them together, each change of address included.
    static let totalLimit = 10
    /// An address closed, or stalled, this many times in a row gives way to the next one.
    static let closes = 2
    /// The longest wait before a reconnection, in seconds (before the jitter).
    static let longestWait: Double = 8
    /// A channel that stopped shows the error after this many seconds without a moving picture.
    static let stillLimit: Double = 60
    /// The time between two samples counts for this long at most (the app suspended).
    private static let sampleGap: Double = 1
    /// A pause in the pictures this long starts their stretch again (a stall, the app in the background).
    static let gap: Double = 5

    private let rules = PlaybackRecovery.Rules()
    private let jitter: () -> Double

    /// The reconnections made since the last good stretch of playback, on the address playing since it became that one.
    private(set) var count = 0
    /// The same, whatever the address, the changes of address included.
    private(set) var total = 0
    /// Something of the channel played since it was chosen, or since Try Again.
    private(set) var played = false
    /// The channel stopped and no picture moved since: for how long, while meant to play. Nil otherwise.
    private var still: Double?
    private var sampledAt: Double?
    private var movingSince: Double?
    private var lastMoved: Double = 0

    init(jitter: @escaping () -> Double = { Double.random(in: 0.8...1.2) }) {
        self.jitter = jitter
    }

    /// The pictures moved at `now` (seconds of the player's clock).
    mutating func moved(now: Double) {
        if let since = movingSince, now - lastMoved <= Self.gap {
            if now - since >= rules.freshAfter {
                count = 0
                total = 0
            }
        } else {
            movingSince = now
        }
        lastMoved = now
        showsLife()
    }

    /// VLC shows pictures, or plays sound, of a channel whose clock it does not read.
    mutating func showsLife() {
        played = true
        still = nil
    }

    /// The channel closed, stalled or failed.
    mutating func stopped() {
        guard still == nil else { return }
        still = 0
        sampledAt = nil
    }

    /// Twice a second: true, once, when a channel that stopped has shown no moving picture for `stillLimit`. The time
    /// paused (`wantsToPlay` false) or suspended does not count.
    mutating func tooLong(now: Double, wantsToPlay: Bool) -> Bool {
        guard let still else { return false }
        let gap = sampledAt.map { min(now - $0, Self.sampleGap) } ?? 0
        sampledAt = now
        let sum = wantsToPlay ? still + gap : still
        self.still = sum < Self.stillLimit ? sum : nil
        return sum >= Self.stillLimit
    }

    /// The address playing closed often enough to leave its place to the next one.
    var leavesAddress: Bool { count >= Self.closes - 1 }

    /// The wait before the next reconnection (0: at once), or nil once they are spent: the error then. `changingAddress`:
    /// it opens another address, which has its own reconnections within `totalLimit`; the wait goes on growing.
    mutating func next(changingAddress: Bool = false) -> Double? {
        movingSince = nil
        guard total < Self.totalLimit, changingAddress || count < Self.limit else { return nil }
        count = changingAddress ? 0 : count + 1
        total += 1
        guard total > 1 else { return 0 }
        var delay = rules.baseDelay
        for _ in 2..<total { delay = min(Self.longestWait, delay * 2) }
        return delay * jitter()
    }
}

extension PlayerController {
    /// Twice a second (PlayerController+Health): a channel that stopped and shows no moving picture for a minute, whatever
    /// is being tried, ends on the error, not on a spinner. Over AirPlay the TV buffers by itself.
    func sampleLive() {
        guard isLive else { return }
        // It plays, or the viewer paused it: the line that said it was opening again goes.
        if state != .loading, recoveryNotice != nil { recoveryNotice = nil }
        let wantsToPlay = playsWhenReady && (state == .loading || state == .playing) && !isExternalPlaybackActive
        guard liveReconnects.tooLong(now: clock, wantsToPlay: wantsToPlay) else { return }
        note("live stream: nothing for \(Int(LiveReconnects.stillLimit)) s")
        stopLive(.tooLong)
    }

    /// The reconnections in a row and how many there can be, as the line on screen says them: the address's when the
    /// channel has one, the whole channel's when it has several.
    var liveCount: (count: Int, of: Int) {
        candidates.count > 1 ? (liveReconnects.total, LiveReconnects.totalLimit) : (liveReconnects.count, LiveReconnects.limit)
    }

    /// After an error, the address `index`: at once while the channel's addresses are first walked through, or for a
    /// film; as a reconnection, with its wait, once the channel played or was opened again.
    func moveOn(to index: Int, after failure: (String, ErrorAttribution)) {
        if isLive, autoRetry, liveReconnects.played || liveReconnects.total > 0 {
            reconnectLive(.failed, failure: failure, at: index)
            return
        }
        #if TESTFLIGHT_DOWNLOADS || DEBUG
        diagnostics?.live(.failed, index > candidateIndex ? .nextAddress : .reconnect, after: 0)
        #endif
        candidateIndex = index
        loadCurrentCandidate()
    }

    /// The channel is not opened again by itself any more: the error with Try Again.
    func stopLive(_ stop: LiveStop, failure: (String, ErrorAttribution)? = nil) {
        closeForWait()
        recoveryNotice = nil
        #if TESTFLIGHT_DOWNLOADS || DEBUG
        diagnostics?.live(stop, .error)
        #endif
        let (message, attribution) = failure ?? (liveReconnects.total > 0
            ? String(localized: "This channel keeps stopping: the provider may have closed it, or the connection limit is reached.")
            : String(localized: "This channel stopped: the provider may have closed it, or the connection limit is reached."), .provider)
        state = .failed(message: message, attribution: attribution)
    }
}
