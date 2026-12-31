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
    }

    private struct Vectors: Decodable {
        var cases: [Case]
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
    /// `remembers` false: the carousel as it was, the best ranked every day.
    private func simulate(_ month: Month, profile: String? = nil, size: Int? = nil, seen: Int? = nil,
                          remembers: Bool = true) -> [[RecentReleases.Candidate]] {
        var memory = CarouselMemory()
        let size: Int = size ?? month.size
        var days: [[RecentReleases.Candidate]] = []
        for today in month.start..<(month.start + month.days) {
            let pool: [RecentReleases.Candidate] = month.candidates.compactMap { $0.on(today) }
            let shown = CarouselRotation.pick(pool, today: today, size: size, profile: profile ?? month.profile, memory: memory)
            if remembers {
                memory = memory.planning(playlist: "p", today: today, picked: ids(shown))
                for title in shown.prefix(seen ?? size) {
                    memory = memory.seeing(title.identity, released: title.released, series: title.series, today: today)
                }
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

    /// A month opened every day, about sixty titles in their window each day.
    func testAMonthShowsManyTitlesAndNoneForLong() throws {
        let month = try vectors().month
        let days = simulate(month)
        XCTAssertEqual(days.map { ids($0) }, month.expected)
        for (index, day) in days.enumerated() {
            XCTAssertEqual(day.count, month.size)
            XCTAssertFalse(day.contains(where: CarouselRotation.isBad), "never one rated clearly badly")
            if index > 0 { XCTAssertNotEqual(ids(days[index - 1]), ids(day), "another carousel each day") }
        }
        XCTAssertEqual(tooOften(days), [])
        XCTAssertFalse(tooOften(simulate(month, remembers: false)).isEmpty, "what the rule is for")
        for (size, seen) in [(15, 5), (15, 1), (5, 5)] {
            let now: [[RecentReleases.Candidate]] = simulate(month, size: size, seen: seen).map { Array($0.prefix(seen)) }
            let old: [[RecentReleases.Candidate]] = simulate(month, size: size, remembers: false).map { Array($0.prefix(seen)) }
            XCTAssertGreaterThan(Set(now.flatMap { ids($0) }).count, Set(old.flatMap { ids($0) }).count)
            XCTAssertEqual(tooOften(now), [])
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
        XCTAssertEqual(now(better, today + 1).first, "better")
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

    /// Three titles in all: they come back every day rather than an empty carousel.
    func testATinyPoolRepeatsRatherThanStayingEmpty() {
        let titles = [title("a", 1, average: 8), title("b", 2), title("c", 3, average: 6.8), title("bad", 1, average: 3)]
        var memory = CarouselMemory()
        for day in today..<(today + 10) {
            let shown = ids(CarouselRotation.pick(titles, today: day, size: 5, memory: memory))
            XCTAssertEqual(Set(shown), ["a", "b", "c"], "all three, never the badly rated one")
            for id in shown { memory = memory.seeing(id, released: nil, series: false, today: day) }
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
        memory = memory.seeing("new", released: today, series: false, today: today + 6 + RecentReleases.widest)
        XCTAssertEqual(memory.shown.map(\.id), ["new"], "none longer than a release stays in the carousel")
        for day in 0..<5 {
            for list in ["one", "two"] { memory = memory.planning(playlist: list, today: today + day, picked: ["a", "b"]) }
        }
        XCTAssertEqual(memory.plans.map(\.playlist), ["one", "two"])
        XCTAssertTrue(memory.plans.allSatisfy { $0.day == today + 4 })
        for index in 0..<100 { memory = memory.planning(playlist: "one", today: today + 4, picked: ["x\(index)"]) }
        XCTAssertEqual(memory.planned(playlist: "one", today: today + 4).count, CarouselMemory.planLimit)
    }

    /// Two profiles: each its own draw and its own memory.
    func testTwoProfilesHaveTheirOwnCarousels() throws {
        let month = try vectors().month
        let mine: [[String]] = simulate(month, profile: "main").map { ids($0) }
        let theirs: [[String]] = simulate(month, profile: "other").map { ids($0) }
        XCTAssertEqual(mine.first, theirs.first, "nothing seen yet: the same best releases")
        XCTAssertGreaterThan(zip(mine, theirs).filter { $0 != $1 }.count, 20, "then each its own")
    }
}
