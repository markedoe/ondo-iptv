import Accessibility
import Foundation
import IPTVCore
import Observation
import SwiftUI

/// A stream the film or the episode can play from: the one the viewer started (`kind` nil), or another one they may be
/// asked about (another stream of the same version, another picture, another language).
struct PlaySource: Identifiable, Equatable {
    /// The film's id, or the series' and the episode's: what the memory of failing sources keeps.
    let id: String
    /// What its version's chip says, with its place among the chip's streams when it has several ("Full HD · French
    /// (stream 2)").
    let label: String
    let streamURL: URL
    var fallbackURLs: [URL] = []
    var kind: AlternateSource.Kind?

    /// What the question and the list say of it: another language is always said.
    var offeredLabel: String {
        kind == .language ? String(localized: "\(label) (another language)") : label
    }
}

/// A change of source during this playback, for the notice, the player's information and the problem report.
struct SourceSwitch: Identifiable, Equatable {
    enum Reason: String {
        /// The viewer said yes when asked, the source not responding.
        case notResponding = "not_responding"
        /// The viewer went back to the previous version.
        case wentBack = "went_back"

        var label: String {
            switch self {
            case .notResponding: String(localized: "source not responding")
            case .wentBack: String(localized: "went back")
            }
        }
    }

    let id = UUID()
    let at: Date
    let from: String
    let to: String
    let reason: Reason

    static func == (lhs: SourceSwitch, rhs: SourceSwitch) -> Bool { lhs.id == rhs.id }
}

/// What recovery is doing, said in a line over the picture without stopping anything.
enum RecoveryNotice: Equatable {
    case reconnecting(attempt: Int, of: Int)
    case waitingForNetwork
    /// The provider asked to wait: the seconds left.
    case busy(seconds: Int)
    /// The picture waits on a source known to be slow: nothing is being done, the data comes when it comes.
    case slowSource

    var text: String {
        switch self {
        case .reconnecting(let attempt, let of): String(localized: "Reconnecting… \(attempt)/\(of)")
        case .waitingForNetwork: String(localized: "Waiting for the network…")
        case .busy(let seconds): String(localized: "The provider is busy. Trying again in \(seconds) s")
        case .slowSource: String(localized: "Slow source: waiting for the video…")
        }
    }
}

/// The source a film or an episode plays from during this playback, always in the viewer's hands
/// (docs/PLAYBACK-RECOVERY.md):
///
/// - **Asked**: nothing here changes the source by itself. `offer` only shows the question; `accept`, `choose` and
///   `back` are the viewer's. A slow source with no other one to offer is asked about too (`tooSlow`).
/// - **Visible**: `notice` says what was left and what plays ("Full HD → HD"), `current` stays shown with the title,
///   and `history` lists every change.
/// - **Reversible**: `back` returns to the source before the last change, where the film is now.
/// - **For this playback only**: the version chosen on the title's page is never touched, and nothing is kept.
@MainActor
@Observable
final class SourceSwitching {
    /// What plays now; nil before the title's sources are known (it plays its own).
    private(set) var current: PlaySource?
    /// What played before the last change: Back to the previous version returns to it.
    private(set) var previous: PlaySource?
    /// The other sources, in the order they are asked about.
    private(set) var alternates: [PlaySource] = []
    /// The question on screen: switch to this source?
    private(set) var prompt: PlaySource?
    /// The source playing was too slow when `prompt` was asked, not silent: the question says which.
    private(set) var promptIsSlow = false
    /// The other question on screen: the source is too slow and there is no other one to offer. Keep trying, or again?
    private(set) var tooSlow = false
    /// The change just made, shown a few seconds with Back to the previous version.
    private(set) var notice: SourceSwitch?
    /// Every change of this playback, the first first.
    private(set) var history: [SourceSwitch] = []

    /// The sources the viewer said no to: not asked about again during this playback.
    @ObservationIgnored private var declined = Set<String>()
    @ObservationIgnored private var noticeTask: Task<Void, Never>?

    /// Where the film is now, in seconds.
    @ObservationIgnored var position: () -> Double = { 0 }
    /// The source plays from the position: the connection of the one playing closes first.
    @ObservationIgnored var play: (PlaySource, Double) -> Void = { _, _ in }
    /// The viewer answered Keep trying.
    @ObservationIgnored var onKeepTrying: () -> Void = {}
    /// The viewer asked for the source playing to open again where the film is.
    @ObservationIgnored var onTryAgain: () -> Void = {}
    /// A line for the problem report.
    @ObservationIgnored var note: (String) -> Void = { _ in }
    /// VoiceOver says the question when it comes: it shows over the picture without taking the focus.
    @ObservationIgnored var announce: (String) -> Void = { question in
        var text = AttributedString(question)
        text.accessibilitySpeechAnnouncementPriority = .high
        AccessibilityNotification.Announcement(text).post()
    }
    #if TESTFLIGHT_DOWNLOADS || DEBUG
    /// Live diagnostics, told of the questions and the changes by kind, never by label; nil while it is off.
    @ObservationIgnored var diagnostics: () -> PlayerDiagnostics? = { nil }
    #endif
    /// The time of day, for the list of changes.
    @ObservationIgnored var wallClock: () -> Date = { Date() }

