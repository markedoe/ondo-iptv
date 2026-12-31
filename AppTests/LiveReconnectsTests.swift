import AVFoundation
import XCTest
import IPTVCore
@testable import Ondo

/// A live channel the provider keeps closing (a short "subscription expired" clip, an empty body, a list that ends), or
/// that fails each time after opening, reconnects a few times, at once then after growing waits, then shows the error with Retry. It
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

    /// `used`: reconnections already made (the first waits for nothing).
    private func player(jitter: Double, used: Int = 0) -> PlayerController {
        let controller = PlayerController()
        controller.makeLiveReconnects = {
            var reconnects = LiveReconnects(jitter: { jitter })
            for _ in 0..<used { _ = reconnects.next() }
            return reconnects
        }
        controllers.append(controller)
        return controller
    }

    /// At once (a short drop costs the viewer no wait), then 1 s doubled each time; then none, the error. As on Android.
    func testTheWaitsGrowAndEnd() {
        var reconnects = LiveReconnects(jitter: { 1 })
        var waits: [Double] = []
        while let wait = reconnects.next() { waits.append(wait) }
        XCTAssertEqual(waits, [0, 1, 2, 4, 8])
        XCTAssertEqual(waits.count, LiveReconnects.limit)
        XCTAssertNil(reconnects.next(), "and none after")
        // Another address has its own, within the channel's; the wait goes on from where it was.
        waits = []
        for _ in 0..<5 {
            if let wait = reconnects.next(changingAddress: true) { waits.append(wait) }
            while let wait = reconnects.next() { waits.append(wait) }
        }
        XCTAssertEqual(waits, [8, 8, 8, 8, 8])
        XCTAssertEqual(reconnects.total, LiveReconnects.totalLimit)
        XCTAssertNil(reconnects.next(changingAddress: true), "nor another address")
    }

    /// Before the fix a channel its provider kept closing went back to its first address each time.
    func testAnAddressClosedTwiceGivesWayToTheNextWhichHasItsOwnReconnections() {
        let controller = player(jitter: 1_000)
        var item = channel()
        item.fallbackURLs = [URL(string: "http://127.0.0.1:9/backup.m3u8")!]
        controller.load(item)
        var waits: [Double] = []
        var addresses: [Int] = []
        while let wait = controller.reconnectLive() {
            waits.append(wait)
            addresses.append(controller.candidateIndex)
        }
        XCTAssertEqual(waits, [0, 1_000, 2_000, 4_000, 8_000, 8_000, 8_000], "a change of address waits its turn")
        XCTAssertEqual(addresses, [0, 1, 1, 1, 1, 1, 1])
        XCTAssertTrue(controller.isFailed)
        // Every address failed: from the first.
        controller.retry()
        controller.candidateIndex = 1
        XCTAssertNotNil(controller.reconnectLive(failure: ("Playback failed.", .provider)))
        XCTAssertEqual(controller.candidateIndex, 0)
    }

    /// The connection limit reached: one address opens and closes at once, the other answers 403. Before the fix each change
    /// of address was made at once and started the waits again, and the first address was left after one close: 22
    /// openings in a row with no wait.
    /// The same sequence as Android's `twoAddressesThatCloseAndFailInTurnWaitLongerEachTime`.
    func testTwoAddressesThatCloseAndFailInTurnWaitLongerEachTime() async throws {
        let controller = player(jitter: 1_000)
        controller.enginePreference = .apple
        var item = channel()
        item.fallbackURLs = [URL(string: "http://127.0.0.1:9/backup.m3u8")!]
        controller.load(item)
        var addresses = [controller.candidateIndex]
        while !controller.isFailed, addresses.count < 50 {
            // Closed on the first address, refused on the second.
            if controller.candidateIndex == 0 {
                controller.reconnectLive()
            } else {
                fail(controller)
                try await settle { controller.player.currentItem == nil }
            }
            guard !controller.isFailed else { break }
            XCTAssertEqual(controller.recoveryNotice, .reconnecting(attempt: addresses.count, of: LiveReconnects.totalLimit))
            addresses.append(controller.candidateIndex)
            // The wait is over.
            controller.loadCurrentCandidate()
        }
        XCTAssertTrue(controller.isFailed)
        XCTAssertNil(controller.recoveryNotice)
        XCTAssertEqual(addresses, [0, 0, 1, 0, 0, 1, 0, 0, 1, 0, 0], "two closes each time before the first address is left")
        let waits = controller.log.entries.filter { $0.event.hasPrefix("live reconnection ") }.compactMap { entry in
            entry.event.components(separatedBy: " in ").last.flatMap { Double($0.replacingOccurrences(of: " s", with: "")) }
        }
        XCTAssertEqual(waits, [0, 1_000, 2_000, 4_000] + Array(repeating: 8_000, count: 6), "only the first at once")
    }

    /// The first walk through the addresses of a channel is no reconnection: it waits for nothing. Once it played, an
    /// error that leads to another address counts.
    func testAnErrorLeadsToTheNextAddressAtOnceUntilTheChannelPlayed() {
        var item = channel()
        item.fallbackURLs = [URL(string: "http://127.0.0.1:9/backup.m3u8")!]
        let first = player(jitter: 1_000)
        first.load(item)
        first.moveOn(to: 1, after: ("Playback failed.", .provider))
        XCTAssertEqual(first.candidateIndex, 1)
        XCTAssertEqual(first.liveReconnects.total, 0)
        XCTAssertNotNil(first.player.currentItem, "opened at once")
        XCTAssertNil(first.recoveryNotice, "nothing to say")

        let played = player(jitter: 1_000, used: 1)
        played.load(item)
        played.liveReconnects.moved(now: played.clock)
        played.moveOn(to: 1, after: ("Playback failed.", .provider))
        XCTAssertEqual(played.candidateIndex, 1)
        XCTAssertEqual(played.liveReconnects.total, 2)
        XCTAssertNil(played.player.currentItem, "it waits")
        XCTAssertEqual(played.state, .loading)
    }

    /// The line on screen counts the reconnections of a channel with one address out of 5, and goes when it plays, fails or
    /// is tried again.
    func testTheLineOnScreenSaysTheReconnections() {
        let controller = player(jitter: 1_000)
        controller.load(channel())
        controller.reconnectLive()
        controller.reconnectLive()
        XCTAssertEqual(controller.recoveryNotice, .reconnecting(attempt: 2, of: 5))
        controller.sampleLive()
        XCTAssertNotNil(controller.recoveryNotice, "still waiting")
        controller.state = .playing
        controller.sampleLive()
        XCTAssertNil(controller.recoveryNotice)
        while controller.reconnectLive() != nil {}
        XCTAssertNil(controller.recoveryNotice, "the error says it")
        controller.retry()
        controller.reconnectLive()
        XCTAssertEqual(controller.recoveryNotice, .reconnecting(attempt: 1, of: 5))
        controller.retry()
        XCTAssertNil(controller.recoveryNotice)
    }

    /// Each opening can take long to fail: a minute without a moving picture ends them all on the error. A pause and the
    /// time suspended do not count.
    func testAMinuteWithoutAMovingPictureShowsTheError() {
        let controller = player(jitter: 1_000)
        controller.load(channel())
        func pass(_ seconds: Double, moving: Bool = false) {
            for _ in 0..<Int(seconds * 2) where !controller.isFailed {
                controller.playbackStart = controller.playbackStart.addingTimeInterval(-0.5)
                if moving { controller.liveReconnects.moved(now: controller.clock) }
                controller.sampleLive()
            }
        }
        pass(120)
        XCTAssertFalse(controller.isFailed, "nothing stopped yet")
        XCTAssertNotNil(controller.reconnectLive())
        pass(50)
        XCTAssertNotNil(controller.reconnectLive())
        controller.playsWhenReady = false
        pass(120)
        controller.playsWhenReady = true
        controller.playbackStart = controller.playbackStart.addingTimeInterval(-600)
        pass(5)
        XCTAssertFalse(controller.isFailed, "paused and suspended: not counted")
        // The pictures moved: the next stop has its own minute.
        pass(1, moving: true)
        XCTAssertNotNil(controller.reconnectLive())
        pass(50)
        XCTAssertFalse(controller.isFailed)
        pass(12)
        XCTAssertTrue(controller.isFailed)
        controller.retry()
        XCTAssertEqual(controller.state, .loading)
        pass(120)
        XCTAssertFalse(controller.isFailed, "Try Again starts from nothing")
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
        XCTAssertEqual(waits, [0, 1_000, 2_000, 4_000, 8_000])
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
        XCTAssertEqual(controller.reconnectLive(), 0)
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
        let controller = player(jitter: 1_000, used: 1)
        var item = channel()
        item.fallbackURLs = [URL(string: "http://127.0.0.1:9/news.ts")!]
        controller.showsElsewhereForTests = true
        controller.load(item)
        controller.itemPlayed = true
        let playing = try XCTUnwrap(controller.player.currentItem)
        fail(controller)
        for _ in 0..<200 where controller.liveReconnects.count < 2 { try await Task.sleep(for: .milliseconds(10)) }
        XCTAssertEqual(controller.liveReconnects.count, 2, "it waits to reconnect")
        XCTAssertEqual(controller.activeEngine, .apple)
        XCTAssertFalse(controller.forceVLCForItem)
        XCTAssertTrue(controller.player.currentItem === playing, "the item stays: picture in picture hangs on it")
        XCTAssertEqual(controller.state, .loading)
    }

    #if canImport(VLCKitSPM)
    /// Tells where the object it is attached to was released.
    private final class ReleaseWitness {
        private let released: @Sendable (Bool) -> Void
        init(_ released: @escaping @Sendable (Bool) -> Void) { self.released = released }
        deinit { released(Thread.isMainThread) }
    }

    /// VLC's player waits for its closing thread when it is released, for good if that thread had not started: a channel
    /// closed as soon as it opened froze the app. It was released at once, on the main thread.
    func testAChannelOfVLCClosedAtOnceIsReleasedLaterAwayFromTheMainThread() async throws {
        let released = expectation(description: "released")
        nonisolated(unsafe) var onMain: Bool?
        var key: UInt8 = 0
        weak var player: AnyObject?
        autoreleasepool {
            var backend: VLCBackend? = VLCBackend()
            player = backend?.player
            let witness = ReleaseWitness { main in
                onMain = main
                released.fulfill()
            }
            if let player { objc_setAssociatedObject(player, &key, witness, .OBJC_ASSOCIATION_RETAIN) }
            backend?.load(url: URL(string: "http://127.0.0.1:9/news.ts")!, headers: HTTPHeaders(), startPosition: nil, isLive: true, caching: 1)
            backend?.stop()
            backend = nil
        }
        XCTAssertNotNil(player, "kept while its thread finishes")
        await fulfillment(of: [released], timeout: 30)
        XCTAssertEqual(onMain, false)
    }

    /// The next channel, chosen in picture in picture, may be one only VLC plays: until it has played, VLC gets it. It
    /// retried, then showed the error.
    func testAChannelThatNeverPlayedGoesToVLCEvenInPictureInPicture() async throws {
        let controller = player(jitter: 1_000)
        var item = channel()
        item.fallbackURLs = [URL(string: "http://127.0.0.1:9/news.ts")!]
        controller.showsElsewhereForTests = true
        controller.load(item)
        fail(controller)
        func opened() -> Bool { controller.log.entries.contains { $0.event.contains("with VLC") } }
        for _ in 0..<200 where !opened() { try await Task.sleep(for: .milliseconds(10)) }
        XCTAssertTrue(opened())
    }
    #endif

    // MARK: Play and pause from outside the app's player

    /// A minute of silence, which AVPlayer really plays: its rate and its notifications cannot be faked.
    private func silence(live: Bool) throws -> PlaybackItem {
        let rate: UInt32 = 8_000
        let size = rate * 2 * 60
        var data = Data()
        func add<T: FixedWidthInteger>(_ value: T) { withUnsafeBytes(of: value.littleEndian) { data.append(contentsOf: $0) } }
        data.append(Data("RIFF".utf8))
        add(size + 36)
        data.append(Data("WAVEfmt ".utf8))
        add(UInt32(16))
        add(UInt16(1))
        add(UInt16(1))
        add(rate)
        add(rate * 2)
        add(UInt16(2))
        add(UInt16(16))
        data.append(Data("data".utf8))
        add(size)
        data.append(Data(count: Int(size)))
        let file = FileManager.default.temporaryDirectory.appendingPathComponent("OndoSilence-\(UUID().uuidString).wav")
        try data.write(to: file)
        addTeardownBlock { try? FileManager.default.removeItem(at: file) }
        return PlaybackItem(reference: MediaReference(playlistID: UUID(), type: live ? .live : .movie, itemID: "silence"), title: "Silence",
                            streamURL: file, isLive: live)
    }

    private func settle(_ done: () -> Bool) async throws {
        for _ in 0..<1_000 where !done() { try await Task.sleep(for: .milliseconds(10)) }
    }

    private func playSilence(_ controller: PlayerController, live: Bool) async throws {
        controller.load(try silence(live: live))
        try await settle { controller.state == .playing && controller.itemPlayed }
        guard controller.itemPlayed else { throw XCTSkip("AVPlayer does not play a local file here: \(controller.state)") }
    }

    /// AVKit drives the AVPlayer itself from the picture in picture window. Before the fix a channel paused in the app and
    /// played there reconnected paused, and one paused there reconnected playing.
    func testAReconnectionFollowsThePlayAndPauseOfPictureInPicture() async throws {
        let controller = player(jitter: 1_000, used: 1)
        try await playSilence(controller, live: true)
        controller.pause()
        controller.player.play()
        try await settle { controller.playsWhenReady }
        XCTAssertTrue(controller.playsWhenReady, "Play in the window")
        XCTAssertNotNil(controller.reconnectLive())
        XCTAssertEqual(controller.state, .loading)

        try await playSilence(controller, live: true)
        controller.player.pause()
        try await settle { !controller.playsWhenReady }
        XCTAssertFalse(controller.playsWhenReady, "Pause in the window")
        XCTAssertNotNil(controller.reconnectLive())
        XCTAssertEqual(controller.state, .paused)
    }

    /// The pauses the player makes for itself, and the end of the stream, are not the viewer's.
    func testThePlayersOwnPausesAreNotTheViewers() async throws {
        for elsewhere in [false, true] {
            let controller = player(jitter: 1_000, used: 1)
            controller.showsElsewhereForTests = elsewhere
            try await playSilence(controller, live: true)
            XCTAssertNotNil(controller.reconnectLive())
            try await Task.sleep(for: .milliseconds(300))
            XCTAssertTrue(controller.playsWhenReady, "elsewhere: \(elsewhere)")
            XCTAssertEqual(controller.state, .loading)
        }
        let controller = player(jitter: 1_000, used: 1)
        try await playSilence(controller, live: true)
        await controller.player.seek(to: CMTime(seconds: 59.5, preferredTimescale: 600))
        try await settle { controller.liveReconnects.count == 2 }
        XCTAssertEqual(controller.liveReconnects.count, 2, "the stream ended")
        XCTAssertTrue(controller.playsWhenReady)
    }

    /// AVPlayer tells a rate late: the play of the opening that failed, heard once the error shows, was taken for the
    /// viewer's Play in the window. It tried again from nothing each time, so the channel could open for ever.
    func testALateRateOverTheErrorIsNoTryAgain() async throws {
        let controller = player(jitter: 1_000, used: LiveReconnects.limit)
        controller.showsElsewhereForTests = true
        controller.lateRateSeconds = 3_600
        try await playSilence(controller, live: true)
        XCTAssertNil(controller.reconnectLive(), "given up")
        XCTAssertTrue(controller.isFailed)
        let told = expectation(forNotification: AVPlayer.rateDidChangeNotification, object: controller.player)
        told.assertForOverFulfill = false
        controller.player.play()
        await fulfillment(of: [told], timeout: 10)
        try await Task.sleep(for: .milliseconds(200))
        XCTAssertTrue(controller.isFailed, "the error stays")
        XCTAssertFalse(controller.log.entries.contains { $0.event == "reconnect" })
    }

    /// Before the fix a film that gave up in picture in picture kept its error, and saved no progress, when Play in the
    /// window played the item held there.
    func testPlayInPictureInPictureAfterGivingUpTriesAgain() async throws {
        let controller = player(jitter: 1)
        controller.monitorsNetwork = false
        controller.showsElsewhereForTests = true
        controller.recoverySleep = { _ in }
        var saved = 0
        controller.onProgress = { _, _, _, _ in saved += 1 }
        try await playSilence(controller, live: false)
        for _ in 0..<6 where !controller.isFailed {
            controller.recoveryTask?.cancel()
            controller.recoveryOpened()
            _ = controller.recover(from: .connection, saying: ("Network problem", .network))
        }
        XCTAssertTrue(controller.isFailed)
        let held = try XCTUnwrap(controller.player.currentItem)
        controller.player.play()
        try await settle { controller.state == .playing && controller.player.currentItem !== held }
        XCTAssertEqual(controller.state, .playing, "the error is gone")
        XCTAssertFalse(controller.player.currentItem === held, "opened again")
        let position = controller.currentTime
        try await settle { controller.currentTime > position + 0.3 }
        saved = 0
        controller.pause()
        XCTAssertEqual(saved, 1, "the progress is saved again")
    }

    /// The same when VLC's address comes first (it failed, and AVPlayer plays the second): the reconnections open the one
    /// AVPlayer plays, to the error.
    func testReconnectionsShownElsewherePassOverTheAddressesOfVLC() async throws {
        let controller = player(jitter: 0.001)
        // However slow the machine, the rate of an opening that failed is not the viewer's Play.
        controller.lateRateSeconds = 3_600
        var item = channel()
        item.streamURL = URL(string: "http://127.0.0.1:9/news.ts")!
        item.fallbackURLs = [URL(string: "http://127.0.0.1:9/news.m3u8")!]
        controller.load(item)
        controller.candidateIndex = 1
        controller.loadCurrentCandidate()
        controller.itemPlayed = true
        controller.showsElsewhereForTests = true
        XCTAssertEqual(controller.nextCandidate(from: 0), 1)
        for _ in 0..<500 {
            if case .failed = controller.state { break }
            XCTAssertEqual(controller.activeEngine, .apple)
            fail(controller)
            try await Task.sleep(for: .milliseconds(10))
        }
        let log = controller.log.entries.map(\.event)
        guard case .failed = controller.state else { return XCTFail("still reconnecting: \(controller.state), \(log.suffix(40))") }
        XCTAssertFalse(log.contains("reconnect"), "nobody pressed Try Again")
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
