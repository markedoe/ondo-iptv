import Foundation

/// Which recent releases (`RecentReleases`) Home's carousel shows today: another choice every day, the same all day for a
/// profile and a playlist, going by what the viewer really saw of it (`CarouselMemory`). The same rule, constants and
/// test vectors (`fixtures/carousel`) as the Android core (`CarouselRotation.kt`).
///
/// In order: the rated releases never seen yet, best first (`RecentReleases.score`); the rated ones seen before, in the
/// day's own draw (their score plus up to `Selections.spread`, drawn from the profile, the day and the title), those
/// seen the day before after the others; the releases with too few votes to be rated, never seen then seen, likewise.
/// When there are not enough of them, the titles at rest come back, the one seen longest ago first. A title rests for
/// `restDays` days once seen on `daysBeforeRest` days; a series with a new episode since is not at rest. A title rated
/// clearly badly (`isBad`) comes only when there is nothing else, and one in progress is left out. Movies and series
/// take turns, and two titles of the same main genre do not follow each other when another can come between.
public enum CarouselRotation {
    /// A page on screen this many seconds was seen.
    public static let seenSeconds = 2.0
    /// Seen on this many days, a title rests.
    public static let daysBeforeRest = 2
    /// The days a title rests, after the last one it was seen on.
    public static let restDays = 14
    /// Rated under this by at least `badVotes` voters: clearly bad (TMDb's average is about 6.5).
    public static let badAverage = 5.5
    public static let badVotes = 20

    public static func isBad(_ candidate: RecentReleases.Candidate) -> Bool {
        guard candidate.votes >= badVotes, let average = candidate.average else { return false }
        return average > 0 && average < badAverage
    }

    /// Whether a title in Continue Watching stays out of the carousel: always, but for a series whose latest episode came
    /// out (`released`) after the day it was last watched (`watched`).
    public static func leavesOutInProgress(series: Bool, released: Int?, watched: Int) -> Bool {
        guard series, let released else { return true }
        return released <= watched
    }

    /// The carousel of `today` (an epoch day), up to `size` titles. `profile` seeds the day's draw; `planned`: the
    /// identities of today's carousel as already chosen (`CarouselMemory.planned`), which keep their places while they may
    /// still show, others coming after them only when there is room. `lead`: the title already on screen as a day's
    /// carousel is first chosen, which stays first. Never a title released after `today` or outside its window, without
    /// artwork or of a `hidden` category.
    public static func pick(_ candidates: [RecentReleases.Candidate], today: Int, size: Int, profile: String = "",
                            memory: CarouselMemory = CarouselMemory(), planned: [String] = [], lead: String? = nil,
                            hidden: Set<String> = []) -> [RecentReleases.Candidate] {
        guard size > 0 else { return [] }
        let pool: [RecentReleases.Candidate] = RecentReleases.eligible(candidates, today: today, hidden: hidden)
        var byIdentity: [String: RecentReleases.Candidate] = [:]
        for candidate in pool { byIdentity[candidate.identity] = candidate }
        var taken = Set<String>()
        var kept: [RecentReleases.Candidate] = []
        let wanted: [String] = planned.isEmpty ? [lead].compactMap { $0 } : planned
        for identity in wanted where kept.count < size {
            guard let candidate = byIdentity[identity], taken.insert(identity).inserted else { continue }
            kept.append(candidate)
        }
        let room = size - kept.count
        guard room > 0 else { return kept }
        let others: [RecentReleases.Candidate] = pool.filter { !taken.contains($0.identity) && !$0.inProgress }
        var good: [RecentReleases.Candidate] = others.filter { !isBad($0) }
        // Nothing better: a badly rated title rather than no carousel.
        if good.isEmpty, kept.isEmpty { good = others }

        var seen: [String: CarouselMemory.Shown] = [:]
        for shown in memory.shown { seen[shown.id] = shown }
        let resting: [RecentReleases.Candidate] = good.filter { isResting($0, seen: seen[$0.identity], today: today) }
        let awake: [RecentReleases.Candidate] = good.filter { !isResting($0, seen: seen[$0.identity], today: today) }
        let inTurn = turns(ordered(awake, seen: seen, today: today, profile: profile), after: kept.last, apart: false)
        let fresh: [RecentReleases.Candidate] = Array(inTurn.prefix(room))
        var result = kept
        result += turns(fresh, after: result.last, apart: true)
        if fresh.count < room {
            let back = longestAgoFirst(RecentReleases.rank(resting, today: today), seen: seen)
            result += turns(Array(back.prefix(room - fresh.count)), after: result.last, apart: true)
        }
        return result
    }

