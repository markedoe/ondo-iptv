import SwiftUI
import IPTVCore

/// The place another version of the film was left at, offered once this one's length is read and is the same
/// (docs/VERSIONS.md, "Where a film goes on"). The film plays on meanwhile and never moves without the viewer's yes.
/// The same as Android's `PlayerActivity.offerResume`.
extension PlayerController {
    /// How long the place is offered, in seconds on screen (`PlayerView`): a locked screen, picture in picture, the app
    /// behind or a question about the source only put it off.
    static let resumeOfferTime: Double = 20

    /// The player read a length: compared once with the other versions'. A question about the source shows first, over it.
    func offerResume(length: Double) {
        guard let places = elsewhere, places.itemID == item?.id, length.isFinite, length > 0 else { return }
        elsewhere = nil
        guard !isCasting, let place = SharedResume.offer(length: length, places.places) else { return }
        note("another version's place offered")
        resumeOffer = place
    }

    /// The place to show now. Not with the app behind, where its time on screen would run out unseen.
    func resumeOfferInView(_ scene: ScenePhase) -> Double? {
        isFailed || isPictureInPictureActive || scene == .background ? nil : resumeOffer
    }

    func resumeElsewhere() {
        guard let place = resumeOffer else { return }
        closeResumeOffer()
        seek(to: place)
    }

    /// Not now, no answer, or something else to say.
    func closeResumeOffer() {
        if resumeOffer != nil { resumeOffer = nil }
    }
}
