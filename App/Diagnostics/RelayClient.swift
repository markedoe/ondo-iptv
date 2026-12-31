#if TESTFLIGHT_DOWNLOADS || DEBUG
import Foundation

/// What the relay said to a diagnostics code.
enum ClaimAnswer: CaseIterable, Sendable {
    case accepted, refused, tooMany, unreachable, invalidCode
}

/// A code traded for a session: its id (shown on screen) and its token (kept in memory only).
struct RelayClaim: Sendable, Equatable {
    var answer: ClaimAnswer
    var session = ""
    var token = ""
}

/// What the relay said to a batch: taken; the session's token refused or the session full (both end the session); that
/// request too large or malformed (dropped, the session goes on); not reached (sent again).
enum RelayAnswer: Sendable {
    case sent, refused, full, tooLarge, bad, failed
}

/// A diagnostics code as the viewer types it: six digits of any script.
enum DiagnosticsCode {
    static let length = 6

    /// The digits of `typed` as 0 to 9: an Arabic or a Hindi keyboard types its own (٣, ३), which the relay does not read.
    static func digits(_ typed: String) -> String {
        typed.unicodeScalars.compactMap { scalar -> String? in
            guard scalar.properties.numericType == .decimal, let value = scalar.properties.numericValue else { return nil }
            return String(Int(value))
        }.joined()
    }

    /// The code in `typed`, nil when it is anything but six digits.
    static func code(_ typed: String) -> String? {
        let trimmed = typed.trimmingCharacters(in: .whitespacesAndNewlines)
        let code = digits(trimmed)
        return trimmed.unicodeScalars.count == length && code.count == length ? code : nil
    }
}

/// Ondo's diagnostics relay (tools/diagnostics-relay): `POST /v1/claim` with the code the viewer typed, then
/// `POST /v1/<session>/events` with each batch and the session's token. A connection of its own, with short timeouts, no
/// cookie and no cache; no redirect is followed (the token goes to the relay and nowhere else), and it says it is Ondo's
/// diagnostics, never the player's User-Agent.
final class RelayClient: Sendable {
    static let tokenHeader = "X-Ondo-Diag-Token"
    static let reasonHeader = "X-Ondo-Diag-Reason"
    /// The Info.plist key of the relay's address: only the TestFlight edition's build has it (fastlane/Fastfile).
    static let addressKey = "OndoDiagnosticsRelay"

    private let address: URL
    private let session: URLSession

    init(address: URL, appVersion: String, configuration: URLSessionConfiguration = .ephemeral) {
        self.address = address
        configuration.timeoutIntervalForRequest = 10
        configuration.timeoutIntervalForResource = 15
        configuration.httpShouldSetCookies = false
        configuration.httpCookieAcceptPolicy = .never
        configuration.urlCache = nil
        configuration.httpAdditionalHeaders = ["User-Agent": "Ondo/\(appVersion) diagnostics"]
        session = URLSession(configuration: configuration, delegate: NoRedirect(), delegateQueue: nil)
    }

    /// A session keeps its delegate until it is invalidated; here, once nothing can ask it for another request.
    deinit { session.finishTasksAndInvalidate() }

    /// The relay's address in an Info.plist: https and a host, nothing else; nil when the build has none.
    static func address(in info: [String: Any]?) -> URL? {
        guard let text = info?[addressKey] as? String, let parts = URLComponents(string: text), parts.scheme == "https",
              let host = parts.host, !host.isEmpty, parts.user == nil, parts.password == nil, parts.port == nil,
              parts.path.isEmpty, parts.query == nil, parts.fragment == nil else { return nil }
        return parts.url
    }

    func claim(_ code: String) async -> RelayClaim {
        guard let body = try? JSONEncoder().encode(["code": code]),
              let (data, response) = await post(body, to: "v1/claim") else { return RelayClaim(answer: .unreachable) }
        let answer = Self.claimAnswer(response.statusCode)
        guard answer == .accepted else { return RelayClaim(answer: answer) }
        struct Accepted: Decodable {
            var session: String
            var token: String
        }
        guard let accepted = try? JSONDecoder().decode(Accepted.self, from: data), !accepted.token.isEmpty,
              accepted.session.range(of: "^[A-Za-z0-9]{6,12}$", options: .regularExpression) != nil else {
            return RelayClaim(answer: .unreachable)
        }
        return RelayClaim(answer: .accepted, session: accepted.session, token: accepted.token)
    }

    func send(_ batch: Data, session id: String, token: String) async -> RelayAnswer {
        guard let (_, response) = await post(batch, to: "v1/\(id)/events", token: token) else { return .failed }
        return Self.sendAnswer(response.statusCode, reason: response.value(forHTTPHeaderField: Self.reasonHeader))
    }

    private func post(_ body: Data, to path: String, token: String? = nil) async -> (Data, HTTPURLResponse)? {
        var request = URLRequest(url: address.appendingPathComponent(path))
        request.httpMethod = "POST"
        request.httpBody = body
        request.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        if let token { request.setValue(token, forHTTPHeaderField: Self.tokenHeader) }
        guard let (data, response) = try? await session.data(for: request), let http = response as? HTTPURLResponse else { return nil }
        return (data, http)
    }

    /// A redirect or anything but yes, no or "too many": the relay is not reached.
    static func claimAnswer(_ status: Int) -> ClaimAnswer {
        switch status {
        case 200: .accepted
        case 401: .refused
        case 429: .tooMany
        default: .unreachable
        }
    }

    /// The session ends only on the relay's own answers (its token refused, the session full); a 429 without them (a rate
    /// limit on the way) is sent again; a redirect is no answer either.
    static func sendAnswer(_ status: Int, reason: String?) -> RelayAnswer {
        switch status {
        case 200...299: .sent
        case 401, 403: .refused
        case 429 where reason == "session-full": .full
        case 413: .tooLarge
        case 400: .bad
        default: .failed
        }
    }
}

/// Follows no redirect: the answer is the redirect itself.
final class NoRedirect: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest) async -> URLRequest? {
        nil
    }
}
#endif
