import XCTest
@testable import IPTVCore

/// A person's titles, one per work of TMDb's credits. Same cases as Android's.
final class CreditedTitlesTests: XCTestCase {
    private func movie(_ id: String, _ name: String, year: Int? = nil, tmdb: Int? = nil) -> Movie {
        Movie(id: id, name: name, categoryID: "c", streamURL: URL(string: "http://example.com/\(id).mp4")!, year: year, tmdbID: tmdb)
    }

    private func credits(_ items: String...) throws -> [TMDbItem] {
        try JSONDecoder().decode([TMDbItem].self, from: Data("[\(items.joined(separator: ","))]".utf8))
    }

    private let shore = #"{"id":7,"media_type":"movie","title":"Le Rivage caché","original_title":"The Hidden Shore","release_date":"2023-05-01"}"#

    private func shown(_ movies: [Movie], _ credits: [TMDbItem], versions: (Movie) -> [Movie] = { [$0] }) -> [String] {
        CreditedTitles.oncePerWork(movies, credits: credits, versions: versions).map(\.id)
    }

    func testAFilmListedOncePerLanguageShowsOnceInTheViewersLanguage() throws {
        let list = [movie("en", "EN - The Hidden Shore", year: 2023), movie("other", "Glass City", year: 2024), movie("fr", "FR - Le Rivage caché", tmdb: 7)]
        XCTAssertEqual(shown(list, try credits(shore)), ["other", "fr"])
        XCTAssertEqual(shown(list, []), ["en", "other", "fr"])
        let series = [Series(id: "en", name: "The Long Tide", categoryID: "c", year: 2020), Series(id: "fr", name: "La Longue Marée", categoryID: "c", year: 2020)]
        let tide = #"{"id":7,"media_type":"tv","name":"La Longue Marée","original_name":"The Long Tide","first_air_date":"2020-01-01"}"#
        XCTAssertEqual(CreditedTitles.oncePerWork(series, credits: try credits(shore, tide), versions: { [$0] }).map(\.id), ["fr"])
    }

    func testWhatIsInDoubtStays() throws {
        let twoIDs = [movie("en", "The Hidden Shore", tmdb: 9), movie("fr", "Le Rivage caché", tmdb: 7)]
        XCTAssertEqual(shown(twoIDs, try credits(shore)), ["en", "fr"], "the provider says two titles")
        let old = #"{"id":8,"media_type":"movie","title":"Sandstorm","release_date":"1990-01-01"}"#
        let new = #"{"id":9,"media_type":"movie","title":"Sandstorm","release_date":"2021-01-01"}"#
        let sands = [movie("old", "Sandstorm", year: 1990), movie("undated", "Sandstorm"), movie("new", "Sandstorm (2021)")]
        XCTAssertEqual(shown(sands, try credits(old, new)), ["old", "undated", "new"])
        XCTAssertEqual(shown([movie("a", "The Hidden Shore", year: 1950), movie("b", "Le Rivage caché", year: 2023)], try credits(shore)), ["a", "b"], "another year")
    }

    /// The version credited can be another than the one that stands for its film.
    func testAnyVersionOfATitleTellsItsWork() throws {
        let list = [movie("en", "The Hidden Shore", year: 2023), movie("x", "Shore X", year: 2023)]
        let versions = { (movie: Movie) in movie.id == "x" ? [movie, self.movie("fr", "Le Rivage caché", year: 2023)] : [movie] }
        XCTAssertEqual(shown(list, try credits(shore), versions: versions), ["x"])
    }
}
