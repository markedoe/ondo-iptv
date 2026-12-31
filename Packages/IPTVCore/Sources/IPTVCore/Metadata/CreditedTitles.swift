import Foundation

/// The titles of a person's page, each film and each series once. The grouping of the versions (`FilmVersions`) goes by
/// the titles, and a provider that lists a film once per language gives it a title in each: the grouping keeps them
/// apart, but TMDb's credits say that both are the same work. As on Android.
public enum CreditedTitles {
    /// `movies` with one per work of `credits`: the one of TMDb's title (in the viewer's language), then of the original
    /// one. Those of a work whose provider gives them two different TMDb ids all stay: one of them is another film.
    /// `versions`: a film's own versions, any of which can be the one credited.
    public static func oncePerWork(_ movies: [Movie], credits: [TMDbItem], versions: (Movie) -> [Movie]) -> [Movie] {
        once(movies, credits: credits.filter { $0.mediaType == .movie }, versions: { movie in
            versions(movie).map { Entry(name: $0.name, year: $0.year, tmdbID: $0.tmdbID) }
        })
    }

    public static func oncePerWork(_ series: [Series], credits: [TMDbItem], versions: (Series) -> [Series]) -> [Series] {
        once(series, credits: credits.filter { $0.mediaType == .tv }, versions: { show in
            versions(show).map { Entry(name: $0.name, year: $0.year, tmdbID: $0.tmdbID) }
        })
    }

    private struct Entry {
        let name: String
        let year: Int?
        let tmdbID: Int?
    }

    private struct Credit {
        let work: Int
        let year: Int?
        /// 0: TMDb's title; 1: the original one.
        let order: Int
    }

    private struct Card {
        let index: Int
        let order: Int
        let provider: Int?
    }

    private static func once<Title>(_ titles: [Title], credits: [TMDbItem], versions: (Title) -> [Entry]) -> [Title] {
        guard titles.count > 1, !credits.isEmpty else { return titles }
        var byKey: [String: [Credit]] = [:]
        for item in credits {
            for (order, title) in [item.title, item.originalTitle ?? ""].enumerated() {
                let key = CatalogueMatcher.key(title)
                if !key.isEmpty { byKey[key, default: []].append(Credit(work: item.id, year: item.year, order: order)) }
            }
        }
        var cards: [Int: [Card]] = [:]
        for (index, title) in titles.enumerated() {
            let all = versions(title)
            guard let credit = all.compactMap({ work(of: $0, among: byKey) }).min(by: { $0.order < $1.order }) else { continue }
            let provider = all.compactMap(\.tmdbID).first { $0 > 0 }
            cards[credit.work, default: []].append(Card(index: index, order: credit.order, provider: provider))
        }
        var leftOut = Set<Int>()
        for same in cards.values where same.count > 1 && Set(same.compactMap(\.provider)).count < 2 {
            guard let shown = same.min(by: { ($0.order, $0.index) < ($1.order, $1.index) }) else { continue }
            leftOut.formUnion(same.map(\.index).filter { $0 != shown.index })
        }
        return leftOut.isEmpty ? titles : titles.enumerated().filter { !leftOut.contains($0.offset) }.map(\.element)
    }

    /// The work a title is: of its name, and of the closest year; nil when two are as close, or none is of its year.
    private static func work(of entry: Entry, among byKey: [String: [Credit]]) -> Credit? {
        let year = entry.year ?? TitleParser.splitYear(entry.name).1
        let found = (byKey[CatalogueMatcher.key(entry.name)] ?? []).compactMap { credit -> (credit: Credit, distance: Int)? in
            guard let own = year, let its = credit.year else { return (credit, 1) }
            return CatalogueMatcher.closeYears(own, its) ? (credit, own == its ? 0 : 1) : nil
        }
        guard let closest = found.map(\.distance).min() else { return nil }
        let best = found.filter { $0.distance == closest }.map(\.credit)
        guard Set(best.map(\.work)).count == 1 else { return nil }
        return best.min { $0.order < $1.order }
    }
}
