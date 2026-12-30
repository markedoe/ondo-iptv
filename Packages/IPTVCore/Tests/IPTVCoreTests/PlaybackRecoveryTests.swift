import XCTest
@testable import IPTVCore

/// What the player does when a film or an episode stops, and the other sources it may ask about: the table written by
/// hand in `fixtures/playback-recovery/ladder.json`, the same file Android's `PlaybackRecoveryTest` replays.
final class PlaybackRecoveryTests: XCTestCase {
    private struct Table: Decodable {
        struct Case: Decodable {
            var name: String
            var rules: [String: Double]?
            var jitter: Double?
            var steps: [Step]
        }
        struct Step: Decodable {
            var action: String
            var t: Double?
            var from: Double?
            var to: Double?
            var position: Double?
            var bytes: Int64?
            var fault: String?
            var retryAfter: Double?
            var duration: Double?
            var moving: Bool?
            var receiving: Bool?
            var plays: Bool?
            var available: Bool?
            var withinBuffer: Bool?
            var expect: Expected?
            var state: State?
            enum CodingKeys: String, CodingKey {
                case action = "do"
                case t, from, to, position, bytes, fault, retryAfter, duration, moving, receiving, plays, available, withinBuffer, expect, state
            }
        }
        struct Expected: Decodable {
            var kind: String
            var after: Double?
            var attempt: Int?
            var of: Int?
            var fault: String?
            var at: Double?
        }
        struct State: Decodable {
            var offers: Bool?
            var asksSlow: Bool?
            var waitsOnSlowSource: Bool?
            var phase: String?
            var attempts: Int?
            var resume: Double?
        }
        struct RetryAfter: Decodable {
            var header: String?
            var seconds: Double?
        }
        struct Candidate: Decodable {
            var id: String
            var chip: String
            var language: String?
            var quality: Int?
            var sameHeaders: Bool?
            var hidden: Bool?
            var candidate: SourceCandidate {
                SourceCandidate(id: id, chip: chip, language: language ?? "", quality: quality ?? 0, sameHeaders: sameHeaders ?? true, hidden: hidden ?? false)
            }
        }
        struct Alternate: Decodable {
            var id: String
            var kind: String
        }
        struct Alternates: Decodable {
            var name: String
            var playing: Candidate
            var candidates: [Candidate]
            var failing: [String]
            var expect: [Alternate]
        }
        var cases: [Case]
        var statuses: [String: String]
        var retryAfter: [RetryAfter]
        var alternates: [Alternates]
    }

    private static var file: URL {
        URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
            .deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("fixtures/playback-recovery/ladder.json")
    }

    private func table() throws -> Table {
        try JSONDecoder().decode(Table.self, from: Data(contentsOf: Self.file))
    }

    private func rules(_ overrides: [String: Double]?, _ name: String) -> PlaybackRecovery.Rules {
        var rules = PlaybackRecovery.Rules()
        guard let overrides else { return rules }
        // A rule the table names that this test does not read would pass unnoticed.
        XCTAssertTrue(overrides.keys.allSatisfy { $0 == "maxActions" || $0 == "freshAfter" }, "unknown rule in \(name)")
        if let maxActions = overrides["maxActions"] { rules.maxActions = Int(maxActions) }
        if let freshAfter = overrides["freshAfter"] { rules.freshAfter = freshAfter }
        return rules
    }

