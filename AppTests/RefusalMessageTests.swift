import XCTest
@testable import Ondo

/// What an HTTP status from the provider says to the viewer. A missing stream (404) or a server in trouble (503) says
/// nothing of the subscription, and may work later: the message says so, in the words of the kind of title. The same table
/// as Android's `StuckPlayerTest`.
final class RefusalMessageTests: XCTestCase {
    func testOnlyARefusalSpeaksOfTheSubscription() {
        for isLive in [true, false] {
            for status in [400, 401, 403, 429] {
                XCTAssertEqual(PlayerController.refusalMessage(httpStatus: status, isLive: isLive),
                               String(localized: "The provider refused access to this stream (HTTP \(status)). Your subscription may have expired or the connection limit is reached."))
            }
        }
        for status in [404, 410, 500, 502, 503, 504, 520] {
            XCTAssertEqual(PlayerController.refusalMessage(httpStatus: status, isLive: true),
                           String(localized: "This channel is unavailable at the provider for now (HTTP \(status)). Try again later, or choose another one."))
            XCTAssertEqual(PlayerController.refusalMessage(httpStatus: status, isLive: false),
                           String(localized: "This video is unavailable at the provider for now (HTTP \(status)). Try again later."))
        }
    }
}
