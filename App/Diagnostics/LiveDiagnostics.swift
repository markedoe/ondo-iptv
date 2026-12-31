#if TESTFLIGHT_DOWNLOADS || DEBUG
import Foundation
import Observation
#if os(macOS)
import AppKit
#endif

/// Settings → Diagnostics → Live diagnostics (docs/DIAGNOSTICS.md), in the TestFlight edition only: the App Store edition is
/// built without this code. Off until the viewer turns it on with a diagnostics code, six digits valid once for 10
/// minutes, which Ondo's relay trades for a session. The session, its token and its salt live in memory only: nothing is
/// written to the disk, so a new launch starts with it off and every activation needs a new code. It ends when the viewer
/// turns it off, when Ondo leaves the screen (not in picture in picture) or when the relay ends it.
///
/// Off, nothing runs: no session, no connection, no timer, and no player is listened to.
@MainActor
@Observable
final class LiveDiagnostics {
    /// The app's own. Replaced by tests.
    static var shared = LiveDiagnostics(address: RelayClient.address(in: Bundle.main.infoDictionary))

    /// The session running, nil while Live diagnostics is off.
    private(set) var session: DiagnosticsSession?
    /// Why the last session ended, until another starts.
    private(set) var lastStop: DiagnosticsStop?

    /// Nil in a build made without a relay, which then has no Diagnostics in Settings.
    @ObservationIgnored private let address: URL?
    @ObservationIgnored private let makeClient: (URL) -> RelayClient
    /// The players telling this session what they do.
    @ObservationIgnored private var players: [PlayerDiagnostics] = []
    /// The players with a stream open, held weakly: a session that starts follows them at once.
    @ObservationIgnored private let openPlayers = NSHashTable<PlayerController>.weakObjects()
    /// Counts the times it was turned off or Ondo left: a code answered after either starts nothing.
    @ObservationIgnored private var stops = 0
    @ObservationIgnored private var isOffScreen = false
    @ObservationIgnored private var leaving: Task<Void, Never>?
    #if os(macOS)
    @ObservationIgnored private var occlusion: NSObjectProtocol?
    #endif
    /// How long picture in picture has to start once Ondo is off the screen (it says so a moment later).
    @ObservationIgnored var pictureInPictureGrace: Duration = .seconds(1)

    init(address: URL?, makeClient: @escaping (URL) -> RelayClient = LiveDiagnostics.client) {
        self.address = address
        self.makeClient = makeClient
    }

    nonisolated static func client(_ address: URL) -> RelayClient {
        RelayClient(address: address, appVersion: Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "0")
    }

    /// This build has a relay: without one, Settings has no Diagnostics.
    var isAvailable: Bool { address != nil }

    // MARK: On and off

    /// Trades `typed` for a session and starts it when the relay accepts it; says what happened otherwise, and stays off.
    func turnOn(_ typed: String) async -> ClaimAnswer {
        if session != nil { return .accepted }
        guard let address else { return .unreachable }
        guard let code = DiagnosticsCode.code(typed) else { return .invalidCode }
        let before = stops
        let client = makeClient(address)
        let claim = await client.claim(code)
        guard claim.answer == .accepted else { return claim.answer }
        // Turned off, or Ondo gone, while the relay was asked.
        guard stops == before, session == nil else { return .unreachable }
        start(claim, with: client)
        // Started off the screen, it ended at once.
        return session == nil ? .unreachable : .accepted
    }

    private func start(_ claim: RelayClaim, with client: RelayClient) {
        let (id, token) = (claim.session, claim.token)
        let started = DiagnosticsSession(
            code: id,
            send: { batch in await client.send(batch, session: id, token: token) },
            onEnd: { [weak self] reason in Task { @MainActor [weak self] in self?.end(reason, only: id) } }
        )
        lastStop = nil
        session = started
        started.record(DeviceFacts.sessionStart())
        started.start()
        for controller in openPlayers.allObjects { controller.followDiagnostics() }
        #if os(macOS)
        // On a Mac, off the screen is every window hidden, minimised, closed or covered.
        occlusion = NotificationCenter.default.addObserver(forName: NSApplication.didChangeOcclusionStateNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.readOcclusion() }
        }
        readOcclusion()
        #endif
    }

    #if os(macOS)
    private func readOcclusion() { setOnScreen(NSApplication.shared.occlusionState.contains(.visible)) }
    #endif

    func turnOff() {
        stops += 1
        end(.turnedOff)
    }

    /// `only`: a relay's late answer about a session ends that one, never the next.
    private func end(_ reason: DiagnosticsStop, only id: String? = nil) {
        guard let ending = session, id == nil || ending.code == id else { return }
        session = nil
        lastStop = reason
        ending.stop()
        leaving?.cancel()
        leaving = nil
        for player in players { player.detach() }
        players = []
        #if os(macOS)
        if let occlusion { NotificationCenter.default.removeObserver(occlusion) }
        occlusion = nil
        isOffScreen = false
        #endif
    }

    // MARK: The screen

    /// Ondo came on the screen, or left it.
    func setOnScreen(_ onScreen: Bool) {
        guard isOffScreen == onScreen else { return }
        isOffScreen = !onScreen
        if onScreen {
            // Back before picture in picture was heard of: Ondo had left the screen.
            if leaving != nil { appLeft() }
        } else {
            screenChanged(waits: players.contains(where: { $0.mayStartPictureInPicture }))
        }
    }

    /// Picture in picture started or stopped in a player.
    func pictureInPictureChanged() { screenChanged(waits: true) }

    private func screenChanged(waits: Bool) {
        leaving?.cancel()
        leaving = nil
        guard isOffScreen else { return }
        // A code still on its way starts nothing either.
        guard session != nil, waits else {
            appLeft()
            return
        }
        guard !players.contains(where: { $0.isInPictureInPicture }) else { return }
        leaving = Task { [weak self, grace = pictureInPictureGrace] in
            try? await Task.sleep(for: grace)
            guard !Task.isCancelled else { return }
            self?.appLeft()
        }
    }

    private func appLeft() {
        stops += 1
        end(.appLeft)
    }

    // MARK: Players

    /// `controller` opens a stream: what tells the running session what it does; nil while Live diagnostics is off.
    func diagnostics(for controller: PlayerController) -> PlayerDiagnostics? {
        openPlayers.add(controller)
        guard let session else { return nil }
        if let known = controller.diagnostics, known.session === session { return known }
        let player = PlayerDiagnostics(session: session, controller: controller)
        players.append(player)
        return player
    }

    func closed(_ controller: PlayerController) {
        openPlayers.remove(controller)
        players.removeAll { $0 === controller.diagnostics }
    }
}
#endif
