#if DEBUG
import Foundation

/// The catalogue of `fixtures/showcase` for the store screenshots (`-uitest-open-films`): open films and a series with
/// their real pictures, used under their licences (`fixtures/showcase/CREDITS.md`), as the Google Play screenshots show
/// them. The folder is in Debug builds only: project.yml leaves it out of Release (EXCLUDED_SOURCE_FILE_NAMES).
enum OpenFilmFixture {
    /// Picture files of `fixtures/showcase/art`.
    struct Pictures {
        struct Episode {
            let still: String
            let plot: String
            let minutes: Int
        }

        let poster: String
        let backdrop: String?
        var episodes: [Episode] = []
    }

    /// What the screenshots open, and what their library holds.
    static let carouselTitles = ["Pepper & Carrot", "Sintel", "Spring", "Cosmos Laundromat", "Big Buck Bunny", "Elephants Dream"]
    static let myList = ["Spring", "Sintel", "Big Buck Bunny", "Cosmos Laundromat"]
    /// Title, position and duration in seconds.
    static let watching: [(String, Double, Double)] = [("Tears of Steel", 260, 720), ("Sita Sings the Blues", 2_700, 4_920)]
    static let watchedSeries = "Pepper & Carrot"

    private struct Catalogue: Decodable {
        struct Title: Decodable {
            let title: String
            let year: Int
            let genre: String
            let rating: Double
            let minutes: Int?
            let director: String?
            let cast: String?
            let plot: [String: String]
            let poster: String
            let backdrop: String?
            let seasons: [Season]?
        }

        struct Season: Decodable {
            let episodes: [Episode]
        }

        struct Episode: Decodable {
            let title: String
            let minutes: Int
            let plot: [String: String]
            let still: String
        }

        let movies: [Title]
        let series: [Title]
    }

    private static let folder = Bundle.main.resourceURL?.appendingPathComponent("showcase", isDirectory: true)

    private static let catalogue: Catalogue = {
        guard let folder, let data = try? Data(contentsOf: folder.appendingPathComponent("catalogue.json")) else {
            preconditionFailure("fixtures/showcase is not in this build")
        }
        do {
            return try JSONDecoder().decode(Catalogue.self, from: data)
        } catch {
            preconditionFailure("fixtures/showcase/catalogue.json: \(error)")
        }
    }()

    static func picture(_ name: String) -> Data? {
        folder.flatMap { try? Data(contentsOf: $0.appendingPathComponent("art").appendingPathComponent(name)) }
    }

    /// A text in the app's language, else in English.
    private static func text(_ texts: [String: String]) -> String {
        let language = String((Bundle.main.preferredLocalizations.first ?? "en").prefix(2))
        return texts[language] ?? texts["en"] ?? ""
    }

    /// The film of the movie screenshot first: the fixture lists its other versions (4K, Dolby Vision…). Those the
    /// catalogue lists for Android are left out, each film being here once.
    static let movies: [UITestFixture.FixtureMovie] = {
        var posters = Set<String>()
        let films = catalogue.movies.filter { posters.insert($0.poster).inserted }
        return (films.filter { $0.title == "Sintel" } + films.filter { $0.title != "Sintel" }).map { film in
            UITestFixture.FixtureMovie(
                title: film.title, year: film.year, category: category(film.genre), genre: film.genre, rating: film.rating,
                minutes: film.minutes ?? 90, director: film.director ?? "", cast: film.cast ?? "", plot: text(film.plot), hue: 0,
                pictures: Pictures(poster: film.poster, backdrop: film.backdrop)
            )
        }
    }()

    static let series: [UITestFixture.FixtureSeries] = catalogue.series.map { show in
        let seasons = show.seasons ?? []
        let episodes = seasons.flatMap(\.episodes).map { Pictures.Episode(still: $0.still, plot: text($0.plot), minutes: $0.minutes) }
        return UITestFixture.FixtureSeries(
            title: show.title, year: show.year, category: category(show.genre), genre: show.genre, rating: show.rating,
            cast: show.cast ?? "", plot: text(show.plot), hue: 0, seasons: seasons.map { $0.episodes.map(\.title) },
            pictures: Pictures(poster: show.poster, backdrop: show.backdrop, episodes: episodes)
        )
    }

    private static func category(_ genre: String) -> String {
        genre.components(separatedBy: ",").first ?? genre
    }
}
#endif
