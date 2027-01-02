import AVFoundation
import AVKit
import Network
import SwiftUI
import IPTVCore
import Observation

/// One selectable audio or subtitle track.
struct MediaTrack: Identifiable, Hashable {
    let id: Int
    let name: String
    let languageCode: String?
}

/// Wraps an `AVPlayer` (and VLC for what AVFoundation cannot play) with what an IPTV player needs on top: URL
/// fallbacks, automatic retries, stall recovery on live streams, resume positions, track selection, aspect ratio,
/// PiP, sleep timer and progress reporting.
@MainActor
@Observable
final class PlayerController: NSObject {
    enum State: Equatable {
        case idle
        case loading
        case playing
        case paused
        case ended
        case failed(message: String, attribution: ErrorAttribution)
    }

    let player = AVPlayer()

    /// Set by `load`, and by recovery (PlayerController+Recovery), which keeps the title and changes its address or place.
    var item: PlaybackItem?
    /// Set by the engines' observers, and when an MKV film can be neither remuxed nor played (PlayerController+Remux).
    var state: State = .idle {
        didSet { if state != oldValue { stateChanged() } }
    }
    /// Since when it has been paused, or at the end, without interruption (`isAtRest`).
    @ObservationIgnored private(set) var stillSince: ContinuousClock.Instant?
    /// The state changed, or a Chromecast took the title or gave it back; not when the player is emptied.
    @ObservationIgnored var onStateChange: (() -> Void)?
    /// Set by the engines' clocks, and by a change of source (PlayerController+Recovery), which keeps the film's place.
    var currentTime: Double = 0 {
        didSet { if let place = resumeOffer, currentTime >= place { resumeOffer = nil } }
    }
    private(set) var duration: Double = 0
    /// Where another version of the film was left, offered over the picture until the film is there itself
    /// (PlayerController+ResumeOffer).
    var resumeOffer: Double?
    /// The other versions' places, for the film `itemID`, until its length is read.
    @ObservationIgnored var elsewhere: (itemID: String, places: SharedResume.Elsewhere)?
    /// Set by the engines' observers, and by the freeze watch for VLC (PlayerController+Health).
    var isBuffering = false
    private(set) var audioTracks: [MediaTrack] = []
    private(set) var subtitleTracks: [MediaTrack] = []
    private(set) var selectedAudioTrackID: Int?
    private(set) var selectedSubtitleTrackID: Int?
    private(set) var isPictureInPictureActive = false
    private(set) var isPictureInPicturePossible = false
    private(set) var isExternalPlaybackActive = false
    private(set) var sleepTimerEnd: Date?
    private(set) var videoResolution: CGSize?
    /// Seekable range of a live stream (player timeline, seconds). Long ranges mean the provider keeps a DVR window.
    private(set) var liveWindow: ClosedRange<Double>?
    /// SRT / WebVTT file loaded by the user, drawn by `PlayerView`.
    var externalSubtitles: [SubtitleCue] = []
    var externalSubtitleName: String?
    /// Its line on screen now (`updateSubtitleLine`).
    var currentExternalCue: SubtitleCue?
    /// By how much the subtitles are moved: seconds, positive when they show later (PlayerController+Subtitles).
    var subtitleOffset: Double = 0
    /// Engine rendering the current item.
    private(set) var activeEngine: PlayerEngine = .apple
    var aspect: VideoAspect = .fit {
        didSet { applyAspect() }
    }
    /// Mutes both engines (multiview keeps the sound of one tile only).
    var isMuted = false {
        didSet {
            player.isMuted = isMuted
            setVLCMuted(isMuted)
        }
    }
    var rate: Float = 1 {
        didSet {
            if activeEngine == .vlc {
                setVLCRate(rate)
            } else if state == .playing {
                player.rate = rate
            }
        }
    }

    /// Called about every 10 s and when playback stops, to persist resume positions (and `creditsStart`).
    @ObservationIgnored var onProgress: ((PlaybackItem, Double, Double, Double?) -> Void)?
    /// Where the item's end credits start, from its chapters (PlayerController+Chapters); VLC's were read.
    @ObservationIgnored var creditsStart: Double?
    @ObservationIgnored var vlcChaptersRead = false
    /// Called when a VOD item plays to the end (auto-play next episode).
    @ObservationIgnored var onEnded: ((PlaybackItem) -> Void)?
    /// Called once a film's tracks are read: what its stream is made of (PlayerController+Specs).
    @ObservationIgnored var onSpecs: ((PlaybackItem, StreamSpecs) -> Void)?
    @ObservationIgnored var onPictureInPictureChange: ((Bool) -> Void)?
    /// Asked to bring the player UI back when the user taps "restore" in PiP.
    @ObservationIgnored var restoreUserInterface: ((@escaping (Bool) -> Void) -> Void)?

    @ObservationIgnored var autoRetry = true
    /// Multiview tiles never start Picture in Picture.
    @ObservationIgnored var allowsPictureInPicture = true
    /// What an item starts with: the tracks chosen for its title and the profile's languages (`TrackMemory`,
    /// docs/TRACKS.md); nil: the player's own choice.
    @ObservationIgnored var titleTracks: ((PlaybackItem) -> (memory: TitleTracks?, defaults: TrackDefaults?))?
    /// What the viewer chose on the item playing, kept across its retries and fallbacks (a channel's included, which
    /// keeps nothing for later); reset when another item loads.
    @ObservationIgnored private var sessionAudio: TrackPick?
    @ObservationIgnored private var sessionSubtitles: TrackPick?
    @ObservationIgnored private var sessionSubtitlesOff = false
    /// A choice the viewer made in the player for the item playing: a sound track, a subtitle track, or subtitles off.
    @ObservationIgnored var onTracksChosen: ((PlaybackItem, _ audio: TrackPick?, _ subtitles: TrackPick?, _ subtitlesOff: Bool) -> Void)?
    /// The offset kept for a version of a title and a subtitle file (nil: the stream's own subtitles), and one the viewer
    /// just set. `sourceID` is the version switched to, nil for the one started.
    @ObservationIgnored var keptSubtitleOffset: ((PlaybackItem, _ sourceID: String?, _ file: String?) -> Double)?
    @ObservationIgnored var onSubtitleOffset: ((PlaybackItem, _ sourceID: String?, _ file: String?, Double) -> Void)?
    @ObservationIgnored var subtitleOffsetSave: (() -> Void)?
    @ObservationIgnored var subtitleOffsetTask: Task<Void, Never>?
    @ObservationIgnored var subtitleLineTask: Task<Void, Never>?
    /// When VLC last told its time (seconds of `clock`).
    @ObservationIgnored var vlcTimeToldAt: Double?
    /// The picture's clock (tests).
    @ObservationIgnored var subtitleClockForTests: (() -> Double)?
    @ObservationIgnored var enginePreference: PlayerEngine = .automatic
    /// Buffer settings in seconds, 0 for automatic (`PlaybackBuffer`).
    @ObservationIgnored var liveBufferSetting = 0
    @ObservationIgnored var vodBufferSetting = 0
    /// Set when AVPlayer failed on the current item and VLC takes over.
    @ObservationIgnored var forceVLCForItem = false
    /// An MKV film remuxed for the system player (PlayerController+Remux): its opening, then its server.
    @ObservationIgnored var remuxTask: Task<Void, Never>?
    #if os(iOS)
    @ObservationIgnored var remuxServer: RemuxServer?
    #endif
    /// The remuxed film had ended when its server stopped: no server runs until the viewer plays it again.
    @ObservationIgnored var remuxStoppedAfterTheEnd = false
    /// Freezes and lost pictures of this playback, explained (sampled twice a second, PlayerController+Health).
    var health = PlaybackHealth()
    /// The statistics panel is shown over the picture.
    var showsStatistics = false
    @ObservationIgnored var healthTask: Task<Void, Never>?
    /// The spinner is shown for a freeze VLC did not report (PlayerController+Health).
    @ObservationIgnored var freezeShown = false
    /// What happened during this playback, for a problem report, and the waits being timed (PlayerController+Report).
    @ObservationIgnored var log = PlaybackLog()
    @ObservationIgnored var playbackStart = Date()
    @ObservationIgnored var startWatch = MovementWatch()
    @ObservationIgnored var seekWatch = MovementWatch()
    @ObservationIgnored var dataWatch = DataRateWatch()
    @ObservationIgnored var loggedState = ""
    #if TESTFLIGHT_DOWNLOADS || DEBUG
    /// Live diagnostics (docs/DIAGNOSTICS.md): what this player says to the session running, nil while it is off.
    @ObservationIgnored var diagnostics: PlayerDiagnostics?
    #endif
    /// What a film or an episode does when it stops (PlayerController+Recovery, docs/PLAYBACK-RECOVERY.md): watched for
    /// stalls, opened again after a wait, never switched to another source by itself. Nil for a channel or a replay,
    /// which keep their own retries, and when Settings' automatic reconnection is off.
    @ObservationIgnored var recovery: PlaybackRecovery?
    /// Automatic reconnection off: the same watchdogs, whose first answer is the error (`makeStallWatch`). Nil with it on.
    @ObservationIgnored var stallWatch: PlaybackRecovery?
    /// The item plays on a Chromecast, this player paused: no question about its source is asked here, where an answer
    /// would start the playback beside the TV's.
    @ObservationIgnored var isCasting = false {
        didSet {
            guard isCasting != oldValue else { return }
            if isCasting { castingStarted() }
            if stillSince != nil { stillSince = .now }
            onStateChange?()
        }
    }
    /// A new `recovery` (tests give one without jitter).
    @ObservationIgnored var makeRecovery: () -> PlaybackRecovery = { PlaybackRecovery() }
    /// What recovery is doing, said in a line over the picture.
    var recoveryNotice: RecoveryNotice?
    /// The wait before the stream opens again.
    @ObservationIgnored var recoveryTask: Task<Void, Never>?
    /// Recovery's waits, in seconds (tests end them by hand).
    @ObservationIgnored var recoverySleep: @MainActor (Double) async -> Void = { try? await Task.sleep(for: .seconds($0)) }
    /// The device's network is listened to while a film plays; false in tests, which say themselves what it does.
    @ObservationIgnored var monitorsNetwork = true
    /// Whether the device has a network, whatever recovery was told (tests); nil: the network monitor's path.
    @ObservationIgnored var hasNetwork: (() -> Bool)?
    @ObservationIgnored var recoverySampledAt: Double?
    /// The source was put in question, and the reason still holds.
    @ObservationIgnored var recoverySuspected = false
    /// Where the picture was at the first sample after an opening: the line goes once it moved on from there.
    @ObservationIgnored var recoveryMovedFrom: Double?
    /// What the last error said, shown if every try fails.
    @ObservationIgnored var lastFailure: (message: String, attribution: ErrorAttribution)?
    @ObservationIgnored var networkMonitor: NWPathMonitor?
    @ObservationIgnored var networkAvailable = true
    /// The source the film or the episode plays from during this playback: changed only by the viewer, and reversible.
    let sources: SourceSwitching
    /// The source `item` started from and the others the viewer may be asked about (the app's catalogue knows them).
    @ObservationIgnored var playSources: ((PlaybackItem) async -> (playing: PlaySource, others: [PlaySource])?)?
    /// A source (nil: the one started) gave up with the network up.
    @ObservationIgnored var onSourceFailed: ((PlaybackItem, String?) -> Void)?
    /// A source (nil: the one started) played well again (`PlaybackRecovery.playedWell`): once per opening.
    @ObservationIgnored var onSourceRecovered: ((PlaybackItem, String?) -> Void)?
    /// The title's sources are being looked up, or were: once per title.
    @ObservationIgnored var sourcesTask: Task<Void, Never>?
    @ObservationIgnored var sourcesKnown = false
    /// Scrubbing: the latest position asked for, and whether a seek is still on its way (PlayerController+Scrub).
    @ObservationIgnored var scrubTarget: Double?
    @ObservationIgnored var scrubInFlight = false
    #if canImport(VLCKitSPM)
    @ObservationIgnored var vlcBackend: VLCBackend?
    @ObservationIgnored private var vlcViewSize: CGSize = .zero
    @ObservationIgnored private weak var vlcDrawable: AnyObject?
    #endif

