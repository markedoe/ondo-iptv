#if TESTFLIGHT_DOWNLOADS || DEBUG
import CryptoKit
import Foundation
import IPTVCore

/// Everything Live diagnostics can send (docs/DIAGNOSTICS.md), with Android's names and fields wherever the Apple player
/// has the same thing. Closed on purpose: an event holds numbers, the app's own enums, an `ErrorCode`, a `ShortCode` or a
/// `StreamName`, never a free string, so an address, a login, a title or an error's message has no way in.
enum DiagEvent: Sendable {
    /// The name on the wire of each event. A new one is added here, so the privacy test sees it.
    enum Kind: String, CaseIterable, Sendable {
        case sessionStart = "session.start"
        case memory
        case networkAvailable = "network.available"
        case networkLost = "network.lost"
        case networkCapabilities = "network.capabilities"
        case queueDropped = "queue.dropped"
        case batchRejected = "batch.rejected"
        case playerCreated = "player.created"
        case streamOpen = "stream.open"
        case playerState = "player.state"
        case bufferingStart = "buffering.start"
        case bufferingEnd = "buffering.end"
        case playWhenReady = "player.playWhenReady"
        case isPlaying = "player.isPlaying"
        case discontinuity = "player.discontinuity"
        case firstFrame = "video.firstFrame"
        case videoSize = "video.size"
        case droppedFrames = "video.droppedFrames"
        case formatChosen = "format.chosen"
        case tracks
        case stats
        case playerError = "player.error"
        case loadError = "load.error"
        case recoveryError = "recovery.error"
        case recoveryDecision = "recovery.decision"
        case recoveryRetry = "recovery.retry"
        case recoveryStep = "recovery.step"
        case liveDecision = "live.decision"
        case watchdog
        case sourcePrompt = "source.prompt"
        case sourceAccept = "source.accept"
        case sourceKeepTrying = "source.keepTrying"
        case sourceSwitch = "source.switch"
    }

    /// The player's state, in Android's words.
    enum PlayerState: String, Sendable {
        case idle = "IDLE", buffering = "BUFFERING", ready = "READY", ended = "ENDED"
    }

    enum Network: String, Sendable { case wifi, ethernet, cellular, other, none }
    enum Content: String, Sendable { case live, replay, episode, vod }
    enum Engine: String, Sendable { case avPlayer = "AVPlayer", remux = "AVPlayer remux", vlc = "VLC" }
    enum System: String, Sendable { case iOS, iPadOS, macOS }
    enum Rejection: String, Sendable { case tooLarge, bad }
    enum SwitchReason: String, Sendable { case notResponding = "NOT_RESPONDING", wentBack = "WENT_BACK" }

    /// What a live channel that stopped does, in Android's words.
    enum LiveStep: String, Sendable { case reconnect = "Reconnect", nextAddress = "NextAddress", error = "Error" }

    /// One line of the player each second.
    struct Stats: Sendable {
        var state: PlayerState
        var playWhenReady: Bool
        var position: Double
        /// Where what is loaded ends (AVPlayer only: VLC does not say).
        var buffered: Double?
        /// Bytes received per second.
        var receivedRate: Double?
    }

