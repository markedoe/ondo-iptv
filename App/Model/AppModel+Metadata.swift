import Foundation
import IPTVCore

/// A value on a movie's or a series' page that opens the other titles of the playlist sharing it.
enum MetadataRoute: Hashable {
    /// An award ("palme-dor", "emmy-drama-series"): its winners and its selections or nominees.
    case award(String)
    /// A festival or ceremony ("cannes", see `AwardGroup`).
    case festival(String)
    case year(Int)
    case genre(String)
    /// A selection's titles on Home (its ID): movies and series, each in the day's order.
    case selection(String)
}

extension AppModel {
    /// The movies and series of the playlist sharing this value, hidden and locked categories and the movies hidden as
    /// watched left out.
    func titles(for route: MetadataRoute) -> SearchResults {
        var results = allTitles(for: route)
        results.movies = films.distinct(hidingWatched(results.movies))
        results.series = shows.distinct(results.series)
        return results
    }

    private func allTitles(for route: MetadataRoute) -> SearchResults {
        switch route {
        case .award(let id):
            let excluded = exclusions
            let found = movieAwards.compactMap { movieID, entries -> (Movie, AwardsCatalogue.Entry)? in
                guard let entry = entries.first(where: { $0.awardID == id }), let movie = index.moviesByID[movieID],
                      !excluded.contains(movie) else { return nil }
                return (movie, entry)
            }
            let shows = seriesAwards.compactMap { seriesID, entries -> (Series, AwardsCatalogue.Entry)? in
                guard let entry = entries.first(where: { $0.awardID == id }), let show = index.seriesByID[seriesID],
                      !excluded.contains(show) else { return nil }
                return (show, entry)
            }
            // Winners first, then the most recent.
            let sorted = found.sorted { ($0.1.won ? 1 : 0, $0.1.year, $1.0.name) > ($1.1.won ? 1 : 0, $1.1.year, $0.0.name) }
            let sortedShows = shows.sorted { ($0.1.won ? 1 : 0, $0.1.year, $1.0.name) > ($1.1.won ? 1 : 0, $1.1.year, $0.0.name) }
            return SearchResults(movies: sorted.map(\.0), series: sortedShows.map(\.0))
        case .festival(let group):
            return search("", releasedIn: nil, awardGroup: group, winnersOnly: false)
        case .year(let year):
            return search("", releasedIn: year...year, awardGroup: nil, winnersOnly: false)
        case .selection(let id):
            guard let picked = self.selection(id) else { return SearchResults(movies: [], series: []) }
            let titles = selectionTitles(picked, tab: SyncRows.home)
            return SearchResults(movies: titles.compactMap { if case .movie(let movie) = $0 { return movie } else { return nil } },
                                 series: titles.compactMap { if case .series(let series) = $0 { return series } else { return nil } })
        case .genre(let genre):
            // The genre in any language (`Genres`): "Aventure" opens the titles of "Adventure" and "Abenteuer" too.
            let wanted: Set<String> = Set(Genres.keys(genre))
            let excluded = exclusions
            func has(_ field: String?) -> Bool {
                guard !wanted.isEmpty else { return false }
                let keys: Set<String> = Set(Genres.keys(field))
                return wanted.isSubset(of: keys)
            }
            // A movie's genre is known once its page was opened; a series' comes with the catalogue.
            let movies = movieDetailsCache.compactMap { id, details -> Movie? in
                guard has(details.genre), let movie = index.moviesByID[id], !excluded.contains(movie) else { return nil }
                return movie
            }
            let series = content.series.filter { !excluded.contains($0) && (has($0.genre) || has(seriesDetailsCache[$0.id]?.info.genre)) }
            return SearchResults(movies: movies.sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending },
                                 series: series.sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending })
        }
    }

    /// The award of a movie this route stands for, to show next to it ("Winner, 1994").
    func entry(of movie: Movie, for route: MetadataRoute) -> AwardsCatalogue.Entry? {
        guard case .award(let id) = route else { return nil }
        return movieAwards[movie.id]?.first { $0.awardID == id }
    }

    /// The award of a series this route stands for ("Winner, 2014").
    func entry(of series: Series, for route: MetadataRoute) -> AwardsCatalogue.Entry? {
        guard case .award(let id) = route else { return nil }
        return seriesAwards[series.id]?.first { $0.awardID == id }
    }

    /// The genres of a genre field ("Drama, Thriller", "Action / Adventure"), each once, its HTML references decoded
    /// first ("Action &amp; Adventure" is no "amp; Adventure"): `Genres.split`.
    static func genres(in field: String?) -> [String] { Genres.split(field) }
}