    @ObservationIgnored private weak var playerLayer: AVPlayerLayer?
    @ObservationIgnored private var pipController: AVPictureInPictureController?
    @ObservationIgnored private var pipPossibleObservation: NSKeyValueObservation?
    @ObservationIgnored var candidates: [URL] = []
    @ObservationIgnored var candidateIndex = 0
    /// The reconnections a live channel made by itself (`LiveReconnects`): bounded, forgotten after a good stretch only.
    @ObservationIgnored var liveReconnects = LiveReconnects()
    /// The watch over a channel or a replay that stands still with enough loaded (`StuckPlayer`).
    @ObservationIgnored var stuckPlayer = StuckPlayer()
    /// A new `liveReconnects` (tests give one with set waits).
    @ObservationIgnored var makeLiveReconnects: () -> LiveReconnects = { LiveReconnects() }
    /// The item kept, paused, while what is shown over AirPlay or in picture in picture waits to open again
    /// (`closeForWait`): its own late failure, end or clock says nothing any more.
    @ObservationIgnored weak var heldItem: AVPlayerItem?
    /// When the item was held, and how long after it a rate above zero may still be this class's own play, which AVPlayer
    /// tells late: over the error, one that lasts longer is the viewer's (`rateChanged`).
    @ObservationIgnored private var heldAt = Date.distantPast
    @ObservationIgnored var lateRateSeconds: Double = 1
    /// AVPlayer showed the item moving: shown elsewhere, it is no longer handed to VLC (`keepsOffVLC`).
    @ObservationIgnored var itemPlayed = false
    @ObservationIgnored private var rateObserver: NSObjectProtocol?
    /// VLC's last sample of a channel (`record`).
    @ObservationIgnored var lastLiveSample: PlaybackSample?
    /// Tests: whether the picture is shown elsewhere (`showsElsewhere`), in place of AirPlay's and picture in picture's.
    @ObservationIgnored var showsElsewhereForTests: Bool?
    @ObservationIgnored private var statusObservation: NSKeyValueObservation?
    @ObservationIgnored private var timeControlObservation: NSKeyValueObservation?
    @ObservationIgnored private var externalObservation: NSKeyValueObservation?
    @ObservationIgnored private var presentationSizeObservation: NSKeyValueObservation?
    @ObservationIgnored private var timeObserver: Any?
    @ObservationIgnored private var itemObservers: [NSObjectProtocol] = []
    @ObservationIgnored private var sleepTask: Task<Void, Never>?
    @ObservationIgnored private var stallTask: Task<Void, Never>?
    @ObservationIgnored private var retryTask: Task<Void, Never>?
    @ObservationIgnored private var lastReportedProgress = Date.distantPast
    @ObservationIgnored private var audioGroup: AVMediaSelectionGroup?
    @ObservationIgnored private var subtitleGroup: AVMediaSelectionGroup?
    /// Resume position not reached yet. Until then the player's own clock (still at 0) is neither shown
    /// nor saved: saving it would replace the resume point with the beginning of the film.
    @ObservationIgnored var pendingStart: Double?
    /// Whether playback starts once the item is ready (false when the user paused meanwhile).
    @ObservationIgnored var playsWhenReady = true
    /// The resume seek was sent (the item is ready); until then a seek only moves `pendingStart`.
    @ObservationIgnored private var startSeekSent = false
    #if canImport(VLCKitSPM)
    /// VLC sometimes ignores `:start-time` (servers without byte ranges): one explicit seek follows.
    @ObservationIgnored private var vlcStartSeekSent = false
    /// What VLC read of this film's picture went to `onSpecs` (`refreshVLCTracks`).
    @ObservationIgnored private var vlcSpecsSent = false
    /// The title's sound, and its subtitles, were picked among those VLC listed for this stream (`refreshVLCTracks`): each
    /// once VLC lists that kind (subtitles often come later).
    @ObservationIgnored private var vlcAudioPlanned = false
    @ObservationIgnored private var vlcSubtitlesPlanned = false
    #endif

