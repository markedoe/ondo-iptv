import AVFoundation
import XCTest
import IPTVCore
@testable import Ondo

/// A film or an episode that stops (docs/PLAYBACK-RECOVERY.md): the same source is tried again by itself, another one is
/// only ever asked about, the change is named and can be undone, and a channel keeps the retries it had. No network: the
/// addresses point at a closed local port. The same behaviours as Android's `RecoveryDriverTest` and
/// `SourceSwitchingTest`.
@MainActor
final class PlaybackRecoveryAppTests: XCTestCase {
    private let playlistID = UUID()
    private var controllers: [PlayerController] = []
    private var folders: [URL] = []

    override func tearDown() async throws {
        for controller in controllers { controller.stop() }
        controllers = []
        for folder in folders { try? FileManager.default.removeItem(at: folder) }
        folders = []
    }

    private func address(_ name: String) -> URL { URL(string: "http://127.0.0.1:9/\(name)")! }

    private func film(start: Double? = nil) -> PlaybackItem {
        PlaybackItem(reference: MediaReference(playlistID: playlistID, type: .movie, itemID: "fhd"), title: "Glass City",
                     streamURL: address("fhd.mp4"), isLive: false, startPosition: start)
    }

    private let fullHD = PlaySource(id: "fhd", label: "Full HD · French", streamURL: URL(string: "http://127.0.0.1:9/fhd.mp4")!)
    private let hd = PlaySource(id: "hd", label: "HD · French", streamURL: URL(string: "http://127.0.0.1:9/hd.mp4")!, kind: .quality)
    private let english = PlaySource(id: "en", label: "HD · English", streamURL: URL(string: "http://127.0.0.1:9/en.mp4")!, kind: .language)

    /// A player whose waits have no jitter, and whose title has two other sources.
    private func player() -> PlayerController {
        let controller = PlayerController()
        controller.makeRecovery = { PlaybackRecovery(jitter: { 1 }) }
        let (started, others) = (fullHD, [hd, english])
        controller.playSources = { _ in (playing: started, others: others) }
        controllers.append(controller)
        return controller
    }

    /// Lets the tasks the player started run.
    private func settle(until done: () -> Bool) async throws {
        for _ in 0..<200 where !done() { try await Task.sleep(for: .milliseconds(10)) }
    }

    // MARK: The viewer's control of the source

    private func makeSwitching(at position: @escaping () -> Double = { 0 }) -> (SourceSwitching, () -> [(String, Double)]) {
        let switching = SourceSwitching()
        var played: [(String, Double)] = []
        switching.position = position
        switching.play = { source, at in played.append((source.id, at)) }
        switching.known(original: fullHD, others: [hd, english])
        return (switching, { played })
    }

    func testNoSourceIsSwitchedWithoutTheViewersYes() {
        let (switching, played) = makeSwitching()
        switching.offer()
        XCTAssertEqual(switching.prompt, hd, "asked about, not taken")
        XCTAssertEqual(switching.current, fullHD)
        XCTAssertTrue(played().isEmpty)
        XCTAssertFalse(switching.switched)
        // No: nothing changes, and that source is not asked about again.
        switching.keepTrying()
        XCTAssertNil(switching.prompt)
        XCTAssertTrue(played().isEmpty)
        switching.offer()
        XCTAssertEqual(switching.prompt, english)
        XCTAssertEqual(switching.prompt?.offeredLabel, "HD · English (another language)", "another language is said")
        switching.keepTrying()
        switching.offer()
        XCTAssertNil(switching.prompt, "every source refused: nothing more to ask")
        XCTAssertEqual(switching.current, fullHD)
        XCTAssertTrue(switching.history.isEmpty)
    }

    func testYesSwitchesWhereTheFilmIsAndTheNoticeNamesBothVersions() {
        let (switching, played) = makeSwitching(at: { 1_234 })
        switching.offer()
        switching.accept()
        XCTAssertEqual(played().map(\.0), ["hd"])
        XCTAssertEqual(played().first?.1, 1_234)
        XCTAssertEqual(switching.current, hd)
        XCTAssertTrue(switching.switched)
        XCTAssertNil(switching.prompt)
        let notice = switching.notice
        XCTAssertEqual(notice?.from, "Full HD · French")
        XCTAssertEqual(notice?.to, "HD · French")
        XCTAssertEqual(notice?.reason, .notResponding)
        XCTAssertEqual(switching.history.map(\.to), ["HD · French"])
        // No question over the notice of the change just made.
        switching.offer()
        XCTAssertNil(switching.prompt)
    }

    func testBackReturnsToThePreviousVersionWhereTheFilmIsNow() {
        var position = 1_000.0
        let (switching, played) = makeSwitching(at: { position })
        switching.offer()
        switching.accept()
        XCTAssertEqual(switching.previous, fullHD)
        // Twenty minutes later, not where the switch was made.
        position = 2_200
        switching.back()
        XCTAssertEqual(played().map(\.0), ["hd", "fhd"])
        XCTAssertEqual(played().last?.1, 2_200)
        XCTAssertEqual(switching.current, fullHD)
        XCTAssertFalse(switching.switched)
        XCTAssertEqual(switching.previous, hd, "and forth again")
        XCTAssertEqual(switching.history.map(\.reason), [.notResponding, .wentBack])
        XCTAssertEqual(switching.notice?.from, "HD · French")
        XCTAssertEqual(switching.notice?.to, "Full HD · French")
        // The source left for not responding is not offered as a question again; the others still are.
        switching.dismissNotice()
        switching.offer()
        XCTAssertEqual(switching.prompt, english)
    }

