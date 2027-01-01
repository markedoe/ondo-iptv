import XCTest
@testable import IPTVCore

/// A title is one whatever its apostrophes: `fixtures/film-versions/apostrophes.json`, which Android's `ApostrophesTest`
/// reads too. Before, "Don't" and "Dont" were two films.
final class ApostrophesTests: XCTestCase {
    private struct Fixture: Decodable {
        var same: [[String]]
        var apart: [[String]]
    }

    private func fixture() throws -> Fixture {
        let file = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
            .deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("fixtures/film-versions/apostrophes.json")
        return try JSONDecoder().decode(Fixture.self, from: Data(contentsOf: file))
    }

    private func movies(_ names: [String], tmdbID: Int? = nil) -> [Movie] {
        names.enumerated().map { index, name in
            Movie(id: "\(index)", name: name, categoryID: "c", streamURL: URL(string: "http://stream.example.com/\(index).mkv")!, year: 2021, tmdbID: tmdbID)
        }
    }

    func testATitleIsOneWhateverItsApostrophes() throws {
        for names in try fixture().same {
            for name in names { XCTAssertEqual(FilmVersions.titleKey(name), FilmVersions.titleKey(names[0]), name) }
            XCTAssertEqual(FilmVersions.of(movies(names)).groupCount, 1, names[0])
        }
    }

    func testTitlesThatAreOtherWordsStayApart() throws {
        for names in try fixture().apart {
            XCTAssertNotEqual(FilmVersions.titleKey(names[0]), FilmVersions.titleKey(names[1]))
            XCTAssertEqual(FilmVersions.of(movies(names)).groupCount, 2, names[0])
        }
    }

    /// One TMDb id and the same letters: one film even where the dropped apostrophe makes another word.
    func testOneTMDbIDJoinsTheFormsThatAreOtherWords() {
        for names in [["We'll Cross", "Well Cross"], ["L'Ion", "Lion"]] {
            XCTAssertEqual(FilmVersions.of(movies(names, tmdbID: 7)).groupCount, 1, names[0])
        }
        XCTAssertEqual(FilmVersions.of(movies(["Sand 1 2", "Sand 12"], tmdbID: 7)).groupCount, 2)
    }

    /// The chips do not tell two copies apart by an apostrophe.
    func testAnApostropheIsNoChip() throws {
        for names in try fixture().same {
            let plain = names.filter { !$0.contains("4K") }
            XCTAssertEqual(FilmVersions.choices(movies(plain), categoryName: { _ in nil }, words: VersionWords()).map(\.label), ["Standard"], plain[0])
        }
    }
}
