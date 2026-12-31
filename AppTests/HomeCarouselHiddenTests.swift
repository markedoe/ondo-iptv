import XCTest
import IPTVCore
@testable import Ondo

/// Home's carousel hidden in Settings → Row Order (its switch first under Home, kept in Home's record as the hidden key
/// `RowOrder.homeCarousel`): no title is picked for it and its release dates are not filled, Home's rows stay as they
/// are, a row saved afterwards keeps it hidden, each profile has its own and a Kids profile cannot change it, it syncs
/// with Home's order, and shown again it is back at once. The Android apps have the same checks
/// (`HomeCarouselHiddenTest`, phone and TV).
@MainActor
final class HomeCarouselHiddenTests: XCTestCase {
    private var root: URL!

    nonisolated private static let thisYear = Calendar.current.component(.year, from: .now)

    nonisolated private static let catalogue = """
    #EXTM3U
    #EXTINF:6000 tvg-logo="https://example.com/signal.png" group-title="Movies | Science Fiction",The Last Signal (\(thisYear))
    https://example.com/signal.mp4
    #EXTINF:6000 tvg-logo="https://example.com/lights.png" group-title="Movies | Drama",Northern Lights (\(thisYear))
    https://example.com/lights.mp4
    """

    override func setUp() async throws {
        root = FileManager.default.temporaryDirectory.appendingPathComponent("OndoCarouselHidden-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
    }

    override func tearDown() async throws {
        try? FileManager.default.removeItem(at: root)
    }

    /// A device with two films released lately, as TMDb said (the store's record): a carousel to show.
    private func device(_ name: String = "first") async throws -> AppModel {
        let folder = root.appendingPathComponent(name, isDirectory: true)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let file = folder.appendingPathComponent("list.m3u")
        try Data(Self.catalogue.utf8).write(to: file)
        let model = AppModel(storageRoot: folder, secrets: InMemorySecretStore(), reminderScheduler: InMemoryReminderScheduler())
        await model.bootstrap()
        try await model.addPlaylist(Playlist(name: "Test", source: .remote(file), autoRefreshHours: 0))
        let today = RecentReleases.today(.now)
        for movie in model.content.movies {
            let title = ShowcaseItem.movie(movie)
            for key in model.metadataKeys(for: title) {
                model.tmdbMetadata.titles[key] = TitleMetadata(key: key, kind: MetadataKey.kind(title.contentType), voteAverage: 8, voteCount: 1_000,
                                                               fetchedAt: .now, releaseDate: RecentReleases.dayString(today - 3))
            }
        }
        model.tmdbMetadata.carouselRevision += 1
        return model
    }

    func testHiddenTheCarouselPicksNothingTheRowsStayAndShownAgainItIsBack() async throws {
        let model = try await device()
        let carousel = model.heroItems().map(\.id)
        XCTAssertFalse(carousel.isEmpty, "a carousel by default")
        XCTAssertFalse(model.homeCarouselHidden)
        model.setRowOrder(tab: SyncRows.home, arranged: ["trending", "mylist"], hidden: ["mylist"])
        let rows = model.homeRowKeysShown()
        model.setHomeCarouselShown(false)
        XCTAssertTrue(model.homeCarouselHidden)
        XCTAssertTrue(model.heroItems().isEmpty, "no title picked")
        XCTAssertEqual(model.homeRowKeysShown(), rows, "the rows as they were")
        XCTAssertFalse(model.arrangedHomeRows().contains { $0.key == RowOrder.homeCarousel }, "not a row of Home")
        XCTAssertEqual(model.savedRowOrder(tab: SyncRows.home).map { Array($0.order.prefix(2)) }, ["trending", "mylist"])
        XCTAssertEqual(model.savedRowOrder(tab: SyncRows.home)?.hidden, ["carousel", "mylist"])
        // A row shown again afterwards: the carousel stays hidden.
        model.setRowOrder(tab: SyncRows.home, arranged: model.arrangedHomeRows().map(\.key), hidden: [])
        XCTAssertTrue(model.homeCarouselHidden)
        // Default Order: the rows in their default order again, the carousel still hidden.
        model.resetRowOrder(tab: SyncRows.home)
        XCTAssertEqual(model.savedRowOrder(tab: SyncRows.home)?.order, [])
        XCTAssertEqual(model.savedRowOrder(tab: SyncRows.home)?.hidden, ["carousel"])
        XCTAssertTrue(model.homeCarouselHidden)
        XCTAssertTrue(model.heroItems().isEmpty)
        // Its release dates are not filled while it is hidden; shown again, they are.
        let revision = model.tmdbMetadata.carouselRevision
        await model.fillCarouselReleases()
        XCTAssertEqual(model.tmdbMetadata.carouselRevision, revision, "nothing filled for a hidden carousel")
        model.setHomeCarouselShown(true)
        XCTAssertFalse(model.homeCarouselHidden)
        XCTAssertEqual(model.heroItems().map(\.id), carousel, "back at once")
        await model.fillCarouselReleases()
        XCTAssertGreaterThan(model.tmdbMetadata.carouselRevision, revision)
    }

    /// Before the fix Home was almost blank once the carousel and every row were hidden: it now says where to show them.
    func testHomeSaysSoOnlyWhenEverythingIsHidden() async throws {
        let model = try await device()
        let rows = model.arrangedHomeRows().map(\.key)
        XCTAssertFalse(model.homeAllHidden)
        model.setRowOrder(tab: SyncRows.home, arranged: rows, hidden: rows)
        XCTAssertFalse(model.homeAllHidden, "the carousel is left")
        model.setHomeCarouselShown(false)
        XCTAssertTrue(model.homeAllHidden)
        model.setRowOrder(tab: SyncRows.home, arranged: rows, hidden: Array(rows.dropFirst()))
        XCTAssertFalse(model.homeAllHidden, "a row is left")
    }

    func testEachProfileHasItsOwnAndAKidsProfileCannotChangeIt() async throws {
        let model = try await device()
        let sam = model.addProfile(name: "Sam", colorIndex: 1, symbol: "initial", isKids: false, pin: nil)
        let kid = model.addProfile(name: "Kid", colorIndex: 2, symbol: "initial", isKids: true, pin: nil)
        model.setHomeCarouselShown(false)
        model.switchProfile(to: sam)
        XCTAssertFalse(model.homeCarouselHidden)
        XCTAssertFalse(model.heroItems().isEmpty)
        model.switchProfile(to: kid)
        model.setHomeCarouselShown(false)
        XCTAssertFalse(model.homeCarouselHidden, "a Kids profile cannot change its rows")
        model.switchProfile(to: try XCTUnwrap(model.profiles.first(where: \.isMain)))
        XCTAssertTrue(model.homeCarouselHidden)
        let snapshot = model.syncSnapshot()
        XCTAssertEqual(snapshot.rows.first { $0.tab == SyncRows.home }?.hidden, ["carousel"])
        XCTAssertTrue(snapshot.profileData.allSatisfy { data in !data.rows.contains { $0.hidden.contains("carousel") } })
    }

    /// Hidden on one device, it is hidden on the other after a sync, and shown again there; a record from a device that
    /// does not know the switch leaves the carousel shown.
    func testItSyncsWithHomesOrder() async throws {
        let first = try await device("first")
        let second = try await device("second")
        first.setHomeCarouselShown(false)
        let received = await second.applySync(first.syncSnapshot())
        XCTAssertTrue(received)
        XCTAssertTrue(second.homeCarouselHidden)
        XCTAssertTrue(second.heroItems().isEmpty)
        second.setHomeCarouselShown(true)
        _ = await first.applySync(second.syncSnapshot())
        XCTAssertFalse(first.homeCarouselHidden)
        let old = try XCTUnwrap(SyncSnapshot.decode(Data(
            #"{"type":"ondo-sync","version":1,"device":"old","rows":[{"tab":"home","order":["mylist"],"hidden":["trending"],"updatedAt":1}]}"#.utf8)))
        XCTAssertEqual(old.rows.first?.hidden, ["trending"])
        XCTAssertFalse(RowOrder.carouselHidden(old.rows.first?.hidden))
    }
}