    func testAnotherTitleKeepsNothingOfThePreviousOne() {
        let (switching, _) = makeSwitching()
        switching.offer()
        switching.accept()
        switching.reset()
        XCTAssertNil(switching.current)
        XCTAssertNil(switching.previous)
        XCTAssertNil(switching.notice)
        XCTAssertTrue(switching.history.isEmpty)
        XCTAssertTrue(switching.alternates.isEmpty)
    }

    // MARK: The player

    /// Before the fix a film that failed showed its error for good, after trying the other streams of its chip by
    /// itself. It now opens the same source again after a wait, and only asks about another one.
    func testAFilmThatFailsIsTriedAgainAndAnotherSourceIsOnlyAskedAbout() async throws {
        let controller = player()
        controller.load(film())
        XCTAssertNotNil(controller.recovery)
        XCTAssertEqual(controller.candidates, [address("fhd.mp4")], "its own address only")

        XCTAssertTrue(controller.recover(from: .connection, saying: ("Network problem", .network)))
        XCTAssertEqual(controller.recoveryNotice, .reconnecting(attempt: 1, of: 4))
        XCTAssertEqual(controller.state, .loading, "no error on screen")
        XCTAssertNil(controller.player.currentItem, "the connection is closed before the next one opens")
        XCTAssertNil(controller.sources.prompt, "one failure is no evidence against the source")

        // Opened again, it fails again: the viewer is asked, and nothing changes meanwhile.
        controller.recoveryOpened()
        XCTAssertTrue(controller.recover(from: .timeout, saying: ("Network problem", .network)))
        XCTAssertEqual(controller.recoveryNotice, .reconnecting(attempt: 2, of: 4))
        try await settle { controller.sources.prompt != nil }
        XCTAssertEqual(controller.sources.prompt, hd)
        XCTAssertEqual(controller.item?.streamURL, address("fhd.mp4"), "asked about, not taken")
        XCTAssertEqual(controller.sources.current, fullHD)
        XCTAssertEqual(controller.state, .loading, "the source playing keeps being tried")

        // Yes: the other source plays, for the same title, and the change is named.
        controller.currentTime = 1_500
        controller.sources.accept()
        XCTAssertEqual(controller.item?.streamURL, address("hd.mp4"))
        XCTAssertEqual(controller.item?.reference.itemID, "fhd", "the title, its progress and its tracks stay")
        XCTAssertEqual(controller.item?.startPosition, 1_500)
        XCTAssertEqual(controller.sources.notice?.from, "Full HD · French")
        XCTAssertEqual(controller.sources.notice?.to, "HD · French")
        XCTAssertTrue(controller.log.entries.contains { $0.event.hasPrefix("source:") && $0.event.contains("not_responding") }, "in the problem report")

        // Back to the previous version, where the film is now.
        controller.currentTime = 1_800
        controller.sources.back()
        XCTAssertEqual(controller.item?.streamURL, address("fhd.mp4"))
        XCTAssertEqual(controller.item?.startPosition, 1_800)
        XCTAssertEqual(controller.sources.history.count, 2)
    }

    /// Every try failed: the error shows with the other sources under Retry, none of them taken; Retry opens the same
    /// source again where the film was.
    func testWhenEveryTryFailedTheErrorListsTheOtherSourcesAndTakesNone() async throws {
        let controller = player()
        var failed: [String?] = []
        controller.onSourceFailed = { _, source in failed.append(source) }
        controller.load(film(start: 600))
        for _ in 0..<5 {
            controller.recoveryOpened()
            XCTAssertTrue(controller.recover(from: .connection, saying: ("Network problem: check your internet connection.", .network)))
        }
        XCTAssertEqual(controller.state, .failed(message: "Network problem: check your internet connection.", attribution: .network))
        XCTAssertNil(controller.recoveryNotice)
        XCTAssertEqual(failed.count, 1, "remembered once, for the order other titles are asked in")
        try await settle { !controller.sources.alternates.isEmpty }
        XCTAssertEqual(controller.sources.alternates.map(\.id), ["hd", "en"])
        XCTAssertNil(controller.sources.prompt, "listed under Retry, not asked over the error")
        XCTAssertEqual(controller.item?.streamURL, address("fhd.mp4"))

        controller.retry()
        XCTAssertEqual(controller.state, .loading)
        XCTAssertEqual(controller.item?.streamURL, address("fhd.mp4"), "the same source")
        XCTAssertEqual(controller.item?.startPosition, 600, "where the film was, never the beginning")
        XCTAssertEqual(controller.recovery?.attempts, 0)
    }

