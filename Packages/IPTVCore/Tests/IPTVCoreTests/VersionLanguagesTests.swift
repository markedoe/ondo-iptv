import XCTest
@testable import IPTVCore

/// The version played first is one the viewer understands: `fixtures/film-versions/language.json`, which Android's
/// `VersionLanguagesTest` reads too. Before, a German copy listed first played for a French viewer.
final class VersionLanguagesTests: XCTestCase {
    private struct Fixture: Decodable {
        struct Viewer: Decodable {
            var audio: String
            var subtitles: String?
        }
        struct Row: Decodable {
            var name: String
            var category: String?
            var audio: [String]?
            var subtitles: [String]?
        }
        struct Case: Decodable {
            var name: String
            var viewer: Viewer?
            var screen: String
            var rows: [Row]
            var plays: Int
            var reason: String
            var told: Int
            var inProgress: Int?
            var chosen: [Int]?

            var viewerLanguage: ViewerLanguage? { viewer.map { ViewerLanguage(audio: $0.audio, subtitles: $0.subtitles) } }
            var support: PictureSupport {
                let shows = screen.split(separator: ",").map(String.init)
                return PictureSupport(hdr: shows.contains("hdr"), dolbyVision: shows.contains("dolbyVision"), uhd: shows.contains("uhd"))
            }
            var movies: [Movie] {
                rows.enumerated().map { index, row in
                    Movie(id: "v\(index)", name: row.name, categoryID: "\(index)", streamURL: URL(string: "http://stream.example.com/\(index).mkv")!)
                }
            }
            func categoryName(_ id: String) -> String? { Int(id).flatMap { rows[$0].category } }
            func specs(_ id: String) -> StreamSpecs? {
                guard let index = Int(id.dropFirst()), let audio = rows[index].audio else { return nil }
                return StreamSpecs(source: .measured, audioLanguages: audio, subtitleLanguages: rows[index].subtitles)
            }
        }
        var cases: [Case]
    }

    private static let reasons: [String: DefaultReason] = [
        "ONLY": .only, "IN_PROGRESS": .inProgress, "CHOSEN": .chosen, "LANGUAGE": .language, "BEST_FOR_SCREEN": .bestForScreen, "FIRST": .first,
    ]

    private func cases() throws -> [Fixture.Case] {
        let file = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
            .deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("fixtures/film-versions/language.json")
        let found = try JSONDecoder().decode(Fixture.self, from: Data(contentsOf: file)).cases
        XCTAssertGreaterThan(found.count, 20)
        return found
    }

    func testAFilmPlaysTheVersionTheViewerUnderstands() throws {
        for test in try cases() {
            let choice = try XCTUnwrap(FilmVersions.defaultChoice(
                test.movies, inProgress: test.inProgress.map { "v\($0)" }, chosen: (test.chosen ?? []).map { "v\($0)" },
                support: test.support, categoryName: { test.categoryName($0) }, viewer: test.viewerLanguage, specs: { test.specs($0) }
            ))
            XCTAssertEqual(choice.movie.id, "v\(test.plays)", test.name)
            XCTAssertEqual(choice.reason, Self.reasons[test.reason], test.name)
        }
    }

    func testASeriesPlaysTheVersionTheViewerUnderstands() throws {
        for test in try cases() where !test.rows.contains(where: { $0.audio != nil }) {
            let series = test.rows.enumerated().map { index, row in Series(id: "v\(index)", name: row.name, categoryID: "\(index)") }
            let shown = SeriesVersions.defaultVersion(
                series, inProgress: test.inProgress.map { "v\($0)" }, chosen: (test.chosen ?? []).map { "v\($0)" },
                support: test.support, categoryName: { test.categoryName($0) }, viewer: test.viewerLanguage
            )
            XCTAssertEqual(shown?.id, "v\(test.plays)", test.name)
        }
    }

    func testAPageTellsOfTheVersionInTheViewersLanguage() throws {
        for test in try cases() {
            guard let viewer = test.viewerLanguage else { continue }
            let movies = test.movies
            let ranks = FilmVersions.languageRanks(movies, categoryName: { test.categoryName($0) }, specs: { test.specs($0) }, viewer: viewer)
            XCTAssertEqual(FilmVersions.told(movies[0], versions: movies, ranks: ranks).id, "v\(test.told)", test.name)
        }
    }

