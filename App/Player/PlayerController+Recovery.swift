import AVFoundation
import Foundation
import IPTVCore
import Network

/// What the player does when a film or an episode stops (docs/PLAYBACK-RECOVERY.md). `PlaybackRecovery` (IPTVCore, the
/// same decisions as Android's) says what to do; this does it: the connection closed, a wait, the same source opened
/// again where the film was. Another source is only ever asked about (`SourceSwitching`). A channel and a replay have no
/// `recovery`: they keep the retries they had.
extension PlayerController {
    /// Between the end of a connection and the next one: providers count the connections of an account, and the one
    /// closing must be gone first.
    static let recoveryGap: Double = 0.3
    /// Samples come twice a second: further apart than this, the app was not running, and that time is no stall.
    static let heldSeconds: Double = 5
    /// Waiting for the network this long, the film goes on if the device has one after all (a change missed)…
    static let networkCheck: Double = 60
    /// …and this long, whatever it has.
    static let networkCeiling: Double = 180

    // MARK: Start and stop

    /// The recovery of `item`, and its sources from nothing unless `keepsSources`.
    func startRecovery(for item: PlaybackItem, keepsSources: Bool) {
        recoveryTask?.cancel()
        recoveryTask = nil
        recoveryNotice = nil
        lastFailure = nil
        recoverySampledAt = nil
        recoveryMovedFrom = nil
        recoverySuspected = false
        if keepsSources {
            // The log starts again with the item: the changes of source stay in the report.
            for change in sources.history { note("source: \(change.from) -> \(change.to) (\(change.reason.rawValue))") }
        } else {
            sourcesTask?.cancel()
            sourcesTask = nil
            sourcesKnown = false
            sources.reset()
        }
        stallWatch = item.isLive || autoRetry ? nil : Self.makeStallWatch()
        guard !item.isLive, !item.isCatchup, autoRetry else {
            recovery = nil
            stopNetworkMonitor()
            return
        }
        recovery = freshRecovery()
        startNetworkMonitor()
    }

    func stopRecovery() {
        recoveryTask?.cancel()
        recoveryTask = nil
        sourcesTask?.cancel()
        sourcesTask = nil
        sourcesKnown = false
        recovery = nil
        stallWatch = nil
        recoveryNotice = nil
        stopNetworkMonitor()
        sources.reset()
    }

    /// Automatic reconnection off: the watchdogs of `PlaybackRecovery`, allowed no try, so that their first answer is to
    /// give up. Only stalls are told to it.
    private static func makeStallWatch() -> PlaybackRecovery {
        var rules = PlaybackRecovery.Rules()
        rules.maxActions = 0
        // Nothing opens the film again: a gap in the network is given the whole bound to end by itself.
        rules.quietStallBound = rules.stallBound
        return PlaybackRecovery(rules: rules)
    }

    /// A recovery with nothing held against the source, that knows whether the network is there.
    private func freshRecovery() -> PlaybackRecovery {
        var fresh = makeRecovery()
        if !networkAvailable { _ = fresh.network(now: clock, available: false) }
        return fresh
    }

    private func startNetworkMonitor() {
        guard monitorsNetwork, networkMonitor == nil else { return }
        let monitor = NWPathMonitor()
        monitor.pathUpdateHandler = { [weak self] path in
            let available = path.status == .satisfied
            Task { @MainActor in self?.networkChanged(available) }
        }
        monitor.start(queue: .global(qos: .utility))
        networkMonitor = monitor
    }

    private func stopNetworkMonitor() {
        networkMonitor?.cancel()
        networkMonitor = nil
        networkAvailable = true
    }

    // MARK: What happens

    /// The stream is opened (the first time, or again): its watchdogs start from now. `position`: where it opens when
    /// that is not the item's resume point (played again from the start).
    func recoveryOpened(at position: Double? = nil) {
        guard let item else { return }
        stallWatch?.opened(now: clock, position: position ?? Self.resumeStart(for: item) ?? 0)
        guard recovery != nil else { return }
        // Played again after its end: watched like a new playback.
        if recovery?.phase == .finished { recovery = freshRecovery() }
        recovery?.opened(now: clock, position: position ?? Self.resumeStart(for: item) ?? 0)
        recoveryMovedFrom = nil
    }