    /// Before the fix nothing watched a film that stopped without an error: the spinner stayed for good.
    func testAFilmThatNeverStartsIsOpenedAgain() {
        let controller = player()
        controller.load(film())
        controller.recoveryTask?.cancel()
        controller.state = .loading
        // Sampled as the player does, over half a minute in which nothing plays.
        var opened = false
        for _ in 0..<10 where !opened {
            controller.playbackStart = controller.playbackStart.addingTimeInterval(-4)
            controller.sampleRecovery(receivedBytes: 0)
            opened = controller.recoveryNotice != nil
        }
        XCTAssertEqual(controller.recoveryNotice, .reconnecting(attempt: 1, of: 4))
        XCTAssertEqual(controller.item?.streamURL, address("fhd.mp4"))
    }

    /// The time the app was not running between two samples is no stall, and a pause is none either.
    func testTimeTheAppWasNotRunningAndAPauseAreNoStall() {
        let controller = player()
        controller.load(film())
        controller.state = .loading
        controller.sampleRecovery(receivedBytes: 0)
        controller.playbackStart = controller.playbackStart.addingTimeInterval(-3_600)
        controller.sampleRecovery(receivedBytes: 0)
        XCTAssertNil(controller.recoveryNotice)
        controller.state = .paused
        for _ in 0..<12 {
            controller.playbackStart = controller.playbackStart.addingTimeInterval(-4)
            controller.sampleRecovery(receivedBytes: 0)
        }
        XCTAssertNil(controller.recoveryNotice)
        XCTAssertEqual(controller.recovery?.attempts, 0)
    }

    /// Before the fix a source that played well again stayed one that failed lately: nothing said it played well. It is
    /// said once a minute played in a row, once per opening, never at its first picture. As on Android's
    /// `RecoveryDriverTest`.
    func testASourceIsSaidToPlayWellOnlyAfterAMinuteInARow() {
        let controller = player()
        var recovered: [String?] = []
        controller.onSourceRecovered = { _, sourceID in recovered.append(sourceID) }
        controller.load(film())
        controller.recoveryTask?.cancel()
        controller.state = .playing
        var bytes = 0
        func play(_ seconds: Double) {
            for _ in 0..<Int(seconds * 2) {
                controller.playbackStart = controller.playbackStart.addingTimeInterval(-0.5)
                controller.currentTime += 0.5
                bytes += 1_000
                controller.sampleRecovery(receivedBytes: bytes)
            }
        }
        play(1)
        XCTAssertTrue(recovered.isEmpty, "not at its first picture")
        play(30)
        XCTAssertTrue(recovered.isEmpty, "half a minute is not enough")
        play(31)
        XCTAssertEqual(recovered, [nil], "the source it started from")
        play(120)
        XCTAssertEqual(recovered.count, 1, "once per opening")
        XCTAssertEqual(controller.recovery?.attempts, 0)
    }

    /// Without a network nothing is tried and no try is spent; when it is back the film goes on.
    func testWithoutANetworkTheFilmWaitsAndGoesOn() {
        let controller = player()
        controller.load(film())
        controller.networkChanged(false)
        XCTAssertTrue(controller.recover(from: .connection, saying: ("Network problem", .network)))
        XCTAssertEqual(controller.recoveryNotice, .waitingForNetwork)
        XCTAssertEqual(controller.recovery?.attempts, 0)
        XCTAssertEqual(controller.state, .loading)
        controller.networkChanged(true)
        XCTAssertEqual(controller.recovery?.phase, .recovering)
        XCTAssertNotEqual(controller.recoveryNotice, .waitingForNetwork)
    }

    /// Recovery's waits, ended by hand: what was asked for, and nothing goes on before `end`.
    @MainActor
    private final class Waits {
        private(set) var asked: [Double] = []
        private var held: [CheckedContinuation<Void, Never>] = []

        func wait(_ seconds: Double) async {
            guard !Task.isCancelled else { return }
            await withCheckedContinuation { continuation in
                asked.append(seconds)
                held.append(continuation)
            }
        }

        func end() {
            let ended = held
            held = []
            for wait in ended { wait.resume() }
        }
    }

    /// A film that waits for a network said lost: its waits are `waits`, and the only network it hears of is the test's.
    /// The device's own monitor would say the network is back in the middle of the test.
    private func waitingForNetwork(_ waits: Waits, deviceHasNetwork: Bool) -> PlayerController {
        let controller = player()
        controller.monitorsNetwork = false
        controller.recoverySleep = { await waits.wait($0) }
        controller.hasNetwork = { deviceHasNetwork }
        controller.load(film())
        controller.networkChanged(false)
        XCTAssertTrue(controller.recover(from: .connection, saying: ("Network problem", .network)))
        XCTAssertEqual(controller.recoveryNotice, .waitingForNetwork)
        return controller
    }

