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
/// the codes of the languages that have no chip (`CategoryTags`, `PlotLanguage`). The same as Android's.
public enum VersionLanguages {
    /// Sound in the viewer's language, or several sounds of which none is named.
    public static let spoken = 0
    /// Subtitles in the viewer's subtitle language.
    public static let subtitled = 1
    /// Subtitles in the viewer's sound language.
    public static let readable = 2
    /// Nothing says its language, or it has several sounds and another language is named.
    public static let unknown = 3
    /// The original language, or subtitles in another or an unknown one.
    public static let original = 4
    /// Another sound, in the language of the viewer's subtitles.
    public static let familiar = 5
    /// Sound in another language.
    public static let foreign = 6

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

    /// The rank of a version, the best first. `name` and `category`: the chip tags of each alone; `both`: of the two
    /// together; `codes` and `categoryCode`: the languages of the codes its name and its category start or end with.
    static func rank(
        name: [VersionTag], category: [VersionTag], both: [VersionTag],
        codes: [String], categoryCode: String?, specs: StreamSpecs?, viewer: ViewerLanguage
    ) -> Int {
        let french = both.contains(.vostfr)
        let hasSubtitles = french || both.contains(.vost)
        let categoryCodes = [categoryCode].compactMap { $0 }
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
        var heardIn = name.filter { both.contains($0) }.compactMap { ofTag[$0] } + sounds(of: codes)
        if heardIn.isEmpty { heardIn = category.filter { both.contains($0) }.compactMap { ofTag[$0] } + sounds(of: categoryCodes) }
        func read(_ languages: Set<String>) -> Int? {
            if let wanted = viewer.subtitles, languages.contains(wanted) { return subtitled }
            return languages.contains(viewer.audio) ? readable : nil
        }
        func heard(_ languages: [String]) -> Int {
            if let wanted = viewer.subtitles, languages.contains(wanted) { return familiar }
            return foreign
        }
        let several = both.contains(.multi)
        let measured = specs?.audioLanguages ?? []
        if measured.contains(viewer.audio) { return spoken }
        if !measured.isEmpty, !measured.contains(undetermined) {
            return read(subtitles.union(specs?.subtitleLanguages ?? [])) ?? heard(measured)
        }
        if heardIn.contains(viewer.audio) || (several && heardIn.isEmpty) { return spoken }
        if let rank = read(subtitles) { return rank }
        if several { return unknown }
        if !heardIn.isEmpty { return heard(heardIn) }
        return hasSubtitles || both.contains(.vo) ? original : unknown
    }
}