    /// Twice a second (PlayerController+Health): the watchdogs, and the line over the picture goes once it moves again.
    func sampleRecovery(receivedBytes: Int) {
        guard recovery != nil || stallWatch != nil, item != nil else { return }
        let now = clock
        let held = recoverySampledAt.map { now - $0 > Self.heldSeconds } ?? false
        recoverySampledAt = now
        var wantsToPlay = playsWhenReady && !held && !isExternalPlaybackActive
        switch state {
        // Paused by the viewer or the system, over, or failed: no watchdog runs.
        case .paused, .ended, .failed, .idle: wantsToPlay = false
        case .loading, .playing: break
        }
        // An engine that counts no byte yet (AVPlayer before its first log entry) says nothing of the network: only the
        // long bound applies then, not the one for a picture and a network both still.
        let bytes = receivedBytes > 0 ? Int64(receivedBytes) : -Int64((now * 10).rounded())
        guard recovery != nil else {
            let answer = stallWatch?.progress(now: now, position: currentTime, receivedBytes: bytes, wantsToPlay: wantsToPlay)
            if answer?.kind == .giveUp { stalledForGood(answer?.fault) }
            return
        }
        // Until the resume point is reached the position shown stands still: nothing has played yet.
        let wasWell = recovery?.playedWell ?? false
        let action = recovery?.progress(now: now, position: currentTime, receivedBytes: bytes, wantsToPlay: wantsToPlay) ?? RecoveryAction.none
        #if TESTFLIGHT_DOWNLOADS || DEBUG
        diagnostics?.watchdog(action, receivedBytes: receivedBytes)
        #endif
        perform(action)
        // A minute in a row since it opened, not its first picture: no longer a source that failed lately.
        if !wasWell, recovery?.playedWell == true, let item {
            note("recovery: played well again")
            onSourceRecovered?(item, sources.current?.id)
        }
        // Never a bare spinner on a source known to be slow, whatever was answered.
        if recovery?.waitsOnSlowSource == true {
            if recoveryNotice == nil { recoveryNotice = .slowSource }
        } else if recoveryNotice == .slowSource {
            recoveryNotice = nil
        }
        // What the question was about is over (the source plays well again): one still on screen closes.
        if recoverySuspected, recovery?.offersAlternate != true {
            recoverySuspected = false
            sources.withdraw()
        }
        guard wantsToPlay, recovery?.phase == .playing else {
            recoveryMovedFrom = nil
            return
        }
        if let from = recoveryMovedFrom {
            // The picture moves again: nothing more to say.
            if recoveryNotice != nil, recoveryNotice != .slowSource, currentTime > from + 0.5 { recoveryNotice = nil }
        } else {
            recoveryMovedFrom = currentTime
        }
    }

    /// Automatic reconnection off, and the picture stood still too long: the error with Try Again, where the film was, and
    /// its other sources, instead of a spinner for good.
    private func stalledForGood(_ fault: RecoveryFault?) {
        note("stalled (\(fault?.rawValue ?? "?")), automatic reconnection off")
        keepPositionForFallback()
        closeForWait()
        let failure = failureShown(for: fault)
        state = .failed(message: failure.message, attribution: failure.attribution)
        lookUpSources()
    }

    /// An engine reported an error on a film or an episode: true when recovery takes it (false for a channel).
    func recover(from fault: RecoveryFault, saying message: (String, ErrorAttribution)) -> Bool {
        guard recovery != nil else { return false }
        lastFailure = (message: message.0, attribution: message.1)
        note("recovery: \(fault.rawValue)")
        #if TESTFLIGHT_DOWNLOADS || DEBUG
        diagnostics?.heard(fault)
        #endif
        perform(recovery?.error(now: clock, fault: fault) ?? RecoveryAction.none)
        return true
    }

