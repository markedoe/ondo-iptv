import SwiftUI
import IPTVCore
import UniformTypeIdentifiers

struct SettingsView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var showingExporter = false
    @State private var showingImporter = false
    @State private var backupDocument: BackupDocument?
    @State private var message: String?
    @State private var cacheSize: Int64 = 0
    @State private var confirmClearHistory = false
    @State private var tmdbKey = ""
    @State private var tmdbCheck: TMDbCheck?
    @Environment(\.openURL) private var openURL
    @State private var awaitingUnlock: BackupAction?
    @State private var unlockedAction: BackupAction?

    private func binding<T>(_ keyPath: WritableKeyPath<AppSettings, T>) -> Binding<T> {
        Binding(
            get: { model.settings[keyPath: keyPath] },
            set: { value in model.updateSettings { $0[keyPath: keyPath] = value } }
        )
    }

    /// The viewer's own TMDb token, named as on TMDb's API page, checked with TMDb before it is saved.
    private var tmdbSection: some View {
        Section {
            SecureField("API Read Access Token", text: $tmdbKey)
                .onSubmit(checkTMDbKey)
            HStack {
                Button("Check and Save", action: checkTMDbKey)
                    .disabled(tmdbKey.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || tmdbCheck == .checking)
                if tmdbCheck == .checking {
                    ProgressView().controlSize(.small)
                }
                if model.hasTMDbKey {
                    Spacer()
                    Button("Remove", role: .destructive) {
                        tmdbKey = ""
                        tmdbCheck = nil
                        model.setTMDbCredential(nil)
                    }
                }
            }
            tmdbStatus
            Link(destination: URL(string: "https://www.themoviedb.org/settings/api")!) {
                Text("Open TMDb's API Page")
            }
        } header: {
            Text(verbatim: "TMDb")
        } footer: {
            Text("""
            On themoviedb.org: your account → Settings → API. Copy the API Read Access Token (the long one); the API \
            Key works too. This product uses the TMDB API but is not endorsed or certified by TMDB.
            """)
        }
    }

    @ViewBuilder
    private var tmdbStatus: some View {
        switch tmdbCheck {
        case .refused:
            tmdbRefused
        case .unreachable:
            Label("TMDb could not be reached, so nothing was saved. Check the connection and try again.", systemImage: "wifi.exclamationmark")
                .font(.caption)
                .foregroundStyle(.orange)
        case .checking, .accepted, nil:
            if model.hasTMDbKey {
                // The saved token, refused later (one that came from another device is used as it comes).
                if model.isTMDbKeyRefused {
                    tmdbRefused
                } else {
                    Label("Accepted by TMDb: trending titles, missing background images and filmographies come from TMDb.", systemImage: "checkmark.circle")
                        .font(.caption)
                        .foregroundStyle(.green)
                }
            }
        }
    }

    private var tmdbRefused: some View {
        Label("TMDb refused it. Copy the whole API Read Access Token again (the API Key works too).", systemImage: "xmark.octagon")
            .font(.caption)
            .foregroundStyle(.red)
    }

    /// The language Ondo shows itself in, in that language ("Français").
    /// The languages a profile can choose for its sound and subtitles, each in the app's language ("French"), with
    /// `current` when it is another (one learned before profiles had their own).
    private func languageChoices(_ current: String?) -> some View {
        let codes = TrackMemory.choices + (current.map { TrackMemory.choices.contains($0) ? [] : [$0] } ?? [])
        return ForEach(codes, id: \.self) { code in
            Text(verbatim: Locale.current.localizedString(forLanguageCode: code)?.capitalized(with: .current) ?? code).tag(Optional(code))
        }
    }

    /// One of the open profile's languages, as a picker changes it.
    private func trackDefault(_ path: WritableKeyPath<TrackDefaults, String?>) -> Binding<String?> {
        Binding(
            get: { model.trackDefaults[keyPath: path] },
            set: { value in
                var defaults = model.trackDefaults
                defaults[keyPath: path] = value
                model.setTrackDefaults(defaults)
            }
        )
    }

    /// Automatic, then the buffer lengths in seconds (`PlaybackBuffer`).
    private var bufferChoices: some View {
        ForEach(PlaybackBuffer.choices, id: \.self) { seconds in
            if seconds == 0 {
                Text("Automatic").tag(seconds)
            } else {
                Text(verbatim: Duration.seconds(seconds).formatted(.units(allowed: [.seconds], width: .abbreviated))).tag(seconds)
            }
        }
    }

    private static var appLanguageName: String {
        let code = Bundle.main.preferredLocalizations.first ?? "en"
        return Locale.current.localizedString(forIdentifier: code)?.capitalized(with: Locale.current) ?? code
    }

    /// The system page where Ondo's language is chosen: Ondo's page in Settings (iPhone, iPad), Language & Region on
    /// the Mac.
    private func openAppLanguageSettings() {
        #if os(macOS)
        let address = "x-apple.systempreferences:com.apple.Localization-Settings.extension"
        #else
        let address = UIApplication.openSettingsURLString
        #endif
        if let url = URL(string: address) { openURL(url) }
    }

    private func checkTMDbKey() {
        let value = tmdbKey
        guard !value.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, tmdbCheck != .checking else { return }
        tmdbCheck = .checking
        Task {
            let check = await model.checkAndSaveTMDbCredential(value)
            tmdbCheck = check
            if check == .accepted { tmdbKey = "" }
        }
    }

    /// The app's version and its build number, as App Store Connect and TestFlight list them ("1.1.0 (24)").
    private var versionText: String {
        let info = Bundle.main.infoDictionary
        let short = info?["CFBundleShortVersionString"] as? String ?? "1.0"
        return (info?["CFBundleVersion"] as? String).map { "\(short) (\($0))" } ?? short
    }

    var body: some View {
        Form {
            Section {
                NavigationLink {
                    // Re-adding a playlist would bring it back without its locks: behind the PIN like backups.
                    ParentalGate { PlaylistsSettingsView() }
                } label: {
                    LabeledContent {
                        Text("\(model.playlists.count)")
                    } label: {
                        Label("Manage Playlists", systemImage: "list.bullet.rectangle")
                    }
                }
                if model.isXtream {
                    NavigationLink {
                        AccountInfoView()
                    } label: {
                        Label("Account Information", systemImage: "person.text.rectangle")
                    }
                }
                NavigationLink {
                    CategoryManagerView()
                } label: {
                    Label("Languages and Categories", systemImage: "line.3.horizontal.decrease.circle")
                }
                // The order is the device's: a kids profile does not change it, nor the selections, which are rows.
                if model.canChangeRowOrder {
                    NavigationLink {
                        SelectionsView()
                    } label: {
                        Label("My Selections", systemImage: "sparkles")
                    }
                    .accessibilityIdentifier("selectionsRow")
                }
                if model.canChangeRowOrder {
                    NavigationLink {
                        RowOrderView()
                    } label: {
                        Label("Row Order", systemImage: "list.bullet.indent")
                    }
                    .accessibilityIdentifier("rowOrderRow")
                }
                NavigationLink {
                    HiddenChannelsView()
                } label: {
                    LabeledContent {
                        Text("\(model.hiddenChannelIDs.count)")
                    } label: {
                        Label("Hidden Channels", systemImage: "eye.slash.circle")
                    }
                }
                Toggle(isOn: binding(\.hideWatchedMovies)) {
                    Label("Hide watched movies", systemImage: "eye.slash")
                }
            } header: {
                Text("Playlists")
            } footer: {
                Text("Movies you have finished no longer appear in Movies, on Home or in More Like This. Search, My List and collections still show them.")
            }

            Section {
                Toggle(isOn: binding(\.groupVersions)) {
                    Label("Group versions", systemImage: "square.stack")
                }
                .accessibilityIdentifier("groupVersionsSwitch")
            } footer: {
                Text("A film or a series the playlist lists several times (4K, HD, VOSTFR…) appears once; its page shows each version as a badge to choose from.")
            }

            Section {
                if PlayerEngine.isVLCAvailable {
                    Picker(selection: binding(\.playerEngine)) {
                        ForEach(PlayerEngine.allCases) { engine in
                            Text(engine.label).tag(engine)
                        }
                    } label: {
                        Label("Player Engine", systemImage: "cpu")
                    }
                }
                Picker(selection: binding(\.liveBuffer)) {
                    bufferChoices
                } label: {
                    Label("Buffer for live TV", systemImage: "gauge.with.dots.needle.33percent")
                }
                Picker(selection: binding(\.vodBuffer)) {
                    bufferChoices
                } label: {
                    Label("Buffer for movies & series", systemImage: "gauge.with.dots.needle.33percent")
                }
                Picker(selection: binding(\.defaultAspect)) {
                    ForEach(VideoAspect.allCases) { aspect in
                        Text(aspect.label).tag(aspect)
                    }
                } label: {
                    Label("Aspect Ratio", systemImage: "aspectratio")
                }
                Toggle(isOn: binding(\.resumePlayback)) {
                    Label("Resume movies and episodes", systemImage: "play.circle")
                }
                Toggle(isOn: binding(\.autoRetryStreams)) {
                    Label("Reconnect dropped streams", systemImage: "arrow.triangle.2.circlepath")
                }
                Toggle(isOn: binding(\.autoplayLastChannel)) {
                    Label("Play last channel at launch", systemImage: "tv")
                }
                Toggle(isOn: binding(\.showChannelNumbers)) {
                    Label("Show channel numbers", systemImage: "number")
                }
                #if os(iOS)
                Toggle(isOn: binding(\.landscapeForLive)) {
                    Label("Landscape for live TV", systemImage: "rotate.right")
                }
                Toggle(isOn: binding(\.landscapeForVOD)) {
                    Label("Landscape for movies & series", systemImage: "rotate.right")
                }
                #endif
            } header: {
                Text("Player")
            } footer: {
                Text("A longer buffer covers longer interruptions from the provider; the picture then takes longer to appear and to come back after a skip. Automatic adapts to the provider.")
            }

            // This profile's languages for a film or a series nothing was chosen for (docs/TRACKS.md).
            Section {
                Picker(selection: trackDefault(\.audio)) {
                    Text("Automatic").tag(String?.none)
                    languageChoices(model.trackDefaults.audio)
                } label: {
                    Label("Audio language", systemImage: "waveform")
                }
                .accessibilityIdentifier("audioLanguagePicker")
                Picker(selection: trackDefault(\.subtitles)) {
                    Text("Off").tag(String?.none)
                    languageChoices(model.trackDefaults.subtitles)
                } label: {
                    Label("Subtitle language", systemImage: "captions.bubble")
                }
                .accessibilityIdentifier("subtitleLanguagePicker")
            } footer: {
                Text("""
                For this profile, when nothing was chosen yet for a film or a series. The sound and subtitles you choose \
                in the player are kept for that film or series: its next episodes start with them. These languages also \
                choose which version of a title plays first.
                """)
            }

            Section {
                NavigationLink {
                    RemindersView()
                } label: {
                    LabeledContent {
                        Text("\(model.upcomingReminders.count)")
                    } label: {
                        Label("Reminders", systemImage: "bell")
                    }
                }
                Stepper(value: binding(\.epgDaysAhead), in: 1...7) {
                    Label("Days of guide: \(model.settings.epgDaysAhead)", systemImage: "calendar")
                }
                Button {
                    model.refreshGuide()
                } label: {
                    HStack {
                        Label("Refresh TV Guide", systemImage: "arrow.clockwise")
                        Spacer()
                        if model.epgPhase.isLoading { ProgressView().controlSize(.small) }
                    }
                }
                if case .failed(let error, _) = model.epgPhase {
                    Text(error).font(.caption).foregroundStyle(.red)
                } else if !model.epg.isEmpty {
                    LabeledContent("Programmes", value: model.epg.data.programCount.formatted())
                }
            } header: {
                Text("TV Guide")
            } footer: {
                Text("Extra XMLTV sources and time shift are set per playlist.")
            }

            Section("Profiles") {
                NavigationLink {
                    ParentalGate { ProfilesSettingsView() }
                } label: {
                    LabeledContent {
                        Text(model.activeProfile.name)
                    } label: {
                        Label("Profiles", systemImage: "person.2")
                    }
                }
            }

            Section("Parental Control") {
                NavigationLink {
                    ParentalGate { ParentalControlView() }
                } label: {
                    LabeledContent {
                        Text(model.settings.parentalControlEnabled ? "On" : "Off")
                    } label: {
                        Label("Parental Control", systemImage: "lock.shield")
                    }
                }
            }

            Section {
                NavigationLink {
                    SubtitleServicesView()
                } label: {
                    LabeledContent {
                        Text(model.subtitleServices.isEmpty ? String(localized: "Off") : "\(model.subtitleServices.count)")
                    } label: {
                        Label("Online Subtitles", systemImage: "captions.bubble")
                    }
                }
            } header: {
                Text("Subtitles")
            } footer: {
                Text("Your own keys for OpenSubtitles, SubDL and SubSource, to find subtitles from the player.")
            }

            tmdbSection

            Section {
                Toggle("Update Awards Automatically", isOn: binding(\.updateAwards))
            } header: {
                Text("Awards")
            } footer: {
                Text("Once a week, Ondo downloads the latest awards and festival selections (made from Wikidata) from GitHub, where the project is hosted. Nothing about you is sent.")
            }

            Section {
                LabeledContent {
                    Button(Self.appLanguageName, action: openAppLanguageSettings)
                } label: {
                    Label("App Language", systemImage: "globe")
                }
            } header: {
                Text("Language")
            } footer: {
                #if os(macOS)
                Text("Ondo's language is chosen in System Settings → General → Language & Region → Applications.")
                #else
                Text("Ondo's language is chosen in the Settings app, on Ondo's page.")
                #endif
            }

            Section {
                // Sync brings playlists and their logins in and sends them out, like backups: behind the PIN too.
                Toggle(isOn: Binding(
                    get: { model.settings.syncOnLocalNetwork },
                    set: { on in guarded(on ? .syncOn : .syncOff) }
                )) {
                    Label("Sync on this network", systemImage: "arrow.triangle.2.circlepath.circle")
                }
                .disabled(backupsBlocked)
                if model.settings.syncOnLocalNetwork {
                    LocalSyncStatus()
                }
            } footer: {
                // One sentence group, the same as Android's: the translation checks read single-line literals.
                // swiftlint:disable:next line_length
                Text("While Ondo is open, devices on this network with this setting on keep the same playlists, profiles (never their PINs), My List, collections, progress, row order, selections, hidden categories, TMDb token and subtitle service keys (with your OpenSubtitles login, if you entered one). iPhone, iPad and Mac sync with the network’s other Ondo devices, not with each other. Nothing leaves the local network, but playlist logins and the keys travel unencrypted on it: turn this on at home only.")
            }

            Section {
                Button {
                    guarded(.export)
                } label: {
                    Label("Export Backup…", systemImage: "square.and.arrow.up")
                }
                .disabled(backupsBlocked)
                Button {
                    guarded(.restore)
                } label: {
                    Label("Restore Backup…", systemImage: "square.and.arrow.down")
                }
                .disabled(backupsBlocked)
                Button {
                    Task {
                        await model.clearCaches()
                        cacheSize = await model.cacheSize()
                        message = String(localized: "Cache cleared.")
                    }
                } label: {
                    LabeledContent {
                        Text(Formatting.bytes(cacheSize))
                    } label: {
                        Label("Clear Cache", systemImage: "trash")
                    }
                }
                Button(role: .destructive) {
                    confirmClearHistory = true
                } label: {
                    Label("Clear Watch History", systemImage: "clock.badge.xmark")
                }
                if let message {
                    Text(message).font(.caption).foregroundStyle(.secondary)
                }
            } header: {
                Text("Data")
            } footer: {
                Text("Backups contain your playlists (including logins), My List, collections and history. Keep them private.")
            }

            #if TESTFLIGHT_DOWNLOADS || DEBUG
            DiagnosticsSection()
            #endif

            TipsSection(tips: model.tips)

            Section("About") {
                NavigationLink {
                    HelpView()
                } label: {
                    Label("Help", systemImage: "questionmark.circle")
                }
                .accessibilityIdentifier("helpLink")
                // The App Store's page to write a review, when the viewer chooses (docs/RATING.md): never the system's
                // rating prompt, which may show nothing from a button.
                Button {
                    openURL(AppStoreListing.writeReviewURL)
                } label: {
                    Label("Rate Ondo", systemImage: "star")
                }
                .accessibilityIdentifier("rateRow")
                LabeledContent("Version", value: versionText)
                Legal.disclaimer
                    .font(.footnote)
                    .foregroundStyle(.secondary)
            }
        }
        .formStyle(.grouped)
        .navigationTitle("Settings")
        .toolbar {
            #if os(iOS)
            ToolbarItem(placement: .confirmationAction) {
                Button("Done") { dismiss() }
            }
            #endif
        }
        .task { cacheSize = await model.cacheSize() }
        .fileExporter(isPresented: $showingExporter, document: backupDocument, contentType: .json, defaultFilename: "Ondo-Backup") { result in
            if case .failure(let error) = result { message = error.localizedDescription }
        }
        .fileImporter(isPresented: $showingImporter, allowedContentTypes: [.json]) { result in
            guard case .success(let url) = result else { return }
            Task {
                do {
                    let accessing = url.startAccessingSecurityScopedResource()
                    defer { if accessing { url.stopAccessingSecurityScopedResource() } }
                    try await model.importBackup(Data(contentsOf: url))
                    message = String(localized: "Backup restored.")
                } catch {
                    message = error.localizedDescription
                }
            }
        }
        .confirmationDialog("Clear the watch history?", isPresented: $confirmClearHistory, titleVisibility: .visible) {
            Button("Clear History", role: .destructive) { model.clearHistory() }
        }
        .sheet(item: $awaitingUnlock, onDismiss: {
            if let action = unlockedAction {
                unlockedAction = nil
                perform(action)
            }
        }) { action in
            PINPromptView { unlockedAction = action }
        }
    }

    /// A backup holds the provider logins, and restoring one changes the playlists: under parental control,
    /// both need the PIN. So does turning sync on or off, which sends and brings the same.
    private enum BackupAction: String, Identifiable {
        case export, restore, syncOn, syncOff
        var id: String { rawValue }
    }

    /// No PIN can unlock (a kids profile on a device without one): backups wait for a parent's profile.
    private var backupsBlocked: Bool {
        model.settingsNeedParentalUnlock && !model.hasParentalPIN
    }

    private func guarded(_ action: BackupAction) {
        if model.settingsNeedParentalUnlock {
            awaitingUnlock = action
        } else {
            perform(action)
        }
    }

    private func perform(_ action: BackupAction) {
        switch action {
        case .export:
            do {
                backupDocument = BackupDocument(data: try model.exportBackup())
                showingExporter = true
            } catch {
                message = error.localizedDescription
            }
        case .restore:
            showingImporter = true
        case .syncOn, .syncOff:
            model.setSyncOnLocalNetwork(action == .syncOn)
        }
    }
}

