import Foundation
import IPTVCore

/// The reconnections a live channel makes by itself (the provider closed it, it stalled, it failed after opening): each
/// after a longer wait than the one before, on the schedule of `PlaybackRecovery` (`baseDelay` doubled each time, at most
/// `maxDelay`, times a jitter so that many players do not come back to a provider at the same instant), and at most
/// `limit` in a row: then the error with Retry. They are forgotten after `freshAfter` of pictures moving in a row, not
/// when the stream opens: a provider that answers a channel with a short clip, an empty body or a list that ends opens
/// it each time. A channel keeps its own behaviour otherwise (no film recovery ladder, no other source).
struct LiveReconnects {
    /// Reconnections in a row without a good stretch of playback.
    static let limit = 5
    /// A pause in the pictures this long starts their stretch again (a stall, the app in the background).
    static let gap: Double = 5

    private let rules = PlaybackRecovery.Rules()
    private let jitter: () -> Double

    /// The reconnections made since the last good stretch of playback.
    private(set) var count = 0
    private var movingSince: Double?
    private var lastMoved: Double = 0

    init(jitter: @escaping () -> Double = { Double.random(in: 0.8...1.2) }) {
        self.jitter = jitter
    }

    /// The pictures moved at `now` (seconds of the player's clock).
    mutating func moved(now: Double) {
        if let since = movingSince, now - lastMoved <= Self.gap {
            if now - since >= rules.freshAfter { count = 0 }
        } else {
            movingSince = now
        }
        lastMoved = now
    }

    /// The wait before the next reconnection, or nil once `limit` were made without a good stretch: the error then.
    mutating func next() -> Double? {
        movingSince = nil
        guard count < Self.limit else { return nil }
        count += 1
        var delay = rules.baseDelay
        for _ in 1..<count { delay = min(rules.maxDelay, delay * 2) }
        return delay * jitter()
    }
}
