import SwiftUI
import IPTVCore

/// Movie and series pages: full-bleed artwork under the navigation bar, the poster and title over its
/// faded bottom edge, then the actions and the page content.
struct DetailScaffold<Actions: View, Content: View>: View {
    let title: String
    let posterURL: URL?
    let backdropURL: URL?
    let facts: [String]
    /// Outlined after the facts: the format of the stream (MKV, MP4…).
    var badges: [String] = []
    /// What the version Play plays is made of ("4K", "Dolby Vision", "HEVC", "5.1 AAC"), outlined after the format, and
    /// what VoiceOver says of them ("4K, Dolby Vision, HEVC, 5.1 surround sound, AAC"): `AppModel.specBadges`.
    var specBadges: [String] = []
    var specDescription = ""
    /// Watched (`AppModel.isWatched`): the check mark on the poster and "Watched" under the facts.
    var watched = false
    /// The backdrop did not load.
    var onBackdropFailure: ((_ url: URL, _ permanently: Bool) -> Void)?
    @ViewBuilder var actions: (ShelfMetrics) -> Actions
    @ViewBuilder var content: (ShelfMetrics) -> Content
    #if os(iOS)
    @Environment(\.horizontalSizeClass) private var sizeClass
    #endif
    @State private var headerUnderBar = true

    private var compact: Bool {
        #if os(iOS)
        sizeClass == .compact
        #else
        false
        #endif
    }

    var body: some View {
        let metrics = ShelfMetrics(compact: compact)
        GeometryReader { proxy in
            let topInset = topInset(proxy)
            ScrollView {
                VStack(alignment: .leading, spacing: 22) {
                    header(width: proxy.size.width, topInset: topInset, metrics: metrics)
                    actions(metrics)
                        .padding(.horizontal, metrics.gutter)
                    content(metrics)
                }
                .padding(.bottom, 32)
            }
            #if os(iOS)
            .ignoresSafeArea(edges: .top)
            #endif
        }
        #if os(iOS)
        .ignoresSafeArea(edges: .top)
        .toolbarColorScheme(headerUnderBar ? .dark : nil, for: .navigationBar)
        .toolbar {
            // The title appears in the bar once the header has scrolled away.
            ToolbarItem(placement: .principal) {
                Text(title).font(.headline).lineLimit(1).opacity(headerUnderBar ? 0 : 1)
            }
        }
        #endif
        .background(Color.appBackground)
        .navigationTitle(title)
        .inlineNavigationTitle()
    }

    private func topInset(_ proxy: GeometryProxy) -> CGFloat {
        #if os(iOS)
        proxy.safeAreaInsets.top
        #else
        0
        #endif
    }

    // MARK: Header

    private func header(width: CGFloat, topInset: CGFloat, metrics: ShelfMetrics) -> some View {
        let artworkHeight = topInset + (compact ? 250 : min(max(width * 0.36, 300), 440))
        let posterWidth: CGFloat = compact ? 112 : 168
        let overlap: CGFloat = compact ? 92 : 150
        return VStack(alignment: .leading, spacing: 0) {
            artwork
                .frame(width: width, height: artworkHeight)
                .clipped()
                .onGeometryChange(for: Bool.self) { geometry in
                    geometry.frame(in: .global).maxY > topInset + overlap
                } action: { visible in
                    headerUnderBar = visible
                }
            HStack(alignment: .bottom, spacing: compact ? 14 : 24) {
                PosterArtwork(url: posterURL, title: title, watched: watched)
                    .frame(width: posterWidth)
                    .shadow(color: .black.opacity(0.45), radius: 16, y: 8)
                VStack(alignment: .leading, spacing: 6) {
                    Text(title)
                        .font(compact ? .title2.bold() : .system(.largeTitle, weight: .bold))
                        .tracking(compact ? -0.3 : -0.6)
                        .lineLimit(3)
                        .minimumScaleFactor(0.8)
                    if specBadges.isEmpty {
                        if !facts.isEmpty || !badges.isEmpty {
                            FactsLine(facts: facts, badges: badges, lineLimit: 2)
                                .font(.subheadline)
                        }
                    } else {
                        // The format and what the version is made of on a line of their own, which wraps.
                        if !facts.isEmpty {
                            FactsLine(facts: facts, lineLimit: 2)
                                .font(.subheadline)
                        }
                        SpecBadges(badges: badges, specs: specBadges, description: specDescription)
                            .font(.subheadline)
                    }
                    if watched {
                        Label("Watched", systemImage: "checkmark.circle.fill")
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(OndoColor.selected)
                            .accessibilityIdentifier("detailWatchedState")
                    }
                }
                .padding(.bottom, 4)
                Spacer(minLength: 0)
            }
            .padding(.horizontal, metrics.gutter)
            .padding(.top, -overlap)
        }
    }