/// What sync on the local network found, and how it went with each device; or why it does not run.
private struct LocalSyncStatus: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        let sync = model.localSync
        if sync.problem == .localNetworkDenied {
            Label("Ondo may not use the local network. Allow it in the system settings, in Privacy & Security, Local Network.", systemImage: "exclamationmark.triangle")
                .font(.caption)
                .foregroundStyle(.orange)
        } else if sync.devices.isEmpty {
            HStack(spacing: 8) {
                ProgressView().controlSize(.small)
                Text("Looking for other devices with Ondo open…")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
        } else {
            ForEach(sync.devices) { device in
                LabeledContent {
                    status(of: device)
                } label: {
                    Label {
                        Text(verbatim: device.name)
                    } icon: {
                        Image(systemName: "tv")
                    }
                }
            }
        }
    }

    private func status(of device: LocalSync.Device) -> Text {
        if device.failures > 0 { return Text("Not reached, trying again") }
        if let syncedAt = device.syncedAt { return Text("Synced at \(syncedAt.formatted(date: .omitted, time: .shortened))") }
        return Text("Found")
    }
}

struct BackupDocument: FileDocument {
    static var readableContentTypes: [UTType] { [.json] }
    var data: Data

    init(data: Data) { self.data = data }

    init(configuration: ReadConfiguration) throws {
        data = configuration.file.regularFileContents ?? Data()
    }

    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: data)
    }
}

