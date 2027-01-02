import XCTest

/// Captures the App Store screenshots (run by the "App Store screenshots" workflow only).
/// Every one shows titles with their real pictures: the open films of `fixtures/showcase` (`-uitest-open-films`).
/// The language comes from `SCREENSHOT_LANG` (set with `TEST_RUNNER_SCREENSHOT_LANG`).
final class AppStoreScreenshots: XCTestCase {
    private var app: XCUIApplication!
    private var isPad: Bool { UIDevice.current.userInterfaceIdiom == .pad }

    override func setUp() {
        continueAfterFailure = true
        app = XCUIApplication()
        if isPad { XCUIDevice.shared.orientation = .landscapeLeft }
    }

    private func launch(_ extra: [String] = ["-uitest-open-films"]) {
        let language = ProcessInfo.processInfo.environment["SCREENSHOT_LANG"] ?? "en"
        let locale = language == "fr" ? "fr_FR" : "en_US"
        app.launchArguments = ["-uitest-reset", "-uitest-fixture", "-uitest-showcase"] + extra
            + ["-AppleLanguages", "(\(language))", "-AppleLocale", locale]
        app.launch()
    }

    /// Whether `condition` holds within `timeout` seconds, asked twice a second.
    private func waitUntil(timeout: TimeInterval, _ condition: @escaping () -> Bool) -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if condition() { return true }
            RunLoop.current.run(until: Date().addingTimeInterval(0.5))
        }
        return condition()
    }

    private func capture(_ name: String) {
        let attachment = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    /// Tab (iPhone: Home, Movies, Series, Live TV, My List) or sidebar row (iPad: Home, Movies, Series,
    /// Live TV, TV Guide, …) by index.
    private func open(section index: Int, sidebarIndex: Int) {
        if isPad {
            app.collectionViews.firstMatch.cells.element(boundBy: sidebarIndex).tap()
        } else {
            app.tabBars.buttons.element(boundBy: index).tap()
        }
        sleep(2)
    }

    private func openAllCategory() {
        let all = app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'All' OR label BEGINSWITH 'Tout'")).firstMatch
        if all.waitForExistence(timeout: 10) { all.tap() }
        sleep(2)
    }

    /// Names in the order of the listing. Live TV, its guide and the player are not shown: they hold no title's picture.
    func testScreenshots() {
        launch()
        let navigation = isPad ? app.collectionViews.firstMatch : app.tabBars.firstMatch
        // The first launch on a fresh simulator is the slow one (see testMultiviewPlays).
        XCTAssertTrue(navigation.waitForExistence(timeout: 120), "main interface")
        XCTAssertTrue(app.buttons["heroPlay"].waitForExistence(timeout: 15), "home carousel")
        sleep(6)
        capture("01-home")

        // The movies, then a movie's page.
        open(section: 1, sidebarIndex: 1)
        // All of them fill an iPhone's screen; on an iPad, the tab and its rows do.
        if !isPad { openAllCategory() }
        sleep(2)
        capture("04-movies")
        let movie = app.buttons.matching(NSPredicate(format: "label CONTAINS 'Sintel'")).firstMatch
        XCTAssertTrue(movie.waitForExistence(timeout: 10), "the movie")
        movie.tap()
        sleep(3)
        capture("02-movie")

        // A series with its seasons and episodes.
        open(section: 2, sidebarIndex: 2)
        openAllCategory()
        let show = app.buttons.matching(NSPredicate(format: "label CONTAINS 'Pepper & Carrot'")).firstMatch
        XCTAssertTrue(show.waitForExistence(timeout: 10), "the series")
        show.tap()
        sleep(3)
        capture("03-series")
    }

    /// The review screenshot of the In-App Purchases (App Store Connect asks one for each tip): Settings → Leave a tip
    /// with the three tips at their prices, from a fixed store (`-uitest-tips`, no App Store). One iPhone capture
    /// serves every tip; it is kept apart from the listing's screenshots (collect_appstore_screenshots.py).
    func testTipsReviewScreenshot() throws {
        try XCTSkipIf(isPad, "one iPhone capture serves every tip")
        launch(["-uitest-tips"])
        let settings = app.buttons.matching(NSPredicate(format: "label == 'Settings' OR label == 'Réglages'")).firstMatch
        XCTAssertTrue(settings.waitForExistence(timeout: 30), "settings button")
        settings.tap()
        let small = app.buttons["tip-small"].firstMatch
        let large = app.buttons["tip-large"].firstMatch
        for _ in 0..<15 where !(small.exists && small.isHittable && large.exists && large.isHittable) {
            app.swipeUp(velocity: .slow)
        }
        XCTAssertTrue(large.waitForExistence(timeout: 10) && large.isHittable, "the three tips")
        XCTAssertTrue(small.isHittable, "the first tip")
        sleep(1)
        capture("iap-review-tips")
    }

    /// Not in the listing: the iPad's multiview opens, and its four channels play.
    func testMultiviewPlays() throws {
        try XCTSkipUnless(isPad, "multiview is an iPad / Mac feature")
        launch(["-uitest-multiview"])
        // The multiview opens once the showcase is set up (UITestFixture.decorate: the guide, then the showcase's
        // titles), which the first launch on a fresh simulator took more than 30 s to reach: waited for, not timed.
        XCTAssertTrue(app.buttons["multiviewClose"].waitForExistence(timeout: 120), "the multiview")
        // Its four channels, each one past loading and buffering (the spinner of its tile gone).
        let tiles = app.otherElements.matching(identifier: "multiviewTile")
        XCTAssertTrue(waitUntil(timeout: 60) { tiles.count == 4 }, "four channels")
        XCTAssertTrue(waitUntil(timeout: 60) {
            (0..<4).allSatisfy { !tiles.element(boundBy: $0).activityIndicators.firstMatch.exists }
        }, "every channel playing")
    }
}