    /// Before the fix a network said lost and never said back kept "Waiting for the network…" for good. A network the
    /// device has after all: the film goes on after a minute.
    func testAWaitForTheNetworkEndsWhenTheDeviceHasOne() async throws {
        let waits = Waits()
        let controller = waitingForNetwork(waits, deviceHasNetwork: true)
        try await settle { waits.asked.count == 1 }
        XCTAssertEqual(waits.asked, [60])
        XCTAssertEqual(controller.recovery?.phase, .waitingForNetwork)
        waits.end()
        try await settle { controller.recovery?.phase != .waitingForNetwork }
        XCTAssertEqual(controller.recovery?.phase, .recovering)
        controller.stop()
        waits.end()
    }

    /// Without a network the film goes on after three minutes, its tries are spent to the error, and the network said
    /// back still tries the error again once. As on Android's `RecoveryDriverTest`.
    func testAWaitForTheNetworkEndsWithoutOneAndTheNetworkBackTriesAgain() async throws {
        let waits = Waits()
        let controller = waitingForNetwork(waits, deviceHasNetwork: false)
        var failed = 0
        controller.onSourceFailed = { _, _ in failed += 1 }
        try await settle { waits.asked.count == 1 }
        waits.end()
        try await settle { waits.asked.count == 2 }
        XCTAssertEqual(waits.asked, [60, 120], "no network the device knows of: it waits on, three minutes in all")
        XCTAssertEqual(controller.recovery?.phase, .waitingForNetwork)
        waits.end()
        try await settle { controller.recovery?.phase != .waitingForNetwork }
        XCTAssertEqual(controller.recovery?.phase, .recovering)
        // The tries are spent, each opening failing, to the error.
        for _ in 0..<5 where !controller.isFailed {
            controller.recoveryTask?.cancel()
            controller.recoveryOpened()
            _ = controller.recover(from: .connection, saying: ("Network problem", .network))
        }
        XCTAssertTrue(controller.isFailed)
        XCTAssertEqual(controller.recovery?.phase, .gaveUp)
        // Before the fix the outage marked a good source as one that failed lately.
        XCTAssertEqual(failed, 0, "no network: nothing is held against the source")
        // The network really back: the error is tried again once.
        controller.networkChanged(true)
        XCTAssertEqual(controller.recovery?.phase, .recovering)
        XCTAssertFalse(controller.isFailed)
        // It fails with the network up: the source's.
        for _ in 0..<5 where !controller.isFailed {
            controller.recoveryTask?.cancel()
            controller.recoveryOpened()
            _ = controller.recover(from: .connection, saying: ("Network problem", .network))
        }
        XCTAssertTrue(controller.isFailed)
        XCTAssertEqual(failed, 1)
        controller.stop()
        waits.end()
    }

    /// A channel and a replay keep the retries they had: recovery does not take their errors, and asks nothing.
    func testAChannelKeepsItsOwnRetries() {
        let controller = player()
        var channel = film()
        channel.isLive = true
        controller.load(channel)
        XCTAssertNil(controller.recovery)
        XCTAssertFalse(controller.recover(from: .connection, saying: ("Network problem", .network)))
        XCTAssertNil(controller.recoveryNotice)
        var replay = film()
        replay.isCatchup = true
        controller.load(replay)
        XCTAssertNil(controller.recovery)
        // Settings' automatic reconnection off: a film keeps what it had too.
        controller.autoRetry = false
        controller.load(film())
        XCTAssertNil(controller.recovery)
    }

    /// The server closing the connection far from the end is not the end of the film: it is not marked as watched.
    func testAnEndFarFromTheEndIsNotTheEnd() {
        let controller = player()
        var ended = 0
        controller.onEnded = { _ in ended += 1 }
        controller.load(film())
        let early = controller.recovery?.ended(now: controller.clock, position: 1_200, duration: 6_000)
        XCTAssertEqual(early?.kind, .reconnect)
        XCTAssertEqual(early?.fault, .endedEarly)
        controller.perform(early ?? RecoveryAction.none)
        XCTAssertEqual(ended, 0)
        XCTAssertEqual(controller.state, .loading)
        controller.recoveryOpened()
        let real = controller.recovery?.ended(now: controller.clock, position: 5_990, duration: 6_000)
        controller.perform(real ?? RecoveryAction.none)
        XCTAssertEqual(ended, 1)
        XCTAssertEqual(controller.state, .ended)
    }

    /// VLC says "ended" for a stream that broke as well. Without a known length that is a failure (it was taken for
    /// the end: the episode marked as watched and the next one started); with one, recovery compares the place.
    func testAnEndOfUnknownLengthOnTheSecondEngineIsAFailure() {
        XCTAssertEqual(PlayerController.vlcEnd(isLive: false, recovers: true, duration: 0, position: 1_200), .failure)
        XCTAssertEqual(PlayerController.vlcEnd(isLive: false, recovers: false, duration: 0, position: 1_200), .failure)
        XCTAssertEqual(PlayerController.vlcEnd(isLive: false, recovers: true, duration: 6_000, position: 5_998), .recovery)
        XCTAssertEqual(PlayerController.vlcEnd(isLive: false, recovers: false, duration: 6_000, position: 5_998), .finished)
        XCTAssertEqual(PlayerController.vlcEnd(isLive: false, recovers: false, duration: 6_000, position: 1_200), .failure)
        XCTAssertEqual(PlayerController.vlcEnd(isLive: true, recovers: false, duration: 0, position: 0), .liveClosed)
        // A failure on a film is recovery's: tried again, never the end.
        let controller = player()
        var ended = 0
        controller.onEnded = { _ in ended += 1 }
        controller.load(film())
        XCTAssertTrue(controller.recover(from: .other, saying: ("Playback failed.", .provider)))
        XCTAssertEqual(ended, 0)
        XCTAssertEqual(controller.state, .loading)
    }

