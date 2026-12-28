import Foundation

public enum XtreamError: Error, LocalizedError, Equatable {
    case authenticationFailed(String?)
    case accountNotActive(String)
    case invalidResponse

    public var errorDescription: String? {
        switch self {
        case .authenticationFailed(let message):
            return message?.nilIfBlank ?? "Login failed. Check the server address, username and password."
        case .accountNotActive(let status):
            return "The provider reports this account as “\(status)”."
        case .invalidResponse:
            return "The server did not answer like an Xtream Codes panel."
        }
    }
}

/// Client for the Xtream Codes `player_api.php` API.
public struct XtreamClient: Sendable {
    public let credentials: XtreamCredentials
    public let http: HTTPClient
    public var headers: HTTPHeaders
    public var urls: XtreamURLBuilder { XtreamURLBuilder(credentials: credentials) }

    public init(credentials: XtreamCredentials, http: HTTPClient, headers: HTTPHeaders = .none) {
        self.credentials = credentials
        self.http = http
        self.headers = headers
    }

    private func get<T: Decodable>(_ type: T.Type, action: String? = nil, parameters: [String: String] = [:]) async throws -> T {
        let url = urls.apiURL(action: action, parameters: parameters)
        let data = try await http.data(from: url, headers: headers.dictionary).gunzippedIfNeeded()
        guard !data.isEmpty else { throw HTTPClientError.emptyResponse }
        do {
            return try JSONDecoder().decodeCheckingKeys(T.self, from: data)
        } catch {
            throw XtreamError.invalidResponse
        }
    }

    /// A catalogue list: downloaded to a file and decoded an element at a time (`JSONListFile`), each element passed
    /// as soon as it is read through a transform (`nil` drops it) that `transform` makes. An answer that is not a plain
    /// list is decoded whole, through a new transform: what the first one saw (the items already listed) is forgotten.
    private func list<T: Decodable, U>(_ type: T.Type, action: String, _ transform: () -> (T) -> U?) async throws -> [U] {
        let file = FileManager.default.temporaryDirectory.appendingPathComponent("xtream-\(UUID().uuidString).json")
        defer { try? FileManager.default.removeItem(at: file) }
        try await http.download(from: urls.apiURL(action: action, parameters: [:]), headers: headers.dictionary, to: file)
        guard GzipInflater.isGzipFile(file) else { return try Self.decodeList(T.self, in: file, transform) }
        let inflated = FileManager.default.temporaryDirectory.appendingPathComponent("xtream-\(UUID().uuidString).json")
        defer { try? FileManager.default.removeItem(at: inflated) }
        try GzipInflater.decompress(file, to: inflated)
        return try Self.decodeList(T.self, in: inflated, transform)
    }

    static func decodeList<T: Decodable, U>(_ type: T.Type, in file: URL, _ transform: () -> (T) -> U?) throws -> [U] {
        guard ((try? file.resourceValues(forKeys: [.fileSizeKey]))?.fileSize ?? 1) > 0 else { throw HTTPClientError.emptyResponse }
        do {
            if let elements = try JSONListFile.elements(T.self, in: file, transform()) { return elements }
            return try JSONDecoder().decodeCheckingKeys(LossyArray<T>.self, from: Data(contentsOf: file)).elements.compactMap(transform())
        } catch is CancellationError {
            throw CancellationError()
        } catch {
            throw XtreamError.invalidResponse
        }
    }

    // MARK: Account

    public func authenticate() async throws -> XtreamAccountInfo {
        let response = try await get(XtreamAuthResponse.self)
        guard let user = response.userInfo else { throw XtreamError.invalidResponse }
        guard user.auth else { throw XtreamError.authenticationFailed(user.message) }
        let status = user.status ?? "Active"
        if status.lowercased() != "active" {
            throw XtreamError.accountNotActive(status)
        }
        return XtreamAccountInfo(
            username: user.username ?? credentials.username,
            status: status,
            isTrial: user.isTrial,
            expiresAt: user.expDate,
            createdAt: user.createdAt,
            activeConnections: user.activeConnections,
            maxConnections: user.maxConnections,
            allowedOutputFormats: user.allowedOutputFormats,
            message: user.message?.nilIfBlank,
            serverTimeZone: response.serverInfo?.timezone,
            serverURL: response.serverInfo?.url
        )
    }

    // MARK: Catalogue

