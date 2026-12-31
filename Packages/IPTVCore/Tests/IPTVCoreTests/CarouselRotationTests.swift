import XCTest
@testable import IPTVCore

/// The carousel's choice of the day and what it remembers. The Android core has the same tests (`CarouselRotationTest.kt`)
/// and the same vectors (`fixtures/carousel/cases.json`).
final class CarouselRotationTests: XCTestCase {
    private struct Title: Decodable {
        var id: String
        var average: Double
        var votes: Int
        var series: Bool
        var genre: String?
        var inProgress: Bool?
        var released: Int?
        var releases: [Int]?

        /// As it stands on `today`: a series by its latest episode out.
        func on(_ today: Int) -> RecentReleases.Candidate? {
            guard let day = released ?? releases?.last(where: { $0 <= today }) else { return nil }
            return RecentReleases.Candidate(id: id, title: id, released: day, average: average, votes: votes, series: series,
                                            genre: genre, inProgress: inProgress ?? false)
        }
    }

    private struct Case: Decodable {
        var name: String
        var today: Int
        var size: Int
        var profile: String
        var candidates: [Title]
        var memory: [CarouselMemory.Shown]
        var planned: [String]?
        var lead: String?
        var expected: [String]
    }

    private struct Month: Decodable {
        var profile: String
        var start: Int
        var days: Int
        var size: Int
        var candidates: [Title]
        var expected: [[String]]
        var glanced: [[String]]
    }

    private struct Day: Decodable {
        var today: Int
        var fetched: Int?
        var known: Int?
        var expected: Int
    }

    private struct Vectors: Decodable {
        var cases: [Case]
        var days: [Day]
        var month: Month
    }

    private let today = 20_762

    private func vectors() throws -> Vectors {
        let file = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
            .deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("fixtures/carousel/cases.json")
        return try JSONDecoder().decode(Vectors.self, from: Data(contentsOf: file))
    }

    private func title(_ id: String, _ daysAgo: Int, average: Double = 7, votes: Int = 500, series: Bool = false) -> RecentReleases.Candidate {
        RecentReleases.Candidate(id: id, title: id, released: today - daysAgo, average: average, votes: votes, series: series)
    }

    private func ids(_ titles: [RecentReleases.Candidate]) -> [String] { titles.map(\.identity) }

    /// The carousel on each day of the month: its viewer opens the app every day and sees its first `seen` titles.
    /// `remembers` false: the carousel as it was, the best ranked every day. `pool`: the candidates of a day, the month's
    /// without it.
    private func simulate(_ month: Month, profile: String? = nil, size: Int? = nil, seen: Int? = nil, remembers: Bool = true,
                          days count: Int? = nil, pool: ((Int) -> [RecentReleases.Candidate])? = nil) -> [[RecentReleases.Candidate]] {
        var memory = CarouselMemory()
        let size: Int = size ?? month.size
        var days: [[RecentReleases.Candidate]] = []
        for today in month.start..<(month.start + (count ?? month.days)) {
            let titles: [RecentReleases.Candidate] = pool?(today) ?? month.candidates.compactMap { $0.on(today) }
            guard remembers else {
                let ranked = RecentReleases.rank(RecentReleases.eligible(titles, today: today), today: today)
                days.append(Array(CarouselRotation.turns(ranked, after: nil, apart: false).prefix(size)))
                continue
            }
            let shown = CarouselRotation.pick(titles, today: today, size: size, profile: profile ?? month.profile, memory: memory)
            var episodes: [String: Int] = [:]
            for title in shown where title.series { episodes[title.identity] = title.released }
            memory = memory.planning(playlist: "p", today: today, picked: ids(shown), episodes: episodes)
            for title in shown.prefix(seen ?? size) {
                memory = memory.seeing(title.identity, released: title.released, series: title.series, today: today)
            }
            days.append(shown)
        }
        return days
    }

    /// The titles seen more than two days in a row without a new episode.
    private func tooOften(_ days: [[RecentReleases.Candidate]]) -> [String] {
        var result: [String] = []
        for index in days.indices.dropFirst(2) {
            for title in days[index] {
                let before: [Bool] = [days[index - 2], days[index - 1]].map { day in
                    day.contains { $0.identity == title.identity && $0.released == title.released }
                }
                if before == [true, true] { result.append(title.identity) }
            }
        }
        return result
    }

