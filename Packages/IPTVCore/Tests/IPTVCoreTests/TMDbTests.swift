import XCTest
@testable import IPTVCore

final class TMDbTests: XCTestCase {
    func testTrendingDecodingAndMatching() async throws {
        let http = MockHTTPClient()
        http.routes["https://api.themoviedb.org/3/trending/all/week?language=fr-FR&api_key=KEY"] = try Fixture.data("tmdb_trending.json")
        let items = try await TMDbClient(credential: " KEY ", http: http, language: "fr-FR").trending()
        XCTAssertEqual(items.count, 4, "people are filtered out")
        XCTAssertEqual(items[1].title, "Copper Valley")
        XCTAssertEqual(items[1].year, 2008)
        XCTAssertEqual(items[0].posterURL?.absoluteString, "https://image.tmdb.org/t/p/w342/poster-sandstorm.jpg")

        let url = URL(string: "http://x/1.mp4")!
        let movies = [
            Movie(id: "1", name: "FR - Sandstorm: Part Two [MULTI] 4K", categoryID: "c", streamURL: url, year: 2024),
            Movie(id: "2", name: "Lighthouse", categoryID: "c", streamURL: url, year: 1990),
            Movie(id: "3", name: "Paper Trail (1999)", categoryID: "c", streamURL: url),
        ]
        let series = [Series(id: "s", name: "Copper Valley (US)", categoryID: "c")]
        let matches = CatalogueMatcher.match(items, movies: movies, series: series)
        XCTAssertEqual(matches.map(\.id), ["m-1", "s-s", "m-3"], "Lighthouse rejected: year too far apart")

        let absurd = [Int.min, Int.max].map { (year: Int) in Movie(id: String(year), name: "Lighthouse", categoryID: "c", streamURL: url, year: year) }
        XCTAssertEqual(CatalogueMatcher.match(items, movies: absurd, series: []).map(\.id), [])
        XCTAssertTrue(CatalogueMatcher.closeYears(2008, 2009))
        // A provider's tag between bars is not the title.
        XCTAssertEqual(CatalogueMatcher.searchQuery("|FR-4K DV| MobLand (MULTi)"), "mobland")
        XCTAssertEqual(CatalogueMatcher.key("|FR-4K DV| MobLand"), CatalogueMatcher.key("MobLand"))
        // Bars set apart by spaces separate the parts of a name: the title between them stays.
        XCTAssertEqual(CatalogueMatcher.key("FR | Sandstorm | 4K"), "sandstorm")
        XCTAssertEqual(CatalogueMatcher.searchQuery("| FR | Sandstorm |MULTI|"), "sandstorm")
        XCTAssertFalse(CatalogueMatcher.closeYears(Int.min, 2008))
        XCTAssertFalse(CatalogueMatcher.closeYears(Int.max, Int.min))
    }

