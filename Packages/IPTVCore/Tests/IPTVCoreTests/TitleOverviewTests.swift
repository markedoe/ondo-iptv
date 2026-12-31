import XCTest
@testable import IPTVCore

/// What a title is about: TMDb's text in the viewer's language, the provider's, TMDb's English one, in that order. The same
/// cases as Android's `TitleOverviewTest`.
final class TitleOverviewTests: XCTestCase {
    func testTheLanguageAsTMDbNamesIt() {
        let expected = [
            "en": "en-US", "en-GB": "en-GB", "fr": "fr-FR", "fr-CH": "fr-FR", "fr-CA": "fr-CA",
            "es": "es-ES", "es-419": "es-MX", "es-AR": "es-MX", "es-ES": "es-ES",
            "pt": "pt-BR", "pt-PT": "pt-BR", "pt-BR": "pt-BR",
            "zh": "zh-CN", "zh-Hans-CN": "zh-CN", "zh-Hans": "zh-CN", "ar": "ar-SA", "ar-EG": "ar-SA", "hi-IN": "hi-IN", "hi": "hi-IN",
            "de-DE": "de-DE", "de": "de", "": "en-US", "und": "en-US",
        ]
        for (tag, language) in expected { XCTAssertEqual(TMDbLanguage.of(tag), language, tag) }
    }

    func testTheViewersLanguageThenEnglishMarkedSo() {
        let all: [(language: String, text: String)] = [
            (language: "en-US", text: "A keeper."), (language: "pt-PT", text: "Um faroleiro."), (language: "zh-TW", text: "\u{71c8}"),
            (language: "fr-FR", text: " Un gardien. "), (language: "es-ES", text: ""),
        ]
        XCTAssertEqual(TitleOverview(language: "fr-FR", translations: all), TitleOverview(language: "fr-FR", text: "Un gardien."))
        XCTAssertEqual(TitleOverview(language: "pt-BR", translations: all), TitleOverview(language: "pt-BR", text: "Um faroleiro."), "the same language, from another country")
        XCTAssertEqual(TitleOverview(language: "zh-CN", translations: all), TitleOverview(language: "zh-CN", text: "A keeper.", isEnglish: true), "not Traditional for Simplified")
        XCTAssertEqual(TitleOverview(language: "es-ES", translations: all), TitleOverview(language: "es-ES", text: "A keeper.", isEnglish: true), "an empty text is none")
        XCTAssertEqual(TitleOverview(language: "en-US", translations: all), TitleOverview(language: "en-US", text: "A keeper."), "English is an English viewer's own")
        XCTAssertEqual(TitleOverview(language: "fr-FR", translations: []), TitleOverview(language: "fr-FR", text: ""))
    }

    func testWhoseTextShows() {
        let own = TitleOverview(language: "fr-FR", text: "Un gardien.")
        let english = TitleOverview(language: "fr-FR", text: "A keeper.", isEnglish: true)
        XCTAssertEqual(ShownPlot(provider: "From the list", tmdb: own), ShownPlot(text: "Un gardien.", source: .tmdb))
        XCTAssertEqual(ShownPlot(provider: " From the list ", tmdb: english), ShownPlot(text: "From the list", source: .provider), "the provider's before TMDb's English one")
        XCTAssertEqual(ShownPlot(provider: "  ", tmdb: english), ShownPlot(text: "A keeper.", source: .tmdbEnglish))
        XCTAssertEqual(ShownPlot(provider: "From the list", tmdb: TitleOverview(language: "fr-FR", text: "")), ShownPlot(text: "From the list", source: .provider))
        XCTAssertNil(ShownPlot(provider: nil, tmdb: nil))
    }