    // MARK: Slow sources, and never only the spinner

    /// A film whose title has `others` as other sources, already looked up: nothing here waits for a task. The device's
    /// own network says nothing.
    private func playing(others: [PlaySource], reconnects: Bool = true) -> PlayerController {
        let controller = player()
        controller.autoRetry = reconnects
        controller.monitorsNetwork = false
        controller.load(film())
        controller.recoveryTask?.cancel()
        controller.sources.known(original: fullHD, others: others)
        controller.sourcesKnown = true
        controller.state = .playing
        return controller
    }

    private var received = 0

    /// Half a second of the film, as the player samples it. A film recovery opens again is open at the next one.
    private func half(_ controller: PlayerController, moving: Bool, receiving: Bool = true) {
        if controller.recovery?.phase == .recovering {
            controller.recoveryTask?.cancel()
            controller.recoveryOpened()
            controller.state = .playing
        }
        controller.playbackStart = controller.playbackStart.addingTimeInterval(-0.5)
        if moving { controller.currentTime += 0.5 }
        if moving || receiving { received += 1_000 }
        controller.sampleRecovery(receivedBytes: received)
    }

    /// Plays ten seconds, then one second in 21, until `done`; false when it never was.
    private func drip(_ controller: PlayerController, until done: () -> Bool) -> Bool {
        for step in 0..<600 {
            half(controller, moving: step < 20 || step % 42 < 2)
            if done() { return true }
        }
        return false
    }

    /// Before the fix nothing was asked after a drip on Apple: the answer of recovery held no try, and was dropped.
    func testASourceThatDripsIsAskedAbout() {
        let controller = playing(others: [hd])
        XCTAssertTrue(drip(controller) { controller.sources.asks })
        XCTAssertEqual(controller.sources.prompt, hd)
        XCTAssertEqual(controller.item?.streamURL, address("fhd.mp4"), "asked about, not taken")
        // The sleep timer pauses the film and closes the question, which comes back once the film is played again.
        controller.sleepTimeUp()
        XCTAssertFalse(controller.sources.asks)
        XCTAssertFalse(controller.playsWhenReady)
        controller.playsWhenReady = true
        controller.state = .playing
        XCTAssertTrue(drip(controller) { controller.sources.asks })
        // It plays well again: the question closes.
        for _ in 0..<130 { half(controller, moving: true) }
        XCTAssertFalse(controller.sources.asks)
    }

    /// Before the fix a source too slow was said not to respond. The question says why it is asked, and VoiceOver says it
    /// when it comes (nothing did).
    func testTheQuestionSaysWhyAndIsAnnounced() {
        let slow = playing(others: [hd])
        var said: [String] = []
        slow.sources.announce = { said.append($0) }
        XCTAssertTrue(drip(slow) { slow.sources.asks })
        XCTAssertEqual(slow.sources.question, String(localized: "This source is too slow. Switch to \(hd.offeredLabel)?"))
        XCTAssertEqual(said, [slow.sources.question ?? "nothing"])
        slow.sources.offer(slow: true)
        XCTAssertEqual(said.count, 1, "once")
        slow.sources.keepTrying()
        XCTAssertNil(slow.sources.question)

        let alone = playing(others: [])
        alone.sources.announce = { said.append($0) }
        XCTAssertTrue(drip(alone) { alone.sources.asks })
        XCTAssertEqual(said.last, String(localized: "This source is too slow: the video keeps stopping."))

        let silent = playing(others: [hd])
        silent.sources.announce = { said.append($0) }
        for _ in 0..<2 {
            silent.recoveryTask?.cancel()
            silent.recoveryOpened()
            XCTAssertTrue(silent.recover(from: .timeout, saying: ("Network problem", .network)))
        }
        XCTAssertEqual(said.last, String(localized: "This source isn't responding. Switch to \(hd.offeredLabel)?"))
        XCTAssertEqual(said.count, 3)
    }

    /// Before the fix the question stayed up while the film played on a Chromecast, and its buttons started the playback
    /// here beside the TV's.
    func testNothingIsAskedWhileCasting() {
        let controller = playing(others: [hd])
        XCTAssertTrue(drip(controller) { controller.sources.asks })
        controller.isCasting = true
        XCTAssertFalse(controller.sources.asks, "withdrawn")
        XCTAssertFalse(drip(controller) { controller.sources.asks }, "and none asked")
        for _ in 0..<2 {
            controller.recoveryTask?.cancel()
            controller.recoveryOpened()
            _ = controller.recover(from: .timeout, saying: ("Network problem", .network))
        }
        XCTAssertFalse(controller.sources.asks)
        // Back on this device, the source still in question is asked about.
        controller.isCasting = false
        XCTAssertTrue(drip(controller) { controller.sources.asks })
        // The way back from a change goes too.
        controller.sources.accept()
        XCTAssertNotNil(controller.sources.notice)
        controller.isCasting = true
        XCTAssertNil(controller.sources.notice)
    }

