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

    /// The error AVPlayer reports for the item playing, as its notification brings it (`handleFailure`).
    private func fail(_ controller: PlayerController) {
        guard let item = controller.player.currentItem else { return XCTFail("nothing plays") }
        NotificationCenter.default.post(name: AVPlayerItem.failedToPlayToEndTimeNotification, object: item)
    }

    /// Before the fix a channel that failed in picture in picture (or on a TV) moved on to its `.ts` address, which VLC
    /// plays: the player was emptied, and picture in picture ended the session.
    func testAFailureShownElsewhereNeverHandsTheChannelToVLC() async throws {
        let controller = player(jitter: 1_000)
        var item = channel()
        item.fallbackURLs = [URL(string: "http://127.0.0.1:9/news.ts")!]
        controller.showsElsewhereForTests = true
        controller.load(item)
        let playing = try XCTUnwrap(controller.player.currentItem)
        fail(controller)
        for _ in 0..<200 where controller.liveReconnects.count == 0 { try await Task.sleep(for: .milliseconds(10)) }
        XCTAssertEqual(controller.liveReconnects.count, 1, "it waits to reconnect")
        XCTAssertEqual(controller.activeEngine, .apple)
        XCTAssertFalse(controller.forceVLCForItem)
        XCTAssertTrue(controller.player.currentItem === playing, "the item stays: picture in picture hangs on it")
        XCTAssertEqual(controller.state, .loading)
    }

    /// The same when VLC's address comes first (it failed, and AVPlayer plays the second): the reconnections open the one
    /// AVPlayer plays, to the error.
    func testReconnectionsShownElsewherePassOverTheAddressesOfVLC() async throws {
        let controller = player(jitter: 0.001)
        var item = channel()
        item.streamURL = URL(string: "http://127.0.0.1:9/news.ts")!
        item.fallbackURLs = [URL(string: "http://127.0.0.1:9/news.m3u8")!]
        controller.load(item)
        controller.candidateIndex = 1
        controller.loadCurrentCandidate()
        controller.showsElsewhereForTests = true
        XCTAssertEqual(controller.nextCandidate(from: 0), 1)
        for _ in 0..<500 {
            if case .failed = controller.state { break }
            XCTAssertEqual(controller.activeEngine, .apple)
            fail(controller)
            try await Task.sleep(for: .milliseconds(10))
        }
        guard case .failed = controller.state else { return XCTFail("still reconnecting: \(controller.state)") }
        XCTAssertEqual(controller.activeEngine, .apple)
        XCTAssertNotNil(controller.player.currentItem)
        XCTAssertEqual(controller.liveReconnects.count, LiveReconnects.limit)
        // Back in the app, every address counts again.
        controller.showsElsewhereForTests = false
        XCTAssertEqual(controller.nextCandidate(from: 0), 0)
    }

    /// Before the fix a reconnection played a channel paused by the viewer, the sleep timer or a cast.
    func testAPausedChannelStaysPausedThroughAReconnection() async throws {
        let pauses: [(String, (PlayerController) -> Void)] = [("viewer or cast", { $0.pause() }), ("sleep timer", { $0.sleepTimeUp() })]
        for (name, pause) in pauses {
            let controller = player(jitter: 0.001)
            controller.load(channel())
            pause(controller)
            XCTAssertNotNil(controller.reconnectLive())
            XCTAssertFalse(controller.playsWhenReady, name)
            XCTAssertEqual(controller.state, .paused, name)
            for _ in 0..<200 where controller.player.currentItem == nil { try await Task.sleep(for: .milliseconds(10)) }
            XCTAssertEqual(controller.player.rate, 0, name)
            XCTAssertFalse(controller.playsWhenReady, name)
            controller.stop()
        }
        // A channel that plays goes on playing.
        let controller = player(jitter: 1_000)
        controller.load(channel())
        XCTAssertNotNil(controller.reconnectLive())
        XCTAssertTrue(controller.playsWhenReady)
        XCTAssertEqual(controller.state, .loading)
    }

    // MARK: Automatic reconnection off

    private func assertStopped(_ controller: PlayerController, _ place: String) {
        guard case .failed(let message, _) = controller.state else { return XCTFail("\(place): the error with Try Again, not \(controller.state)") }
        XCTAssertEqual(message, String(localized: "This channel stopped: the provider may have closed it, or the connection limit is reached."), place)
        XCTAssertEqual(controller.liveReconnects.count, 0, place)
    }

    /// Before the fix AVPlayer reconnected a channel the provider closed whatever the setting said.
    func testWithReconnectionOffAChannelThatEndsShowsTheError() async throws {
        let controller = player(jitter: 1_000)
        controller.autoRetry = false
        controller.load(channel())
        let item = try XCTUnwrap(controller.player.currentItem)
        NotificationCenter.default.post(name: AVPlayerItem.didPlayToEndTimeNotification, object: item)
        for _ in 0..<200 {
            if case .failed = controller.state { break }
            try await Task.sleep(for: .milliseconds(10))
        }
        assertStopped(controller, "AVPlayer")
        controller.retry()
        XCTAssertEqual(controller.state, .loading, "Try Again opens it")
    }

    #if canImport(VLCKitSPM)
    /// Before the fix a channel VLC saw closed, or stalled, kept its spinner for good with the setting off.
    func testWithReconnectionOffAChannelOfVLCThatStopsShowsTheError() throws {
        func opened(retries: Bool) -> PlayerController {
            let controller = player(jitter: 1_000)
            controller.autoRetry = retries
            // Not automatic: a stall would lengthen the buffer the whole app keeps.
            controller.liveBufferSetting = 5
            var item = channel()
            item.streamURL = URL(string: "http://127.0.0.1:9/news.ts")!
            controller.load(item)
            controller.state = .playing
            return controller
        }
        let closed = opened(retries: false)
        XCTAssertEqual(closed.activeEngine, .vlc)
        closed.vlcBackend?.onEvent?(.ended)
        assertStopped(closed, "closed")

        // Plays five seconds, then nothing comes for `seconds`.
        func stall(_ controller: PlayerController, for seconds: Double) {
            var clock = 0.0
            var media = 0.0
            var bytes = 0
            while clock < 5 + seconds, controller.state == .playing {
                if clock < 5 {
                    media += 0.5
                    bytes += 100_000
                }
                controller.record(PlaybackSample(clock: clock, mediaTime: media, receivedBytes: bytes, consumedBytes: bytes,
                                                 displayedPictures: Int(media * 25), lostPictures: 0, isPlaying: true))
                clock += 0.5
            }
        }
        let stalled = opened(retries: false)
        stall(stalled, for: 20)
        XCTAssertEqual(stalled.state, .playing, "a stop often ends by itself, and nothing would open it again")
        let stalledForGood = opened(retries: false)
        stall(stalledForGood, for: 40)
        assertStopped(stalledForGood, "stalled")
        // On, it reconnects after 12 s as before.
        let reconnects = opened(retries: true)
        stall(reconnects, for: 20)
        XCTAssertEqual(reconnects.liveReconnects.count, 1)
    }
    #endif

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
