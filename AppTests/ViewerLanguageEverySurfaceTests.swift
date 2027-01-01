import XCTest
import IPTVCore
@testable import Ondo

/// A film and a series listed in German first, then in French: whatever picks a version by itself picks a French one for a
/// French viewer (the profile's language). One test lists every such place, and `choosers` every file that asks for one: a
/// new one is added to both. Each picked the German one. Android has the same test (`ViewerLanguageEverySurfaceTest`).
@MainActor
final class ViewerLanguageEverySurfaceTests: XCTestCase {
    private var root: URL!

    nonisolated private static let catalogue = """
    #EXTM3U
    #EXTINF:6000 group-title="Filme",DE - Copper Valley 720p (2024)
    http://127.0.0.1:9/de.mkv
    #EXTINF:6000 group-title="Films",FR - Copper Valley 1080p (2024)
    http://127.0.0.1:9/fr.mkv
    #EXTINF:6000 group-title="Films",FR - Copper Valley 4K DV (2024)
    http://127.0.0.1:9/fr-dv.mkv
    #EXTINF:2700 group-title="Serien",DE - Sand Harbor 1080p S01E01
    http://127.0.0.1:9/de-101.mkv
    #EXTINF:2700 group-title="Serien",DE - Sand Harbor 1080p S01E02
    http://127.0.0.1:9/de-102.mkv
    #EXTINF:2700 group-title="Series",FR - Sand Harbor S01E01
    http://127.0.0.1:9/fr-101.mkv
    #EXTINF:2700 group-title="Series",FR - Sand Harbor S01E02
    http://127.0.0.1:9/fr-102.mkv
    #EXTINF:6000 group-title="Films",Quiet Lantern VFF (2023)
    http://127.0.0.1:9/dub.mkv
    #EXTINF:6000 group-title="Films",Quiet Lantern VOSTFR (2023)
    http://127.0.0.1:9/subtitled.mkv
    #EXTINF:2700 group-title="Series",Glass Meadow VFF S01E01
    http://127.0.0.1:9/dub-101.mkv
    #EXTINF:2700 group-title="Series",Glass Meadow VOSTFR S01E01
    http://127.0.0.1:9/subtitled-101.mkv
    """

