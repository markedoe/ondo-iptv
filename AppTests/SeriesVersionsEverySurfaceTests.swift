import XCTest
import IPTVCore
@testable import Ondo

/// A series the playlist lists in several versions ("The Body MULTI VFF", "The Body 4K DOLBY VISION", "The Body VOSTFR")
/// is one card on every surface that lists series, its versions as chips on its page; its state comes from its
/// versions. One test lists every surface: a new screen listing series is added to `surfaces`. Android has the same test
/// (`SeriesVersionsEverySurfaceTest`). Each surface held two or three cards before series were grouped.
@MainActor
final class SeriesVersionsEverySurfaceTests: XCTestCase {
    private var root: URL!

    /// This year: the new series and the releases to ask about are this year's and last year's.
    nonisolated private static let year = Calendar.current.component(.year, from: .now)

    nonisolated private static let catalogue = """
    #EXTM3U
    #EXTINF:2700 group-title="Series | Drama",The Body MULTI VFF (\(year)) S01E01
    http://127.0.0.1:9/b1-101.mp4
    #EXTINF:2700 group-title="Series | Drama",The Body MULTI VFF (\(year)) S01E02
    http://127.0.0.1:9/b1-102.mp4
    #EXTINF:2700 group-title="Series | 4K",The Body 4K DOLBY VISION (\(year)) S01E01
    http://127.0.0.1:9/b2-101.mkv
    #EXTINF:2700 group-title="Series | 4K",The Body 4K DOLBY VISION (\(year)) S01E02
    http://127.0.0.1:9/b2-102.mkv
    #EXTINF:2700 group-title="Series | Drama",The Body VOSTFR (\(year)) S01E01
    http://127.0.0.1:9/b3-101.mp4
    #EXTINF:2700 group-title="Series | Drama",Harbor (\(year)) S01E01
    http://127.0.0.1:9/h101.mp4
    #EXTINF:2700 group-title="Series | Drama",Harbor (\(year)) S01E02
    http://127.0.0.1:9/h102.mp4
    """