// MARK: - Playlists

struct PlaylistsSettingsView: View {
    @Environment(AppModel.self) private var model
    @State private var editing: Playlist?
    @State private var showingAdd = false
    @State private var pendingDelete: Playlist?

    var body: some View {
        List {
            ForEach(model.playlists) { playlist in
                HStack(spacing: 12) {
                    Image(systemName: playlist.id == model.activePlaylist?.id ? "checkmark.circle.fill" : "circle")
                        .foregroundStyle(playlist.id == model.activePlaylist?.id ? OndoColor.selected : .secondary)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(playlist.name).font(.body.weight(.medium))
                        Text(playlist.source.kindLabel + (model.lastRefresh(of: playlist).map { " · " + Formatting.relative($0) } ?? ""))
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                    Spacer()
                    Button {
                        editing = playlist
                    } label: {
                        Image(systemName: "pencil")
                    }
                    .buttonStyle(.borderless)
                    .accessibilityLabel("Edit")
                }
                .contentShape(Rectangle())
                .onTapGesture {
                    Task { await model.activate(playlist) }
                }
                .contextMenu {
                    Button("Edit") { editing = playlist }
                    Button("Refresh") {
                        Task {
                            await model.activate(playlist)
                            await model.refreshActivePlaylist()
                        }
                    }
                    Button("Delete", role: .destructive) { pendingDelete = playlist }
                }
            }
            .onMove { model.movePlaylists(fromOffsets: $0, toOffset: $1) }
            .onDelete { offsets in
                if let first = offsets.first { pendingDelete = model.playlists[first] }
            }
        }
        .navigationTitle("Playlists")
        .toolbar {
            ToolbarItem(placement: .primaryAction) {
                Button {
                    showingAdd = true
                } label: {
                    Label("Add Playlist", systemImage: "plus")
                }
            }
        }
        .sheet(item: $editing) { playlist in
            NavigationStack { AddPlaylistView(editing: playlist) }
                #if os(macOS)
                .frame(minWidth: 520, minHeight: 600)
                #endif
        }
        .sheet(isPresented: $showingAdd) {
            NavigationStack { AddPlaylistView() }
                #if os(macOS)
                .frame(minWidth: 520, minHeight: 600)
                #endif
        }
        .confirmationDialog(
            "Delete this playlist?",
            isPresented: Binding(get: { pendingDelete != nil }, set: { if !$0 { pendingDelete = nil } }),
            titleVisibility: .visible,
            presenting: pendingDelete
        ) { playlist in
            Button("Delete \(playlist.name)", role: .destructive) {
                Task { await model.deletePlaylist(playlist) }
            }
        } message: { _ in
            Text("Its items in My List, collections and history will be removed too.")
        }
    }
}

