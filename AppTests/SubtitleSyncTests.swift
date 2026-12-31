import XCTest
import IPTVCore
@testable import Ondo

/// Subtitles on time, and moved by the viewer when their file is not (docs/TRACKS.md, "Subtitle sync").
@MainActor
final class SubtitleSyncTests: XCTestCase {
    private var controllers: [PlayerController] = []
    private var root: URL!
    private let playlist = UUID()

    override func setUp() async throws {
        root = FileManager.default.temporaryDirectory.appendingPathComponent("OndoSubtitles-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
    }

    override func tearDown() async throws {
        for controller in controllers { controller.stop() }
        controllers = []
        try? FileManager.default.removeItem(at: root)
    }

    private func film(_ id: String = "m1") -> PlaybackItem {
        PlaybackItem(reference: MediaReference(playlistID: playlist, type: .movie, itemID: id), title: "Glass City",
                     streamURL: URL(string: "http://127.0.0.1:9/\(id).mp4")!, isLive: false)
    }

    private func episode(_ id: String) -> PlaybackItem {
        PlaybackItem(reference: MediaReference(playlistID: playlist, type: .series, itemID: "s1", episodeID: id), title: "Series",
                     streamURL: URL(string: "http://127.0.0.1:9/\(id).mp4")!, isLive: false)
    }

    private func player(_ model: AppModel? = nil) -> PlayerController {
        let controller = PlayerController()
        controller.monitorsNetwork = false
        controllers.append(controller)
        if let model {
            controller.keptSubtitleOffset = { model.subtitleOffset(for: $0, sourceID: $1, file: $2) }
            controller.onSubtitleOffset = { model.rememberSubtitleOffset($3, for: $0, sourceID: $1, file: $2) }
        }
        return controller
    }

    /// One line, from 10 s to 12 s.
    private let file = Data("1\n00:00:10,000 --> 00:00:12,000\nHello\n".utf8)

    /// The engines tell the time four times a second. Before the fix a line waited for the next time told, up to a
    /// quarter of a second after it was due.
    func testALineShowsAndGoesBetweenTwoTimesTold() async throws {
        let controller = player()
        controller.load(film())
        XCTAssertTrue(controller.loadExternalSubtitles(data: file, name: "film.srt"))
        var clock = 9.95
        controller.subtitleClockForTests = { clock }
        controller.state = .playing
        controller.updateSubtitleLine()
        XCTAssertNil(controller.currentExternalCue)
        // No engine tells anything from here on.
        clock = 10
        for _ in 0..<100 where controller.currentExternalCue == nil { try await Task.sleep(for: .milliseconds(10)) }
        XCTAssertEqual(controller.currentExternalCue?.text, "Hello")
        clock = 11.95
        controller.state = .playing
        controller.updateSubtitleLine()
        clock = 12
        for _ in 0..<100 where controller.currentExternalCue != nil { try await Task.sleep(for: .milliseconds(10)) }
        XCTAssertNil(controller.currentExternalCue)
    }

    /// Later when positive, by tenths, within a minute, at once.
    func testMovingTheSubtitlesOfAFile() {
        let controller = player()
        controller.load(film())
        XCTAssertTrue(controller.loadExternalSubtitles(data: file, name: "film.srt"))
        controller.subtitleClockForTests = { 9.8 }
        controller.updateSubtitleLine()
        XCTAssertNil(controller.currentExternalCue)
        for _ in 0..<3 { controller.moveSubtitles(by: -0.1) }
        XCTAssertEqual(controller.subtitleOffset, -0.3)
        XCTAssertEqual(controller.currentExternalCue?.text, "Hello", "earlier")
        controller.subtitleClockForTests = { 12.1 }
        controller.setSubtitleOffset(0.2)
        XCTAssertEqual(controller.currentExternalCue?.text, "Hello", "later")
        controller.setSubtitleOffset(0)
        XCTAssertNil(controller.currentExternalCue)
        controller.setSubtitleOffset(500)
        XCTAssertEqual(controller.subtitleOffset, 60)
        XCTAssertEqual(controller.vlcSubtitleOffset, 0, "VLC does not draw the file: it is told nothing")
    }

    /// Only where it moves something: not the subtitles AVPlayer draws, nor when none shows.
    func testItIsOfferedOnlyWhereItWorks() {
        XCTAssertEqual(PlayerController.subtitleOffsetRange(file: true, engine: .apple, track: false), -60...60)
        XCTAssertEqual(PlayerController.subtitleOffsetRange(file: true, engine: .vlc, track: false), -60...60)
        XCTAssertEqual(PlayerController.subtitleOffsetRange(file: false, engine: .vlc, track: true), -10...60)
        XCTAssertNil(PlayerController.subtitleOffsetRange(file: false, engine: .vlc, track: false))
        XCTAssertNil(PlayerController.subtitleOffsetRange(file: false, engine: .apple, track: true))
        let controller = player()
        controller.load(film())
        XCTAssertNil(controller.subtitleOffsetRange)
        controller.setSubtitleOffset(1)
        XCTAssertEqual(controller.subtitleOffset, 0)
    }

    /// Kept for the film and the file it was set for, found again next time; another film starts in sync.
    func testTheOffsetIsFoundAgain() async throws {
        let model = AppModel(storageRoot: root, secrets: InMemorySecretStore(), reminderScheduler: InMemoryReminderScheduler())
        await model.bootstrap()
        let controller = player(model)
        controller.load(film())
        XCTAssertTrue(controller.loadExternalSubtitles(data: file, name: "film.srt"))
        controller.setSubtitleOffset(1.5)
        // The next film, before the second it waits to be kept: it is kept, for the first one.
        controller.load(film("m2"))
        XCTAssertEqual(controller.subtitleOffset, 0)
        XCTAssertTrue(controller.loadExternalSubtitles(data: file, name: "film.srt"))
        XCTAssertEqual(controller.subtitleOffset, 0, "a new film starts in sync")
        controller.stop()

        let again = player(model)
        again.load(film())
        XCTAssertEqual(again.subtitleOffset, 0, "the film's own subtitles were not moved")
        XCTAssertTrue(again.loadExternalSubtitles(data: file, name: "film.srt"))
        XCTAssertEqual(again.subtitleOffset, 1.5)
        XCTAssertTrue(again.loadExternalSubtitles(data: file, name: "other.srt"))
        XCTAssertEqual(again.subtitleOffset, 0, "another file has its own timing")
        again.removeExternalSubtitles()
        XCTAssertNil(again.currentExternalCue)
    }

    func testEachEpisodeAndEachVersionHasItsOwn() async throws {
        let model = AppModel(storageRoot: root, secrets: InMemorySecretStore(), reminderScheduler: InMemoryReminderScheduler())
        await model.bootstrap()
        model.rememberSubtitleOffset(0.4, for: episode("e1"), sourceID: nil, file: nil)
        XCTAssertEqual(model.subtitleOffset(for: episode("e1"), sourceID: nil, file: nil), 0.4)
        XCTAssertEqual(model.subtitleOffset(for: episode("e2"), sourceID: nil, file: nil), 0)
        // The version started is the same one named or not; a version switched to is itself when started from its page.
        model.rememberSubtitleOffset(2, for: film("4k"), sourceID: "hd", file: nil)
        XCTAssertEqual(model.subtitleOffset(for: film("4k"), sourceID: nil, file: nil), 0)
        XCTAssertEqual(model.subtitleOffset(for: film("4k"), sourceID: "4k", file: nil), 0)
        XCTAssertEqual(model.subtitleOffset(for: film("hd"), sourceID: nil, file: nil), 2)
        // A channel keeps nothing.
        let channel = PlaybackItem(reference: MediaReference(playlistID: playlist, type: .live, itemID: "news"), title: "Test News",
                                   streamURL: URL(string: "http://127.0.0.1:9/news.m3u8")!, isLive: true)
        model.rememberSubtitleOffset(2, for: channel, sourceID: nil, file: nil)
        XCTAssertEqual(model.subtitleOffset(for: channel, sourceID: nil, file: nil), 0)
    }

    /// Another version may be another cut. Before the fix the offset of the version left stayed on the one switched to.
    func testASwitchOfVersionLeavesTheOffsetBehind() {
        let controller = player()
        var kept: [String: Double] = [:]
        controller.keptSubtitleOffset = { kept["\($0.reference.itemID) \($1 ?? "-") \($2 ?? "-")"] ?? 0 }
        controller.onSubtitleOffset = { kept["\($0.reference.itemID) \($1 ?? "-") \($2 ?? "-")"] = $3 }
        controller.load(film("4k"))
        let original = PlaySource(id: "4k", label: "4K", streamURL: URL(string: "http://127.0.0.1:9/4k.mp4")!)
        let other = PlaySource(id: "hd", label: "HD", streamURL: URL(string: "http://127.0.0.1:9/hd.mp4")!, kind: .quality)
        controller.sources.known(original: original, others: [other])
        XCTAssertTrue(controller.loadExternalSubtitles(data: file, name: "film.srt"))
        controller.setSubtitleOffset(3)
        controller.sources.choose(other)
        XCTAssertEqual(controller.externalSubtitleName, "film.srt", "the file stays")
        XCTAssertEqual(controller.subtitleOffset, 0)
        XCTAssertEqual(kept, ["4k 4k film.srt": 3])
        controller.sources.back()
        XCTAssertEqual(controller.subtitleOffset, 3)
    }

    /// Before the fix the file's lines stayed over those of the track chosen.
    func testATrackChosenTakesTheFilesPlace() {
        let controller = player()
        controller.load(film())
        XCTAssertTrue(controller.loadExternalSubtitles(data: file, name: "film.srt"))
        controller.selectSubtitleTrack(MediaTrack(id: 0, name: "French", languageCode: "fr"))
        XCTAssertNil(controller.externalSubtitleName)
        XCTAssertTrue(controller.externalSubtitles.isEmpty)
    }

    func testTheOffsetInWords() {
        XCTAssertEqual(PlayerController.subtitleOffsetText(0), String(localized: "In sync"))
        let amount = 0.5.formatted(.number.precision(.fractionLength(1)))
        XCTAssertEqual(PlayerController.subtitleOffsetText(0.5), String(localized: "\(amount) s later"))
        XCTAssertEqual(PlayerController.subtitleOffsetText(-0.5), String(localized: "\(amount) s earlier"))
    }
}
