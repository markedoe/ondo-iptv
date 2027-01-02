import XCTest
import IPTVCore
@testable import Ondo

/// A film left in one version goes on in another of the same length, everywhere a version says Resume or starts: its page
/// (`resumeEntry`), Play, From Start, a card's Play, a Continue Watching card. Before, each version knew its own place
/// only: the 1080p one said Play after two minutes in 4K. The same cases as Android's `SharedResumeEverySurfaceTest`.
@MainActor
final class SharedResumeEverySurfaceTests: XCTestCase {
    private var root: URL!

    nonisolated private static let catalogue = """
    #EXTM3U
    #EXTINF:6000 group-title="4K",Copper Valley 4K (2024)
    http://127.0.0.1:9/uhd.mp4
    #EXTINF:6000 group-title="Films",Copper Valley 1080p (2024)
    http://127.0.0.1:9/hd.mp4
    #EXTINF:6000 group-title="Drama",Copper Valley 720p (2024)
    http://127.0.0.1:9/small.mp4
    """

    override func setUp() async throws {
        root = FileManager.default.temporaryDirectory.appendingPathComponent("OndoSharedResume-\(UUID().uuidString)")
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
        XCTAssertEqual(model.content.movies.count, 3)
        return model
    }

    /// `movie` watched until `position` of `length`, as the player saves it.
    private func watch(_ movie: Movie, _ position: Double, of length: Double, in model: AppModel) throws {
        var item = try XCTUnwrap(model.playbackItem(for: movie))
        item.startPosition = model.resumePosition(for: item)
        model.recordStart(item)
        model.recordProgress(item, position: position, duration: length)
    }

    /// The place `version`'s page shows, when it says Resume.
    private func place(_ version: Movie, in model: AppModel) -> Double? {
        let entry = model.resumeEntry(of: version, among: model.visibleVersions(of: version))
        return entry?.isResumable == true ? entry?.position : nil
    }

    private func start(_ movie: Movie, in model: AppModel) throws -> Double? {
        model.resumePosition(for: try XCTUnwrap(model.playbackItem(for: movie)))
    }

    /// Where what `play` opened starts.
    private func started(in model: AppModel, _ play: () async -> Void) async throws -> Double? {
        await play()
        for _ in 0..<200 {
            if let session = model.playbackRequest, let current = session.current {
                let start = current.startPosition
                model.endSession(session)
                return start
            }
            try await Task.sleep(for: .milliseconds(10))
        }
        XCTFail("nothing plays")
        return nil
    }

    func testEveryPlaceThatResumesOrStartsAFilmGoesOnFromTheVersionWatchedLast() async throws {
        let model = try await model()
        let uhd = model.content.movies[0], hd = model.content.movies[1]
        // The 1080p version's length known from an earlier look at it; then an hour in 4K.
        try watch(hd, 5, of: 6_020, in: model)
        try watch(uhd, 3_600, of: 6_000, in: model)
        XCTAssertEqual(place(hd, in: model), 3_600, "the page")
        XCTAssertEqual(try start(hd, in: model), 3_590, "ten seconds before")
        let card = try XCTUnwrap(model.continueWatching(.movie).first)
        let fromCard = try await started(in: model) { await model.playShowcase(.movie(hd)) }
        XCTAssertEqual(fromCard, 3_600, "a card plays the version watched last, where it was")
        let fromHistory = try await started(in: model) { model.resume(card) }
        XCTAssertEqual(fromHistory, 3_600, "the Continue Watching card")
        let before = model.progress(movie: uhd)
        let fromPage = try await started(in: model) { model.play(hd) }
        XCTAssertEqual(fromPage, 3_590, "the page's Play")
        let again = try await started(in: model) { model.play(hd, fromStart: true) }
        XCTAssertNil(again, "From Start")
        XCTAssertEqual(model.progress(movie: uhd)?.position, before?.position, "nothing of the version left is changed")
        XCTAssertEqual(model.progress(movie: uhd)?.duration, before?.duration)
    }

