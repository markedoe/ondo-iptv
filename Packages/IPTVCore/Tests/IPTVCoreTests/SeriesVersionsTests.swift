import XCTest
@testable import IPTVCore

/// A series' versions: the groups written by hand in `fixtures/series-versions/golden.json`, the same file Android's
/// `SeriesVersionsTest` reads, and the chips and default version of a series' page. Invented titles only.
final class SeriesVersionsTests: XCTestCase {
    private struct Golden: Decodable {
        struct Row: Decodable {
            var id: String
            var name: String
            var category: String
            var year: Int?
            var tmdb: Int?
        }
        struct Sublist: Decodable {
            var category: String
            var distinct: [Int]
        }
        struct Case: Decodable {
            var name: String
            var rows: [Row]
            var groups: [[Int]]
            var sublists: [Sublist]?
        }
        var cases: [Case]
    }

    private func golden() throws -> Golden {
        let file = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
            .deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("fixtures/series-versions/golden.json")
        return try JSONDecoder().decode(Golden.self, from: Data(contentsOf: file))
    }

    private func rows(_ test: Golden.Case) -> [Series] {
        test.rows.map { Series(id: $0.id, name: $0.name, categoryID: $0.category, year: $0.year, tmdbID: $0.tmdb) }
    }

    /// Every case grouped the same whatever the order of its rows (the version without a year included).
    func testTheGroupsDoNotDependOnTheOrderOfTheRows() throws {
        func groups(_ list: [Series]) -> Set<Set<String>> {
            let versions = SeriesVersions.of(list)
            return Set((0..<versions.groupCount).map { Set(versions.versions(group: $0).map(\.id)) })
        }
        for test in try golden().cases {
            let list = rows(test)
            XCTAssertEqual(groups(list), groups(list.reversed()), test.name)
        }
    }

    /// A version without a year merged with one of a year: its chip and the dated one's say which is which.
    func testChipsOfDifferentYearsSayTheirYear() {
        let dated = Series(id: "y1", name: "Harbour Lights", categoryID: "c", year: 2024)
        let undated = Series(id: "y2", name: "Harbour Lights", categoryID: "c")
        let versions = SeriesVersions.of([dated, undated])
        XCTAssertEqual(versions.groupCount, 1)
        let choices = SeriesVersions.choices(versions.versions(of: dated), categoryName: { _ in nil })
        XCTAssertEqual(choices.map { $0.members.map(\.id) }, [["y1"], ["y2"]])
        XCTAssertEqual(choices.map(\.label), ["Standard · 2024", "Standard"])
        XCTAssertTrue(SeriesVersions.choices(body, categoryName: { _ in nil }).allSatisfy { !$0.label.contains("2023") })
    }

    func testEveryCaseMakesItsExpectedGroups() throws {
        let golden = try self.golden()
        XCTAssertFalse(golden.cases.isEmpty)
        for test in golden.cases {
            let rows = self.rows(test)
            func row(_ show: Series) -> Int { rows.firstIndex(of: show) ?? -1 }
            let versions = SeriesVersions.of(rows)
            let groups = (0..<versions.groupCount).map { versions.versions(group: $0).map(row) }
            XCTAssertEqual(groups, test.groups, test.name)
            for sublist in test.sublists ?? [] {
                let shown = versions.distinct(rows.filter { $0.categoryID == sublist.category }).map(row)
                XCTAssertEqual(shown, sublist.distinct, "\(test.name), category \(sublist.category)")
            }
            XCTAssertEqual(groups.flatMap { $0 }.sorted(), Array(rows.indices), test.name)
        }
    }

    private let body = [
        Series(id: "x1", name: "The Body MULTI VFF", categoryID: "series-1", year: 2023),
        Series(id: "x2", name: "The Body 4K DOLBY VISION", categoryID: "series-2", year: 2023),
    ]

    func testTheTitleLeavesOutDolbyVisionWrittenInFull() {
        XCTAssertEqual(CatalogueMatcher.displayTitle("The Body 4K DOLBY VISION"), "The Body")
        XCTAssertEqual(CatalogueMatcher.displayTitle("The Body Dolby Vision"), "The Body")
        // One word alone, or the whole name, stays.
        XCTAssertEqual(CatalogueMatcher.displayTitle("Vision"), "Vision")
        XCTAssertEqual(CatalogueMatcher.displayTitle("Dolby Vision"), "Dolby Vision")
        XCTAssertEqual(CatalogueMatcher.displayTitle("The Vision"), "The Vision")
    }

    func testALanguageVersionAndA4KDolbyVisionOneAreOneSeries() {
        let versions = SeriesVersions.of(body)
        XCTAssertEqual(versions.groupCount, 1)
        XCTAssertEqual(versions.distinct(body), [body[0]])
        XCTAssertEqual(versions.versions(of: body[1]), body)
        XCTAssertTrue(versions.hasVersions(body[0]))
        XCTAssertEqual(versions.expand(["x2"]), ["x1", "x2"])
        // "Group versions" off: each series as the playlist lists it.
        let none = SeriesVersions.of(body, grouped: false)
        XCTAssertFalse(none.isGrouped)
        XCTAssertEqual(none.distinct(body), body)
        XCTAssertEqual(none.versions(of: body[1]), [body[1]])
        XCTAssertEqual(none.expand(["x2"]), ["x2"])
    }

    func testItsPageOffersEachVersionAsAChip() {
        let choices = SeriesVersions.choices(body, categoryName: { _ in nil })
        XCTAssertEqual(choices.count, 2)
        XCTAssertEqual(choices.map(\.id), ["x1", "x2"])
        XCTAssertEqual(Set(choices.map(\.label)).count, 2)
        XCTAssertTrue(choices[1].label.hasPrefix("4K Dolby Vision"), choices[1].label)
        XCTAssertEqual(SeriesVersions.choices(Array(body.prefix(1)), categoryName: { _ in nil }).map(\.label), ["Standard"])
    }

    func testTheDefaultVersionFollowsTheFilmsRules() {
        let names: (String) -> String? = { _ in nil }
        // In progress first, then the one chosen last, then the one the screen suits best, then the first.
        XCTAssertEqual(SeriesVersions.defaultVersion(body, inProgress: "x2", chosen: ["x1"], support: PictureSupport(), categoryName: names)?.id, "x2")
        XCTAssertEqual(SeriesVersions.defaultVersion(body, inProgress: nil, chosen: ["x1"], support: PictureSupport(uhd: true), categoryName: names)?.id, "x1")
        XCTAssertEqual(
            SeriesVersions.defaultVersion(body, inProgress: nil, chosen: [], support: PictureSupport(hdr: true, dolbyVision: true, uhd: true), categoryName: names)?.id,
            "x2"
        )
        XCTAssertEqual(SeriesVersions.defaultVersion(body, inProgress: nil, chosen: [], support: PictureSupport(), categoryName: names)?.id, "x1")
    }
}
