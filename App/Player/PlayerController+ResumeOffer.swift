import Foundation
import IPTVCore

/// The place another version of the film was left at, offered once this one's length is read and is the same
/// (docs/VERSIONS.md, "Where a film goes on"). The film plays on meanwhile and never moves without the viewer's yes.
/// The same as Android's `PlayerActivity.offerResume`.
extension PlayerController {
    /// How long the place is offered, in seconds.
    static let resumeOfferTime: Double = 20

    /// The player read a length: compared once with the other versions'.
    func offerResume(length: Double) {
        guard let places = elsewhere, places.itemID == item?.id, length.isFinite, length > 0 else { return }
        elsewhere = nil
        guard !sources.asks, !isCasting, let place = SharedResume.offer(length: length, places.places) else { return }
        note("another version's place offered")
        resumeOffer = place
        resumeOfferTask = Task { [weak self] in
            try? await Task.sleep(for: .seconds(Self.resumeOfferTime))
            guard !Task.isCancelled else { return }
            self?.closeResumeOffer()
        }
    }

    func resumeElsewhere() {
        guard let place = resumeOffer else { return }
        closeResumeOffer()
        seek(to: place)
    }

    /// Not now, no answer, or something else to say.
    func closeResumeOffer() {
        resumeOfferTask?.cancel()
        resumeOfferTask = nil
        if resumeOffer != nil { resumeOffer = nil }
    }
}