    override init() {
        sources = SourceSwitching()
        super.init()
        sources.position = { [weak self] in self?.currentTime ?? 0 }
        sources.play = { [weak self] source, position in self?.play(source, at: position) }
        sources.note = { [weak self] text in self?.note(text) }
        sources.onKeepTrying = { [weak self] in self?.recovery?.keepTrying() }
        sources.onTryAgain = { [weak self] in self?.retry() }
        #if TESTFLIGHT_DOWNLOADS || DEBUG
        sources.diagnostics = { [weak self] in self?.diagnostics }
        #endif
        player.allowsExternalPlayback = true
        #if os(iOS)
        player.usesExternalPlaybackWhileExternalScreenIsActive = true
        #endif
        player.automaticallyWaitsToMinimizeStalling = true
        timeControlObservation = player.observe(\.timeControlStatus, options: [.new]) { [weak self] player, _ in
            let status = player.timeControlStatus
            Task { @MainActor in self?.timeControlStatusChanged(status) }
        }
        // No queue: with one, a thread of AVFoundation's posting this would wait for the main thread, which may be waiting
        // for the player.
        rateObserver = NotificationCenter.default.addObserver(forName: AVPlayer.rateDidChangeNotification, object: player, queue: nil) { [weak self] note in
            let asked = note.userInfo?[AVPlayer.rateDidChangeReasonKey] as? String == AVPlayer.RateDidChangeReason.setRateCalled.rawValue
            Task { @MainActor in self?.rateChanged(asked: asked) }
        }
        externalObservation = player.observe(\.isExternalPlaybackActive, options: [.new]) { [weak self] player, _ in
            let active = player.isExternalPlaybackActive
            Task { @MainActor in self?.isExternalPlaybackActive = active }
        }
        timeObserver = player.addPeriodicTimeObserver(forInterval: CMTime(seconds: 0.25, preferredTimescale: 600), queue: .main) { [weak self] time in
            MainActor.assumeIsolated {
                self?.tick(time)
            }
        }
    }

    deinit {
        if let rateObserver { NotificationCenter.default.removeObserver(rateObserver) }
    }

    private func stateChanged() {
        switch state {
        case .paused, .ended: if stillSince == nil { stillSince = .now }
        default: stillSince = nil
        }
        if state != .idle { onStateChange?() }
    }

    var isLive: Bool { item?.isLive ?? false }
    var isPlaying: Bool { state == .playing }
    var canSeek: Bool { !isLive && duration > 0 }
    /// Skip buttons work on seekable items and on live streams with a DVR window.
    var canSkip: Bool { canSeek || hasLiveWindow }
    /// Live stream that can be paused and rewound in the player (HLS with a DVR window).
    var hasLiveWindow: Bool {
        guard isLive, let liveWindow else { return false }
        return liveWindow.upperBound - liveWindow.lowerBound >= Self.minimumLiveWindow
    }
    /// Seconds behind the live edge.
    var liveOffset: Double {
        guard let liveWindow else { return 0 }
        return max(liveWindow.upperBound - currentTime, 0)
    }
    static let minimumLiveWindow: Double = 60
    var canUsePictureInPicture: Bool { activeEngine == .apple && isPictureInPicturePossible }

    // MARK: - Loading

    /// `keepsSources`: the same title opened again (another engine), whose changes of source stay.
    func load(_ item: PlaybackItem, keepsSources: Bool = false) {
        reportProgress(force: true)
        self.item = item
        if !keepsSources { closeResumeOffer() }
        creditsStart = nil
        vlcChaptersRead = false
        #if canImport(VLCKitSPM)
        vlcSpecsSent = false
        vlcAudioPlanned = false
        vlcSubtitlesPlanned = false
        #endif
        sessionAudio = nil
        sessionSubtitles = nil
        sessionSubtitlesOff = false
        candidates = item.candidateURLs
        candidateIndex = 0
        itemPlayed = false
        liveReconnects = makeLiveReconnects()
        lastLiveSample = nil
        stuckPlayer = StuckPlayer()
        currentTime = item.startPosition ?? 0
        duration = 0
        audioTracks = []
        subtitleTracks = []
        selectedAudioTrackID = nil
        selectedSubtitleTrackID = nil
        videoResolution = nil
        liveWindow = nil
        externalSubtitles = []
        externalSubtitleName = nil
        currentExternalCue = nil
        vlcTimeToldAt = nil
        forceVLCForItem = false
        rate = 1
        health = PlaybackHealth()
        freezeShown = false
        startLog(for: item)
        startRecovery(for: item, keepsSources: keepsSources)
        restoreSubtitleOffset()
        // A new item plays; the automatic fallbacks below keep a pause the viewer made while it opened.
        playsWhenReady = true
        loadCurrentCandidate()
        startHealthMonitoring()
    }

    /// Reloads the current item with another engine, keeping the position.
    func switchEngine(to engine: PlayerEngine) {
        guard var current = item else { return }
        enginePreference = engine
        if !isLive { current.startPosition = currentTime }
        load(current, keepsSources: true)
    }

    func loadCurrentCandidate() {
        guard let item, candidateIndex < candidates.count else { return }
        heldItem = nil
        state = .loading
        #if TESTFLIGHT_DOWNLOADS || DEBUG
        attachDiagnostics()
        #endif
        retryTask?.cancel()
        stallTask?.cancel()
        stopRemux()
        recoveryOpened()
        let url = candidates[candidateIndex]
        if startRemux(url: url, item: item) || shouldUseVLC(for: url) {
            if remuxTask == nil { startVLC(url: url, item: item) } else { stopVLC() }
            return
        }
        stopVLC()
        noteAttempt(url, engine: "AVPlayer")
        startApple(url: url, headers: item.headers.dictionary)
    }

    /// Plays `url` with AVPlayer: the stream itself, or the local playlist of a remuxed MKV film.
    func startApple(url: URL, headers: [String: String]) {
        guard let item else { return }
        activeEngine = .apple
        var options: [String: Any] = [:]
        if item.isLive || item.isCatchup {
            if !headers.isEmpty { options["AVURLAssetHTTPHeaderFieldsKey"] = headers }
        } else {
            // A film or an episode goes out under the name the catalogue was fetched with (the default IPTV user agent)
            // unless the playlist names one, as on Android: a provider that sees two names for one account may refuse
            // the second. The user agent has a public key; only other headers still need the unnamed one.
            let (agent, fields) = Self.filmHeaders(headers)
            if !url.isFileURL { options[AVURLAssetHTTPUserAgentKey] = agent }
            if !fields.isEmpty { options["AVURLAssetHTTPHeaderFieldsKey"] = fields }
        }
        let asset = AVURLAsset(url: url, options: options)
        let playerItem = AVPlayerItem(asset: asset)
        if let seconds = [item.isLive ? liveBufferSetting : vodBufferSetting].first(where: { $0 > 0 }) {
            playerItem.preferredForwardBufferDuration = Double(seconds)
        } else if item.isLive {
            // Keep a small forward buffer on live streams to stay close to real time.
            playerItem.preferredForwardBufferDuration = 8
        }
        observe(playerItem)
        player.replaceCurrentItem(with: playerItem)
        startSeekSent = false
        if let start = Self.resumeStart(for: item) {
            // Seek once the item is ready: playing first buffers the beginning for nothing and the seek then
            // has to buffer again (slow resumes), and a seek sent before the item is ready can be dropped
            // (resumes that restart from the beginning).
            pendingStart = start
            currentTime = start
            return
        }
        pendingStart = nil
        guard playsWhenReady else {
            // Paused while a previous address was opening (casting started, remote pause): stay paused.
            state = .paused
            return
        }
        player.play()
        player.rate = item.isLive ? 1 : rate
    }

    private func observe(_ playerItem: AVPlayerItem) {
        statusObservation = playerItem.observe(\.status, options: [.new]) { [weak self] observed, _ in
            let status = observed.status
            Task { @MainActor in self?.itemStatusChanged(status, item: observed) }
        }
        presentationSizeObservation = playerItem.observe(\.presentationSize, options: [.new]) { [weak self] observed, _ in
            let size = observed.presentationSize
            Task { @MainActor in self?.videoResolution = size == .zero ? nil : size }
        }
        for token in itemObservers { NotificationCenter.default.removeObserver(token) }
        itemObservers = [
            NotificationCenter.default.addObserver(forName: AVPlayerItem.didPlayToEndTimeNotification, object: playerItem, queue: .main) { [weak self] _ in
                MainActor.assumeIsolated { self?.didPlayToEnd() }
            },
            NotificationCenter.default.addObserver(forName: AVPlayerItem.failedToPlayToEndTimeNotification, object: playerItem, queue: .main) { [weak self] note in
                let error = note.userInfo?[AVPlayerItemFailedToPlayToEndTimeErrorKey] as? Error
                MainActor.assumeIsolated { self?.handleFailure(error, item: playerItem) }
            },
        ]
    }

    private func itemStatusChanged(_ status: AVPlayerItem.Status, item playerItem: AVPlayerItem) {
        guard playerItem == player.currentItem, playerItem !== heldItem else { return }
        switch status {
        case .readyToPlay:
            let seconds = playerItem.duration.seconds
            duration = seconds.isFinite ? seconds : 0
            seekToPendingStart(playerItem)
            offerResume(length: duration)
            updateNowPlaying()
            Task {
                await loadTracks(for: playerItem)
                await readSpecs(of: playerItem)
            }
        case .failed:
            handleFailure(playerItem.error, item: playerItem)
        default:
            break
        }
    }