    /// The device's network came or went: a film waiting for it goes on, an error on screen is tried again.
    func networkChanged(_ available: Bool) {
        networkAvailable = available
        guard recovery != nil else { return }
        let action = recovery?.network(now: clock, available: available) ?? RecoveryAction.none
        if action.kind != .none { note("recovery: the network is back") }
        perform(action)
    }

    /// Try Again: the same source again, where the film was, its tries from nothing. False for a channel.
    func restartRecovery() -> Bool {
        guard recovery != nil else { return false }
        keepRecoveryPosition()
        recovery?.restart()
        recoverySuspected = false
        sources.withdraw()
        playsWhenReady = true
        reopen(after: Self.recoveryGap, rebuilding: true, notice: nil)
        return true
    }

    /// `source` plays from `position` (the viewer's choice, `SourceSwitching`): the title, its progress and its tracks
    /// stay; only the addresses change.
    func play(_ source: PlaySource, at position: Double) {
        guard var current = item, Self.hasSources(current) else { return }
        current.streamURL = source.streamURL
        current.fallbackURLs = source.fallbackURLs
        current.startPosition = position > 5 ? position : nil
        item = current
        candidates = current.candidateURLs
        // Another version may be another cut: its own offset, never this one's.
        restoreSubtitleOffset()
        currentTime = max(position, 0)
        lastFailure = nil
        // Nothing is held against a source just chosen. Automatic reconnection off: it has no recovery either.
        if recovery != nil { recovery = freshRecovery() }
        recoverySuspected = false
        playsWhenReady = true
        health.restart()
        reopen(after: Self.recoveryGap, rebuilding: true, notice: nil)
    }

    // MARK: What is done

    /// Does the one thing recovery answered.
    func perform(_ action: RecoveryAction) {
        #if TESTFLIGHT_DOWNLOADS || DEBUG
        diagnostics?.decided(action)
        #endif
        switch action.kind {
        case .none:
            // Once: the reason holds from sample to sample.
            if recoverySuspected { return }
        case .ask:
            note("recovery: slow source, asking")
        case .finished:
            sources.withdraw()
            finishPlayback(atTheEnd: activeEngine == .apple)
            return
        case .giveUp:
            note("recovery: gave up (\(action.fault?.rawValue ?? "?"))")
            recoveryTask?.cancel()
            recoveryNotice = nil
            keepRecoveryPosition()
            closeForWait()
            let failure = failureShown(for: action.fault)
            state = .failed(message: failure.message, attribution: failure.attribution)
            // Kept for this playlist a while: this source is asked about last when another title's stops. Not when the
            // device has no network (the wait for it ran out): that says nothing of the source.
            let offline = !networkAvailable && !deviceHasNetwork()
            if let item, !offline { onSourceFailed?(item, sources.current?.id) }
            // The error takes the question's place, with the other sources under Retry.
            sources.withdraw()
        case .waitForNetwork:
            note("recovery: waiting for the network")
            recoveryTask?.cancel()
            keepRecoveryPosition()
            closeForWait()
            state = .loading
            recoveryNotice = .waitingForNetwork
            waitForNetwork()
        case .reprepare, .reconnect, .rebuild:
            note("recovery: \(action.kind.rawValue.lowercased()) \(action.attempt)/\(action.of) in \(String(format: "%.1f", action.after)) s")
            keepRecoveryPosition()
            let busy = action.fault == .httpBusy && action.after >= 5
            #if TESTFLIGHT_DOWNLOADS || DEBUG
            diagnostics?.retries(action, in: max(action.after, Self.recoveryGap))
            #endif
            reopen(after: max(action.after, Self.recoveryGap), rebuilding: action.kind == .rebuild,
                   notice: .reconnecting(attempt: action.attempt, of: action.of), countsDown: busy)
        }
        // After every action, as on Android: evidence against the source, the viewer may be asked. It keeps being tried
        // meanwhile. On a Chromecast nothing is asked: the reason, if it still holds, is asked about once it is over.
        if recovery?.offersAlternate == true, !isCasting || isFailed {
            recoverySuspected = true
            lookUpSources()
        }
    }