    /// The TV has the film playing here, another one, or nothing.
    func testCastingIsFollowedByItem() {
        let controller = player()
        let item = film()
        controller.followCasting(item.id, playing: item)
        XCTAssertTrue(controller.isCasting)
        controller.followCasting("another", playing: item)
        XCTAssertFalse(controller.isCasting)
        controller.followCasting(nil, playing: nil)
        XCTAssertFalse(controller.isCasting, "nothing cast, nothing playing")
    }

    /// Before the fix the wait before a film opened again emptied the player, which closed picture in picture. A failure
    /// there is never handed to VLC either.
    func testAFilmShownElsewhereKeepsItsItemThroughTheWaits() async throws {
        let waits = Waits()
        let controller = player()
        controller.monitorsNetwork = false
        controller.recoverySleep = { await waits.wait($0) }
        controller.showsElsewhereForTests = true
        controller.load(film())
        controller.itemPlayed = true
        let item = try XCTUnwrap(controller.player.currentItem)
        NotificationCenter.default.post(name: AVPlayerItem.failedToPlayToEndTimeNotification, object: item)
        try await settle { controller.recoveryNotice != nil }
        XCTAssertEqual(controller.recoveryNotice, .reconnecting(attempt: 1, of: 4))
        XCTAssertEqual(controller.activeEngine, .apple)
        XCTAssertFalse(controller.forceVLCForItem)
        XCTAssertTrue(controller.player.currentItem === item, "held during the wait")
        XCTAssertEqual(controller.player.rate, 0)
        // The wait for the network, then the error: held as well.
        controller.recoveryOpened()
        controller.networkChanged(false)
        XCTAssertTrue(controller.recover(from: .connection, saying: ("Network problem", .network)))
        XCTAssertEqual(controller.recoveryNotice, .waitingForNetwork)
        XCTAssertTrue(controller.player.currentItem === item)
        controller.networkChanged(true)
        for _ in 0..<6 where !controller.isFailed {
            controller.recoveryTask?.cancel()
            controller.recoveryOpened()
            _ = controller.recover(from: .connection, saying: ("Network problem", .network))
        }
        XCTAssertTrue(controller.isFailed)
        XCTAssertTrue(controller.player.currentItem === item)
        controller.stop()
        waits.end()
    }

    /// Before the fix, with automatic reconnection off, a film that stalled kept its spinner for good: no text, no Try
    /// Again.
    func testWithAutomaticReconnectionOffAStalledFilmShowsTheError() async throws {
        let controller = player()
        controller.monitorsNetwork = false
        controller.autoRetry = false
        controller.load(film())
        controller.state = .playing
        controller.currentTime = 900
        for _ in 0..<20 { half(controller, moving: true) }
        // A pause is no stall.
        controller.state = .paused
        for _ in 0..<200 { half(controller, moving: false) }
        XCTAssertEqual(controller.state, .paused)
        controller.state = .playing
        for _ in 0..<40 { half(controller, moving: false) }
        XCTAssertFalse(controller.isFailed, "not before the limit")
        for _ in 0..<40 where !controller.isFailed { half(controller, moving: false) }
        XCTAssertEqual(controller.state, .failed(message: String(localized: "The provider's server cannot be reached."), attribution: .provider))
        XCTAssertNil(controller.recoveryTask, "nothing is opened again by itself")
        try await settle { !controller.sources.alternates.isEmpty }
        XCTAssertEqual(controller.sources.alternates.map(\.id), ["hd", "en"], "listed under Try Again")
        controller.retry()
        XCTAssertEqual(controller.state, .loading)
        XCTAssertEqual(controller.item?.startPosition, 910, "where the film was")

        // A gap in the network, no byte at all, may end by itself: before the fix it was the error after 12 s.
        let quiet = playing(others: [], reconnects: false)
        for _ in 0..<20 { half(quiet, moving: true) }
        for _ in 0..<50 { half(quiet, moving: false, receiving: false) }
        XCTAssertFalse(quiet.isFailed, "25 s without a byte")
        for _ in 0..<4 { half(quiet, moving: true) }
        for _ in 0..<70 where !quiet.isFailed { half(quiet, moving: false, receiving: false) }
        XCTAssertTrue(quiet.isFailed)

        // One that never starts too.
        let silent = player()
        silent.monitorsNetwork = false
        silent.autoRetry = false
        silent.load(film())
        silent.state = .loading
        for _ in 0..<80 where !silent.isFailed { half(silent, moving: false) }
        XCTAssertTrue(silent.isFailed)
    }

