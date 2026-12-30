import AVFoundation
import XCTest
import IPTVCore
@testable import Ondo

/// A live channel the provider keeps closing (a short "subscription expired" clip, an empty body, a list that ends), or
/// that fails each time after opening, reconnects a few times after growing waits, then shows the error with Retry. It
/// reconnected at once, for as long as the player was open: its count of tries went back to nothing each time the stream
/// opened. No network: the addresses point at a closed local port.
@MainActor
final class LiveReconnectsTests: XCTestCase {
    private var controllers: [PlayerController] = []

    override func tearDown() async throws {
        for controller in controllers { controller.stop() }
        controllers = []
    }

    private func channel() -> PlaybackItem {
        PlaybackItem(reference: MediaReference(playlistID: UUID(), type: .live, itemID: "news"), title: "Test News",
                     streamURL: URL(string: "http://127.0.0.1:9/news.m3u8")!, isLive: true)
    }

    private func player(jitter: Double) -> PlayerController {
        let controller = PlayerController()
        controller.makeLiveReconnects = { LiveReconnects(jitter: { jitter }) }
        controllers.append(controller)
        return controller
    }

    /// The waits of `PlaybackRecovery`: 1 s doubled each time; then none, the error.
    func testTheWaitsGrowAndEnd() {
        var reconnects = LiveReconnects(jitter: { 1 })
        var waits: [Double] = []
        while let wait = reconnects.next() { waits.append(wait) }
        XCTAssertEqual(waits, [1, 2, 4, 8, 16])
        XCTAssertEqual(waits.count, LiveReconnects.limit)
        XCTAssertNil(reconnects.next(), "and none after")
    }

    /// A stream that opens and plays a few seconds each time (a clip) is no good stretch: the tries are kept. A minute of
    /// pictures moving in a row forgets them; a reconnection or a pause in the pictures starts the minute again.
    func testOnlyAGoodStretchOfPlaybackForgetsTheTries() {
        var reconnects = LiveReconnects(jitter: { 1 })
        var now = 0.0
        func plays(for seconds: Double) {
            let end = now + seconds
            while now < end {
                reconnects.moved(now: now)
                now += 0.25
            }
        }
        for _ in 0..<3 {
            plays(for: 5)
            _ = reconnects.next()
        }
        XCTAssertEqual(reconnects.count, 3, "opened and played each time: still counted")
        plays(for: 40)
        now += LiveReconnects.gap + 1
        plays(for: 40)
        XCTAssertEqual(reconnects.count, 3, "two stretches of 40 s with a stall between")
        plays(for: 30)
        XCTAssertEqual(reconnects.count, 0, "a minute in a row")
    }

    /// Every way a channel reconnects by itself goes through the bound, and the last ends on the error with Retry;
    /// Retry starts the tries again.
    func testAChannelThatKeepsStoppingEndsOnTheErrorWithRetry() throws {
        // Waits far longer than the test: nothing opens again meanwhile.
        let controller = player(jitter: 1_000)
        controller.load(channel())
        var waits: [Double] = []
        for _ in 0..<LiveReconnects.limit {
            waits.append(try XCTUnwrap(controller.reconnectLive()))
            XCTAssertEqual(controller.state, .loading, "no error yet")
            XCTAssertNil(controller.player.currentItem, "the connection is closed during the wait")
        }
        XCTAssertEqual(waits, [1_000, 2_000, 4_000, 8_000, 16_000])
        XCTAssertNil(controller.reconnectLive())
        guard case .failed(let message, _) = controller.state else { return XCTFail("the error with Retry: \(controller.state)") }
        XCTAssertEqual(message, String(localized: "This channel keeps stopping: the provider may have closed it, or the connection limit is reached."))
        controller.retry()
        XCTAssertEqual(controller.state, .loading)
        XCTAssertEqual(controller.liveReconnects.count, 0, "Retry: the tries from nothing")
        // A film is never reconnected this way.
        controller.load(PlaybackItem(reference: MediaReference(playlistID: UUID(), type: .movie, itemID: "f"), title: "Glass City",
                                     streamURL: URL(string: "http://127.0.0.1:9/f.mp4")!, isLive: false))
        XCTAssertNil(controller.reconnectLive())
        XCTAssertEqual(controller.liveReconnects.count, 0)
    }

    /// Over AirPlay or in picture in picture, the wait keeps the player and its item (closing them would end AirPlay
    /// or close the window for the whole wait), paused; the waits stay bounded. Elsewhere what plays is closed.
    func testAirPlayAndPictureInPictureKeepThePlayerDuringTheWait() throws {
        let controller = player(jitter: 1_000)
        controller.showsElsewhereForTests = true
        controller.load(channel())
        let item = try XCTUnwrap(controller.player.currentItem)
        XCTAssertEqual(controller.reconnectLive(), 1_000)
        XCTAssertTrue(controller.player.currentItem === item, "the item stays")
        XCTAssertEqual(controller.player.rate, 0, "paused")
        XCTAssertEqual(controller.state, .loading)
        for _ in 1..<LiveReconnects.limit { XCTAssertNotNil(controller.reconnectLive()) }
        XCTAssertNil(controller.reconnectLive(), "bounded all the same")
        guard case .failed = controller.state else { return XCTFail("the error with Retry: \(controller.state)") }
        XCTAssertTrue(controller.player.currentItem === item, "still shown where it was")
        // On the device's own screen: closed during the wait.
        controller.showsElsewhereForTests = false
        controller.retry()
        XCTAssertNotNil(controller.reconnectLive())
        XCTAssertNil(controller.player.currentItem)
    }

    /// The provider ends the live stream each time it opens: the player gives up after a handful of reconnections, on
    /// the error, instead of opening it again for as long as it stays open.
    func testALiveStreamThatEndsEachTimeIsNotOpenedForever() async throws {
        let controller = player(jitter: 0.001)
        controller.load(channel())
        var ends = 0
        for _ in 0..<500 {
            if case .failed = controller.state { break }
            if let item = controller.player.currentItem {
                ends += 1
                NotificationCenter.default.post(name: AVPlayerItem.didPlayToEndTimeNotification, object: item)
            }
            try await Task.sleep(for: .milliseconds(10))
        }
        guard case .failed = controller.state else { return XCTFail("still reconnecting after \(ends) ends: \(controller.state)") }
        let reconnections = controller.log.entries.filter { $0.event.hasPrefix("live reconnection ") }.count
        XCTAssertEqual(reconnections, LiveReconnects.limit)
        XCTAssertTrue(controller.log.entries.contains { $0.event.hasPrefix("live reconnections: gave up") })
    }
}