struct AccountInfoView: View {
    @Environment(AppModel.self) private var model
    @State private var account: XtreamAccountInfo?
    @State private var error: String?
    @State private var isChecking = false

    var body: some View {
        Form {
            if let account = account ?? model.content.account {
                Section("Account") {
                    LabeledContent("Username", value: account.username)
                    LabeledContent("Status") {
                        Label(account.status, systemImage: account.isActive ? "checkmark.seal.fill" : "exclamationmark.triangle.fill")
                            .foregroundStyle(account.isActive ? .green : .orange)
                    }
                    if let expiry = account.expiresAt {
                        LabeledContent("Expires", value: expiry.formatted(date: .long, time: .omitted))
                    } else {
                        LabeledContent("Expires", value: String(localized: "Never"))
                    }
                    if account.isTrial { LabeledContent("Trial", value: String(localized: "Yes")) }
                    if let created = account.createdAt {
                        LabeledContent("Created", value: created.formatted(date: .long, time: .omitted))
                    }
                }
                Section("Connections") {
                    LabeledContent("Active", value: account.activeConnections.map(String.init) ?? "–")
                    LabeledContent("Maximum", value: account.maxConnections.map(String.init) ?? "–")
                    LabeledContent("Formats", value: account.allowedOutputFormats.joined(separator: ", "))
                    if let timezone = account.serverTimeZone {
                        LabeledContent("Server time zone", value: timezone)
                    }
                }
                if let message = account.message {
                    Section("Message from the provider") { Text(message) }
                }
            }
            if let error {
                Section { Label(error, systemImage: "exclamationmark.triangle").foregroundStyle(.red) }
            }
            Section {
                Button {
                    Task { await check() }
                } label: {
                    HStack {
                        Label("Test Connection", systemImage: "antenna.radiowaves.left.and.right")
                        Spacer()
                        if isChecking { ProgressView().controlSize(.small) }
                    }
                }
            }
        }
        .formStyle(.grouped)
        .navigationTitle("Account")
        .task { await check() }
    }

