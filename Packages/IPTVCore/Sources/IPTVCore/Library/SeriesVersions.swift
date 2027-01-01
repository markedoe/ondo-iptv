import Foundation

/// One chip of a series' page (`SeriesVersions.choices`): versions that read the same (the same chip tags and the same
/// name once normalised: a panel filing one series under two categories) are one choice, which shows `preferred`'s
/// seasons.
public struct SeriesVersionChoice: Hashable, Sendable {
    /// What its chip says.
    public var label: String
    /// Its versions, in catalogue order.
    public var members: [Series]
    /// The member whose seasons it shows: the one in progress, else the one chosen last, else the first.
    public var preferred: Series

    public init(label: String, members: [Series], preferred: Series) {
        self.label = label
        self.members = members
        self.preferred = preferred
    }

    /// Its first member's id: the same whichever member it shows (the chip's key and focus).
    public var id: String { members.first?.id ?? preferred.id }

    public func contains(_ id: String) -> Bool { members.contains { $0.id == id } }
}

/// The same series' versions in one playlist (MULTI VFF, VOSTFR, 4K Dolby Vision…), grouped so that lists show each
/// series once and its page offers the versions. The rules of `FilmVersions` (the provider's TMDb id when its list gives
/// one; else the title without the provider's tags and the same year, no year of tolerance), run over stand-ins of the
/// series that never leave this type, with one more for series (`FilmVersions.of`'s `undated`): a series listed without a
/// year joins its title's group when the title has exactly one. A derivation of the catalogue, built once per load; favourites, history
/// and progress stay per series id. The same rules and tests as Android's `SeriesVersions`; docs/VERSIONS.md.
public struct SeriesVersions: Sendable {
    private let series: [Series]
    /// The grouping of `series`' stand-ins; each stand-in's `xtreamStreamID` is its row in `series`.
    private let films: FilmVersions

    private init(series: [Series], films: FilmVersions) {
        self.series = series
        self.films = films
    }

    /// Whether versions are grouped at all ("Group versions" on, a catalogue with series).
    public var isGrouped: Bool { films.isGrouped }

    public var groupCount: Int { films.groupCount }

    private func back(_ standIn: Movie) -> Series { series[standIn.xtreamStreamID!] }

    /// The group of a series (by its id), or nil when the catalogue does not list it (or nothing is grouped).
    public func group(of id: String) -> Int? { films.group(of: id) }

    public func group(of show: Series) -> Int? { films.group(of: show.id) }

    /// The series of a group, in catalogue order.
    public func versions(group: Int) -> [Series] { films.versions(group: group).map(back) }

    /// The versions of `show`, `show` among them, in catalogue order; `show` alone when it has none.
    public func versions(of show: Series) -> [Series] {
        guard let group = group(of: show) else { return [show] }
        // A series built from a saved entry (not the catalogue's value) stands for its own row.
        return versions(group: group).map { $0.id == show.id ? show : $0 }
    }

    /// Whether `show` has another version.
    public func hasVersions(_ show: Series) -> Bool {
        guard let group = group(of: show) else { return false }
        return films.versions(group: group).count > 1
    }

    /// `list` with each series once: the first of its versions in `list` stands for it (a category's list keeps the
    /// first of that category). Unchanged when nothing is grouped.
    public func distinct(_ list: [Series]) -> [Series] {
        guard isGrouped, list.count > 1 else { return list }
        var seen = Set<Int>()
        let result = list.filter { show in
            guard let group = group(of: show) else { return true }
            return seen.insert(group).inserted
        }
        return result.count == list.count ? list : result
    }

    /// `ids` with the other versions of their series: a series is watched, or in My List, when one of its versions is.
    public func expand(_ ids: Set<String>) -> Set<String> { films.expand(ids) }

    /// Each series alone: "Group versions" off, exactly as before.
    public static func none(_ series: [Series] = []) -> SeriesVersions {
        SeriesVersions(series: series, films: .none(standIns(series)))
    }

    /// What no stand-in plays: it is never shown, played or kept.
    private static let nowhere = URL(string: "about:blank")!

