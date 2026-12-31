import XCTest
import IPTVCore
@testable import Ondo

/// Answers for the relay, without a network: what each request gets, and what was asked.
final class RelayStub: URLProtocol {
    struct Asked {
        var method: String
        var url: String
        var headers: [String: String]
        var body: Data
    }

    struct Answer {
        var status = 200
        var headers: [String: String] = [:]
        var body = ""
        /// The connection fails.
        var fails = false
    }

    private static let lock = NSLock()
    nonisolated(unsafe) private static var answers: @Sendable (Asked) -> Answer = { _ in Answer(fails: true) }
    nonisolated(unsafe) private static var asked: [Asked] = []

    static var requests: [Asked] { lock.withLock { asked } }

    static func answer(_ answers: @escaping @Sendable (Asked) -> Answer) {
        lock.withLock {
            self.answers = answers
            asked = []
        }
    }

    static let relay = URL(string: "https://relay.example.com")!

    static func client(_ address: URL = relay) -> RelayClient {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [RelayStub.self]
        return RelayClient(address: address, appVersion: "9.9.9", configuration: configuration)
    }

    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}

    override func startLoading() {
        let asked = Asked(method: request.httpMethod ?? "", url: request.url?.absoluteString ?? "",
                          headers: request.allHTTPHeaderFields ?? [:], body: Self.body(of: request))
        let answer = Self.lock.withLock { () -> Answer in
            Self.asked.append(asked)
            return Self.answers(asked)
        }
        guard !answer.fails, let url = request.url,
              let response = HTTPURLResponse(url: url, statusCode: answer.status, httpVersion: "HTTP/1.1", headerFields: answer.headers) else {
            client?.urlProtocol(self, didFailWithError: URLError(.cannotConnectToHost))
            return
        }
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(answer.body.utf8))
        client?.urlProtocolDidFinishLoading(self)
    }

    /// URLSession hands a protocol the body as a stream.
    private static func body(of request: URLRequest) -> Data {
        if let body = request.httpBody { return body }
        guard let stream = request.httpBodyStream else { return Data() }
        stream.open()
        defer { stream.close() }
        var data = Data()
        var buffer = [UInt8](repeating: 0, count: 4096)
        while true {
            let length = stream.read(&buffer, maxLength: buffer.count)
            guard length > 0 else { return data }
            data.append(contentsOf: buffer.prefix(length))
        }
    }
}

/// What the relay was sent, from any thread.
private final class Sent: @unchecked Sendable {
    private let lock = NSLock()
    private var kept: [Data] = []
    private var answers: [RelayAnswer]
    private var stopped: [DiagnosticsStop] = []

    init(_ answers: [RelayAnswer] = []) { self.answers = answers }

    /// The next answer, then "sent".
    func take(_ body: Data) -> RelayAnswer {
        lock.withLock {
            kept.append(body)
            return answers.isEmpty ? .sent : answers.removeFirst()
        }
    }

    func stop(_ reason: DiagnosticsStop) { lock.withLock { stopped.append(reason) } }

    var stops: [DiagnosticsStop] { lock.withLock { stopped } }
    var bodies: [Data] { lock.withLock { kept } }
    /// The events of each batch.
    var batches: [[[String: Any]]] { bodies.map(Self.events) }

    static func events(_ body: Data) -> [[String: Any]] {
        let batch = (try? JSONSerialization.jsonObject(with: body)) as? [String: Any]
        XCTAssertEqual(batch?["v"] as? Int, 1)
        return batch?["events"] as? [[String: Any]] ?? []
    }
}

