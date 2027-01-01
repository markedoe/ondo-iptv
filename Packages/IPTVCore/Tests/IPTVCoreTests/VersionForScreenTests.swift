import XCTest
@testable import IPTVCore

/// The version played first has the screen's resolution: `fixtures/film-versions/screen.json`, which Android's
/// `VersionForScreenTest` reads too. Before, 720p and 1080p were equal, and 4K went before an unlabelled version on a
/// 1080p screen.
final class VersionForScreenTests: XCTestCase {
    private struct Fixture: Decodable {
        struct Row: Decodable {
            var name: String
            var width: Int?
            var height: Int?
            var source: SpecSource?
        }
        struct Case: Decodable {
            var name: String
            var screen: String
            var rows: [Row]
            var plays: Int

            var support: PictureSupport {
                let shows = screen.split(separator: ",").map(String.init)
                return PictureSupport(hdr: shows.contains("hdr"), dolbyVision: shows.contains("dolbyVision"), uhd: shows.contains("uhd"))
            }
            func specs(_ id: String) -> StreamSpecs? {
                guard let row = Int(id).map({ rows[$0] }), let width = row.width, let height = row.height else { return nil }
                return StreamSpecs(width: width, height: height, source: row.source ?? .provider)
            }
        }
        var cases: [Case]
    }

    private func cases() throws -> [Fixture.Case] {
        let file = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
            .deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("fixtures/film-versions/screen.json")
        return try JSONDecoder().decode(Fixture.self, from: Data(contentsOf: file)).cases
    }

    func testAFilmPlaysTheVersionOfTheScreensResolution() throws {
        for test in try cases() {
            let movies = test.rows.enumerated().map { index, row in
                Movie(id: "\(index)", name: row.name, categoryID: "c", streamURL: URL(string: "http://stream.example.com/\(index).mkv")!)
            }
            let played = FilmVersions.defaultVersion(
                movies, inProgress: nil, chosen: [], support: test.support, categoryName: { _ in nil }, specs: { test.specs($0) }
            )
            XCTAssertEqual(played?.name, test.rows[test.plays].name, test.name)
        }
    }

    func testASeriesPlaysTheVersionOfTheScreensResolution() throws {
        for test in try cases() where !test.rows.contains(where: { $0.width != nil }) {
            let series = test.rows.enumerated().map { index, row in Series(id: "\(index)", name: row.name, categoryID: "c") }
            let played = SeriesVersions.defaultVersion(series, inProgress: nil, chosen: [], support: test.support, categoryName: { _ in nil })
            XCTAssertEqual(played?.name, test.rows[test.plays].name, test.name)
        }
    }
}
