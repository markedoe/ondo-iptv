import Foundation

/// What went wrong with the stream of a film or an episode, as `PlaybackRecovery` tells the causes apart.
public enum RecoveryFault: String, Sendable, CaseIterable {
    /// 404 or 410: the provider no longer has the file.
    case httpGone = "HTTP_GONE"
    /// Another 4xx (401, 403…): a refusal, often the account's connection not freed yet.
    case httpRefused = "HTTP_REFUSED"
    /// 429 or 503: the provider asks to wait (`PlaybackRecovery.error`'s `retryAfter`).
    case httpBusy = "HTTP_BUSY"
    /// Another 5xx.
    case httpServer = "HTTP_SERVER"
    /// No answer in time.
    case timeout = "TIMEOUT"
    /// The connection failed or was cut.
    case connection = "CONNECTION"
    /// A decoder failed while playing.
    case decoder = "DECODER"
    /// The file is not one the player reads.
    case format = "FORMAT"
    /// The stream ended far from its end: the server closed the connection.
    case endedEarly = "ENDED_EARLY"
    /// Meant to play, the picture has not moved for too long (`PlaybackRecovery.progress`).
    case stalled = "STALLED"
    /// Opened, nothing played in time (`PlaybackRecovery.progress`).
    case notStarted = "NOT_STARTED"
    case other = "OTHER"

    /// Counts against the source itself, whatever the network does: a reason to offer another one at once.
    public var blamesSource: Bool { self == .httpGone || self == .httpRefused || self == .httpServer || self == .format }
}

/// What the player does next (`PlaybackRecovery`); `after` seconds from now, try `attempt` of `of`.
public struct RecoveryAction: Equatable, Sendable {
    public enum Kind: String, Sendable {
        case none = "NONE"
        /// The same player prepares again where it was (a decoder that fell over on a broken frame).
        case reprepare = "REPREPARE"
        /// The connection closed, then the same address opened again where the film was.
        case reconnect = "RECONNECT"
        /// A new player, then the same address where the film was.
        case rebuild = "REBUILD"
        /// No network: nothing is tried, and no try is spent, until it is back (`PlaybackRecovery.network`).
        case waitForNetwork = "WAIT_FOR_NETWORK"
        /// The source is too slow (`PlaybackRecovery.asksSlow`): it plays on, and the viewer is asked, about another
        /// source or, when there is none to offer, whether to keep trying or to open it again.
        case ask = "ASK"
        /// Every try failed: the error shows, with Try Again and the other sources.
        case giveUp = "GIVE_UP"
        /// The real end of the film.
        case finished = "FINISHED"
    }

    public var kind: Kind
    public var after: Double
    public var attempt: Int
    public var of: Int
    public var fault: RecoveryFault?

    public init(_ kind: Kind, after: Double = 0, attempt: Int = 0, of: Int = 0, fault: RecoveryFault? = nil) {
        self.kind = kind
        self.after = after
        self.attempt = attempt
        self.of = of
        self.fault = fault
    }

    public var retries: Bool { kind == .reprepare || kind == .reconnect || kind == .rebuild }

    public static let none = RecoveryAction(.none)
}

