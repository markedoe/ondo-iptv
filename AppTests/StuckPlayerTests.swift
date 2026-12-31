import AVFoundation
import XCTest
import IPTVCore
@testable import Ondo

/// A player that should play, holds enough to, and stands still without an error. The same steps and times as Android's
/// `StuckPlayerTest`. No network: the addresses point at a closed local port.
@MainActor
final class StuckPlayerTests: XCTestCase {
    private var controllers: [PlayerController] = []

    override func tearDown() async throws {
        for controller in controllers { controller.stop() }
        controllers = []
    }

    private enum Surface: CaseIterable { case film, episode, replay, channel }

    private func item(_ surface: Surface, addresses: Int = 1) -> PlaybackItem {
        let type: ContentType = switch surface {
        case .film: .movie
        case .episode: .series
        case .replay, .channel: .live
        }
        let urls = (0..<addresses).compactMap { URL(string: "http://127.0.0.1:9/\($0).m3u8") }
        var item = PlaybackItem(reference: MediaReference(playlistID: UUID(), type: type, itemID: "test"), title: "Glass City",
                                streamURL: urls[0], isLive: surface == .channel)
        item.isCatchup = surface == .replay
        item.fallbackURLs = Array(urls.dropFirst())
        return item
    }

    private func player(_ surface: Surface, addresses: Int = 1, reconnects: Bool = true) -> PlayerController {
        let controller = PlayerController()
        controllers.append(controller)
        controller.makeRecovery = { PlaybackRecovery(jitter: { 1 }) }
        controller.monitorsNetwork = false
        controller.autoRetry = reconnects
        controller.enginePreference = .apple
        controller.load(item(surface, addresses: addresses))
        controller.state = .playing
        controller.currentTime = 900
        return controller
    }

    /// Half a second of a player whose picture stands still with 20 s loaded ahead: the watches told of it as
    /// PlayerController+Health does.
    private func halfStill(_ controller: PlayerController) {
        controller.playbackStart = controller.playbackStart.addingTimeInterval(-0.5)
        controller.sampleRecovery(receivedBytes: 1_000)
        if controller.recovery == nil {
            controller.watchStuck(StuckPlayer.Sample(clock: controller.clock, position: 900, ahead: 20, holdsEnough: true), seekable: true)
        }
    }

    private func steps(of controller: PlayerController) -> [String] {
        controller.log.entries.map(\.event).filter { $0.hasPrefix("stuck with") }.compactMap { $0.components(separatedBy: ": ").last }
    }

    /// Every kind of item: noticed within 15 s, whatever it is. Before the fix nothing ever noticed a replay, nor a channel
    /// whose clock stood still while AVPlayer said it played.
    func testAStuckPlayerIsNoticedOnEverySurface() {
        for surface in Surface.allCases {
            let controller = player(surface)
            func noticed() -> Bool { controller.recoveryNotice != nil || !steps(of: controller).isEmpty }
            // It played: the film's watch counts from its last move.
            controller.sampleRecovery(receivedBytes: 1_000)
            controller.currentTime += 1
            halfStill(controller)
            var waited = 0.0
            while !noticed(), waited < 60 {
                halfStill(controller)
                waited += 0.5
            }
            XCTAssertLessThanOrEqual(waited, 15, "\(surface)")
            XCTAssertGreaterThan(waited, 5, "\(surface): not at once")
        }
    }

    /// A small seek, a new player, the next address, then the error with Try Again.
    func testAChannelAndAReplayTakeTheStepsOneAfterTheOther() {
        for surface in [Surface.channel, .replay] {
            let controller = player(surface, addresses: 2)
            let first = controller.player.currentItem
            var times: [Double] = []
            var waited = 0.0
            while !controller.isFailed, waited < 120 {
                let before = steps(of: controller).count
                halfStill(controller)
                waited += 0.5
                guard steps(of: controller).count > before else { continue }
                times.append(waited)
                switch times.count {
                case 1: XCTAssertTrue(controller.player.currentItem === first, "\(surface): moved, not opened again")
                case 2:
                    XCTAssertFalse(controller.player.currentItem === first, "\(surface): a new player")
                    XCTAssertEqual(controller.candidateIndex, 0)
                case 3: XCTAssertEqual(controller.candidateIndex, 1, "\(surface)")
                default: break
                }
            }
            XCTAssertEqual(steps(of: controller), ["nudge", "newPlayer", "giveUp", "giveUp"], "\(surface)")
            // The first sample has nothing before it.
            XCTAssertEqual(times, [8.5, 13.5, 18.5, 23.5], "\(surface)")
            XCTAssertEqual(controller.state, .failed(message: String(localized: "Playback failed."), attribution: .app))
            controller.retry()
            XCTAssertEqual(controller.state, .loading)
            XCTAssertEqual(controller.stuckPlayer.steps, 0, "Try Again starts from nothing")
        }
    }

