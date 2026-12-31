import SwiftUI

/// One page of the help: what a feature does and where it is.
struct HelpTopic: Identifiable {
    let id: String
    let title: LocalizedStringResource
    let systemImage: String
    let body: LocalizedStringResource
}

extension HelpTopic {
    /// The topics shown: the App Store screenshots show the App Store edition.
    static var shown: [HelpTopic] {
        #if TESTFLIGHT_DOWNLOADS || DEBUG
        return all.filter { $0.id != "downloads" || FeatureFlags.downloads }
        #else
        return all
        #endif
    }

    /// The topics of this edition: downloads, after "When a Stream Does Not Play", in the TestFlight edition only (the
    /// App Store edition is built without them).
    static let all: [HelpTopic] = {
        var topics = common
        #if TESTFLIGHT_DOWNLOADS || DEBUG
        topics.insert(downloads, at: (topics.firstIndex { $0.id == "playback" } ?? topics.count - 1) + 1)
        #endif
        return topics
    }()

    #if TESTFLIGHT_DOWNLOADS || DEBUG
    private static let downloads = HelpTopic(
        id: "downloads", title: "Downloads", systemImage: "arrow.down.circle",
        body: """
        Download a movie or an episode from its page to watch it offline, when your provider allows it. Your \
        downloads are in Downloads.

        If a download stays stuck, Ondo tells you why: refused by the provider, connection limit reached, or \
        nothing received. Many providers count a download as one of your connections.
        """
    )
    #endif

