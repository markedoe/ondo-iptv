import XCTest
import IPTVCore
@testable import Ondo

/// The rating prompt in the app (docs/RATING.md): the system's prompt asked for only when the viewer is back on a page
/// after a title watched to the end, never at launch, in a Kids profile, during playback or after an error; the titles
/// counted once each, in the profile they played in. Android: `RatePrompterTest`.
@MainActor
final class RatePromptAppTests: XCTestCase {
    private var root: URL!
    private let now = Date(timeIntervalSince1970: 1_800_000_000)
    private let day: Int64 = 86_400

    private static let catalogue = """
    #EXTM3U
    #EXTINF:6000 group-title="Movies | Drama",Northern Lights (2025)
    http://127.0.0.1:9/m1.mp4
    #EXTINF:6000 group-title="Movies | Drama",Silent Harbor (2023)
    http://127.0.0.1:9/m2.mp4
    """

    override func setUp() async throws {
        root = FileManager.default.temporaryDirectory.appendingPathComponent("OndoRatePrompt-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
    }

    override func tearDown() async throws {
        try? FileManager.default.removeItem(at: root)
    }

    /// A model with the playlist loaded, a fake clock, and a viewer engaged for long enough (`titles` titles counted,
    /// five by default, the first ten days ago).
    private func engagedModel(titles: Int = RatePrompt.titles) async throws -> AppModel {
        let file = root.appendingPathComponent("list.m3u")
        try Data(Self.catalogue.utf8).write(to: file)
        let model = AppModel(storageRoot: root, secrets: InMemorySecretStore(), reminderScheduler: InMemoryReminderScheduler())
        await model.bootstrap()
        try await model.addPlaylist(Playlist(name: "Test", source: .remote(file), autoRefreshHours: 0))
        model.ratePromptClock = { [now] in now }
        model.ratePromptState = RatePromptState(firstFinishedAt: Int64(now.timeIntervalSince1970) - 10 * day, titlesFinished: titles)
        return model
    }

    /// Plays `name` to its end in a session, which is then closed unless `close` is false.
    @discardableResult
    private func watchToTheEnd(_ name: String, in model: AppModel, close: Bool = true, failing: Bool = false) throws -> PlaybackSession {
        let movie = try XCTUnwrap(model.content.movies.first { $0.name == name })
        let item = try XCTUnwrap(model.downloadItem(for: movie))
        let session = PlaybackSession(queue: [item], index: 0)
        model.sessions[session.id] = session
        model.recordStart(item)
        model.recordProgress(item, position: 3_000, duration: 6_000)
        model.recordProgress(item, position: 6_000, duration: 6_000)
        model.recordProgress(item, position: 6_000, duration: 6_000)
        if failing { session.controller.state = .failed(message: "test", attribution: .provider) }
        if close { model.endSession(session) }
        return session
    }

    func testAnEngagedViewerBackOnAPageIsAskedOncePerVersion() async throws {
        let model = try await engagedModel(titles: RatePrompt.titles - 1)
        try watchToTheEnd("Northern Lights", in: model)
        XCTAssertEqual(model.ratePromptState?.titlesFinished, RatePrompt.titles, "counted once, not at each save after its end")
        XCTAssertEqual(model.ratePromptMoment, 1)
        XCTAssertTrue(model.takeRatePrompt())
        XCTAssertEqual(model.ratePromptState?.askedVersion, AppModel.marketingVersion)
        // Kept on the device, off the main actor, outside sync and out of the device's backups.
        await model.ratePromptSave?.value
        let kept = model.userStore.load(RatePromptState.self, name: AppModel.ratePromptDocumentName)
        XCTAssertEqual(kept?.askedVersion, AppModel.marketingVersion)
        let file = model.userStore.url(for: AppModel.ratePromptDocumentName)
        XCTAssertEqual(try file.resourceValues(forKeys: [.isExcludedFromBackupKey]).isExcludedFromBackup, true)
        // Another title in the same version: never again.
        model.ratePromptClock = { [now] in now.addingTimeInterval(200 * 86_400) }
        try watchToTheEnd("Silent Harbor", in: model)
        XCTAssertFalse(model.takeRatePrompt())
    }

    func testNeverAtLaunch() async throws {
        let model = try await engagedModel()
        XCTAssertEqual(model.ratePromptMoment, 0)
        XCTAssertFalse(model.takeRatePrompt())
        XCTAssertNil(model.ratePromptState?.lastAskedAt)
    }

    func testNeverInAKidsProfile() async throws {
        let model = try await engagedModel()
        let kids = model.addProfile(name: "Kids", colorIndex: 4, symbol: "pawprint.fill", isKids: true, pin: nil)
        model.switchProfile(to: kids)
        try watchToTheEnd("Northern Lights", in: model)
        XCTAssertEqual(model.ratePromptState?.titlesFinished, RatePrompt.titles, "a Kids profile's titles are not counted")
        XCTAssertEqual(model.ratePromptMoment, 0)
        XCTAssertFalse(model.takeRatePrompt())
        XCTAssertNil(model.ratePromptState?.lastAskedAt)
    }

    func testNeverDuringPlayback() async throws {
        let model = try await engagedModel()
        // The title ends, the next one plays on (or picture in picture): no moment.
        let session = try watchToTheEnd("Northern Lights", in: model, close: false)
        XCTAssertTrue(model.isPlayingAnything)
        XCTAssertEqual(model.ratePromptMoment, 0)
        XCTAssertFalse(model.takeRatePrompt())
        model.endSession(session)
        // Something plays again before the pause is over.
        try watchToTheEnd("Silent Harbor", in: model)
        model.playbackRequest = PlaybackSession(queue: [], index: 0)
        XCTAssertFalse(model.takeRatePrompt())
        XCTAssertNil(model.ratePromptState?.lastAskedAt)
    }

    func testNeverAfterAnError() async throws {
        let model = try await engagedModel()
        // The player shows the error as it is closed: read before `endSession` stops it (which leaves it idle).
        try watchToTheEnd("Northern Lights", in: model, failing: true)
        XCTAssertFalse(model.takeRatePrompt())
        XCTAssertNil(model.ratePromptState?.lastAskedAt)
    }

    func testAnErrorIsOverOnceAnotherPlaybackStarts() async throws {
        let model = try await engagedModel()
        let failed = try watchToTheEnd("Northern Lights", in: model, close: false)
        failed.controller.state = .failed(message: "test", attribution: .provider)
        model.endSession(failed)
        try watchToTheEnd("Silent Harbor", in: model)
        XCTAssertTrue(model.takeRatePrompt())
    }

    /// A title finished, then Ondo in the background (the player still open): no ask when it is closed hours later.
    func testNothingIsAskedAfterTheBackground() async throws {
        let model = try await engagedModel()
        let session = try watchToTheEnd("Northern Lights", in: model, close: false)
        model.noteBackgroundForRatePrompt()
        model.endSession(session)
        XCTAssertEqual(model.ratePromptMoment, 0)
        XCTAssertFalse(model.takeRatePrompt())
    }

    /// Sought back past its end, or watched again: a title is counted once.
    func testATitleIsCountedOnce() async throws {
        let model = try await engagedModel(titles: 2)
        try watchToTheEnd("Northern Lights", in: model)
        try watchToTheEnd("Northern Lights", in: model)
        XCTAssertEqual(model.ratePromptState?.titlesFinished, 3)
        try watchToTheEnd("Silent Harbor", in: model)
        XCTAssertEqual(model.ratePromptState?.titlesFinished, 4)
    }

    /// Nothing is read before a title is watched to the end; then the file is read off the main actor, and the title
    /// waits for it.
    func testTheFileIsReadOnlyOnceATitleIsWatched() async throws {
        let file = root.appendingPathComponent("list.m3u")
        try Data(Self.catalogue.utf8).write(to: file)
        let model = AppModel(storageRoot: root, secrets: InMemorySecretStore(), reminderScheduler: InMemoryReminderScheduler())
        await model.bootstrap()
        try await model.addPlaylist(Playlist(name: "Test", source: .remote(file), autoRefreshHours: 0))
        XCTAssertNil(model.ratePromptState)
        XCTAssertNil(model.ratePromptLoad)
        try watchToTheEnd("Northern Lights", in: model)
        await model.ratePromptLoad?.value
        XCTAssertEqual(model.ratePromptState?.titlesFinished, 1)
    }

    /// Settings, Rate Ondo: the App Store's write-a-review page of Ondo's App Store ID.
    func testRateOndoOpensTheAppStoresWriteAReviewPage() throws {
        let url = AppStoreListing.writeReviewURL
        XCTAssertEqual(url.absoluteString, "https://apps.apple.com/app/id6822389653?action=write-review")
        XCTAssertTrue(AppStoreListing.appID.allSatisfy(\.isNumber))
        let components = try XCTUnwrap(URLComponents(url: url, resolvingAgainstBaseURL: false))
        XCTAssertEqual(components.host, "apps.apple.com")
        XCTAssertEqual(components.queryItems, [URLQueryItem(name: "action", value: "write-review")])
    }

    /// The row is in every edition: in Settings' source, outside any `#if` (check_app_store.py checks the App Store
    /// edition's build the same way).
    func testRateOndoIsInEveryEdition() throws {
        let settings = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("App/Features/Settings/SettingsView.swift")
        let lines = try String(contentsOf: settings, encoding: .utf8).components(separatedBy: "\n")
        let row = try XCTUnwrap(lines.firstIndex { $0.contains("openURL(AppStoreListing.writeReviewURL)") }, "Settings opens the page")
        var depth = 0
        for line in lines[..<row] {
            let code = line.trimmingCharacters(in: .whitespaces)
            if code.hasPrefix("#if") { depth += 1 }
            if code.hasPrefix("#endif") { depth -= 1 }
        }
        XCTAssertEqual(depth, 0, "Rate Ondo must not sit under a build condition")
    }
}
