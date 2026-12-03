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
/// `rate-prompt`, never synced nor exported, left out of the device's backups), and when the viewer is back on a page
/// after one, the root view asks the system for its own prompt (`requestReview`) if `RatePrompt` allows it. What is
/// kept is in memory once read; the file is read and written off the main actor, and not at all at launch.
extension AppModel {
    static let ratePromptDocumentName = "rate-prompt"

    /// The app's version, as the App Store knows it.
    static var marketingVersion: String {
        Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? ""
    }

    private var ratePromptNow: Int64 { Int64(ratePromptClock().timeIntervalSince1970) }

    /// Changes what is kept: at once when it was read, otherwise once it is (read off the main actor, the first time).
    private func changeRatePrompt(_ change: @escaping (RatePromptState) -> RatePromptState) {
        if let state = ratePromptState {
            keepRatePrompt(change(state))
            return
        }
        ratePromptPendingChanges.append(change)
        guard ratePromptLoad == nil else { return }
        let store = userStore
        let name = Self.ratePromptDocumentName
        ratePromptLoad = Task { [weak self] in
            let loaded = await Task.detached(priority: .utility) { store.load(RatePromptState.self, name: name) }.value
            guard let self else { return }
            var state = self.ratePromptState ?? loaded ?? RatePromptState()
            for change in self.ratePromptPendingChanges { state = change(state) }
            self.ratePromptPendingChanges = []
            self.ratePromptLoad = nil
            self.keepRatePrompt(state)
        }
    }

    /// Keeps `state` in memory, and writes it off the main actor, one write after the other, out of the backups.
    private func keepRatePrompt(_ state: RatePromptState) {
        ratePromptState = state
        let store = userStore
        let name = Self.ratePromptDocumentName
        let previous = ratePromptSave
        ratePromptSave = Task.detached(priority: .utility) {
            await previous?.value
            try? store.save(state, name: name)
            for file in [store.url(for: name), store.url(for: name).appendingPathExtension("bak")] {
                var url = file
                var values = URLResourceValues()
                values.isExcludedFromBackup = true
                try? url.setResourceValues(values)
            }
        }
    }

    /// A film or an episode (`key`: its progress key) just watched to the end, in the profile `owner` it played in:
    /// counted once, unless that profile is a Kids one.
    func noteTitleFinished(owner: UUID, key: String) {
        let profile = profiles.first { $0.id == owner } ?? activeProfile
        guard !profile.isKids else { return }
        ratePromptFinishedTitle = true
        let now = ratePromptNow
        changeRatePrompt { RatePrompt.finished($0, key: key, now: now) }
    }

    /// A playback starts: an error before it is over.
    func notePlaybackStartedForRatePrompt() {
        ratePromptFailed = false
    }

    /// A playback ended (`endSession`, `failed`: its player showed an error, read before it was stopped): an error then
    /// means no ask; with nothing left playing, the root view may ask.
    func notePlaybackEndedForRatePrompt(failed: Bool) {
        if failed { ratePromptFailed = true }
        if ratePromptFinishedTitle && !isPlayingAnything { ratePromptMoment &+= 1 }
    }

    /// Ondo went to the background: a title finished before is no longer a moment to ask, hours later when it comes back.
    func noteBackgroundForRatePrompt() {
        ratePromptFinishedTitle = false
        ratePromptFailed = false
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
        guard finished, let state = ratePromptState else { return false }
        let moment = RatePromptMoment(now: ratePromptNow, version: Self.marketingVersion, finishedTitle: true, kids: activeProfile.isKids,
                                      playing: isPlayingAnything, playlistLoaded: phase == .loaded, failed: failed)
        guard RatePrompt.shouldAsk(state, moment) else { return false }
        keepRatePrompt(RatePrompt.asked(state, now: moment.now, version: moment.version))
        return true
    }
}