    /// The sleep timer's time is up: a question goes (nobody is there to answer), and may come again with the next
    /// evidence once the viewer is back.
    func withdrawQuestion() {
        closeResumeOffer()
        guard sources.asks else { return }
        sources.withdraw()
        recovery?.questionWithdrawn()
        recoverySuspected = false
    }

    /// Whether `item`, playing here, is the one the TV has (`castingItemID`): this player waits beside it.
    func followCasting(_ castingItemID: String?, playing item: PlaybackItem?) {
        isCasting = castingItemID != nil && castingItemID == item?.id
    }

    /// The TV plays the film now: a question, or the way back from a change, would start this player beside it.
    func castingStarted() {
        closeResumeOffer()
        guard !isFailed else { return }
        sources.withdraw()
        sources.dismissNotice()
        // One still being prepared is dropped too (`askAboutSource`), and may come again with the next evidence.
        if recoverySuspected {
            recovery?.questionWithdrawn()
            recoverySuspected = false
        }
    }

    /// What the player holds already covers the way to `target`: a seek there leaves a slow source as the viewer kept it.
    func holdsVideo(to target: Double) -> Bool {
        guard activeEngine == .apple, target >= currentTime, let ranges = player.currentItem?.loadedTimeRanges else { return false }
        return Self.holds(from: currentTime, to: target, in: ranges.map { ($0.timeRangeValue.start.seconds, $0.timeRangeValue.end.seconds) })
    }

    /// One of `ranges` (start and end, in seconds) covers `from` to `target`; the picture may stand just before it.
    static func holds(from: Double, to target: Double, in ranges: [(Double, Double)]) -> Bool {
        target >= from && ranges.contains { $0.0 <= from + 0.5 && target <= $0.1 }
    }

    /// Closes what plays (`closeForWait`), waits, then opens the item's address again. `rebuilding`: from its first engine
    /// (a new player), not the one that took over.
    private func reopen(after wait: Double, rebuilding: Bool, notice: RecoveryNotice?, countsDown: Bool = false) {
        recoveryTask?.cancel()
        closeForWait()
        state = .loading
        candidateIndex = 0
        if rebuilding { forceVLCForItem = false }
        recoveryNotice = countsDown ? .busy(seconds: Int(wait.rounded(.up))) : notice
        recoveryTask = Task { [weak self, sleep = recoverySleep] in
            var left = wait
            while left > 0 {
                let step = min(left, 1)
                await sleep(step)
                guard !Task.isCancelled, let self else { return }
                left -= step
                if countsDown, left > 0 { self.recoveryNotice = .busy(seconds: Int(left.rounded(.up))) }
            }
            guard !Task.isCancelled, let self, self.item != nil else { return }
            if countsDown { self.recoveryNotice = notice }
            self.candidateIndex = self.nextCandidate(from: 0) ?? 0
            #if TESTFLIGHT_DOWNLOADS || DEBUG
            self.diagnostics?.opensAgain(retrying: notice != nil)
            #endif
            self.loadCurrentCandidate()
        }
    }

    /// Waiting for the network is bounded, as on Android: after `networkCheck` the film goes on if the device has a
    /// network after all, after `networkCeiling` whatever it has, so that the ladder reaches the question or the
    /// error. The network is still said down: when it is said back, the error on screen is tried again once.
    private func waitForNetwork() {
        recoveryTask = Task { [weak self, sleep = recoverySleep] in
            await sleep(Self.networkCheck)
            guard !Task.isCancelled, let self else { return }
            if !self.deviceHasNetwork() {
                await sleep(Self.networkCeiling - Self.networkCheck)
                guard !Task.isCancelled else { return }
            }
            guard self.recovery?.phase == .waitingForNetwork else { return }
            self.note("recovery: waited for the network long enough, going on")
            self.perform(self.recovery?.goOnWithoutNetwork(now: self.clock) ?? RecoveryAction.none)
        }
    }

