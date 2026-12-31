#if TESTFLIGHT_DOWNLOADS || DEBUG
import SwiftUI

// The texts are in Diagnostics.xcstrings, a table of their own that the App Store edition is built without (project.yml).

/// What the Diagnostics screen says of a code, or of why a session ended.
enum DiagnosticsMessage: Equatable {
    case answer(ClaimAnswer)
    case stopped(DiagnosticsStop)

    /// Nil for a session the viewer ended: nothing to say.
    var text: String? {
        switch self {
        case .answer(.accepted): String(localized: "Code accepted: live diagnostics is on.", table: "Diagnostics")
        case .answer(.refused): String(localized: "This code is wrong, already used or expired. Ask for a new one.", table: "Diagnostics")
        case .answer(.tooMany): String(localized: "Too many tries, try again later.", table: "Diagnostics")
        case .answer(.unreachable): String(localized: "The diagnostics relay could not be reached. Check the connection and try again.", table: "Diagnostics")
        case .answer(.invalidCode): String(localized: "A diagnostics code is 6 digits.", table: "Diagnostics")
        case .stopped(.appLeft): String(localized: "Live diagnostics turned itself off when Ondo left the screen.", table: "Diagnostics")
        case .stopped(.sessionRefused): String(localized: "Live diagnostics stopped: the relay ended this session.", table: "Diagnostics")
        case .stopped(.relayFull): String(localized: "Live diagnostics stopped: the relay holds no more for this session.", table: "Diagnostics")
        case .stopped(.turnedOff): nil
        }
    }

    var isGood: Bool { self == .answer(.accepted) }
}

/// The states of the Diagnostics screen: off, a code asked for, being checked, on; and what it says.
@MainActor
@Observable
final class LiveDiagnosticsForm {
    @ObservationIgnored let diagnostics: LiveDiagnostics
    private(set) var asksCode = false
    private(set) var isChecking = false
    private(set) var code = ""
    private var answer: ClaimAnswer?

    init(diagnostics: LiveDiagnostics) { self.diagnostics = diagnostics }

    var isOn: Bool { diagnostics.session != nil || asksCode }
    var showsCodeField: Bool { asksCode && diagnostics.session == nil }
    var canStart: Bool { code.count == DiagnosticsCode.length && !isChecking }

    /// "Accepted" holds only while its session runs: once it ended, why it ended shows instead.
    var message: DiagnosticsMessage? {
        if let answer, answer != .accepted || diagnostics.session != nil { return .answer(answer) }
        guard diagnostics.session == nil, let stop = diagnostics.lastStop else { return nil }
        return .stopped(stop)
    }

    func turn(on: Bool) {
        answer = nil
        asksCode = on
        code = ""
        if !on { diagnostics.turnOff() }
    }

    func enter(_ typed: String) {
        let digits = String(DiagnosticsCode.digits(typed).prefix(DiagnosticsCode.length))
        guard digits != code else { return }
        code = digits
        answer = nil
    }

    func start() async {
        guard canStart else { return }
        isChecking = true
        let result = await diagnostics.turnOn(code)
        isChecking = false
        // Turned off while the relay was asked: nothing to say.
        guard asksCode else { return }
        code = ""
        answer = result
        if result == .accepted { asksCode = false }
    }
}

/// The Diagnostics entry of Settings: the TestFlight edition only, and only when its build has a relay.
struct DiagnosticsSection: View {
    var body: some View {
        if LiveDiagnostics.shared.isAvailable {
            Section {
                NavigationLink {
                    LiveDiagnosticsView()
                } label: {
                    Label {
                        Text("Diagnostics", tableName: "Diagnostics")
                    } icon: {
                        Image(systemName: "waveform.path.ecg")
                    }
                }
                .accessibilityIdentifier("diagnosticsLink")
            }
        }
    }
}

/// Settings → Diagnostics (docs/DIAGNOSTICS.md): the Live diagnostics switch. Turned on, it asks for a diagnostics code,
/// which the relay checks; the session starts only once it accepts it. While a session runs its code shows large.
struct LiveDiagnosticsView: View {
    @State private var form = LiveDiagnosticsForm(diagnostics: .shared)
    /// What is in the field, before its digits are read (`LiveDiagnosticsForm.enter`).
    @State private var typed = ""
    @FocusState private var codeFocused: Bool

