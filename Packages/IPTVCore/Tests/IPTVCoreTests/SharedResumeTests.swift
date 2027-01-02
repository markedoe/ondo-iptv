import XCTest
@testable import IPTVCore

/// Where a version goes on from, from what was watched of the others: `fixtures/film-versions/resume.json`, which
/// Android's `SharedResumeTest` reads too.
final class SharedResumeTests: XCTestCase {
    private struct Fixture: Decodable {
        struct Other: Decodable {
            var position: Double
            var length: Double?
            var at: Double
            var resumable: Bool
        }
        struct Case: Decodable {
            var name: String
            var length: Double?
            var own: Double?
            var ownPosition: Double?
            var others: [Other]
            var source: Int?
            var start: Double?
        }
        var starts: [[Double]]
        var cases: [Case]
    }

    private func fixture() throws -> Fixture {
        let file = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
            .deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("fixtures/film-versions/resume.json")
        return try JSONDecoder().decode(Fixture.self, from: Data(contentsOf: file))
    }

    func testAVersionGoesOnFromTheOneOfItsLengthWatchedLast() throws {
        for test in try fixture().cases {
            let others = test.others.map {
                SharedResume.Watched(position: $0.position, length: $0.length, watchedAt: Date(timeIntervalSince1970: $0.at), resumable: $0.resumable)
            }
            let source = SharedResume.source(
                length: test.length, ownWatchedAt: test.own.map { Date(timeIntervalSince1970: $0) }, ownPosition: test.ownPosition, others: others
            )
            XCTAssertEqual(source, test.source, test.name)
            XCTAssertEqual(source.map { SharedResume.start(others[$0].position) }, test.start, test.name)
            // The length read by the player: the same place, offered.
            let elsewhere = SharedResume.Elsewhere(
                ownWatchedAt: test.own.map { Date(timeIntervalSince1970: $0) }, ownPosition: test.ownPosition, others: others
            )
            XCTAssertEqual(SharedResume.offer(length: test.length, elsewhere), test.start, test.name)
        }
    }

    func testItStartsTenSecondsBeforeNeverBeforeTheBeginning() throws {
        for pair in try fixture().starts { XCTAssertEqual(SharedResume.start(pair[0]), pair[1]) }
    }

    func testTheLengthIsThePlayersElseTheProviders() {
        XCTAssertEqual(SharedResume.length(measured: 6_000, provider: 5_000), 6_000)
        XCTAssertEqual(SharedResume.length(measured: 0, provider: 5_000), 5_000)
        XCTAssertEqual(SharedResume.length(measured: 1, provider: 5_000), 5_000, "one second is a mark's")
        XCTAssertNil(SharedResume.length(measured: nil, provider: 0))
        XCTAssertNil(SharedResume.length(measured: .nan, provider: nil))
    }
}