    /// A film of `FilmVersions` for each series, its row in `list` as `xtreamStreamID`: the grouping reads its id, name,
    /// category and year.
    private static func standIns(_ list: [Series]) -> [Movie] {
        list.enumerated().map { index, show in
            Movie(id: show.id, name: show.name, categoryID: show.categoryID, streamURL: nowhere, year: show.year, xtreamStreamID: index, tmdbID: show.tmdbID)
        }
    }

    /// How many catalogues' series were grouped (a call counter for the timing tests: once per catalogue).
    static let groupings = CallCount()

    /// A series' year: its own, or the one its name ends with ("Harbour Lights 2024").
    private static func yearOf(_ show: Series) -> Int? { FilmVersions.keyAndYear(show.name, year: show.year).year }

    /// The versions of `series` (one playlist's). `grouped` false ("Group versions" off): each series alone, the
    /// catalogue exactly as it is.
    public static func of(_ series: [Series], grouped: Bool = true) -> SeriesVersions {
        guard grouped, !series.isEmpty else { return none(series) }
        groupings.add()
        return SeriesVersions(series: series, films: .of(standIns(series), undated: true))
    }

    /// A series' chips, as a film's (`FilmVersions.choices`): what sets each version apart in `words` ("4K Dolby Vision",
    /// "Original, French subtitles"), read from its name and its category's (`categoryName`: the series categories'
    /// names). Versions that read the same are one chip, which shows its member in progress (`inProgress`, most recent
    /// first), else the one chosen last (`chosen`), else its first. Versions of different years are never one chip, and
    /// when the chips' years differ (a series listed without a year next to one with a year) each chip with a year says
    /// it ("Standard · 2024"), so that every version stays reachable. Empty without versions.
    public static func choices(
        _ versions: [Series],
        categoryName: (String) -> String?,
        words: VersionWords = VersionWords(),
        inProgress: [String] = [],
        chosen: [String] = []
    ) -> [SeriesVersionChoice] {
        guard !versions.isEmpty else { return [] }
        var split: [(label: String, year: Int?, members: [Series])] = []
        for choice in FilmVersions.choices(standIns(versions), categoryName: categoryName, words: words, inProgress: inProgress, chosen: chosen) {
            var years: [Int?] = []
            var byYear: [Int?: [Series]] = [:]
            for member in choice.members.map({ versions[$0.xtreamStreamID!] }) {
                let year = yearOf(member)
                if byYear[year] == nil { years.append(year) }
                byYear[year, default: []].append(member)
            }
            for year in years { split.append((choice.label, year, byYear[year] ?? [])) }
        }
        let dated = Set(split.map(\.year)).count > 1
        return split.map { chip in
            let label = dated ? chip.year.map { "\(chip.label) · \($0)" } ?? chip.label : chip.label
            return SeriesVersionChoice(label: label, members: chip.members, preferred: preferred(chip.members, inProgress: inProgress, chosen: chosen))
        }
    }

    /// `FilmVersions.languageKeys` of a series' `versions`.
    public static func languageKeys(_ versions: [Series], categoryName: (String) -> String?) -> [String] {
        FilmVersions.languageKeys(standIns(versions), categoryName: categoryName)
    }

    /// The member a chip shows: the one in progress, else the one chosen last, else the first.
    private static func preferred(_ members: [Series], inProgress: [String], chosen: [String]) -> Series {
        for id in inProgress { if let member = members.first(where: { $0.id == id }) { return member } }
        for id in chosen { if let member = members.first(where: { $0.id == id }) { return member } }
        return members[0]
    }

    /// The version a series' card opens and its page selects first, as a film's (`FilmVersions.defaultChoice`): the one
    /// in progress (`inProgress`); else the one the viewer chose last (`chosen`, most recent first); else, of those the
    /// `viewer` understands best, the one that suits the screen best (its name's tags: a 4K version on a 4K screen); else
    /// the first.
    public static func defaultVersion(
        _ versions: [Series],
        inProgress: String?,
        chosen: [String],
        support: PictureSupport,
        categoryName: (String) -> String?,
        viewer: ViewerLanguage? = nil
    ) -> Series? {
        guard let standIn = FilmVersions.defaultChoice(
            standIns(versions), inProgress: inProgress, chosen: chosen, support: support, categoryName: categoryName, viewer: viewer
        )?.movie else { return nil }
        return versions[standIn.xtreamStreamID!]
    }
}