    case sessionStart(app: ShortCode?, build: Int?, model: ShortCode?, system: System, systemVersion: ShortCode?)
    case memory(usedBytes: UInt64)
    case networkAvailable
    case networkLost
    case networkCapabilities(Network)
    case queueDropped(Int)
    case batchRejected(Int, Rejection)
    case playerCreated
    case streamOpen(content: Content, item: StreamName.ID, stream: StreamName, engine: Engine, address: Int, addresses: Int, position: Double)
    case playerState(from: PlayerState?, to: PlayerState)
    case bufferingStart(position: Double)
    case bufferingEnd(milliseconds: Int, to: PlayerState)
    case playWhenReady(Bool)
    case isPlaying(Bool)
    case discontinuity(from: Double, to: Double)
    case firstFrame
    case videoSize(width: Int, height: Int)
    case droppedFrames(Int, milliseconds: Int)
    case formatChosen(bitrate: Int)
    case tracks(audio: Int, subtitles: Int)
    case stats(Stats)
    case playerError([ErrorCode], http: Int?, position: Double)
    case loadError(ErrorCode, http: Int?)
    case recoveryError(RecoveryFault, phase: PlaybackRecovery.Phase?)
    case recoveryDecision(RecoveryAction, phase: PlaybackRecovery.Phase?, resume: Double?)
    case recoveryRetry(RecoveryAction.Kind, attempt: Int, of: Int, delay: Double, position: Double)
    case recoveryStep(RecoveryAction.Kind, attempt: Int, position: Double)
    case liveDecision(LiveStop, LiveStep, after: Double?, count: Int, of: Int, played: Bool)
    case watchdog(RecoveryAction, position: Double, receivedBytes: Int)
    case sourcePrompt(AlternateSource.Kind?, alternates: Int, slow: Bool)
    case sourceAccept(AlternateSource.Kind?)
    case sourceKeepTrying(AlternateSource.Kind?)
    case sourceSwitch(from: AlternateSource.Kind?, to: AlternateSource.Kind?, SwitchReason, position: Double)

    var kind: Kind { described.kind }

    /// The event as the relay takes it: `{"t": …, "type": …, …fields}`. A field with nothing to say is left out.
    func json(at milliseconds: Int) -> [String: Any] {
        let (kind, fields) = described
        var result = fields.compactMapValues { $0 }
        assert(result["t"] == nil && result["type"] == nil, "\(kind.rawValue): a field named as the event's own would be lost")
        result["t"] = milliseconds
        result["type"] = kind.rawValue
        return result
    }

