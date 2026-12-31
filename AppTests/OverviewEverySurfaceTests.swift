import XCTest
import IPTVCore
@testable import Ondo

/// TMDb's overview in the app's language, on every screen that says what a title is about (a film's page, a series' page,
/// Home's carousel), through `TitlePlot`: a new screen is added here. Kept on the device, it shows at once, without a
/// network too. Android's: `OverviewEverySurfaceTest`.
@MainActor
final class OverviewEverySurfaceTests: XCTestCase {
    private var root: URL!

    override func setUp() async throws {
        root = FileManager.default.temporaryDirectory.appendingPathComponent("OndoOverviews-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
    }

    override func tearDown() async throws {
        try? FileManager.default.removeItem(at: root)
    }

    private func makeModel() -> AppModel {
        AppModel(storageRoot: root, secrets: InMemorySecretStore(), reminderScheduler: InMemoryReminderScheduler())
    }

    private let film = ShowcaseItem.movie(Movie(id: "m1", name: "Quiet Water", categoryID: "c", streamURL: URL(string: "http://127.0.0.1:9/movie.mp4")!,
                                                year: 2021, plot: "The provider's words"))

    /// Every screen that shows a title's text takes it from `TitlePlot`, never from the title or its details.
    func testEveryScreenGoesThroughTheRule() throws {
        let features = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().appendingPathComponent("App/Features")
        let files = try XCTUnwrap(FileManager.default.enumerator(at: features, includingPropertiesForKeys: nil)).compactMap { $0 as? URL }
            .filter { $0.pathExtension == "swift" }
        try XCTSkipIf(files.isEmpty, "the sources are not on this device")
        var surfaces: Set<String> = []
        for file in files {
            let text = try String(contentsOf: file, encoding: .utf8)
            if text.contains(" TitlePlot(item:") { surfaces.insert(file.lastPathComponent) }
            for line in text.split(separator: "\n") where line.contains(".plot") && !line.contains("episode.plot") {
                XCTAssertTrue(line.contains("odel.plot(of:"), "\(file.lastPathComponent): \(line)")
            }
        }
        XCTAssertEqual(surfaces, ["MoviesView.swift", "SeriesViews.swift", "HeroCarousel.swift"])
    }

    /// Kept at an earlier visit: known once the store is read, before anything is asked; the provider's words for an English
    /// text kept for want of the viewer's; nothing kept of another language, asked again then.
    func testTheKeptTextShowsWithoutTheNetwork() async {
        let saved = makeModel()
        let key = saved.metadataKeys(for: film)[0]
        saved.metadataStore.save([TitleMetadata(key: key, kind: "movie", tmdbID: 5, fetchedAt: Date(), releaseDate: "2021-04-01")])
        saved.metadataStore.saveOverview(TitleOverview(language: saved.tmdbLanguage, text: "TMDb's words"), of: .movie, tmdbID: 5, at: Date())

        let model = makeModel()
        XCTAssertFalse(model.isOverviewRead(for: film), "no other text shows first")
        await model.showStoredMetadata(for: film)
        XCTAssertTrue(model.isOverviewRead(for: film))
        XCTAssertEqual(model.plot(of: film, details: nil), ShownPlot(text: "TMDb's words", source: .tmdb))
        XCTAssertEqual(model.plot(of: film, details: MediaDetails(title: "Quiet Water", plot: "More of the provider's"))?.text, "TMDb's words")

        saved.metadataStore.saveOverview(TitleOverview(language: saved.tmdbLanguage, text: "A keeper.", isEnglish: true), of: .movie, tmdbID: 5, at: Date())
        let second = makeModel()
        await second.showStoredMetadata(for: film)
        XCTAssertEqual(second.plot(of: film, details: nil)?.text, "The provider's words")

        saved.metadataStore.saveOverview(TitleOverview(language: "xx-XX", text: "Another language"), of: .movie, tmdbID: 5, at: Date())
        let third = makeModel()
        await third.showStoredMetadata(for: film)
        XCTAssertNil(third.tmdbOverview(for: film), "asked again in the app's language")
        XCTAssertEqual(third.plot(of: film, details: nil)?.text, "The provider's words")
    }
}
