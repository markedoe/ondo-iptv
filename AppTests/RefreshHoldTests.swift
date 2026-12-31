import XCTest
import IPTVCore
import Observation
@testable import Ondo

/// Nothing is refreshed while something plays, whoever asks and whatever plays; a refresh under way stops when
/// playback starts, and everything held runs once after it (docs/PLAYBACK-RECOVERY.md). A new way to refresh is added to
/// `testNothingIsRefreshedWhileSomethingPlaysWhateverTheTrigger`, a new way to play to `testEveryPlaybackHoldsTheRefreshes`.
@MainActor
final class RefreshHoldTests: XCTestCase {
    private var root: URL!
    private var provider: Provider!
    private var models: [AppModel] = []

    override func setUp() async throws {
        root = FileManager.default.temporaryDirectory.appendingPathComponent("OndoRefreshHold-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        provider = try Provider()
    }

    override func tearDown() async throws {
        provider.gate.open()
        for model in models {
            model.refreshHold.onStart = nil
            model.refreshHold.task?.cancel()
            model.refreshHold.restTask?.cancel()
            model.closeMultiview()
            for session in model.sessions.values { session.controller.stop() }
        }
        models = []
        try? FileManager.default.removeItem(at: root)
    }

    // MARK: Fixtures

    /// A model with one playlist of the provider open (one film, one series, one channel) and its guide loaded.
    private func opened(token: Bool = false) async throws -> (AppModel, Playlist, URL) {
        let base = try await provider.server.start()
        let folder = root.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let secrets = InMemorySecretStore()
        if token { _ = secrets.set("example-tmdb-token", for: Keychain.tmdbKey) }
        let model = AppModel(storageRoot: folder, secrets: secrets, reminderScheduler: InMemoryReminderScheduler())
        models.append(model)
        await model.bootstrap()
        model.refreshHold.delay = .milliseconds(150)
        try await model.addPlaylist(Playlist(name: "Test", source: .remote(base.appending(path: "list.m3u")), autoRefreshHours: 24))
        try await settle { !model.epg.isEmpty && model.epgPhase == .loaded && model.refreshHold.running.isEmpty }
        XCTAssertFalse(model.epg.isEmpty)
        XCTAssertEqual(model.content.movies.count, 1)
        return (model, try XCTUnwrap(model.activePlaylist), base)
    }

    private func settle(_ done: () -> Bool) async throws {
        for _ in 0..<800 where !done() { try await Task.sleep(for: .milliseconds(10)) }
    }

    private func item(_ type: ContentType, _ playlist: Playlist, live: Bool = false) -> PlaybackItem {
        PlaybackItem(reference: MediaReference(playlistID: playlist.id, type: type, itemID: "one"), title: "One",
                     streamURL: URL(string: "http://127.0.0.1:9/one")!, isLive: live)
    }

    /// A player opened as `present` does, not started: nothing is opened for real.
    @discardableResult
    private func play(_ item: PlaybackItem, in model: AppModel) -> PlaybackSession {
        let session = PlaybackSession(queue: [item], index: 0)
        model.sessions[session.id] = session
        model.followPlayback(of: session)
        model.playbackOpened()
        return session
    }

    private func kept(_ model: AppModel, _ id: UUID) -> PlaylistContent? {
        model.cacheStore.load(PlaylistContent.self, name: "content-\(id.uuidString)")
    }

    // MARK: Every trigger

    private struct Trigger {
        let name: String
        let run: @MainActor () async throws -> Void
        let waits: @MainActor () -> Bool
    }

    func testNothingIsRefreshedWhileSomethingPlaysWhateverTheTrigger() async throws {
        let (model, playlist, base) = try await opened(token: true)
        let hold = model.refreshHold
        let film = ShowcaseItem.movie(try XCTUnwrap(model.content.movies.first))
        let series = try XCTUnwrap(model.content.series.first)
        // A channel: it held nothing before.
        let channel = play(item(.live, playlist, live: true), in: model)
        let (asked, started) = (provider.server.requests.count, hold.starts)
        let synced = Playlist(name: "Other", source: .remote(base.appending(path: "other.m3u")), autoRefreshHours: 0)
        func current() -> Playlist { model.activePlaylist ?? playlist }

        let triggers: [Trigger] = [
            Trigger(name: "the viewer refreshes the playlist") { await model.refreshActivePlaylist() }
                waits: { hold.catalogues == [playlist.id] && hold.guide == playlist.id && hold.guideIsForced && model.bannerMessage != nil },
            Trigger(name: "the viewer refreshes the guide") { model.refreshGuide() }
                waits: { hold.guide == playlist.id && hold.guideIsForced && model.bannerMessage != nil },
            Trigger(name: "the daily refresh is due") {
                var due = current()
                due.lastRefreshedAt = Date(timeIntervalSinceNow: -48 * 3_600)
                await model.activate(due)
            } waits: { hold.catalogues == [playlist.id] },
            Trigger(name: "Clear Cache") { await model.clearCaches() } waits: { hold.guide == playlist.id && hold.guideIsForced },
            Trigger(name: "another guide address") {
                var changed = current()
                changed.epgURLs = [base.appending(path: "guide2.xml")]
                await model.updatePlaylist(changed)
            } waits: { hold.guide == playlist.id && hold.guideIsForced },
            Trigger(name: "another address, from sync") {
                var changed = current()
                changed.source = .remote(base.appending(path: "moved.m3u"))
                await model.updatePlaylist(changed, recordsSyncChange: false)
            } waits: { hold.catalogues == [playlist.id] && hold.guide == playlist.id },
            Trigger(name: "a playlist from sync") { await model.addSyncedPlaylists([synced]) } waits: { hold.catalogues == [synced.id] },
            Trigger(name: "the awards") { await model.updateAwardsIfNeeded(from: base.appending(path: "awards.json")) }
                waits: { hold.awards != nil && model.settings.awardsCheckedAt == nil },
            Trigger(name: "the trending titles") { await model.loadTrending() } waits: { hold.screensAsked },
            Trigger(name: "the carousel's releases") { await model.fillCarouselReleases() } waits: { hold.screensAsked },
            Trigger(name: "a grid's ratings") { await model.fillRatingSort([film]) } waits: { hold.screensAsked },
            Trigger(name: "Home's details") { _ = model.screenMetadataWaits() } waits: { hold.screensAsked },
            Trigger(name: "a title's page") { await model.loadTMDbMetadata(for: film) } waits: { model.tmdbMetadata.queue.contains(film.id) },
            Trigger(name: "the cards of a row") {
                model.prefetchMetadata([.series(series)])
                try await Task.sleep(for: .milliseconds(400))
            } waits: { model.tmdbMetadata.queue.contains(ShowcaseItem.series(series).id) },
            Trigger(name: "a season's page") { await model.loadTMDbSeason(of: series, season: 1) } waits: { !hold.seasons.isEmpty },
        ]
        for trigger in triggers {
            hold.catalogues = []
            hold.guide = nil
            hold.guideIsForced = false
            hold.screensAsked = false
            model.bannerMessage = nil
            try await trigger.run()
            try await Task.sleep(for: .milliseconds(150))
            XCTAssertTrue(trigger.waits(), "\(trigger.name): it does not wait")
            XCTAssertEqual(provider.server.requests.count, asked, "\(trigger.name): asked under the player")
            XCTAssertEqual(hold.starts, started, "\(trigger.name): started under the player")
            XCTAssertFalse(model.isRefreshing, trigger.name)
            XCTAssertEqual(model.phase, .loaded, trigger.name)
            XCTAssertEqual(model.epgPhase, .loaded, trigger.name)
            XCTAssertEqual(model.content.movies.count, 1, trigger.name)
            XCTAssertFalse(model.epg.isEmpty, "\(trigger.name): the guide on screen stays")
        }

        // No request leaves for TMDb from a test: the token goes, the rest of what waited runs.
        model.storeTMDbCredential(nil)
        hold.addCatalogue(playlist.id)
        hold.addCatalogue(synced.id)
        hold.addGuide(playlist.id, isForced: true)
        hold.screensAsked = true
        let revision = model.tmdbMetadata.resumeRevision

        // Another title: nothing starts between the two.
        model.endSession(channel)
        let next = play(item(.movie, playlist), in: model)
        try await Task.sleep(for: .milliseconds(500))
        XCTAssertEqual(provider.server.requests.count, asked, "going to another title starts nothing")
        XCTAssertEqual(model.tmdbMetadata.resumeRevision, revision)

        // The end: each once.
        hold.delay = .seconds(1)
        model.endSession(next)
        try await Task.sleep(for: .milliseconds(50))
        XCTAssertEqual(provider.server.requests.count, asked, "not before the delay")
        try await settle { self.provider.server.requests.count >= asked + 5 && !model.isRefreshing && !model.epgPhase.isLoading }
        try await Task.sleep(for: .milliseconds(400))
        XCTAssertEqual(provider.server.requests.dropFirst(asked).map(\.path).sorted(), ["/awards.json", "/guide.xml", "/guide2.xml", "/moved.m3u", "/other.m3u"],
                       "each once")
        XCTAssertEqual(model.tmdbMetadata.resumeRevision, revision + 1, "Home and the grids ask again")
        XCTAssertEqual(hold.catalogues, [])
        XCTAssertNil(hold.guide)
        XCTAssertNil(hold.awards)
        XCTAssertNotNil(kept(model, synced.id))
    }

    /// Whatever plays: a film, an episode, a channel, a replay; paused, in picture in picture, heard behind the app,
    /// side by side; and however long.
    func testEveryPlaybackHoldsTheRefreshes() async throws {
        let playbacks: [(name: String, open: @MainActor (AppModel, Playlist) -> @MainActor () -> Void)] = [
            ("film", { model, playlist in
                let session = self.play(self.item(.movie, playlist), in: model)
                return { model.endSession(session) }
            }),
            ("episode", { model, playlist in
                let session = self.play(self.item(.series, playlist), in: model)
                return { model.endSession(session) }
            }),
            ("channel", { model, playlist in
                let session = self.play(self.item(.live, playlist, live: true), in: model)
                return { model.endSession(session) }
            }),
            ("replay", { model, playlist in
                let session = PlaybackSession(queue: [self.item(.live, playlist, live: true)], index: 0)
                session.catchupItem = { item, _, _, _ in item }
                XCTAssertTrue(session.playFromArchive(start: Date(timeIntervalSinceNow: -3_600), end: Date(), title: nil))
                model.sessions[session.id] = session
                model.playbackOpened()
                return { model.endSession(session) }
            }),
            ("paused film", { model, playlist in
                let session = self.play(self.item(.movie, playlist), in: model)
                session.pause()
                return { model.endSession(session) }
            }),
            ("picture in picture", { model, playlist in
                let session = self.play(self.item(.movie, playlist), in: model)
                model.pictureInPictureSession = session
                return { model.endSession(session) }
            }),
            ("behind the app", { model, playlist in
                let session = self.play(self.item(.live, playlist, live: true), in: model)
                model.setInForeground(false)
                return {
                    model.endSession(session)
                    model.setInForeground(true)
                }
            }),
            ("side by side", { model, playlist in
                _ = model.multiview.add(self.item(.live, playlist, live: true)) { _ in }
                model.playbackOpened()
                return { model.closeMultiview() }
            }),
        ]
        for playback in playbacks {
            let (model, playlist, _) = try await opened()
            let close = playback.open(model, playlist)
            let asked = provider.server.requests.count
            await model.refreshActivePlaylist()
            // Longer than the delay: only the end of playback lets it go.
            try await Task.sleep(for: .milliseconds(400))
            XCTAssertEqual(provider.server.requests.count, asked, playback.name)
            XCTAssertEqual(model.refreshHold.catalogues, [playlist.id], playback.name)
            close()
            try await settle { self.provider.server.requests.count >= asked + 2 && !model.isRefreshing }
            XCTAssertEqual(provider.server.requests.dropFirst(asked).map(\.path).sorted(), ["/guide.xml", "/list.m3u"], playback.name)
        }
    }

    /// Adding a playlist, or changing its address, in its form is not a refresh: the viewer waits for the answer. It is
    /// checked, loaded and kept while something plays; its guide alone waits, and nothing is downloaded twice.
    func testAPlaylistIsAddedAndEditedWhileSomethingPlays() async throws {
        let (model, playlist, base) = try await opened()
        let hold = model.refreshHold
        let session = play(item(.movie, playlist), in: model)
        await model.refreshActivePlaylist()
        XCTAssertEqual(hold.catalogues, [playlist.id])
        let asked = provider.server.requests.count
        func paths() -> [String] { provider.server.requests.dropFirst(asked).map(\.path) }

        try await model.addPlaylist(Playlist(name: "New", source: .remote(base.appending(path: "new.m3u")), autoRefreshHours: 0))
        var added = try XCTUnwrap(model.activePlaylist)
        XCTAssertEqual(added.name, "New")
        XCTAssertEqual(model.phase, .loaded)
        XCTAssertEqual(model.content.movies.count, 1)
        XCTAssertNotNil(kept(model, added.id))
        try await settle { hold.guide == added.id }
        XCTAssertEqual(hold.guide, added.id, "its guide waits")
        XCTAssertTrue(model.epg.isEmpty, "not the other playlist's guide")
        guard case .waiting = model.epgPhase else { return XCTFail("the guide page says that it waits: \(model.epgPhase)") }
        XCTAssertEqual(paths(), ["/new.m3u"])

        // Another address: checked first.
        provider.hasSecondFilm = true
        added.source = .remote(base.appending(path: "edited.m3u"))
        try await model.saveEditedPlaylist(added)
        XCTAssertEqual(model.activePlaylist?.source, added.source)
        XCTAssertEqual(model.content.movies.count, 2)
        XCTAssertEqual(kept(model, added.id)?.movies.count, 2)
        XCTAssertEqual(paths(), ["/new.m3u", "/edited.m3u"])

        // One the provider refuses is not saved, and says why.
        var wrong = added
        wrong.source = .remote(base.appending(path: "missing"))
        do {
            try await model.saveEditedPlaylist(wrong)
            XCTFail("the provider has none there")
        } catch { XCTAssertFalse(error is RefreshHold.Stopped, "\(error)") }
        XCTAssertEqual(model.activePlaylist?.source, added.source)

        // After playback: the refresh asked for before, and the guide; neither the added nor the edited one again.
        let before = provider.server.requests.count
        model.endSession(session)
        try await settle { self.provider.server.requests.count >= before + 2 && hold.running.isEmpty }
        try await Task.sleep(for: .milliseconds(300))
        XCTAssertEqual(provider.server.requests.dropFirst(before).map(\.path).sorted(), ["/guide.xml", "/list.m3u"])
    }

    /// Something that starts to play while a playlist is being added does not stop it.
    func testPlaybackDoesNotStopAPlaylistBeingAdded() async throws {
        let (model, playlist, base) = try await opened()
        provider.gate.close()
        let asked = provider.server.requests.count
        let adding = Task {
            try await model.addPlaylist(Playlist(name: "New", source: .remote(base.appending(path: "new.m3u")), autoRefreshHours: 0))
        }
        try await settle { self.provider.server.requests.count > asked }
        play(item(.live, playlist, live: true), in: model)
        provider.gate.open()
        try await adding.value
        XCTAssertEqual(model.activePlaylist?.name, "New")
        XCTAssertEqual(model.phase, .loaded)
        XCTAssertEqual(provider.server.requests.count, asked + 1)
    }

    /// The limit of the hold: a player that failed, or that stays paused or at the end for long enough, wherever it shows,
    /// no longer holds the refreshes; one that plays does for as long as it plays. The viewer resumes: a refresh under way
    /// stops.
    func testAPlayerThatPlaysNothingAnyMoreHoldsNothing() async throws {
        let failed = PlayerController.State.failed(message: "Gone", attribution: .provider)
        let rests: [(name: String, state: PlayerController.State, inPicture: Bool)] = [
            ("failed", failed, false), ("paused", .paused, false), ("ended", .ended, false), ("paused in picture in picture", .paused, true),
        ]
        for rest in rests {
            let (model, playlist, _) = try await opened()
            let hold = model.refreshHold
            hold.pauseLimit = .milliseconds(1_500)
            let session = play(item(.movie, playlist), in: model)
            if rest.inPicture { model.pictureInPictureSession = session }
            let asked = provider.server.requests.count
            session.controller.state = .playing
            await model.refreshActivePlaylist()
            try await Task.sleep(for: .milliseconds(1_800))
            XCTAssertEqual(provider.server.requests.count, asked, "\(rest.name): it plays, however long")

            if rest.state != failed {
                // A pause that is interrupted starts again.
                session.controller.state = rest.state
                try await Task.sleep(for: .milliseconds(800))
                session.controller.state = .playing
                session.controller.state = rest.state
                try await Task.sleep(for: .milliseconds(800))
                XCTAssertTrue(model.holdsRefreshes, "\(rest.name): not long enough")
                XCTAssertEqual(provider.server.requests.count, asked, rest.name)
            } else {
                session.controller.state = rest.state
            }
            try await settle { self.provider.server.requests.count >= asked + 2 && hold.waitingSince.isEmpty && hold.running.isEmpty }
            XCTAssertEqual(provider.server.requests.dropFirst(asked).map(\.path).sorted(), ["/guide.xml", "/list.m3u"], rest.name)
            XCTAssertTrue(model.isPlayingAnything, "\(rest.name): its player is still open")

            // Asked for now, it runs; the viewer resumes, it stops and waits.
            provider.gate.close()
            let before = provider.server.requests.count
            let refresh = Task { await model.refreshActivePlaylist() }
            try await settle { self.provider.server.requests.count > before }
            XCTAssertTrue(model.isRefreshing, rest.name)
            session.controller.state = .loading
            XCTAssertFalse(model.isRefreshing, "\(rest.name): at once")
            XCTAssertEqual(hold.catalogues, [playlist.id], rest.name)
            await refresh.value
            provider.gate.open()
            model.endSession(session)
            try await settle { hold.waitingSince.isEmpty && hold.running.isEmpty }
        }
    }

    /// A title a Chromecast plays is paused here: it plays, however long.
    func testATitleOnAChromecastHoldsTheRefreshes() async throws {
        let (model, playlist, _) = try await opened()
        model.refreshHold.pauseLimit = .milliseconds(100)
        let session = play(item(.movie, playlist), in: model)
        session.controller.isCasting = true
        session.controller.state = .paused
        try await Task.sleep(for: .milliseconds(300))
        XCTAssertTrue(model.holdsRefreshes)
        session.controller.isCasting = false
        XCTAssertTrue(model.holdsRefreshes, "paused here from now on")
        try await settle { !model.holdsRefreshes }
        XCTAssertFalse(model.holdsRefreshes)
    }

    /// What has waited for more than a day, the app closed meanwhile or not, runs as soon as a playback ends: a viewer who
    /// starts another title before the delay is over would never let it run. Going to another title still starts nothing.
    func testARefreshHeldForADayRunsAtTheNextEndOfAPlayback() async throws {
        let (first, playlist, _) = try await opened()
        play(item(.movie, playlist), in: first)
        await first.refreshActivePlaylist()
        XCTAssertEqual(first.refreshHold.waitingSince.count, 2, "the catalogue and the guide")

        let model = AppModel(storageRoot: first.userStore.directory.deletingLastPathComponent(), secrets: first.secrets,
                             reminderScheduler: InMemoryReminderScheduler())
        models.append(model)
        await model.bootstrap()
        try await settle { !model.epg.isEmpty && model.epgPhase == .loaded }
        let hold = model.refreshHold
        hold.delay = .seconds(60)
        XCTAssertEqual(hold.waitingSince[RefreshHold.key(.catalogue, playlist.id)], first.refreshHold.waitingSince[RefreshHold.key(.catalogue, playlist.id)])
        var session = play(item(.movie, playlist), in: model)
        await model.refreshActivePlaylist()
        let asked = provider.server.requests.count
        model.endSession(session)
        try await Task.sleep(for: .milliseconds(300))
        XCTAssertEqual(provider.server.requests.count, asked, "after the delay: it has not waited for long")

        hold.now = { Date(timeIntervalSinceNow: 25 * 3_600) }
        session = play(item(.movie, playlist), in: model)
        model.endSession(session)
        session = play(item(.live, playlist, live: true), in: model)
        try await Task.sleep(for: .milliseconds(300))
        XCTAssertEqual(provider.server.requests.count, asked, "another title")
        model.endSession(session)
        try await settle { self.provider.server.requests.count >= asked + 2 && hold.waitingSince.isEmpty }
        XCTAssertEqual(provider.server.requests.dropFirst(asked).map(\.path).sorted(), ["/guide.xml", "/list.m3u"])
        XCTAssertTrue(hold.waitingSince.isEmpty, "it ran")
    }

    /// The address or the login of a playlist changed on another device while something plays, open here or not, then the
    /// app is closed: the catalogue kept is the old address's, however recent, and the next launch downloads the new one's.
    func testAnAddressChangedBySyncIsDownloadedAtTheNextLaunch() async throws {
        let (first, playlist, base) = try await opened()
        let other = Playlist(name: "Other", source: .remote(base.appending(path: "other.m3u")), autoRefreshHours: 24)
        await first.addSyncedPlaylists([other])
        try await settle { first.playlists.last?.lastRefreshedAt != nil }
        // Checked a moment ago, unchanged.
        await first.refreshContent(of: playlist, silent: true)
        XCTAssertNotNil(first.checkedUnchangedAt[playlist.id.uuidString])
        play(item(.movie, playlist), in: first)
        for (id, path) in [(playlist.id, "moved.m3u"), (other.id, "moved-other.m3u")] {
            var changed = try XCTUnwrap(first.playlists.first { $0.id == id })
            XCTAssertFalse(first.needsRefresh(changed), path)
            changed.source = .remote(base.appending(path: path))
            await first.updatePlaylist(changed, recordsSyncChange: false)
            XCTAssertTrue(first.needsRefresh(try XCTUnwrap(first.playlists.first { $0.id == id })), path)
        }

        provider.hasSecondFilm = true
        let asked = provider.server.requests.count
        let model = AppModel(storageRoot: first.userStore.directory.deletingLastPathComponent(), secrets: first.secrets,
                             reminderScheduler: InMemoryReminderScheduler())
        models.append(model)
        await model.bootstrap()
        try await settle { model.content.movies.count == 2 }
        XCTAssertEqual(model.content.movies.count, 2)
        XCTAssertTrue(provider.server.requests.dropFirst(asked).contains { $0.path == "/moved.m3u" })
        await model.activate(try XCTUnwrap(model.playlists.last))
        try await settle { model.content.movies.count == 2 && model.contentPlaylistID == other.id }
        XCTAssertEqual(model.content.movies.count, 2)
        XCTAssertTrue(provider.server.requests.contains { $0.path == "/moved-other.m3u" })
    }

    /// A playlist never downloaded, opened while something plays (picture in picture): the screen says what it waits for,
    /// without a progress indicator, and the playlist loads afterwards.
    func testAPlaylistOpenedForTheFirstTimeWaitsAndSaysSo() async throws {
        let (model, playlist, base) = try await opened()
        let session = play(item(.movie, playlist), in: model)
        let other = Playlist(name: "Other", source: .remote(base.appending(path: "other.m3u")), autoRefreshHours: 0)
        await model.addSyncedPlaylists([other])
        await model.activate(other)
        try await settle { model.refreshHold.guide == other.id }
        guard case .waiting = model.phase else { return XCTFail("\(model.phase)") }
        XCTAssertFalse(model.isRefreshing)
        guard case .waiting = model.epgPhase else { return XCTFail("the guide: \(model.epgPhase)") }
        model.endSession(session)
        try await settle { model.phase == .loaded && model.epgPhase == .loaded }
        XCTAssertEqual(model.phase, .loaded)
        XCTAssertEqual(model.epgPhase, .loaded)
        XCTAssertFalse(model.epg.isEmpty)
        XCTAssertEqual(model.content.movies.count, 1)
    }

    /// The provider's details a page kept, now old: shown as they are while something plays, asked again after it. A title
    /// without any is not a refresh: its details (a series' episodes) still come.
    func testOldDetailsWaitAndMissingOnesDoNot() async throws {
        let base = try await provider.server.start()
        let model = AppModel(storageRoot: root, secrets: InMemorySecretStore(), reminderScheduler: InMemoryReminderScheduler())
        models.append(model)
        await model.bootstrap()
        model.refreshHold.delay = .milliseconds(150)
        try await model.addPlaylist(Playlist(
            name: "Panel", source: .xtream(XtreamCredentials(server: base, username: "viewer", password: "example")), autoRefreshHours: 0
        ))
        let movie = try XCTUnwrap(model.content.movies.first)
        let series = try XCTUnwrap(model.content.series.first)
        func asked(_ action: String) -> Int { provider.server.requests.filter { $0.query["action"] == action }.count }
        let session = play(item(.movie, try XCTUnwrap(model.activePlaylist)), in: model)

        _ = await model.details(for: movie)
        _ = try await model.details(for: series)
        XCTAssertEqual(asked("get_vod_info"), 1, "none yet")
        XCTAssertEqual(asked("get_series_info"), 1, "none yet")

        model.movieDetailsFetchedAt[movie.id] = .distantPast
        model.seriesDetailsFetchedAt[series.id] = .distantPast
        let shown = await model.details(for: movie)
        XCTAssertEqual(shown?.plot, "A lake.")
        _ = try await model.details(for: series)
        XCTAssertEqual(asked("get_vod_info"), 1, "old ones wait")
        XCTAssertEqual(asked("get_series_info"), 1, "old ones wait")

        model.endSession(session)
        try await settle { asked("get_vod_info") == 2 && asked("get_series_info") == 2 }
        XCTAssertEqual(asked("get_vod_info"), 2)
        XCTAssertEqual(asked("get_series_info"), 2)
    }

    // MARK: Nothing new

    /// A refresh that brings the same playlist costs its download and one comparison: nothing is built, saved, sorted
    /// again or redrawn. Only the date of the last update moves, and it is still known at the next launch.
    func testAnUnchangedPlaylistCostsNothing() async throws {
        let (model, playlist, _) = try await opened()
        let hold = model.refreshHold
        func document(_ store: FileStore, _ name: String) throws -> Date {
            try XCTUnwrap(FileManager.default.attributesOfItem(atPath: store.url(for: name).path)[.modificationDate] as? Date)
        }
        // As the launch leaves it: read from the disk.
        let relaunched = AppModel(storageRoot: model.userStore.directory.deletingLastPathComponent(), secrets: model.secrets,
                                  reminderScheduler: InMemoryReminderScheduler())
        models.append(relaunched)
        await relaunched.bootstrap()
        try await settle { !relaunched.epg.isEmpty && relaunched.epgPhase == .loaded }

        for (name, model) in [("just added", model), ("read from the disk", relaunched)] {
            // What follows the opening of a playlist has settled.
            await model.awardsTask?.value
            await model.peopleTask?.value
            try await Task.sleep(for: .milliseconds(100))
            let hold = model.refreshHold
            let category = try XCTUnwrap(model.content.movieCategories.first)
            XCTAssertEqual(model.movies(in: category, sort: .name).count, 1)
            let (built, sorts, started) = (model.content.fetchedAt, model.listSorts, hold.starts[.catalogue] ?? 0)
            let catalogue = try document(model.cacheStore, "content-\(playlist.id.uuidString)")
            let documents = try document(model.userStore, "playlists")
            let shown = try XCTUnwrap(model.lastRefresh(of: playlist))
            let trending = model.trendingKey
            let redrawn = Flag()
            withObservationTracking {
                _ = (model.content, model.index, model.playlists, model.activePlaylist, model.phase, model.movieAwards, model.posterScores)
            } onChange: { redrawn.set() }
            try await Task.sleep(for: .milliseconds(30))

            await model.refreshContent(of: playlist, silent: true)

            XCTAssertFalse(redrawn.value, "\(name): nothing to redraw")
            XCTAssertEqual(hold.starts[.catalogue], started + 2, "\(name): the download and the comparison only")
            XCTAssertEqual(try document(model.cacheStore, "content-\(playlist.id.uuidString)"), catalogue, "\(name): not saved again")
            XCTAssertEqual(try document(model.userStore, "playlists"), documents, "\(name): nor the playlists")
            XCTAssertEqual(model.content.fetchedAt, built, name)
            XCTAssertEqual(model.movies(in: category, sort: .name).count, 1)
            XCTAssertEqual(model.listSorts, sorts, "\(name): not sorted again")
            XCTAssertGreaterThan(try XCTUnwrap(model.lastRefresh(of: playlist)), shown, "\(name): the date moves")
            XCTAssertNotEqual(model.trendingKey, trending, "\(name): the trending titles are asked for again")
        }

        // The date outlives the app; a changed playlist is still seen, saved and shown.
        let date = try XCTUnwrap(relaunched.lastRefresh(of: playlist))
        XCTAssertEqual(model.userStore.load([String: Date].self, name: AppModel.checksDocumentName)?[playlist.id.uuidString], date)
        provider.hasSecondFilm = true
        await model.refreshContent(of: playlist, silent: true)
        XCTAssertEqual(model.content.movies.count, 2)
        XCTAssertEqual(kept(model, playlist.id)?.movies.count, 2)
        XCTAssertTrue(hold.catalogues.isEmpty)
    }

    // MARK: In the middle of a refresh

    /// Playback starts at each step of a refresh: the download and reading, the comparison, the saving, the build of the
    /// catalogue, then the guide's download, index and saving. What is on screen and on disk stays whole, nothing turns
    /// any more, and the refresh runs again once after playback.
    func testPlaybackStopsARefreshAtEveryStep() async throws {
        for (work, steps) in [(RefreshHold.Work.catalogue, 4), (.guide, 3)] {
            for step in 1...steps {
                let place = "\(work), step \(step)"
                let (model, playlist, _) = try await opened()
                let hold = model.refreshHold
                provider.hasSecondFilm = true
                defer { provider.hasSecondFilm = false }
                var count = 0
                var session: PlaybackSession?
                hold.onStart = { [weak self, weak model] kind in
                    guard let self, let model, kind == work, session == nil else { return }
                    count += 1
                    if count == step { session = self.play(self.item(.movie, playlist), in: model) }
                }
                await model.refreshActivePlaylist()
                try await settle { session != nil && !model.epgPhase.isLoading }
                let playing = try XCTUnwrap(session, "\(place) never came")
                XCTAssertFalse(model.isRefreshing, place)
                XCTAssertEqual(model.phase, .loaded, place)
                XCTAssertEqual(model.epgPhase, .loaded, place)
                XCTAssertTrue(hold.running.isEmpty, place)
                XCTAssertNil(model.bannerMessage, "\(place): stopped, not failed")
                let films = model.content.movies.count
                XCTAssertEqual(films, work == .catalogue ? 1 : 2, "\(place): all of the old catalogue, or all of the new one")
                XCTAssertEqual(model.index.moviesByID.count, films, place)
                XCTAssertFalse(model.epg.isEmpty, place)
                let saved = try XCTUnwrap(kept(model, playlist.id), place).movies.count
                if work == .catalogue, step < 3 { XCTAssertEqual(saved, 1, place) } else { XCTAssertTrue((1...2).contains(saved), place) }
                if work == .catalogue { XCTAssertEqual(hold.catalogues, [playlist.id], place) }
                XCTAssertEqual(hold.guide, playlist.id, place)

                // A request stopped as it left may still arrive.
                try await Task.sleep(for: .milliseconds(200))
                let asked = provider.server.requests.count
                try await Task.sleep(for: .milliseconds(300))
                XCTAssertEqual(provider.server.requests.count, asked, "\(place): nothing goes on under the player")
                XCTAssertEqual(model.content.movies.count, films, place)

                model.endSession(playing)
                try await settle { model.content.movies.count == 2 && hold.guide == nil && !model.isRefreshing && !model.epgPhase.isLoading && hold.running.isEmpty }
                try await Task.sleep(for: .milliseconds(300))
                XCTAssertEqual(model.content.movies.count, 2, "\(place): after playback")
                XCTAssertEqual(provider.server.requests.dropFirst(asked).map(\.path).sorted(),
                               work == .catalogue ? ["/guide.xml", "/list.m3u"] : ["/guide.xml"], "\(place): once")
            }
        }
    }

    /// A download the provider is slow to answer: it stops at once, with its indicator, and its late answer is dropped.
    func testADownloadUnderWayStopsAtOnce() async throws {
        let (model, playlist, _) = try await opened()
        provider.hasSecondFilm = true
        provider.gate.close()
        let asked = provider.server.requests.count
        let refresh = Task { await model.refreshActivePlaylist() }
        try await settle { self.provider.server.requests.count > asked }
        XCTAssertTrue(model.isRefreshing)
        let session = play(item(.live, playlist, live: true), in: model)
        XCTAssertFalse(model.isRefreshing, "at once")
        XCTAssertEqual(model.refreshHold.catalogues, [playlist.id])
        await refresh.value
        XCTAssertNil(model.bannerMessage)
        provider.gate.open()
        try await Task.sleep(for: .milliseconds(300))
        XCTAssertEqual(model.content.movies.count, 1, "the late answer is dropped")
        model.endSession(session)
        try await settle { model.content.movies.count == 2 }
        XCTAssertEqual(model.content.movies.count, 2)
    }
}

/// Set from an observation callback, which may run on any thread.
private final class Flag: @unchecked Sendable {
    private let lock = NSLock()
    private var isSet = false
    var value: Bool { lock.withLock { isSet } }
    func set() { lock.withLock { isSet = true } }
}

/// A provider on 127.0.0.1: M3U playlists of any name, a guide, and an Xtream panel.
private final class Provider: @unchecked Sendable {
    /// Holds the answers while closed.
    final class Gate: @unchecked Sendable {
        private let condition = NSCondition()
        private var closed = false