    func categories(action: String, type: ContentType) async throws -> [MediaCategory] {
        try await list(XtreamCategoryDTO.self, action: action) {
            // An item listed twice would give two rows one ID, which SwiftUI lists do not allow: the first is kept.
            var seen = Set<String>()
            return { dto in
                seen.insert(dto.id).inserted ? MediaCategory(id: "\(type.rawValue)-\(dto.id)", name: dto.name, type: type) : nil
            }
        }
    }

    public func liveCategories() async throws -> [MediaCategory] {
        try await categories(action: "get_live_categories", type: .live)
    }

    public func movieCategories() async throws -> [MediaCategory] {
        try await categories(action: "get_vod_categories", type: .movie)
    }

    public func seriesCategories() async throws -> [MediaCategory] {
        try await categories(action: "get_series_categories", type: .series)
    }

    public func liveStreams(format: XtreamOutputFormat) async throws -> [Channel] {
        try await list(XtreamLiveStreamDTO.self, action: "get_live_streams") {
            var seen = Set<Int>()
            return { dto in
                guard seen.insert(dto.streamID).inserted else { return nil }
                var catchup: CatchupInfo?
                if dto.tvArchive {
                    catchup = CatchupInfo(mode: .xtream, days: max(dto.tvArchiveDuration ?? 1, 1))
                }
                return Channel(
                    id: "x\(dto.streamID)",
                    name: dto.name,
                    number: dto.number,
                    logoURL: URL.lenient(dto.icon),
                    categoryID: "live-\(dto.categoryID ?? "0")",
                    streamURL: urls.liveURL(streamID: dto.streamID, format: format),
                    epgID: dto.epgChannelID,
                    catchup: catchup,
                    xtreamStreamID: dto.streamID
                )
            }
        }
    }

    public func movies() async throws -> [Movie] {
        try await list(XtreamVODStreamDTO.self, action: "get_vod_streams") {
            var seen = Set<Int>()
            return { dto in
                guard seen.insert(dto.streamID).inserted else { return nil }
                let (name, yearInTitle) = TitleParser.splitYear(dto.name)
                return Movie(
                    id: "x\(dto.streamID)",
                    name: name,
                    posterURL: URL.lenient(dto.icon),
                    categoryID: "movie-\(dto.categoryID ?? "0")",
                    streamURL: urls.movieURL(streamID: dto.streamID, containerExtension: dto.containerExtension),
                    // Out of 10; a five-star rating too large to double would be infinity.
                    rating: dto.rating ?? dto.rating5.map { $0 * 2 }.flatMap { $0.isFinite ? $0 : nil },
                    year: dto.year ?? yearInTitle,
                    addedAt: dto.added,
                    plot: dto.plot,
                    xtreamStreamID: dto.streamID,
                    containerExtension: dto.containerExtension,
                    tmdbID: dto.tmdbID
                )
            }
        }
    }

    public func series() async throws -> [Series] {
        try await list(XtreamSeriesDTO.self, action: "get_series") {
            var seen = Set<Int>()
            return { dto in
                guard seen.insert(dto.seriesID).inserted else { return nil }
                let (name, yearInTitle) = TitleParser.splitYear(dto.name)
                return Series(
                    id: "x\(dto.seriesID)",
                    name: name,
                    coverURL: URL.lenient(dto.cover),
                    categoryID: "series-\(dto.categoryID ?? "0")",
                    plot: dto.plot,
                    rating: dto.rating,
                    year: dto.year ?? yearInTitle,
                    genre: dto.genre,
                    cast: dto.cast,
                    director: dto.director,
                    addedAt: dto.lastModified,
                    xtreamSeriesID: dto.seriesID,
                    tmdbID: dto.tmdbID
                )
            }
        }
    }

    /// How many of the catalogue's lists are asked of the panel at once (`fetchContent`).
    public static let catalogueRequests = 2

