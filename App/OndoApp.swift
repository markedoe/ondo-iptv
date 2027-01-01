import SwiftUI
import AVFoundation
import IPTVCore

@main
struct OndoApp: App {
    @State private var model = AppModel()
    @Environment(\.scenePhase) private var scenePhase
    #if os(iOS)
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var appDelegate
    #endif

    init() {
        Artwork.configurePipeline()
        ReminderNotificationRouter.shared.install()
        #if os(iOS)
        // Keep audio playing with the silent switch on, in the background and in PiP.
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .moviePlayback, policy: .longFormVideo)
        CastManager.shared.configure()
        #endif
    }

    var body: some Scene {
        WindowGroup {
            // The posters' TMDb scores, read by the badges alone (`PosterScoresProvider`).
            PosterScoresProvider { RootView() }
                .environment(model)
                #if TESTFLIGHT_DOWNLOADS || DEBUG
                .liveDiagnosticsMark()
                #endif
                .preferredColorScheme(.dark)
                #if os(macOS) && DEBUG
                .background { if ScreenshotRoute.sizesWindow { ScreenshotWindowSizer() } }
                #endif
                #if os(macOS)
                // The version played first suits the screen: another display plugged in, or the window moved to one.
                .onReceive(NotificationCenter.default.publisher(for: NSApplication.didChangeScreenParametersNotification)) { _ in model.screenChanged() }
                .onReceive(NotificationCenter.default.publisher(for: NSWindow.didChangeScreenNotification)) { _ in model.screenChanged() }
                #endif
        }
        .onChange(of: scenePhase) { _, phase in
            if phase != .active { model.flush() } else { model.startCarouselDay() }
            if phase == .background {
                model.lockParentalControl()
                model.noteBackgroundForRatePrompt()
            }
            // Sync on the local network runs while the app is open, and stops in the background.
            model.setInForeground(phase != .background)
            // The Mac's own signal is LiveDiagnostics' (its windows covered, hidden or closed).
            #if os(iOS) && (TESTFLIGHT_DOWNLOADS || DEBUG)
            LiveDiagnostics.shared.setOnScreen(phase != .background)
            #endif
        }
        #if os(macOS)
        .defaultSize(width: 1180, height: 760)
        .commands {
            AppCommands(model: model)
            PlaybackCommands()
            HelpCommands()
        }
        #endif

        #if os(macOS)
        WindowGroup("Player", id: "player", for: UUID.self) { $sessionID in
            PlayerWindow(sessionID: sessionID)
                .environment(model)
                .preferredColorScheme(.dark)
        }
        .defaultSize(width: 960, height: 540)
        .windowToolbarStyle(.unifiedCompact(showsTitle: true))
        // The Playback menu is declared once, with the main window: commands are app-wide on macOS.

        Window("Multiview", id: "multiview") {
            MultiviewWindow()
                .environment(model)
                .preferredColorScheme(.dark)
        }
        .defaultSize(width: 1280, height: 720)

        Window("Ondo Help", id: "help") {
            NavigationStack { HelpView() }
                #if TESTFLIGHT_DOWNLOADS || DEBUG
                .liveDiagnosticsMark()
                #endif
                .preferredColorScheme(.dark)
        }
        .defaultSize(width: 720, height: 560)

        Settings {
            SettingsWindow()
                .environment(model)
                #if TESTFLIGHT_DOWNLOADS || DEBUG
                .liveDiagnosticsMark()
                #endif
                .frame(minWidth: 520, minHeight: 560)
                .preferredColorScheme(.dark)
        }
        #endif
    }
}

#if os(macOS)
/// The Settings window can open without the main window (the app relaunched with only Help or a player window): it
/// reads the documents itself, and shows none of the defaults in memory until then.
struct SettingsWindow: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        Group {
            if model.isReady {
                NavigationStack { SettingsView() }
            } else {
                ProgressView()
            }
        }
        .task { await model.bootstrap() }
    }
}

struct AppCommands: Commands {
    let model: AppModel

    var body: some Commands {
        CommandGroup(after: .newItem) {
            Button("Refresh Playlist") {
                Task { await model.refreshActivePlaylist() }
            }
            .keyboardShortcut("r", modifiers: [.command])
            Button("Refresh TV Guide") {
                model.refreshGuide()
            }
            .keyboardShortcut("r", modifiers: [.command, .shift])
        }
    }
}
#endif