/// What the player does when a film or an episode stops: the decisions only, with no player in them, so that Apple and
/// Android decide alike (the same class as Android's `PlaybackRecovery`; both replay
/// `fixtures/playback-recovery/ladder.json`). The app tells it what happens (`opened`, `progress`, `error`, `ended`,
/// `network`) with its own clock in seconds, and does the one thing it answers. docs/PLAYBACK-RECOVERY.md.
///
/// - **Watchdogs** (`progress`, twice a second): nothing played `startBound` after an opening; or, meant to play, the
///   picture has not moved for `stallBound`, or for `quietStallBound` with no byte received either; or it stood still
///   `starvedBound` of the last `starvedWindow` in short stops (a source that drips).
/// - **Ladder**: the same address again after a backoff (`baseDelay` doubled each time, at most `maxDelay`, times a
///   jitter), `reconnects` times; then a new player once; then the error. A decoder error prepares again at once, then
///   rebuilds the player. A refusal waits longer, twice at most; a 404 or an unknown format gives up at once; "busy"
///   waits what the provider says.
/// - **Network**: with no network nothing is tried and no try is spent; when it is back the ladder goes on, and an
///   error already shown is tried again once.
/// - **Limits**: the tries are forgotten after `freshAfter` of good playback; never more than `maxActions` actions in
///   `actionWindow`. `troubleFaults` faults in `troubleWindow` let the app ask the viewer about another source, good
///   minutes between them or not.
/// - **Another source** is never chosen here: `offersAlternate` only says when the app may ask the viewer.
public struct PlaybackRecovery {
    public struct Rules: Sendable {
        public var startBound: Double = 25
        /// Resuming far into a file takes longer (an index at the end of the file).
        public var resumeStartBound: Double = 30
        public var stallBound: Double = 30
        public var quietStallBound: Double = 12
        /// Started, the picture stood still this long in all within the last `starvedWindow`, in stops each shorter
        /// than `stallBound`: the data comes too slowly, the film plays a moment, then waits again.
        public var starvedBound: Double = 40
        public var starvedWindow: Double = 90
        /// On a source known to be slow, a stop this long is said (`waitsOnSlowSource`).
        public var slowNotice: Double = 2
        public var reconnects = 3
        public var baseDelay: Double = 1
        public var maxDelay: Double = 30
        public var refusedDelay: Double = 3
        public var refusedTries = 2
        public var formatTries = 2
        public var maxRetryAfter: Double = 120
        public var freshAfter: Double = 60
        public var maxActions = 12
        public var actionWindow: Double = 300
        /// This many faults within `troubleWindow`, whatever played between them: the viewer may be asked.
        public var troubleFaults = 3
        public var troubleWindow: Double = 600
        /// An end this far from the duration, or further, is not the end: seconds, and a share of the duration.
        public var earlyEndSeconds: Double = 30
        public var earlyEndShare: Double = 0.02
        /// How far before the last place that played the stream opens again.
        public var resumeBack: Double = 2

        public init() {}
    }

    public enum Phase: String, Sendable {
        case playing = "PLAYING"
        case recovering = "RECOVERING"
        case waitingForNetwork = "WAITING_FOR_NETWORK"
        case gaveUp = "GAVE_UP"
        case finished = "FINISHED"
    }

    private let rules: Rules
    /// A factor around 1 for each wait, so that many players do not come back to a provider at the same instant.
    private let jitter: () -> Double

    public private(set) var phase = Phase.playing
    /// The tries in a row, since the last `freshAfter` of good playback.
    public private(set) var attempts = 0
    /// There is evidence against the source: the app may ask the viewer whether to switch to another one.
    public private(set) var offersAlternate = false
    /// Since the last opening the source played `freshAfter` in a row, the moment the tries are forgotten: it plays well
    /// again, and the app forgets it failed lately (`SourceMemory.recovered`). Not at the first picture: a source that
    /// stutters and comes back for a moment stays a source that failed.
    public private(set) var playedWell = false
    /// The fault the error on screen is about (`Phase.gaveUp`).
    public private(set) var gaveUpFor: RecoveryFault?

    private var networkUp = true
    private var actionTimes: [Double] = []
    private var openedAt: Double = 0
    private var resuming = false
    private var started = false
    private var lastPosition: Double?
    private var lastMovedAt: Double = 0
    private var lastBytes: Int64 = -1
    private var lastBytesAt: Double = 0
    private var goodSince: Double?
    private var played: Double?
    private var sampledAt: Double?
    /// The stops of the picture since the opening, within `starvedWindow`: when, how long, and their sum.
    private var stopTimes: [Double] = []
    private var stopLengths: [Double] = []
    private var stopped: Double = 0
    /// When the faults of this playback came, within `troubleWindow`: not forgotten by a good minute.
    private var faultTimes: [Double] = []
    /// The drips of this source (`starvedBound`): the first one reconnects, the next one asks the viewer, then the source
    /// plays on as it is, until `restart` or a seek outside what the player holds.
    private var drips = 0
    /// The viewer answered Keep trying about this source: however slow, it is left alone, even once it plays well again.
    private var kept = false
    /// The picture stood still for `slowNotice` at the last sample, meant to play.
    private var waiting = false
    /// The wait for the network ran out (`goOnWithoutNetwork`): tries are spent until the network is said back.
    private var withoutNetwork = false

