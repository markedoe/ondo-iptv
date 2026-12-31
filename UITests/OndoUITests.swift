import XCTest

/// UI smoke tests run by CI on the iPhone simulator. Screenshots are kept as attachments
/// and published by CI so every change can be reviewed visually.
final class OndoUITests: XCTestCase {
    private var app: XCUIApplication!

    override func setUp() {
        continueAfterFailure = true
        app = XCUIApplication()
    }

    private func launch(_ arguments: [String]) {
        app.launchArguments = arguments + ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
    }

    private func snapshot(_ name: String) {
        let attachment = XCTAttachment(screenshot: XCUIScreen.main.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    private func closePlayer() {
        let close = app.buttons["playerClose"]
        for _ in 0..<3 where !(close.exists && close.isHittable) {
            app.tap()
            _ = close.waitForExistence(timeout: 2)
        }
        if close.exists { close.tap() }
    }

    /// The TV guide grid: a reminder on an upcoming programme, and a channel played from the column.
    private func exerciseGuide() {
        let guide = app.buttons["TV Guide"].firstMatch
        XCTAssertTrue(guide.waitForExistence(timeout: 5), "guide link")
        guide.tap()
        sleep(3)
        snapshot("07-guide")

        // An upcoming programme: its sheet offers a reminder (in-memory notifications in UI tests). At some
        // times of day every next programme is long enough to start off screen: scroll the grid forward.
        var upcoming = upcomingProgrammeCell()
        for _ in 0..<3 where upcoming == nil {
            // Slowly, and let the grid stop: a cell found while it still glides is not where the tap lands.
            app.swipeLeft(velocity: .slow)
            sleep(2)
            upcoming = upcomingProgrammeCell()
        }
        if let later = upcoming {
            later.tap()
            let remind = app.buttons["reminderButton"]
            if remind.waitForExistence(timeout: 5) {
                remind.tap()
                XCTAssertTrue(app.buttons.matching(NSPredicate(format: "label CONTAINS 'Reminder Set'")).firstMatch.waitForExistence(timeout: 5), "reminder set")
            } else {
                XCTFail("programme sheet with a reminder button")
            }
            snapshot("07b-program-reminder")
            let closeSheet = app.buttons["Close"].firstMatch
            if closeSheet.exists { closeSheet.tap() }
            sleep(1)
        } else {
            XCTFail("upcoming programme in the guide grid")
        }

        // The channel column stays at the left edge while the grid scrolls (it opened on the current half hour and
        // was swiped further): a tap where a channel shows must play it, not open the programme scrolled under it.
        let channelCell = app.buttons["guideChannel"].firstMatch
        XCTAssertTrue(channelCell.waitForExistence(timeout: 5), "guide channel column")
        app.windows.firstMatch.coordinate(withNormalizedOffset: .zero)
            .withOffset(CGVector(dx: 40, dy: channelCell.frame.midY))
            .tap()
        XCTAssertTrue(app.buttons["playerClose"].waitForExistence(timeout: 10), "player from the guide's channel column")
        closePlayer()
        sleep(1)
    }

    /// A value of a page's credits (director, cast, genre, year), scrolled into view.
    private func creditLink(_ value: String) -> XCUIElement {
        let link = app.buttons["credit-\(value)"].firstMatch
        for _ in 0..<4 where !(link.exists && link.isHittable) {
            app.swipeUp(velocity: .slow)
        }
        return link
    }

    /// Credits are links: the director opens their page, the genre and the release year the titles sharing them.
    private func openCreditLinks(of movie: String) {
        let year = String(Calendar.current.component(.year, from: .now))
        for (value, page) in [("Maren Holt", "Maren Holt"), ("Drama", "Drama"), (year, "Released in \(year)")] {
            let link = creditLink(value)
            XCTAssertTrue(link.waitForExistence(timeout: 5), "\(value) link")
            link.tap()
            XCTAssertTrue(app.navigationBars[page].waitForExistence(timeout: 5), "\(page) page")
            if value == "Maren Holt" { snapshot("09b-person") }
            app.navigationBars.buttons.element(boundBy: 0).tap()
            XCTAssertTrue(app.navigationBars[movie].waitForExistence(timeout: 5), "back on the movie")
        }
    }

    /// First visible guide cell ("Title, 4:30 PM – 5:00 PM") starting at least two minutes from now.
    private func upcomingProgrammeCell() -> XCUIElement? {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.dateFormat = "h:mm a"
        let calendar = Calendar.current
        let now = Date()
        let cells = app.buttons.matching(NSPredicate(format: "label CONTAINS ' – '")).allElementsBoundByIndex
        // `isHittable` fails hard on cells scrolled out of view: keep cells whose centre is on screen, right of the
        // channel column that stays at the left edge (110 points on iPhone).
        let screen = app.windows.firstMatch.frame
        for cell in cells where cell.frame.midX > screen.minX + 130 && cell.frame.midX < screen.maxX - 8 {
            let label = cell.label.replacingOccurrences(of: "\u{202F}", with: " ")
            guard let dash = label.range(of: " – "), let comma = label[..<dash.lowerBound].range(of: ", ", options: .backwards),
                  let time = formatter.date(from: String(label[comma.upperBound..<dash.lowerBound])) else { continue }
            let parts = calendar.dateComponents([.hour, .minute], from: time)
            guard var start = calendar.date(bySettingHour: parts.hour ?? 0, minute: parts.minute ?? 0, second: 0, of: now) else { continue }
            // The labels give the time only: the nearest day is meant (just after midnight, 11:30 PM was yesterday).
            if start < now.addingTimeInterval(-12 * 3600) {
                start = start.addingTimeInterval(86_400)
            } else if start > now.addingTimeInterval(12 * 3600) {
                start = start.addingTimeInterval(-86_400)
            }
            if start > now.addingTimeInterval(120) { return cell }
        }
        return nil
    }

    /// What a user does first, end to end: add an M3U playlist by its URL through the form. The playlist
    /// is served over plain HTTP by a server in the test runner (same simulator) and its new release must
    /// show on the home screen.
    @MainActor
    func testAddingAPlaylistByURL() async throws {
        let year = Calendar.current.component(.year, from: .now)
        let playlist = """
        #EXTM3U
        #EXTINF:-1 tvg-id="harbor.news" group-title="News",Harbor News
        http://127.0.0.1:9/news.m3u8
        #EXTINF:5400 group-title="Movies | Drama",Quiet Water (\(year))
        http://127.0.0.1:9/quiet.mp4
        """
        let server = try LocalHTTPServer { request in
            request.path == "/list.m3u" ? .text(playlist, type: "audio/x-mpegurl") : .notFound
        }
        let address = try await server.start().appending(path: "list.m3u").absoluteString

        launch(["-uitest-reset"])
        let add = app.buttons["addPlaylistButton"]
        XCTAssertTrue(add.waitForExistence(timeout: 15))
        add.tap()
        app.segmentedControls.buttons["M3U URL"].tap()
        let name = app.textFields["playlistName"]
        XCTAssertTrue(name.waitForExistence(timeout: 5))
        type("Home", into: name)
        let url = app.descendants(matching: .any).matching(identifier: "playlistURL").firstMatch
        type(address, into: url)
        snapshot("08-add-playlist")
        app.buttons["confirmAddPlaylist"].tap()

        let title = app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS 'Quiet Water'")).firstMatch
        XCTAssertTrue(title.waitForExistence(timeout: 20), "the playlist's new release shows on the home screen")
        snapshot("09-playlist-added")
        XCTAssertEqual(server.requests.first?.path, "/list.m3u")
    }

    /// Taps a field until it has the keyboard focus, then types: the form redraws after the source type changes
    /// and a tap made meanwhile can be lost ("Neither element nor any descendant has keyboard focus").
    private func type(_ text: String, into field: XCUIElement) {
        let focused = NSPredicate(format: "hasKeyboardFocus == true")
        for _ in 0..<3 {
            field.tap()
            let expectation = XCTNSPredicateExpectation(predicate: focused, object: field)
            if XCTWaiter.wait(for: [expectation], timeout: 2) == .completed { break }
        }
        field.typeText(text)
    }

    func testWelcomeScreen() {
        launch(["-uitest-reset"])
        XCTAssertTrue(app.buttons["addPlaylistButton"].waitForExistence(timeout: 15))
        snapshot("01-welcome")
    }

    /// With favourite channels (the showcase library adds four, once the guide has loaded), Live TV opens on My List
    /// over its categories; Back reaches them, and the tab stays where the viewer left it.
    func testLiveTVOpensOnMyList() {
        launch(["-uitest-reset", "-uitest-fixture", "-uitest-showcase"])
        let liveTab = app.tabBars.buttons["Live TV"]
        XCTAssertTrue(liveTab.waitForExistence(timeout: 30), "main interface")
        liveTab.tap()
        // The showcase's favourites arrive a few seconds after launch: Live TV follows My List until a choice is made.
        XCTAssertTrue(app.navigationBars["My List"].waitForExistence(timeout: 30), "Live TV opens on My List")
        XCTAssertTrue(app.staticTexts["Ondo News"].firstMatch.waitForExistence(timeout: 10), "My List's channels")
        snapshot("03a-live-my-list")
        let back = app.navigationBars.buttons["Live TV"]
        XCTAssertTrue(back.waitForExistence(timeout: 5), "the categories, one Back away")
        back.tap()
        let all = app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'All'")).firstMatch
        XCTAssertTrue(all.waitForExistence(timeout: 10), "categories")
        all.tap()
        XCTAssertTrue(app.navigationBars["All"].waitForExistence(timeout: 10), "all channels")
        // Another tab and back: the choice made stays.
        app.tabBars.buttons["Home"].tap()
        liveTab.tap()
        XCTAssertTrue(app.navigationBars["All"].waitForExistence(timeout: 10), "the choice made stays")
    }

    func testBrowseGuideAndPlay() throws {
        launch(["-uitest-reset", "-uitest-fixture"])

        let liveTab = app.tabBars.buttons["Live TV"]
        XCTAssertTrue(liveTab.waitForExistence(timeout: 30), "main interface")
        XCTAssertTrue(app.buttons["heroPlay"].waitForExistence(timeout: 15), "home carousel")
        sleep(3)
        snapshot("02-home")

        liveTab.tap()
        let all = app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'All'")).firstMatch
        XCTAssertTrue(all.waitForExistence(timeout: 15), "categories")
        // No favourite channel in this fixture: Live TV opens on its categories, not on an empty My List.
        XCTAssertFalse(app.navigationBars["My List"].exists, "no empty My List on opening")
        snapshot("03-live-categories")
        all.tap()

        let firstChannel = app.collectionViews.cells.element(boundBy: 0)
        XCTAssertTrue(firstChannel.waitForExistence(timeout: 15), "channel list")
        sleep(2)
        snapshot("04-channels")
        firstChannel.tap()
        sleep(8)
        snapshot("05-player")
        let close = app.buttons["playerClose"]
        if !(close.exists && close.isHittable) { app.tap(); sleep(1) }
        snapshot("06-player-controls")

        // Restart the programme from the archive (fixture news channels have catch-up), then go back live.
        let restart = app.buttons["restartProgram"]
        if restart.waitForExistence(timeout: 3) {
            restart.tap()
            sleep(1)
            snapshot("06b-player-replay")
            let backToLive = app.buttons["backToLive"]
            XCTAssertTrue(backToLive.waitForExistence(timeout: 5), "replay mode")
            if !backToLive.isHittable { app.tap() }
            if backToLive.waitForExistence(timeout: 2) { backToLive.tap() }
        } else {
            XCTFail("restart programme action")
        }

        // In-player guide.
        let guideButton = app.buttons["playerGuide"]
        if !(guideButton.exists && guideButton.isHittable) { app.tap() }
        if guideButton.waitForExistence(timeout: 3) {
            guideButton.tap()
            sleep(1)
            snapshot("06c-player-guide")
            let panelClose = app.buttons["panelClose"]
            if panelClose.exists { panelClose.tap() }
        } else {
            XCTFail("in-player guide button")
        }
        closePlayer()

        // The guide is in the Live TV toolbar: back from the channel list to the categories.
        let categories = app.navigationBars.buttons["Live TV"]
        if categories.waitForExistence(timeout: 5) { categories.tap() }
        exerciseGuide()
        app.navigationBars.buttons.element(boundBy: 0).tap()

        app.tabBars.buttons["Movies"].tap()
        let allMovies = app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'All'")).firstMatch
        XCTAssertTrue(allMovies.waitForExistence(timeout: 10), "all movies")
        allMovies.tap()
        sleep(2)
        snapshot("08-movies")
        let poster = app.buttons.matching(NSPredicate(format: "label CONTAINS 'Northern Lights'")).firstMatch
        XCTAssertTrue(poster.waitForExistence(timeout: 5), "movie poster")
        // TMDb's score on the poster (the fixture keeps TMDb's 7.8 for it), said after its title, as its page shows it.
        let scored = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "Northern Lights, TMDb rating 7.8")).firstMatch
        XCTAssertTrue(scored.waitForExistence(timeout: 5), "TMDb's score on the poster: \(poster.label)")
        poster.tap()
        XCTAssertTrue(app.navigationBars["Northern Lights"].waitForExistence(timeout: 5), "movie detail on top")
        // The film's versions as chips (the fixture lists it four times): the film is one poster, its page offers them.
        XCTAssertTrue(app.buttons["Version: 4K Dolby Vision"].waitForExistence(timeout: 5), "version chips")
        XCTAssertTrue(app.buttons["Version: Original, French subtitles"].exists)
        XCTAssertTrue(app.buttons["Version: Standard"].exists, "the plain version names itself")
        sleep(1)
        snapshot("09-movie-detail")

        openCreditLinks(of: "Northern Lights")

        // Mark as Watched: "Watched" shows on the page; Mark as Unwatched takes it away again.
        let watched = app.buttons["detailWatched"]
        for _ in 0..<4 where !(watched.exists && watched.isHittable) { app.swipeDown(velocity: .slow) }
        XCTAssertTrue(watched.waitForExistence(timeout: 5), "Mark as Watched")
        watched.tap()
        let state = app.descendants(matching: .any)["detailWatchedState"]
        XCTAssertTrue(state.waitForExistence(timeout: 5), "watched on the page")
        watched.tap()
        XCTAssertTrue(state.waitForNonExistence(timeout: 5), "unwatched again")

        app.tabBars.buttons["Series"].tap()
        let allSeries = app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'All'")).firstMatch
        XCTAssertTrue(allSeries.waitForExistence(timeout: 10), "all series")
        allSeries.tap()
        let show = app.buttons.matching(NSPredicate(format: "label CONTAINS 'Harbor Lights'")).firstMatch
        XCTAssertTrue(show.waitForExistence(timeout: 5), "series poster")
        show.tap()
        XCTAssertTrue(app.navigationBars["Harbor Lights"].waitForExistence(timeout: 5), "series detail on top")
        sleep(1)
        snapshot("10-series-detail")

        // Search is the magnifying glass at the top of each tab's first screen; Downloads (TestFlight edition and
        // development builds) the arrow beside it, on every tab, not under Home's rows where nobody finds it.
        app.tabBars.buttons["Home"].tap()
        let searchButton = app.buttons["searchButton"]
        XCTAssertTrue(searchButton.waitForExistence(timeout: 5), "search button")
        for tab in ["Movies", "Series", "Live TV", "My List", "Home"] {
            // Earlier steps left Movies and Series on a pushed page: a second tap on the tab goes back to its first screen.
            app.tabBars.buttons[tab].tap()
            if !app.buttons["downloadsButton"].waitForExistence(timeout: 3) { app.tabBars.buttons[tab].tap() }
            XCTAssertTrue(app.buttons["downloadsButton"].waitForExistence(timeout: 5), "Downloads at the top of \(tab)")
        }
        app.buttons["downloadsButton"].tap()
        XCTAssertTrue(app.navigationBars["Downloads"].waitForExistence(timeout: 5), "Downloads opens")
        app.navigationBars.buttons.firstMatch.tap()
        XCTAssertTrue(searchButton.waitForExistence(timeout: 5), "back on Home")
        searchButton.tap()
        let field = app.searchFields.firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 10), "search field")
        field.tap()
        field.typeText("news")
        sleep(2)
        snapshot("11-search")
        // The keyboard covers the tab bar: cancel the search (iOS 18) or submit it (iOS 26 has no Cancel).
        let cancel = app.buttons["Cancel"]
        if cancel.exists { cancel.tap() } else { field.typeText("\n") }
        sleep(1)

        // A second tap on the current tab goes back to its first screen; the back button if it does not.
        app.tabBars.buttons["Home"].tap()
        if !searchButton.waitForExistence(timeout: 3) { app.navigationBars.buttons.firstMatch.tap() }
        sleep(1)
        snapshot("12-home-after-watching")
        let settings = app.buttons["Settings"].firstMatch
        XCTAssertTrue(settings.waitForExistence(timeout: 5), "settings button")
        settings.tap()
        sleep(1)
        snapshot("13-settings")
    }

    // MARK: - The question about a source, Home hidden

    /// The question over the film, for each reason it is asked; `-uitest-question` asks it without a source that fails.
    func testTheQuestionAboutASource() {
        for (kind, words, action) in [("responding", "isn't responding", "switchAccept"), ("slow", "too slow. Switch", "switchAccept"),
                                      ("slow-alone", "keeps stopping", "slowTryAgain")] {
            launch(["-uitest-reset", "-uitest-fixture", "-uitest-question", kind])
            let play = app.buttons["heroPlay"]
            XCTAssertTrue(play.waitForExistence(timeout: 30), "home carousel")
            play.tap()
            let question = app.staticTexts["switchPromptText"]
            XCTAssertTrue(question.waitForExistence(timeout: 15), "the question: \(kind)")
            XCTAssertTrue(question.label.contains(words), question.label)
            XCTAssertTrue(app.buttons[action].exists, action)
            XCTAssertTrue(app.buttons["switchKeepTrying"].exists)
            sleep(2)
            snapshot("16-question-\(kind)")
            app.terminate()
        }
    }

    /// Home without its carousel, the Row Order page that hides it, and Home with everything hidden.
    func testHomeWithItsCarouselOrEverythingHidden() {
        launch(["-uitest-reset", "-uitest-fixture", "-uitest-home", "no-carousel"])
        let settings = app.buttons["Settings"].firstMatch
        XCTAssertTrue(settings.waitForExistence(timeout: 30), "settings button")
        sleep(3)
        XCTAssertFalse(app.buttons["heroPlay"].exists, "no carousel")
        snapshot("17-home-no-carousel")
        settings.tap()
        let rowOrder = app.buttons["rowOrderRow"].firstMatch
        for _ in 0..<6 where !(rowOrder.exists && rowOrder.isHittable) { app.swipeUp(velocity: .slow) }
        XCTAssertTrue(rowOrder.waitForExistence(timeout: 5), "Row Order in Settings")
        rowOrder.tap()
        XCTAssertTrue(app.navigationBars["Row Order"].waitForExistence(timeout: 5), "Row Order opens")
        sleep(1)
        snapshot("18-row-order")
        app.terminate()

        launch(["-uitest-reset", "-uitest-fixture", "-uitest-home", "empty"])
        XCTAssertTrue(app.staticTexts["homeAllHidden"].waitForExistence(timeout: 30), "where to show the rows again")
        snapshot("19-home-all-hidden")
    }

    // MARK: - Selections

    /// Settings → Row Order → New Selection under Movies: a decade's chip, saved; the Movies tab then shows its row,
    /// whose See All opens its titles.
    func testANewSelectionShowsAsARowOfTheMoviesTab() {
        launch(["-uitest-reset", "-uitest-fixture"])
        XCTAssertTrue(app.tabBars.buttons["Movies"].waitForExistence(timeout: 30), "main interface")
        let settings = app.buttons["Settings"].firstMatch
        XCTAssertTrue(settings.waitForExistence(timeout: 10), "settings button")
        settings.tap()
        let rowOrder = app.buttons["rowOrderRow"].firstMatch
        for _ in 0..<6 where !(rowOrder.exists && rowOrder.isHittable) { app.swipeUp(velocity: .slow) }
        XCTAssertTrue(rowOrder.waitForExistence(timeout: 5), "Row Order in Settings")
        rowOrder.tap()
        let newSelection = app.buttons["newSelection-movie"].firstMatch
        for _ in 0..<8 where !(newSelection.exists && newSelection.isHittable) { app.swipeUp(velocity: .slow) }
        XCTAssertTrue(newSelection.waitForExistence(timeout: 5), "New Selection under Movies")
        newSelection.tap()
        let year = Calendar.current.component(.year, from: .now)
        let decade = app.buttons["tag-decade:\(year - year % 10)"].firstMatch
        for _ in 0..<6 where !(decade.exists && decade.isHittable) { app.swipeUp(velocity: .slow) }
        XCTAssertTrue(decade.waitForExistence(timeout: 5), "this decade's chip")
        decade.tap()
        snapshot("14-new-selection")
        app.buttons["saveSelection"].firstMatch.tap()
        sleep(1)
        // Its row in the list of the Movies tab's rows, then back to Home: Settings closes.
        let edit = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'editSelection-movie-'")).firstMatch
        for _ in 0..<4 where !edit.waitForExistence(timeout: 2) { app.swipeUp(velocity: .slow) }
        XCTAssertTrue(edit.exists, "the selection among the rows")
        app.navigationBars.buttons.element(boundBy: 0).tap()
        let done = app.buttons["Done"].firstMatch
        if done.waitForExistence(timeout: 3) { done.tap() } else { app.swipeDown(velocity: .fast) }
        app.tabBars.buttons["Movies"].tap()
        let shelf = app.otherElements["shelf-selection"].firstMatch
        let anyShelf = app.descendants(matching: .any).matching(identifier: "shelf-selection").firstMatch
        for _ in 0..<6 where !(shelf.exists || anyShelf.exists) { app.swipeUp(velocity: .slow) }
        XCTAssertTrue(anyShelf.waitForExistence(timeout: 10), "the selection's row in Movies")
        snapshot("15-selection-row")
    }

    /// Settings → My Selections: none at first; New Selection's page saves one, which the list then shows.
    func testMySelectionsOpensFromSettingsAndListsANewSelection() {
        launch(["-uitest-reset", "-uitest-fixture"])
        XCTAssertTrue(app.tabBars.buttons["Movies"].waitForExistence(timeout: 30), "main interface")
        let settings = app.buttons["Settings"].firstMatch
        XCTAssertTrue(settings.waitForExistence(timeout: 10), "settings button")
        settings.tap()
        let row = app.buttons["selectionsRow"].firstMatch
        for _ in 0..<6 where !(row.exists && row.isHittable) { app.swipeUp(velocity: .slow) }
        XCTAssertTrue(row.waitForExistence(timeout: 5), "My Selections in Settings")
        row.tap()
        XCTAssertTrue(app.staticTexts["selectionsNone"].waitForExistence(timeout: 5), "no selection yet")
        let newSelection = app.buttons["newSelection"].firstMatch
        XCTAssertTrue(newSelection.waitForExistence(timeout: 5), "New Selection")
        newSelection.tap()
        let year = Calendar.current.component(.year, from: .now)
        let decade = app.buttons["tag-decade:\(year - year % 10)"].firstMatch
        for _ in 0..<6 where !(decade.exists && decade.isHittable) { app.swipeUp(velocity: .slow) }
        XCTAssertTrue(decade.waitForExistence(timeout: 5), "this decade's chip")
        decade.tap()
        app.buttons["saveSelection"].firstMatch.tap()
        let made = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'selection-'")).firstMatch
        XCTAssertTrue(made.waitForExistence(timeout: 5), "the new selection in the list")
        XCTAssertFalse(app.staticTexts["selectionsNone"].exists)
    }

    // MARK: - Languages chosen from Home's suggestion

    /// Home's "Show only your languages?": a language turned off from "Choose…", then Ondo left and opened again.
    private func chooseALanguageThenRelaunch(closingTheSheet: Bool) {
        launch(["-uitest-reset", "-uitest-fixture", "-uitest-languages"])
        let card = app.staticTexts["Show only your languages?"]
        XCTAssertTrue(card.waitForExistence(timeout: 20), "the suggestion shows")
        let choose = app.buttons["Choose…"]
        for _ in 0..<5 where !choose.isHittable { app.swipeUp() }
        choose.tap()
        let german = app.switches.matching(NSPredicate(format: "label BEGINSWITH 'DE'")).firstMatch
        XCTAssertTrue(german.waitForExistence(timeout: 5), "German in the categories screen")
        german.coordinate(withNormalizedOffset: CGVector(dx: 0.95, dy: 0.5)).tap()
        XCTAssertEqual(german.value as? String, "0", "German turned off")
        snapshot("languages-chosen")
        if closingTheSheet {
            app.buttons["Done"].tap()
            XCTAssertTrue(card.waitForNonExistence(timeout: 5), "answered: the suggestion goes")
        }
        // Left as a viewer leaves it: to the Home Screen, then closed.
        XCUIDevice.shared.press(.home)
        sleep(2)
        app.terminate()

        launch(["-uitest-fixture", "-uitest-languages"])
        XCTAssertTrue(app.tabBars.buttons["Movies"].waitForExistence(timeout: 20))
        sleep(3)
        snapshot("languages-relaunched")
        XCTAssertFalse(card.exists, "the suggestion does not come back")
        app.tabBars.buttons["Movies"].tap()
        let filter = app.buttons["categoryFilter"].firstMatch
        XCTAssertTrue(filter.waitForExistence(timeout: 5))
        filter.tap()
        let germanAgain = app.switches.matching(NSPredicate(format: "label BEGINSWITH 'DE'")).firstMatch
        XCTAssertTrue(germanAgain.waitForExistence(timeout: 5))
        XCTAssertEqual(germanAgain.value as? String, "0", "German still off after the relaunch")
        let english = app.switches.matching(NSPredicate(format: "label BEGINSWITH 'EN'")).firstMatch
        XCTAssertEqual(english.value as? String, "1", "English still on")
    }

    func testLanguagesChosenFromTheSuggestionStayAfterARelaunch() {
        chooseALanguageThenRelaunch(closingTheSheet: true)
    }

    func testLanguagesChosenStayWhenOndoIsLeftWithTheScreenOpen() {
        chooseALanguageThenRelaunch(closingTheSheet: false)
    }
}