    /// Automatic reconnection off: nothing is opened again, the error follows the small seek.
    func testNothingIsOpenedAgainWithAutomaticReconnectionOff() {
        for surface in [Surface.channel, .replay] {
            let controller = player(surface, addresses: 2, reconnects: false)
            for _ in 0..<60 where !controller.isFailed { halfStill(controller) }
            XCTAssertTrue(controller.isFailed)
            XCTAssertEqual(steps(of: controller), ["nudge", "giveUp"], "\(surface)")
            XCTAssertEqual(controller.candidateIndex, 0)
        }
    }

    // MARK: The rule

    private func watch(_ stuck: inout StuckPlayer, from start: Double, seconds: Double, seekable: Bool = true,
                       sample: (Double) -> StuckPlayer.Sample) -> [StuckPlayer.Step] {
        var steps: [StuckPlayer.Step] = []
        for tick in 0..<Int(seconds * 2) {
            if let step = stuck.sample(sample(start + Double(tick) / 2), seekable: seekable, reopens: true) { steps.append(step) }
        }
        return steps
    }

    func testWaitsThatAreNoFaultOfThePlayer() {
        // A slow start, or a stream slow to come: little ahead, or the player says it is not enough.
        var slow = StuckPlayer()
        XCTAssertEqual(watch(&slow, from: 0, seconds: 120) { .init(clock: $0, position: 10, ahead: 1, holdsEnough: true) }, [])
        XCTAssertEqual(watch(&slow, from: 120, seconds: 120) { .init(clock: $0, position: 10, ahead: 30, holdsEnough: false) }, [])
        // The app was suspended between two samples.
        var held = StuckPlayer()
        for clock in stride(from: 0.0, to: 36_000, by: 600) {
            XCTAssertNil(held.sample(.init(clock: clock, position: 10, ahead: 20, holdsEnough: true), seekable: true, reopens: true))
        }
        // Paused, or moved by the viewer, before each limit.
        var paused = StuckPlayer()
        for pause in 0..<10 {
            XCTAssertEqual(watch(&paused, from: Double(pause) * 100, seconds: 7) { .init(clock: $0, position: 10, ahead: 20, holdsEnough: true) }, [])
            paused.interrupted()
        }
        // It plays.
        var playing = StuckPlayer()
        XCTAssertEqual(watch(&playing, from: 0, seconds: 120) { .init(clock: $0, position: $0, ahead: 20, holdsEnough: true) }, [])
    }

    func testTheStepsAreForgottenAfterAMinuteOfPictures() {
        var stuck = StuckPlayer()
        XCTAssertEqual(watch(&stuck, from: 0, seconds: 9) { .init(clock: $0, position: 10, ahead: 20, holdsEnough: true) }, [.nudge])
        _ = watch(&stuck, from: 9, seconds: 30) { .init(clock: $0, position: $0 + 10, ahead: 20, holdsEnough: true) }
        XCTAssertEqual(watch(&stuck, from: 39, seconds: 9) { .init(clock: $0, position: 60, ahead: 20, holdsEnough: true) }, [.newPlayer])
        _ = watch(&stuck, from: 48, seconds: 62) { .init(clock: $0, position: $0 + 20, ahead: 20, holdsEnough: true) }
        XCTAssertEqual(watch(&stuck, from: 110, seconds: 9) { .init(clock: $0, position: 200, ahead: 20, holdsEnough: true) }, [.nudge])
        var unseekable = StuckPlayer()
        XCTAssertEqual(watch(&unseekable, from: 0, seconds: 9, seekable: false) { .init(clock: $0, position: 10, ahead: 20, holdsEnough: true) },
                       [.newPlayer], "nowhere to seek")
    }

    /// VLC says neither what it holds nor that it waits: a picture that stood still as long as a film's may, once it played.
    func testAReplayVLCPlaysIsWatchedOnceItPlayed() {
        var starting = StuckPlayer()
        XCTAssertEqual(watch(&starting, from: 0, seconds: 120) { .init(clock: $0, position: 0) }, [])
        var stopped = StuckPlayer()
        _ = watch(&stopped, from: 0, seconds: 10) { .init(clock: $0, position: $0) }
        XCTAssertEqual(watch(&stopped, from: 10, seconds: 29) { .init(clock: $0, position: 9.5) }, [])
        XCTAssertEqual(watch(&stopped, from: 39, seconds: 33) { .init(clock: $0, position: 9.5) }, [.newPlayer, .giveUp])
    }

    func testOnlyWhatIsLoadedFromThePictureOnIsAhead() {
        XCTAssertEqual(PlayerController.ahead(of: 100, in: [(0, 50), (90, 130)]), 30)
        XCTAssertEqual(PlayerController.ahead(of: 100, in: [(100.3, 130)]), 30)
        XCTAssertEqual(PlayerController.ahead(of: 100, in: [(0, 50), (110, 130)]), 0, "a hole")
        XCTAssertEqual(PlayerController.ahead(of: 100, in: []), 0)
    }
}