    func testTheLadderOfTheSharedTable() throws {
        let cases = try table().cases
        XCTAssertGreaterThanOrEqual(cases.count, 20)
        for test in cases {
            let factor = test.jitter ?? 1
            var recovery = PlaybackRecovery(rules: rules(test.rules, test.name), jitter: { factor })
            var position = 0.0
            var bytes: Int64 = 0
            for (index, step) in test.steps.enumerated() {
                let place = "\(test.name), step \(index)"
                var action: RecoveryAction?
                var firedAt: Double?
                switch step.action {
                case "opened":
                    position = step.position ?? 0
                    recovery.opened(now: try XCTUnwrap(step.t, place), position: position)
                case "seeked":
                    position = try XCTUnwrap(step.position, place)
                    recovery.seeked(now: try XCTUnwrap(step.t, place), position: position, withinBuffer: step.withinBuffer ?? false)
                case "goOnWithoutNetwork":
                    action = recovery.goOnWithoutNetwork(now: try XCTUnwrap(step.t, place))
                case "restart":
                    recovery.restart()
                case "keepTrying":
                    recovery.keepTrying()
                case "questionWithdrawn":
                    recovery.questionWithdrawn()
                case "play":
                    let from = try XCTUnwrap(step.from, place)
                    let samples = Int(((try XCTUnwrap(step.to, place) - from) / 0.5).rounded())
                    action = RecoveryAction.none
                    for sample in 0...samples {
                        let now = from + Double(sample) * 0.5
                        if step.moving ?? true { position += 0.5 }
                        if step.receiving ?? true { bytes += 1_000 }
                        let answer = recovery.progress(now: now, position: position, receivedBytes: bytes, wantsToPlay: step.plays ?? true)
                        if answer.kind != .none {
                            action = answer
                            firedAt = now
                            break
                        }
                    }
                case "progress":
                    action = recovery.progress(now: try XCTUnwrap(step.t, place), position: try XCTUnwrap(step.position, place),
                                               receivedBytes: try XCTUnwrap(step.bytes, place), wantsToPlay: step.plays ?? true)
                case "error":
                    let fault = try XCTUnwrap(step.fault.flatMap(RecoveryFault.init(rawValue:)), place)
                    action = recovery.error(now: try XCTUnwrap(step.t, place), fault: fault, retryAfter: step.retryAfter)
                case "ended":
                    action = recovery.ended(now: try XCTUnwrap(step.t, place), position: try XCTUnwrap(step.position, place), duration: step.duration)
                case "network":
                    action = recovery.network(now: try XCTUnwrap(step.t, place), available: step.available ?? true)
                default:
                    XCTFail("unknown step \(step.action) in \(place)")
                }
                if let expected = step.expect {
                    let got = try XCTUnwrap(action, "\(place) expects an action")
                    XCTAssertEqual(got.kind, try XCTUnwrap(RecoveryAction.Kind(rawValue: expected.kind), place), place)
                    XCTAssertEqual(got.after, expected.after ?? 0, accuracy: 1e-6, place)
                    XCTAssertEqual(got.attempt, expected.attempt ?? 0, place)
                    XCTAssertEqual(got.of, expected.of ?? 0, place)
                    if let fault = expected.fault {
                        XCTAssertEqual(got.fault, try XCTUnwrap(RecoveryFault(rawValue: fault), place), place)
                    } else {
                        XCTAssertNil(got.fault, place)
                    }
                    if let at = expected.at { XCTAssertEqual(firedAt, at, place) }
                }
                if let state = step.state {
                    if let asks = state.asksSlow { XCTAssertEqual(recovery.asksSlow, asks, place) }
                    if let waits = state.waitsOnSlowSource { XCTAssertEqual(recovery.waitsOnSlowSource, waits, place) }
                    if let offers = state.offers { XCTAssertEqual(recovery.offersAlternate, offers, place) }
                    if let phase = state.phase { XCTAssertEqual(recovery.phase, try XCTUnwrap(PlaybackRecovery.Phase(rawValue: phase), place), place) }
                    if let attempts = state.attempts { XCTAssertEqual(recovery.attempts, attempts, place) }
                    if let resume = state.resume { XCTAssertEqual(recovery.resumePosition, resume, accuracy: 1e-6, place) }
                }
            }
        }
    }

