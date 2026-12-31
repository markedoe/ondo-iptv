import AVFoundation
import XCTest
import IPTVCore
@testable import Ondo

/// Live diagnostics never sends what the viewer's provider gave them (docs/DIAGNOSTICS.md): an Xtream address, its host,
/// username, password and query, and the title, given to everything that makes an event, appear nowhere in what is
/// sent. The same rule as Android's `DiagnosticsPrivacyTest`.
@MainActor
final class DiagnosticsPrivacyTests: XCTestCase {
    private let host = "panel.example.com"
    private let username = "diaguser"
    private let password = "pw-example-31"
    private let query = "qs-example-77"
    private let title = "Night Harbor Special"
    private var address: String { "http://\(host):8080/live/\(username)/\(password)/4242.ts?token=\(query)" }
    private var url: URL { URL(string: address)! }

    private var names: Anonymizer { Anonymizer(salt: "test-salt") }

    /// An error whose every message and cause carries the address and the login.
    private var error: NSError {
        let cause = NSError(domain: "http://\(host)", code: 403, userInfo: [NSLocalizedDescriptionKey: "\(username):\(password)@\(host)"])
        return NSError(domain: NSURLErrorDomain, code: -1011, userInfo: [
            NSURLErrorFailingURLErrorKey: url, NSLocalizedDescriptionKey: "Forbidden \(address)", NSUnderlyingErrorKey: cause,
        ])
    }

    /// One event of each kind at least, made from the provider's words wherever one can be.
    private var everyEvent: [DiagEvent] {
        let action = RecoveryAction(.reconnect, after: 1.5, attempt: 1, of: 5, fault: .httpBusy)
        let (item, stream) = (names.item(title), names.stream(url))
        return [
            .sessionStart(app: .version(address), build: 12, model: .model(title), system: .iOS, systemVersion: .version(host)),
            .memory(usedBytes: 200_000_000), .networkAvailable, .networkLost, .networkCapabilities(.wifi), .queueDropped(3),
            .batchRejected(2, .bad), .playerCreated,
            .streamOpen(content: .live, item: item, stream: stream, engine: .vlc, address: 1, addresses: 2, position: 0),
            .playerState(from: nil, to: .buffering), .bufferingStart(position: 1), .bufferingEnd(milliseconds: 900, to: .ready),
            .playWhenReady(true), .isPlaying(true), .discontinuity(from: 1, to: 60), .firstFrame, .videoSize(width: 1920, height: 1080),
            .droppedFrames(12, milliseconds: 1_000), .formatChosen(bitrate: 4_000_000), .tracks(audio: 2, subtitles: 1),
            .stats(DiagEvent.Stats(state: .ready, playWhenReady: true, position: 5, buffered: 35, receivedRate: 500_000)),
            .playerError(ErrorCode.chain(error), http: 403, position: 5),
            .loadError(ErrorCode(domain: ErrorCode.Domain(address), code: 403), http: 403),
            .recoveryError(.httpBusy, phase: .playing), .recoveryDecision(action, phase: .recovering, resume: 5),
            .recoveryRetry(.reconnect, attempt: 1, of: 5, delay: 1.5, position: 5), .recoveryStep(.reconnect, attempt: 1, position: 5),
            .liveDecision(.ended, .nextAddress, after: 1, count: 2, of: 10, played: true),
            .watchdog(action, position: 5, receivedBytes: 1_000), .sourcePrompt(.quality, alternates: 2, slow: false),
            .sourceAccept(.quality), .sourceKeepTrying(nil), .sourceSwitch(from: nil, to: .language, .notResponding, position: 5),
        ]
    }

    private func assertPrivate(_ text: String, file: StaticString = #filePath, line: UInt = #line) {
        for secret in [address, host, username, password, query, title, "/live/", "Forbidden", ":8080", "4242.ts"] {
            XCTAssertFalse(text.contains(secret), "\(secret) was sent: \(text)", file: file, line: line)
        }
    }