        func close() { condition.withLock { closed = true } }

        func open() {
            condition.withLock {
                closed = false
                condition.broadcast()
            }
        }

        func pass() {
            condition.withLock { while closed { condition.wait() } }
        }
    }

    let gate = Gate()
    private let lock = NSLock()
    private var secondFilm = false
    private(set) var server: LocalHTTPServer!

    var hasSecondFilm: Bool {
        get { lock.withLock { secondFilm } }
        set { lock.withLock { secondFilm = newValue } }
    }

    init() throws {
        server = try LocalHTTPServer { [unowned self] request in
            self.gate.pass()
            return self.answer(request)
        }
    }

    private func answer(_ request: LocalHTTPServer.Request) -> LocalHTTPServer.Response {
        if request.path == "/player_api.php" { return panel(request.query["action"] ?? "") }
        if request.path.hasSuffix(".xml") { return .text(guide, type: "application/xml") }
        guard request.path.hasSuffix(".m3u") else { return .notFound }
        let year = Calendar.current.component(.year, from: Date())
        var list = """
        #EXTM3U url-tvg="\(guideAddress(request))"
        #EXTINF:-1 tvg-id="news" group-title="News",News
        http://127.0.0.1:9/news.m3u8
        #EXTINF:6000 group-title="Movies",Glass City (\(year))
        http://127.0.0.1:9/glass.mp4
        #EXTINF:2700 group-title="Series",Harbor (\(year)) S01E01
        http://127.0.0.1:9/h101.mp4

        """
        if hasSecondFilm { list += "#EXTINF:6000 group-title=\"Movies\",Quiet Water (\(year))\nhttp://127.0.0.1:9/quiet.mp4\n" }
        return .text(list, type: "audio/x-mpegurl")
    }