    func testHTTPStatusesAndRetryAfter() throws {
        let table = try table()
        XCTAssertFalse(table.statuses.isEmpty)
        for (status, fault) in table.statuses {
            XCTAssertEqual(PlaybackRecovery.fault(httpStatus: try XCTUnwrap(Int(status))), try XCTUnwrap(RecoveryFault(rawValue: fault)), status)
        }
        for row in table.retryAfter {
            XCTAssertEqual(PlaybackRecovery.retryAfter(header: row.header), row.seconds, row.header ?? "no header")
        }
    }

    /// The jitter of a player in use stays within a fifth of the wait, either way.
    func testTheDefaultJitterStaysNearTheWait() {
        for _ in 0..<200 {
            var recovery = PlaybackRecovery()
            recovery.opened(now: 0)
            let wait = recovery.error(now: 1, fault: .timeout).after
            XCTAssertTrue((0.8...1.2).contains(wait), "wait \(wait)")
        }
    }

    func testTheOtherSourcesOfTheSharedTable() throws {
        let cases = try table().alternates
        XCTAssertGreaterThanOrEqual(cases.count, 4)
        for test in cases {
            let expected = try test.expect.map { AlternateSource(id: $0.id, kind: try XCTUnwrap(AlternateSource.Kind(rawValue: $0.kind), test.name)) }
            let found = PlaybackAlternates.of(playing: test.playing.candidate, candidates: test.candidates.map(\.candidate), failing: Set(test.failing))
            XCTAssertEqual(found, expected, test.name)
        }
    }

    /// A source that failed is remembered half an hour, and forgotten when it plays well again.
    func testAFailingSourceIsRememberedHalfAnHour() {
        var memory = SourceMemory()
        memory.failed("a", now: 1_000)
        memory.failed("b", now: 1_600)
        XCTAssertEqual(memory.failing(now: 1_700), ["a", "b"])
        XCTAssertEqual(memory.failing(now: 1_000 + SourceMemory.failingFor), ["b"])
        XCTAssertTrue(memory.recovered("b"))
        XCTAssertEqual(memory.failing(now: 1_700), [])
        // Kept across a restart of the app, read back as it was written.
        memory.failed("c", now: 2_000)
        var read = SourceMemory(entries: memory.entries)
        XCTAssertEqual(read.failing(now: 2_100), ["c"])
    }

    /// Before the fix a source that failed stayed asked about last for half an hour, even once it played well again:
    /// nothing said it played well. It does after a minute in a row since its opening, never at its first picture. As on
    /// Android.
    func testASourceThatPlaysAMinuteInARowPlaysWellAgain() {
        var recovery = PlaybackRecovery(jitter: { 1 })
        recovery.opened(now: 0)
        var now = 0.0
        func play(_ seconds: Double) {
            let end = now + seconds
            while now < end {
                now += 0.5
                _ = recovery.progress(now: now, position: now, receivedBytes: Int64(now * 1_000), wantsToPlay: true)
            }
        }
        play(1)
        XCTAssertFalse(recovery.playedWell, "not at its first picture")
        play(59)
        XCTAssertFalse(recovery.playedWell)
        play(1)
        XCTAssertTrue(recovery.playedWell)
        // Opened again: it has to play well again.
        recovery.opened(now: now, position: now)
        XCTAssertFalse(recovery.playedWell)

        // A source that failed, then played well again: asked about in its own place again.
        let playing = SourceCandidate(id: "a", chip: "Full HD", quality: 3)
        let candidates = [SourceCandidate(id: "b", chip: "Full HD", quality: 3), SourceCandidate(id: "c", chip: "HD", quality: 2)]
        var memory = SourceMemory()
        memory.failed("b", now: 1_000)
        XCTAssertEqual(PlaybackAlternates.of(playing: playing, candidates: candidates, failing: memory.failing(now: 1_010)).map(\.id), ["c", "b"])
        XCTAssertTrue(memory.recovered("b"))
        XCTAssertEqual(PlaybackAlternates.of(playing: playing, candidates: candidates, failing: memory.failing(now: 1_020)).map(\.id), ["b", "c"])
    }
}