    private func handleFailure(_ error: Error?, item playerItem: AVPlayerItem) {
        guard playerItem == player.currentItem, activeEngine == .apple, playerItem !== heldItem else { return }
        noteAppleFailure(error, item: playerItem)
        keepPositionForFallback()
        if restartRemuxIfItsServerFailed() { return }
        if isLive { liveReconnects.stopped() }
        let onTV = isExternalPlaybackActive || player.isExternalPlaybackActive
        let (message, attribution) = onTV
            ? (String(localized: "Your TV could not open this stream over AirPlay. Some providers only accept the device that opened it; for Xtream, the HLS (m3u8) format works best."), ErrorAttribution.provider)
            : Self.describe(error, item: playerItem, isLive: isLive)
        // 1. Next candidate URL (e.g. `.m3u8` variant of a `.ts` stream, other catch-up endpoint).
        if let next = nextCandidate(from: candidateIndex + 1) {
            moveOn(to: next, after: (message, attribution))
            return
        }
        // 1b. Format AVFoundation cannot play: hand the stream over to VLC, which draws in the app only: never while a
        // TV shows this player's picture, nor in picture in picture once the item played there.
        if !onTV, !keepsOffVLC, PlayerEngine.isVLCAvailable && enginePreference == .automatic && !forceVLCForItem {
            forceVLCForItem = true
            moveOn(to: 0, after: (message, attribution))
            return
        }
        // 1c. A film or an episode: the same source again after a wait, never another one by itself.
        if !onTV, recover(from: Self.recoveryFault(error, item: playerItem), saying: (message, attribution)) { return }
        // 2. Automatic reconnection for live streams (providers drop connections all the time), bounded.
        if autoRetry, isLive {
            reconnectLive(.failed, failure: (message, attribution))
            return
        }
        #if TESTFLIGHT_DOWNLOADS || DEBUG
        diagnostics?.live(.failed, .error)
        #endif
        // Play in the picture in picture window then tries again (`rateChanged`).
        if showsElsewhere { holdItem() }
        state = .failed(message: message, attribution: attribution)
        if onTV { return }
        // Automatic reconnection off: the other sources of a film are still listed under Retry.
        lookUpSources()
    }

    /// What the provider's HTTP status says, as on Android: a stream it does not have or cannot send now (404, 410, 5xx) says
    /// nothing of the subscription, which plays the next one; a refusal (401, 403, 429…) does.
    nonisolated static func refusalMessage(httpStatus code: Int, isLive: Bool) -> String {
        guard code >= 500 || code == 404 || code == 410 else {
            return String(localized: "The provider refused access to this stream (HTTP \(code)). Your subscription may have expired or the connection limit is reached.")
        }
        return isLive
            ? String(localized: "This channel is unavailable at the provider for now (HTTP \(code)). Try again later, or choose another one.")
            : String(localized: "This video is unavailable at the provider for now (HTTP \(code)). Try again later.")
    }

    /// Turns AVFoundation errors into a readable message and says who is responsible.
    static func describe(_ error: Error?, item: AVPlayerItem, isLive: Bool) -> (String, ErrorAttribution) {
        if let event = item.errorLog()?.events.last, event.errorStatusCode >= 400 {
            return (refusalMessage(httpStatus: event.errorStatusCode, isLive: isLive), .provider)
        }
        let nsError = (error as NSError?)
        let underlying = nsError?.userInfo[NSUnderlyingErrorKey] as? NSError
        for candidate in [nsError, underlying].compactMap({ $0 }) {
            if candidate.domain == NSURLErrorDomain {
                switch candidate.code {
                case NSURLErrorNotConnectedToInternet, NSURLErrorNetworkConnectionLost, NSURLErrorTimedOut,
                     NSURLErrorInternationalRoamingOff, NSURLErrorDataNotAllowed:
                    return (String(localized: "Network problem: check your internet connection."), .network)
                case NSURLErrorCannotFindHost, NSURLErrorCannotConnectToHost, NSURLErrorDNSLookupFailed:
                    return (String(localized: "The provider's server cannot be reached."), .provider)
                default:
                    break
                }
            }
            if candidate.domain == AVFoundationErrorDomain,
               candidate.code == AVError.Code.fileFormatNotRecognized.rawValue
                || candidate.code == AVError.Code.decoderNotFound.rawValue
                || candidate.code == AVError.Code.failedToParse.rawValue {
                return (String(localized: "This stream format is not supported by the built-in player. For Xtream playlists, select the HLS (m3u8) output format in the playlist settings."), .app)
            }
        }
        let description = nsError?.localizedDescription ?? String(localized: "Playback failed.")
        return (description, .provider)
    }

    func retry() {
        guard item != nil else { return }
        note("reconnect")
        // A film or an episode: the same source again, where it was, its tries from nothing.
        if restartRecovery() { return }
        keepPositionForFallback()
        liveReconnects = makeLiveReconnects()
        stuckPlayer = StuckPlayer()
        if isLive { recoveryNotice = nil }
        candidateIndex = nextCandidate(from: 0) ?? 0
        playsWhenReady = true
        loadCurrentCandidate()
    }

    /// The first address from `start` that may open now, nil when none is left: those that need VLC are passed over while
    /// `keepsOffVLC`.
    func nextCandidate(from start: Int) -> Int? {
        candidates.indices.first { $0 >= start && !(keepsOffVLC && needsVLC(candidates[$0])) }
    }

    /// VLC draws in the app only: taking over, it would close the picture in picture window, or leave the TV without a
    /// picture. An item that never played (the next channel or episode) may be one only VLC plays: it gets it.
    var keepsOffVLC: Bool { itemPlayed && showsElsewhere }

    /// VLC would open `url`, not AVPlayer (itself, or through the MKV remux).
    private func needsVLC(_ url: URL) -> Bool {
        guard let item else { return false }
        return shouldUseVLC(for: url) && !canRemux(url: url, item: item)
    }

    /// A live channel opened again by itself (`stop`: closed by the provider, stalled, failed after opening): what plays is
    /// closed, then it opens again after `LiveReconnects`' wait, at the same address; closed twice, at the next one; at
    /// `another` when an error leads there (`moveOn`); after a `failure` which every address had, at the first. Past its
    /// limit without a good stretch of playback, the error with Try Again (`failure`, else that the channel keeps
    /// stopping); with automatic reconnection off, that error at once. A paused channel stays paused. The wait, nil when it
    /// gave up or for a film.
    @discardableResult
    func reconnectLive(_ stop: LiveStop = .ended, failure: (String, ErrorAttribution)? = nil, at another: Int? = nil) -> Double? {
        guard let item, item.isLive else { return nil }
        closeForWait()
        guard autoRetry else {
            note("live stream stopped, automatic reconnection off")
            stopLive(stop, failure: failure)
            return nil
        }
        liveReconnects.stopped()
        var address = candidateIndex
        if let another {
            address = another
        } else if failure != nil {
            address = nextCandidate(from: 0) ?? 0
        } else if liveReconnects.leavesAddress {
            address = nextCandidate(from: candidateIndex + 1) ?? candidateIndex
        }
        let changes = address != candidateIndex
        guard let delay = liveReconnects.next(changingAddress: changes) else {
            note("live reconnections: gave up after \(liveReconnects.total)")
            stopLive(stop, failure: failure)
            return nil
        }
        let (count, limit) = liveCount
        note("live reconnection \(count) of \(limit)\(changes ? ", another address," : "") in \(String(format: "%.1f", delay)) s")
        #if TESTFLIGHT_DOWNLOADS || DEBUG
        diagnostics?.live(stop, address > candidateIndex ? .nextAddress : .reconnect, after: delay)
        #endif
        candidateIndex = address
        if playsWhenReady { recoveryNotice = .reconnecting(attempt: count, of: limit) }
        // Paused by the viewer, the sleep timer or a cast: it opens again paused, at the channel's edge.
        state = playsWhenReady ? .loading : .paused
        retryTask = Task { [weak self] in
            try? await Task.sleep(for: .seconds(delay))
            guard !Task.isCancelled, let self else { return }
            self.candidateIndex = self.nextCandidate(from: self.candidateIndex) ?? self.nextCandidate(from: 0) ?? 0
            self.loadCurrentCandidate()
        }
        return delay
    }

    /// How long a channel may stand still: then it reconnects, or, with automatic reconnection off, shows the error. The
    /// error waits longer: nothing opens the channel again, and a stop often ends by itself.
    var liveStallLimit: Double { autoRetry ? 12 : PlaybackRecovery.Rules().stallBound }