    /// The picture moved: more than this many seconds since the last sample.
    private static let moved = 0.05
    /// A sample counts for this long at most: two samples' time (the app held longer is no stall either).
    private static let maxGap = 1.0
    private static let epsilon = 1e-9
    /// The drips after which the viewer was asked: no more are counted.
    private static let dripsAsked = 2

    public init(rules: Rules = Rules(), jitter: @escaping () -> Double = { Double.random(in: 0.8...1.2) }) {
        self.rules = rules
        self.jitter = jitter
    }

    /// The source is too slow and the viewer has not answered yet: they are to be asked.
    public var asksSlow: Bool { drips >= Self.dripsAsked && !kept }

    /// The picture has waited `slowNotice`, on a source known to be slow: the app says so, whatever was answered, never
    /// a bare spinner for longer.
    public var waitsOnSlowSource: Bool { drips >= Self.dripsAsked && waiting && phase == .playing }

    /// The tries of the ladder for a fault that reconnects: the reconnections, then the new player.
    public var ladderLength: Int { rules.reconnects + 1 }

    /// Where the stream opens again, in seconds: a little before the last place that played; never before the start.
    public var resumePosition: Double { max(0, (played ?? 0) - rules.resumeBack) }

    /// The stream was opened (the first time, or again) at `position`: its watchdogs start from now.
    public mutating func opened(now: Double, position: Double = 0) {
        if phase == .finished { return }
        phase = .playing
        openedAt = now
        resuming = position > 0
        started = false
        lastPosition = nil
        lastMovedAt = now
        lastBytes = -1
        lastBytesAt = now
        goodSince = nil
        playedWell = false
        if played == nil && position > 0 { played = position + rules.resumeBack }
        sampledAt = nil
        waiting = false
        clearStops()
    }

    /// The viewer moved in the film: the wait that follows is not a stall, and the film resumes from there. Outside what
    /// the player holds (`withinBuffer` false) the source is watched for drips again.
    public mutating func seeked(now: Double, position: Double, withinBuffer: Bool = false) {
        if !withinBuffer { forgetDrips() }
        waiting = false
        lastPosition = nil
        lastMovedAt = now
        lastBytesAt = now
        if !started { openedAt = now }
        goodSince = nil
        played = position + rules.resumeBack
        clearStops()
    }

    /// Twice a second: where the picture is (`position`, seconds), the bytes received so far, and whether the film is
    /// meant to play (`wantsToPlay`: not paused by the viewer or the system).
    public mutating func progress(now: Double, position: Double, receivedBytes: Int64, wantsToPlay: Bool) -> RecoveryAction {
        guard phase == .playing else { return .none }
        let gap = sampledAt.map { now - $0 } ?? 0
        sampledAt = now
        guard wantsToPlay else {
            // Paused: no watchdog runs, and the pause is not good playback.
            waiting = false
            lastMovedAt = now
            lastBytesAt = now
            if !started { openedAt = now }
            lastPosition = position
            goodSince = nil
            return .none
        }
        if receivedBytes != lastBytes {
            lastBytes = receivedBytes
            lastBytesAt = now
        }
        let previous = lastPosition
        lastPosition = position
        if let previous, position > previous + Self.moved {
            started = true
            waiting = false
            lastMovedAt = now
            played = position
            if goodSince == nil { goodSince = now }
            if now - (goodSince ?? now) >= rules.freshAfter {
                playedWell = true
                // Watched for drips again, unless the viewer chose to keep the source as it is.
                if !kept { drips = 0 }
                // The question goes too: the next fault asks again when it is one too many within `troubleWindow`.
                attempts = 0
                offersAlternate = false
            }
            return .none
        }
        if previous == nil { return .none }
        // A short stop is an ordinary wait: a slow source is named only once it lasts.
        waiting = now - lastMovedAt >= rules.slowNotice
        goodSince = nil
        if !started {
            let bound = resuming ? rules.resumeStartBound : rules.startBound
            return now - openedAt >= bound ? fault(now, .notStarted, nil) : .none
        }
        let still = now - lastMovedAt
        let quiet = now - lastBytesAt
        if still >= rules.stallBound || (still >= rules.quietStallBound && quiet >= rules.quietStallBound) {
            return fault(now, .stalled, nil)
        }
        // Short stops that add up: each one is forgiven by the bounds above, not all of them.
        if drips < Self.dripsAsked, stoppedFor(now, gap) >= rules.starvedBound - Self.epsilon { return dripped(now) }
        return .none
    }