    /// Watched on in the other version: the latest of the two.
    func testTheLatestWins() async throws {
        let model = try await model()
        let movies = model.content.movies
        try watch(movies[1], 5, of: 6_020, in: model)
        try watch(movies[0], 600, of: 6_000, in: model)
        try watch(movies[1], 1_200, of: 6_020, in: model)
        // Another cut of the film, 4% shorter: it keeps its own place.
        try watch(movies[2], 5, of: 5_760, in: model)
        XCTAssertNil(try start(movies[2], in: model))
        XCTAssertEqual(try start(movies[0], in: model), 1_190, "the one watched last")
        XCTAssertEqual(try start(movies[1], in: model), 1_200, "its own")
    }

    /// A short look at another version, later: the one left far on keeps its place, on its page, when it starts and where it is kept.
    func testAShortLookAtAnotherVersionLeavesThePlace() async throws {
        let model = try await model()
        let uhd = model.content.movies[0], hd = model.content.movies[1]
        try watch(hd, 4_000, of: 6_020, in: model)
        var item = try XCTUnwrap(model.playbackItem(for: uhd))
        item.startPosition = nil  // From Start
        model.recordStart(item)
        model.recordProgress(item, position: 50, duration: 6_000)
        XCTAssertEqual(place(hd, in: model), 4_000, "the page")
        let resumed = try await started(in: model) { model.play(hd) }
        XCTAssertEqual(resumed, 4_000)
        XCTAssertEqual(model.progress(movie: hd)?.position, 4_000, "where it is kept")
    }

    /// "Movies in Progress" (Home, the Movies tab and See All read one list, `continueWatching`): one card for the film,
    /// whatever its versions' lengths and categories; removed, the film has none.
    func testAFilmIsOneCardOfTheMoviesInProgress() async throws {
        let model = try await model()
        let movies = model.content.movies
        try watch(movies[1], 1_200, of: 6_020, in: model)
        try watch(movies[0], 600, of: 7_000, in: model)
        try watch(movies[2], 900, of: 5_760, in: model)
        XCTAssertEqual(model.continueWatching(.movie).map(\.reference.itemID), [movies[2].id])
        model.removeFromHistory(try XCTUnwrap(model.continueWatching(.movie).first))
        XCTAssertEqual(model.continueWatching(.movie), [])
    }

    /// The provider's length of a version never played: nothing until it is read, Resume once it is.
    func testALengthThatArrivesMakesThePageResume() async throws {
        let model = try await model()
        let uhd = model.content.movies[0], hd = model.content.movies[1]
        try watch(uhd, 3_000, of: 6_000, in: model)
        XCTAssertNil(place(hd, in: model), "its length unknown")
        for (length, expected) in [(6_059, 3_000), (6_061, nil), (5_760, nil)] as [(Int, Double?)] {
            var details = MediaDetails(title: hd.name)
            details.durationSeconds = length
            model.movieDetailsCache[hd.id] = details
            XCTAssertEqual(place(hd, in: model), expected, "\(length)")
        }
    }

    /// What `play` opened, its session ended by the caller.
    private func session(in model: AppModel, _ play: () -> Void) async throws -> PlaybackSession {
        play()
        for _ in 0..<200 where model.playbackRequest == nil { try await Task.sleep(for: .milliseconds(10)) }
        return try XCTUnwrap(model.playbackRequest)
    }

    /// Before, a version of unknown length said Play and started at its beginning, and nothing told that another one had been
    /// left further on. The player now gets the other places, and offers one once it has read the length: never by itself.
    func testAVersionOfUnknownLengthOffersTheOtherPlaceOnceItsLengthIsRead() async throws {
        let model = try await model()
        let uhd = model.content.movies[0], hd = model.content.movies[1]
        try watch(uhd, 3_600, of: 6_000, in: model)

        let fromStart = try await session(in: model) { model.play(hd, fromStart: true) }
        XCTAssertNil(fromStart.controller.elsewhere, "From Start")
        model.endSession(fromStart)

        let playing = try await session(in: model) { model.play(hd) }
        let player = playing.controller
        XCTAssertNil(playing.current?.startPosition, "never by itself")
        player.load(try XCTUnwrap(playing.current))
        XCTAssertNil(player.resumeOffer, "its length not read yet")
        player.offerResume(length: 6_020)
        XCTAssertEqual(player.resumeOffer, 3_590)
        XCTAssertEqual(player.currentTime, 0, "nothing moved")
        player.resumeElsewhere()
        XCTAssertNil(player.resumeOffer)
        XCTAssertEqual(player.currentTime, 3_590)
        player.offerResume(length: 6_020)
        XCTAssertNil(player.resumeOffer, "offered once")
        model.endSession(playing)
    }