    private func deviceHasNetwork() -> Bool {
        if let hasNetwork { return hasNetwork() }
        return networkMonitor?.currentPath.status == .satisfied
    }

    /// The film opens again where it last played, not where it was opened.
    private func keepRecoveryPosition() {
        guard var current = item, let position = recovery?.resumePosition, position > 0 else { return }
        current.startPosition = position
        item = current
    }

    private func failureShown(for fault: RecoveryFault?) -> (message: String, attribution: ErrorAttribution) {
        switch fault {
        case .stalled, .notStarted, .endedEarly:
            // No error was reported: the stream stopped coming.
            return (message: String(localized: "The provider's server cannot be reached."), attribution: .provider)
        case .timeout, .connection:
            return lastFailure ?? (message: String(localized: "Network problem: check your internet connection."), attribution: .network)
        default:
            return lastFailure ?? (message: String(localized: "Playback failed."), attribution: .provider)
        }
    }

    // MARK: Other sources

    /// The source playing is not responding: the title's other sources are looked up (once), and the viewer is asked
    /// about the first. Nothing changes until they answer. Over the error they are listed under Retry instead.
    func lookUpSources() {
        guard let item, Self.hasSources(item) else { return }
        if sourcesKnown {
            askAboutSource()
            return
        }
        guard let playSources else {
            askAboutSource()
            return
        }
        guard sourcesTask == nil else { return }
        sourcesTask = Task { [weak self] in
            let found = await playSources(item)
            guard let self, !Task.isCancelled, self.item?.id == item.id else { return }
            if let found { self.sources.known(original: found.playing, others: found.others) }
            self.sourcesKnown = true
            self.askAboutSource()
        }
    }

    /// The question, not over the error; a slow source is asked about even with no other one to offer.
    private func askAboutSource() {
        if !isFailed, !isCasting {
            sources.offer(slow: recovery?.asksSlow == true)
            // One question at a time: a source that stops comes first.
            if sources.asks { closeResumeOffer() }
        }
    }

    /// A film or an episode: what has other sources to ask about, with or without automatic reconnection.
    static func hasSources(_ item: PlaybackItem) -> Bool { !item.isLive && !item.isCatchup }

    var isFailed: Bool {
        if case .failed = state { return true }
        return false
    }

    // MARK: Faults

    /// What AVFoundation's error is for recovery. It gives no header: a "busy" answer's wait is not known here.
    static func recoveryFault(_ error: Error?, item: AVPlayerItem) -> RecoveryFault {
        if let event = item.errorLog()?.events.last, event.errorStatusCode >= 400 {
            return PlaybackRecovery.fault(httpStatus: event.errorStatusCode)
        }
        return recoveryFault(error)
    }

    static func recoveryFault(_ error: Error?) -> RecoveryFault {
        guard let nsError = error as NSError? else { return .other }
        let underlying = nsError.userInfo[NSUnderlyingErrorKey] as? NSError
        for candidate in [nsError, underlying].compactMap({ $0 }) {
            if candidate.domain == NSURLErrorDomain {
                switch candidate.code {
                case NSURLErrorTimedOut:
                    return .timeout
                case NSURLErrorBadServerResponse, NSURLErrorResourceUnavailable, NSURLErrorFileDoesNotExist:
                    continue
                default:
                    return .connection
                }
            }
            if candidate.domain == AVFoundationErrorDomain {
                switch candidate.code {
                case AVError.Code.fileFormatNotRecognized.rawValue, AVError.Code.failedToParse.rawValue:
                    return .format
                case AVError.Code.decoderNotFound.rawValue, AVError.Code.decodeFailed.rawValue, AVError.Code.decoderTemporarilyUnavailable.rawValue:
                    return .decoder
                case AVError.Code.serverIncorrectlyConfigured.rawValue:
                    return .format
                default:
                    break
                }
            }
        }
        return .other
    }
}
