import XCTest
@testable import IPTVCore

/// A refresh that playback stops: reading a playlist and writing a catalogue or a guide stop with their task, and leave
/// nothing half done.
final class StoppedLoadTests: XCTestCase {
    private var folder: URL!

    override func setUpWithError() throws {
        folder = FileManager.default.temporaryDirectory.appendingPathComponent("StoppedLoad-\(UUID().uuidString)")
    }

    override func tearDownWithError() throws {
        try? FileManager.default.removeItem(at: folder)
    }

    /// `work` in a task cancelled before it starts.
    private func stopped<T: Sendable>(_ work: @escaping @Sendable () throws -> T) async -> Result<T, Error> {
        let task = Task { () async throws -> T in
            while !Task.isCancelled { await Task.yield() }
            return try work()
        }
        task.cancel()
        return await task.result
    }

    private func films(_ count: Int) -> PlaylistContent {
        PlaylistContent(
            movieCategories: [MediaCategory(id: "movie-1", name: "Drama", type: .movie)],
            movies: (0..<count).map {
                Movie(id: "m\($0)", name: "Film \($0)", categoryID: "movie-1", streamURL: URL(string: "https://example.com/\($0).mp4")!)
            },
            fetchedAt: Date(timeIntervalSinceReferenceDate: 1_000)
        )
    }

    private func guide(_ title: String) -> EPGData {
        let start = Date(timeIntervalSinceReferenceDate: 5_000)
        return EPGData(
            channels: ["news.fr": EPGChannel(id: "news.fr", displayNames: ["News"])],
            programs: ["news.fr": [EPGProgram(channelID: "news.fr", title: title, start: start, end: start.addingTimeInterval(60))]],
            fetchedAt: start
        )
    }

    func testAStoppedReadingGivesNoPartOfThePlaylist() async throws {
        let entries = (0..<5_000).map { "#EXTINF:6000 group-title=\"Movies\",Film \($0)\nhttps://example.com/\($0).mp4\n" }.joined()
        let data = Data(("#EXTM3U\n" + entries).utf8)
        let loader = PlaylistLoader(http: URLSessionHTTPClient(), localFileURL: { URL(fileURLWithPath: $0) })
        XCTAssertEqual(try loader.parse(data).movies.count, 5_000)
        let result = await stopped { try loader.parse(data) }
        XCTAssertThrowsError(try result.get()) { XCTAssertTrue($0 is CancellationError, "\($0)") }
        let read = await stopped { M3UParser.parse(data).entries.count }
        XCTAssertEqual(try read.get(), 0, "it does not go on to the end")
    }

    func testAStoppedSaveLeavesTheDocumentAsItWas() async throws {
        let store = FileStore(directory: folder)
        let (old, new) = (films(3), films(600))
        try store.save(old, name: "content")
        let catalogue = await stopped { try store.save(new, name: "content", stopsWhenCancelled: true) }
        XCTAssertThrowsError(try catalogue.get()) { XCTAssertTrue($0 is CancellationError, "\($0)") }
        XCTAssertEqual(store.load(PlaylistContent.self, name: "content"), old)

        let (first, second) = (guide("Morning"), guide("Evening"))
        try store.save(first, name: "epg")
        let programmes = await stopped { try store.save(second, name: "epg", stopsWhenCancelled: true) }
        XCTAssertThrowsError(try programmes.get()) { XCTAssertTrue($0 is CancellationError, "\($0)") }
        XCTAssertEqual(store.load(EPGData.self, name: "epg"), first)

        // Any other save goes on to its end, as before.
        let ordinary = await stopped { try store.save(new, name: "content") }
        XCTAssertNoThrow(try ordinary.get())
        XCTAssertEqual(store.load(PlaylistContent.self, name: "content"), new)
    }

    /// Written in pieces, the documents are the same.
    func testDocumentsWrittenInPiecesReadTheSame() throws {
        let store = FileStore(directory: folder)
        for content in [films(600), .empty] {
            try store.save(content, name: "content", stopsWhenCancelled: true)
            XCTAssertEqual(store.load(PlaylistContent.self, name: "content"), content)
        }
        try store.save(guide("Morning"), name: "epg", stopsWhenCancelled: true)
        XCTAssertEqual(store.load(EPGData.self, name: "epg"), guide("Morning"))
    }
}
