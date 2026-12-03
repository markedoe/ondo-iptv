import Foundation
import IPTVCore

/// Ondo on the App Store: its public App Store ID (in every App Store address of the app), and the page where the viewer
/// writes a review, which Settings, Rate Ondo opens (docs/RATING.md).
enum AppStoreListing {
    static let appID = "6822389653"

    /// The App Store's write-a-review page of Ondo.
    static var writeReviewURL: URL {
        URL(string: "https://apps.apple.com/app/id\(appID)?action=write-review")!
    }
}

/// The rating prompt (docs/RATING.md): the titles watched to the end are counted on this device only (the document
/// `rate-prompt`, never synced nor exported), and when the viewer is back on a page after one, the root view asks the
/// system for its own prompt (`requestReview`) if `RatePrompt` allows it. Nothing is read at launch.
extension AppModel {
    static let ratePromptDocumentName = "rate-prompt"

    /// The app's version, as the App Store knows it.
    static var appVersion: String {
        Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? ""
    }

    private var ratePromptNow: Int64 { Int64(ratePromptClock().timeIntervalSince1970) }

    private var keptRatePrompt: RatePromptState {
        if let state = ratePromptState { return state }
        let state = userStore.load(RatePromptState.self, name: Self.ratePromptDocumentName) ?? RatePromptState()
        ratePromptState = state
        return state
    }

    private func keepRatePrompt(_ state: RatePromptState) {
        ratePromptState = state
        try? userStore.save(state, name: Self.ratePromptDocumentName)
    }

    /// A film or an episode just watched to the end, in the profile `owner` it played in: counted, unless that profile
    /// is a Kids one.
    func noteTitleFinished(owner: UUID) {
        let profile = profiles.first { $0.id == owner } ?? activeProfile
        guard !profile.isKids else { return }
        ratePromptFinishedTitle = true
        keepRatePrompt(RatePrompt.finished(keptRatePrompt, now: ratePromptNow))
    }

    /// A playback ended (`endSession`): an error then means no ask; with nothing left playing, the root view may ask.
    func notePlaybackEndedForRatePrompt(_ session: PlaybackSession) {
        if case .failed = session.controller.state { ratePromptFailed = true }
        if ratePromptFinishedTitle && !isPlayingAnything { ratePromptMoment &+= 1 }
    }

    /// Whether something plays: the player, picture in picture, multiview.
    var isPlayingAnything: Bool {
        !sessions.isEmpty || playbackRequest != nil || pictureInPictureSession != nil || isMultiviewPresented
            || !multiview.tiles.isEmpty
    }

    /// The viewer has been back on a page for a moment: whether to ask the system for its prompt now (the ask is then
    /// kept). Only after a title watched to the end since the last time: at launch, nothing is read.
    func takeRatePrompt() -> Bool {
        let finished = ratePromptFinishedTitle
        let failed = ratePromptFailed
        ratePromptFinishedTitle = false
        ratePromptFailed = false
        guard finished else { return false }
        #if os(tvOS)
        let television = true
        #else
        let television = false
        #endif
        let moment = RatePromptMoment(now: ratePromptNow, version: Self.appVersion, finishedTitle: true, kids: activeProfile.isKids,
                                      playing: isPlayingAnything, playlistLoaded: phase == .loaded, failed: failed,
                                      television: television)
        let state = keptRatePrompt
        guard RatePrompt.shouldAsk(state, moment) else { return false }
        keepRatePrompt(RatePrompt.asked(state, now: moment.now, version: moment.version))
        return true
    }
}
