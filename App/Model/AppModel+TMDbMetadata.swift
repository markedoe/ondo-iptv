import Foundation
import IPTVCore
import Observation

/// What TMDb said about the titles and people on screen (with the viewer's token): read from the store kept between
/// launches (`AppModel.metadataStore`) at once, fetched again only when missing or old, a few titles ahead in the
/// background (Home's carousel, the titles in progress, the rows as they appear).
@MainActor
@Observable
final class TMDbMetadata {
    /// Background requests at the same time, and the pace of all of them (TMDb's limits are far above).
    static let maxPrefetching = 2
    static let requestInterval: Duration = .milliseconds(250)

    /// Titles by key (`MetadataKey`): read from the store, or fetched this session.
    var titles: [String: TitleMetadata] = [:]
    /// What TMDb says the titles on screen are about, by title (`ShowcaseItem.id`): read from the store as a page or the
    /// carousel shows them, never for the cards of a list.
    var overviews: [String: TitleOverview] = [:]
    /// The keys each of them was read under, found or not (`AppModel.isOverviewRead`).
    var overviewKeys: [String: [String]] = [:]
    /// TMDb's episodes of a series' seasons (their stills and names), by the series' id, then by season number: the
    /// episodes the provider leaves without a picture or a title get TMDb's (`AppModel.shown(_:of:)`).
    var seasons: [String: [Int: [TMDbEpisode]]] = [:]
    /// The seasons asked this session ("<series id>|<season>").
    @ObservationIgnored var seasonsAsked: Set<String> = []
    /// TMDb said it was busy (429, 5xx): titles and seasons shown meanwhile wait for the pause to end.
    @ObservationIgnored var busy = BusyPause()
    /// People's photos by key (`MetadataKey.person`).
    var photos: [String: URL] = [:]

    /// Keys already looked for in the store (found there or not).
    @ObservationIgnored var read: Set<String> = []
    /// Titles (`ShowcaseItem.id`) asked for this session, answered or not: not asked again before the next launch.
    @ObservationIgnored var attempted: Set<String> = []
    @ObservationIgnored var queue = MetadataQueue()
    @ObservationIgnored var waiting: [String: ShowcaseItem] = [:]
    @ObservationIgnored var prefetching: [String: Task<Void, Never>] = [:]
    /// Pages the viewer opened, fetched at once.
    @ObservationIgnored var opened: [String: Task<Void, Never>] = [:]
    /// Titles that appeared, checked against the store together a moment later.
    @ObservationIgnored var toCheck: [ShowcaseItem] = []
    @ObservationIgnored var checking: Set<String> = []
    @ObservationIgnored var checkTask: Task<Void, Never>?
    /// The app is in the background, or something plays: nothing is fetched.
    @ObservationIgnored var isPaused = false
    @ObservationIgnored let pacer = RequestPacer(interval: TMDbMetadata.requestInterval)
    /// Each title's keys, by its id and the TMDb id its details gave (computing a key reads the title's words).
    @ObservationIgnored var keysCache: [String: [String]] = [:]
    /// TMDb's votes the grids sorted by rating rank by, by title (`ShowcaseItem.id`): taken from `titles` when a grid
    /// is sorted and as its fill brings more (`AppModel+RatingSort`), not at each answer.
    @ObservationIgnored var sortVotes: [String: (average: Double, count: Int)] = [:]
    /// Changes when `sortVotes` does: the grids sorted by rating sort again.
    var sortRevision = 0
    /// Changes when the carousel's fill read or brought release dates (`AppModel.fillCarouselReleases`): Home's carousel
    /// is picked again.
    var carouselRevision = 0
    /// Changes when what a screen asks for in the background was held (playback, the app in the background) and may be
    /// asked now: Home's and the grids' tasks run again.
    var resumeRevision = 0
}

extension AppModel {
    // MARK: - The store

    /// The SQLite file, or a store in memory when it cannot be opened (TMDb is then asked again at each launch).
    nonisolated static func openMetadataStore(in folder: URL) -> any MetadataStoring {
        (try? SQLiteMetadataStore(directory: folder)) ?? InMemoryMetadataStore()
    }

    /// The image addresses that led nowhere in the last days: their titles show TMDb's picture or the blurred poster
    /// at once.
    func loadDeadImages() async {
        let store = metadataStore
        let since = Date().addingTimeInterval(-MetadataFreshness.deadImage)
        let dead = await Task.detached(priority: .userInitiated) { store.deadImages(since: since) }.value
        backdrops.dead.formUnion(dead)
    }

