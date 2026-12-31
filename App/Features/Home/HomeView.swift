import Combine
import SwiftUI
import IPTVCore

/// Home: a carousel of featured movies and series, then shelves (movies in progress, series in progress,
/// My List, new movies, new series, Trending, collections), with live TV last; the shelves in the viewer's order
/// (Settings → Row Order), those hidden left out.
struct HomeView: View {
    @Environment(AppModel.self) private var model
    #if os(iOS)
    @Environment(\.horizontalSizeClass) private var sizeClass
    #endif
    @State private var showingSettings = false
    @State private var showingAddPlaylist = false
    /// The categories screen opened from the "show only your languages?" card, which may go away meanwhile.
    @State private var choosingLanguages = false

    private var compact: Bool {
        #if os(iOS)
        sizeClass == .compact
        #else
        false
        #endif
    }

    /// Something covers Home: a sheet, and on iPhone and iPad the player.
    private var isCovered: Bool {
        if showingSettings || showingAddPlaylist || choosingLanguages { return true }
        #if os(iOS)
        return model.playbackRequest != nil || model.isMultiviewPresented
        #else
        return false
        #endif
    }

    var body: some View {
        let hero = model.heroItems()
        // The reader gives the carousel's frame its width, inside the page's margins.
        GeometryReader { proxy in
            ScrollView {
                content(hero: hero, width: proxy.size.width)
            }
        }
        .background(Color.appBackground)
        .onAppear { model.startCarouselDay() }
        .onChange(of: isCovered) { _, covered in
            if !covered { model.startCarouselDay(uncovered: true) }
        }
        .onReceive(NotificationCenter.default.publisher(for: .NSSystemClockDidChange).receive(on: DispatchQueue.main)) { _ in
            model.carouselClockChanged()
        }
        .refreshable { await model.refreshActivePlaylist() }
        .modifier(TrendingLoader())
        // The carousel's release dates: what the store kept at once, then (with a TMDb token) those it lacks, in the
        // background at TMDb's pace, while Home is on screen.
        .task(id: "carousel-\(model.content.fetchedAt.timeIntervalSince1970)-\(model.hasTMDbKey)-\(model.homeCarouselHidden)-\(model.tmdbMetadata.resumeRevision)") {
            await model.fillCarouselReleases()
        }
        .task(id: prefetchKey(hero)) {
            await prefetchDetails(hero)
        }
        .navigationTitle("Home")
        .inlineNavigationTitle()
        .toolbar { toolbar }
        .sheet(isPresented: $showingSettings) {
            NavigationStack { SettingsView() }
                #if TESTFLIGHT_DOWNLOADS || DEBUG
                .liveDiagnosticsMark()
                #endif
        }
        .sheet(isPresented: $choosingLanguages, onDismiss: { model.dismissTagSuggestion() }) {
            CategoryManagerSheet(type: .movie, isPresented: $choosingLanguages)
        }
        .sheet(isPresented: $showingAddPlaylist) {
            NavigationStack { AddPlaylistView() }
                #if os(macOS)
                .frame(minWidth: 520, minHeight: 560)
                #endif
        }
    }

    // MARK: - Rows

    /// Home's rows of titles and channels.
    enum Row: CaseIterable {
        case moviesInProgress, seriesInProgress, myList, newMovies, newSeries, trending, collections, channels
    }

    /// Where a row's "See All" leads: every row that can hold more than it shows has one, its grid listing all its
    /// titles in the row's order. The rows in progress have none (resume cards: a poster grid cannot resume), nor
    /// Trending (it already lists every trending title). `myListType`: the type of My List's first title.
    static func seeAll(_ row: Row, myListType: ContentType = .movie) -> AnyHashableRoute? {
        switch row {
        case .moviesInProgress, .seriesInProgress, .trending: return nil
        case .myList: return .favorites(FavoritesRoute(type: myListType))
        case .newMovies: return .category(PosterCategoryRoute(category: PseudoCategory.newReleases(.movie)))
        case .newSeries: return .category(PosterCategoryRoute(category: PseudoCategory.newReleases(.series)))
        case .collections: return .favorites(FavoritesRoute(type: nil))
        case .channels: return .section(.live)
        }
    }