    /// Downloads the whole catalogue: the account, then its 6 lists, `catalogueRequests` at a time (busy panels refuse
    /// more requests at once, and count them against the address that may be playing a stream).
    public func fetchContent(format preferredFormat: XtreamOutputFormat) async throws -> PlaylistContent {
        let account = try await authenticate()
        // Respect the panel's allowed formats: fall back to TS when HLS is not offered.
        let allowed = account.allowedOutputFormats.map { $0.lowercased() }
        let format: XtreamOutputFormat
        if !allowed.isEmpty && !allowed.contains(preferredFormat.rawValue) {
            format = allowed.contains("m3u8") ? .m3u8 : .ts
        } else {
            format = preferredFormat
        }

        // Two halves side by side, each asking for its lists one after the other; `section` decides what a failure
        // means.
        async let liveHalf = liveLists(format: format)
        async let filmHalf = filmLists()
        let (liveCategoryList, channelList, seriesCategoryList) = await liveHalf
        let (movieCategoryList, movieList, seriesList) = await filmHalf

        let resolvedLiveCats = try await Self.section(liveCategoryList) { try await liveCategories() }
        let resolvedMovieCats = try await Self.section(movieCategoryList) { try await movieCategories() }
        let resolvedSeriesCats = try await Self.section(seriesCategoryList) { try await seriesCategories() }
        let resolvedChannels = try await Self.section(channelList) { try await liveStreams(format: format) }
        let resolvedMovies = try await Self.section(movieList) { try await movies() }
        let resolvedSeries = try await Self.section(seriesList) { try await series() }

        return PlaylistContent(
            liveCategories: Self.categoriesWithOrphans(resolvedLiveCats, itemCategoryIDs: resolvedChannels.map(\.categoryID), type: .live),
            channels: resolvedChannels,
            movieCategories: Self.categoriesWithOrphans(resolvedMovieCats, itemCategoryIDs: resolvedMovies.map(\.categoryID), type: .movie),
            movies: resolvedMovies,
            seriesCategories: Self.categoriesWithOrphans(resolvedSeriesCats, itemCategoryIDs: resolvedSeries.map(\.categoryID), type: .series),
            series: resolvedSeries,
            providerEPGURLs: [urls.xmltvURL],
            account: account
        )
    }

    /// One half of the catalogue, a list at a time: the channels and their categories, then the series' categories.
    private func liveLists(format: XtreamOutputFormat) async -> (Result<[MediaCategory], Error>, Result<[Channel], Error>, Result<[MediaCategory], Error>) {
        let categories = await Self.attempt { try await liveCategories() }
        let channels = await Self.attempt { try await liveStreams(format: format) }
        let ofSeries = await Self.attempt { try await seriesCategories() }
        return (categories, channels, ofSeries)
    }

    /// The other half, a list at a time: the films and their categories, then the series.
    private func filmLists() async -> (Result<[MediaCategory], Error>, Result<[Movie], Error>, Result<[Series], Error>) {
        let categories = await Self.attempt { try await movieCategories() }
        let films = await Self.attempt { try await movies() }
        let shows = await Self.attempt { try await series() }
        return (categories, films, shows)
    }

    private static func attempt<T>(_ load: () async throws -> [T]) async -> Result<[T], Error> {
        do {
            return .success(try await load())
        } catch {
            return .failure(error)
        }
    }

    /// One list of the catalogue. A section the panel does not offer (some disable VOD or series: 404, an
    /// empty or non-list answer) is empty. Any other failure (network, server error, refusal) is retried once
    /// on its own, as busy panels refuse parallel requests, then thrown: a refresh that quietly lost a section
    /// would replace the saved catalogue with a partial one.
    private static func section<T>(_ first: Result<[T], Error>, retry: () async throws -> [T]) async throws -> [T] {
        switch first {
        case .success(let items):
            return items
        case .failure(let error):
            if isMissingSection(error) { return [] }
            try Task.checkCancellation()
            do {
                return try await retry()
            } catch let error where isMissingSection(error) {
                return []
            }
        }
    }

    static func isMissingSection(_ error: Error) -> Bool {
        switch error {
        case HTTPClientError.badStatus(404), HTTPClientError.emptyResponse, XtreamError.invalidResponse: return true
        default: return false
        }
    }

    /// Items sometimes reference categories the panel does not list: add an "Other" bucket for them.
    static func categoriesWithOrphans(_ categories: [MediaCategory], itemCategoryIDs: [String], type: ContentType) -> [MediaCategory] {
        let known = Set(categories.map(\.id))
        var result = categories
        var added = Set<String>()
        for id in itemCategoryIDs where !known.contains(id) && added.insert(id).inserted {
            // An English name of IPTVCore's own: the app shows it in its language (PlaceholderNames).
            result.append(MediaCategory(id: id, name: added.count == 1 ? "Other" : "Other \(added.count)", type: type))
        }
        return result
    }

    // MARK: Details

