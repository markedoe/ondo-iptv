import Foundation

/// A stream of a film or an episode as the choice of another source reads it (`PlaybackAlternates`): its version's
/// chip, the language its chip says and how sharp its picture is.
public struct SourceCandidate: Equatable, Sendable {
    public var id: String
    /// What its version's chip says ("4K · French").
    public var chip: String
    /// The language and subtitles its name says ("VF", "VOSTFR"); empty when it says none.
    public var language: String
    /// 4 for 4K, 3 for Full HD, 2 for HD, 1 for SD, 0 when its name does not say.
    public var quality: Int
    /// It is played with the same HTTP headers as the stream playing.
    public var sameHeaders: Bool
    /// In a category the viewer hid, or hidden by name.
    public var hidden: Bool

    public init(id: String, chip: String, language: String = "", quality: Int = 0, sameHeaders: Bool = true, hidden: Bool = false) {
        self.id = id
        self.chip = chip
        self.language = language
        self.quality = quality
        self.sameHeaders = sameHeaders
        self.hidden = hidden
    }
}

/// Another source the viewer may be asked about, and how it differs from what plays.
public struct AlternateSource: Equatable, Sendable {
    public enum Kind: String, Sendable {
        /// Another stream of the same chip: it plays the same thing.
        case sameVersion = "SAME_VERSION"
        /// Another picture, the same language.
        case quality = "QUALITY"
        /// Another language: always said when it is offered.
        case language = "LANGUAGE"

        var order: Int {
            switch self {
            case .sameVersion: 0
            case .quality: 1
            case .language: 2
            }
        }
    }

    public var id: String
    public var kind: Kind

    public init(id: String, kind: Kind) {
        self.id = id
        self.kind = kind
    }
}

/// The other sources of a film or an episode that stopped, in the order the viewer is asked about them; never chosen
/// without them. The same rules as Android's `PlaybackAlternates`, on the table
/// `fixtures/playback-recovery/ladder.json`.
///
/// Strict: never the stream playing, a hidden one, or one that needs other headers. First the other streams of the same
/// chip, then the other pictures in the same language (the closest picture at or under the one playing first: a failing
/// Full HD is more often saved by HD than by 4K), then the other languages. A source that failed lately
/// (`SourceMemory`) is asked about last; it is never left out.
public enum PlaybackAlternates {
    public static func of(playing: SourceCandidate, candidates: [SourceCandidate], failing: Set<String> = []) -> [AlternateSource] {
        var seen: Set<String> = [playing.id]
        let kept = candidates.filter { !$0.hidden && $0.sameHeaders && seen.insert($0.id).inserted }
        func kind(_ candidate: SourceCandidate) -> AlternateSource.Kind {
            if candidate.chip == playing.chip { return .sameVersion }
            return candidate.language == playing.language ? .quality : .language
        }
        // At or under the picture playing, the sharpest first; then the sharper ones, the closest first.
        func distance(_ candidate: SourceCandidate) -> Int {
            candidate.quality <= playing.quality ? playing.quality - candidate.quality : 100 + candidate.quality - playing.quality
        }
        let ranked = kept.enumerated().map { index, candidate -> (kind: AlternateSource.Kind, distance: Int, index: Int, id: String) in
            let its = kind(candidate)
            return (its, its == .sameVersion ? 0 : distance(candidate), index, candidate.id)
        }
        let ordered = ranked.sorted { ($0.kind.order, $0.distance, $0.index) < ($1.kind.order, $1.distance, $1.index) }
            .map { AlternateSource(id: $0.id, kind: $0.kind) }
        return ordered.filter { !failing.contains($0.id) } + ordered.filter { failing.contains($0.id) }
    }
}

/// The sources that failed lately, for one playlist on this device: for `failingFor` seconds they are asked about last
/// (`PlaybackAlternates`). Never synced, never a reason to switch or to hide a source. Times are seconds since 1970.
public struct SourceMemory: Equatable, Sendable {
    public static let failingFor: Double = 30 * 60

    /// What is kept: each source and when it failed last.
    public private(set) var entries: [String: Double]

    public init(entries: [String: Double] = [:]) {
        self.entries = entries
    }

    /// `id` gave up with the network up.
    public mutating func failed(_ id: String, now: Double) {
        entries[id] = now
    }

    /// `id` played well again.
    @discardableResult
    public mutating func recovered(_ id: String) -> Bool {
        entries.removeValue(forKey: id) != nil
    }

    public mutating func failing(now: Double) -> Set<String> {
        entries = entries.filter { !(now - $0.value >= Self.failingFor || $0.value > now + 60) }
        return Set(entries.keys)
    }
}
