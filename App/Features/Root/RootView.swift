import SwiftUI
import StoreKit
import IPTVCore

enum AppSection: String, CaseIterable, Identifiable, Hashable {
    case home, movies, series, live, guide, favorites
    #if TESTFLIGHT_DOWNLOADS || DEBUG
    /// The TestFlight edition only: the App Store edition is built without downloads.
    case downloads
    #endif
    case search

    var id: String { rawValue }

    #if TESTFLIGHT_DOWNLOADS || DEBUG
    /// Downloads shows when downloads are on, or where some were made (to play or delete them).
    @MainActor static var showsDownloads: Bool {
        FeatureFlags.downloads || !DownloadManager.shared.records.isEmpty
    }
    #endif

    /// The sections of the sidebar in this edition.
    @MainActor static var shown: [AppSection] {
        #if TESTFLIGHT_DOWNLOADS || DEBUG
        return allCases.filter { $0 != .downloads || showsDownloads }
        #else
        return allCases
        #endif
    }

    var title: LocalizedStringKey {
        switch self {
        case .home: return "Home"
        case .live: return "Live TV"
        case .guide: return "TV Guide"
        case .movies: return "Movies"
        case .series: return "Series"
        case .favorites: return "My List"
        #if TESTFLIGHT_DOWNLOADS || DEBUG
        case .downloads: return "Downloads"
        #endif
        case .search: return "Search"
        }
    }

    var systemImage: String {
        switch self {
        case .home: return "house"
        case .live: return "tv"
        case .guide: return "calendar.day.timeline.left"
        case .movies: return "film"
        case .series: return "play.rectangle.on.rectangle"
        case .favorites: return "list.star"
        #if TESTFLIGHT_DOWNLOADS || DEBUG
        case .downloads: return "arrow.down.circle"
        #endif
        case .search: return "magnifyingglass"
        }
    }
}

struct RootView: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        Group {
            if !model.isReady {
                ProgressView()
            } else if model.playlists.isEmpty {
                WelcomeView()
            } else if model.needsProfileSelection {
                ProfilePickerView()
            } else {
                MainView()
            }
        }
        .task {
            await model.bootstrap()
            #if DEBUG
            // UI tests and screenshots keep the bundled awards: what they show must not change with the data.
            if UITestFixture.isEnabled { return }
            #endif
            await model.updateAwardsIfNeeded()
        }
        // At midnight (or on coming back the next day), the selections' rows are a new pick.
        .task {
            for await _ in NotificationCenter.default.notifications(named: .NSCalendarDayChanged) {
                model.selectionToday = AppModel.selectionDay(Date())
            }
        }
    }
}

/// Shows the loading / error state of the active playlist above any section.
struct PlaylistStateGate<Content: View>: View {
    @Environment(AppModel.self) private var model
    @ViewBuilder var content: () -> Content
    @State private var showingSettings = false