    /// Whether `candidate`, last `seen` as told, is at rest on `today`.
    public static func isResting(_ candidate: RecentReleases.Candidate, seen: CarouselMemory.Shown?, today: Int) -> Bool {
        guard let seen, seen.days >= daysBeforeRest else { return false }
        return (0...restDays).contains(today - seen.last)
            && !hasNewEpisode(series: candidate.series, released: candidate.released, seen: seen)
    }

    static func hasNewEpisode(series: Bool, released: Int?, seen: CarouselMemory.Shown) -> Bool {
        guard series, let released, let before = seen.released else { return false }
        return released > before
    }

    /// `titles` by the last day they were seen on, their order kept within a day.
    private static func longestAgoFirst(_ titles: [RecentReleases.Candidate], seen: [String: CarouselMemory.Shown]) -> [RecentReleases.Candidate] {
        titles.enumerated().sorted { a, b in
            let x: Int = seen[a.element.identity]?.last ?? 0
            let y: Int = seen[b.element.identity]?.last ?? 0
            return x != y ? x < y : a.offset < b.offset
        }.map(\.element)
    }

    /// The titles not at rest, in the order they are chosen in.
    private static func ordered(_ awake: [RecentReleases.Candidate], seen: [String: CarouselMemory.Shown], today: Int,
                                profile: String) -> [RecentReleases.Candidate] {
        let rated: [RecentReleases.Candidate] = awake.filter { RecentReleases.score($0, today: today) != nil }
        let unrated: [RecentReleases.Candidate] = awake.filter { RecentReleases.score($0, today: today) == nil }
        let day = RecentReleases.dayString(today)
        var result: [RecentReleases.Candidate] = []
        for titles in [rated, unrated] {
            let new: [RecentReleases.Candidate] = titles.filter { seen[$0.identity] == nil }
            let known: [RecentReleases.Candidate] = titles.filter { seen[$0.identity] != nil }
            let keyed: [(title: RecentReleases.Candidate, score: Double)] = known.map { title in
                let rating: Double = RecentReleases.carouselRating(average: title.average, votes: title.votes) ?? WeightedRating.priorAverage
                let score: Double = rating + RecentReleases.freshness(age: today - (title.released ?? today), series: title.series)
                return (title, score + Selections.spread * Selections.draw("carousel:\(profile)|\(day)|\(title.identity)"))
            }
            let drawn: [RecentReleases.Candidate] = keyed.sorted { a, b in
                a.score != b.score ? a.score > b.score : a.title.identity.isBefore(b.title.identity)
            }.map(\.title)
            func wasYesterday(_ title: RecentReleases.Candidate) -> Bool {
                seen[title.identity].map { (0...1).contains(today - $0.last) } ?? false
            }
            result += RecentReleases.rank(new, today: today)
            result += drawn.filter { !wasYesterday($0) }
            result += drawn.filter { wasYesterday($0) }
        }
        return result
    }

    /// Movies and series in turn after `previous` (the kind of the first one first without it), each kind in its order,
    /// the rest of one kind at the end. `apart`: the next of its kind with another main genre than the title before goes
    /// first, when there is one.
    public static func turns(_ ordered: [RecentReleases.Candidate], after previous: RecentReleases.Candidate?,
                             apart: Bool) -> [RecentReleases.Candidate] {
        guard let first = ordered.first else { return [] }
        var series: [RecentReleases.Candidate] = ordered.filter(\.series)
        var movies: [RecentReleases.Candidate] = ordered.filter { !$0.series }
        var last = previous
        var wantsSeries: Bool = previous.map { !$0.series } ?? first.series
        var result: [RecentReleases.Candidate] = []
        result.reserveCapacity(ordered.count)
        while !series.isEmpty || !movies.isEmpty {
            let fromSeries: Bool = wantsSeries ? !series.isEmpty : movies.isEmpty
            let queue: [RecentReleases.Candidate] = fromSeries ? series : movies
            var index = 0
            if apart, let genre = last?.genre { index = queue.firstIndex { $0.genre != genre } ?? 0 }
            let next: RecentReleases.Candidate = fromSeries ? series.remove(at: index) : movies.remove(at: index)
            result.append(next)
            last = next
            wantsSeries = !next.series
        }
        return result
    }
}