    public func movieDetails(streamID: Int) async throws -> MediaDetails {
        let response = try await get(XtreamVODInfoResponse.self, action: "get_vod_info", parameters: ["vod_id": String(streamID)])
        let info = response.info
        return MediaDetails(
            title: info?.name ?? response.movieData?.name ?? "",
            originalTitle: info?.originalName,
            plot: info?.plot,
            cast: info?.cast,
            director: info?.director,
            genre: info?.genre,
            releaseDate: info?.releaseDate,
            durationSeconds: info?.durationSecs,
            rating: info?.rating,
            posterURL: URL.lenient(info?.movieImage ?? info?.cover),
            backdropURL: Self.backdropURL(in: info?.backdrops ?? []),
            trailerYouTubeID: info?.youtubeTrailer,
            tmdbID: info?.tmdbID,
            streamSpecs: info?.streamSpecs,
            // Kept even when `info` is missing or empty (`[]`): the details were asked, and held no technical block.
            providerInfo: info?.providerInfo ?? ProviderInfo()
        )
    }

    /// The first backdrop that can be an image. Panels often list TMDb links missing their file
    /// (`https://image.tmdb.org/t/p/w1280`, `…/w1280null`): the page would show nothing behind its title.
    static func backdropURL(in backdrops: [String]) -> URL? {
        backdrops.lazy.compactMap(URL.lenient).first { url in
            url.host?.hasSuffix("tmdb.org") != true || url.lastPathComponent.contains(".")
        }
    }

    public func seriesDetails(seriesID: Int) async throws -> SeriesDetails {
        let response = try await get(XtreamSeriesInfoResponse.self, action: "get_series_info", parameters: ["series_id": String(seriesID)])
        let info = response.info
        let details = MediaDetails(
            title: info?.name ?? "",
            plot: info?.plot,
            cast: info?.cast,
            director: info?.director,
            genre: info?.genre,
            releaseDate: info?.releaseDate,
            rating: info?.rating,
            posterURL: URL.lenient(info?.cover ?? info?.movieImage),
            backdropURL: Self.backdropURL(in: info?.backdrops ?? []),
            trailerYouTubeID: info?.youtubeTrailer,
            tmdbID: info?.tmdbID
        )
        let seasonMeta = Dictionary(response.seasons.map { ($0.seasonNumber, $0) }, uniquingKeysWith: { first, _ in first })
        let seasons: [Season] = response.episodes.keys.sorted().map { number in
            var seen = Set<String>()
            let episodes = (response.episodes[number] ?? []).filter { seen.insert($0.id).inserted }.enumerated().map { index, dto in
                Episode(
                    id: dto.id,
                    // Its own title, without the series' name, tags or code; else an English name of IPTVCore's own,
                    // which the app shows in its language (PlaceholderNames).
                    title: EpisodeTitles.clean(dto.title ?? "", seriesName: info?.name, number: dto.episodeNumber ?? index + 1),
                    season: number,
                    number: dto.episodeNumber ?? index + 1,
                    streamURL: urls.episodeURL(episodeID: dto.id, containerExtension: dto.containerExtension),
                    posterURL: URL.lenient(dto.info?.movieImage ?? dto.info?.cover),
                    plot: dto.info?.plot,
                    durationSeconds: dto.info?.durationSecs,
                    releaseDate: dto.info?.releaseDate,
                    rating: dto.info?.rating
                )
            }.sorted { $0.number < $1.number }
            let meta = seasonMeta[number]
            return Season(
                number: number,
                name: meta?.name ?? "Season \(number)",
                coverURL: URL.lenient(meta?.cover),
                overview: meta?.overview,
                episodes: episodes
            )
        }
        return SeriesDetails(info: details, seasons: seasons)
    }

    // MARK: Guide

    /// Now / next for one channel, without downloading the full XMLTV.
    public func shortEPG(streamID: Int, epgChannelID: String, limit: Int = 4) async throws -> [EPGProgram] {
        let response = try await get(XtreamShortEPGResponse.self, action: "get_short_epg", parameters: [
            "stream_id": String(streamID),
            "limit": String(limit),
        ])
        return response.listings.map {
            EPGProgram(channelID: epgChannelID, title: $0.title, summary: $0.description, start: $0.start, end: $0.end)
        }.sorted { $0.start < $1.start }
    }

    /// Full archive listing for one channel (used for catch-up when no XMLTV is available).
    public func fullEPG(streamID: Int, epgChannelID: String) async throws -> [EPGProgram] {
        let response = try await get(XtreamShortEPGResponse.self, action: "get_simple_data_table", parameters: [
            "stream_id": String(streamID),
        ])
        return response.listings.map {
            EPGProgram(channelID: epgChannelID, title: $0.title, summary: $0.description, start: $0.start, end: $0.end)
        }.sorted { $0.start < $1.start }
    }
}