    private func guideAddress(_ request: LocalHTTPServer.Request) -> String {
        "http://\(request.headers["host"] ?? "127.0.0.1:9")/guide.xml"
    }

    private var guide: String {
        let format = DateFormatter()
        format.locale = Locale(identifier: "en_US_POSIX")
        format.timeZone = TimeZone(identifier: "UTC")
        format.dateFormat = "yyyyMMddHHmmss"
        let (start, end) = (format.string(from: Date(timeIntervalSinceNow: -600)), format.string(from: Date(timeIntervalSinceNow: 3_000)))
        return """
        <?xml version="1.0" encoding="UTF-8"?>
        <tv><channel id="news"><display-name>News</display-name></channel>
        <programme channel="news" start="\(start) +0000" stop="\(end) +0000"><title>Morning</title></programme></tv>
        """
    }

    private func panel(_ action: String) -> LocalHTTPServer.Response {
        switch action {
        case "":
            return .json("""
            {"user_info":{"username":"viewer","auth":1,"status":"Active","exp_date":"1924992000","max_connections":"1",\
            "allowed_output_formats":["m3u8","ts"]},"server_info":{"url":"127.0.0.1","server_protocol":"http"}}
            """)
        case "get_vod_categories": return .json(#"[{"category_id":"10","category_name":"Drama","parent_id":0}]"#)
        case "get_vod_streams":
            return .json(#"[{"num":1,"name":"Quiet Water","stream_type":"movie","stream_id":5001,"category_id":"10","container_extension":"mp4"}]"#)
        case "get_series_categories": return .json(#"[{"category_id":"20","category_name":"Drama","parent_id":0}]"#)
        case "get_series": return .json(#"[{"num":1,"name":"Harbor Lights","series_id":9001,"category_id":"20"}]"#)
        case "get_vod_info":
            return .json(#"{"info":{"name":"Quiet Water","plot":"A lake."},"movie_data":{"stream_id":5001,"name":"Quiet Water","container_extension":"mp4"}}"#)
        case "get_series_info":
            return .json(#"{"seasons":[],"info":{"name":"Harbor Lights"},"episodes":{"1":[{"id":"7001","episode_num":1,"title":"Pilot","container_extension":"mkv"}]}}"#)
        default: return .json("[]")
        }
    }
}