    private var artwork: some View {
        Color.black
            .overlay { BackdropImage(backdropURL: backdropURL, posterURL: posterURL, onFailure: onBackdropFailure) }
            .overlay {
                LinearGradient(
                    stops: [.init(color: .black.opacity(0.55), location: 0), .init(color: .clear, location: 0.3),
                            .init(color: .clear, location: 0.45), .init(color: Color.appBackground, location: 1)],
                    startPoint: .top, endPoint: .bottom
                )
            }
            .accessibilityHidden(true)
    }
}

extension ShelfMetrics {
    /// Detail page actions: stacked on iPhone, on one line on iPad and Mac.
    var actionsLayout: AnyLayout {
        compact ? AnyLayout(VStackLayout(alignment: .leading, spacing: 18)) : AnyLayout(HStackLayout(alignment: .top, spacing: 28))
    }

    /// Plot and credits stay readable on wide screens.
    var textWidth: CGFloat { compact ? .infinity : 640 }
}

/// Main action of a detail page: Play / Resume, full width on iPhone.
struct PrimaryPlayButton: View {
    let title: LocalizedStringKey
    var subtitle: String?
    var progress: Double?
    let action: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Button(action: action) {
                Label(title, systemImage: "play.fill")
                    .font(.headline)
                    .frame(maxWidth: 420)
                    .padding(.vertical, 14)
                    .padding(.horizontal, 24)
                    .foregroundStyle(.black)
                    .background(OndoColor.selected, in: Capsule())
                    .contentShape(Capsule())
            }
            .buttonStyle(.plain)
            .accessibilityIdentifier("detailPlay")
            if let progress, progress > 0 {
                HStack(spacing: 10) {
                    ProgressBar(value: progress).frame(maxWidth: 200)
                    if let subtitle {
                        Text(subtitle).font(.caption).foregroundStyle(.secondary)
                    }
                }
            }
        }
    }
}

/// Round secondary action with its caption ("My List", "Trailer", "Download"…).
struct CircleAction<Icon: View>: View {
    let title: LocalizedStringKey
    @ViewBuilder var icon: () -> Icon

    var body: some View {
        VStack(spacing: 6) {
            icon()
                .font(.title3)
                .foregroundStyle(.white)
                .frame(width: 50, height: 50)
                .background(.white.opacity(0.16), in: Circle())
                .contentShape(Circle())
            Text(title)
                .font(.caption)
                .foregroundStyle(OndoColor.secondary)
                .lineLimit(1)
        }
        .frame(minWidth: 64)
    }
}

extension CircleAction where Icon == Image {
    init(_ title: LocalizedStringKey, systemImage: String) {
        self.init(title: title) { Image(systemName: systemImage) }
    }
}

/// "My List" toggle for a movie or series.
struct MyListAction: View {
    @Environment(AppModel.self) private var model
    let item: ShowcaseItem
    /// A film's version its page selects: the one My List keeps (else the film's default version).
    var version: Movie?

    var body: some View {
        let inList: Bool = {
            switch item {
            case .movie(let movie): return model.isFavoriteFilm(movie)
            case .series(let series): return model.isFavoriteSeries(series)
            }
        }()
        Button {
            switch item {
            case .movie(let movie): model.toggleFavoriteFilm(movie, version: version)
            // A series' page: the version it shows goes into My List, every version kept comes out.
            case .series(let series): model.toggleFavoriteSeries(series, version: series)
            }
        } label: {
            CircleAction("My List", systemImage: MyListSymbol.name(inList: inList))
                .contentTransition(.symbolEffect(.replace))
        }
        .buttonStyle(.plain)
        .accessibilityValue(inList ? Text("In My List") : Text(""))
    }
}