    private static let common: [HelpTopic] = [
        HelpTopic(
            id: "playlists", title: "Add a Playlist", systemImage: "list.bullet.rectangle",
            body: """
            Ondo is a player: it shows the movies, series and channels of the subscription your provider gives \
            you, and provides no content of its own.

            To add your subscription, open Settings, Manage Playlists, and add an M3U link or file, or an Xtream \
            Codes login (server address, user name and password). You can add several playlists and switch between \
            them from the menu at the top of Home, or from the sidebar on iPad and Mac.

            If the provider's TV guide is missing, add an XMLTV address to the playlist (Additional EPG URLs).
            """
        ),
        HelpTopic(
            id: "home", title: "Home", systemImage: "house",
            body: """
            At the top of Home, the menu with the playlist's name switches playlists, adds one or refreshes it, and \
            shows when it was last updated. Below it, the carousel shows recent releases, by release date and not by \
            the day your provider added them: movies released in the last 90 days and series with an episode out in \
            the last 30 days, one card per series, movies and series in turn. It changes every day: first the \
            releases it has not shown yet, the best rated (by TMDb's voters, with your TMDb token) and the \
            newest more often ahead. A title you saw in it on two days then rests for two weeks while there are others to show, \
            unless a new episode comes out. When nothing came out lately, it stays hidden.

            Movies in Progress and Series in Progress pick up where you stopped. To take a card out, long-press it \
            (Control-click on a Mac) and choose Remove from History. Then come My List, New Movies and New Series \
            (released this year or last year), Trending, your Collections, Channels in My List and Recently Watched, \
            and your Reminders. A playlist with live channels only shows them first.
            """
        ),
        HelpTopic(
            id: "search", title: "Find Something to Watch", systemImage: "magnifyingglass",
            body: """
            Movies, Series and Live TV show your provider's categories. Search looks through channels, programmes, \
            movies and series: on iPhone it is the magnifying glass at the top of each tab, on iPad and Mac it is in \
            the sidebar.

            In Search, the filter button keeps the movies and series released in the years you choose, or the movies \
            and series of a festival or ceremony (Winners Only, if you like). The grids sort by playlist order, name, \
            date added, release date or rating.

            On a movie or series page, tap the name of a director or an actor to see their other movies and series \
            in your playlist. With your TMDb API Read Access Token (Settings), all of them are found; without it, \
            movies only among the pages you have already opened. Genres, the year and awards open the titles of your \
            playlist that share them the same way. Search finds actors and directors by name too.
            """
        ),
        HelpTopic(
            id: "categories", title: "Hide Languages and Categories", systemImage: "line.3.horizontal.decrease.circle",
            body: """
            Many providers start category names with a code such as |PT| or FR:. The filter button on Movies, \
            Series and Live TV (also in Settings, Languages and Categories) hides a whole language or country at \
            once, in every playlist; the categories the provider adds later follow the same rule. Movies, series and \
            channels whose own name starts with that code, such as |PT| Concerto ao Vivo, are hidden too, whatever \
            their category. So are those whose name ends with that code, such as Concerto ao Vivo (PT), and, in a \
            category with no language code, those whose description from the provider is in that language. A \
            description keeps its title when you keep another code of its language (PT while BR is hidden), and a \
            description in English never hides one.

            Styles work the same way with the words of category names: hide Manga & Anime, Children or \
            Documentaries, or a word of your own such as Bollywood. Only category names count, not the genre of \
            each movie.

            You can also hide categories one by one there, or from a category's menu (long-press, or Control-click \
            on a Mac). The number of hidden categories is shown at the end of the list, so you can bring them back \
            at any time.
            """
        ),
        HelpTopic(
            id: "rows", title: "Order the Rows of Home, Movies and Series", systemImage: "list.bullet.indent",
            body: """
            The Movies and Series tabs start with All Movies (or All Series): the latest additions, then See All, \
            which opens the whole catalogue with its sort and Hide watched movies. Then come Continue Watching, My \
            List, the new titles, Trending, Award Winners and each category of your provider.

            Settings → Row Order sets their order and which ones show: drag a row to move it, and turn its switch \
            off to hide it. Default Order puts the rows back as they come. A category new to your playlist goes to \
            the end; one your provider removes keeps its place for when it comes back. Hidden languages and \
            categories stay hidden whatever the order. With Sync on this network, the order follows on your other \
            devices.

            Home’s rows (movies and series in progress, My List, the new titles, Trending, your collections and the \
            channels) are set the same way, under Home; the carousel stays at the top, and its own switch, first \
            under Home, hides it: Home then starts at its first row.

            New Selection, beside each tab’s name, makes a row of your own: choose tags among genres, awards, \
            decades and styles, a name, and the tabs it shows in. A title needs one of the tags, or all of them with \
            All Tags. The row is a new pick every day among its titles, the best rated on TMDb more often first and \
            the titles you have watched last, with See All at its end. It moves and hides like the other rows; its \
            pencil changes or deletes it. Genres come from your provider: a movie’s once its page has been opened, a \
            series’ always.
            """
        ),
        HelpTopic(
            id: "selections", title: "My Selections: Rows of Your Own", systemImage: "sparkles",
            body: """
            A selection is a row of your own, made of tags. Settings → My Selections lists the selections of the profile \
            open: New Selection makes one, a selection opens its page to change it, and swiping it or its menu \
            (Control-click on a Mac) deletes it, as does Delete Selection on its page. Settings → Row Order also has New \
            Selection, beside each tab’s name.

            On its page, give it a name, or leave the name empty and its tags name it. Choose the tabs it shows in: Home, \
            Movies, Series. Then choose its tags among genres, awards, decades and styles. A title needs one of the tags \
            chosen; with All Tags on, it needs every one of them.

            A genre is one genre whatever language your provider names it in: Aventure, Abenteuer and Adventure are the \
            same, shown in your language. Genres come from your provider: a movie’s once its page has been opened, a series’ \
            always.

            The row is a new pick every day among its titles: the best rated on TMDb come first more often, and the titles \
            you have watched come last. See All at its end opens all of them.

            Selections belong to each profile and, with Sync on this network, follow on your other devices. A Kids profile \
            cannot make or change them. A new selection’s row goes to the top of each tab it shows in; Settings → Row Order \
            moves or hides it like the other rows.
            """
        ),
        HelpTopic(
            id: "my-list", title: "My List and Collections", systemImage: "list.star",
            body: """
            Add to My List keeps a movie, a series or a channel at hand. On iPhone, My List is a tab with Movies, \
            Series, Channels and Collections; on iPad and Mac, it is in the sidebar. Live TV opens on the channels in \
            My List.

            Collections are your own groups, such as Weekend or Kids: use Collection on a movie or series page, or \
            Add to Collection in a menu.

            Each profile has its own My List, collections and history.
            """
        ),
        HelpTopic(
            id: "watched", title: "Watched Movies and Series", systemImage: "checkmark.circle",
            body: """
            A movie or a series you have watched shows a check mark on its poster, everywhere in the app. A movie is \
            watched once you watch it to the end (or to its end credits), in any of its versions; a series once \
            every one of its episodes is.

            On a movie’s or a series’ page, Mark as Watched does the same without playing it and takes the title out \
            of Continue Watching; Mark as Unwatched takes the mark away, and the title plays from the start. On a \
            series’ page, the check mark beside each episode marks that episode, and an episode’s menu (long-press, \
            or Control-click on a Mac) marks its whole season. Up to 200 episodes are marked at once: a longer \
            series is marked season by season, and a longer season episode by episode.

            What you have watched belongs to the profile open and follows on your other devices with Sync. Hide \
            watched movies, in Settings, leaves watched movies out where you browse movies.
            """
        ),
        HelpTopic(
            id: "guide", title: "TV Guide, Replay and Reminders", systemImage: "calendar.day.timeline.left",
            body: """
            The guide comes from your provider or from the XMLTV addresses added to the playlist. If a channel \
            shows no programmes, open its menu and choose Match TV Guide.

            When your provider offers replay, you can restart the programme on now or watch a past one, from the \
            guide or from the player.

            Open an upcoming programme and set a reminder: a notification arrives a few minutes before it starts.
            """
        ),
        HelpTopic(
            id: "playback", title: "When a Stream Does Not Play", systemImage: "exclamationmark.triangle",
            body: """
            Ondo says whether the provider, the network or the format is at fault.

            If the provider refuses the stream, the subscription may have expired or too many devices may be \
            watching at once: most providers allow one or two streams at a time.

            If the server cannot be reached, check your connection and try again.

            If the format is not supported, choose VLC in Settings, Player Engine, or in the player, More, Player \
            Engine: VLC plays MKV, AVI and TS. Reconnect dropped streams (Settings) restarts a live channel that \
            cuts out.

            If the picture freezes now and then, More, Stream Statistics shows what arrives, what the video needs \
            and whether the freezes come from the network or the provider, or from the player. With the VLC-based \
            engine, a live channel keeps 3 seconds in reserve and a film 1 second, so that they start and seek fast; \
            when the provider stops sending for longer, the next ones keep 6 and 5. Settings, Buffer for live TV and \
            Buffer for movies & series, set a fixed length instead.

            More, Report a Problem… shows a report of the playback (start and seek times, freezes, statistics; no \
            address, login or title) to send by mail or message, or in a GitHub issue.
            """
        ),
        HelpTopic(
            id: "subtitles", title: "Subtitles and Audio", systemImage: "captions.bubble",
            body: """
            Choose the audio and subtitle tracks from the player. You can also open an SRT or VTT file, or search \
            subtitles online: OpenSubtitles, SubDL and SubSource work with your own key, and Addic7ed, for series \
            without an account, once turned on (Settings, Online Subtitles). Subtitles that come too early or too late \
            are moved while the film plays (Subtitle sync), for a subtitle file and for what VLC plays; Ondo keeps it \
            for that film or episode.
            """
        ),
        HelpTopic(
            id: "tv", title: "On Your TV", systemImage: "airplayvideo",
            body: """
            AirPlay sends the video to an Apple TV or an AirPlay TV, from iPhone, iPad and Mac. It needs the Apple \
            engine: a stream played by VLC, or an MKV film, stays on this device. Chromecast works from iPhone and \
            iPad, but cannot play TS, MKV or AVI streams: for an Xtream playlist, keep its Live stream format on HLS \
            (m3u8).

            On iPad and Mac, Multiview plays up to four channels side by side, with the sound of one.
            """
        ),
        HelpTopic(
            id: "profiles", title: "Profiles and Parental Control", systemImage: "person.2",
            body: """
            Profiles (Settings, Profiles) keep their own My List, collections and history, and can have a PIN. A \
            kids profile never sees adult or locked categories.

            Parental control (Settings) locks the categories you choose behind a PIN; categories whose name looks \
            adult are locked automatically. Locked categories stay out of Home, search and My List.
            """
        ),
        HelpTopic(
            id: "sync", title: "Sync Your Devices", systemImage: "arrow.triangle.2.circlepath.circle",
            body: """
            Settings → Sync on this network keeps the same playlists, profiles (never their PINs), My List, collections, \
            progress, row order, selections, hidden categories, TMDb token and subtitle service keys (with your \
            OpenSubtitles login, if you entered one) on your devices at home. Turn it on and keep Ondo open on each \
            device: the devices find each other \
            by themselves; iPhone, iPad and Mac sync with the network’s other Ondo devices, not with each other.

            Everything goes directly from one device to another on your network, never through the internet. There is \
            no pairing and logins and keys travel unencrypted on the network, so turn it on at home only. \
            Each profile’s hidden categories, languages and styles follow it on your devices. Other settings and \
            playlists imported from a file stay on each device.
            """
        ),
        HelpTopic(
            id: "privacy", title: "Privacy", systemImage: "hand.raised",
            body: """
            Ondo has no account, no ads and no analytics of its own. Your playlists, history and settings stay on \
            your device; passwords and keys are kept in the system keychain. Posters and the movie and series pages \
            you have opened are kept on your device too, so that they show at once and open when the provider cannot \
            be reached; Settings, Clear Cache removes them. When you turn on Sync on this network, your playlists (with \
            their addresses and logins), profiles (never their PINs), My List, collections, progress, row order, \
            selections, hidden categories, TMDb token and subtitle service keys (with your OpenSubtitles login, if you \
            entered one) also go to your other Ondo devices on the same network, never \
            through the internet.

            Ondo connects to the servers you add; once a week to GitHub, for the latest awards and festival \
            selections (nothing about you is sent; Update Awards Automatically in Settings turns it off); and, when \
            you use them, to TMDb with your token and to the subtitle services you search. Backups contain your \
            logins: keep them private.
            """
        ),
    ]
}