    override func setUp() async throws {
        root = FileManager.default.temporaryDirectory.appendingPathComponent("OndoSeriesVersions-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
    }

    override func tearDown() async throws {
        try? FileManager.default.removeItem(at: root)
    }

    private func model() async throws -> AppModel {
        let file = root.appendingPathComponent("list.m3u")
        try Data(Self.catalogue.utf8).write(to: file)
        let model = AppModel(storageRoot: root, secrets: InMemorySecretStore(), reminderScheduler: InMemoryReminderScheduler())
        await model.bootstrap()
        try await model.addPlaylist(Playlist(name: "Test", source: .remote(file), autoRefreshHours: 0))
        return model
    }

    private func versions(_ model: AppModel) -> [Series] {
        model.content.series.filter { $0.name.hasPrefix("The Body") }
    }

    private func category(_ name: String, _ model: AppModel) throws -> MediaCategory {
        try XCTUnwrap(model.content.seriesCategories.first { $0.name == name })
    }

    private func ids(_ items: [ShowcaseItem]) -> [String] {
        items.compactMap { if case .series(let series) = $0 { return series.id } else { return nil } }
    }

    /// What TMDb, the awards and the pages say of the series, as their answers leave them: trending (two of its
    /// versions), released yesterday (the carousel), an Emmy for every version's title, its genre and cast from its
    /// pages, and a selection of its decade on the Series tab.
    private func describe(_ model: AppModel) throws -> String {
        let shows = versions(model)
        func item(_ id: Int) throws -> TMDbItem {
            try JSONDecoder().decode(TMDbItem.self, from: Data(#"{"id":\#(id),"media_type":"tv","name":"The Body"}"#.utf8))
        }
        let first = try item(901), second = try item(902)
        model.trending = [.series(shows[0], first), .series(shows[1], second)]
        let yesterday = RecentReleases.dayString(RecentReleases.today(.now) - 1)
        for title in model.content.series.map(ShowcaseItem.series) {
            for key in model.metadataKeys(for: title) {
                model.tmdbMetadata.titles[key] = TitleMetadata(key: key, kind: MetadataKey.kind(title.contentType),
                                                               backdropURL: URL(string: "https://example.com/backdrop.jpg"), fetchedAt: .now, releaseDate: yesterday)
            }
        }
        model.tmdbMetadata.carouselRevision += 1
        for show in shows {
            model.seriesAwards[show.id] = [AwardsCatalogue.Entry(awardID: "emmy-drama-series", year: Self.year, won: true)]
            model.seriesDetailsCache[show.id] = SeriesDetails(
                info: MediaDetails(title: show.name, cast: "Example Actor", genre: "Drama"),
                seasons: [Season(number: 1, name: "", episodes: show.episodes)]
            )
        }
        return try XCTUnwrap(model.saveSelection(id: nil, name: "Decade", tags: [Selections.decade(Self.year)], all: false, tabs: [SyncRows.series]))
    }

    /// Every version in My List and being watched; the series' ids on every surface that lists series.
    private func surfaces(_ model: AppModel, selection: String) throws -> [String: [String]] {
        let drama = try category("Series | Drama", model)
        let harbor = try XCTUnwrap(model.content.series.first { $0.name == "Harbor" })
        let picked = try XCTUnwrap(model.selection(selection))
        return [
            "Home: carousel": ids(model.heroItems(limit: 15)),
            "Home: trending": model.trendingTitles().compactMap { if case .series(let series, _) = $0 { return series.id } else { return nil } },
            "Series tab: award winners": model.seriesAwardWinners().map(\.id),
            "Series tab: selection row": ids(model.selectionTitles(picked, tab: SyncRows.series)),
            "award page": model.titles(for: .award("emmy-drama-series")).series.map(\.id),
            "genre page": model.titles(for: .genre("Drama")).series.map(\.id),
            "person page": model.knownWorks(of: "Example Actor").series.map(\.id),
            "Series tab: All": model.series(in: nil, sort: .playlist).map(\.id),
            "Series tab: Drama row": ids(VODBrowser.items(in: drama, type: .series, model: model)),
            "grid: All": SeriesGridView.series(PseudoCategory.all(.series), model: model).map(\.id),
            "grid: All, by name": model.series(in: nil, sort: .name).map(\.id),
            "grid: My List": SeriesGridView.series(PseudoCategory.favorites(.series), model: model).map(\.id),
            "Home: new series": ids(model.newSeries()),
            "Home: My List": ids(model.myList()),
            "Continue Watching": model.continueWatching(.series).map(\.reference.itemID),
            "recent releases asked": ids(model.releasesToAsk()),
            "search": model.search("body").series.map(\.id),
            "search by year": model.search("body", releasedIn: Self.year...Self.year).series.map(\.id),
            "year page": model.titles(for: .year(Self.year)).series.map(\.id),
            "More like this (another series)": model.similarSeries(to: harbor).map(\.id),
            "collection": try collection(model),
        ]
    }

    /// The series in the collection holding every version.
    private func collection(_ model: AppModel) throws -> [String] {
        let list = try XCTUnwrap(model.customLists.first { $0.name == "Weekend" })
        return model.items(in: list).filter { $0.reference.type == .series }.map(\.reference.itemID)
    }

    private func fillLibrary(_ model: AppModel) throws {
        let list = model.createList(named: "Weekend")
        for show in versions(model) {
            model.toggle(.series(show), inList: list)
            model.toggleFavorite(show)
            let episode = try XCTUnwrap(show.episodes.first)
            let item = try XCTUnwrap(model.downloadItem(for: episode, in: show))
            model.recordStart(item)
            model.recordProgress(item, position: 600, duration: 2_700)
        }
    }

    func testASeriesOfSeveralVersionsIsOneCardOnEverySurface() async throws {
        let model = try await model()
        XCTAssertEqual(versions(model).count, 3)
        let selection = try describe(model)
        // Today's carousel, chosen before the series was started: it stays in it that day.
        XCTAssertFalse(model.heroItems(limit: 15).isEmpty)
        try fillLibrary(model)
        let group = Set(versions(model).map(\.id))
        for (surface, found) in try surfaces(model, selection: selection) {
            let cards = found.filter(group.contains)
            if surface.hasPrefix("More like this") {
                XCTAssertTrue(cards.count <= 1, "\(surface): \(cards.count) cards")
            } else {
                XCTAssertEqual(cards.count, 1, "\(surface): one card for the series")
            }
        }
        // A Kids profile's lists too.
        let kid = model.addProfile(name: "Kid", colorIndex: 2, symbol: "face.smiling", isKids: true, pin: nil)
        model.switchProfile(to: kid)
        XCTAssertEqual(model.series(in: nil, sort: .playlist).filter { group.contains($0.id) }.count, 1, "Kids: one card")
        XCTAssertEqual(ids(model.newSeries()).filter(group.contains).count, 1, "Kids: new series")
    }

    func testGroupVersionsOffIsThePlaylistAsItIs() async throws {
        let model = try await model()
        model.updateSettings { $0.groupVersions = false }
        let group = Set(versions(model).map(\.id))
        XCTAssertEqual(model.series(in: nil, sort: .playlist).filter { group.contains($0.id) }.count, 3)
        XCTAssertEqual(model.search("body").series.count, 3)
        XCTAssertEqual(model.visibleVersions(of: versions(model)[0]).count, 1)
    }

    func testItsPageOffersItsVersionsAndShowsTheOnePicked() async throws {
        let model = try await model()
        let shows = versions(model)
        let all = model.visibleVersions(of: shows[0])
        XCTAssertEqual(all.map(\.id), shows.map(\.id))
        let choices = model.seriesVersionChoices(all)
        XCTAssertEqual(choices.count, 3)
        XCTAssertEqual(Set(choices.map(\.label)).count, 3, "each chip its own words")
        // Chosen last on this device: the page and the card open it, from any version's card.
        model.rememberVersion(shows[2])
        XCTAssertEqual(model.defaultVersion(of: shows[0]).id, shows[2].id)
        // Watched last: that version first, whatever was chosen.
        let item = try XCTUnwrap(model.downloadItem(for: try XCTUnwrap(shows[1].episodes.first), in: shows[1]))
        model.recordStart(item)
        model.recordProgress(item, position: 600, duration: 2_700)
        XCTAssertEqual(model.defaultVersion(of: shows[0]).id, shows[1].id)
        // Its tracks: those chosen for another version of the series are its own too.
        let keys = model.trackKeys(for: item)
        XCTAssertEqual(Set(keys.dropFirst()).count, 2, "the other versions' keys follow its own")
    }

    func testItsStateComesFromItsVersions() async throws {
        let model = try await model()
        let shows = versions(model)
        model.toggleFavorite(shows[1])
        XCTAssertTrue(model.isFavoriteSeries(shows[0]), "in My List by one version")
        model.toggleFavoriteSeries(shows[0])
        XCTAssertFalse(shows.contains { model.isFavorite(.series, id: $0.id) }, "out of My List: every version kept goes")
        // Watched to its last episode in the version watched last: the series is watched, on every version's card.
        let details = try await model.details(for: shows[2])
        model.setWatched(true, series: shows[2], details: details)
        for show in shows { XCTAssertTrue(model.isWatched(.series(show)), show.name) }
        XCTAssertTrue(model.isWatched(series: shows[2], details: details))
        // Another version's page shows its own episodes: not watched (its Mark as Watched offered).
        let other = try await model.details(for: shows[0])
        XCTAssertFalse(model.isWatched(series: shows[0], details: other), "another version's page: its own state")
        // Marked watched, then unwatched, on that page: only its own episodes; the first version's stay watched.
        model.setWatched(true, series: shows[0], details: other)
        XCTAssertTrue(model.isWatched(series: shows[0], details: other))
        model.setWatched(false, series: shows[0], details: other)
        XCTAssertFalse(model.isWatched(series: shows[0], details: other))
        XCTAssertTrue(model.isWatched(series: shows[2], details: details), "the other version's history is kept")
        // Unwatched in the version watched last: so is the series, on every card.
        for show in shows { XCTAssertFalse(model.isWatched(.series(show)), show.name) }
    }

    /// A version watched to its end says nothing of another version (one ahead of it, or with more seasons): the series'
    /// check mark, the carousel and Continue Watching follow its version watched last, a page its own episodes, and an
    /// episode left halfway keeps its Continue Watching card. Each surface made the series watched by its shortest version.
    func testAVersionWatchedDoesNotMakeAnotherWatched() async throws {
        let model = try await model()
        let shows = versions(model)
        _ = try describe(model)
        XCTAssertFalse(model.heroItems(limit: 15).isEmpty, "today's carousel, chosen before the series was started")
        let group = Set(shows.map(\.id))
        let long = try XCTUnwrap(model.seriesDetailsCache[shows[0].id])
        let short = try XCTUnwrap(model.seriesDetailsCache[shows[2].id])
        XCTAssertLessThan(short.seasons.flatMap(\.episodes).count, long.seasons.flatMap(\.episodes).count)
        func startLong() throws {
            let item = try XCTUnwrap(model.downloadItem(for: try XCTUnwrap(shows[0].episodes.first), in: shows[0]))
            model.recordStart(item)
            model.recordProgress(item, position: 600, duration: 2_700)
        }
        func seen() -> (watched: [Bool], page: Bool, carousel: Int, resumed: [String]) {
            (shows.map { model.isWatched(.series($0)) }, model.isWatched(series: shows[0], details: long),
             ids(model.heroItems(limit: 15)).filter(group.contains).count,
             model.continueWatching(.series).map(\.reference.itemID).filter(group.contains))
        }

        // The short version watched to its end, then the long one started: the viewer is on the long one.
        model.setWatched(true, series: shows[2], details: short)
        try startLong()
        let on = seen()
        XCTAssertEqual(on.watched, [false, false, false], "no check mark on any card")
        XCTAssertFalse(on.page, "the long version's page")
        XCTAssertEqual(on.carousel, 1, "still in the carousel")
        XCTAssertEqual(on.resumed, [shows[0].id], "its episode in progress in Continue Watching")

        // The short version watched to its end again, later: the series is watched, its episode in progress stays.
        model.setWatched(false, series: shows[2], details: short)
        model.setWatched(true, series: shows[2], details: short)
        let after = seen()
        XCTAssertEqual(after.watched, [true, true, true], "watched as its version watched last")
        XCTAssertFalse(after.page, "the long version's page: its own episodes")
        XCTAssertEqual(after.carousel, 0)
        XCTAssertEqual(after.resumed, [shows[0].id], "an episode left halfway keeps its card")
        XCTAssertTrue(model.isWatched(series: shows[2], details: short))
    }

    /// The version watched last is taken among those the viewer can see, as the card opens one: a version of a hidden
    /// category watched to its end after another one was started does not make the series watched.
    func testAVersionOfAHiddenCategoryDoesNotMakeTheSeriesWatched() async throws {
        let model = try await model()
        let shows = versions(model)
        _ = try describe(model)
        XCTAssertFalse(model.heroItems(limit: 15).isEmpty, "today's carousel, chosen before the series was started")
        let item = try XCTUnwrap(model.downloadItem(for: try XCTUnwrap(shows[0].episodes.first), in: shows[0]))
        model.recordStart(item)
        model.recordProgress(item, position: 600, duration: 2_700)
        model.setWatched(true, series: shows[1], details: try XCTUnwrap(model.seriesDetailsCache[shows[1].id]))
        XCTAssertEqual(shows.map { model.isWatched(.series($0)) }, [true, true, true], "seen, the 4K version watched last")
        model.setHidden(true, category: try category("Series | 4K", model))
        // The hidden version's own card shows nowhere; the others' have the multi version's state.
        XCTAssertFalse(model.isWatched(.series(shows[0])))
        XCTAssertFalse(model.isWatched(.series(shows[2])))
        XCTAssertEqual(model.defaultVersion(of: shows[0]).id, shows[0].id, "the card opens the multi version")
        XCTAssertEqual(ids(model.heroItems(limit: 15)).filter(Set(shows.map(\.id)).contains).count, 1, "in the carousel")
    }

    /// A version watched last that has no card left (its last episode finished, the other not) leaves Continue Watching
    /// to the version still in progress: the series was gone from it.
    func testContinueWatchingKeepsTheVersionStillInProgress() async throws {
        let model = try await model()
        let shows = versions(model)
        let item = try XCTUnwrap(model.downloadItem(for: try XCTUnwrap(shows[1].episodes.first), in: shows[1]))
        model.recordStart(item)
        model.recordProgress(item, position: 600, duration: 2_700)
        let details = try await model.details(for: shows[0])
        let last = try XCTUnwrap(details.seasons.flatMap(\.episodes).last)
        model.setWatched(true, episodes: [last], in: shows[0])
        let group = Set(shows.map(\.id))
        XCTAssertEqual(model.continueWatching(.series).map(\.reference.itemID).filter(group.contains), [shows[1].id])
    }
}
