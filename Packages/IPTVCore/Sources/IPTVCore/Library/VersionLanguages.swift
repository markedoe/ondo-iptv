import Foundation

/// The languages of a viewer, as codes ("fr"): of the sound, and of the subtitles wanted when it has none (nil: off).
public struct ViewerLanguage: Hashable, Sendable {
    public var audio: String
    public var subtitles: String?

    public init(audio: String, subtitles: String? = nil) {
        self.audio = audio
        self.subtitles = subtitles
    }

    /// Part by part: what the viewer chose for the title (`memory`), else the profile's `defaults` (Settings, Player), else,
    /// for the sound, the `app`'s language ("Automatic"). Nil without any sound language.
    public init?(defaults: TrackDefaults?, app: String?, memory: TitleTracks? = nil) {
        guard let audio = TrackMemory.language(memory?.audio?.language) ?? TrackMemory.language(defaults?.audio) ?? TrackMemory.language(app)
        else { return nil }
        self.init(audio: audio, subtitles: TrackMemory.subtitleLanguages(memory: memory, defaults: defaults).first)
    }
}

/// How well a viewer understands a version (docs/VERSIONS.md, "The version shown first"): what the player measured of its
/// tracks, else the tags of its name, else those of its category. The tags are the chips' (`FilmVersions.labelTags`), with
/// the codes of the languages that have no chip (`CategoryTags`, `languages(ofCode:)`). The same as Android's.
public enum VersionLanguages {
    /// Sound in the viewer's language.
    public static let spoken = 0
    /// Several sounds of which none is named: most likely the viewer's among them.
    public static let several = 1
    /// Subtitles in the viewer's subtitle language.
    public static let subtitled = 2
    /// Subtitles in the viewer's sound language, another subtitle language being set.
    public static let readable = 3
    /// Nothing says its language, or it has several sounds and another language is named.
    public static let unknown = 4
    /// Subtitles in the viewer's sound language, with subtitles off: a sound known not to be the viewer's.
    public static let unwanted = 5
    /// The original language, or subtitles in another or an unknown one.
    public static let original = 6
    /// Another sound, in the language of the viewer's subtitles.
    public static let familiar = 7
    /// Sound in another language.
    public static let foreign = 8

    /// Whether a version of this rank is described in the viewer's language: its sound, or its subtitles.
    static func isReadable(_ rank: Int) -> Bool { rank != unknown && rank <= unwanted }

    /// The language of a version's sound named by each tag.
    static let ofTag: [VersionTag: String] = [
        .vf: "fr", .vff: "fr", .vfq: "fr", .vfi: "fr", .english: "en", .spanish: "es", .german: "de", .italian: "it",
        .portuguese: "pt", .arabic: "ar",
    ]

    /// A track whose language its stream does not say, in `StreamSpecs.audioLanguages`.
    public static let undetermined = "und"

    /// The languages of a stream's tracks as `StreamSpecs` keeps them: each once, `undetermined` for the others; nil for
    /// no track.
    public static func measured(_ tracks: [String?]) -> [String]? {
        tracks.isEmpty ? nil : Set(tracks.map { TrackMemory.language($0) ?? undetermined }).sorted()
    }

    /// The codes providers start or end a name or a category with, by language: an ISO code of the language, or of a country
    /// that speaks it. Its own table, not `PlotLanguage`'s, which decides what hiding a tag hides. Left out: countries of
    /// several languages (BE, CH, CA) and codes that are also names (BEN, DAN, MAR). The same as Android's.
    private static let codes = """
    fr|FR FRA FRE VF VFF VFQ QC
    en|EN ENG UK US USA GB AU NZ IE
    es|ES ESP SPA LAT LATINO LATAM MX CAST
    pt|PT POR BR PTBR PT-BR
    de|DE GER DEU AT
    it|IT ITA
    nl|NL NLD DUT
    ar|AR ARA ARAB KSA EG
    hi|HI IN HIN
    zh|ZH CN CHI CHN TW HK
    ja|JA JP JPN JAP
    ko|KO KR KOR
    ru|RU RUS
    tr|TR TUR
    pl|PL POL
    sv|SV SE SWE
    no|NO NOR
    da|DA DK DNK
    fi|FI FIN
    el|EL GR GRE GRC
    ro|RO ROM ROU RUM
    hu|HU HUN
    cs|CS CZ CZE
    sk|SK SVK
    sl|SL SI SLO
    uk|UA UKR
    bg|BG BUL
    hr|HR HRV CRO
    sr|SR RS SRB
    bs|BS BA BIH
    mk|MK MKD
    sq|SQ AL ALB
    he|HE IL HEB ISR
    fa|FA IR IRN PER
    ku|KU KUR KRD
    th|TH THA
    vi|VI VN VIE
    id|ID IDN
    ms|MS MY
    tl|TL PH
    ur|UR PK URD
    bn|BN BD
    ta|TA TAM
    te|TE TEL
    lt|LT LTU
    lv|LV LVA
    et|ET EE EST
    is|IS ISL
    hy|HY ARM
    ka|KA GEO
    az|AZ AZE
    """