    func testTheSharedCases() throws {
        for item in try vectors().cases {
            let candidates: [RecentReleases.Candidate] = item.candidates.compactMap { $0.on(item.today) }
            func pick(_ order: [RecentReleases.Candidate]) -> [String] {
                ids(CarouselRotation.pick(order, today: item.today, size: item.size, profile: item.profile,
                                          memory: CarouselMemory(shown: item.memory), planned: item.planned ?? [], lead: item.lead))
            }
            XCTAssertEqual(pick(candidates), item.expected, item.name)
            XCTAssertEqual(pick(candidates.reversed()), item.expected, "\(item.name): whatever the order they come in")
        }
    }

    /// The date the carousel goes by, whatever the device's clock says before it has the time from the network.
    func testAWrongClockIsNotFollowed() throws {
        for day in try vectors().days {
            XCTAssertEqual(CarouselRotation.day(today: day.today, fetched: day.fetched, known: day.known), day.expected,
                           "\(day.today), fetched \(day.fetched ?? 0), known \(day.known ?? 0)")
        }
    }

    /// How many different titles the first three places had.
    private func firstTitles(_ days: [[RecentReleases.Candidate]]) -> Int {
        Set(days.flatMap { ids(Array($0.prefix(CarouselRotation.first))) }).count
    }

    /// A month opened every day, about sixty titles in their window each day, by a viewer of one page, of three, of all.
    func testAMonthShowsManyTitlesAndNoneForLong() throws {
        let month = try vectors().month
        XCTAssertEqual(simulate(month).map { ids($0) }, month.expected)
        XCTAssertEqual(simulate(month, seen: 1).map { ids($0) }, month.glanced)
        for size in [15, 5] {
            for seen in [0, 1, 3, 15] {
                let days = simulate(month, size: size, seen: seen)
                assertOtherTitlesEachDay(days, size: size, "\(size) titles, \(seen) seen")
                XCTAssertEqual(tooOften(days), [])
                for day in days { XCTAssertFalse(day.contains(where: CarouselRotation.isBad), "never one rated clearly badly") }
                XCTAssertGreaterThanOrEqual(firstTitles(days), 40, "\(size) titles, \(seen) seen: among the first three places")
            }
        }
        XCTAssertFalse(tooOften(simulate(month, remembers: false)).isEmpty, "what the rule is for")
        XCTAssertLessThan(firstTitles(simulate(month, remembers: false)), 10)
    }

    /// Few of the sixty have votes enough to be rated: another carousel each day all the same.
    func testFewRatedTitlesStillMakeAnotherCarouselEachDay() throws {
        let month = try vectors().month
        var titles: [Title] = month.candidates
        for index in titles.indices where index % 4 != 0 { titles[index].votes = 2 }
        for seen in [0, 1, 3, 15] {
            let days = simulate(month, seen: seen) { today in titles.compactMap { $0.on(today) } }
            assertOtherTitlesEachDay(days, size: 15, "\(seen) seen")
        }
    }

    /// The first three titles, and two thirds of all, are none of the day before's.
    private func assertOtherTitlesEachDay(_ days: [[RecentReleases.Candidate]], size: Int, _ name: String) {
        for index in days.indices.dropFirst() {
            let before = Set(ids(days[index - 1]))
            let now: [String] = ids(days[index])
            XCTAssertEqual(now.count, size)
            XCTAssertTrue(before.isDisjoint(with: now.prefix(CarouselRotation.first)), "\(name), day \(index + 1): other first titles")
            let others: Int = now.filter { !before.contains($0) }.count
            XCTAssertGreaterThanOrEqual(others * 3, size * 2, "\(name), day \(index + 1): two thirds are others")
        }
    }

    /// `titles`, dated from `today`, as they are on another `day`: as many days ago.
    private func moved(_ titles: [RecentReleases.Candidate], to day: Int) -> [RecentReleases.Candidate] {
        titles.map { title in
            var title = title
            title.released = title.released.map { $0 - today + day }
            return title
        }
    }

    /// A pool too small for that still never opens on the same title two days in a row.
    func testASmallPoolOpensOnAnotherTitleEachDay() throws {
        let month = try vectors().month
        for count in 2...20 {
            let titles: [RecentReleases.Candidate] = (1...count).map { title("t\($0)", $0, average: 6 + Double($0 % 3), series: $0 % 4 == 0) }
            for seen in [0, 1, 3, 15] {
                let days = simulate(month, seen: seen, days: 10) { self.moved(titles, to: $0) }
                for index in days.indices.dropFirst() {
                    let before: [String] = ids(days[index - 1])
                    let now: [String] = ids(days[index])
                    XCTAssertNotEqual(now.first, before.first, "\(count) titles, \(seen) seen")
                    if count >= 6 { XCTAssertTrue(Set(before.prefix(3)).isDisjoint(with: now.prefix(3)), "\(count) titles, \(seen) seen") }
                }
            }
        }
    }