    private func check() async {
        guard let credentials = model.activePlaylist?.source.xtreamCredentials else { return }
        isChecking = true
        defer { isChecking = false }
        do {
            account = try await XtreamClient(credentials: credentials, http: model.http, headers: model.activePlaylist?.headers ?? .none).authenticate()
            error = nil
        } catch let failure {
            error = failure.localizedDescription
        }
    }
}

// MARK: - Categories & parental control

struct ParentalControlView: View {
    @Environment(AppModel.self) private var model
    @State private var settingPIN = false
    @State private var type: ContentType = .live

    var body: some View {
        Form {
            Section {
                Toggle("Parental control", isOn: Binding(
                    get: { model.settings.parentalControlEnabled && model.hasParentalPIN },
                    set: { enabled in
                        if enabled {
                            settingPIN = true
                        } else {
                            model.setParentalPIN(nil)
                        }
                    }
                ))
                if model.settings.parentalControlEnabled && model.hasParentalPIN {
                    Button("Change PIN") { settingPIN = true }
                    if model.isParentalUnlocked {
                        Button("Lock Now") { model.lockParentalControl() }
                    }
                }
                Toggle("Lock adult categories automatically", isOn: Binding(
                    get: { model.settings.lockAdultCategoriesAutomatically },
                    set: { value in model.updateSettings { $0.lockAdultCategoriesAutomatically = value } }
                ))
            } footer: {
                Text("Locked categories are hidden from home, search and My List, and ask for the PIN when opened.")
            }

            if model.settings.parentalControlEnabled && model.hasParentalPIN {
                Section("Locked Categories") {
                    Picker("Type", selection: $type) {
                        Text("Live TV").tag(ContentType.live)
                        Text("Movies").tag(ContentType.movie)
                        Text("Series").tag(ContentType.series)
                    }
                    .pickerStyle(.segmented)
                    ForEach(model.content.categories(for: type)) { category in
                        Toggle(category.name, isOn: Binding(
                            get: { model.isLockConfigured(category) },
                            set: { model.setLocked($0, category: category) }
                        ))
                    }
                }
            }
        }
        .formStyle(.grouped)
        .navigationTitle("Parental Control")
        .sheet(isPresented: $settingPIN) {
            SetPINView()
        }
    }
}