    var body: some View {
        switch model.phase {
        case .loading(let message) where model.content.isEmpty:
            VStack(spacing: 16) {
                ProgressView()
                Text(message).foregroundStyle(.secondary)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        case .waiting(let message) where model.content.isEmpty:
            ContentUnavailableView {
                Label(message, systemImage: "hourglass")
            } actions: {
                waysOut
            }
            .sheet(isPresented: $showingSettings) { settings }
        case .failed(let message, let attribution) where model.content.isEmpty:
            ContentUnavailableView {
                Label(attribution.label, systemImage: attribution.systemImage)
            } description: {
                Text(message)
            } actions: {
                Button("Try Again") {
                    Task { await model.refreshActivePlaylist() }
                }
                .buttonStyle(.ondoProminent)
                waysOut
            }
            .sheet(isPresented: $showingSettings) { settings }
        default:
            content()
        }
    }

    /// These screens replace every tab: the way out (another playlist, the login to fix) must be here.
    @ViewBuilder
    private var waysOut: some View {
        if model.playlists.count > 1 {
            Menu("Switch Playlist") {
                ForEach(model.playlists.filter { $0.id != model.activePlaylist?.id }) { playlist in
                    Button(playlist.name) { Task { await model.activate(playlist) } }
                }
            }
        }
        #if os(iOS)
        Button("Settings") { showingSettings = true }
        #endif
    }

    private var settings: some View {
        NavigationStack { SettingsView() }
            #if TESTFLIGHT_DOWNLOADS || DEBUG
            .liveDiagnosticsMark()
            #endif
    }
}

struct MainView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.requestReview) private var requestReview

    var body: some View {
        @Bindable var model = model
        content
            .overlay(alignment: .top) { BannerView() }
            .overlay {
                if model.isPreparingPlayback {
                    ProgressView()
                        .controlSize(.large)
                        .padding(24)
                        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 16))
                        .accessibilityLabel("Opening…")
                }
            }
            .sheet(item: $model.pendingLockedPlayback) { pending in
                PINPromptView { model.resumeLockedPlayback(pending) }
            }
            // Back on a page after a title watched to the end: the system's own rating prompt, after a short pause and
            // only if nothing plays again meanwhile and RatePrompt allows it (docs/RATING.md). Never from a button.
            .task(id: model.ratePromptMoment) {
                guard model.ratePromptMoment > 0, model.ratePromptFinishedTitle else { return }
                try? await Task.sleep(for: .seconds(2))
                guard !Task.isCancelled, model.takeRatePrompt() else { return }
                requestReview()
            }
            .onChange(of: ReminderNotificationRouter.shared.pendingTarget, initial: true) { _, target in
                guard let target else { return }
                ReminderNotificationRouter.shared.pendingTarget = nil
                Task { await self.model.openReminder(target) }
            }
            #if os(iOS)
            .fullScreenCover(item: $model.playbackRequest) { session in
                PlayerView(session: session) { model.playerDismissed(session) }
                    .environment(model)
                    .preferredColorScheme(.dark)
            }
            .fullScreenCover(isPresented: $model.isMultiviewPresented) {
                MultiviewView { self.model.closeMultiview() }
                    .environment(model)
                    .preferredColorScheme(.dark)
            }
            #else
            .modifier(PlayerWindowOpener())
            #endif
    }

    @ViewBuilder
    private var content: some View {
        #if os(macOS)
        SidebarRootView()
        #else
        if Platform.isPad {
            SidebarRootView()
        } else {
            TabRootView()
        }
        #endif
    }
}

#if os(macOS)
/// Opens a player window for every new playback request.
private struct PlayerWindowOpener: ViewModifier {
    @Environment(AppModel.self) private var model
    @Environment(\.openWindow) private var openWindow

    func body(content: Content) -> some View {
        content
            // `initial`: a playback requested before this window existed (the last channel at launch) opens too.
            .onChange(of: model.playbackRequest?.id, initial: true) { _, id in
                guard let id else { return }
                openWindow(id: "player", value: id)
                model.playbackRequest = nil
            }
            .onChange(of: model.isMultiviewPresented) { _, requested in
                guard requested else { return }
                openWindow(id: "multiview")
                model.isMultiviewPresented = false
            }
    }
}

/// Content of the macOS multiview window; closing the window stops its players.
struct MultiviewWindow: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        MultiviewView { dismiss() }
            .frame(minWidth: 640, minHeight: 360)
            .onDisappear { model.closeMultiview() }
    }
}
#endif

/// iPhone: five tabs, movies and series first, My List last (Guide is in Live TV, Settings on Home); search is the
/// magnifying glass at the top of every tab, and Downloads (TestFlight edition) the arrow beside it.
struct TabRootView: View {
    @State private var selection: AppSection = .home

    var body: some View {
        TabView(selection: $selection) {
            ForEach([AppSection.home, .movies, .series, .live, .favorites]) { section in
                RoutedNavigationStack {
                    SectionView(section: section)
                        #if os(iOS)
                        .toolbar {
                            #if TESTFLIGHT_DOWNLOADS || DEBUG
                            if AppSection.showsDownloads {
                                ToolbarItem(placement: .topBarTrailing) {
                                    NavigationLink(value: AppSection.downloads) {
                                        Label("Downloads", systemImage: AppSection.downloads.systemImage)
                                    }
                                    .accessibilityIdentifier("downloadsButton")
                                }
                            }
                            #endif
                            ToolbarItem(placement: .topBarTrailing) {
                                NavigationLink(value: AppSection.search) {
                                    Label("Search", systemImage: "magnifyingglass")
                                }
                                .accessibilityIdentifier("searchButton")
                            }
                        }
                        #endif
                }
                .tabItem { Label(section.title, systemImage: section.systemImage) }
                .tag(section)
            }
        }
    }
}

/// Mac and iPad: sidebar with sections and playlists.
struct SidebarRootView: View {
    @Environment(AppModel.self) private var model
    @State private var selection: AppSection? = Self.initialSection
    @State private var showingSettings = false

    private static var initialSection: AppSection {
        #if DEBUG
        ScreenshotRoute.section ?? .home
        #else
        .home
        #endif
    }