    /// The keys a title is read and written under (`MetadataKey.all`): its TMDb id's once its details give one, its
    /// title's always.
    func metadataKeys(for item: ShowcaseItem) -> [String] {
        let tmdbID = cachedDetails(for: item)?.tmdbID
        let cacheKey = item.id + "|" + (tmdbID ?? "")
        if let keys = tmdbMetadata.keysCache[cacheKey] { return keys }
        let keys = MetadataKey.all(item.contentType, tmdbID: tmdbID, name: item.title, year: item.year)
        tmdbMetadata.keysCache[cacheKey] = keys
        return keys
    }

    /// What TMDb said about a title, as far as this session knows (old answers included).
    func tmdbTitle(for item: ShowcaseItem) -> TitleMetadata? {
        metadataKeys(for: item).lazy.compactMap { self.tmdbMetadata.titles[$0] }.first
    }

    /// The provider's trailer, else TMDb's.
    func trailerYouTubeID(for item: ShowcaseItem, provider: String?) -> String? {
        if let provider = provider?.trimmingCharacters(in: .whitespaces), !provider.isEmpty { return provider }
        return tmdbTitle(for: item)?.trailerKey
    }

    /// Both ratings side by side: the provider's ("★ 7.1") and TMDb's with how many gave it ("TMDb 7.3 (12,345)"), as
    /// "★ 7.1 · TMDb 7.3 (12,345)". The provider's alone without TMDb's votes; TMDb's alone when the provider gives
    /// none or the same.
    func ratingFact(for item: ShowcaseItem, provider rating: Double?) -> String? {
        let own = rating.flatMap { $0 > 0 ? Formatting.rating($0) : nil }
        guard let votes = tmdbTitle(for: item)?.votes else { return own.map { "★ " + $0 } }
        let tmdb = "TMDb " + Formatting.rating(votes.average) + " (" + votes.count.formatted() + ")"
        guard let own, own != Formatting.rating(votes.average) else { return tmdb }
        return "★ " + own + " · " + tmdb
    }

    /// Clear Cache: TMDb's answers, the people index and the dead image addresses leave the store. The titles on screen
    /// keep what they show; the store is filled again as titles are fetched and the catalogue is read.
    func forgetTMDbMetadata() async {
        let store = metadataStore
        await Task.detached(priority: .utility) { store.removeAll() }.value
        tmdbMetadata.read = []
        tmdbMetadata.attempted = []
        forgetKeptPosterScores()
    }

    /// Reads what the store has for these keys, once a session each.
    func readStoredMetadata(_ keys: [String]) async {
        let missing = Array(Set(keys).subtracting(tmdbMetadata.read))
        guard !missing.isEmpty else { return }
        tmdbMetadata.read.formUnion(missing)
        let store = metadataStore
        let found = await Task.detached(priority: .userInitiated) { store.titles(missing) }.value
        for (key, title) in found where tmdbMetadata.titles[key] == nil {
            tmdbMetadata.titles[key] = title
        }
    }

    /// What the store has for a title, at once (a page that opens shows it before anything is fetched).
    func showStoredMetadata(for item: ShowcaseItem) async {
        await readStoredOverviews(of: [item])
        await readStoredMetadata(metadataKeys(for: item))
    }

    // MARK: - What a title is about