    /// The player reported an error; `retryAfter`: the seconds a "busy" answer asks to wait, when it says.
    public mutating func error(now: Double, fault: RecoveryFault, retryAfter: Double? = nil) -> RecoveryAction {
        guard phase == .playing else { return .none }
        return self.fault(now, fault, retryAfter)
    }

    /// The player reached the end at `position` of a stream `duration` long (nil when unknown): far from the end, the
    /// server closed the connection and it is a fault; else the film is over. A stream of unknown length ends when it
    /// ends.
    public mutating func ended(now: Double, position: Double, duration: Double?) -> RecoveryAction {
        guard phase == .playing else { return .none }
        if let duration, duration > 0 {
            let margin = max(rules.earlyEndSeconds, duration * rules.earlyEndShare)
            if position < duration - margin {
                if position > (played ?? 0) { played = position }
                return fault(now, .endedEarly, nil)
            }
        }
        phase = .finished
        return RecoveryAction(.finished)
    }

    /// The device's network came or went. Back, what waited for it goes on, and an error on screen is tried again once.
    public mutating func network(now: Double, available: Bool) -> RecoveryAction {
        if available == networkUp { return .none }
        networkUp = available
        guard available else { return .none }
        withoutNetwork = false
        switch phase {
        case .waitingForNetwork:
            phase = .recovering
            return RecoveryAction(.reconnect, after: 0, attempt: max(1, attempts), of: ladderLength)
        case .gaveUp:
            // A file that is gone, or one the player cannot read, is no better with the network back.
            if gaveUpFor == .httpGone || gaveUpFor == .format { return .none }
            if recentActions(now) >= rules.maxActions { return .none }
            attempts = 1
            gaveUpFor = nil
            phase = .recovering
            actionTimes.append(now)
            return RecoveryAction(.reconnect, after: 0, attempt: 1, of: ladderLength)
        default:
            return .none
        }
    }

    /// The wait for the network ran out while the device may have one after all (a callback missed): the ladder goes on,
    /// its tries spent, to the question and the error. The network is still said down, so that when it is said back the
    /// error on screen is tried again once (`network`).
    public mutating func goOnWithoutNetwork(now: Double) -> RecoveryAction {
        guard phase == .waitingForNetwork else { return .none }
        withoutNetwork = true
        phase = .recovering
        actionTimes.append(now)
        return RecoveryAction(.reconnect, after: 0, attempt: max(1, attempts), of: ladderLength)
    }

    /// Try Again, or another source chosen by the viewer: everything starts from nothing; `opened` follows.
    public mutating func restart() {
        phase = .recovering
        attempts = 0
        offersAlternate = false
        gaveUpFor = nil
        actionTimes.removeAll()
        faultTimes.removeAll()
        forgetDrips()
    }

    /// The viewer answered Keep trying, whatever they were asked for: the source is not asked about for being slow until
    /// `restart` or a seek outside the buffer.
    public mutating func keepTrying() {
        kept = true
    }

    /// The question went without an answer (nobody is there): it may come again with the next evidence, not before.
    public mutating func questionWithdrawn() {
        offersAlternate = false
        if asksSlow { drips = Self.dripsAsked - 1 }
        clearStops()
    }

    private mutating func forgetDrips() {
        drips = 0
        kept = false
    }

    /// The picture stood still too long in short stops: once, the same address again; then the viewer is asked, and the
    /// source plays on as it is. A drip never leads to the error: a slow source may still be watched.
    private mutating func dripped(_ now: Double) -> RecoveryAction {
        clearStops()
        drips += 1
        if drips == 1, attempts < rules.reconnects, recentActions(now) < rules.maxActions { return fault(now, .stalled, nil) }
        drips = Self.dripsAsked
        if kept { return .none }
        offersAlternate = true
        return RecoveryAction(.ask, fault: .stalled)
    }

    private mutating func clearStops() {
        stopTimes.removeAll()
        stopLengths.removeAll()
        stopped = 0
    }

