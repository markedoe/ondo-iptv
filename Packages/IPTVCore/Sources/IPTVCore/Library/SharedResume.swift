import Foundation

/// The resume point of one version of a film for another of the same length (docs/VERSIONS.md, "Where a film goes on"):
/// worked out when it is read, nothing of it is stored. The same as Android's (`fixtures/film-versions/resume.json`).
public enum SharedResume {
    /// Two versions whose lengths differ by less than this many seconds are one cut: a place in one is that place in the other.
    public static let lengthTolerance: Double = 60
    /// A version goes on this many seconds before where another was left: their starts may differ a little.
    public static let stepBack: Double = 10

    /// What was watched of a version, in seconds; `length`: measured by the player, else the provider's; nil when unknown.
    public struct Watched: Hashable, Sendable {
        public var position: Double
        public var length: Double?
        public var watchedAt: Date
        public var resumable: Bool

        public init(position: Double, length: Double?, watchedAt: Date, resumable: Bool) {
            self.position = position
            self.length = length
            self.watchedAt = watchedAt
            self.resumable = resumable
        }
    }

    /// What a version that starts without a shared place takes with it to the player: its own place (`ownWatchedAt`,
    /// `ownPosition`, as in `source`) and the other versions'. Its length may only be known once it plays (`offer`).
    public struct Elsewhere: Hashable, Sendable {
        public var ownWatchedAt: Date?
        public var ownPosition: Double?
        public var others: [Watched]

        public init(ownWatchedAt: Date?, ownPosition: Double?, others: [Watched]) {
            self.ownWatchedAt = ownWatchedAt
            self.ownPosition = ownPosition
            self.others = others
        }
    }

    /// A length worth comparing: the player's (`measured`), else the provider's. One second is a mark's, not a film's.
    public static func length(measured: Double?, provider: Int?) -> Double? {
        if let measured, measured.isFinite, measured > 1 { return measured }
        if let provider, provider > 1 { return Double(provider) }
        return nil
    }

    public static func sameLength(_ one: Double?, _ other: Double?) -> Bool {
        guard let one, let other else { return false }
        return abs(one - other) < lengthTolerance
    }

    /// Which of `others` a version goes on from: the one watched last, of those that can be resumed, have its `length` and
    /// were watched after it (`ownWatchedAt`; nil: it has nothing of its own). With an unfinished place of its own
    /// (`ownPosition`; nil: none, or watched to its end), only one further on: a short look at another version never costs it
    /// its place. Nil: it keeps its own.
    public static func source(length: Double?, ownWatchedAt: Date?, ownPosition: Double?, others: [Watched]) -> Int? {
        var best: Int?
        for (index, other) in others.enumerated() {
            guard other.resumable, sameLength(length, other.length),
                  !HistoryEntry.isFinished(position: start(other.position), duration: length ?? 0) else { continue }
            if let ownWatchedAt, other.watchedAt <= ownWatchedAt { continue }
            if let ownPosition, start(other.position) <= ownPosition { continue }
            // The first of a tie, in catalogue order.
            if let known = best, others[known].watchedAt >= other.watchedAt { continue }
            best = index
        }
        return best
    }

    /// The player read the version's `length`: where to offer to go on, the place it would have started at had its length
    /// been known. Nil: nothing to offer (another cut, no length).
    public static func offer(length measured: Double?, _ elsewhere: Elsewhere) -> Double? {
        source(length: length(measured: measured, provider: nil), ownWatchedAt: elsewhere.ownWatchedAt,
               ownPosition: elsewhere.ownPosition, others: elsewhere.others).map { start(elsewhere.others[$0].position) }
    }

    /// Where a version starts that goes on from `position` of another.
    public static func start(_ position: Double) -> Double { max(0, position - stepBack) }
}