    // swiftlint:disable:next cyclomatic_complexity function_body_length
    private var described: (kind: Kind, fields: [String: Any?]) {
        switch self {
        case .sessionStart(let app, let build, let model, let system, let systemVersion):
            return (.sessionStart, ["app": app?.text, "versionCode": build, "model": model?.text, "system": system.rawValue,
                                    "systemVersion": systemVersion?.text, "tv": false])
        case .memory(let bytes):
            return (.memory, ["usedMb": Int(bytes / 1_048_576)])
        case .networkAvailable: return (.networkAvailable, [:])
        case .networkLost: return (.networkLost, [:])
        case .networkCapabilities(let network): return (.networkCapabilities, ["network": network.rawValue])
        case .queueDropped(let count): return (.queueDropped, ["events": count])
        case .batchRejected(let count, let reason): return (.batchRejected, ["events": count, "reason": reason.rawValue])
        case .playerCreated: return (.playerCreated, [:])
        case .streamOpen(let content, let item, let stream, let engine, let address, let addresses, let position):
            return (.streamOpen, ["content": content.rawValue, "item": item.text, "stream": stream.json, "engine": engine.rawValue,
                                  "address": address, "addresses": addresses, "positionMs": Self.milliseconds(position)])
        case .playerState(let from, let to): return (.playerState, ["from": from?.rawValue, "state": to.rawValue])
        case .bufferingStart(let position): return (.bufferingStart, ["positionMs": Self.milliseconds(position)])
        case .bufferingEnd(let duration, let to): return (.bufferingEnd, ["durationMs": duration, "to": to.rawValue])
        case .playWhenReady(let value): return (.playWhenReady, ["value": value])
        case .isPlaying(let value): return (.isPlaying, ["value": value])
        case .discontinuity(let from, let to):
            return (.discontinuity, ["fromMs": Self.milliseconds(from), "toMs": Self.milliseconds(to)])
        case .firstFrame: return (.firstFrame, [:])
        case .videoSize(let width, let height): return (.videoSize, ["width": width, "height": height])
        case .droppedFrames(let count, let elapsed): return (.droppedFrames, ["count": count, "elapsedMs": elapsed])
        case .formatChosen(let bitrate): return (.formatChosen, ["track": "video", "bitrate": bitrate])
        case .tracks(let audio, let subtitles):
            return (.tracks, ["groups": [["type": "audio", "count": audio], ["type": "text", "count": subtitles]] as [[String: Any]]])
        case .stats(let stats):
            return (.stats, [
                "state": stats.state.rawValue, "playWhenReady": stats.playWhenReady, "positionMs": Self.milliseconds(stats.position),
                "bufferedMs": stats.buffered.flatMap(Self.milliseconds),
                "aheadMs": stats.buffered.flatMap { Self.milliseconds(max($0 - stats.position, 0)) },
                "bandwidthBps": stats.receivedRate.flatMap { Self.whole($0 * 8) },
            ])
        case .playerError(let errors, let http, let position):
            return (.playerError, ["code": errors.first?.text, "causes": errors.map(\.text), "http": http,
                                   "positionMs": Self.milliseconds(position)])
        case .loadError(let error, let http): return (.loadError, ["code": error.text, "http": http])
        case .recoveryError(let fault, let phase):
            return (.recoveryError, ["fault": fault.rawValue, "phase": phase?.rawValue])
        case .recoveryDecision(let action, let phase, let resume):
            return (.recoveryDecision, [
                "action": action.kind.rawValue, "fault": action.fault?.rawValue, "attempt": action.attempt, "of": action.of,
                "afterS": Self.seconds(action.after), "phase": phase?.rawValue, "resumeMs": resume.flatMap(Self.milliseconds),
            ])
        case .recoveryRetry(let action, let attempt, let of, let delay, let position):
            return (.recoveryRetry, ["action": action.rawValue, "attempt": attempt, "of": of, "delayMs": Self.milliseconds(delay),
                                     "positionMs": Self.milliseconds(position)])
        case .recoveryStep(let action, let attempt, let position):
            return (.recoveryStep, ["action": action.rawValue, "attempt": attempt, "positionMs": Self.milliseconds(position)])
        case .liveDecision(let cause, let step, let delay, let count, let of, let played):
            return (.liveDecision, ["cause": cause.rawValue, "step": step.rawValue, "afterMs": delay.flatMap(Self.milliseconds),
                                    "count": count, "of": of, "played": played])
        case .watchdog(let action, let position, let bytes):
            return (.watchdog, ["action": action.kind.rawValue, "fault": action.fault?.rawValue,
                                "positionMs": Self.milliseconds(position), "receivedBytes": bytes])
        case .sourcePrompt(let source, let alternates, let slow):
            return (.sourcePrompt, ["kind": source?.rawValue, "alternates": alternates, "slow": slow])
        case .sourceAccept(let source): return (.sourceAccept, ["kind": source?.rawValue])
        case .sourceKeepTrying(let source): return (.sourceKeepTrying, ["kind": source?.rawValue])
        case .sourceSwitch(let from, let to, let reason, let position):
            return (.sourceSwitch, ["from": from?.rawValue ?? "original", "to": to?.rawValue ?? "original", "reason": reason.rawValue,
                                    "positionMs": Self.milliseconds(position)])
        }
    }

    /// Seconds as milliseconds; nil for what is no number (JSON has none, and a live stream's times can be so).
    private static func milliseconds(_ seconds: Double) -> Int? { whole(seconds * 1000) }

    private static func whole(_ value: Double) -> Int? {
        value.isFinite ? Int(min(max(value, -1e15), 1e15)) : nil
    }

    private static func seconds(_ value: Double) -> Double? {
        value.isFinite ? (value * 10).rounded() / 10 : nil
    }
}

/// An error without its words: where it comes from, one of a closed list, and its number ("NSURL -1001").
struct ErrorCode: Sendable, Equatable {
    enum Domain: String, Sendable {
        case avFoundation = "AVFoundation", url = "NSURL", coreMedia = "CoreMedia", osStatus = "OSStatus", posix = "POSIX"
        case vlc = "VLC", other = "Other"