    /// Before the fix a slow source with nothing else to offer left only the spinner: it is asked about too.
    func testASlowSourceWithNoOtherOneIsAskedAboutThenLeftAlone() {
        let controller = playing(others: [])
        XCTAssertTrue(drip(controller) { controller.sources.asks })
        XCTAssertTrue(controller.sources.tooSlow)
        XCTAssertNil(controller.sources.prompt)
        controller.sources.keepTrying()
        XCTAssertFalse(controller.sources.asks)
        XCTAssertFalse(drip(controller) { controller.sources.asks }, "left alone")
        for _ in 0..<2 { half(controller, moving: true) }
        half(controller, moving: false)
        XCTAssertNil(controller.recoveryNotice, "a short stop is not said")
        for _ in 0..<3 { half(controller, moving: false) }
        XCTAssertEqual(controller.recoveryNotice, .slowSource, "its waits are said")
        for _ in 0..<3 { half(controller, moving: true) }
        XCTAssertNil(controller.recoveryNotice)

        // Try Again opens the same source again, where the film is.
        let other = playing(others: [])
        XCTAssertTrue(drip(other) { other.sources.asks })
        other.sources.tryAgain()
        XCTAssertFalse(other.sources.asks)
        XCTAssertEqual(other.recovery?.phase, .recovering)
        XCTAssertEqual(other.recovery?.attempts, 0)
        XCTAssertEqual(other.item?.streamURL, address("fhd.mp4"))
    }

    /// Whatever the source does, with no other version to offer: the picture never stands still for more than 30 s with
    /// only the spinner. A question, a line of recovery's or the error is on screen by then. As on Android's
    /// `RecoveryDriverTest`.
    func testNeverOnlyTheSpinnerForMoreThanThirtySeconds() {
        let sources: [(name: String, moves: (Int) -> Bool)] = [
            ("never starts", { _ in false }),
            ("stops for good", { $0 < 20 }),
            ("plays 1 s, waits 20 s", { $0 < 20 || $0 % 42 < 2 }),
            ("plays 5 s, waits 4 s", { $0 < 20 || $0 % 18 < 10 }),
            ("plays 5 s, waits 25 s", { $0 < 20 || $0 % 60 < 10 }),
        ]
        for source in sources {
            for event in ["none", "errors", "no network"] {
                for keeps in [true, false] {
                    let place = "\(source.name), \(event), keeps \(keeps)"
                    let controller = playing(others: [])
                    var bare = 0.0
                    for step in 0..<1_000 where !controller.isFailed {
                        if event == "no network", step == 40 { controller.networkChanged(false) }
                        if event == "errors", step % 90 == 89 {
                            _ = controller.recover(from: .connection, saying: ("Network problem", .network))
                        }
                        let moving = source.moves(step) && controller.recovery?.phase == .playing
                        half(controller, moving: moving)
                        let said = controller.recoveryNotice != nil || controller.sources.asks || controller.isFailed
                        bare = moving || said ? 0 : bare + 0.5
                        if bare > 30 { return XCTFail("only the spinner for \(bare) s: \(place)") }
                        if keeps, controller.sources.asks { controller.sources.keepTrying() }
                    }
                    controller.stop()
                }
            }
        }
    }

    /// A seek within what the player holds leaves a slow source as the viewer kept it; one outside opens it anew.
    func testASeekWithinWhatIsLoadedIsKnown() {
        let loaded = [(0.0, 20.0), (100.0, 160.0)]
        XCTAssertTrue(PlayerController.holds(from: 110, to: 150, in: loaded))
        XCTAssertFalse(PlayerController.holds(from: 110, to: 170, in: loaded))
        XCTAssertFalse(PlayerController.holds(from: 10, to: 110, in: loaded), "a hole on the way")
        XCTAssertFalse(PlayerController.holds(from: 110, to: 105, in: loaded), "back: what played may be gone")
        XCTAssertFalse(PlayerController.holds(from: 0, to: 10, in: []))
    }

    /// Automatic reconnection off (Settings): the film is not tried again, but its other sources are still listed
    /// under Retry, and the one chosen plays where the film was. Before, the error had nothing but Retry.
    func testWithAutomaticReconnectionOffTheOtherSourcesAreStillOffered() async throws {
        let controller = player()
        controller.autoRetry = false
        controller.load(film())
        XCTAssertNil(controller.recovery)
        controller.state = .failed(message: "Playback failed.", attribution: .provider)
        controller.lookUpSources()
        try await settle { !controller.sources.alternates.isEmpty }
        XCTAssertEqual(controller.sources.alternates.map(\.id), ["hd", "en"])
        XCTAssertNil(controller.sources.prompt, "listed, not asked over the error")
        XCTAssertEqual(controller.item?.streamURL, address("fhd.mp4"), "none taken")
        controller.currentTime = 900
        controller.sources.choose(hd)
        XCTAssertEqual(controller.item?.streamURL, address("hd.mp4"))
        XCTAssertEqual(controller.item?.startPosition, 900)
        XCTAssertEqual(controller.state, .loading)
        XCTAssertNil(controller.recovery, "still no automatic reconnection")
        // A channel has none.
        var channel = film()
        channel.isLive = true
        controller.load(channel)
        controller.lookUpSources()
        XCTAssertNil(controller.sourcesTask)
    }