/// What a profile saw of Home's carousel, on this device only and never synced: the titles seen (`shown`, by
/// `RecentReleases.identity`), at most `limit` and none longer than a release stays in the carousel, and the carousel
/// chosen today for each playlist (`plans`).
public struct CarouselMemory: Codable, Hashable, Sendable {
    /// A title seen: the last day (`last`, an epoch day), on how many days since it last rested, and its release then.
    public struct Shown: Codable, Hashable, Sendable {
        public var id: String
        public var last: Int
        public var days: Int
        public var released: Int?

        public init(id: String, last: Int, days: Int = 1, released: Int? = nil) {
            self.id = id
            self.last = last
            self.days = days
            self.released = released
        }
    }

    /// The carousel of a playlist chosen on `day`: its titles in their order.
    public struct Plan: Codable, Hashable, Sendable {
        public var playlist: String
        public var day: Int
        public var ids: [String]

        public init(playlist: String, day: Int, ids: [String]) {
            self.playlist = playlist
            self.day = day
            self.ids = ids
        }
    }

    /// The titles remembered at most: those seen longest ago go first.
    public static let limit = 500
    /// The titles of a day's carousel remembered at most, those that left it meanwhile included.
    public static let planLimit = 60

    public var shown: [Shown]
    public var plans: [Plan]

    public init(shown: [Shown] = [], plans: [Plan] = []) {
        self.shown = shown
        self.plans = plans
    }

    /// The carousel chosen on `today` for `playlist`; empty: none yet.
    public func planned(playlist: String, today: Int) -> [String] {
        plans.first { $0.playlist == playlist && $0.day == today }?.ids ?? []
    }

    /// `picked` shown as `playlist`'s carousel on `today`: the titles chosen before keep their places, those that no
    /// longer show too (one marked unwatched again comes back to its own). The other days' plans go.
    public func planning(playlist: String, today: Int, picked: [String]) -> CarouselMemory {
        let before = planned(playlist: playlist, today: today)
        var known = Set<String>()
        let ids: [String] = Array((before + picked).filter { known.insert($0).inserted }.prefix(Self.planLimit))
        guard ids != before, !ids.isEmpty else { return self }
        var result = self
        result.plans = plans.filter { $0.day == today && $0.playlist != playlist } + [Plan(playlist: playlist, day: today, ids: ids)]
        return result
    }

    /// The title `id`, released on `released`, seen on `today`; the same memory when it already was today.
    public func seeing(_ id: String, released: Int?, series: Bool, today: Int) -> CarouselMemory {
        let before = shown.first { $0.id == id }
        var days = 1
        if let before {
            guard before.last != today else { return self }
            // Counted anew once it rested, or for a new episode.
            let rested = before.days >= CarouselRotation.daysBeforeRest && today - before.last > CarouselRotation.restDays
            if !rested, !CarouselRotation.hasNewEpisode(series: series, released: released, seen: before) { days = before.days + 1 }
        }
        let now = Shown(id: id, last: today, days: days, released: released ?? before?.released)
        let kept: [Shown] = [now] + shown.filter { $0.id != id && today - $0.last < RecentReleases.widest }
        let latestFirst: [Shown] = kept.enumerated().sorted { a, b in
            a.element.last != b.element.last ? a.element.last > b.element.last : a.offset < b.offset
        }.map(\.element)
        var result = self
        result.shown = Array(latestFirst.prefix(Self.limit))
        return result
    }
}
