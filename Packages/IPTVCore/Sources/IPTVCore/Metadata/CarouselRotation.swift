import Foundation

/// Which recent releases (`RecentReleases`) Home's carousel shows today: another choice every day, the same all day for a
/// profile and a playlist, going by what it showed and what the viewer really saw of it (`CarouselMemory`). The same rule,
/// constants and test vectors (`fixtures/carousel`) as the Android core (`CarouselRotation.kt`).
///
/// In order (`tiers`): the releases the carousel never listed, or a series with an episode out since; those it listed
/// without their page being seen; those seen; those at rest, the one seen longest ago first; and the titles of the last
/// carousel, the first `first` of them at the very end. So each day opens on other titles than the day before, whether
/// the viewer looks at one page or at all of them. Within each, the day's own draw: a title's score
/// (`RecentReleases.score`, an average rating for one with too few votes) plus up to `newSpread`, or `Selections.spread`
/// once listed, drawn from the profile, the day and the title. A title rests for `restDays` days once seen on
/// `daysBeforeRest` days, unless a new episode came out since. A title rated clearly badly (`isBad`) comes only when there
/// is nothing else, and one in progress is left out. Movies and series take turns within each, and two titles of the same
/// main genre do not follow each other when another can come between.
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
    /// The draw's share among the titles never listed: less than for the others, so that a well rated release comes early.
    public static let newSpread = 1.0
    /// The first titles of a carousel: the ones most viewers see. They come back last the next day.
    public static let first = 3
    /// The last known day counts while it is at most this long after the catalogue's download: later, it was a wrong clock's.
    public static let knownDays = 30

    /// The day the carousel goes by: `today`, the device's date, unless its clock cannot be right (a device may start before
    /// it has the time from the network): never earlier than the catalogue's download (`fetched`) nor than the last day of
    /// a carousel (`known`), but for one a wrong clock left in the future. Epoch days.
    public static func day(today: Int, fetched: Int?, known: Int?) -> Int {
        guard let fetched, today != fetched else { return today }
        if let known, known <= today, fetched - today > knownDays { return today }
        var day = max(today, fetched)
        if let known, known - fetched <= knownDays { day = max(day, known) }
        return day
    }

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
    /// carousel is first chosen (back from the player on another day), which stays first. Never a title released after
    /// `today` or outside its window, without artwork or of a `hidden` category.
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
        guard kept.count < size else { return kept }
        let others: [RecentReleases.Candidate] = pool.filter { !taken.contains($0.identity) && !$0.inProgress }
        var good: [RecentReleases.Candidate] = others.filter { !isBad($0) }
        // Nothing better: a badly rated title rather than no carousel.
        if good.isEmpty, kept.isEmpty { good = others }

        var seen: [String: CarouselMemory.Shown] = [:]
        for shown in memory.shown { seen[shown.id] = shown }
        var result = kept
        for tier in tiers(good, seen: seen, today: today, profile: profile) {
            let room = size - result.count
            if room == 0 { break }
            let chosen: [RecentReleases.Candidate] = Array(turns(tier, after: result.last, apart: false).prefix(room))
            result += turns(chosen, after: result.last, apart: true)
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

    /// The step a title comes in, last `seen` as told, `last` being the day of the last carousel.
    private static func step(_ title: RecentReleases.Candidate, seen: CarouselMemory.Shown?, last: Int, today: Int) -> Int {
        guard let seen else { return 0 }
        if seen.listed > 0, seen.listed >= last {
            if seen.place >= first { return 4 }
            return seen.place > 0 ? 5 : 6
        }
        if hasNewEpisode(series: title.series, released: title.released, seen: seen) { return 0 }
        if seen.days == 0 { return 1 }
        return isResting(title, seen: seen, today: today) ? 3 : 2
    }

    /// `titles` in the order they are chosen in, those of one step together.
    private static func tiers(_ titles: [RecentReleases.Candidate], seen: [String: CarouselMemory.Shown], today: Int,
                              profile: String) -> [[RecentReleases.Candidate]] {
        var last = 0
        for shown in seen.values where shown.listed < today { last = max(last, shown.listed) }
        var steps = [[RecentReleases.Candidate]](repeating: [], count: 7)
        for title in titles { steps[step(title, seen: seen[title.identity], last: last, today: today)].append(title) }
        let seed = "carousel:\(profile)|\(RecentReleases.dayString(today))|"
        for index in steps.indices {
            switch index {
            case 0:
                steps[index] = drawn(steps[index], spread: newSpread, seed: seed, today: today)
            case 3:
                steps[index] = sorted(RecentReleases.rank(steps[index], today: today)) { seen[$0.identity]?.last ?? 0 }
            case 4:
                // Of the last carousel, those not looked at first.
                steps[index] = sorted(drawn(steps[index], spread: Selections.spread, seed: seed, today: today)) {
                    (seen[$0.identity]?.days ?? 0) > 0 ? 1 : 0
                }
            default:
                steps[index] = drawn(steps[index], spread: Selections.spread, seed: seed, today: today)
            }
        }
        return steps
    }

    /// `titles` in the day's draw: their score plus up to `spread`.
    private static func drawn(_ titles: [RecentReleases.Candidate], spread: Double, seed: String, today: Int) -> [RecentReleases.Candidate] {
        let keyed: [(title: RecentReleases.Candidate, score: Double)] = titles.map { title in
            let rating: Double = RecentReleases.carouselRating(average: title.average, votes: title.votes) ?? WeightedRating.priorAverage
            let score: Double = rating + RecentReleases.freshness(age: today - (title.released ?? today), series: title.series)
            return (title, score + spread * Selections.draw(seed + title.identity))
        }
        return keyed.sorted { a, b in
            a.score != b.score ? a.score > b.score : a.title.identity.isBefore(b.title.identity)
        }.map(\.title)
    }

    /// `titles` by `key`, the smallest first, their order kept when it is the same.
    private static func sorted(_ titles: [RecentReleases.Candidate], by key: (RecentReleases.Candidate) -> Int) -> [RecentReleases.Candidate] {
        let keyed: [(offset: Int, key: Int, title: RecentReleases.Candidate)] = titles.enumerated().map { ($0.offset, key($0.element), $0.element) }
        return keyed.sorted { a, b in a.key != b.key ? a.key < b.key : a.offset < b.offset }.map(\.title)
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

/// What a profile saw of Home's carousel, on this device only and never synced: the titles it listed or that were seen
/// (`shown`, by `RecentReleases.identity`), at most `limit`, and the carousel chosen today for each playlist (`plans`).
public struct CarouselMemory: Codable, Hashable, Sendable {
    /// A title the carousel showed: the last day it was seen (`last`, an epoch day; 0: never), on how many days since it
    /// last rested, its release then, and the last day it was in the carousel (`listed`; 0: never) and where (`place`).
    public struct Shown: Codable, Hashable, Sendable {
        public var id: String
        public var last: Int
        public var days: Int
        public var released: Int?
        public var listed: Int
        public var place: Int

        public init(id: String, last: Int = 0, days: Int = 0, released: Int? = nil, listed: Int = 0, place: Int = 0) {
            self.id = id
            self.last = last
            self.days = days
            self.released = released
            self.listed = listed
            self.place = place
        }

        public var day: Int { max(last, listed) }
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

    /// The titles remembered at most: those shown longest ago go first.
    public static let limit = 500
    /// The titles of a day's carousel remembered at most, those that left it meanwhile included.
    public static let planLimit = 60

    public var shown: [Shown]
    public var plans: [Plan]

    public init(shown: [Shown] = [], plans: [Plan] = []) {
        self.shown = shown
        self.plans = plans
    }

    /// The last day of a carousel shown or seen; nil: none yet.
    public var lastDay: Int? {
        var day = 0
        for title in shown { day = max(day, title.day) }
        for plan in plans { day = max(day, plan.day) }
        return day > 0 ? day : nil
    }

    /// The carousel chosen on `today` for `playlist`; empty: none yet.
    public func planned(playlist: String, today: Int) -> [String] {
        plans.first { $0.playlist == playlist && $0.day == today }?.ids ?? []
    }

    /// `picked` shown as `playlist`'s carousel on `today`: the titles chosen before keep their places, those that no
    /// longer show too (one marked unwatched again comes back to its own). The other days' plans go. `episodes`: the
    /// release of the series' latest episodes, by identity.
    public func planning(playlist: String, today: Int, picked: [String], episodes: [String: Int] = [:]) -> CarouselMemory {
        let before = planned(playlist: playlist, today: today)
        var known = Set<String>()
        let ids: [String] = Array((before + picked).filter { known.insert($0).inserted }.prefix(Self.planLimit))
        guard ids != before, !ids.isEmpty else { return self }
        let trusted = until(today)
        var entries: [Shown] = trusted.shown
        var positions: [String: Int] = [:]
        for (index, entry) in entries.enumerated() { positions[entry.id] = index }
        for (place, id) in ids.enumerated() where place >= before.count {
            var entry: Shown = positions[id].map { entries[$0] } ?? Shown(id: id)
            if let released = episodes[id] {
                // Listed for a new episode: not seen yet.
                if CarouselRotation.hasNewEpisode(series: true, released: released, seen: entry) { entry.days = 0 }
                entry.released = released
            }
            entry.listed = today
            entry.place = place
            if let position = positions[id] {
                entries[position] = entry
            } else {
                positions[id] = entries.count
                entries.append(entry)
            }
        }
        let plan = Plan(playlist: playlist, day: today, ids: ids)
        return CarouselMemory(shown: Self.bounded(entries), plans: trusted.plans.filter { $0.day == today && $0.playlist != playlist } + [plan])
    }

    /// The title `id`, released on `released`, seen on `today`; the same memory when it already was that day or later.
    public func seeing(_ id: String, released: Int?, series: Bool, today: Int) -> CarouselMemory {
        let before = shown.first { $0.id == id } ?? Shown(id: id)
        guard before.last < today else { return self }
        // Counted anew once it rested, or for a new episode.
        let rested = before.days >= CarouselRotation.daysBeforeRest && today - before.last > CarouselRotation.restDays
        let again = rested || CarouselRotation.hasNewEpisode(series: series, released: released, seen: before)
        var now = before
        now.last = today
        now.days = again ? 1 : before.days + 1
        now.released = released ?? before.released
        var result = self
        result.shown = Self.bounded([now] + shown.filter { $0.id != id })
        return result
    }

    /// Without what a wrong clock left after `today`.
    public func until(_ today: Int) -> CarouselMemory {
        guard let lastDay, lastDay > today else { return self }
        return CarouselMemory(shown: shown.filter { $0.day <= today }, plans: plans.filter { $0.day <= today })
    }

    private static func bounded(_ entries: [Shown]) -> [Shown] {
        let latestFirst: [Shown] = entries.enumerated().sorted { a, b in
            a.element.day != b.element.day ? a.element.day > b.element.day : a.offset < b.offset
        }.map(\.element)
        return Array(latestFirst.prefix(limit))
    }
}