    private static let languagesOfCode: [String: [String]] = {
        var table: [String: [String]] = [:]
        for line in codes.split(separator: "\n") {
            let parts = line.split(separator: "|")
            guard parts.count == 2 else { continue }
            for code in parts[1].split(separator: " ") { table[String(code)] = [String(parts[0])] }
        }
        // Several languages: the countries of former Yugoslavia.
        for code in ["EX-YU", "EXYU", "YU"] { table[code] = ["sr", "hr", "bs"] }
        return table
    }()

    /// The languages a provider's code names ("RU": "ru", "EX-YU": three), none for a label ("VIP").
    public static func languages(ofCode code: String) -> [String] { languagesOfCode[code] ?? [] }

    /// The rank of a version, the best first. `name` and `category`: the chip tags of each alone; `codes` and
    /// `categoryCodes`: the languages of the codes its name and its category start or end with.
    static func rank(
        name: [VersionTag], category: [VersionTag], codes: [String], categoryCodes: [String],
        specs: StreamSpecs?, viewer: ViewerLanguage
    ) -> Int {
        // A category of several kinds ("VF & VOSTFR") says nothing of the subtitles of a version whose name gives its language.
        let said = !codes.isEmpty || name.contains { $0 != .multi && ($0.aspect == .language || $0.aspect == .subtitles) }
        let subtitleTags = said ? name : name + category
        let french = subtitleTags.contains(.vostfr)
        let hasSubtitles = french || subtitleTags.contains(.vost)
        var subtitles = Set<String>()
        if french {
            subtitles.insert("fr")
        } else if hasSubtitles {
            // "NL - Sandstorm VOST": the code is the subtitles' language.
            subtitles.formUnion(codes.isEmpty ? categoryCodes : codes)
        }
        // "FR - Sandstorm VOSTFR" has no French sound; "EN - Sandstorm VOSTFR" has an English one. Without a code its sound
        // is unknown: it counts by its subtitles alone.
        func sounds(of codes: [String]) -> [String] {
            if french { return codes.filter { $0 != "fr" } }
            return hasSubtitles ? [] : codes
        }
        // What the name says of its sound goes before its category: "EN - Sandstorm" filed in "FR | Drama".
        var heardIn = name.compactMap { ofTag[$0] } + sounds(of: codes)
        if heardIn.isEmpty {
            heardIn = category.filter { !(hasSubtitles && $0 == .vf) }.compactMap { ofTag[$0] } + sounds(of: categoryCodes)
        }
        func read(_ languages: Set<String>) -> Int? {
            if let wanted = viewer.subtitles, languages.contains(wanted) { return subtitled }
            guard languages.contains(viewer.audio) else { return nil }
            return viewer.subtitles == nil ? unwanted : readable
        }
        func heard(_ languages: [String]) -> Int {
            if let wanted = viewer.subtitles, languages.contains(wanted) { return familiar }
            return foreign
        }
        let hasSeveral = name.contains(.multi) || category.contains(.multi)
        let measured = specs?.audioLanguages ?? []
        if measured.contains(viewer.audio) { return spoken }
        if !measured.isEmpty, !measured.contains(undetermined) {
            return read(subtitles.union(specs?.subtitleLanguages ?? [])) ?? heard(measured)
        }
        if heardIn.contains(viewer.audio) { return spoken }
        // Several sounds, none named; French subtitles beside them point to the French viewer's.
        if hasSeveral && heardIn.isEmpty { return subtitles.contains(viewer.audio) ? spoken : several }
        let rank = read(subtitles)
        if hasSeveral { return min(rank ?? unknown, unknown) }
        if let rank { return rank }
        if !heardIn.isEmpty { return heard(heardIn) }
        return hasSubtitles || name.contains(.vo) || category.contains(.vo) ? original : unknown
    }
}