    /// The picture stood still for the `gap` since the last sample: the seconds it stood still in the window.
    private mutating func stoppedFor(_ now: Double, _ gap: Double) -> Double {
        let length = min(gap, Self.maxGap)
        stopTimes.append(now)
        stopLengths.append(length)
        stopped += length
        while let first = stopTimes.first, now - first > rules.starvedWindow {
            stopTimes.removeFirst()
            stopped -= stopLengths.removeFirst()
        }
        return stopped
    }

    private mutating func troubled(_ now: Double) -> Bool {
        while let first = faultTimes.first, now - first > rules.troubleWindow { faultTimes.removeFirst() }
        return faultTimes.count >= rules.troubleFaults
    }

    private mutating func recentActions(_ now: Double) -> Int {
        while let first = actionTimes.first, now - first > rules.actionWindow { actionTimes.removeFirst() }
        return actionTimes.count
    }

    private func backoff(_ n: Int) -> Double {
        var delay = rules.baseDelay
        for _ in 0..<max(0, n - 1) { delay = min(rules.maxDelay, delay * 2) }
        return min(rules.maxDelay, delay) * jitter()
    }

    private mutating func fault(_ now: Double, _ fault: RecoveryFault, _ retryAfter: Double?) -> RecoveryAction {
        // Without a network no source is at fault and no try is spent.
        guard networkUp || withoutNetwork else {
            phase = .waitingForNetwork
            return RecoveryAction(.waitForNetwork, fault: fault)
        }
        if recentActions(now) >= rules.maxActions { return giveUp(fault) }
        faultTimes.append(now)
        attempts += 1
        if fault.blamesSource || attempts >= 2 || troubled(now) { offersAlternate = true }
        let n = attempts
        let action: RecoveryAction
        switch fault {
        case .httpGone:
            return giveUp(fault)
        case .format:
            // A busy provider answers a page or nothing where the film should be: opened again before it is given up.
            if n > rules.formatTries { return giveUp(fault) }
            action = RecoveryAction(.reconnect, after: backoff(n), attempt: n, of: rules.formatTries, fault: fault)
        case .httpRefused:
            if n > rules.refusedTries { return giveUp(fault) }
            action = RecoveryAction(.reconnect, after: rules.refusedDelay * Double(n) * jitter(), attempt: n, of: rules.refusedTries, fault: fault)
        case .httpBusy:
            if n > ladderLength { return giveUp(fault) }
            let wait = retryAfter.map { min(max($0, 1), rules.maxRetryAfter) } ?? backoff(n)
            action = RecoveryAction(.reconnect, after: wait, attempt: n, of: ladderLength, fault: fault)
        case .decoder:
            switch n {
            case 1: action = RecoveryAction(.reprepare, after: 0, attempt: 1, of: 2, fault: fault)
            case 2: action = RecoveryAction(.rebuild, after: backoff(1), attempt: 2, of: 2, fault: fault)
            default: return giveUp(fault)
            }
        default:
            if n <= rules.reconnects {
                action = RecoveryAction(.reconnect, after: backoff(n), attempt: n, of: ladderLength, fault: fault)
            } else if n == ladderLength {
                action = RecoveryAction(.rebuild, after: backoff(n), attempt: n, of: ladderLength, fault: fault)
            } else {
                return giveUp(fault)
            }
        }
        phase = .recovering
        actionTimes.append(now)
        return action
    }

    private mutating func giveUp(_ fault: RecoveryFault) -> RecoveryAction {
        phase = .gaveUp
        gaveUpFor = fault
        offersAlternate = true
        return RecoveryAction(.giveUp, fault: fault)
    }

    /// The fault of an HTTP status the provider answered a stream request with.
    public static func fault(httpStatus: Int) -> RecoveryFault {
        switch httpStatus {
        case 404, 410: .httpGone
        case 429, 503: .httpBusy
        case 400...499: .httpRefused
        case 500...599: .httpServer
        default: .other
        }
    }

    /// A `Retry-After` header in seconds ("20"); nil for a date or anything else (the backoff then applies).
    public static func retryAfter(header: String?) -> Double? {
        guard let header, let seconds = Int(header.trimmingCharacters(in: .whitespaces)), seconds >= 0 else { return nil }
        return Double(seconds)
    }
}