    /// Another cut offers nothing; a question about the source comes first and leaves the offer behind it; another title does not inherit it.
    func testTheOfferGoesWithAnotherLengthAQuestionOrAnotherTitle() throws {
        let playlist = UUID()
        func film(_ id: String) -> PlaybackItem {
            PlaybackItem(reference: MediaReference(playlistID: playlist, type: .movie, itemID: id), title: "Copper Valley",
                         streamURL: URL(string: "http://127.0.0.1:9/\(id).mp4")!, isLive: false)
        }
        let player = PlayerController()
        defer { player.stop() }
        let places = SharedResume.Elsewhere(ownWatchedAt: nil, ownPosition: nil, others: [
            SharedResume.Watched(position: 3_600, length: 6_000, watchedAt: Date(), resumable: true),
        ])
        func ready(_ length: Double) {
            player.load(film("hd"))
            player.elsewhere = (film("hd").id, places)
            player.offerResume(length: length)
        }
        ready(5_760)
        XCTAssertNil(player.resumeOffer, "4% shorter")
        ready(6_020)
        XCTAssertEqual(player.resumeOffer, 3_590)
        player.closeResumeOffer()
        XCTAssertEqual(player.currentTime, 0, "Not Now")
        player.load(film("hd"))
        player.sources.offer(slow: true)
        XCTAssertTrue(player.sources.asks)
        player.elsewhere = (film("hd").id, places)
        player.offerResume(length: 6_020)
        player.sources.keepTrying()
        XCTAssertEqual(player.resumeOffer, 3_590, "offered once the question is answered")
        XCTAssertEqual(player.resumeOfferInView(.active), 3_590)
        XCTAssertNil(player.resumeOfferInView(.background), "the app behind: its time on screen does not run")
        player.seek(to: 3_000)
        XCTAssertEqual(player.resumeOffer, 3_590)
        player.seek(to: 3_600)
        XCTAssertNil(player.resumeOffer, "the film is past it: it would be a step back")
        ready(6_020)
        player.withdrawQuestion()
        XCTAssertNil(player.resumeOffer, "the sleep timer")
        ready(6_020)
        player.elsewhere = (film("hd").id, places)
        player.load(film("other"))
        XCTAssertNil(player.resumeOffer)
        player.offerResume(length: 6_020)
        XCTAssertNil(player.resumeOffer, "another title")
    }

    func testAWatchedFilmAnotherProfileAndAHiddenVersionGiveNoPlace() async throws {
        let model = try await model()
        let uhd = model.content.movies[0], hd = model.content.movies[1]
        try watch(hd, 5, of: 6_000, in: model)
        try watch(uhd, 3_000, of: 6_000, in: model)
        XCTAssertEqual(place(hd, in: model), 3_000)
        let main = model.activeProfile
        model.switchProfile(to: model.addProfile(name: "Second", colorIndex: 1, symbol: "star.fill", isKids: false, pin: nil))
        XCTAssertNil(place(hd, in: model), "another profile")
        model.switchProfile(to: main)
        XCTAssertEqual(place(hd, in: model), 3_000)
        try watch(uhd, 5_990, of: 6_000, in: model)
        XCTAssertNil(place(hd, in: model), "watched to its end")
        XCTAssertTrue(model.isWatched(.movie(hd)))
        try watch(uhd, 3_000, of: 6_000, in: model)
        let category = try XCTUnwrap(model.content.movieCategories.first { $0.id == uhd.categoryID })
        model.setHidden(true, category: category)
        XCTAssertNil(place(hd, in: model), "in a hidden category")
    }
}