    func testTheViewersLanguageIsTheProfilesElseTheApps() {
        XCTAssertEqual(ViewerLanguage(defaults: TrackDefaults(audio: "fre", subtitles: "eng"), app: "de-DE"), ViewerLanguage(audio: "fr", subtitles: "en"))
        XCTAssertEqual(ViewerLanguage(defaults: TrackDefaults(audio: nil, subtitles: "en"), app: "de-DE"), ViewerLanguage(audio: "de", subtitles: "en"))
        XCTAssertEqual(ViewerLanguage(defaults: nil, app: "pt-BR"), ViewerLanguage(audio: "pt"))
        XCTAssertNil(ViewerLanguage(defaults: nil, app: nil))
    }

    /// The languages read are kept with the specs, in the form Android writes, and never make a stream's specs known.
    func testTheLanguagesReadAreKeptWithTheSpecs() throws {
        XCTAssertEqual(VersionLanguages.measured(["fra", "fr-CA", "en", nil, "und"]), ["en", "fr", "und"])
        XCTAssertNil(VersionLanguages.measured([]))
        let specs = StreamSpecs(width: 1_920, height: 1_080, audioLanguages: ["fr"], subtitleLanguages: ["en"])
        let read = try JSONDecoder().decode(StreamSpecs.self, from: JSONEncoder().encode(specs))
        XCTAssertEqual(read.audioLanguages, ["fr"])
        XCTAssertEqual(read.subtitleLanguages, ["en"])
        XCTAssertTrue(StreamSpecs(audioLanguages: ["fr"]).isEmpty)
    }

    /// Every language of Settings has a code of its own in the versions' names; the codes of the hidden languages say the same.
    func testEveryLanguageOfferedHasACode() {
        for language in TrackMemory.choices {
            XCTAssertEqual(VersionLanguages.languages(ofCode: language.uppercased()), [language], language)
        }
        XCTAssertEqual(VersionLanguages.languages(ofCode: "VIP"), [])
        let named = ["RU", "SE", "NO", "DK", "FI", "GR", "RO", "HU", "CZ", "JP", "KR", "EX-YU", "AL", "UA", "BG", "HR", "RS", "IL", "IR", "TH", "VN", "ID"]
        for code in named { XCTAssertFalse(VersionLanguages.languages(ofCode: code).isEmpty, code) }
        let movies = named.enumerated().map { index, code in
            Movie(id: "v\(index)", name: "\(code) - Sand Harbor", categoryID: "0", streamURL: URL(fileURLWithPath: "/\(index).mkv"))
        }
        XCTAssertEqual(Set(FilmVersions.languageKeys(movies) { _ in nil }).count, named.count, "the sources tell them apart")
        XCTAssertEqual(named.filter(PlotLanguage.isLanguageTag), [], "what hiding a tag hides is unchanged")
        for (language, tags) in PlotLanguage.tags {
            for tag in tags { XCTAssertEqual(VersionLanguages.languages(ofCode: tag), [language], tag) }
        }
    }

    /// "MULTI SUB" says several subtitles: no Multilingual chip.
    func testSeveralSubtitlesAreNotSeveralSounds() {
        for name in ["Sand Harbor MULTI SUB", "Sand Harbor Multi-Subs", "Sand Harbor multi subtitles", "Sand Harbor MULTI SOUS-TITRES"] {
            XCTAssertEqual(FilmVersions.labelTags(name: name, categoryName: nil), [], name)
        }
        XCTAssertEqual(FilmVersions.labelTags(name: "Sand Harbor MULTI SUB FR", categoryName: nil), [.multi, .vostfr])
        XCTAssertEqual(FilmVersions.labelTags(name: "Sand Harbor MULTI AUDIO MULTI SUB", categoryName: nil), [.multi])
    }

    /// The sources the player offers: a language without a chip ("NL") is another one too.
    func testTwoLanguagesHaveTwoKeys() {
        func keys(_ names: [String]) -> [String] {
            FilmVersions.languageKeys(names.enumerated().map { index, name in
                Movie(id: "\(index)", name: name, categoryID: "c", streamURL: URL(string: "http://stream.example.com/\(index).mkv")!)
            }, categoryName: { _ in nil })
        }
        XCTAssertEqual(Set(keys(["DE - Sand Harbor", "FR - Sand Harbor", "NL - Sand Harbor", "Sand Harbor"])).count, 4)
        XCTAssertEqual(Set(keys(["FR - Sand Harbor", "FR - Sand Harbor 4K"])).count, 1)
    }
}