    /// A well rated film of the last days is in within three days, among three hundred releases never listed.
    func testAGoodNewReleaseComesEarly() throws {
        let month = try vectors().month
        let others: [RecentReleases.Candidate] = (0..<300).map { index in
            RecentReleases.Candidate(id: "t\(index)", title: "t\(index)", released: month.start - index % 80,
                                     average: 5.6 + Double(index % 20) / 10, votes: index % 3 == 0 ? 0 : 300)
        }
        for name in ["one", "two", "three", "four", "five"] {
            let new = RecentReleases.Candidate(id: name, title: name, released: month.start + 1, average: 8.2, votes: 400)
            let days = simulate(month, seen: 1, days: 6) { $0 < month.start + 2 ? others : others + [new] }
            XCTAssertTrue(days[2...4].contains { ids($0).contains(name) }, name)
        }
    }

    /// The same day, the same carousel: started again, more releases known, a title seen meanwhile; one gone leaves, its
    /// place taken at the end.
    func testTheCarouselStaysTheSameAllDay() {
        let pool: [RecentReleases.Candidate] = (1...12).map { title("t\($0)", $0, average: 6 + Double($0 % 4)) }
        var memory = CarouselMemory()
        let morning = ids(CarouselRotation.pick(pool, today: today, size: 6, profile: "p", memory: memory))
        memory = memory.planning(playlist: "list", today: today, picked: morning)
        for id in morning.prefix(3) { memory = memory.seeing(id, released: today - 1, series: false, today: today) }
        func now(_ titles: [RecentReleases.Candidate], _ day: Int) -> [String] {
            ids(CarouselRotation.pick(titles, today: day, size: 6, profile: "p", memory: memory,
                                      planned: memory.planned(playlist: "list", today: day)))
        }
        XCTAssertEqual(now(pool, today), morning)
        let better: [RecentReleases.Candidate] = pool + [title("better", 0, average: 9.5, votes: 9_000)]
        XCTAssertEqual(now(better, today), morning, "a release known since waits for tomorrow")
        XCTAssertTrue(now(better, today + 1).contains("better"))
        // Watched, or its category hidden: the app no longer gives it.
        let left: [RecentReleases.Candidate] = pool.filter { $0.id != morning[1] }
        let without = now(left, today)
        XCTAssertEqual(Array(without.dropLast()), morning.filter { $0 != morning[1] })
        XCTAssertFalse(morning.contains(without[5]))
        memory = memory.planning(playlist: "list", today: today, picked: without)
        XCTAssertEqual(now(left, today), without)
        XCTAssertEqual(now(pool, today), morning, "back: its own place")
        // Started from the carousel, a title stays in it today, not tomorrow.
        let started: [RecentReleases.Candidate] = pool.map { title in
            var title = title
            if title.id == morning[0] { title.inProgress = true }
            return title
        }
        XCTAssertEqual(now(started, today), morning)
        XCTAssertFalse(now(started, today + 1).contains(morning[0]))
    }

    /// Three titles in all: they come back every day, in another order, rather than an empty carousel.
    func testATinyPoolRepeatsRatherThanStayingEmpty() throws {
        let titles = [title("a", 1, average: 8), title("b", 2), title("c", 3, average: 6.8), title("bad", 1, average: 3)]
        for day in simulate(try vectors().month, days: 10, pool: { self.moved(titles, to: $0) }) {
            XCTAssertEqual(Set(ids(day)), ["a", "b", "c"], "all three, never the badly rated one")
        }
    }