    override func setUp() async throws {
        root = FileManager.default.temporaryDirectory.appendingPathComponent("OndoViewerLanguage-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
    }

    override func tearDown() async throws {
        try? FileManager.default.removeItem(at: root)
    }

    private func model(language: String? = "fr") async throws -> AppModel {
        let file = root.appendingPathComponent("list.m3u")
        try Data(Self.catalogue.utf8).write(to: file)
        let model = AppModel(storageRoot: root, secrets: InMemorySecretStore(), reminderScheduler: InMemoryReminderScheduler())
        await model.bootstrap()
        try await model.addPlaylist(Playlist(name: "Test", source: .remote(file), autoRefreshHours: 0))
        XCTAssertEqual(model.content.movies.count, 5)
        XCTAssertEqual(model.content.series.count, 4)
        if let language { model.updateSettings { $0.preferredAudioLanguage = language } }
        return model
    }

    /// What each place plays, shows or keeps, by the address of its stream.
    private func picked(_ model: AppModel) async throws -> [String: String] {
        let film = model.content.movies[0]
        let series = model.content.series[0]
        func address(_ movie: Movie) -> String { movie.streamURL.lastPathComponent }
        func firstEpisode(_ show: Series) -> String { show.episodes.first?.streamURL.lastPathComponent ?? show.name }
        var picks: [String: String] = [:]
        picks["a film's page, its card and the carousel's progress"] = address(model.defaultVersion(of: film))
        picks["a film's page opened from a French version's card"] = address(model.defaultVersion(of: model.content.movies[2]))
        picks["a series' page"] = firstEpisode(model.defaultVersion(of: series))
        let item = try XCTUnwrap(model.playbackItem(for: film))
        if case .film(_, let versions, _, _, let first, _, _)? = model.titleDataInput(for: item)?.title,
           let version = versions.first(where: { $0.id == first }) {
            picks["a film's title data"] = address(version)
        }
        await model.playShowcase(.movie(film))
        let filmSession = try await playing(.movie, in: model)
        picks["a film's card, the carousel: Play"] = filmSession.current?.streamURL.lastPathComponent
        model.endSession(filmSession)
        await model.playShowcase(.series(series))
        let session = try await playing(.series, in: model)
        picks["a series' card, the carousel: Play"] = session.current?.streamURL.lastPathComponent
        if session.hasNext { picks["the next episode"] = session.queue[session.index + 1].streamURL.lastPathComponent }
        model.endSession(session)
        model.toggleFavoriteFilm(film)
        if let kept = model.content.movies.first(where: { model.isFavorite(.movie, id: $0.id) }) { picks["My List: the film added"] = address(kept) }
        model.toggleFavoriteSeries(series)
        if let kept = model.content.series.first(where: { model.isFavorite(.series, id: $0.id) }) { picks["My List: the series added"] = firstEpisode(kept) }
        return picks
    }

    private func playing(_ type: ContentType, in model: AppModel) async throws -> PlaybackSession {
        for _ in 0..<200 {
            if let session = model.playbackRequest, session.current?.reference.type == type { return session }
            try await Task.sleep(for: .milliseconds(10))
        }
        XCTFail("nothing plays")
        throw CancellationError()
    }

    func testEveryPlaceThatPicksAVersionPicksTheProfilesLanguage() async throws {
        let picks = try await picked(model())
        XCTAssertEqual(picks.count, 9)
        XCTAssertEqual(picks.filter { !$0.value.hasPrefix("fr") }, [:], "not the French version")
    }

    func testAChoiceOfTheViewerStaysFirst() async throws {
        let model = try await model()
        let german = model.content.movies[0]
        model.rememberVersion(german)
        XCTAssertEqual(model.defaultVersion(of: german), german)
        let series = model.content.series[0]
        model.rememberVersion(series)
        XCTAssertEqual(model.defaultVersion(of: series), series)
    }

    /// What the cards and the pages of the film and the series at these places play.
    private func plays(_ model: AppModel, film: Int = 0, series: Int = 0) -> [String?] {
        [model.defaultVersion(of: model.content.movies[film]).streamURL.lastPathComponent,
         model.defaultVersion(of: model.content.series[series]).episodes.first?.streamURL.lastPathComponent]
    }

    /// Each profile has its languages: the same film and series play another version once another profile opens, or sets
    /// its language.
    func testEachProfilesLanguagesChooseAtOnce() async throws {
        let model = try await model(language: nil)
        let main = model.activeProfile
        model.setTrackDefaults(TrackDefaults(audio: "fr"))
        XCTAssertEqual(plays(model)[1], "fr-101.mkv")
        XCTAssertNotEqual(plays(model)[0], "de.mkv")
        let second = model.addProfile(name: "Second", colorIndex: 1, symbol: "star.fill", isKids: false, pin: nil)
        model.switchProfile(to: second)
        model.setTrackDefaults(TrackDefaults(audio: "de"))
        XCTAssertEqual(plays(model), ["de.mkv", "de-101.mkv"])
        model.setTrackDefaults(TrackDefaults(audio: "fr"))
        XCTAssertEqual(plays(model)[1], "fr-101.mkv", "the setting changed")
        model.setTrackDefaults(TrackDefaults(audio: "de"))
        model.switchProfile(to: main)
        XCTAssertEqual(plays(model)[1], "fr-101.mkv", "the first profile keeps its own")
        XCTAssertNotEqual(plays(model)[0], "de.mkv")
    }

    /// English sound with French subtitles: the subtitled original, not the French dub; subtitles off: nothing is in
    /// English, no error.
    func testAnotherSoundThanTheSubtitlesPlaysTheSubtitledOriginal() async throws {
        let model = try await model(language: nil)
        model.setTrackDefaults(TrackDefaults(audio: "fr"))
        XCTAssertEqual(plays(model, film: 3, series: 2), ["dub.mkv", "dub-101.mkv"])
        model.setTrackDefaults(TrackDefaults(audio: "en", subtitles: "fr"))
        XCTAssertEqual(plays(model, film: 3, series: 2), ["subtitled.mkv", "subtitled-101.mkv"])
        model.setTrackDefaults(TrackDefaults(audio: "en"))
        XCTAssertEqual(plays(model, film: 3, series: 2), ["subtitled.mkv", "subtitled-101.mkv"], "still the original before a dub")
        // Automatic: the device's language.
        model.setTrackDefaults(TrackDefaults())
        XCTAssertEqual(model.viewerLanguage(.movie, versions: [])?.audio, TrackMemory.language(Locale.preferredLanguages.first))
    }

    /// The sound picked in the player for this film and this series goes before the profile's, for them only.
    func testWhatATitleRemembersGoesBeforeTheProfile() async throws {
        let model = try await model()
        let film = try XCTUnwrap(model.playbackItem(for: model.content.movies[1]))
        let show = model.content.series[1]
        let episode = try XCTUnwrap(model.downloadItem(for: show.episodes[0], in: show))
        // Chosen while the French version played: its other versions take the choice.
        model.rememberTracks(for: film, audio: TrackPick(language: "de"))
        model.rememberTracks(for: episode, audio: TrackPick(language: "de"))
        XCTAssertEqual(plays(model), ["de.mkv", "de-101.mkv"])
        XCTAssertEqual(plays(model, film: 3, series: 2), ["dub.mkv", "dub-101.mkv"], "another title")
    }

    /// 4K by the display's own size (a 4K or 5K display of a Mac), never on an iPhone or iPad.
    func testTheScreensSizeSaysWhetherItIs4K() {
        func support(_ width: Int, _ height: Int, hdr: Bool = false) -> PictureSupport {
            AppModel.support(of: TitleData.Screen(width: width, height: height, hdr10: hdr, dolbyVision: hdr))
        }
        XCTAssertEqual(support(3_840, 2_160), PictureSupport(uhd: true))
        XCTAssertEqual(support(1_920, 1_080), PictureSupport())
        XCTAssertEqual(support(2_796, 1_290, hdr: true), PictureSupport(hdr: true, dolbyVision: true))
    }

    /// The film's page tells of it in the viewer's language, whichever card opened it: name, poster and description; what
    /// the French copy lacks, but for its texts, comes from the one opened.
    func testAFilmsPageTellsOfTheVersionInTheViewersLanguage() async throws {
        let model = try await model()
        let movies = Array(model.content.movies.prefix(3))
        XCTAssertEqual(model.toldMovie(of: movies[0], among: movies), movies[1])
        XCTAssertEqual(model.toldMovie(of: movies[2], among: movies), movies[2], "already in French")
        let own = MediaDetails(title: "Kupfertal", plot: "Ein Tal.", director: "Example Director", genre: "Krimi")
        let told = MediaDetails(title: "La Vallée", plot: "Une vallée.")
        let shown = AppModel.toldDetails(own: own, told: told)
        XCTAssertEqual(shown?.plot, "Une vallée.")
        XCTAssertEqual(shown?.director, "Example Director")
        XCTAssertNil(shown?.genre)
        XCTAssertNil(AppModel.toldDetails(own: own, told: nil)?.plot, "never the German text first, then the French one")
        // The version that tells of it changes while the page is open (a sound chosen in the player): never the other one's.
        func page(_ version: Movie, _ loaded: AppModel.ToldDetails?) -> MediaDetails? {
            AppModel.shownDetails(of: movies[0], own: own, told: version, loaded: loaded)
        }
        let loaded = AppModel.ToldDetails(id: movies[1].id, details: told)
        XCTAssertEqual(page(movies[1], loaded)?.plot, "Une vallée.")
        XCTAssertNil(page(movies[2], loaded)?.plot, "another version's text until its own is read")
        XCTAssertEqual(page(movies[2], loaded)?.director, "Example Director")
        XCTAssertEqual(page(movies[0], loaded)?.plot, "Ein Tal.")
        XCTAssertEqual(page(movies[1], .init(id: movies[1].id, details: nil))?.plot, "Ein Tal.", "no details of its own: not a blank page")
        var french = movies[1]
        french.plot = "Une vallée."
        XCTAssertEqual(model.plot(of: .movie(movies[0]), details: nil, told: french)?.text, "Une vallée.")
    }

    /// The sources the player asks about: another language is said to be one, not another picture of the same.
    func testAnotherLanguageIsOfferedAsOne() async throws {
        let model = try await model()
        let movies = model.content.movies
        let item = try XCTUnwrap(model.playbackItem(for: movies[1]))
        let film = await model.playSources(for: item)
        XCTAssertEqual(film?.others.map(\.id), [movies[2].id, movies[0].id])
        XCTAssertEqual(film?.others.map(\.kind), [.quality, .language])
        let show = model.content.series[1]
        let first = try XCTUnwrap(model.downloadItem(for: show.episodes[0], in: show))
        let episode = await model.playSources(for: first)
        XCTAssertEqual(episode?.others.map(\.kind), [.language])
    }

    /// Every file of the app that asks for the version played first: one more is one more place for the map above.
    func testEveryFileThatPicksAVersionIsListed() throws {
        let app = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().appendingPathComponent("App")
        guard let files = FileManager.default.enumerator(at: app, includingPropertiesForKeys: nil) else { return XCTFail("no sources") }
        var found = Set<String>()
        for case let file as URL in files where file.pathExtension == "swift" {
            let text = try String(contentsOf: file, encoding: .utf8)
            for line in text.split(separator: "\n") where !line.trimmingCharacters(in: .whitespaces).hasPrefix("//") && !line.contains("func default") {
                if line.contains("defaultVersion(") || line.contains("defaultChoice(") { found.insert(file.lastPathComponent) }
            }
        }
        XCTAssertEqual(found.sorted(), Self.choosers)
    }

    private static let choosers = [
        "AppModel+Showcase.swift", "AppModel+TitleData.swift", "AppModel+Versions.swift", "AppModel+Watched.swift",
        "HeroCarousel.swift", "MoviesView.swift", "SeriesViews.swift",
    ]
}