    var body: some View {
        NavigationSplitView {
            List(selection: $selection) {
                Section {
                    ForEach(AppSection.shown) { section in
                        Label(section.title, systemImage: section.systemImage)
                            .tag(section)
                    }
                }
                Section("Playlists") {
                    ForEach(model.playlists) { playlist in
                        Button {
                            Task { await model.activate(playlist) }
                        } label: {
                            HStack {
                                Label(playlist.name, systemImage: playlist.id == model.activePlaylist?.id ? "checkmark.circle.fill" : "list.bullet.rectangle")
                                Spacer()
                                if playlist.id == model.activePlaylist?.id && model.isRefreshing {
                                    ProgressView().controlSize(.small)
                                }
                            }
                        }
                        .buttonStyle(.plain)
                    }
                }
            }
            // White icons; on iPad the selected row is filled with the tint, under white text: a grey, not the white accent.
            .listItemTint(.white)
            #if os(iOS)
            .tint(OndoColor.tintFill)
            #endif
            .navigationTitle("Ondo")
            #if os(macOS)
            // The mark and the name above the sections (not a row of the list).
            .safeAreaInset(edge: .top, spacing: 0) {
                OndoWordmark()
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, 18)
                    .padding(.vertical, 8)
            }
            .navigationSplitViewColumnWidth(min: 190, ideal: 220)
            #else
            // The mark and the name in place of the title.
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .principal) { OndoWordmark() }
                ToolbarItem(placement: .primaryAction) {
                    // The list's grey tint stops at the list: the bar and the sheet keep the white accent.
                    Button { showingSettings = true } label: { Label("Settings", systemImage: "gearshape") }
                        .tint(.white)
                }
            }
            .sheet(isPresented: $showingSettings) {
                NavigationStack { SettingsView() }
                    #if TESTFLIGHT_DOWNLOADS || DEBUG
                    .liveDiagnosticsMark()
                    #endif
                    .tint(.white)
            }
            #endif
        } detail: {
            RoutedNavigationStack {
                SectionView(section: selection ?? .home)
                    #if DEBUG
                    .modifier(ScreenshotRouteOpener())
                    #endif
            }
            .id(selection)
        }
    }
}

struct SectionView: View {
    let section: AppSection

    var body: some View {
        PlaylistStateGate {
            Self.content(for: section)
        }
        .navigationDestination(for: AppSection.self) { section in
            Self.content(for: section)
        }
        .navigationDestination(for: CustomListRoute.self) { route in
            CustomListDetailView(listID: route.id)
        }
        // A grid of posters: a category's, All, or a row's (New, Award Winners), from the tabs' rows and Home's.
        .navigationDestination(for: PosterCategoryRoute.self) { route in
            if route.category.type == .series {
                SeriesGridView(category: route.category)
            } else {
                MovieGridView(category: route.category)
            }
        }
        .navigationDestination(for: FavoritesRoute.self) { route in
            FavoritesView(initialType: route.type)
        }
        .navigationDestination(for: Movie.self) { movie in
            MovieDetailView(movie: movie)
        }
        .navigationDestination(for: Series.self) { series in
            SeriesDetailView(series: series)
        }
        .navigationDestination(for: Channel.self) { channel in
            ChannelGuideView(channel: channel)
        }
        .navigationDestination(for: PersonRoute.self) { route in
            PersonView(name: route.name)
        }
        .navigationDestination(for: MetadataRoute.self) { route in
            MetadataView(route: route)
        }
    }
}

extension SectionView {
    @ViewBuilder
    static func content(for section: AppSection) -> some View {
        switch section {
        case .home: HomeView()
        case .live: LiveView()
        case .guide: GuideView()
        case .movies: MoviesView()
        case .series: SeriesListView()
        case .favorites: FavoritesView()
        #if TESTFLIGHT_DOWNLOADS || DEBUG
        case .downloads: DownloadsView()
        #endif
        case .search: SearchView()
        }
    }
}

struct BannerView: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        if let message = model.bannerMessage {
            HStack(alignment: .top, spacing: 10) {
                Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(.yellow)
                Text(message).font(.callout)
                Spacer(minLength: 0)
                Button {
                    model.bannerMessage = nil
                } label: {
                    Image(systemName: "xmark").font(.callout.weight(.semibold))
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Close")
            }
            .padding(12)
            .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 12))
            .padding(.horizontal)
            .padding(.top, 8)
            .transition(.move(edge: .top).combined(with: .opacity))
            .task(id: message) {
                AccessibilityNotification.Announcement(message).post()  // VoiceOver reads it, it fades out
                try? await Task.sleep(for: .seconds(6))
                model.bannerMessage = nil
            }
        }
    }
}
