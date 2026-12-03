import Foundation

/// What the device keeps for the rating prompt (docs/RATING.md), on this device only, never synced: when the first title
/// was watched to the end, how many were (each title once), when the system's prompt was last asked for and for which version of the app.
/// Times in seconds since 1970.
public struct RatePromptState: Codable, Equatable, Sendable {
    public var firstFinishedAt: Int64?
    public var titlesFinished: Int
    public var lastAskedAt: Int64?
    public var askedVersion: String?
    /// The titles counted so far (their progress keys), each only once; emptied once `RatePrompt.titles` are.
    public var countedKeys: [String]

    public init(firstFinishedAt: Int64? = nil, titlesFinished: Int = 0, lastAskedAt: Int64? = nil, askedVersion: String? = nil,
                countedKeys: [String] = []) {
        self.firstFinishedAt = firstFinishedAt
        self.titlesFinished = titlesFinished
        self.lastAskedAt = lastAskedAt
        self.askedVersion = askedVersion
        self.countedKeys = countedKeys
    }

    private enum CodingKeys: String, CodingKey {
        case firstFinishedAt, titlesFinished, lastAskedAt, askedVersion, countedKeys
    }

    public init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        firstFinishedAt = try container.decodeIfPresent(Int64.self, forKey: .firstFinishedAt)
        titlesFinished = try container.decodeIfPresent(Int.self, forKey: .titlesFinished) ?? 0
        lastAskedAt = try container.decodeIfPresent(Int64.self, forKey: .lastAskedAt)
        askedVersion = try container.decodeIfPresent(String.self, forKey: .askedVersion)
        countedKeys = try container.decodeIfPresent([String].self, forKey: .countedKeys) ?? []
    }
}

/// The moment the app may ask: `finishedTitle` a film or an episode was just watched to the end and the viewer is back
/// on a page, `playing` something still plays (picture in picture, multiview), `playlistLoaded` the playlist in use
/// loaded, `failed` playback ended on an error, `television` the device is a TV.
public struct RatePromptMoment: Codable, Equatable, Sendable {
    public var now: Int64
    public var version: String
    public var finishedTitle: Bool
    public var kids: Bool
    public var playing: Bool
    public var playlistLoaded: Bool
    public var failed: Bool
    public var television: Bool

    public init(now: Int64, version: String, finishedTitle: Bool, kids: Bool = false, playing: Bool = false,
                playlistLoaded: Bool = true, failed: Bool = false, television: Bool = false) {
        self.now = now
        self.version = version
        self.finishedTitle = finishedTitle
        self.kids = kids
        self.playing = playing
        self.playlistLoaded = playlistLoaded
        self.failed = failed
        self.television = television
    }
}

/// When the apps ask the system to show its rating prompt (docs/RATING.md, `fixtures/rate-prompt`, the same rules as the
/// Kotlin `RatePrompt`): only the system's own prompt, at a natural pause after a title watched to the end, once the
/// viewer is engaged, never in a Kids profile, during playback, after an error or on a TV; at most once per version of
/// the app, and `daysBetweenAsks` days apart. The system decides whether its prompt shows.
public enum RatePrompt {
    /// Titles (films or episodes) watched to the end before the first ask.
    public static let titles = 5
    /// Days since the first title watched to the end.
    public static let daysSinceFirst = 7
    /// Days between two asks (the systems cap their prompt anyway).
    public static let daysBetweenAsks = 120

    private static let day: Int64 = 86_400

    /// A film or an episode (`key`: its progress key) watched to the end at `now`: counted once, a title watched again
    /// or sought back past its end is not counted twice. Past `titles` nothing more is counted, and the keys are dropped.
    public static func finished(_ state: RatePromptState, key: String, now: Int64) -> RatePromptState {
        guard state.titlesFinished < titles, !state.countedKeys.contains(key) else { return state }
        var changed = state
        changed.firstFinishedAt = state.firstFinishedAt ?? now
        changed.titlesFinished = state.titlesFinished + 1
        changed.countedKeys = changed.titlesFinished >= titles ? [] : state.countedKeys + [key]
        return changed
    }

    /// The system's prompt asked for at `now`, for `version`.
    public static func asked(_ state: RatePromptState, now: Int64, version: String) -> RatePromptState {
        var changed = state
        changed.lastAskedAt = now
        changed.askedVersion = version
        return changed
    }

    /// Whether to ask the system for its prompt at `moment`.
    public static func shouldAsk(_ state: RatePromptState, _ moment: RatePromptMoment) -> Bool {
        guard moment.finishedTitle, !moment.kids, !moment.playing, moment.playlistLoaded, !moment.failed, !moment.television else {
            return false
        }
        guard let first = state.firstFinishedAt, state.titlesFinished >= titles,
              moment.now - first >= Int64(daysSinceFirst) * day else { return false }
        guard state.askedVersion != moment.version else { return false }
        guard let last = state.lastAskedAt else { return true }
        return moment.now - last >= Int64(daysBetweenAsks) * day
    }
}
