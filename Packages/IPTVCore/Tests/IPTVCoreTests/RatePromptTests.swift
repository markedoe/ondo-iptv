import XCTest
@testable import IPTVCore

/// When the rating prompt is asked for (`fixtures/rate-prompt`, the same cases as the Kotlin `RatePromptTest`).
final class RatePromptTests: XCTestCase {
    private struct Thresholds: Decodable {
        var titles: Int
        var daysSinceFirst: Int
        var daysBetweenAsks: Int
    }

    private struct Ask: Decodable {
        var name: String
        var state: RatePromptState
        var moment: RatePromptMoment
        var expected: Bool
    }

    private struct Finished: Decodable {
        var name: String
        var state: RatePromptState
        var key: String
        var now: Int64
        var expected: RatePromptState
    }

    private struct Asked: Decodable {
        var name: String
        var state: RatePromptState
        var now: Int64
        var version: String
        var expected: RatePromptState
    }

    private struct Cases: Decodable {
        var thresholds: Thresholds
        var asks: [Ask]
        var finished: [Finished]
        var asked: [Asked]
    }

    private func cases() throws -> Cases {
        let file = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
            .deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("fixtures/rate-prompt/cases.json")
        return try JSONDecoder().decode(Cases.self, from: Data(contentsOf: file))
    }

    func testTheThresholdsAreTheFixturesOnes() throws {
        let thresholds = try cases().thresholds
        XCTAssertEqual(thresholds.titles, RatePrompt.titles)
        XCTAssertEqual(thresholds.daysSinceFirst, RatePrompt.daysSinceFirst)
        XCTAssertEqual(thresholds.daysBetweenAsks, RatePrompt.daysBetweenAsks)
    }

    func testTheSystemPromptIsAskedForOnlyAtAnEngagedViewersPause() throws {
        let asks = try cases().asks
        XCTAssertFalse(asks.isEmpty)
        for ask in asks {
            XCTAssertEqual(RatePrompt.shouldAsk(ask.state, ask.moment), ask.expected, ask.name)
        }
    }

    func testATitleWatchedToTheEndIsCounted() throws {
        for item in try cases().finished {
            XCTAssertEqual(RatePrompt.finished(item.state, key: item.key, now: item.now), item.expected, item.name)
        }
    }

    func testAnAskIsKeptWithItsVersion() throws {
        for item in try cases().asked {
            XCTAssertEqual(RatePrompt.asked(item.state, now: item.now, version: item.version), item.expected, item.name)
        }
    }

    /// A fake clock over a viewer's months: five titles in a week, one ask per version, 120 days apart at least.
    func testAViewersMonthsWithAFakeClock() {
        let day: Int64 = 86_400
        var clock: Int64 = 1_800_000_000
        var state = RatePromptState()
        func moment(_ version: String) -> RatePromptMoment {
            RatePromptMoment(now: clock, version: version, finishedTitle: true)
        }
        for index in 1...5 {
            state = RatePrompt.finished(state, key: "p1|MOVIE|\(index)|", now: clock)
            // The same title again the same day: not counted twice.
            state = RatePrompt.finished(state, key: "p1|MOVIE|\(index)|", now: clock)
            XCTAssertFalse(RatePrompt.shouldAsk(state, moment("2.3.0")), "day \(index)")
            clock += day
        }
        XCTAssertEqual(state.titlesFinished, 5)
        clock += 2 * day
        XCTAssertTrue(RatePrompt.shouldAsk(state, moment("2.3.0")))
        state = RatePrompt.asked(state, now: clock, version: "2.3.0")
        XCTAssertFalse(RatePrompt.shouldAsk(state, moment("2.3.0")), "same version")
        clock += 30 * day
        XCTAssertFalse(RatePrompt.shouldAsk(state, moment("2.4.0")), "a new version a month later")
        clock += 90 * day
        XCTAssertTrue(RatePrompt.shouldAsk(state, moment("2.4.0")), "a new version 120 days later")
    }
}