/// "Mark as Watched" / "Mark as Unwatched" on a movie's or a series' page: the same state as watching it to the end
/// (out of Continue Watching), or played from its start again. Synced and per profile like any progress.
struct WatchedAction: View {
    let watched: Bool
    let toggle: () -> Void

    var body: some View {
        Button(action: toggle) {
            CircleAction(watched ? "Mark as Unwatched" : "Mark as Watched", systemImage: watched ? "checkmark.circle.fill" : "checkmark.circle")
                .contentTransition(.symbolEffect(.replace))
        }
        .buttonStyle(.plain)
        .accessibilityValue(watched ? Text("Watched") : Text(verbatim: ""))
        .accessibilityIdentifier("detailWatched")
    }
}

/// "Collection" menu for a movie or series: put it in one of the viewer's collections, or in a new one.
struct CollectionAction: View {
    let item: LibraryItem

    var body: some View {
        Menu {
            CollectionMenuItems(item: item)
        } label: {
            CircleAction("Collection", systemImage: "rectangle.stack.badge.plus")
        }
        .menuStyle(.button)
        .buttonStyle(.plain)
        .menuIndicator(.hidden)
    }
}

#if TESTFLIGHT_DOWNLOADS || DEBUG
/// Download control in the round style; nothing when the stream cannot be downloaded. The TestFlight edition only.
struct DownloadAction: View {
    let item: PlaybackItem?

    var body: some View {
        if let item, DownloadManager.canDownload(item) {
            CircleAction(title: "Download") {
                DownloadButton(item: item, compact: true)
                    .buttonStyle(.plain)
            }
        }
    }
}
#endif

/// Trailer on YouTube, when the provider gives one.
struct TrailerAction: View {
    let youTubeID: String?

    var body: some View {
        if let youTubeID, let url = URL(string: "https://www.youtube.com/watch?v=\(youTubeID)") {
            Link(destination: url) {
                CircleAction("Trailer", systemImage: "play.rectangle")
            }
            .buttonStyle(.plain)
        }
    }
}

/// What a title is about, on every screen that says it (its page, Home's carousel): the best text known
/// (`AppModel.plot(of:details:)`), kept while it is read (`SteadyPlot`). Its room is held, without its words, for the
/// moment the store is read: never one text, then another at once. Nothing without a text.
struct TitlePlot<Content: View>: View {
    @Environment(AppModel.self) private var model
    let item: ShowcaseItem
    let details: MediaDetails?
    /// The version of a film its page tells of (`AppModel.toldMovie`), when it is not the item's.
    var told: Movie?
    /// On screen to be read: not a page of the carousel beside the one shown.
    var isRead = true
    @ViewBuilder let content: (String) -> Content
    @State private var steady = SteadyPlot()

    var body: some View {
        let ready = model.isOverviewRead(for: item)
        if let text = shownText(ready: ready) {
            content(text)
                .opacity(ready ? 1 : 0)
                .accessibilityHidden(!ready)
        }
    }

    private func shownText(ready: Bool) -> String? {
        let best = model.plot(of: item, details: details, told: told)
        if ready && isRead { return steady.next(best) }
        steady.reset()
        return best?.text
    }
}

/// Plot limited to a few lines, with More / Less when it is long.
struct ExpandablePlot: View {
    let text: String
    @State private var expanded = false

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(text)
                .font(.callout)
                .lineLimit(expanded ? nil : 4)
                .frame(maxWidth: 720, alignment: .leading)
            if text.count > 220 {
                Button(expanded ? String(localized: "Less") : String(localized: "More")) {
                    withAnimation(.easeInOut(duration: 0.2)) { expanded.toggle() }
                }
                .font(.callout.weight(.semibold))
                .buttonStyle(.plain)
                .foregroundStyle(OndoColor.selected)
            }
        }
    }
}