    /// The picture is shown through this player elsewhere: on a TV over AirPlay, or in picture in picture.
    var showsElsewhere: Bool {
        if let showsElsewhereForTests { return showsElsewhereForTests }
        return activeEngine == .apple && (isExternalPlaybackActive || player.isExternalPlaybackActive || isPictureInPictureActive)
    }

    // MARK: - Transport

    func play() {
        if isFailed {
            retry()
            return
        }
        playsWhenReady = true
        if let heldItem, heldItem === player.currentItem {
            // It opens again in a moment, and plays then.
            state = .loading
            return
        }
        if activeEngine == .vlc {
            playVLC()
            return
        }
        // The item is not ready yet: playback starts with the resume seek.
        if pendingStart != nil && !startSeekSent { return }
        if restartRemuxStoppedAfterTheEnd(at: 0, plays: true) { return }
        if state == .ended {
            seek(to: 0)
            recoveryOpened(at: 0)
        }
        if isLive && !hasLiveWindow {
            // Without a DVR window a paused live stream can only resume at the live edge.
            seekToLiveEdge()
        }
        player.play()
        player.rate = isLive ? 1 : rate
    }

    func pause() {
        playsWhenReady = false
        if activeEngine == .vlc {
            pauseVLC()
        } else {
            player.pause()
        }
        reportProgress(force: true)
    }

    /// AVKit (the picture in picture window, the TV's remote) and the system drive the AVPlayer without `play()` and
    /// `pause()`: what was asked there is kept for the next opening. A rate above zero always means play. A player that
    /// stopped was paused by the viewer only when nothing else explains it (`isPauseOfTheViewer`): in doubt, it plays.
    /// `asked`: the rate was set, not changed by an interruption or the background. This class's own pauses hold or empty
    /// the player at once, so they are over, and told apart, when their notification comes.
    private func rateChanged(asked: Bool) {
        // The rate now, not the one when the notification left: a late one says nothing.
        guard activeEngine == .apple, let playing = player.currentItem else { return }
        guard player.rate > 0 else {
            if playsWhenReady, asked, isPauseOfTheViewer(playing) { playsWhenReady = false }
            return
        }
        playsWhenReady = true
        guard playing === heldItem else { return }
        guard isFailed else {
            state = .loading
            return
        }
        // Play over the error, in the picture in picture window: Try Again. Not the play of the opening that failed: each
        // Try Again starts the tries from nothing, and the channel would open for ever.
        let wait = lateRateSeconds - Date().timeIntervalSince(heldAt)
        guard wait > 0 else {
            retry()
            return
        }
        Task { [weak self, weak playing] in
            try? await Task.sleep(for: .seconds(wait))
            guard let self, let playing, playing === self.heldItem, self.isFailed, self.player.rate > 0 else { return }
            self.rateChanged(asked: false)
        }
    }

    private func isPauseOfTheViewer(_ playing: AVPlayerItem) -> Bool {
        guard state == .playing || state == .paused || state == .loading else { return false }
        guard playing !== heldItem, playing.status == .readyToPlay, playing.error == nil else { return false }
        // Out of data.
        if playing.isPlaybackBufferEmpty, !playing.isPlaybackLikelyToKeepUp { return false }
        // At its end.
        let total = playing.duration.seconds
        return !(total.isFinite && playing.currentTime().seconds >= total - 1)
    }

    /// Ends what AVPlayer plays, its connection included.
    func emptyPlayer() {
        player.pause()
        player.replaceCurrentItem(with: nil)
    }

    func togglePlayPause() {
        if isPlaying {
            pause()
        } else {
            play()
        }
    }

    /// Moves to `seconds`. A `tolerance` lets AVPlayer stop on a nearby key frame instead of decoding up to the exact
    /// picture: skips and the end of a scrub use one second, which the viewer does not notice.
    func seek(to seconds: Double, tolerance: Double = 0) {
        let target = max(0, duration > 0 ? min(seconds, duration - 1) : seconds)
        noteSeek(from: currentTime, to: target)
        let withinBuffer = holdsVideo(to: target)
        currentTime = target
        vlcTimeToldAt = nil
        defer { updateSubtitleLine() }
        // The wait until the picture moves again is not a freeze, nor a stall.
        health.restart()
        recovery?.seeked(now: clock, position: target, withinBuffer: withinBuffer)
        stallWatch?.seeked(now: clock, position: target)
        stuckPlayer.interrupted()
        if activeEngine == .vlc {
            pendingStart = nil
            seekVLC(to: target)
            return
        }
        // Moving in the ended film does not play it.
        if restartRemuxStoppedAfterTheEnd(at: target, plays: false) { return }
        if pendingStart != nil && !startSeekSent {
            // Before the item is ready: this becomes the position it starts at.
            pendingStart = target
            return
        }
        pendingStart = nil
        let margin = tolerance > 0 ? CMTime(seconds: tolerance, preferredTimescale: 600) : .zero
        player.seek(to: CMTime(seconds: target, preferredTimescale: 600), toleranceBefore: margin, toleranceAfter: margin) { [weak self] _ in
            Task { @MainActor in self?.updateNowPlaying() }
        }
    }

    func updateNowPlaying() {
        if NowPlayingCenter.shared.isCurrent(self) { NowPlayingCenter.shared.refresh() }
    }
}

extension PlayerController {
    func skip(by seconds: Double) {
        if hasLiveWindow, let liveWindow {
            seek(to: min(max(currentTime + seconds, liveWindow.lowerBound), liveWindow.upperBound))
            return
        }
        guard canSeek else { return }
        seek(to: currentTime + seconds, tolerance: 1)
    }

    func seekToLiveEdge() {
        guard activeEngine == .apple, let range = player.currentItem?.seekableTimeRanges.last?.timeRangeValue else { return }
        player.seek(to: CMTimeRangeGetEnd(range)) { [weak self] _ in
            Task { @MainActor in self?.updateNowPlaying() }
        }
    }

    func stop() {
        reportProgress(force: true)
        saveSubtitleOffset()
        subtitleLineTask?.cancel()
        pendingStart = nil
        retryTask?.cancel()
        stallTask?.cancel()
        sleepTask?.cancel()
        healthTask?.cancel()
        stopRecovery()
        closeResumeOffer()
        elsewhere = nil
        sleepTimerEnd = nil
        emptyPlayer()
        stopVLC()
        stopRemux()
        activeEngine = .apple
        for token in itemObservers { NotificationCenter.default.removeObserver(token) }
        itemObservers = []
        statusObservation = nil
        state = .idle
        item = nil
        #if TESTFLIGHT_DOWNLOADS || DEBUG
        detachDiagnostics()
        #endif
    }

    private func didPlayToEnd() {
        guard let item, heldItem == nil || player.currentItem !== heldItem else { return }
        if item.isLive {
            // A live stream "ending" means the provider closed it: reconnect, after a wait, a few times.
            reconnectLive()
            return
        }
        // A film or an episode whose server closed the connection far from the end is not over.
        if let action = recovery?.ended(now: clock, position: currentTime, duration: duration > 0 ? duration : nil) {
            perform(action)
            return
        }
        finishPlayback(atTheEnd: true)
    }

    /// A film's user agent (the playlist's, else the default IPTV one) and its other headers. The name is matched
    /// whatever its case ("user-agent" in a playlist's options): left among the others it would be sent twice.
    nonisolated static func filmHeaders(_ headers: [String: String]) -> (agent: String, fields: [String: String]) {
        let named = headers.keys.filter { $0.caseInsensitiveCompare("User-Agent") == .orderedSame }.sorted()
        let agent = (headers["User-Agent"] ?? named.compactMap { headers[$0] }.first).flatMap { $0.isEmpty ? nil : $0 }
        return (agent ?? defaultIPTVUserAgent, headers.filter { !named.contains($0.key) })
    }

    /// What VLC's "ended" is. It says it for a stream that broke too, so an end is believed only against a known
    /// length: without one it is a failure (never "watched", never the next episode), as it always was.
    enum VLCEnd: Equatable { case liveClosed, recovery, finished, failure }

    nonisolated static func vlcEnd(isLive: Bool, recovers: Bool, duration: Double, position: Double) -> VLCEnd {
        if isLive { return .liveClosed }
        guard duration > 0 else { return .failure }
        if recovers { return .recovery }
        return position >= duration - 5 ? .finished : .failure
    }

    /// The end of a film or an episode: it counts as watched, and the next episode follows.
    func finishPlayback(atTheEnd: Bool) {
        guard let item else { return }
        recoveryNotice = nil
        state = .ended
        if atTheEnd { currentTime = duration }
        reportProgress(force: true)
        onEnded?(item)
    }