        init(_ domain: String) {
            switch domain {
            case "AVFoundationErrorDomain": self = .avFoundation
            case NSURLErrorDomain: self = .url
            case "CoreMediaErrorDomain": self = .coreMedia
            case NSOSStatusErrorDomain: self = .osStatus
            case NSPOSIXErrorDomain: self = .posix
            default: self = .other
            }
        }
    }

    let domain: Domain
    let code: Int

    init(domain: Domain, code: Int) {
        self.domain = domain
        self.code = code
    }

    var text: String { "\(domain.rawValue) \(code)" }

    /// `error` and the errors beneath it, the first first.
    static func chain(_ error: Error?) -> [ErrorCode] {
        var codes: [ErrorCode] = []
        var next = error as NSError?
        while let current = next, codes.count < 8 {
            codes.append(ErrorCode(domain: Domain(current.domain), code: current.code))
            next = current.userInfo[NSUnderlyingErrorKey] as? NSError
        }
        return codes
    }
}

/// A version ("2.3.1") or a device model ("iPhone16,1", "Mac15,3"), and nothing else.
struct ShortCode: Sendable, Equatable {
    let text: String

    static func version(_ text: String?) -> ShortCode? { matching(text, #"^[0-9]{1,4}(\.[0-9]{1,4}){0,3}$"#) }
    static func model(_ text: String?) -> ShortCode? { matching(text, #"^[A-Za-z]{2,20}[0-9]{1,3},[0-9]{1,3}$"#) }

    private static func matching(_ text: String?, _ pattern: String) -> ShortCode? {
        guard let text, text.range(of: pattern, options: .regularExpression) != nil else { return nil }
        return ShortCode(text: text)
    }

    private init(text: String) { self.text = text }
}

/// A stream without its address: a salted hash, its scheme and its extension when they are known ones. Only an
/// `Anonymizer` makes one.
struct StreamName: Sendable, Equatable {
    /// The first 12 hex digits of a salted SHA-256.
    struct ID: Sendable, Equatable {
        let text: String
        fileprivate init(text: String) { self.text = text }
    }

    let id: ID
    let scheme: String?
    let ext: String?

    fileprivate init(id: ID, scheme: String?, ext: String?) {
        self.id = id
        self.scheme = scheme
        self.ext = ext
    }

    var json: [String: Any] {
        let fields: [String: Any?] = ["id": id.text, "scheme": scheme, "ext": ext]
        return fields.compactMapValues { $0 }
    }
}

/// Names streams and titles by a hash salted with this session's own random salt, kept in memory only: the same stream
/// keeps its name within a session, never across sessions, and nobody without the salt can test an address against it.
struct Anonymizer: Sendable {
    static let schemes: Set<String> = ["http", "https", "rtmp", "rtsp", "udp", "rtp", "file"]
    static let extensions: Set<String> = [
        "m3u8", "m3u", "ts", "mp4", "m4v", "mkv", "avi", "mov", "webm", "mpd", "flv", "mpg", "mpeg", "aac", "mp3", "srt", "vtt", "m4s",
    ]

    private let salt: String

    init(salt: String) { self.salt = salt }

    /// A salt of this session's own.
    init() {
        var generator = SystemRandomNumberGenerator()
        salt = (0..<2).map { _ in String(generator.next(), radix: 16) }.joined(separator: "-")
    }

    func stream(_ url: URL) -> StreamName {
        let scheme = url.scheme?.lowercased()
        let ext = url.pathExtension.lowercased()
        return StreamName(id: hash(url.absoluteString), scheme: scheme.flatMap { Self.schemes.contains($0) ? $0 : nil },
                          ext: Self.extensions.contains(ext) ? ext : nil)
    }

    /// A title or a channel, by its internal key.
    func item(_ key: String) -> StreamName.ID { hash(key) }

    private func hash(_ value: String) -> StreamName.ID {
        let digest = SHA256.hash(data: Data((salt + "\u{0}" + value).utf8))
        return StreamName.ID(text: digest.prefix(6).map { String(format: "%02x", $0) }.joined())
    }
}
#endif