/// The relay's protocol (tools/diagnostics-relay), as Android's `RelayClientTest`.
final class RelayClientTests: XCTestCase {
    func testAClaimAsksForTheSessionOfACode() async throws {
        RelayStub.answer { _ in .init(body: #"{"session":"ABCD2345","token":"example-token"}"#) }
        let claim = await RelayStub.client().claim("123456")
        XCTAssertEqual(claim, RelayClaim(answer: .accepted, session: "ABCD2345", token: "example-token"))
        let asked = try XCTUnwrap(RelayStub.requests.first)
        XCTAssertEqual(RelayStub.requests.count, 1)
        XCTAssertEqual(asked.method, "POST")
        XCTAssertEqual(asked.url, "https://relay.example.com/v1/claim")
        XCTAssertEqual(asked.headers["Content-Type"], "application/json; charset=utf-8")
        XCTAssertEqual(try JSONDecoder().decode([String: String].self, from: asked.body), ["code": "123456"])
    }

    func testEachAnswerToACode() async {
        let answers: [(RelayStub.Answer, ClaimAnswer)] = [
            (.init(status: 401), .refused), (.init(status: 429), .tooMany), (.init(status: 500), .unreachable),
            (.init(status: 302, headers: ["Location": "https://elsewhere.example.com/"]), .unreachable), (.init(fails: true), .unreachable),
            (.init(body: "<html>"), .unreachable), (.init(body: #"{"session":"ABCD2345","token":""}"#), .unreachable),
            (.init(body: #"{"session":"../../x","token":"example-token"}"#), .unreachable),
        ]
        for (answer, expected) in answers {
            RelayStub.answer { _ in answer }
            let claim = await RelayStub.client().claim("123456")
            XCTAssertEqual(claim, RelayClaim(answer: expected), "\(answer)")
        }
    }

    func testABatchGoesToItsSessionWithItsToken() async throws {
        RelayStub.answer { _ in .init(status: 204) }
        let answer = await RelayStub.client().send(Data("{}".utf8), session: "ABCD2345", token: "example-token")
        XCTAssertEqual(answer, .sent)
        let asked = try XCTUnwrap(RelayStub.requests.first)
        XCTAssertEqual(asked.url, "https://relay.example.com/v1/ABCD2345/events")
        XCTAssertEqual(asked.headers[RelayClient.tokenHeader], "example-token")
        XCTAssertEqual(asked.body, Data("{}".utf8))
    }

    func testEachAnswerToABatch() async {
        let answers: [(RelayStub.Answer, RelayAnswer)] = [
            (.init(status: 401), .refused), (.init(status: 403), .refused), (.init(status: 413), .tooLarge), (.init(status: 400), .bad),
            (.init(status: 429, headers: [RelayClient.reasonHeader: "session-full"]), .full), (.init(status: 429), .failed),
            (.init(status: 307, headers: ["Location": "https://elsewhere.example.com/"]), .failed), (.init(status: 503), .failed),
            (.init(fails: true), .failed),
        ]
        for (answer, expected) in answers {
            RelayStub.answer { _ in answer }
            let result = await RelayStub.client().send(Data(), session: "ABCD2345", token: "example-token")
            XCTAssertEqual(result, expected, "\(answer)")
        }
    }

    func testNoRedirectIsFollowed() async throws {
        let url = RelayStub.relay
        let task = URLSession.shared.dataTask(with: url)
        let response = try XCTUnwrap(HTTPURLResponse(url: url, statusCode: 307, httpVersion: nil, headerFields: nil))
        let next = await NoRedirect().urlSession(.shared, task: task, willPerformHTTPRedirection: response, newRequest: URLRequest(url: url))
        XCTAssertNil(next)
    }

    func testTheRelaysAddressIsHTTPSAndAHostOnly() {
        XCTAssertEqual(RelayClient.address(in: [RelayClient.addressKey: "https://relay.example.com"]), RelayStub.relay)
        XCTAssertNil(RelayClient.address(in: nil))
        for text in ["", "http://relay.example.com", "https://", "relay.example.com", "https://relay.example.com/path", "https://relay.example.com?a=b", "https://relay.example.com:8443"] {
            XCTAssertNil(RelayClient.address(in: [RelayClient.addressKey: text]), text)
        }
        var login = URLComponents(string: "https://relay.example.com")
        login?.user = "someone"
        XCTAssertNil(RelayClient.address(in: [RelayClient.addressKey: login?.string ?? ""]))
    }

    func testACodeIsSixDigitsOfAnyScript() {
        XCTAssertEqual(DiagnosticsCode.code("123456"), "123456")
        XCTAssertEqual(DiagnosticsCode.code(" 123456\n"), "123456")
        XCTAssertEqual(DiagnosticsCode.code("١٢٣٤٥٦"), "123456", "Arabic")
        XCTAssertEqual(DiagnosticsCode.code("۱۲۳۴۵۶"), "123456", "Persian")
        XCTAssertEqual(DiagnosticsCode.code("१२३४५६"), "123456", "Hindi")
        for typed in ["", "12345", "1234567", "12345a", "12 456", "½23456"] { XCTAssertNil(DiagnosticsCode.code(typed), typed) }
    }
}

/// The queue, the batches and the end of a session, as Android's `LiveDiagnosticsTest`.
final class DiagnosticsSessionTests: XCTestCase {
    private func makeSession(_ sent: Sent, capacity: Int = DiagnosticsQueue.capacity) -> DiagnosticsSession {
        DiagnosticsSession(code: "ABCD2345", names: Anonymizer(salt: "test-salt"), capacity: capacity, clock: { 7 },
                           send: { sent.take($0) }, onEnd: { sent.stop($0) })
    }

    func testEventsGoInBatchesInOrder() async {
        let sent = Sent()
        let session = makeSession(sent)
        for count in 0..<450 { session.record(.queueDropped(count)) }
        await session.flush()
        XCTAssertEqual(sent.batches.map(\.count), [200, 200, 50])
        XCTAssertEqual(sent.batches.joined().compactMap { $0["events"] as? Int }, Array(0..<450))
        XCTAssertEqual(sent.batches[0][0]["t"] as? Int, 7)
        XCTAssertEqual(sent.batches[0][0]["type"] as? String, "queue.dropped")
        await session.flush()
        XCTAssertEqual(sent.bodies.count, 3, "nothing waits: nothing is asked")
    }

    func testABatchTheRelayDidNotTakeIsSentAgain() async {
        let sent = Sent([.failed])
        let session = makeSession(sent)
        session.record(.firstFrame)
        await session.flush()
        XCTAssertEqual(sent.bodies.count, 1, "not asked in a loop")
        session.record(.networkLost)
        await session.flush()
        XCTAssertEqual(sent.batches.last?.compactMap { $0["type"] as? String }, ["video.firstFrame", "network.lost"])
        XCTAssertTrue(session.isOn)
    }

    func testAFullQueueDropsTheOldestAndSaysSo() async {
        let sent = Sent()
        let session = makeSession(sent, capacity: 3)
        for count in 0..<5 { session.record(.queueDropped(count + 100)) }
        await session.flush()
        XCTAssertEqual(sent.batches[0].compactMap { $0["events"] as? Int }, [102, 103, 104])
        await session.flush()
        XCTAssertEqual(sent.batches.last?.first?["events"] as? Int, 2)
    }

    func testABatchStaysUnderTheRelaysSize() async {
        let sent = Sent()
        let session = makeSession(sent)
        let causes = (0..<40).map { ErrorCode(domain: .avFoundation, code: -11_800 - $0) }
        for _ in 0..<200 { session.record(.playerError(causes, http: nil, position: 1)) }
        await session.flush()
        await session.flush()
        XCTAssertGreaterThan(sent.bodies.count, 1)
        for body in sent.bodies { XCTAssertLessThanOrEqual(body.count, DiagnosticsSession.maxBatchBytes) }
    }

    func testARejectedRequestIsDroppedAndTheSessionGoesOn() async {
        for (answer, reason) in [(RelayAnswer.tooLarge, "tooLarge"), (.bad, "bad")] {
            let sent = Sent([answer])
            let session = makeSession(sent)
            session.record(.firstFrame)
            await session.flush()
            XCTAssertTrue(session.isOn)
            await session.flush()
            XCTAssertEqual(sent.batches.last?.count, 1)
            XCTAssertEqual(sent.batches.last?.first?["type"] as? String, "batch.rejected")
            XCTAssertEqual(sent.batches.last?.first?["reason"] as? String, reason)
        }
    }

    func testTheRelayEndsTheSession() async {
        for (answer, reason) in [(RelayAnswer.refused, DiagnosticsStop.sessionRefused), (.full, .relayFull)] {
            let sent = Sent([answer])
            let session = makeSession(sent)
            session.record(.firstFrame)
            await session.flush()
            XCTAssertFalse(session.isOn)
            XCTAssertEqual(sent.stops, [reason])
            session.record(.firstFrame)
            await session.flush()
            XCTAssertEqual(sent.bodies.count, 1, "nothing more is kept or sent")
        }
    }
}

/// On, off, and the Diagnostics screen's states.
@MainActor
final class LiveDiagnosticsTests: XCTestCase {
    private var controllers: [PlayerController] = []
    private var usual: LiveDiagnostics!

    override func setUp() async throws { usual = LiveDiagnostics.shared }

    override func tearDown() async throws {
        LiveDiagnostics.shared.turnOff()
        LiveDiagnostics.shared = usual
        for controller in controllers { controller.stop() }
        controllers = []
    }

    private func accepting() {
        RelayStub.answer { asked in
            asked.url.hasSuffix("/v1/claim") ? .init(body: #"{"session":"ABCD2345","token":"example-token"}"#) : .init(status: 204)
        }
    }

    /// The app's own for the length of a test.
    private func makeDiagnostics() -> LiveDiagnostics {
        let diagnostics = LiveDiagnostics(address: RelayStub.relay, makeClient: { RelayStub.client($0) })
        diagnostics.pictureInPictureGrace = .milliseconds(50)
        LiveDiagnostics.shared = diagnostics
        return diagnostics
    }

    private func playing() -> PlayerController {
        let controller = PlayerController()
        controllers.append(controller)
        controller.load(PlaybackItem(reference: MediaReference(playlistID: UUID(), type: .live, itemID: "1"), title: "Channel",
                                     streamURL: URL(string: "http://127.0.0.1:9/1.m3u8")!, isLive: true))
        return controller
    }

    private func settle(until done: () -> Bool) async throws {
        for _ in 0..<200 where !done() { try await Task.sleep(for: .milliseconds(10)) }
    }

    func testOffUntilACodeIsAcceptedAndOffAgain() async {
        accepting()
        let diagnostics = makeDiagnostics()
        XCTAssertNil(diagnostics.session)
        XCTAssertNil(playing().diagnostics, "off: no player is listened to")
        XCTAssertTrue(RelayStub.requests.isEmpty)
        let answer = await diagnostics.turnOn("١٢٣٤٥٦")
        XCTAssertEqual(answer, .accepted)
        XCTAssertEqual(diagnostics.session?.code, "ABCD2345")
        let controller = playing()
        XCTAssertNotNil(controller.diagnostics)
        let session = diagnostics.session
        diagnostics.turnOff()
        XCTAssertNil(diagnostics.session)
        XCTAssertEqual(session?.isOn, false)
        XCTAssertNil(controller.diagnostics)
        XCTAssertEqual(diagnostics.lastStop, .turnedOff)
    }

    func testAStreamAlreadyOpenIsFollowedWhenTheSessionStarts() async throws {
        accepting()
        let diagnostics = makeDiagnostics()
        let (following, closed) = (playing(), playing())
        closed.stop()
        XCTAssertNil(following.diagnostics)
        _ = await diagnostics.turnOn("123456")
        XCTAssertTrue(following.diagnostics?.session === diagnostics.session)
        XCTAssertNil(closed.diagnostics)
        await diagnostics.session?.flush()
        let types = RelayStub.requests.filter { $0.url.hasSuffix("/events") }.flatMap { Sent.events($0.body) }.compactMap { $0["type"] as? String }
        XCTAssertTrue(types.contains("stream.open"), "\(types)")
    }

    /// What a session is told of a live channel. Before the fix the next address was "RECONNECT, attempt 0 of 5", giving up
    /// on an address with 5 reconnections "5 of 10", and the minute without a picture or a stop with automatic reconnection off said nothing.
    func testALiveChannelThatStopsSaysWhatIsDone() async throws {
        accepting()
        let diagnostics = makeDiagnostics()
        _ = await diagnostics.turnOn("123456")

        func channel(addresses: Int = 1) -> PlayerController {
            let controller = PlayerController()
            controllers.append(controller)
            // Waits far longer than the test: nothing opens again meanwhile.
            controller.makeLiveReconnects = { LiveReconnects(jitter: { 1_000 }) }
            var item = PlaybackItem(reference: MediaReference(playlistID: UUID(), type: .live, itemID: "1"), title: "Channel",
                                    streamURL: URL(string: "http://127.0.0.1:9/1.m3u8")!, isLive: true)
            item.fallbackURLs = (1..<addresses).map { URL(string: "http://127.0.0.1:9/backup\($0).m3u8")! }
            controller.load(item)
            return controller
        }
        var read = 0
        /// The next `count` decisions sent, some of them perhaps by the session's own timer.
        func decisions(_ count: Int) async throws -> [String] {
            await diagnostics.session?.flush()
            func sent() -> [[String: Any]] {
                RelayStub.requests.filter { $0.url.hasSuffix("/events") }.flatMap { Sent.events($0.body) }
            }
            func live() -> [[String: Any]] { sent().filter { $0["type"] as? String == "live.decision" } }
            try await settle { live().count >= read + count }
            let events = sent()
            XCTAssertFalse(events.contains { ($0["type"] as? String)?.hasPrefix("recovery.") == true }, "a film's words")
            let new = live().dropFirst(read)
            read += new.count
            return new.map { event in
                ["cause", "step", "afterMs", "count", "of"].map { event[$0].map { "\($0)" } ?? "-" }.joined(separator: " ")
            }
        }

        let two = channel(addresses: 2)
        while two.reconnectLive() != nil {}
        var told = try await decisions(8)
        XCTAssertEqual(told, [
            "ended Reconnect 0 1 10", "ended NextAddress 1000000 2 10", "ended Reconnect 2000000 3 10",
            "ended Reconnect 4000000 4 10", "ended Reconnect 8000000 5 10", "ended Reconnect 8000000 6 10",
            "ended Reconnect 8000000 7 10", "ended Error - 7 10",
        ])

        let still = channel()
        still.reconnectLive(.stalled)
        for _ in 0..<130 where !still.isFailed {
            still.playbackStart = still.playbackStart.addingTimeInterval(-0.5)
            still.sampleLive()
        }
        XCTAssertTrue(still.isFailed)
        told = try await decisions(2)
        XCTAssertEqual(told, ["stalled Reconnect 0 1 5", "tooLong Error - 1 5"])

        let off = channel()
        off.autoRetry = false
        off.reconnectLive()
        XCTAssertTrue(off.isFailed)
        told = try await decisions(1)
        XCTAssertEqual(told, ["ended Error - 0 5"])
    }

    func testNothingStartsWithoutAnAcceptedCode() async {
        RelayStub.answer { _ in .init(status: 401) }
        let diagnostics = makeDiagnostics()
        var answer = await diagnostics.turnOn("12345")
        XCTAssertEqual(answer, .invalidCode)
        XCTAssertTrue(RelayStub.requests.isEmpty, "nothing is asked")
        answer = await diagnostics.turnOn("123456")
        XCTAssertEqual(answer, .refused)
        XCTAssertNil(diagnostics.session)
        let without = LiveDiagnostics(address: nil)
        XCTAssertFalse(without.isAvailable)
        answer = await without.turnOn("123456")
        XCTAssertEqual(answer, .unreachable)
    }

    func testACodeAnsweredAfterTurningOffStartsNothing() async throws {
        // The relay answers when the test says so. `RelayStub.requests` would wait for the answer: not read here.
        let asked = expectation(description: "asked")
        let release = DispatchSemaphore(value: 0)
        RelayStub.answer { _ in
            asked.fulfill()
            release.wait()
            return .init(body: #"{"session":"ABCD2345","token":"example-token"}"#)
        }
        let diagnostics = makeDiagnostics()
        let claim = Task { await diagnostics.turnOn("123456") }
        await fulfillment(of: [asked], timeout: 30)
        diagnostics.turnOff()
        release.signal()
        let answer = await claim.value
        XCTAssertEqual(answer, .unreachable)
        XCTAssertNil(diagnostics.session)
    }

    func testItEndsWhenOndoLeavesTheScreen() async {
        accepting()
        let diagnostics = makeDiagnostics()
        _ = await diagnostics.turnOn("123456")
        _ = playing()
        diagnostics.setOnScreen(false)
        XCTAssertNil(diagnostics.session)
        XCTAssertEqual(diagnostics.lastStop, .appLeft)
        diagnostics.setOnScreen(true)
        XCTAssertNil(diagnostics.session, "a new code is needed")
    }

    func testPictureInPictureKeepsItUntilItCloses() async throws {
        accepting()
        let diagnostics = makeDiagnostics()
        _ = await diagnostics.turnOn("123456")
        let controller = playing()
        controller.pictureInPictureChanged(true)
        diagnostics.setOnScreen(false)
        try await Task.sleep(for: .milliseconds(150))
        XCTAssertNotNil(diagnostics.session)
        // Closed while Ondo is off the screen.
        controller.pictureInPictureChanged(false)
        try await settle { diagnostics.session == nil }
        XCTAssertEqual(diagnostics.lastStop, .appLeft)
    }

    // MARK: The Diagnostics screen

    func testTheScreenAsksForACodeThenShowsTheSession() async {
        accepting()
        let form = LiveDiagnosticsForm(diagnostics: makeDiagnostics())
        XCTAssertFalse(form.isOn)
        XCTAssertFalse(form.showsCodeField)
        form.turn(on: true)
        XCTAssertTrue(form.showsCodeField)
        form.enter("12३-٤5")
        XCTAssertEqual(form.code, "12345")
        XCTAssertFalse(form.canStart)
        form.enter("12345678")
        XCTAssertEqual(form.code, "123456")
        XCTAssertTrue(form.canStart)
        await form.start()
        XCTAssertTrue(form.isOn)
        XCTAssertFalse(form.showsCodeField)
        XCTAssertEqual(form.message, .answer(.accepted))
        // The session ends by itself: "accepted" gives way to why.
        form.diagnostics.setOnScreen(false)
        XCTAssertFalse(form.isOn)
        XCTAssertEqual(form.message, .stopped(.appLeft))
    }

    func testARefusedCodeIsSaidUntilTheViewerTypesAgain() async {
        RelayStub.answer { _ in .init(status: 401) }
        let form = LiveDiagnosticsForm(diagnostics: makeDiagnostics())
        form.turn(on: true)
        form.enter("123456")
        await form.start()
        XCTAssertEqual(form.message, .answer(.refused))
        XCTAssertTrue(form.showsCodeField, "another code can be typed")
        form.enter("1")
        XCTAssertNil(form.message)
        form.turn(on: false)
        XCTAssertFalse(form.isOn)
        XCTAssertNil(form.message?.text)
    }

    func testEveryAnswerAndEveryEndHasItsOwnWords() {
        let messages = ClaimAnswer.allCases.map(DiagnosticsMessage.answer)
            + DiagnosticsStop.allCases.filter { $0 != .turnedOff }.map(DiagnosticsMessage.stopped)
        XCTAssertEqual(Set(messages.compactMap(\.text)).count, messages.count)
        XCTAssertNil(DiagnosticsMessage.stopped(.turnedOff).text, "the viewer did it: nothing to say")
    }
}