    private func tick(_ time: CMTime) {
        // Without an item (a remux opening, a film whose server stopped after its end) the clock says 0: the position
        // shown stays where it was.
        guard activeEngine == .apple, let playing = player.currentItem, playing !== heldItem else { return }
        let seconds = time.seconds
        if let start = pendingStart {
            // The clock is not at the resume point yet: neither shown nor saved.
            guard startSeekSent, seconds.isFinite, seconds >= start - 2 else { return }
            pendingStart = nil
        }
        if seconds.isFinite {
            if seconds > currentTime, player.timeControlStatus == .playing {
                itemPlayed = true
                if isLive { liveReconnects.moved(now: clock) }
            }
            currentTime = seconds
            updateSubtitleLine()
        }
        if let playerItem = player.currentItem {
            let total = playerItem.duration.seconds
            if total.isFinite && total > 0 && total != duration {
                duration = total
                offerResume(length: total)
            }
            // Only true live streams (indefinite duration) have a DVR window; a file served as a channel does not.
            if isLive && playerItem.duration.isIndefinite {
                updateLiveWindow(playerItem)
            } else if liveWindow != nil {
                liveWindow = nil
            }
        }
        reportProgress(force: false)
    }

    private func updateLiveWindow(_ playerItem: AVPlayerItem) {
        guard let range = playerItem.seekableTimeRanges.last?.timeRangeValue else {
            if liveWindow != nil { liveWindow = nil }
            return
        }
        let start = range.start.seconds
        let end = CMTimeRangeGetEnd(range).seconds
        guard start.isFinite, end.isFinite, end >= start else { return }
        // Only publish meaningful changes: the window slides continuously.
        if let liveWindow, abs(liveWindow.lowerBound - start) < 1, abs(liveWindow.upperBound - end) < 1 { return }
        liveWindow = start...end
    }

    private func timeControlStatusChanged(_ status: AVPlayer.TimeControlStatus) {
        guard activeEngine == .apple else { return }
        defer { updateNowPlaying() }
        if let heldItem, heldItem === player.currentItem {
            // It waits to open again: what the held item does is not the state of the channel or the film.
            isBuffering = false
            return
        }
        switch status {
        case .playing:
            isBuffering = false
            if case .failed = state { return }
            state = .playing
            stallTask?.cancel()
        case .paused:
            isBuffering = false
            // Also when the viewer paused while it was still loading (no endless spinner).
            if state == .playing || (state == .loading && !playsWhenReady) { state = .paused }
        case .waitingToPlayAtSpecifiedRate:
            isBuffering = true
            if state == .paused { state = .loading }
            scheduleStallRecovery()
        @unknown default:
            break
        }
    }

    /// A live stream stuck buffering for `liveStallLimit` gets reconnected, or shows the error.
    func scheduleStallRecovery() {
        // During AirPlay the TV buffers and this player waits: reconnecting would restart the TV's stream
        // every 12 s (the AirPlay icon blinking, no picture).
        guard isLive, !player.isExternalPlaybackActive else { return }
        stallTask?.cancel()
        stallTask = Task { [weak self, limit = liveStallLimit] in
            try? await Task.sleep(for: .seconds(limit))
            guard !Task.isCancelled, let self, self.isBuffering, self.isLive, !self.player.isExternalPlaybackActive else { return }
            self.reconnectLive(.stalled)
        }
    }

    private func reportProgress(force: Bool) {
        guard let item, !item.isLive, pendingStart == nil else { return }
        // Every save redraws what shows progress: twice a minute while playing, and at every pause, seek and stop.
        guard force || Date().timeIntervalSince(lastReportedProgress) > 30 else { return }
        guard currentTime > 0 else { return }
        lastReportedProgress = Date()
        onProgress?(item, currentTime, duration, creditsStart)
    }

    // MARK: - Tracks

    private func loadTracks(for playerItem: AVPlayerItem) async {
        let asset = playerItem.asset
        let audible = try? await asset.loadMediaSelectionGroup(for: .audible)
        let legible = try? await asset.loadMediaSelectionGroup(for: .legible)
        guard playerItem == player.currentItem else { return }
        audioGroup = audible
        subtitleGroup = legible
        audioTracks = Self.tracks(in: audible)
        subtitleTracks = Self.tracks(in: legible)

        // The viewer's choice on this item, the title's tracks, else the profile's languages, by language and kind (never
        // by place: docs/TRACKS.md). Opened again (a retry, a reconnection), it keeps what the viewer chose.
        let wanted = item.map { wantedTracks(for: $0) }
        let currentAudio = audible.flatMap { group in playerItem.currentMediaSelection.selectedMediaOption(in: group).flatMap { group.options.firstIndex(of: $0) } }
        let plan = TrackMemory.plan(audio: Self.streamTracks(in: audible), subtitles: Self.streamTracks(in: legible),
                                    memory: wanted?.memory, defaults: wanted?.defaults, currentAudio: currentAudio)
        if let audible {
            if let index = plan.audio, index != currentAudio { playerItem.select(audible.options[index], in: audible) }
            selectedAudioTrackID = playerItem.currentMediaSelection.selectedMediaOption(in: audible).flatMap { audible.options.firstIndex(of: $0) }
        }
        if let legible {
            // A subtitle file loaded shows alone (a retry opens the stream again with it).
            playerItem.select(externalSubtitles.isEmpty ? plan.subtitles.map { legible.options[$0] } : nil, in: legible)
            selectedSubtitleTrackID = playerItem.currentMediaSelection.selectedMediaOption(in: legible).flatMap { legible.options.firstIndex(of: $0) }
        }
        await readCreditsStart(of: playerItem)
    }

    /// The options of `group` as the track memory compares them: language, forced, for the hard of hearing; the name
    /// only when no language is given.
    static func streamTracks(in group: AVMediaSelectionGroup?) -> [StreamTrack] {
        guard let group else { return [] }
        return group.options.map { option in
            let language = option.extendedLanguageTag ?? option.locale?.identifier
            return StreamTrack(language: language, label: language == nil ? option.displayName : nil,
                               forced: option.hasMediaCharacteristic(.containsOnlyForcedSubtitles),
                               hearingImpaired: option.hasMediaCharacteristic(.describesMusicAndSoundForAccessibility))
        }
    }

    var hasSessionChoice: Bool { sessionAudio != nil || sessionSubtitles != nil || sessionSubtitlesOff }

    /// What `item` starts with: what the viewer chose on it in this session over the title's tracks, and the profile's
    /// languages.
    func wantedTracks(for item: PlaybackItem) -> (memory: TitleTracks?, defaults: TrackDefaults?) {
        let stored = titleTracks?(item)
        guard hasSessionChoice else { return (stored?.memory, stored?.defaults) }
        var memory = stored?.memory ?? TitleTracks(key: item.reference.itemKey)
        if let sessionAudio { memory.audio = sessionAudio }
        if sessionSubtitlesOff {
            memory.subtitles = nil
            memory.subtitlesOff = true
        } else if let sessionSubtitles {
            memory.subtitles = sessionSubtitles
            memory.subtitlesOff = false
        }
        return (memory, stored?.defaults)
    }

    /// What a choice of `track` among `tracks` (the engine's) says of it: by its language, else by its name.
    private func pick(_ track: MediaTrack, audio: Bool) -> TrackPick {
        if activeEngine == .apple, let group = audio ? audioGroup : subtitleGroup, track.id < group.options.count {
            return TrackPick(Self.streamTracks(in: group)[track.id])
        }
        return TrackPick(StreamTrack(language: TrackMemory.vlcLanguage(track.name), label: track.name))
    }

    private static func tracks(in group: AVMediaSelectionGroup?) -> [MediaTrack] {
        guard let group else { return [] }
        return group.options.enumerated().map { index, option in
            MediaTrack(id: index, name: option.displayName, languageCode: option.extendedLanguageTag)
        }
    }

    /// The viewer's choice of a sound track: kept for the title (`onTracksChosen`).
    func selectAudioTrack(_ track: MediaTrack) {
        let chosen = pick(track, audio: true)
        sessionAudio = chosen
        if let item { onTracksChosen?(item, chosen, nil, false) }
        if activeEngine == .vlc {
            selectVLCAudioTrack(track)
            return
        }
        guard let group = audioGroup, track.id < group.options.count else { return }
        player.currentItem?.select(group.options[track.id], in: group)
        selectedAudioTrackID = track.id
    }

