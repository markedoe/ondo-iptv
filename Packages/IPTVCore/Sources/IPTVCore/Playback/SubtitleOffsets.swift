import Foundation

/// By how much the subtitles of a film's or an episode's version were moved in the player (docs/TRACKS.md): seconds,
/// positive when they show later. `file` is the subtitle file it was set for, nil for the stream's own subtitles: each
/// has its own timing.
public struct SubtitleOffset: Codable, Hashable, Sendable {
    public var key: String
    public var file: String?
    public var seconds: Double
    /// When it was last set (epoch milliseconds).
    public var at: Int64

    public init(key: String, file: String? = nil, seconds: Double, at: Int64 = 0) {
        self.key = key
        self.file = file
        self.seconds = seconds
        self.at = at
    }

    enum CodingKeys: String, CodingKey { case key, file, seconds, at }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        key = try c.decode(String.self, forKey: .key)
        seconds = try c.decode(Double.self, forKey: .seconds)
        file = try? c.decodeIfPresent(String.self, forKey: .file)
        at = (try? c.decodeIfPresent(Int64.self, forKey: .at)) ?? 0
    }
}

/// The subtitle offsets kept per version of a film or an episode.
public enum SubtitleOffsets {
    /// Offsets remembered at most per profile, the latest first.
    public static let maxOffsets = 500
    /// The smallest change, in seconds.
    public static let step = 0.1
    /// The furthest subtitles can be moved.
    public static let range: ClosedRange<Double> = -60...60

    /// `seconds` on a whole number of steps within `range`; 0 for what is not a number.
    public static func rounded(_ seconds: Double, in range: ClosedRange<Double> = SubtitleOffsets.range) -> Double {
        guard seconds.isFinite else { return 0 }
        return (min(max(seconds, range.lowerBound), range.upperBound) * 10).rounded() / 10
    }

    /// The offset kept for a version (`key`) and a subtitle file, or its own subtitles (`file` nil): 0 when none is.
    public static func remembered(_ offsets: [SubtitleOffset], key: String, file: String?) -> Double {
        rounded(offsets.first { $0.key == key && $0.file == file }?.seconds ?? 0)
    }

    /// `offsets` with the one just set; back in sync, nothing is kept.
    public static func remember(_ offsets: [SubtitleOffset], key: String, file: String?, seconds: Double, at: Int64) -> [SubtitleOffset] {
        let others = offsets.filter { $0.key != key || $0.file != file }
        let seconds = rounded(seconds)
        guard seconds != 0 else { return others }
        return Array(([SubtitleOffset(key: key, file: file, seconds: seconds, at: at)] + others).prefix(maxOffsets))
    }
}
