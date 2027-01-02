import SwiftUI
import IPTVCore

/// What recovery is doing, said in a line over the picture: it takes no tap and stops nothing.
struct RecoveryPill: View {
    let notice: RecoveryNotice

    var body: some View {
        Text(notice.text)
            .font(.callout.weight(.medium).monospacedDigit())
            .foregroundStyle(.white)
            .padding(.horizontal, 14)
            .padding(.vertical, 8)
            .background(.black.opacity(0.7), in: Capsule())
            .allowsHitTesting(false)
            .accessibilityIdentifier("recoveryPill")
    }
}

/// The question about another source (docs/PLAYBACK-RECOVERY.md): the film is never switched without the viewer's yes.
/// It covers a corner of the picture only; the source playing keeps being tried while it shows.
struct SwitchPromptCard: View {
    /// `SourceSwitching.question`: not responding, or too slow.
    let question: String
    var onSwitch: () -> Void
    var onKeepTrying: () -> Void

    var body: some View {
        SourceQuestionCard(text: question, action: Text("Switch"),
                           actionIdentifier: "switchAccept", onAction: onSwitch, onKeepTrying: onKeepTrying)
    }
}

/// The same question about a source too slow, when there is no other one to offer: Try Again (it opens again), or Keep
/// trying.
struct SlowSourceCard: View {
    let question: String
    var onTryAgain: () -> Void
    var onKeepTrying: () -> Void

    var body: some View {
        SourceQuestionCard(text: question, action: Text("Try Again"),
                           actionIdentifier: "slowTryAgain", onAction: onTryAgain, onKeepTrying: onKeepTrying)
    }
}

/// The place another version of the film was left at (`PlayerController.offerResume`): Resume there, or Not Now.
struct ResumeOfferCard: View {
    let place: Double
    var onResume: () -> Void
    var onNotNow: () -> Void

    var body: some View {
        SourceQuestionCard(text: Self.text(place), action: Text("Resume"), actionIdentifier: "resumeAccept",
                           decline: Text("Not Now"), declineIdentifier: "resumeNotNow", identifier: "resumeOffer",
                           onAction: onResume, onKeepTrying: onNotNow)
    }

    static func text(_ place: Double) -> String {
        String(localized: "Resume at \(Formatting.clock(place))? You were watching another version of this film.")
    }
}

private struct SourceQuestionCard: View {
    let text: String
    let action: Text
    let actionIdentifier: String
    var decline = Text("Keep trying")
    var declineIdentifier = "switchKeepTrying"
    var identifier = "switchPrompt"
    var onAction: () -> Void
    var onKeepTrying: () -> Void

    var body: some View {
        VStack(spacing: 12) {
            Text(verbatim: text)
                .font(.callout)
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityIdentifier("\(identifier)Text")
            HStack(spacing: 12) {
                Button(action: onAction) { action }
                    .buttonStyle(.ondoProminent)
                    .accessibilityIdentifier(actionIdentifier)
                Button(action: onKeepTrying) { decline }
                    .buttonStyle(.bordered)
                    .accessibilityIdentifier(declineIdentifier)
            }
        }
        .foregroundStyle(.white)
        .padding(16)
        .frame(maxWidth: 420)
        .background(.black.opacity(0.8), in: RoundedRectangle(cornerRadius: 16))
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier(identifier)
    }
}

/// The change of source just made, named both ways, with the way back; it stays a few seconds.
struct SwitchNoticeCard: View {
    let change: SourceSwitch
    var onBack: () -> Void

    var body: some View {
        VStack(spacing: 10) {
            Text("Switched: \(change.from) → \(change.to)")
                .font(.callout.weight(.medium))
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityIdentifier("switchNoticeText")
            Button("Back to the previous version", action: onBack)
                .buttonStyle(.bordered)
                .accessibilityIdentifier("switchBack")
        }
        .foregroundStyle(.white)
        .padding(14)
        .frame(maxWidth: 420)
        .background(.black.opacity(0.8), in: RoundedRectangle(cornerRadius: 16))
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("switchNotice")
    }
}

/// Under Retry on the error: the way back to the previous version, and the other sources of the film or the episode.
/// The viewer's to choose, never taken alone.
struct SourceChoices: View {
    let alternates: [PlaySource]
    let previous: PlaySource?
    var onChoose: (PlaySource) -> Void
    var onBack: () -> Void

    /// How many other sources the error lists.
    static let shown = 3

    private var offered: [PlaySource] {
        Array(alternates.filter { $0.kind != nil && $0.id != previous?.id }.prefix(Self.shown))
    }

    var body: some View {
        if previous != nil || !offered.isEmpty {
            VStack(spacing: 8) {
                if previous != nil {
                    Button("Back to the previous version", action: onBack)
                        .buttonStyle(.bordered)
                        .accessibilityIdentifier("errorBack")
                }
                ForEach(Array(offered.enumerated()), id: \.element.id) { index, source in
                    Button("Switch to \(source.offeredLabel)") { onChoose(source) }
                        .buttonStyle(.bordered)
                        .accessibilityIdentifier("errorSwitch-\(index)")
                }
            }
        }
    }
}

/// With the statistics: what plays, and every change of source of this playback (when, from, to, why).
struct SourceSwitchesPanel: View {
    let playing: String
    let history: [SourceSwitch]

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text("Playing: \(playing)").fontWeight(.semibold)
            ForEach(history) { change in
                Text(verbatim: "\(change.at.formatted(date: .omitted, time: .shortened))  \(change.from) → \(change.to) · \(change.reason.label)")
                    .foregroundStyle(.white.opacity(0.8))
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .font(.caption)
        .foregroundStyle(.white)
        .padding(12)
        .frame(maxWidth: 340, alignment: .leading)
        .background(.black.opacity(0.7), in: RoundedRectangle(cornerRadius: 12))
        .allowsHitTesting(false)
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("sourceSwitches")
    }
}