    func testNoAddressLoginOrTitleInAnyEvent() throws {
        XCTAssertEqual(Set(everyEvent.map(\.kind)), Set(DiagEvent.Kind.allCases), "an event of each kind goes through this test")
        for event in everyEvent {
            let body = DiagnosticsSession.body([(at: 1, event: event)][...])
            XCTAssertFalse(body.isEmpty)
            // Slashes as they are, so that an address would be seen.
            assertPrivate(String(decoding: body, as: UTF8.self).replacingOccurrences(of: "\\/", with: "/"))
        }
    }

    /// It was sent as `type`, which the event's name then replaced.
    func testTheNetworksKindIsSent() {
        let json = DiagEvent.networkCapabilities(.cellular).json(at: 1)
        XCTAssertEqual(json["network"] as? String, "cellular")
        XCTAssertEqual(json["type"] as? String, "network.capabilities")
    }

    func testAnErrorIsItsDomainAndNumberOnly() {
        XCTAssertEqual(ErrorCode.chain(error).map(\.text), ["NSURL -1011", "Other 403"])
        XCTAssertEqual(ErrorCode.chain(nil), [])
    }

    func testAStreamIsAHashItsSchemeAndItsExtension() {
        let stream = names.stream(url)
        XCTAssertEqual(stream, names.stream(url), "the same within a session")
        XCTAssertNotEqual(stream, Anonymizer().stream(url), "never across sessions")
        XCTAssertNotNil(stream.id.text.range(of: "^[0-9a-f]{12}$", options: .regularExpression))
        XCTAssertEqual(stream.scheme, "http")
        XCTAssertEqual(stream.ext, "ts")
        let odd = names.stream(URL(string: "\(username)://\(host)/a.\(password)")!)
        XCTAssertNil(odd.scheme)
        XCTAssertNil(odd.ext)
    }

    func testAVersionAndAModelAreNothingElse() {
        XCTAssertEqual(ShortCode.version("26.5.1")?.text, "26.5.1")
        XCTAssertEqual(ShortCode.model("iPhone16,1")?.text, "iPhone16,1")
        for text in [address, host, title, "", "1.2.3.4.5", "192.0.2.1x"] {
            XCTAssertNil(ShortCode.version(text))
            XCTAssertNil(ShortCode.model(text))
        }
    }

    func testATimeThatIsNoNumberIsLeftOut() {
        for value in [Double.nan, .infinity] {
            XCTAssertNil(DiagEvent.bufferingStart(position: value).json(at: 1)["positionMs"])
        }
        XCTAssertTrue(JSONSerialization.isValidJSONObject(DiagEvent.discontinuity(from: .nan, to: 1e300).json(at: 1)))
    }

    /// The player itself, with the provider's address and title: what its session would send.
    func testWhatThePlayerSaysIsPrivate() async {
        final class Bodies: @unchecked Sendable {
            private let lock = NSLock()
            private var text = ""
            func add(_ body: Data) { lock.withLock { text += String(decoding: body, as: UTF8.self) } }
            var all: String { lock.withLock { text.replacingOccurrences(of: "\\/", with: "/") } }
        }
        let bodies = Bodies()
        let session = DiagnosticsSession(code: "ABCD2345", names: names, clock: { 1 }, send: { body in
            bodies.add(body)
            return .sent
        })
        let controller = PlayerController()
        let player = PlayerDiagnostics(session: session, controller: controller)
        let film = PlaybackItem(reference: MediaReference(playlistID: UUID(), type: .movie, itemID: title), title: title, streamURL: url, isLive: false)
        player.opened(film, url: url, engine: .avPlayer, index: 0, of: 1)
        player.failed(error, item: AVPlayerItem(url: URL(fileURLWithPath: "/dev/null")))
        player.vlcFailed()
        let sources = SourceSwitching()
        sources.diagnostics = { player }
        sources.known(original: PlaySource(id: "1", label: title, streamURL: url),
                      others: [PlaySource(id: "2", label: "\(title) HD", streamURL: url, kind: .quality)])
        sources.offer()
        sources.accept()
        sources.back()
        await session.flush()
        player.detach()
        controller.stop()
        XCTAssertTrue(bodies.all.contains("stream.open"))
        XCTAssertTrue(bodies.all.contains("player.error"))
        XCTAssertTrue(bodies.all.contains("source.switch"))
        assertPrivate(bodies.all)
    }
}