    func testASeriesWithANewEpisodeComesBackAtOnce() throws {
        var memory = CarouselMemory()
        for day in (today - 2)...(today - 1) { memory = memory.seeing("s", released: today - 5, series: true, today: day) }
        let seen = try XCTUnwrap(memory.shown.first)
        XCTAssertTrue(CarouselRotation.isResting(title("s", 5, series: true), seen: seen, today: today))
        XCTAssertFalse(CarouselRotation.isResting(title("s", 0, series: true), seen: seen, today: today), "a new episode")
        XCTAssertTrue(CarouselRotation.isResting(title("s", 0), seen: seen, today: today), "a movie dated otherwise since is not one")
        XCTAssertEqual(memory.seeing("s", released: today, series: true, today: today).shown.first?.days, 1, "counted anew")
        // Listed for it and not seen: still to be seen the next days.
        let listed = try XCTUnwrap(memory.planning(playlist: "p", today: today, picked: ["s"], episodes: ["s": today]).shown.first)
        XCTAssertEqual(listed.days, 0)
        XCTAssertFalse(CarouselRotation.isResting(title("s", 0, series: true), seen: listed, today: today + 1))
        XCTAssertFalse(CarouselRotation.leavesOutInProgress(series: true, released: today, watched: today - 1))
        XCTAssertTrue(CarouselRotation.leavesOutInProgress(series: true, released: today - 1, watched: today - 1))
        XCTAssertTrue(CarouselRotation.leavesOutInProgress(series: true, released: nil, watched: today - 1))
        XCTAssertTrue(CarouselRotation.leavesOutInProgress(series: false, released: today, watched: today - 1))
    }

    func testARestLastsFourteenDaysAndIsCountedAnew() {
        func seen(_ memory: CarouselMemory, _ day: Int) -> CarouselMemory { memory.seeing("a", released: 5, series: false, today: day) }
        var memory = seen(CarouselMemory(), today)
        XCTAssertEqual(seen(memory, today), memory, "once a day")
        XCTAssertFalse(CarouselRotation.isResting(title("a", 1), seen: memory.shown[0], today: today + 1))
        memory = seen(memory, today + 3)
        XCTAssertTrue(CarouselRotation.isResting(title("a", 1), seen: memory.shown[0], today: today + 17))
        XCTAssertFalse(CarouselRotation.isResting(title("a", 1), seen: memory.shown[0], today: today + 18))
        XCTAssertEqual(seen(memory, today + 10).shown[0].days, 3, "shown at rest, for want of others")
        XCTAssertEqual(seen(memory, today + 18).shown[0].days, 1)
    }

    func testTheMemoryIsBounded() {
        var memory = CarouselMemory()
        for index in 0..<700 { memory = memory.seeing("t\(index)", released: today, series: false, today: today + index / 100) }
        XCTAssertEqual(memory.shown.count, CarouselMemory.limit)
        XCTAssertTrue(memory.shown.contains { $0.id == "t699" })
        XCTAssertFalse(memory.shown.contains { $0.id == "t0" }, "those seen longest ago go")
        for day in 0..<5 {
            for list in ["one", "two"] { memory = memory.planning(playlist: list, today: today + day, picked: ["a", "b"]) }
        }
        XCTAssertEqual(memory.plans.map(\.playlist), ["one", "two"])
        XCTAssertTrue(memory.plans.allSatisfy { $0.day == today + 4 })
        for index in 0..<100 { memory = memory.planning(playlist: "one", today: today + 4, picked: ["x\(index)"]) }
        XCTAssertEqual(memory.planned(playlist: "one", today: today + 4).count, CarouselMemory.planLimit)
    }

    /// A clock far in the future, then right again: what was known stays, what it left goes.
    func testAClockInTheFutureTakesNothingAway() {
        let before = CarouselMemory().planning(playlist: "p", today: today, picked: ["a", "b"]).seeing("a", released: today, series: false, today: today)
        let wrong = before.seeing("c", released: nil, series: false, today: today + 900).planning(playlist: "p", today: today + 900, picked: ["c"])
        XCTAssertEqual(Set(wrong.shown.map(\.id)), ["a", "b", "c"])
        XCTAssertEqual(wrong.lastDay, today + 900)
        let right = wrong.planning(playlist: "p", today: today + 1, picked: ["d"])
        XCTAssertEqual(Set(right.shown.filter { $0.id != "d" }), Set(before.shown))
        XCTAssertEqual(right.lastDay, today + 1)
        XCTAssertEqual(right.until(today + 1), right)
    }

    /// Two profiles: each its own draw and its own memory.
    func testTwoProfilesHaveTheirOwnCarousels() throws {
        let month = try vectors().month
        let mine: [[String]] = simulate(month, profile: "main").map { ids($0) }
        let theirs: [[String]] = simulate(month, profile: "other").map { ids($0) }
        XCTAssertEqual(zip(mine, theirs).filter { $0 == $1 }.count, 0, "each its own, from the first day")
    }
}