    /// The text changes once at most, as the page opens; never while it is being read, never to nothing.
    func testATextBeingReadStays() {
        var now: TimeInterval = 0
        let provider = ShownPlot(text: "From the list", source: .provider)
        let tmdb = ShownPlot(text: "Un gardien.", source: .tmdb)
        let english = ShownPlot(text: "A keeper.", source: .tmdbEnglish)

        let quick = SteadyPlot { now }
        XCTAssertNil(quick.next(nil))
        now = 60
        XCTAssertEqual(quick.next(provider), "From the list", "the first text shows however late it comes")
        now += 0.5
        XCTAssertEqual(quick.next(tmdb), "Un gardien.")
        XCTAssertEqual(quick.next(provider), "Un gardien.", "never back")
        XCTAssertEqual(quick.next(nil), "Un gardien.")

        let slow = SteadyPlot { now }
        _ = slow.next(provider)
        now += SteadyPlot.changesFor
        XCTAssertEqual(slow.next(tmdb), "From the list", "read by now")
        slow.reset()
        XCTAssertEqual(slow.next(tmdb), "Un gardien.", "the next time, the best one at once")

        let twice = SteadyPlot { now }
        _ = twice.next(english)
        XCTAssertEqual(twice.next(provider), "From the list")
        XCTAssertEqual(twice.next(tmdb), "From the list", "one change, not two")
    }

    /// A title's details bring its overview in every language: no request more.
    func testTheOverviewComesWithTheTitle() async throws {
        let http = MockHTTPClient()
        http.routes["https://api.themoviedb.org/3/movie/5?"] = Data((
            #"{"id":5,"title":"Quiet Water","overview":"","translations":{"translations":["#
                + #"{"iso_639_1":"en","iso_3166_1":"US","data":{"overview":"A keeper."}},{"iso_639_1":"pt","iso_3166_1":"BR","data":{"overview":"Um faroleiro."}},"#
                + #"{"iso_639_1":"de"}]}}"#
        ).utf8)
        http.routes["https://api.themoviedb.org/3/movie/5/videos?"] = Data(#"{"results":[]}"#.utf8)
        let info = try await TMDbClient(credential: "KEY", http: http, language: "pt-BR").titleInfo(of: .movie, tmdbID: "5", title: "Quiet Water", year: 2021)
        XCTAssertEqual(info?.overview, TitleOverview(language: "pt-BR", text: "Um faroleiro."))
        XCTAssertEqual(http.requested.count, 2, "its details and its videos, as before")
    }

    /// Kept for one language and one TMDb title: another language, or the title matched to another one, has none.
    func testAKeptOverviewIsOfItsLanguageAndItsMatch() throws {
        try check(InMemoryMetadataStore())
        #if canImport(SQLite3) && canImport(Darwin)
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent("OndoOverviews-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: folder) }
        try check(SQLiteMetadataStore(directory: folder))
        #endif
    }

    private func check(_ store: any MetadataStoring) throws {
        let now = Date(timeIntervalSince1970: 1_800_000_000)
        func keys(_ id: String?) -> [String] { MetadataKey.all(.movie, tmdbID: id, name: "Quiet Water", year: 2021) }
        func kept(_ keys: [String], _ language: String = "fr-FR") -> TitleOverview? {
            KeptOverview.overview(keys, in: store.overviews(keys), language: language)
        }
        store.save([TitleMetadata(key: keys(nil)[0], kind: "movie", tmdbID: 5, fetchedAt: now)])
        XCTAssertNil(kept(keys(nil)), "never asked")
        let overview = TitleOverview(language: "fr-FR", text: "Un gardien.")
        store.saveOverview(overview, of: .movie, tmdbID: 5, at: now)
        XCTAssertEqual(kept(keys(nil)), overview)
        XCTAssertNil(kept(keys(nil), "es-ES"))
        XCTAssertEqual(kept(keys("5")), overview)
        XCTAssertNil(kept(keys("6")), "the provider now says it is another title")
        // In another language: in its place.
        let english = TitleOverview(language: "es-ES", text: "A keeper.", isEnglish: true)
        store.saveOverview(english, of: .movie, tmdbID: 5, at: now)
        XCTAssertEqual(kept(keys(nil), "es-ES"), english)
        XCTAssertNil(kept(keys(nil)))
        store.removeAll()
        XCTAssertNil(kept(keys(nil), "es-ES"))
    }
}