    func testBearerTokenUsesHeader() async throws {
        let http = MockHTTPClient()
        let token = String(repeating: "a", count: 120)
        http.routes["https://api.themoviedb.org/3/trending/all/week?language=en-US"] = Data(#"{"results":[]}"#.utf8)
        let items = try await TMDbClient(credential: token, http: http).trending()
        XCTAssertTrue(items.isEmpty)
        let request = try XCTUnwrap(http.sent.first)
        XCTAssertEqual(request.headers["Authorization"], "Bearer \(token)")
        XCTAssertEqual(request.url.query, "language=en-US", "a token never goes into the address")
    }

    /// A page whose provider gave no backdrop that loads: TMDb's, by id first, else by title and year.
    func testABackdropIsFoundByIDOrByTitle() async throws {
        let http = MockHTTPClient()
        http.routes["https://api.themoviedb.org/3/movie/910001?language=en-US&api_key=KEY"] =
            Data(#"{"id":910001,"title":"Lighthouse","backdrop_path":"/lighthouse-wide.jpg"}"#.utf8)
        http.routes["https://api.themoviedb.org/3/search/movie?query=sandstorm&language=en-US&api_key=KEY"] =
            Data((#"{"results":[{"id":1,"title":"Sandstorm Rising","backdrop_path":"/rising.jpg","release_date":"2021-01-01"},"#
                  + #"{"id":2,"title":"Sandstorm","backdrop_path":"/old.jpg","release_date":"1988-05-01"},"#
                  + #"{"id":3,"title":"Sandstorm","backdrop_path":"/sandstorm.jpg","release_date":"2021-03-01"}]}"#).utf8)
        http.routes["https://api.themoviedb.org/3/search/tv?query=copper%20valley&language=en-US&api_key=KEY"] =
            Data(#"{"results":[{"id":7,"name":"Copper Valley","backdrop_path":null}]}"#.utf8)
        let client = TMDbClient(credential: "KEY", http: http)

        let byID = try await client.backdropURL(of: .movie, tmdbID: "910001", title: "Lighthouse", year: 2010)
        XCTAssertEqual(byID?.absoluteString, "https://image.tmdb.org/t/p/w1280/lighthouse-wide.jpg")
        let byTitle = try await client.backdropURL(of: .movie, tmdbID: nil, title: "FR - Sandstorm (2020) [4K]", year: 2020)
        XCTAssertEqual(byTitle?.absoluteString, "https://image.tmdb.org/t/p/w1280/sandstorm.jpg", "same title, a year apart at most")
        let none = try await client.backdropURL(of: .series, tmdbID: nil, title: "Copper Valley", year: nil)
        XCTAssertNil(none, "TMDb has no backdrop either")
    }

    /// A key is checked with TMDb before it is saved: accepted, refused, or TMDb out of reach.
    func testAKeyIsCheckedBeforeItIsSaved() async throws {
        let http = MockHTTPClient()
        http.routes["https://api.themoviedb.org/3/authentication?language=en-US&api_key=GOOD"] =
            Data(#"{"success":true,"status_code":1,"status_message":"Success."}"#.utf8)
        let accepted = try await TMDbClient(credential: "GOOD", http: http).isAccepted()
        XCTAssertTrue(accepted)
        // TMDb answers 401 to a key it does not know.
        http.failures["https://api.themoviedb.org/3/authentication?language=en-US&api_key=BAD"] = [HTTPClientError.badStatus(401)]
        let refused = try await TMDbClient(credential: "BAD", http: http).isAccepted()
        XCTAssertFalse(refused)
        http.failures["https://api.themoviedb.org/3/authentication?language=en-US&api_key=OFFLINE"] = [URLError(.notConnectedToInternet)]
        do {
            _ = try await TMDbClient(credential: "OFFLINE", http: http).isAccepted()
            XCTFail("an unreachable TMDb is not a refusal")
        } catch {
            XCTAssertEqual((error as? URLError)?.code, .notConnectedToInternet)
        }
    }

    /// Only TMDb's own answer accepts a key: a page that is not it (a proxy's, a network's sign-in page) checks nothing,
    /// and the key is not saved as accepted.
    func testAnAnswerThatIsNotTMDbsAcceptsNoKey() async throws {
        let http = MockHTTPClient()
        for (key, body) in [("PAGE", "<html><body>Sign in to the network</body></html>"), ("EMPTY", "{}")] {
            http.routes["https://api.themoviedb.org/3/authentication?language=en-US&api_key=\(key)"] = Data(body.utf8)
            do {
                let accepted = try await TMDbClient(credential: key, http: http).isAccepted()
                XCTFail("\(body) is not TMDb's answer, yet the key was \(accepted ? "accepted" : "refused")")
            } catch {}
        }
        // TMDb's own answer refusing a key without a 401 still refuses it.
        http.routes["https://api.themoviedb.org/3/authentication?language=en-US&api_key=NO"] =
            Data(#"{"success":false,"status_code":7,"status_message":"Invalid API key."}"#.utf8)
        let refused = try await TMDbClient(credential: "NO", http: http).isAccepted()
        XCTAssertFalse(refused)
    }

    /// Search finds actors and directors by any word of their name, the ones named most often first.
    func testPeopleAreFoundByName() {
        let index = PeopleIndex(fields: ["Ada Vance, Tom Reyes", "Ada Vance (voice)", "Lena Moss", nil, "Éva Adams, Tomás Ruiz"])
        XCTAssertEqual(index.names(matching: "ada"), ["Ada Vance", "Éva Adams"], "names starting with the query first")
        XCTAssertEqual(index.names(matching: "TOMAS"), ["Tomás Ruiz"], "accents and case ignored")
        XCTAssertEqual(index.names(matching: "vance ad"), ["Ada Vance"], "every word, in any order")
        XCTAssertEqual(index.names(matching: "to"), [], "three letters at least")
        XCTAssertEqual(index.names(matching: "eva"), ["Éva Adams"])
    }

    /// TMDb's people for a search, the most popular first.
    func testPeopleAreSearchedOnTMDb() async throws {
        let http = MockHTTPClient()
        http.routes["https://api.themoviedb.org/3/search/person?query=ada&language=en-US&api_key=KEY"] =
            Data(#"{"results":[{"id":1,"name":"Ada Lowe","popularity":2.5},{"id":2,"name":"Ada Vance","popularity":9.1}]}"#.utf8)
        let people = try await TMDbClient(credential: "KEY", http: http).people(matching: " ada ")
        XCTAssertEqual(people.map(\.name), ["Ada Vance", "Ada Lowe"])
    }

    /// Tapping a name in a movie's details: the person's credits, then what of it the catalogue has.
    func testAPersonsCreditsAreFoundInTheCatalogue() async throws {
        let http = MockHTTPClient()
        http.routes["https://api.themoviedb.org/3/search/person?query=Ada%20Vance&language=en-US&api_key=KEY"] = try Fixture.data("tmdb_person_search.json")
        http.routes["https://api.themoviedb.org/3/person/902/combined_credits?language=en-US&api_key=KEY"] = try Fixture.data("tmdb_person_credits.json")
        let client = TMDbClient(credential: "KEY", http: http)

        let found = try await client.person(named: " Ada Vance ")
        let person = try XCTUnwrap(found)
        XCTAssertEqual(person.id, 902, "the most popular person of that name")
        XCTAssertEqual(person.profileURL?.absoluteString, "https://image.tmdb.org/t/p/w185/ada-vance.jpg")

        let credits = try await client.credits(ofPerson: person.id)
        XCTAssertEqual(credits.map(\.title), ["Sandstorm: Part Two", "Lighthouse", "Copper Valley", "Paper Trail", "Unreleased Story"],
                       "cast and crew, each once, newest first, undated last")

        let url = URL(string: "http://x/1.mp4")!
        let movies = [
            Movie(id: "1", name: "FR - Sandstorm: Part Two [MULTI] 4K", categoryID: "c", streamURL: url, year: 2024),
            Movie(id: "2", name: "Paper Trail (1999)", categoryID: "c", streamURL: url),
            Movie(id: "3", name: "Another Film", categoryID: "c", streamURL: url, year: 2015),
        ]
        let series = [Series(id: "s", name: "Copper Valley (US)", categoryID: "c")]
        let matches = CatalogueMatcher.match(credits, movies: movies, series: series)
        XCTAssertEqual(matches.map(\.id), ["m-1", "s-s", "m-2"])
    }

    func testNobodyIsSearchedForAnEmptyName() async throws {
        let http = MockHTTPClient()
        let person = try await TMDbClient(credential: "KEY", http: http).person(named: "  ")
        XCTAssertNil(person)
        XCTAssertTrue(http.sent.isEmpty)
    }

    /// The date the carousel counts a release from comes with the same call: a movie's release; a series' latest episode
    /// (a 2014 series with a new season this week is new), else its latest season, else its first air date.
    func testTheReleaseDateComesWithTheTitle() async throws {
        let http = MockHTTPClient()
        func route(_ kind: String, _ id: Int, _ body: String) {
            http.routes["https://api.themoviedb.org/3/\(kind)/\(id)?"] = Data(body.utf8)
            http.routes["https://api.themoviedb.org/3/\(kind)/\(id)/videos?"] = Data(#"{"results":[]}"#.utf8)
        }
        route("movie", 1, #"{"id":1,"title":"Harbor","release_date":"2026-11-02"}"#)
        route("movie", 2, #"{"id":2,"title":"Dock","release_date":""}"#)
        route("tv", 3, #"{"id":3,"name":"Old Harbor","first_air_date":"2014-03-01","last_air_date":"2026-11-01","last_episode_to_air":{"air_date":"2026-11-03"},"seasons":[{"air_date":"2014-03-01"},{"air_date":"2026-10-27"},{"air_date":"2027-02-01"}]}"#)
        route("tv", 4, #"{"id":4,"name":"Port","first_air_date":"2014-03-01","seasons":[{"air_date":"2014-03-01"},{"air_date":"2016-05-01"}]}"#)
        route("tv", 5, #"{"id":5,"name":"Pilot","first_air_date":"2026-11-04"}"#)
        route("tv", 6, #"{"id":6,"name":"Rumour","first_air_date":"2026"}"#)
        let client = TMDbClient(credential: "KEY", http: http)
        func date(_ type: ContentType, _ id: Int) async throws -> String? {
            try await client.titleInfo(of: type, tmdbID: String(id), title: "x", year: nil)?.releaseDate
        }
        let movie = try await date(.movie, 1)
        XCTAssertEqual(movie, "2026-11-02")
        let none = try await date(.movie, 2)
        XCTAssertNil(none)
        let latest = try await date(.series, 3)
        XCTAssertEqual(latest, "2026-11-03", "the latest episode, not an announced season")
        let season = try await date(.series, 4)
        XCTAssertEqual(season, "2016-05-01", "the latest season")
        let pilot = try await date(.series, 5)
        XCTAssertEqual(pilot, "2026-11-04", "a brand-new series: its first air date")
        let rumour = try await date(.series, 6)
        XCTAssertNil(rumour, "a year alone is not a date")
        // Kept with the title: empty when TMDb gives none.
        let kept = TitleMetadata(key: "movie:dock:", kind: "movie", info: TMDbTitleInfo(tmdbID: 2), fetchedAt: Date())
        XCTAssertEqual(kept.releaseDate, "")
        XCTAssertNil(TitleMetadata(key: "movie:x:", kind: "movie", info: nil, fetchedAt: Date()).releaseDate)
    }

    /// A title's backdrop, votes, trailer and credits on TMDb: by id or by title and year, never another title's.
    func testATitlesInfoIsFoundByIDOrByTitle() async throws {
        let http = MockHTTPClient()
        http.routes["https://api.themoviedb.org/3/movie/910001?"] = Data((
            #"{"id":910001,"title":"Lighthouse","backdrop_path":"/lighthouse-wide.jpg","vote_average":7.1,"vote_count":12345,"#
                + #""credits":{"cast":[{"id":2,"name":"Tom Ellery","order":1},{"id":1,"name":"Ada Vance","profile_path":"/ada.jpg","order":0},"#
                + #"{"id":1,"name":"Ada Vance","order":5}],"crew":[{"id":3,"name":"Mira Holt","job":"Director"},{"id":4,"name":"Sam Reed","job":"Writer"}]}}"#
        ).utf8)
        http.routes["https://api.themoviedb.org/3/movie/910001/videos?"] = Data((
            #"{"id":910001,"results":["#
                + #"{"key":"teaserFR001","site":"YouTube","type":"Teaser","official":true,"iso_639_1":"fr"},"#
                + #"{"key":"trailerEN01","site":"YouTube","type":"Trailer","official":true,"iso_639_1":"en"},"#
                + #"{"key":"trailerFR01","site":"YouTube","type":"Trailer","official":false,"iso_639_1":"fr"},"#
                + #"{"key":"vimeo123456","site":"Vimeo","type":"Trailer","official":true,"iso_639_1":"fr"},"#
                + #"{"key":"clipFR00001","site":"YouTube","type":"Clip","official":true,"iso_639_1":"fr"}]}"#
        ).utf8)
        http.routes["https://api.themoviedb.org/3/search/tv?"] =
            Data(#"{"results":[{"id":7,"name":"Copper Valley","first_air_date":"2008-01-20","backdrop_path":"/copper.jpg"}]}"#.utf8)
        http.routes["https://api.themoviedb.org/3/tv/7?"] =
            Data(#"{"id":7,"name":"Copper Valley","vote_average":8.0,"created_by":[{"id":5,"name":"Lena Ward"}],"credits":{"cast":[],"crew":[]}}"#.utf8)
        http.routes["https://api.themoviedb.org/3/tv/7/videos?"] =
            Data(#"{"id":7,"results":[{"key":"teaserEN001","site":"YouTube","type":"Teaser","official":true,"iso_639_1":"en"}]}"#.utf8)
        http.routes["https://api.themoviedb.org/3/search/movie?"] =
            Data(#"{"results":[{"id":9,"title":"Paper Trail","release_date":"1960-01-01"}]}"#.utf8)
        let client = TMDbClient(credential: "KEY", http: http, language: "fr-FR")

        let foundByID = try await client.titleInfo(of: .movie, tmdbID: "910001", title: "Lighthouse", year: 2010)
        let byID = try XCTUnwrap(foundByID)
        XCTAssertEqual(byID.tmdbID, 910001)
        XCTAssertEqual(byID.backdropURL?.absoluteString, "https://image.tmdb.org/t/p/w1280/lighthouse-wide.jpg")
        XCTAssertEqual(byID.voteAverage, 7.1)
        XCTAssertEqual(byID.voteCount, 12_345)
        XCTAssertEqual(byID.trailerKey, "trailerFR01", "a trailer in the viewer's language first")
        XCTAssertEqual(byID.directors.map(\.name), ["Mira Holt"])
        XCTAssertEqual(byID.cast.map(\.name), ["Ada Vance", "Tom Ellery"], "in billing order, each once")
        XCTAssertEqual(byID.cast.first?.profileURL?.absoluteString, "https://image.tmdb.org/t/p/w185/ada.jpg")
        let videos = try XCTUnwrap(http.sent.first { $0.url.path.hasSuffix("/videos") })
        let languages = URLComponents(url: videos.url, resolvingAgainstBaseURL: false)?.queryItems?.first { $0.name == "include_video_language" }
        XCTAssertEqual(languages?.value, "fr,en,null", "the viewer's language, English, or none")

        let foundSeries = try await client.titleInfo(of: .series, tmdbID: nil, title: "FR - Copper Valley (US)", year: 2008)
        let series = try XCTUnwrap(foundSeries)
        XCTAssertEqual(series.tmdbID, 7)
        XCTAssertEqual(series.trailerKey, "teaserEN001", "a teaser when there is no trailer")
        XCTAssertEqual(series.directors.map(\.name), ["Lena Ward"], "a series' creators")
        XCTAssertNil(series.voteCount)

        let sent = http.sent.count
        let other = try await client.titleInfo(of: .movie, tmdbID: nil, title: "Paper Trail", year: 1999)
        XCTAssertNil(other, "another Paper Trail's details are not this one's")
        XCTAssertEqual(http.sent.count, sent + 1, "only the search")
        let nameless = try await client.titleInfo(of: .movie, tmdbID: nil, title: "", year: nil)
        XCTAssertNil(nameless)

        // An id TMDb does not know: by title.
        http.routes["https://api.themoviedb.org/3/movie/9?"] = Data(#"{"id":9,"title":"Paper Trail","credits":{}}"#.utf8)
        http.routes["https://api.themoviedb.org/3/movie/9/videos?"] = Data(#"{"id":9,"results":[]}"#.utf8)
        let byTitle = try await client.titleInfo(of: .movie, tmdbID: "123456", title: "Paper Trail", year: 1961)
        XCTAssertEqual(byTitle?.tmdbID, 9)
        XCTAssertNil(byTitle?.trailerKey)

        // TMDb out of reach: an error, not "no such title" (nothing is kept).
        http.failures["https://api.themoviedb.org/3/movie/910001?append_to_response=credits,translations&language=fr-FR&api_key=KEY"] =
            [URLError(.notConnectedToInternet)]
        do {
            _ = try await client.titleInfo(of: .movie, tmdbID: "910001", title: "Lighthouse", year: 2010)
            XCTFail("an unreachable TMDb is not a missing title")
        } catch {
            XCTAssertEqual((error as? URLError)?.code, .notConnectedToInternet)
        }
    }

    /// A subtitle tag before a bar ("STFR| ") is the provider's, not the title's: the film is searched and matched
    /// without it, so its page gets TMDb's cast with their photos.
    func testASubtitleTagBeforeABarIsNotSearched() async throws {
        let http = MockHTTPClient()
        http.routes["https://api.themoviedb.org/3/search/movie?"] =
            Data(#"{"results":[{"id":31,"title":"The Gardener","release_date":"2026-02-01"}]}"#.utf8)
        http.routes["https://api.themoviedb.org/3/movie/31?"] =
            Data(#"{"id":31,"title":"The Gardener","credits":{"cast":[{"id":41,"name":"Nora Quill","profile_path":"/nora.jpg"}],"crew":[]}}"#.utf8)
        http.routes["https://api.themoviedb.org/3/movie/31/videos?"] = Data(#"{"id":31,"results":[]}"#.utf8)
        let client = TMDbClient(credential: "KEY", http: http, language: "en-US")
        let found = try await client.titleInfo(of: .movie, tmdbID: nil, title: "STFR| The Gardener", year: 2026)
        let info = try XCTUnwrap(found, "the film is found without its tag")
        XCTAssertEqual(info.cast.first?.profileURL?.absoluteString, "https://image.tmdb.org/t/p/w185/nora.jpg")
        let search = try XCTUnwrap(http.sent.first { $0.url.path.hasSuffix("/search/movie") })
        let query = URLComponents(url: search.url, resolvingAgainstBaseURL: false)?.queryItems?.first { $0.name == "query" }
        XCTAssertEqual(query?.value, "the gardener")
        for title in ["STFR| The Gardener", "ST FR - The Gardener", "VOSTFR | The Gardener", "[SUBFR] The Gardener", "FR SUB | The Gardener", "The Gardener VOSTFR"] {
            XCTAssertEqual(CatalogueMatcher.key(title), "thegardener", title)
        }
    }

    func testTheTrailerIsOnYouTubeATrailerBeforeATeaserInTheViewersLanguage() {
        let videos = [
            TMDbVideo(key: "teaserDE001", site: "YouTube", type: "Teaser", official: true, language: "de"),
            TMDbVideo(key: "trailerES01", site: "YouTube", type: "Trailer", official: false, language: "es"),
            TMDbVideo(key: "trailerES02", site: "YouTube", type: "Trailer", official: true, language: "es"),
            TMDbVideo(key: "trailerEN01", site: "YouTube", type: "Trailer", official: true, language: "en"),
            TMDbVideo(key: "featurette1", site: "YouTube", type: "Featurette", official: true, language: "fr"),
            TMDbVideo(key: "not-a-key", site: "YouTube", type: "Trailer", official: true, language: "fr"),
        ]
        XCTAssertEqual(TMDbVideo.best(videos, language: "es")?.key, "trailerES02", "the official one first")
        XCTAssertEqual(TMDbVideo.best(videos, language: "FR")?.key, "trailerEN01", "English before the others")
        XCTAssertEqual(TMDbVideo.best(Array(videos.prefix(1)), language: "fr")?.key, "teaserDE001", "a teaser rather than nothing")
        XCTAssertNil(TMDbVideo.best([TMDbVideo(key: "vimeo123456", site: "Vimeo", type: "Trailer")], language: "en"))
        XCTAssertNil(TMDbVideo.best([], language: "en"))
    }
}

final class PeopleTests: XCTestCase {
    func testNamesAreSplitCleanedAndKeptOnce() {
        XCTAssertEqual(People.names(in: "Ada Vance, Tom Reyes (voice), Lena Moss / Ada Vance; Jo Park..."),
                       ["Ada Vance", "Tom Reyes", "Lena Moss", "Jo Park"])
        XCTAssertEqual(People.names(in: "N/A"), [])
        XCTAssertEqual(People.names(in: nil), [])
    }

    func testAFieldNamesAPersonWhateverTheAccents() {
        XCTAssertTrue(People.field("Lena Moss, Élodie Marçeau", names: "elodie marceau"))
        XCTAssertFalse(People.field("Lena Mossberg", names: "Lena Moss"))
    }
    /// Titles with the sound's words and how they show; the same cases as Android's `TmdbTest.SOUND_TITLES`. A sound
    /// word alone, or a layout alone, is a word of the title.
    static let soundTitles: [(String, String)] = [
        ("Sand Harbor DTS 5.1", "Sand Harbor"),
        ("Sand Harbor DD+ 5.1", "Sand Harbor"),
        ("Sand Harbor 4K Atmos 7.1", "Sand Harbor"),
        ("Sand Harbor (TrueHD Atmos) (2026)", "Sand Harbor"),
        ("Sand Harbor - Atmos", "Sand Harbor"),
        ("Sand Harbor [DTS 5.1]", "Sand Harbor"),
        ("DTS 5.1 Sand Harbor", "Sand Harbor"),
        ("Into the Atmos", "Into the Atmos"),
        ("Atmos Rising", "Atmos Rising"),
        ("Atmos", "Atmos"),
        ("DTS", "DTS"),
        ("Studio 5.1", "Studio 5.1"),
        ("Sand Harbor (5.1)", "Sand Harbor (5.1)"),
        ("Sand Harbor Dts 5.1", "Sand Harbor Dts 5.1"),
        ("Dune: Atmos", "Dune: Atmos"),
    ]

    /// The same cases as Android's `TmdbTest.aProvidersTitleWithoutItsTags`.
    func testAProvidersTitleWithoutItsTags() {
        XCTAssertEqual(CatalogueMatcher.displayTitle("|FR| Le Transport"), "Le Transport")
        XCTAssertEqual(CatalogueMatcher.displayTitle("[FR] Le Transport"), "Le Transport")
        XCTAssertEqual(CatalogueMatcher.displayTitle("FR - Le Transport"), "Le Transport")
        XCTAssertEqual(CatalogueMatcher.displayTitle("FR: Le Transport"), "Le Transport")
        XCTAssertEqual(CatalogueMatcher.displayTitle("Le Transport VFF"), "Le Transport")
        XCTAssertEqual(CatalogueMatcher.displayTitle("Le Transport MULTI 4K"), "Le Transport")
        XCTAssertEqual(CatalogueMatcher.displayTitle("Le Transport (MULTI) (2021)"), "Le Transport")
        XCTAssertEqual(CatalogueMatcher.displayTitle("|FR-4K DV| Le Transport [VOSTFR]"), "Le Transport")
        XCTAssertEqual(CatalogueMatcher.displayTitle("MobLand |MULTI|"), "MobLand")
        // The sound's tags, two together, in brackets or after a separator: a "5.1" left in made another film.
        for (title, shown) in Self.soundTitles {
            XCTAssertEqual(CatalogueMatcher.displayTitle(title), shown, title)
        }
        XCTAssertEqual(CatalogueMatcher.key("Sand Harbor"), CatalogueMatcher.key("Sand Harbor DTS 5.1"))
        // A one-word title of a sound word groups, and is no tag where versions are told apart.
        for title in ["Atmos", "DTS", "Into the Atmos"] {
            XCTAssertTrue(FilmVersions.groupable(FilmVersions.titleKey(title)), title)
        }
        XCTAssertFalse(CatalogueMatcher.isTagWord("atmos"))
        // Subtitle tags, before a bar, a dash or in brackets, in one word or two.
        for tag in ["STFR| ", "STFR | ", "ST FR - ", "VOSTFR| ", "SUBFR - ", "FR SUB | ", "VOST - ", "[STFR] ", "[ST FR] "] {
            XCTAssertEqual(CatalogueMatcher.displayTitle(tag + "Le Transport"), "Le Transport", tag)
        }
        XCTAssertEqual(CatalogueMatcher.displayTitle("Le Transport STFR"), "Le Transport")
        XCTAssertEqual(CatalogueMatcher.displayTitle("St. Elmo's Fire"), "St. Elmo's Fire")
        XCTAssertEqual(CatalogueMatcher.displayTitle("Sub Rosa - The Return"), "Sub Rosa - The Return")
        // The film's own words stay.
        XCTAssertEqual(CatalogueMatcher.displayTitle("Spider-Man: No Way Home"), "Spider-Man: No Way Home")
        XCTAssertEqual(CatalogueMatcher.displayTitle("De Gaulle"), "De Gaulle")
        XCTAssertEqual(CatalogueMatcher.displayTitle("Up"), "Up")
        XCTAssertEqual(CatalogueMatcher.displayTitle("Star Runner 2049"), "Star Runner 2049")
        XCTAssertEqual(CatalogueMatcher.displayTitle("Vost"), "Vost")
        // Tags that are words too stay words unless in capitals.
        XCTAssertEqual(CatalogueMatcher.displayTitle("French Kiss"), "French Kiss")
        XCTAssertEqual(CatalogueMatcher.displayTitle("Johnny English"), "Johnny English")
        XCTAssertEqual(CatalogueMatcher.displayTitle("Le Transport FRENCH"), "Le Transport")
        // Nothing left: the title as it is.
        XCTAssertEqual(CatalogueMatcher.displayTitle("[MULTI]"), "[MULTI]")
    }
}