/// Help: one page per feature, and the support website.
struct HelpView: View {
    static let supportURL = URL(string: "https://markedoe.github.io/ondo-iptv/support.html")!

    var body: some View {
        List {
            Section {
                ForEach(HelpTopic.shown) { topic in
                    NavigationLink {
                        HelpTopicView(topic: topic)
                    } label: {
                        Label { Text(topic.title) } icon: { Image(systemName: topic.systemImage) }
                    }
                    .accessibilityIdentifier("help-" + topic.id)
                }
            } footer: {
                Text("Ondo is a player: it provides no content.")
            }
            Section {
                Link(destination: Self.supportURL) {
                    Label("Support Website", systemImage: "safari")
                }
            }
        }
        .navigationTitle("Help")
    }
}

struct HelpTopicView: View {
    let topic: HelpTopic

    var body: some View {
        ScrollView {
            Text(topic.body)
                .frame(maxWidth: 640, alignment: .leading)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding()
                .textSelection(.enabled)
        }
        .navigationTitle(Text(topic.title))
    }
}

#if os(macOS)
/// Help menu: "Ondo Help" opens the help window.
struct HelpCommands: Commands {
    var body: some Commands {
        CommandGroup(replacing: .help) {
            HelpMenuButton()
        }
    }
}

private struct HelpMenuButton: View {
    @Environment(\.openWindow) private var openWindow

    var body: some View {
        Button("Ondo Help") { openWindow(id: "help") }
            .keyboardShortcut("?", modifiers: .command)
    }
}
#endif