struct SetPINView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var pin = ""
    @State private var confirmation = ""

    private var isValid: Bool {
        pin.count >= 4 && pin.count <= 8 && pin.allSatisfy(\.isNumber) && pin == confirmation
    }

    var body: some View {
        NavigationStack {
            Form {
                SecureField("New PIN (4 to 8 digits)", text: $pin)
                SecureField("Confirm PIN", text: $confirmation)
                if !confirmation.isEmpty && pin != confirmation {
                    Text("The PINs do not match.").foregroundStyle(.red)
                }
            }
            #if os(iOS)
            .keyboardType(.numberPad)
            #endif
            .formStyle(.grouped)
            .navigationTitle("Set PIN")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") {
                        model.setParentalPIN(pin)
                        dismiss()
                    }
                    .disabled(!isValid)
                }
            }
        }
        #if os(macOS)
        .frame(minWidth: 360, minHeight: 220)
        #endif
    }
}

/// Settings, Leave a tip: the App Store's prices on three buttons, or why they are not there. A tip unlocks nothing.
struct TipsSection: View {
    let tips: TipJar

    var body: some View {
        Section {
            Text("Ondo is made by an independent developer. A tip helps keep it going. It unlocks nothing: everything in Ondo is there for everyone.")
                .font(.footnote)
                .foregroundStyle(.secondary)
            if tips.isLoading {
                HStack(spacing: 8) {
                    ProgressView().controlSize(.small)
                    Text("Loading the tips…")
                }
                .accessibilityIdentifier("tipsLoading")
            } else if tips.isUnavailable {
                Text("Tips can’t be loaded right now. Check the connection to the App Store.")
                    .accessibilityIdentifier("tipsUnavailable")
            } else {
                ForEach(tips.offers ?? []) { offer in
                    Button {
                        Task { await tips.buy(offer.tip) }
                    } label: {
                        LabeledContent {
                            Text(offer.price).monospacedDigit()
                        } label: {
                            Label { Text(offer.tip.title) } icon: { Image(systemName: "heart") }
                        }
                    }
                    .disabled(tips.isPurchasing)
                    .accessibilityIdentifier("tip-\(offer.tip.rawValue)")
                }
            }
            if let outcome = tips.outcome {
                Text(outcome.message)
                    .foregroundStyle(.tint)
                    .accessibilityIdentifier("tipOutcome")
            }
        } header: {
            Text("Leave a tip")
        }
        .task { await tips.load() }
    }
}

extension TipOutcome {
    var message: LocalizedStringResource {
        switch self {
        case .thanks: "Thank you for your tip!"
        case .pending: "Your tip is waiting for approval. Thank you!"
        case .failed: "The tip didn’t go through."
        }
    }
}