    /// The viewer's choice of a subtitle track, or of none: kept for the title (`onTracksChosen`).
    func selectSubtitleTrack(_ track: MediaTrack?) {
        let chosen = track.map { pick($0, audio: false) }
        sessionSubtitles = chosen
        sessionSubtitlesOff = track == nil
        if let item { onTracksChosen?(item, nil, chosen, track == nil) }
        // It takes the place of a subtitle file: both were shown at once.
        if track != nil, externalSubtitleName != nil { removeExternalSubtitles() }
        showSubtitleTrack(track)
    }

    /// Shows `track`'s subtitles, or none, without it being a choice of the viewer's (an external subtitle loaded).
    func showSubtitleTrack(_ track: MediaTrack?) {
        if activeEngine == .vlc {
            selectVLCSubtitleTrack(track)
            return
        }
        guard let group = subtitleGroup else { return }
        if let track, track.id < group.options.count {
            player.currentItem?.select(group.options[track.id], in: group)
            selectedSubtitleTrackID = track.id
        } else {
            player.currentItem?.select(nil, in: group)
            selectedSubtitleTrackID = nil
        }
    }

    // MARK: - Video layer, aspect ratio, PiP

    func attach(_ layer: AVPlayerLayer) {
        layer.player = player
        playerLayer = layer
        applyAspect()
        guard allowsPictureInPicture, AVPictureInPictureController.isPictureInPictureSupported(),
              pipController == nil || pipController?.playerLayer !== layer else { return }
        let controller = AVPictureInPictureController(playerLayer: layer)
        controller?.delegate = self
        #if os(iOS)
        controller?.canStartPictureInPictureAutomaticallyFromInline = true
        #endif
        pipController = controller
        pipPossibleObservation = controller?.observe(\.isPictureInPicturePossible, options: [.initial, .new]) { [weak self] observed, _ in
            let possible = observed.isPictureInPicturePossible
            Task { @MainActor in self?.isPictureInPicturePossible = possible }
        }
    }

    private func applyAspect() {
        if activeEngine == .vlc {
            applyVLCAspect()
            return
        }
        guard let playerLayer else { return }
        switch aspect {
        case .fit: playerLayer.videoGravity = .resizeAspect
        case .fill: playerLayer.videoGravity = .resizeAspectFill
        case .stretch: playerLayer.videoGravity = .resize
        }
    }

    func togglePictureInPicture() {
        guard let pipController else { return }
        if pipController.isPictureInPictureActive {
            pipController.stopPictureInPicture()
        } else {
            pipController.startPictureInPicture()
        }
    }

    // MARK: - Sleep timer

    func setSleepTimer(minutes: Int?) {
        sleepTask?.cancel()
        guard let minutes, minutes > 0 else {
            sleepTimerEnd = nil
            return
        }
        let end = Date().addingTimeInterval(Double(minutes) * 60)
        sleepTimerEnd = end
        sleepTask = Task { [weak self] in
            try? await Task.sleep(for: .seconds(Double(minutes) * 60))
            guard !Task.isCancelled else { return }
            self?.sleepTimeUp()
        }
    }

    /// The film pauses, and a question about its source goes.
    func sleepTimeUp() {
        pause()
        withdrawQuestion()
        sleepTimerEnd = nil
    }
}

// MARK: - Resume

extension PlayerController {
    /// The resume seek of a ready item, with playback started right away unless the viewer paused while it
    /// opened: it starts where the seek lands, after a single buffering. Waiting for the seek to land before
    /// playing does not work: a paused player does not always load anything, so the seek never lands.
    private func seekToPendingStart(_ playerItem: AVPlayerItem) {
        guard let start = pendingStart, !startSeekSent else { return }
        startSeekSent = true
        player.seek(to: CMTime(seconds: start, preferredTimescale: 600), toleranceBefore: .zero, toleranceAfter: .positiveInfinity) { [weak self] _ in
            Task { @MainActor in
                guard let self, playerItem == self.player.currentItem else { return }
                self.pendingStart = nil
                self.updateNowPlaying()
            }
        }
        if playsWhenReady {
            player.play()
            player.rate = rate
        } else {
            state = .paused
        }
    }

    /// Picture in Picture started or stopped (PlayerController+PictureInPicture).
    func pictureInPictureChanged(_ active: Bool) {
        isPictureInPictureActive = active
        #if TESTFLIGHT_DOWNLOADS || DEBUG
        LiveDiagnostics.shared.pictureInPictureChanged()
        #endif
        onPictureInPictureChange?(active)
    }

    /// The viewer plays (or moves in) a remuxed film whose server stopped after its end: a new remux starts at
    /// `position`, with the system player (PlayerController+Remux), playing or paused as `plays` says (nil keeps
    /// what was asked). True when it does.
    func restartRemuxStoppedAfterTheEnd(at position: Double, plays: Bool? = nil) -> Bool {
        guard remuxStoppedAfterTheEnd, var current = item else { return false }
        if let plays { playsWhenReady = plays }
        note("the remux starts again at \(Int(position)) s")
        current.startPosition = position
        item = current
        currentTime = position
        loadCurrentCandidate()
        return true
    }

    /// A film that fails after a while restarts where it was, not at the position it was opened at.
    func keepPositionForFallback() {
        guard var current = item, !current.isLive, pendingStart == nil, currentTime > 5 else { return }
        current.startPosition = currentTime
        item = current
    }
}

// MARK: - VLC engine

extension PlayerController {
    /// Closes what plays, whichever engine plays it (PlayerController+Recovery): the provider sees the connection end
    /// before the next one opens. The position shown stays.
    func closeEngines() {
        retryTask?.cancel()
        stallTask?.cancel()
        emptyPlayer()
        stopVLC()
        stopRemux()
        isBuffering = false
    }

    /// Closes what plays before a wait, as `closeEngines`, unless it is shown elsewhere: AirPlay and picture in picture
    /// hang on the player and its item, and closing them would end both. The item then stays, paused; the next opening
    /// replaces it.
    func closeForWait() {
        guard showsElsewhere else {
            closeEngines()
            return
        }
        retryTask?.cancel()
        stallTask?.cancel()
        holdItem()
        stopRemux()
        isBuffering = false
    }

    /// Keeps the player's item, paused, until the next opening replaces it (`closeForWait`). AVFoundation has no way to end
    /// the item's connection and keep the item: only a remuxed film's is closed meanwhile (`stopRemux`).
    func holdItem() {
        heldItem = player.currentItem
        heldAt = .now
        player.pause()
    }

    private func shouldUseVLC(for url: URL) -> Bool {
        guard PlayerEngine.isVLCAvailable else { return false }
        switch enginePreference {
        case .vlc: return true
        case .apple: return false
        case .automatic: return forceVLCForItem || PlayerEngine.prefersVLC(for: url)
        }
    }

    #if canImport(VLCKitSPM)
    private func vlc() -> VLCBackend {
        if let vlcBackend { return vlcBackend }
        let backend = VLCBackend()
        backend.onEvent = { [weak self] event in self?.handleVLCEvent(event) }
        backend.onTime = { [weak self] current, total in self?.handleVLCTime(current, total) }
        if let vlcDrawable { backend.attach(vlcDrawable) }
        vlcBackend = backend
        return backend
    }

    func attachVLCDrawable(_ view: AnyObject) {
        vlcDrawable = view
        vlcBackend?.attach(view)
    }

    func vlcViewSizeChanged(_ size: CGSize) {
        guard size != vlcViewSize else { return }
        vlcViewSize = size
        if activeEngine == .vlc { applyVLCAspect() }
    }

    private func handleVLCEvent(_ event: VLCBackend.Event) {
        guard activeEngine == .vlc, let backend = vlcBackend else { return }
        switch event {
        case .opening, .buffering:
            isBuffering = true
            if state != .playing && state != .paused { state = .loading }
        case .playing:
            isBuffering = false
            // A pause made while VLC was opening may have been ignored by it.
            if !playsWhenReady { backend.pause() }
            state = playsWhenReady ? .playing : .paused
            backend.setSubtitleDelay(vlcSubtitleOffset)
            refreshVLCTracks(backend)
            applyVLCAspect()
        case .tracksChanged:
            refreshVLCTracks(backend)
        case .paused:
            isBuffering = false
            state = .paused
        case .ended:
            isBuffering = false
            guard state != .idle else { return }
            switch Self.vlcEnd(isLive: isLive, recovers: recovery != nil, duration: duration, position: currentTime) {
            case .liveClosed:
                reconnectLive()
            case .recovery:
                // Recovery says whether it is the end, or the server closing the connection far from it.
                perform(recovery?.ended(now: clock, position: currentTime, duration: duration) ?? RecoveryAction.none)
            case .finished:
                state = .ended
                reportProgress(force: true)
                if let item { onEnded?(item) }
            case .failure:
                handleVLCFailure()
            }
        case .error:
            handleVLCFailure()
        }
        updateNowPlaying()
    }