    /// A playlist that names its user agent in lowercase: sent once, as the film's user agent, not again among the
    /// other headers.
    func testAUserAgentInAnyCaseIsSentOnce() {
        let lower = PlayerController.filmHeaders(["user-agent": "Panel/1.0", "X-Token": "abc"])
        XCTAssertEqual(lower.agent, "Panel/1.0")
        XCTAssertEqual(lower.fields, ["X-Token": "abc"])
        let both = PlayerController.filmHeaders(["User-Agent": "Named/2", "USER-AGENT": "Other/1", "Referer": "http://example.com/"])
        XCTAssertEqual(both.agent, "Named/2")
        XCTAssertEqual(both.fields, ["Referer": "http://example.com/"])
        let none = PlayerController.filmHeaders(["Referer": "http://example.com/"])
        XCTAssertEqual(none.agent, defaultIPTVUserAgent)
        XCTAssertEqual(none.fields, ["Referer": "http://example.com/"])
    }

    // MARK: Refreshes

    /// A model whose catalogue (one film) is due for its refresh, the provider's list having gained a film since, and
    /// the session of a film that plays (not started: nothing is opened for real). The refresh is held.
    private func modelHoldingARefresh() async throws -> (AppModel, Playlist, PlaybackSession) {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent("OndoRecovery-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        folders.append(folder)
        let file = folder.appendingPathComponent("list.m3u")
        let one = "#EXTM3U\n#EXTINF:6000 group-title=\"Movies\",Glass City (2024)\nhttp://127.0.0.1:9/glass.mp4\n"
        try Data(one.utf8).write(to: file)
        let model = AppModel(storageRoot: folder, secrets: InMemorySecretStore(), reminderScheduler: InMemoryReminderScheduler())
        await model.bootstrap()
        try await model.addPlaylist(Playlist(name: "Test", source: .remote(file), autoRefreshHours: 24))
        XCTAssertEqual(model.content.movies.count, 1)
        // The provider's list gained a film, and the catalogue is due.
        try Data((one + "#EXTINF:6000 group-title=\"Movies\",Quiet Water (2023)\nhttp://127.0.0.1:9/quiet.mp4\n").utf8).write(to: file)
        var due = try XCTUnwrap(model.activePlaylist)
        due.lastRefreshedAt = Date(timeIntervalSinceNow: -48 * 3_600)
        model.refreshAfterPlayback = .milliseconds(100)

        // A film's session, not started: nothing is opened for real.
        var playing = film()
        playing.reference.playlistID = due.id
        let session = PlaybackSession(queue: [playing], index: 0)
        model.sessions[session.id] = session
        await model.activate(due)
        try await Task.sleep(for: .milliseconds(400))
        XCTAssertEqual(model.content.movies.count, 1, "nothing under the player")
        XCTAssertEqual(model.heldRefresh, due.id)
        return (model, due, session)
    }

    /// A catalogue due for its refresh is not downloaded while a film plays (it was, under the stream), and is once the
    /// film has been over for a while.
    func testADueRefreshWaitsForTheFilmAndFollowsIt() async throws {
        let (model, _, session) = try await modelHoldingARefresh()
        model.endSession(session)
        try await settle { model.content.movies.count == 2 }
        XCTAssertEqual(model.content.movies.count, 2, "once the film is over")
        XCTAssertNil(model.heldRefresh)

        // A channel holds nothing.
        var channel = film()
        channel.isLive = true
        let live = PlaybackSession(queue: [channel], index: 0)
        model.sessions[live.id] = live
        XCTAssertFalse(model.holdsUnaskedRefresh())
        model.sessions[live.id] = nil
    }

    /// The hold was only released by the end of the session: a film left paused behind the app, or for days, kept the
    /// catalogue old for as long. Behind the app nothing waits.
    func testNothingWaitsForTheFilmBehindTheApp() async throws {
        let (model, _, session) = try await modelHoldingARefresh()
        model.setInForeground(false)
        XCTAssertFalse(model.holdsUnaskedRefresh())
        try await settle { model.content.movies.count == 2 }
        XCTAssertEqual(model.content.movies.count, 2, "the session is still there")
        XCTAssertNotNil(model.sessions[session.id])
        XCTAssertNil(model.heldRefresh)
        model.setInForeground(true)
        model.sessions[session.id] = nil
    }

    /// Nor longer than the cap (three hours; shortened here), with the film still open on screen.
    func testARefreshWaitsNoLongerThanItsCap() async throws {
        let (model, due, session) = try await modelHoldingARefresh()
        XCTAssertTrue(model.holdsUnaskedRefresh())
        XCTAssertEqual(model.maxRefreshHold, .seconds(3 * 3_600))
        // The same hold, with a cap that is over: asked again, it waits no more.
        model.heldRefresh = nil
        model.heldSince = nil
        model.heldCapTask?.cancel()
        model.heldCapTask = nil
        model.maxRefreshHold = .milliseconds(150)
        await model.activate(due)
        XCTAssertEqual(model.heldRefresh, due.id)
        try await settle { model.content.movies.count == 2 }
        XCTAssertEqual(model.content.movies.count, 2)
        XCTAssertNotNil(model.sessions[session.id])
        model.sessions[session.id] = nil
    }
}