    var body: some View {
        Form {
            Section {
                Toggle(isOn: Binding(get: { form.isOn }, set: { form.turn(on: $0) })) {
                    Text("Live diagnostics", tableName: "Diagnostics")
                }
                    .accessibilityIdentifier("liveDiagnosticsSwitch")
                if form.showsCodeField {
                    codeField
                    Button(action: start) { Text("Start", tableName: "Diagnostics") }
                        .disabled(!form.canStart)
                        .accessibilityIdentifier("liveDiagnosticsStart")
                    if form.isChecking {
                        HStack(spacing: 8) {
                            ProgressView().controlSize(.small)
                            Text("Checking…").foregroundStyle(.secondary)
                        }
                    }
                }
                if let message = form.message, let text = message.text {
                    Label(text, systemImage: message.isGood ? "checkmark.circle" : "exclamationmark.triangle")
                        .font(.callout)
                        .foregroundStyle(message.isGood ? .green : .orange)
                        .accessibilityIdentifier("liveDiagnosticsMessage")
                }
            } footer: {
                VStack(alignment: .leading, spacing: 8) {
                    if form.showsCodeField { Text("Ask for a diagnostics code; it works once, for 10 minutes.", tableName: "Diagnostics") }
                    // swiftlint:disable:next line_length
                    Text("Sends the player's events to Ondo's diagnostics relay while it is on, to find out why a stream stops or loops. Off until you turn it on with a diagnostics code; it turns itself off as soon as Ondo leaves the screen.", tableName: "Diagnostics")
                    Text("Only playback events are sent: never addresses, logins or titles.", tableName: "Diagnostics")
                }
            }
            if let session = form.diagnostics.session {
                Section {
                    Text(verbatim: session.code)
                        .font(.system(size: 40, weight: .bold, design: .monospaced))
                        .minimumScaleFactor(0.5)
                        .lineLimit(1)
                        .textSelection(.enabled)
                        .accessibilityIdentifier("liveDiagnosticsSession")
                } header: {
                    Text("Session code", tableName: "Diagnostics")
                } footer: {
                    Text("Sending. It turns itself off when Ondo leaves the screen or when you turn it off here.", tableName: "Diagnostics")
                }
            }
        }
        .formStyle(.grouped)
        .navigationTitle(Text("Diagnostics", tableName: "Diagnostics"))
        .onChange(of: form.showsCodeField) { _, shown in codeFocused = shown }
        .onChange(of: form.code) { _, code in
            if typed != code { typed = code }
        }
    }

    private var codeField: some View {
        TextField(text: $typed) { Text("Diagnostics code", tableName: "Diagnostics") }
            #if os(iOS)
            .keyboardType(.numberPad)
            #endif
            .autocorrectionDisabled()
            .focused($codeFocused)
            .onSubmit(start)
            // The field keeps the digits only, written 0 to 9 whatever the keyboard.
            .onChange(of: typed) { _, text in
                form.enter(text)
                if typed != form.code { typed = form.code }
            }
            .accessibilityIdentifier("liveDiagnosticsCode")
    }

    private func start() {
        Task { await form.start() }
    }
}

/// The sign that Live diagnostics runs, at the bottom left of the player and of the app's pages: a red dot and
/// "Diagnostics on". Never hidden while a session runs; touches go through it.
private struct LiveDiagnosticsMark: ViewModifier {
    func body(content: Content) -> some View {
        content.overlay(alignment: .bottomLeading) {
            if LiveDiagnostics.shared.session != nil {
                HStack(spacing: 8) {
                    Circle().fill(.red).frame(width: 10, height: 10)
                    Text("Diagnostics on", tableName: "Diagnostics").font(.caption.weight(.semibold)).foregroundStyle(.white)
                }
                .padding(.horizontal, 12)
                .padding(.vertical, 6)
                .background(.black.opacity(0.7), in: Capsule())
                .padding(12)
                // Above the iPhone's tab bar.
                .padding(.bottom, Platform.isMac || Platform.isPad ? 0 : 52)
                .allowsHitTesting(false)
                .accessibilityElement(children: .combine)
                .accessibilityIdentifier("liveDiagnosticsMark")
            }
        }
    }
}

extension View {
    func liveDiagnosticsMark() -> some View { modifier(LiveDiagnosticsMark()) }
}
#endif
