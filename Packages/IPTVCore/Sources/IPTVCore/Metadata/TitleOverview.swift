import Foundation

// What a title is about: TMDb's overview in the viewer's language, kept with what TMDb said of it. The same rules as on
// Android (`TitleOverview.kt`).

/// The language TMDb is asked in for a viewer's: the app speaks Brazilian Portuguese and Simplified Chinese ("pt-BR",
/// "zh-CN"); a script ("zh-Hans-CN") is not TMDb's to know, nor most countries of a language ("fr-CH").
public enum TMDbLanguage {
    /// The countries TMDb has texts of its own for, by language; the first one stands for the others.
    private static let regions: [String: [String]] = [
        "en": ["US", "AU", "CA", "GB", "IE", "NZ"],
        "fr": ["FR", "CA"],
        "es": ["ES", "MX"],
        "pt": ["BR"],
        "zh": ["CN"],
        "ar": ["SA", "AE"],
        "hi": ["IN"],
    ]

    /// "fr-FR" for "fr", "fr-FR" or "fr-CH"; "pt-BR" for "pt-PT"; "zh-CN" for "zh-Hans-FR"; "de-DE" as it is.
    public static func of(_ tag: String) -> String {
        let parts = tag.split { $0 == "-" || $0 == "_" }.map(String.init)
        guard let language = parts.first?.lowercased(), (2...3).contains(language.count), language != "und" else { return "en-US" }
        // After the language: a script of four letters, then the country, two letters (or a part of the world, three digits).
        let region = parts.dropFirst().first { $0.count == 2 }?.uppercased()
        guard let known = regions[language] else { return region.map { language + "-" + $0 } ?? language }
        if let region, known.contains(region) { return language + "-" + region }
        // Spanish outside Spain is Latin America's, which TMDb has as Mexico's.
        if language == "es", parts.count > 1 { return "es-MX" }
        return language + "-" + known[0]
    }
}

/// What TMDb says a movie or a series is about, for a viewer reading `language` (`TMDbLanguage`): its `text` in that
/// language; or, `isEnglish`, TMDb's English one because it has none in it; or empty, it has neither. Kept as asked, so
/// that a title without one is not asked again.
public struct TitleOverview: Hashable, Sendable {
    public var language: String
    public var text: String
    public var isEnglish: Bool

    public init(language: String, text: String, isEnglish: Bool = false) {
        self.language = language
        self.text = text
        self.isEnglish = isEnglish
    }

    /// The text to keep among TMDb's `translations` of a title ("fr-FR", its text): the viewer's own, else the same
    /// language's from another country (not Traditional Chinese for Simplified), else the English one.
    public init(language: String, translations: [(language: String, text: String)]) {
        func spoken(_ tag: String) -> String { String(tag.prefix { $0 != "-" }) }
        let written = translations.compactMap { entry -> (language: String, text: String)? in
            let text = entry.text.trimmingCharacters(in: .whitespacesAndNewlines)
            return text.isEmpty ? nil : (language: entry.language, text: text)
        }
        let own = written.first { $0.language == language }
            ?? written.first { spoken($0.language) == spoken(language) && !["zh-TW", "zh-HK"].contains($0.language) }
        if let own {
            self.init(language: language, text: own.text)
            return
        }
        let english = written.first { $0.language == "en-US" } ?? written.first { spoken($0.language) == "en" }
        self.init(language: language, text: english?.text ?? "", isEnglish: english != nil)
    }
}

/// What was kept of a title's overview, for the TMDb title it was matched to; `overview` nil: never asked.
public struct KeptOverview: Hashable, Sendable {
    public var tmdbID: Int?
    public var overview: TitleOverview?

    public init(tmdbID: Int?, overview: TitleOverview?) {
        self.tmdbID = tmdbID
        self.overview = overview
    }

    /// Of `kept` (by key), the overview of the title `keys` stand for (`MetadataKey.all`), asked for `language`; nil: none
    /// kept, or of another title of that name (the provider now gives another TMDb id).
    public static func overview(_ keys: [String], in kept: [String: KeptOverview], language: String) -> TitleOverview? {
        guard let key = keys.first(where: { kept[$0] != nil }), let found = kept[key], let overview = found.overview,
              overview.language == language else { return nil }
        // "movie:603": the id the provider gives.
        if let wanted = keys.first(where: { $0.filter { $0 == ":" }.count == 1 }), key != wanted,
           found.tmdbID != Int(wanted.drop { $0 != ":" }.dropFirst()) {
            return nil
        }
        return overview
    }
}

/// What a title is about, as a page shows it, and whose text it is.
public struct ShownPlot: Hashable, Sendable {
    /// Whose text it is, the one preferred last.
    public enum Source: Int, Sendable {
        case tmdbEnglish, provider, tmdb
    }

    public var text: String
    public var source: Source

    public init(text: String, source: Source) {
        self.text = text
        self.source = source
    }

    /// TMDb's text in the viewer's language, else the `provider`'s, else TMDb's English one; nil: none.
    public init?(provider: String?, tmdb: TitleOverview?) {
        let own = provider?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        if let tmdb, !tmdb.text.isEmpty, !tmdb.isEnglish {
            self.init(text: tmdb.text, source: .tmdb)
        } else if !own.isEmpty {
            self.init(text: own, source: .provider)
        } else if let tmdb, !tmdb.text.isEmpty {
            self.init(text: tmdb.text, source: .tmdbEnglish)
        } else {
            return nil
        }
    }
}

/// The text a page shows while it is open: it gives way to a better one (`ShownPlot.Source`) once at most, and only in
/// the moment after it showed (`changesFor`), never while it is being read. The better one shows the next time. A class:
/// a page's drawing tells it what it knows.
public final class SteadyPlot {
    /// How long a text that just showed may still give way: about what a page takes to open and TMDb to answer.
    public static let changesFor: TimeInterval = 2

    private let clock: () -> TimeInterval
    private var shown: ShownPlot?
    private var shownAt: TimeInterval = 0
    private var changed = false

    public init(clock: @escaping () -> TimeInterval = { Date().timeIntervalSinceReferenceDate }) {
        self.clock = clock
    }

    /// The text to show now that `plot` is the best one known.
    public func next(_ plot: ShownPlot?) -> String? {
        guard let plot else { return shown?.text }
        guard let current = shown else {
            shown = plot
            shownAt = clock()
            return plot.text
        }
        guard plot.source.rawValue > current.source.rawValue else { return current.text }
        if plot.text == current.text {
            // The same words: whoever they are from, nothing changes on screen.
            shown = plot
        } else if !changed, clock() - shownAt < Self.changesFor {
            shown = plot
            changed = true
        }
        return shown?.text
    }

    /// No longer on screen: the next text shown is the best one known then.
    public func reset() {
        shown = nil
        changed = false
    }
}