    /// What `item` is about: TMDb's overview in the app's language, else the provider's text, else TMDb's English one.
    /// Every screen that says it asks here, through `TitlePlot`. `told`: the version of a film its page tells of.
    func plot(of item: ShowcaseItem, details: MediaDetails?, told: Movie? = nil) -> ShownPlot? {
        let listed: String?
        switch item {
        case .movie(let movie): listed = (told ?? movie).plot
        case .series(let series): listed = series.plot
        }
        let provider = [details?.plot, listed].compactMap { $0 }.first { !$0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
        return ShownPlot(provider: provider, tmdb: tmdbOverview(for: item))
    }

    /// TMDb's overview as far as this session knows, in the app's language.
    func tmdbOverview(for item: ShowcaseItem) -> TitleOverview? {
        guard isOverviewRead(for: item), let overview = tmdbMetadata.overviews[item.id], overview.language == tmdbLanguage else { return nil }
        return overview
    }

    /// Whether the store was read for this title's overview: until then, a page does not show another text first. By its
    /// name's key: another playlist's title can have the same id.
    func isOverviewRead(for item: ShowcaseItem) -> Bool {
        guard let keys = tmdbMetadata.overviewKeys[item.id] else { return false }
        return keys.last == metadataKeys(for: item).last
    }

    /// Reads the overviews the store has of these titles, again once their keys change (their details give a TMDb id).
    func readStoredOverviews(of items: [ShowcaseItem]) async {
        let missing = items.map { (id: $0.id, keys: metadataKeys(for: $0)) }.filter { tmdbMetadata.overviewKeys[$0.id] != $0.keys }
        guard !missing.isEmpty else { return }
        let store = metadataStore
        let language = tmdbLanguage
        let wanted = missing.flatMap { $0.keys }
        let kept = await Task.detached(priority: .userInitiated) { store.overviews(wanted) }.value
        for (id, keys) in missing where tmdbMetadata.overviewKeys[id] != keys {
            tmdbMetadata.overviews[id] = KeptOverview.overview(keys, in: kept, language: language)
            tmdbMetadata.overviewKeys[id] = keys
        }
    }

    private func isFresh(_ keys: [String]) -> Bool {
        keys.lazy.compactMap { self.tmdbMetadata.titles[$0] }.first.map { MetadataFreshness.isFresh($0) } ?? false
    }

    /// The app's language as TMDb names it.
    var tmdbLanguage: String {
        TMDbLanguage.of(Locale.preferredLanguages.first ?? "en-US")
    }

    // MARK: - A page the viewer opens

    /// With the viewer's TMDb token, what TMDb knows of a title the viewer has on screen (its page, the carousel's
    /// current title): from the store at once, then fetched ahead of the background prefetch when missing or old.
    /// Only the title's TMDb id, else its title, is sent; its year is only compared on the device.
    func loadTMDbMetadata(for item: ShowcaseItem) async {
        let keys = metadataKeys(for: item)
        guard !keys.isEmpty else { return }
        await readStoredMetadata(keys)
        await readStoredOverviews(of: [item])
        let state = tmdbMetadata
        // What it is about is not known in the app's language (kept in another one, for another title of that name, or
        // before overviews were): asked again as it shows, never ahead for that alone.
        let lacksOverview = tmdbTitle(for: item)?.status == .found && tmdbOverview(for: item) == nil
        guard hasTMDbKey, lacksOverview || !isFresh(metadataKeys(for: item)) else { return }
        guard !pageMetadataWaits else {
            // First in line afterwards.
            if !isTMDbKeyRefused, !state.attempted.contains(item.id), state.queue.add(item.id, urgent: true) { state.waiting[item.id] = item }
            return
        }
        if let running = state.opened[item.id] ?? state.prefetching[item.id] {
            await running.value
            return
        }
        guard !state.attempted.contains(item.id) else { return }
        // It jumps the queue.
        state.queue.remove(item.id)
        state.waiting[item.id] = nil
        let task = Task { await fetchTMDbMetadata(for: item, paced: false) }
        state.opened[item.id] = task
        await task.value
        state.opened[item.id] = nil
    }

    // MARK: - Background prefetch

    /// Titles about to be seen (Home's carousel, the titles in progress, the first rows, then each card as its row
    /// appears): those the store has no recent answer for are fetched in the background, two at a time, a few
    /// requests a second, only with the viewer's TMDb token.
    func prefetchMetadata(_ items: [ShowcaseItem]) {
        guard hasTMDbKey, !isTMDbKeyRefused else { return }
        let state = tmdbMetadata
        let new = items.filter { item in
            !state.attempted.contains(item.id) && !state.checking.contains(item.id) && state.waiting[item.id] == nil
                && state.prefetching[item.id] == nil && state.opened[item.id] == nil
        }
        guard !new.isEmpty else { return }
        state.toCheck += new
        state.checking.formUnion(new.map(\.id))
        guard state.checkTask == nil else { return }
        state.checkTask = Task {
            // The cards that appear together are read from the store together.
            try? await Task.sleep(for: .milliseconds(300))
            await checkPrefetchBatch()
        }
    }

    private func checkPrefetchBatch() async {
        let state = tmdbMetadata
        let batch = state.toCheck
        state.toCheck = []
        state.checkTask = nil
        let keyed = batch.map { ($0, metadataKeys(for: $0)) }
        await readStoredMetadata(keyed.flatMap { $0.1 })
        for (item, keys) in keyed {
            state.checking.remove(item.id)
            guard !keys.isEmpty, !isFresh(keys), !state.attempted.contains(item.id), state.opened[item.id] == nil,
                  state.prefetching[item.id] == nil else { continue }
            if state.queue.add(item.id) { state.waiting[item.id] = item }
        }
        // Those the queue dropped (scrolled long ago).
        if state.waiting.count > state.queue.count {
            state.waiting = state.waiting.filter { state.queue.contains($0.key) }
        }
        pumpMetadataQueue()
    }

    /// Starts the next waiting titles, up to `TMDbMetadata.maxPrefetching` at a time.
    func pumpMetadataQueue() {
        let state = tmdbMetadata
        while !state.isPaused, hasTMDbKey, !isTMDbKeyRefused, state.prefetching.count < TMDbMetadata.maxPrefetching,
              let id = state.queue.next() {
            guard let item = state.waiting.removeValue(forKey: id), !state.attempted.contains(id), state.opened[id] == nil else { continue }
            state.prefetching[id] = Task {
                await fetchTMDbMetadata(for: item, paced: true)
                tmdbMetadata.prefetching[id] = nil
                pumpMetadataQueue()
            }
        }
    }

    /// The app goes to the background, or something plays: the requests under way stop (their titles wait).
    func pauseMetadataPrefetch() {
        tmdbMetadata.isPaused = true
        for task in tmdbMetadata.prefetching.values { task.cancel() }
        for task in tmdbMetadata.opened.values { task.cancel() }
    }

    /// The app is back, and nothing plays (`RefreshHold.pausesMetadata`: nor did a moment ago).
    func resumeMetadataPrefetch() {
        guard tmdbMetadata.isPaused, isInForeground, !refreshHold.pausesMetadata, !holdsRefreshes else { return }
        tmdbMetadata.isPaused = false
        pumpMetadataQueue()
        if refreshHold.screensAsked {
            refreshHold.screensAsked = false
            tmdbMetadata.resumeRevision += 1
        }
        let seasons = refreshHold.seasons.values.map { $0 }
        refreshHold.seasons = [:]
        for season in seasons { Task { await loadTMDbSeason(of: season.series, season: season.number) } }
    }

    /// Another token (or none): titles are asked again with it; without one, nothing waits.
    func tmdbCredentialChanged() {
        let state = tmdbMetadata
        state.attempted = []
        state.seasonsAsked = []
        if !hasTMDbKey {
            state.queue.removeAll()
            state.waiting = [:]
            for task in state.prefetching.values { task.cancel() }
        }
    }

    /// Asks TMDb about a title and keeps the answer, a "not found" included, under each of its keys. A request TMDb did
    /// not answer keeps nothing: the title is asked again at the next launch.
    func fetchTMDbMetadata(for item: ShowcaseItem, paced: Bool) async {
        guard let credential = secrets.get(Keychain.tmdbKey) else { return }
        let details = cachedDetails(for: item)
        let title = details.map(\.title).flatMap { $0.isEmpty ? nil : $0 } ?? item.title
        let year = item.year ?? details?.releaseDate.flatMap { Int($0.prefix(4)) }
        let client = TMDbClient(credential: credential, http: http, language: tmdbLanguage, pacer: paced ? tmdbMetadata.pacer : nil)
        // Busy a moment ago: asked again the next time the title shows after the pause.
        guard !tmdbMetadata.busy.isBusy() else { return }
        let info: TMDbTitleInfo?
        let (kind, tmdbID) = (item.contentType, details?.tmdbID)
        do {
            info = try await untilPlayback(.metadata, stopsWithCaller: true) {
                try await client.titleInfo(of: kind, tmdbID: tmdbID, title: title, year: year)
            }
        } catch {
            if Task.isCancelled || error is RefreshHold.Stopped {
                // The app went to the background, or something plays: first in line afterwards.
                if tmdbMetadata.queue.add(item.id, urgent: true) { tmdbMetadata.waiting[item.id] = item }
                refreshHold.screensAsked = true
            } else {
                // TMDb refused or failed: not asked again this session. Out of reach or busy for a moment (429, 5xx): the
                // next page or card asks again (a series' seasons wait for its TMDb id).
                if !isPassingFailure(error) { tmdbMetadata.attempted.insert(item.id) }
                tmdbMetadata.busy.note(error)
                noteTMDbFailure(error, credential: credential)
            }
            return
        }
        tmdbMetadata.attempted.insert(item.id)
        var keys = metadataKeys(for: item)
        // Also under the id TMDb gave: found at once when the provider's details name it later.
        if let info, !keys.contains(MetadataKey.tmdb(item.contentType, id: info.tmdbID)) {
            keys.append(MetadataKey.tmdb(item.contentType, id: info.tmdbID))
        }
        let now = Date()
        let rows = keys.map { TitleMetadata(key: $0, kind: MetadataKey.kind(item.contentType), info: info, fetchedAt: now) }
        for row in rows { tmdbMetadata.titles[row.key] = row }
        tmdbMetadata.read.formUnion(keys)
        tmdbMetadata.overviews[item.id] = info?.overview
        tmdbMetadata.overviewKeys[item.id] = metadataKeys(for: item)
        // The posters' scores (`AppModel.posterScores`).
        updatePosterScores()
        let credits = info.map(CreditRecord.credits(of:)) ?? []
        let store = metadataStore
        let savedKeys = keys
        let type = item.contentType
        await Task.detached(priority: .utility) {
            store.save(rows)
            if let info {
                store.saveCredits(credits, for: savedKeys)
                if let overview = info.overview { store.saveOverview(overview, of: type, tmdbID: info.tmdbID, at: now) }
            }
        }.value
    }

    // MARK: - Seasons

    /// TMDb's episodes of season `season` of `series`, whose page shows it: their stills and names, for the episodes the
    /// provider leaves without them. Once a session; what the store kept shows at once and is asked again after
    /// `MetadataFreshness.found`. One request for the whole season, by the series' TMDb id (asked first when unknown),
    /// at the prefetch's pace.
    func loadTMDbSeason(of series: Series, season: Int) async {
        let item = ShowcaseItem.series(series)
        let asked = "\(series.id)|\(season)"
        guard !tmdbMetadata.seasonsAsked.contains(asked) else { return }
        await loadTMDbMetadata(for: item)
        guard let id = tmdbTitle(for: item)?.tmdbID else {
            // The series itself is still to be asked about.
            if pageMetadataWaits, hasTMDbKey { refreshHold.seasons[asked] = (series, season) }
            return
        }
        guard !tmdbMetadata.seasonsAsked.contains(asked) else { return }
        tmdbMetadata.seasonsAsked.insert(asked)
        let key = MetadataKey.season(seriesTMDbID: id, season: season)
        let store = metadataStore
        let stored = await Task.detached(priority: .userInitiated) { store.season(key) }.value
        if let stored { showSeason(stored.episodes, season: season, of: series) }
        if let stored, stored.isFresh() { return }
        guard hasTMDbKey, !isTMDbKeyRefused, !pageMetadataWaits, let credential = secrets.get(Keychain.tmdbKey) else {
            tmdbMetadata.seasonsAsked.remove(asked)
            if pageMetadataWaits, hasTMDbKey { refreshHold.seasons[asked] = (series, season) }
            return
        }
        guard !tmdbMetadata.busy.isBusy() else {
            tmdbMetadata.seasonsAsked.remove(asked)
            return
        }
        let client = TMDbClient(credential: credential, http: http, language: tmdbLanguage, pacer: tmdbMetadata.pacer)
        do {
            let episodes = try await untilPlayback(.metadata, stopsWithCaller: true) { try await client.seasonEpisodes(seriesID: id, season: season) }
            let row = SeasonEpisodes(key: key, episodes: episodes, fetchedAt: Date())
            await Task.detached(priority: .utility) { store.saveSeason(row) }.value
            showSeason(episodes, season: season, of: series)
        } catch is RefreshHold.Stopped {
            tmdbMetadata.seasonsAsked.remove(asked)
            refreshHold.seasons[asked] = (series, season)
        } catch {
            // Out of reach, busy for a moment (429, 5xx) or cancelled: asked again the next time the season shows, else its
            // stills would stay missing all session. TMDb refused or has no such season: not this session.
            if Task.isCancelled || isPassingFailure(error) { tmdbMetadata.seasonsAsked.remove(asked) }
            tmdbMetadata.busy.note(error)
            noteTMDbFailure(error, credential: credential)
        }
    }

    private func showSeason(_ episodes: [TMDbEpisode], season: Int, of series: Series) {
        guard !episodes.isEmpty, tmdbMetadata.seasons[series.id]?[season] != episodes else { return }
        tmdbMetadata.seasons[series.id, default: [:]][season] = episodes
    }

    /// `details` of `series` as every screen shows them (its page, the player's queue and Up next): each episode's own
    /// title, TMDb's still and name where the provider gives none (`EpisodeTitles.merge`), in the app's words.
    func shown(_ details: SeriesDetails, of series: Series) -> SeriesDetails {
        PlaceholderNames.app().renaming(EpisodeTitles.merge(details, seriesName: series.name, tmdb: tmdbMetadata.seasons[series.id] ?? [:]))
    }

    /// The line of an episode in Continue Watching, "S03E02 · <title>", as its series' page shows it: from the series'
    /// episodes when they are known, else the line kept, cleaned the same way (a line kept before this reads like a new one).
    func episodeLine(of entry: HistoryEntry) -> String? {
        guard entry.reference.type == .series else { return entry.subtitle }
        let series = index.seriesByID[entry.reference.itemID]
        if let series, let details = seriesDetailsCache[series.id],
           let episode = details.seasons.lazy.flatMap(\.episodes).first(where: { $0.id == entry.reference.episodeID }) {
            let shown = PlaceholderNames.app().renaming(EpisodeTitles.merge(
                episode, seriesName: series.name,
                tmdb: tmdbMetadata.seasons[series.id]?[episode.season]?.first { $0.number == episode.number }
            ))
            return "\(shown.code) · \(shown.title)"
        }
        return entry.subtitle.map { EpisodeTitles.cleanSubtitle($0, seriesName: series?.name ?? entry.title, names: .app()) }
    }

    // MARK: - People

    /// A person's photo, when the store or TMDb gave one.
    func personPhoto(named name: String) -> URL? {
        tmdbMetadata.photos[MetadataKey.person(name)]
    }

    /// Reads the photos the store has for these people.
    func loadPersonPhotos(_ names: [String]) async {
        let keys = names.map(MetadataKey.person).filter { !$0.isEmpty && tmdbMetadata.photos[$0] == nil }
        guard !keys.isEmpty else { return }
        let store = metadataStore
        let people = await Task.detached(priority: .userInitiated) { store.people(keys) }.value
        for (key, person) in people {
            if let photo = person.photoURL { tmdbMetadata.photos[key] = photo }
        }
    }

    /// People TMDb told about (a search, a person's page): their photo and TMDb id are kept.
    func rememberTMDbPeople(_ people: [TMDbPerson], as names: [String]? = nil) {
        let now = Date()
        let records = people.enumerated().compactMap { index, person -> PersonRecord? in
            let name = names.flatMap { index < $0.count ? $0[index] : nil } ?? person.name
            let key = MetadataKey.person(name)
            guard !key.isEmpty else { return nil }
            if let photo = person.profileURL { tmdbMetadata.photos[key] = photo }
            return PersonRecord(personKey: key, displayName: name, tmdbID: person.id, photoURL: person.profileURL, fetchedAt: now)
        }
        guard !records.isEmpty else { return }
        let store = metadataStore
        Task.detached(priority: .utility) { store.savePeople(records) }
    }

    /// Adds the people of the provider's cast and director fields to the local index, under the title's keys.
    func indexProviderPeople(_ entries: [(item: ShowcaseItem, details: MediaDetails)]) {
        let named = entries.filter { $0.details.cast?.isEmpty == false || $0.details.director?.isEmpty == false }
        guard !named.isEmpty else { return }
        let store = metadataStore
        Task.detached(priority: .utility) {
            let links = named.flatMap { entry in
                PersonLink.links(fields: [entry.details.cast, entry.details.director],
                                 titleKeys: MetadataKey.all(entry.item.contentType, tmdbID: entry.details.tmdbID, name: entry.item.title, year: entry.item.year))
            }
            for start in stride(from: 0, to: links.count, by: 2_000) {
                store.index(Array(links[start..<min(start + 2_000, links.count)]))
            }
        }
    }
}