    /// Tracks and size as VLC sees them now; only what changed is set, so the player's controls are not redrawn
    /// for nothing.
    private func refreshVLCTracks(_ backend: VLCBackend) {
        let audio = backend.audioTracks
        if audio != audioTracks { audioTracks = audio }
        let subtitles = backend.subtitleTracks
        if subtitles != subtitleTracks { subtitleTracks = subtitles }
        let audioID = backend.selectedAudioTrackID
        if audioID != selectedAudioTrackID { selectedAudioTrackID = audioID }
        let subtitleID = backend.selectedSubtitleTrackID
        if subtitleID != selectedSubtitleTrackID { selectedSubtitleTrackID = subtitleID }
        if (!vlcAudioPlanned && !audio.isEmpty) || (!vlcSubtitlesPlanned && !subtitles.isEmpty) {
            planVLCTracks(backend, audio: audio, subtitles: subtitles)
        }
        let size = backend.videoSize
        let resolution: CGSize? = size == .zero ? nil : size
        if resolution != videoResolution { videoResolution = resolution }
        // A film VLC plays (an MKV on a Mac, a stream AVPlayer refused): its picture's size, once, for its page.
        if !vlcSpecsSent, let item, !sources.switched, Self.recordsSpecs(of: item, candidateIndex: candidateIndex), let specs = Self.vlcSpecs(videoSize: size) {
            vlcSpecsSent = true
            onSpecs?(item, specs)
        }
    }

    /// The title's tracks among those VLC lists, once per item: by the language VLC names, else by the name.
    private func planVLCTracks(_ backend: VLCBackend, audio: [MediaTrack], subtitles: [MediaTrack]) {
        let planAudio = !vlcAudioPlanned && !audio.isEmpty
        let planSubtitles = !vlcSubtitlesPlanned && !subtitles.isEmpty
        if planAudio { vlcAudioPlanned = true }
        if planSubtitles { vlcSubtitlesPlanned = true }
        // A channel opens as it always did with VLC (zapping waits for nothing more), but for a choice made on it.
        guard let item, !item.isLive || hasSessionChoice else { return }
        let wanted = wantedTracks(for: item)
        guard wanted.memory != nil || wanted.defaults != nil else { return }
        func stream(_ track: MediaTrack) -> StreamTrack { StreamTrack(language: TrackMemory.vlcLanguage(track.name), label: track.name) }
        let currentAudio = audio.firstIndex { $0.id == backend.selectedAudioTrackID }
        let currentSubtitles = subtitles.firstIndex { $0.id == backend.selectedSubtitleTrackID }
        let plan = TrackMemory.plan(audio: audio.map(stream), subtitles: subtitles.map(stream), memory: wanted.memory,
                                    defaults: wanted.defaults, currentAudio: currentAudio, currentSubtitles: currentSubtitles)
        if planAudio, let index = plan.audio, index != currentAudio { selectVLCAudioTrack(audio[index]) }
        guard planSubtitles, externalSubtitles.isEmpty else { return }
        if let index = plan.subtitles {
            if index != currentSubtitles { selectVLCSubtitleTrack(subtitles[index]) }
        } else if TrackMemory.subtitlesOff(memory: wanted.memory, defaults: wanted.defaults), currentSubtitles != nil {
            // Off only when the title or the profile says so: else VLC's own pick (forced subtitles) stays.
            selectVLCSubtitleTrack(nil)
        }
    }

    private func handleVLCTime(_ current: Double, _ total: Double) {
        guard activeEngine == .vlc else { return }
        if let start = pendingStart {
            guard current < start - 15 else {
                pendingStart = nil
                currentTime = current
                return
            }
            // Still near the beginning: `:start-time` was ignored. Seek once; past that, take what plays.
            if !vlcStartSeekSent {
                vlcStartSeekSent = true
                vlcBackend?.seek(to: start)
                return
            }
            if current < 10 { return }
            pendingStart = nil
        }
        if isLive, current > currentTime { liveReconnects.moved(now: clock) }
        currentTime = current
        vlcTimeToldAt = clock
        updateSubtitleLine()
        if total > 0 && total != duration {
            duration = total
            offerResume(length: total)
        }
        if state == .loading { state = .playing }
        readVLCCreditsStart()
        reportProgress(force: false)
    }

    private func handleVLCFailure() {
        #if TESTFLIGHT_DOWNLOADS || DEBUG
        diagnostics?.vlcFailed()
        #endif
        if isLive { liveReconnects.stopped() }
        let message = String(localized: "The stream could not be opened, even with the VLC engine. It may be offline or blocked by the provider.")
        if candidateIndex + 1 < candidates.count {
            moveOn(to: candidateIndex + 1, after: (message, .provider))
            return
        }
        // A film or an episode: the same source again after a wait (VLC does not say what failed).
        if recover(from: .other, saying: (message, .provider)) { return }
        if autoRetry, isLive {
            reconnectLive(.failed, failure: (message, .provider))
            return
        }
        #if TESTFLIGHT_DOWNLOADS || DEBUG
        diagnostics?.live(.failed, .error)
        #endif
        state = .failed(message: message, attribution: .provider)
        lookUpSources()
    }

    private func startVLC(url: URL, item: PlaybackItem) {
        emptyPlayer()
        activeEngine = .vlc
        let backend = vlc()
        pendingStart = Self.resumeStart(for: item)
        vlcStartSeekSent = false
        // Each stream VLC opens (a retry, a fallback) lists its tracks again: the title's and the session's are picked again.
        vlcAudioPlanned = false
        vlcSubtitlesPlanned = false
        // The language names VLC's track names are read with, ready before it lists them (off the main actor, once).
        Task.detached(priority: .utility) { TrackMemory.prepareVLCNames() }
        if let pendingStart { currentTime = pendingStart }
        let caching = item.isLive
            ? PlaybackBuffer.seconds(setting: liveBufferSetting, automatic: VLCBackend.liveBuffer.seconds)
            : PlaybackBuffer.seconds(setting: vodBufferSetting, automatic: VLCBackend.filmBuffer.seconds)
        noteAttempt(url, engine: "VLC, buffer \(caching.formatted()) s")
        backend.load(url: url, headers: item.headers, startPosition: item.startPosition, isLive: item.isLive, caching: caching, autoplay: playsWhenReady,
                     subtitleDelay: vlcSubtitleOffset)
        backend.setRate(item.isLive ? 1 : rate)
        backend.setMuted(isMuted)
        // VLC reports nothing until it plays.
        if !playsWhenReady { state = .paused }
    }

    private func stopVLC() {
        guard let vlcBackend, activeEngine == .vlc else { return }
        activeEngine = .apple
        vlcBackend.stop()
    }

    private func playVLC() {
        if state == .ended {
            vlcBackend?.seek(to: 0)
            recoveryOpened(at: 0)
        }
        vlcBackend?.play()
    }

    private func pauseVLC() { vlcBackend?.pause() }
    private func seekVLC(to seconds: Double) { vlcBackend?.seek(to: seconds) }
    private func setVLCRate(_ rate: Float) { vlcBackend?.setRate(rate) }
    private func setVLCMuted(_ muted: Bool) { vlcBackend?.setMuted(muted) }

    private func selectVLCAudioTrack(_ track: MediaTrack) {
        vlcBackend?.selectAudioTrack(track)
        selectedAudioTrackID = track.id
    }

    private func selectVLCSubtitleTrack(_ track: MediaTrack?) {
        vlcBackend?.selectSubtitleTrack(track)
        selectedSubtitleTrackID = track?.id
    }

    private func applyVLCAspect() {
        vlcBackend?.apply(aspect, viewSize: vlcViewSize)
    }
    #else
    func attachVLCDrawable(_ view: AnyObject) {}
    private func startVLC(url: URL, item: PlaybackItem) {}
    private func stopVLC() {}
    private func playVLC() {}
    private func pauseVLC() {}
    private func seekVLC(to seconds: Double) {}
    private func setVLCRate(_ rate: Float) {}
    private func setVLCMuted(_ muted: Bool) {}
    private func selectVLCAudioTrack(_ track: MediaTrack) {}
    private func selectVLCSubtitleTrack(_ track: MediaTrack?) {}
    private func applyVLCAspect() {}
    #endif
}