    // MARK: - Content

    @ViewBuilder
    private func content(hero: [ShowcaseItem], width: CGFloat) -> some View {
        let metrics = ShelfMetrics(compact: compact)
        let rows = model.homeRowKeysShown()

        VStack(alignment: .leading, spacing: compact ? 26 : 34) {
            if !hero.isEmpty {
                HeroCarousel(items: hero, compact: compact, width: max(width - 2 * metrics.gutter, 0), isCovered: isCovered)
                    .padding(.horizontal, metrics.gutter)
            }

            accountNotice
                .padding(.horizontal, metrics.gutter)

            if let suggestion = model.tagSuggestion() {
                TagSuggestionCard(suggestion: suggestion) { choosingLanguages = true }
                    .padding(.horizontal, metrics.gutter)
            }

            ForEach(rows, id: \.self) { key in
                row(key, metrics: metrics)
            }

            if model.homeAllHidden {
                Text("Everything on Home is hidden. Choose what to show in Settings, Row Order.")
                    .font(.callout)
                    .multilineTextAlignment(.center)
                    .foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity)
                    .padding(.horizontal, metrics.gutter)
                    .padding(.vertical, 40)
                    .accessibilityIdentifier("homeAllHidden")
            }

            reminders
                .padding(.horizontal, metrics.gutter)

        }
        .padding(.top, hero.isEmpty ? 12 : 8)
        .padding(.bottom, 32)
    }

    /// A row of Home by its key (`RowOrder.homeBuiltIns`); an empty one shows nothing.
    @ViewBuilder
    private func row(_ key: String, metrics: ShelfMetrics) -> some View {
        switch key {
        case RowOrder.homeContinueMovies:
            resumeShelf("Movies in Progress", entries: model.continueWatching(.movie), route: Self.seeAll(.moviesInProgress), metrics: metrics)
        case RowOrder.homeContinueSeries:
            resumeShelf("Series in Progress", entries: model.continueWatching(.series), route: Self.seeAll(.seriesInProgress), metrics: metrics)
        case RowOrder.myList:
            let myList = model.myList()
            if !myList.isEmpty {
                Shelf(title: "My List", route: Self.seeAll(.myList, myListType: myList[0].contentType), metrics: metrics) {
                    ForEach(myList) { item in
                        ShowcasePoster(item: item, width: metrics.posterWidth)
                    }
                }
            }
        case RowOrder.homeNewMovies: posterShelf("New Movies", items: model.newMovies(), route: Self.seeAll(.newMovies), metrics: metrics)
        case RowOrder.homeNewSeries: posterShelf("New Series", items: model.newSeries(), route: Self.seeAll(.newSeries), metrics: metrics)
        case RowOrder.trending:
            let trending = model.trendingTitles()
            if !trending.isEmpty {
                Shelf(title: "Trending", route: Self.seeAll(.trending), metrics: metrics) {
                    ForEach(trending) { match in
                        switch match {
                        case .movie(let movie, _): ShowcasePoster(item: .movie(movie), width: metrics.posterWidth)
                        case .series(let series, _): ShowcasePoster(item: .series(series), width: metrics.posterWidth)
                        }
                    }
                }
            }
        case RowOrder.homeCollections: customLists(metrics: metrics)
        case RowOrder.homeChannels: liveShelves(metrics: metrics, emphasised: !model.homeHasVOD)
        default: selectionShelf(key, metrics: metrics)
        }
    }

    /// A selection's row (`sel:<id>`): its movies and series of the day; "See All" lists them all.
    @ViewBuilder
    private func selectionShelf(_ key: String, metrics: ShelfMetrics) -> some View {
        if let id = Selections.id(ofRow: key), let selection = model.selection(id) {
            let items = model.selectionTitles(selection, tab: SyncRows.home, limit: 20)
            if !items.isEmpty {
                Shelf(verbatim: model.selectionName(selection), route: .metadata(.selection(id)), metrics: metrics) {
                    ForEach(items) { item in
                        ShowcasePoster(item: item, width: metrics.posterWidth)
                    }
                }
                .accessibilityIdentifier("shelf-selection")
            }
        }
    }

    @ViewBuilder
    private func resumeShelf(_ title: LocalizedStringKey, entries: [HistoryEntry], route: AnyHashableRoute?, metrics: ShelfMetrics) -> some View {
        if !entries.isEmpty {
            Shelf(title: title, route: route, metrics: metrics) {
                ForEach(entries) { entry in
                    ContinueCard(entry: entry, width: metrics.wideCardWidth)
                }
            }
        }
    }

    @ViewBuilder
    private func posterShelf(_ title: LocalizedStringKey, items: [ShowcaseItem], route: AnyHashableRoute?, metrics: ShelfMetrics) -> some View {
        if !items.isEmpty {
            Shelf(title: title, route: route, metrics: metrics) {
                ForEach(items) { item in
                    ShowcasePoster(item: item, width: metrics.posterWidth)
                }
            }
        }
    }

    /// Live TV comes last on a VOD playlist; on a live-only playlist it leads, with a way into the channels.
    @ViewBuilder
    private func liveShelves(metrics: ShelfMetrics, emphasised: Bool) -> some View {
        let favorites = model.favoriteChannels()
        let recent = model.recentChannels()
        if !favorites.isEmpty {
            channelShelf(title: "Channels in My List", channels: favorites, metrics: metrics)
        }
        if !recent.isEmpty && (emphasised || favorites.isEmpty) {
            channelShelf(title: "Recently Watched", channels: recent, metrics: metrics)
        }
        if emphasised && favorites.isEmpty && recent.isEmpty && !model.content.channels.isEmpty {
            VStack(alignment: .leading, spacing: 12) {
                Text("Your channels").font(.title3.bold())
                (Platform.isMac
                    ? Text("Control-click a channel and choose “Add to My List”; it will appear here.")
                    : Text("Long-press a channel and choose “Add to My List”; it will appear here."))
                    .foregroundStyle(.secondary)
                HStack(spacing: 12) {
                    NavigationLink(value: AppSection.live) {
                        Label("Live TV", systemImage: AppSection.live.systemImage)
                    }
                    .buttonStyle(.ondoProminent)
                    NavigationLink(value: AppSection.guide) {
                        Label("TV Guide", systemImage: AppSection.guide.systemImage)
                    }
                    .buttonStyle(.bordered)
                }
            }
            .padding(.horizontal, metrics.gutter)
        }
    }

    private func channelShelf(title: LocalizedStringKey, channels: [Channel], metrics: ShelfMetrics) -> some View {
        Shelf(title: title, route: Self.seeAll(.channels), metrics: metrics) {
            ForEach(channels) { channel in
                Button { model.play(channel, in: channels) } label: { ChannelTile(channel: channel) }
                    .cardButtonStyle()
            }
        }
    }

    @ViewBuilder
    private func customLists(metrics: ShelfMetrics) -> some View {
        let lists = model.customLists.filter { !model.items(in: $0).isEmpty }
        if !lists.isEmpty {
            Shelf(title: "Collections", route: Self.seeAll(.collections), metrics: metrics) {
                ForEach(lists) { list in
                    NavigationLink(value: CustomListRoute(id: list.id)) {
                        VStack(alignment: .leading, spacing: 4) {
                            Image(systemName: "rectangle.stack")
                                .font(.title2)
                                .foregroundStyle(OndoColor.selected)
                            Spacer(minLength: 8)
                            Text(list.name).font(.headline).lineLimit(2)
                            Text("\(model.items(in: list).count) items").font(.caption).foregroundStyle(.secondary)
                        }
                        .padding(14)
                        .frame(width: 150, height: 120, alignment: .leading)
                        .background(OndoColor.surface, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                        .cardLift(cornerRadius: 14)
                        .contentShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                    }
                    .cardButtonStyle()
                }
            }
        }
    }

    @ViewBuilder
    private var reminders: some View {
        let reminders = Array(model.upcomingReminders.prefix(5))
        if !reminders.isEmpty {
            VStack(alignment: .leading, spacing: 10) {
                Text("Reminders").font(.title3.bold())
                VStack(spacing: 0) {
                    ForEach(reminders) { reminder in
                        ReminderRow(reminder: reminder)
                            .padding(.vertical, 8)
                        if reminder.id != reminders.last?.id { Divider() }
                    }
                }
                .padding(.horizontal, 12)
                .background(OndoColor.surface, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            }
        }
    }


    /// Shown only when the provider account is expired, inactive or about to expire.
    @ViewBuilder
    private var accountNotice: some View {
        if let account = model.content.account,
           !account.isActive || (account.expiresAt.map { $0.timeIntervalSinceNow < 7 * 86_400 } ?? false) {
            HStack(spacing: 12) {
                Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(.orange)
                VStack(alignment: .leading, spacing: 2) {
                    Text(account.isActive ? String(localized: "Subscription expires soon") : String(localized: "Subscription inactive"))
                        .font(.subheadline.weight(.semibold))
                    if let expiry = account.expiresAt {
                        Text("Expires \(expiry.formatted(date: .abbreviated, time: .omitted))")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                }
                Spacer()
            }
            .padding(12)
            .background(Color.orange.opacity(0.12), in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        }
    }

    // MARK: - Details prefetch

    private func prefetchKey(_ hero: [ShowcaseItem]) -> String {
        hero.map(\.id).joined(separator: ",") + "|\(model.content.fetchedAt.timeIntervalSince1970)|\(model.tmdbMetadata.resumeRevision)|" + firstResumeCards().map(\.id).joined(separator: ",")
    }

    /// The first cards of the movies and series in progress: the ones on screen.
    private func firstResumeCards() -> [HistoryEntry] {
        Array(model.continueWatching(.movie).prefix(4)) + Array(model.continueWatching(.series).prefix(4))
    }

    /// Loads plots, genres and backdrops for the carousel and the cards of the movies and series in progress, and
    /// (with a TMDb token) what TMDb knows of them, ahead of the rows' cards.
    private func prefetchDetails(_ hero: [ShowcaseItem]) async {
        let resume = firstResumeCards().compactMap { model.showcaseItem(for: $0) }
        model.prefetchMetadata(hero + resume)
        for item in hero + resume where model.cachedDetails(for: item) == nil {
            guard !Task.isCancelled, !model.screenMetadataWaits() else { return }
            _ = await model.loadDetails(for: item)
        }
    }

    // MARK: - Toolbar

    @ToolbarContentBuilder
    private var toolbar: some ToolbarContent {
        #if os(iOS)
        if compact {
            ToolbarItem(placement: .principal) { HomePlaylistMenu(compactLabel: true, showingAddPlaylist: $showingAddPlaylist) }
            // iPhone has no sidebar: the mark and the name lead Home's bar.
            if !Platform.isPad {
                ToolbarItem(placement: .topBarLeading) { OndoWordmark(size: 22) }
            }
        } else {
            ToolbarItem(placement: .primaryAction) { HomePlaylistMenu(compactLabel: false, showingAddPlaylist: $showingAddPlaylist) }
        }
        #else
        ToolbarItem(placement: .primaryAction) { HomePlaylistMenu(compactLabel: false, showingAddPlaylist: $showingAddPlaylist) }
        #endif
        ToolbarItem(placement: .primaryAction) { ProfileMenu() }
        #if os(iOS)
        if !Platform.isPad {
            ToolbarItem(placement: .primaryAction) {
                Button { showingSettings = true } label: { Label("Settings", systemImage: "gearshape") }
            }
        }
        #endif
    }
}

/// Asks for the trending titles while Home is on screen, again after each refresh of the playlist, changed or not. Reads
/// the date of the last refresh apart from Home: one that brings nothing new draws nothing again.
private struct TrendingLoader: ViewModifier {
    @Environment(AppModel.self) private var model

    func body(content: Content) -> some View {
        content.task(id: model.trendingKey) { await model.loadTrending() }
    }
}

/// The playlists and the date of the last update, in Home's bar. A view of its own: a refresh turns its indicator and
/// moves its date without drawing Home again.
private struct HomePlaylistMenu: View {
    @Environment(AppModel.self) private var model
    let compactLabel: Bool
    @Binding var showingAddPlaylist: Bool

    var body: some View {
        Menu {
            ForEach(model.playlists) { playlist in
                Button {
                    Task { await model.activate(playlist) }
                } label: {
                    if playlist.id == model.activePlaylist?.id {
                        Label(playlist.name, systemImage: "checkmark")
                    } else {
                        Text(playlist.name)
                    }
                }
            }
            Divider()
            #if os(macOS)
            // The toolbar has room for the name only: the date of the catalogue is in the menu.
            if let date = lastUpdate {
                Text("Updated \(date.formatted(.relative(presentation: .named)))")
            }
            #endif
            Button {
                showingAddPlaylist = true
            } label: {
                Label("Add Playlist…", systemImage: "plus")
            }
            Button {
                Task { await model.refreshActivePlaylist() }
            } label: {
                Label("Refresh", systemImage: "arrow.clockwise")
            }
        } label: {
            if compactLabel {
                VStack(spacing: 0) {
                    if let date = lastUpdate {
                        LastUpdateText(date: date)
                            .font(.caption2)
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                    }
                    HStack(spacing: 5) {
                        if model.isRefreshing { ProgressView().controlSize(.small) }
                        Text(model.activePlaylist?.name ?? String(localized: "Playlists"))
                            .font(.headline)
                            .lineLimit(1)
                        Image(systemName: "chevron.down")
                            .font(.caption.weight(.bold))
                            .foregroundStyle(.secondary)
                    }
                }
                .foregroundStyle(.primary)
            } else {
                HStack(spacing: 4) {
                    if model.isRefreshing { ProgressView().controlSize(.small) }
                    #if os(iOS)
                    VStack(alignment: .leading, spacing: 0) {
                        if let date = lastUpdate {
                            LastUpdateText(date: date)
                                .font(.caption2)
                                .foregroundStyle(.secondary)
                                .lineLimit(1)
                        }
                        Label(model.activePlaylist?.name ?? String(localized: "Playlists"), systemImage: "list.bullet.rectangle")
                    }
                    #else
                    Label(model.activePlaylist?.name ?? String(localized: "Playlists"), systemImage: "list.bullet.rectangle")
                    #endif
                }
            }
        }
        .accessibilityIdentifier("playlistMenu")
    }

    /// When the catalogue of the playlist was last downloaded.
    private var lastUpdate: Date? {
        guard let playlist = model.activePlaylist, !model.content.isEmpty else { return nil }
        return min(model.lastRefresh(of: playlist) ?? model.content.fetchedAt, Date())
    }
}

/// "Updated 2 hours ago", kept current while the screen stays open.
private struct LastUpdateText: View {
    let date: Date

    var body: some View {
        TimelineView(.periodic(from: .now, by: 60)) { _ in
            Text("Updated \(date.formatted(.relative(presentation: .named)))")
        }
    }
}