    /// How long the notice of a change stays.
    static let noticeSeconds: Double = 8

    /// Whether another source than the one started plays.
    var switched: Bool { current?.kind != nil }

    /// A question waits for the viewer's answer.
    var asks: Bool { prompt != nil || tooSlow }

    /// The question on screen, in words: why it is asked, and the source offered when there is one.
    var question: String? {
        if let prompt {
            return promptIsSlow
                ? String(localized: "This source is too slow. Switch to \(prompt.offeredLabel)?")
                : String(localized: "This source isn't responding. Switch to \(prompt.offeredLabel)?")
        }
        return tooSlow ? String(localized: "This source is too slow: the video keeps stopping.") : nil
    }

    /// Another title: nothing of the previous one's stays.
    func reset() {
        noticeTask?.cancel()
        current = nil
        previous = nil
        alternates = []
        withdraw()
        notice = nil
        history = []
        declined = []
    }

    /// The title's sources are known: `original` is the one started, `others` the ones to ask about, in order. What
    /// plays stays what plays.
    func known(original: PlaySource, others: [PlaySource]) {
        if current == nil { current = original }
        let playing = current?.id
        var seen = Set<String>()
        let all = ([original] + others).filter { $0.id != playing && seen.insert($0.id).inserted }
        // The source started is the way back, not a question: it comes last.
        alternates = all.filter { $0.kind != nil } + all.filter { $0.kind == nil }
    }

    /// The source playing is not responding: the first source not refused yet is asked about. Nothing changes. `slow`: it
    /// is too slow, which is asked about even with no other source to offer, and over the notice of a change.
    func offer(slow: Bool = false) {
        guard !asks, notice == nil || slow else { return }
        prompt = alternates.first { !declined.contains($0.id) && $0.kind != nil }
        promptIsSlow = slow && prompt != nil
        tooSlow = slow && prompt == nil
        guard let question else { return }
        #if TESTFLIGHT_DOWNLOADS || DEBUG
        diagnostics()?.source(.sourcePrompt(prompt?.kind, alternates: alternates.count, slow: slow))
        #endif
        dismissNotice()
        announce(question)
    }

    /// The viewer's yes to the question.
    func accept() {
        guard let target = prompt else { return }
        #if TESTFLIGHT_DOWNLOADS || DEBUG
        diagnostics()?.source(.sourceAccept(target.kind))
        #endif
        switchTo(target, reason: .notResponding)
    }

    /// The viewer's no: the source playing keeps being tried, and this one is not asked about again.
    func keepTrying() {
        #if TESTFLIGHT_DOWNLOADS || DEBUG
        if asks { diagnostics()?.source(.sourceKeepTrying(prompt?.kind)) }
        #endif
        if let prompt { declined.insert(prompt.id) }
        withdraw()
        onKeepTrying()
    }

    /// The viewer's other answer about a slow source: it opens again where the film is.
    func tryAgain() {
        withdraw()
        onTryAgain()
    }

    /// The question goes without an answer (the sleep timer, the source plays well again): nothing is refused.
    func withdraw() {
        prompt = nil
        promptIsSlow = false
        tooSlow = false
    }

    /// A source the viewer picked on the error screen.
    func choose(_ source: PlaySource) {
        switchTo(source, reason: .notResponding)
    }

    /// Back to the previous version, where the film is now.
    func back() {
        guard let target = previous else { return }
        switchTo(target, reason: .wentBack)
    }

    func dismissNotice() {
        noticeTask?.cancel()
        notice = nil
    }

    private func switchTo(_ target: PlaySource, reason: SourceSwitch.Reason) {
        guard let from = current, from.id != target.id else { return }
        let at = position()
        let change = SourceSwitch(at: wallClock(), from: from.label, to: target.label, reason: reason)
        previous = from
        current = target
        var seen = Set<String>()
        alternates = (alternates.filter { $0.id != target.id } + [from]).filter { seen.insert($0.id).inserted }
        // The source left for not responding is not asked about again.
        if reason == .notResponding { declined.insert(from.id) }
        withdraw()
        history.append(change)
        notice = change
        noticeTask?.cancel()
        noticeTask = Task { [weak self] in
            try? await Task.sleep(for: .seconds(SourceSwitching.noticeSeconds))
            guard !Task.isCancelled, let self, self.notice == change else { return }
            self.notice = nil
        }
        note("source: \(from.label) -> \(target.label) (\(reason.rawValue)) at \(Int(min(max(at, 0), 1e12))) s")
        #if TESTFLIGHT_DOWNLOADS || DEBUG
        diagnostics()?.source(.sourceSwitch(from: from.kind, to: target.kind, reason == .wentBack ? .wentBack : .notResponding, position: at))
        #endif
        play(target, at)
    }
}
