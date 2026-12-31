import SwiftUI
import IPTVCore

/// Moves the subtitles earlier or later over the film, which goes on: the viewer sees and hears when they match.
struct SubtitleSyncCard: View {
    let controller: PlayerController
    let range: ClosedRange<Double>
    var onClose: () -> Void

    var body: some View {
        VStack(spacing: 10) {
            HStack {
                Text("Subtitle sync")
                    .font(.headline)
                Spacer()
                Button(action: onClose) {
                    Image(systemName: "xmark")
                        .frame(width: 32, height: 32)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Close")
                .accessibilityIdentifier("subtitleSyncClose")
            }
            Text(verbatim: PlayerController.subtitleOffsetText(controller.subtitleOffset))
                .font(.title3.weight(.semibold).monospacedDigit())
                .accessibilityIdentifier("subtitleSyncValue")
            HStack(alignment: .top, spacing: 24) {
                side("Earlier", steps: [-1, -SubtitleOffsets.step])
                side("Later", steps: [SubtitleOffsets.step, 1])
            }
            Button("Reset") { controller.setSubtitleOffset(0) }
                .disabled(controller.subtitleOffset == 0)
                .accessibilityIdentifier("subtitleSyncReset")
        }
        .foregroundStyle(.white)
        .padding(14)
        .frame(maxWidth: 320)
        .background(.black.opacity(0.8), in: RoundedRectangle(cornerRadius: 14))
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("subtitleSync")
    }

    private func side(_ title: LocalizedStringKey, steps: [Double]) -> some View {
        VStack(spacing: 4) {
            HStack(spacing: 8) {
                ForEach(steps, id: \.self) { step in
                    Button { controller.moveSubtitles(by: step) } label: {
                        Text(verbatim: step.formatted(.number.precision(.fractionLength(0...1)).sign(strategy: .always())))
                            .monospacedDigit()
                            .frame(minWidth: 40, minHeight: 28)
                    }
                    .buttonStyle(.bordered)
                    // Held down, it goes on.
                    .buttonRepeatBehavior(.enabled)
                    .disabled(step < 0 ? controller.subtitleOffset <= range.lowerBound : controller.subtitleOffset >= range.upperBound)
                    .accessibilityLabel(Text(verbatim: PlayerController.subtitleOffsetText(step)))
                }
            }
            Text(title)
                .font(.caption)
                .foregroundStyle(.white.opacity(0.75))
                .accessibilityHidden(true)
        }
    }
}
