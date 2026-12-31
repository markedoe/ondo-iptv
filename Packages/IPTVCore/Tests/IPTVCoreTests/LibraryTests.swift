import XCTest
@testable import IPTVCore

final class LibraryTests: XCTestCase {
    let playlistID = UUID()

    private func ref(_ type: ContentType, _ id: String, episode: String? = nil) -> MediaReference {
        MediaReference(playlistID: playlistID, type: type, itemID: id, episodeID: episode)
    }

    func testFavoritesToggleAndOrder() {
        var library = UserLibrary()
        XCTAssertTrue(library.toggleFavorite(ref(.live, "a"), title: "A", imageURL: nil))
        XCTAssertTrue(library.toggleFavorite(ref(.live, "b"), title: "B", imageURL: nil))
        XCTAssertTrue(library.toggleFavorite(ref(.movie, "m"), title: "M", imageURL: nil))
        XCTAssertTrue(library.isFavorite(ref(.live, "a")))
        XCTAssertEqual(library.favorites(playlistID: playlistID, type: .live).map(\.title), ["A", "B"])

        library.moveFavorites(playlistID: playlistID, type: .live, fromOffsets: IndexSet(integer: 1), toOffset: 0)
        XCTAssertEqual(library.favorites(playlistID: playlistID, type: .live).map(\.title), ["B", "A"])

        XCTAssertFalse(library.toggleFavorite(ref(.live, "a"), title: "A", imageURL: nil))
        XCTAssertFalse(library.isFavorite(ref(.live, "a")))
        XCTAssertEqual(library.favorites(playlistID: playlistID).count, 2)
    }

    func testSeriesFavoriteIsSeriesLevel() {
        var library = UserLibrary()
        library.toggleFavorite(ref(.series, "s", episode: "e1"), title: "S", imageURL: nil)
        XCTAssertTrue(library.isFavorite(ref(.series, "s")))
        XCTAssertTrue(library.isFavorite(ref(.series, "s", episode: "e2")))
    }

    func testHistoryAndContinueWatching() {
        var library = UserLibrary()
        let t0 = Date(timeIntervalSince1970: 1_000_000)
        library.recordPlayback(HistoryEntry(reference: ref(.movie, "m1"), title: "M1", lastWatchedAt: t0))
        library.updateProgress(ref(.movie, "m1"), position: 600, duration: 6000, now: t0)
        library.recordPlayback(HistoryEntry(reference: ref(.series, "s", episode: "e1"), title: "S", lastWatchedAt: t0.addingTimeInterval(10)))
        library.updateProgress(ref(.series, "s", episode: "e1"), position: 1000, duration: 2000, now: t0.addingTimeInterval(10))
        library.recordPlayback(HistoryEntry(reference: ref(.series, "s", episode: "e2"), title: "S", lastWatchedAt: t0.addingTimeInterval(20)))
        library.updateProgress(ref(.series, "s", episode: "e2"), position: 100, duration: 2000, now: t0.addingTimeInterval(20))
        library.recordPlayback(HistoryEntry(reference: ref(.movie, "done"), title: "Done", lastWatchedAt: t0))
        library.updateProgress(ref(.movie, "done"), position: 5900, duration: 6000, now: t0.addingTimeInterval(30))
        library.recordPlayback(HistoryEntry(reference: ref(.live, "c1"), title: "C1", lastWatchedAt: t0.addingTimeInterval(40)))

        let resume = library.continueWatching(playlistID: playlistID)
        XCTAssertEqual(resume.map(\.reference.playbackKey), [ref(.series, "s", episode: "e2").playbackKey, ref(.movie, "m1").playbackKey],
                       "one entry per series (latest episode), finished and live excluded")
        XCTAssertEqual(library.recentChannels(playlistID: playlistID).map(\.title), ["C1"])
        XCTAssertEqual(library.progress(for: ref(.movie, "m1"))?.position, 600)

        // Re-opening keeps the resume position.
        library.recordPlayback(HistoryEntry(reference: ref(.movie, "m1"), title: "M1", lastWatchedAt: t0.addingTimeInterval(50)))
        XCTAssertEqual(library.progress(for: ref(.movie, "m1"))?.position, 600)
        XCTAssertEqual(library.history.first?.title, "M1")
    }

    /// An episode watched to the end stays in the history, watched, and stays its series' entry in Continue watching (the
    /// app goes on with the next episode); never an older episode left halfway. Removing an episode of the series from
    /// the history after it takes the series away; watching it again brings it back.
    func testFinishedEpisodeStaysWatchedAndKeepsItsSeriesInContinueWatching() {
        var library = UserLibrary()
        let t0 = Date(timeIntervalSince1970: 1_000_000)
        library.recordPlayback(HistoryEntry(reference: ref(.series, "s", episode: "e2"), title: "S", lastWatchedAt: t0))
        library.updateProgress(ref(.series, "s", episode: "e2"), position: 900, duration: 2700, now: t0)
        library.recordPlayback(HistoryEntry(reference: ref(.series, "s", episode: "e3"), title: "S", lastWatchedAt: t0.addingTimeInterval(10)))
        library.updateProgress(ref(.series, "s", episode: "e3"), position: 2700, duration: 2700, now: t0.addingTimeInterval(10))
        library.recordPlayback(HistoryEntry(reference: ref(.movie, "m"), title: "M", lastWatchedAt: t0.addingTimeInterval(20)))
        library.updateProgress(ref(.movie, "m"), position: 6000, duration: 6000, now: t0.addingTimeInterval(20))

        XCTAssertEqual(library.progress(for: ref(.series, "s", episode: "e3"))?.isFinished, true)
        XCTAssertEqual(library.progress(for: ref(.series, "s", episode: "e2"))?.position, 900, "the one left halfway keeps its progress")
        XCTAssertEqual(library.continueWatching(playlistID: playlistID).map(\.id), [ref(.series, "s", episode: "e3").playbackKey],
                       "the series by its last episode watched; a finished movie leaves")

        library.removeHistory(try! XCTUnwrap(library.progress(for: ref(.series, "s", episode: "e2"))), now: t0.addingTimeInterval(30))
        XCTAssertEqual(library.continueWatching(playlistID: playlistID), [], "taken away")
        XCTAssertEqual(library.progress(for: ref(.series, "s", episode: "e3"))?.isFinished, true, "still watched")
        library.recordPlayback(HistoryEntry(reference: ref(.series, "s", episode: "e4"), title: "S", lastWatchedAt: t0.addingTimeInterval(40)))
        library.updateProgress(ref(.series, "s", episode: "e4"), position: 600, duration: 2700, now: t0.addingTimeInterval(40))
        XCTAssertEqual(library.continueWatching(playlistID: playlistID).map(\.id), [ref(.series, "s", episode: "e4").playbackKey])
    }

    /// An episode watched to the end and watched again stays watched: starting it and the positions saved while it plays
    /// change nothing (the same time, so the series goes on from where it was); a movie watched again is resumed.
    /// Removed from the history, it is unwatched.
    func testAnEpisodeWatchedAgainStaysWatched() throws {
        var library = UserLibrary()
        let t0 = Date(timeIntervalSince1970: 1_000_000)
        let episode = ref(.series, "s", episode: "e1")
        library.recordPlayback(HistoryEntry(reference: episode, title: "S", lastWatchedAt: t0))
        library.updateProgress(episode, position: 2700, duration: 2700, now: t0)
        library.recordPlayback(HistoryEntry(reference: ref(.movie, "m"), title: "M", lastWatchedAt: t0))
        library.updateProgress(ref(.movie, "m"), position: 6000, duration: 6000, now: t0)
        let watched = try XCTUnwrap(library.progress(for: episode))

        library.recordPlayback(HistoryEntry(reference: episode, title: "S", lastWatchedAt: t0.addingTimeInterval(10)))
        library.updateProgress(episode, position: 600, duration: 2700, now: t0.addingTimeInterval(20))
        library.recordPlayback(HistoryEntry(reference: ref(.movie, "m"), title: "M", lastWatchedAt: t0.addingTimeInterval(30)))
        library.updateProgress(ref(.movie, "m"), position: 600, duration: 6000, now: t0.addingTimeInterval(40))
        XCTAssertEqual(library.progress(for: episode), watched, "still watched, at the same time")
        XCTAssertEqual(library.progress(for: ref(.movie, "m"))?.isResumable, true, "a movie watched again is resumed")
        library.removeHistory(watched, now: t0.addingTimeInterval(50))
        XCTAssertNil(library.progress(for: episode))
    }

    /// Watched with 10 minutes or less left once three quarters are seen, or at 95 %; never by time with no duration.
    func testWatchedWithTenMinutesLeft() {
        func movie(_ minutes: Double, of total: Double) -> HistoryEntry {
            HistoryEntry(reference: ref(.movie, "m"), title: "M", position: minutes * 60, duration: total * 60)
        }
        XCTAssertTrue(movie(100, of: 110).isFinished, "10 minutes left")
        XCTAssertFalse(movie(99, of: 110).isFinished, "11 minutes left")
        XCTAssertTrue(movie(99, of: 110).isResumable)
        XCTAssertTrue(movie(18, of: 20).isFinished, "a short film, 2 minutes left")
        XCTAssertFalse(movie(10, of: 20).isFinished, "a short film needs more than its last 10 minutes")
        XCTAssertFalse(movie(3, of: 12).isFinished, "a 12-minute film a quarter in")
        XCTAssertTrue(movie(3, of: 12).isResumable)
        XCTAssertTrue(movie(380, of: 400).isFinished, "95 % of a long film")
        XCTAssertFalse(movie(379, of: 400).isFinished, "21 minutes left")
        XCTAssertFalse(movie(100, of: 0).isFinished, "unknown duration: 95 % only, so never")
        XCTAssertTrue(movie(100, of: 0).isResumable)
        XCTAssertTrue(HistoryEntry(reference: ref(.series, "s", episode: "e1"), title: "S", position: 2_400, duration: 2_700).isFinished,
                      "episodes alike")
        XCTAssertFalse(HistoryEntry(reference: ref(.live, "c"), title: "C", position: 6_000, duration: 6_600).isFinished)

        var library = UserLibrary()
        library.recordPlayback(HistoryEntry(reference: ref(.movie, "m1"), title: "M1", lastWatchedAt: Date(timeIntervalSince1970: 1)))
        library.updateProgress(ref(.movie, "m1"), position: 99 * 60, duration: 110 * 60, now: Date(timeIntervalSince1970: 2))
        XCTAssertEqual(library.continueWatching(playlistID: playlistID).map(\.title), ["M1"])
        library.updateProgress(ref(.movie, "m1"), position: 100 * 60, duration: 110 * 60, now: Date(timeIntervalSince1970: 3))
        XCTAssertEqual(library.continueWatching(playlistID: playlistID).map(\.title), [], "watched: out of Continue watching")
        XCTAssertEqual(library.progress(for: ref(.movie, "m1"))?.isFinished, true)
    }

    /// Watched once the end credits start, when the file's chapters say where; else the rule by time.
    func testWatchedAtTheEndCredits() throws {
        func movie(_ minutes: Double, of total: Double, credits: Double?) -> HistoryEntry {
            HistoryEntry(reference: ref(.movie, "m"), title: "M", position: minutes * 60, duration: total * 60, creditsStart: credits.map { $0 * 60 })
        }
        XCTAssertTrue(movie(105, of: 120, credits: 105).isFinished, "at the credits, 15 minutes left")
        XCTAssertFalse(movie(104, of: 120, credits: 105).isFinished, "just before them")
        XCTAssertTrue(movie(104, of: 120, credits: 105).isResumable)
        XCTAssertFalse(movie(104, of: 120, credits: nil).isFinished, "no chapter: 16 minutes left")
        XCTAssertTrue(movie(115, of: 120, credits: 117).isFinished, "the rule by time still applies before late credits")
        XCTAssertFalse(movie(105, of: 0, credits: 105).isFinished, "no duration: never")
        XCTAssertFalse(HistoryEntry(reference: ref(.live, "c"), title: "C", position: 6_000, duration: 6_600, creditsStart: 5_000).isFinished)
        XCTAssertTrue(HistoryEntry.isFinished(position: 6_300, duration: 7_200, creditsStart: 6_300))
        XCTAssertFalse(HistoryEntry.isFinished(position: 6_300, duration: 7_200))
        XCTAssertFalse(HistoryEntry.isFinished(position: 3_000, duration: 7_200, creditsStart: 3_000), "a value outside the last quarter")

        // The library keeps where the credits start: a progress without it (another engine) and a new start keep it.
        var library = UserLibrary()
        library.recordPlayback(HistoryEntry(reference: ref(.movie, "m1"), title: "M1", lastWatchedAt: Date(timeIntervalSince1970: 1)))
        library.updateProgress(ref(.movie, "m1"), position: 6_000, duration: 7_200, creditsStart: 6_300, now: Date(timeIntervalSince1970: 2))
        XCTAssertEqual(library.continueWatching(playlistID: playlistID).map(\.title), ["M1"])
        library.updateProgress(ref(.movie, "m1"), position: 6_200, duration: 7_200, now: Date(timeIntervalSince1970: 3))
        XCTAssertEqual(library.progress(for: ref(.movie, "m1"))?.creditsStart, 6_300)
        library.recordPlayback(HistoryEntry(reference: ref(.movie, "m1"), title: "M1", lastWatchedAt: Date(timeIntervalSince1970: 4)))
        XCTAssertEqual(library.progress(for: ref(.movie, "m1"))?.creditsStart, 6_300)
        library.updateProgress(ref(.movie, "m1"), position: 6_300, duration: 7_200, now: Date(timeIntervalSince1970: 5))
        XCTAssertEqual(library.continueWatching(playlistID: playlistID).map(\.title), [], "watched at the credits")
        XCTAssertEqual(library.progress(for: ref(.movie, "m1"))?.isFinished, true)

        // Saved and read back with it; a library saved before has none, and reads as before.
        let saved = try JSONDecoder().decode(UserLibrary.self, from: JSONEncoder().encode(library))
        XCTAssertEqual(saved.history.first?.creditsStart, 6_300)
        let entry = HistoryEntry(reference: ref(.movie, "m2"), title: "M2", position: 6_000, duration: 7_200)
        var old = try XCTUnwrap(JSONSerialization.jsonObject(with: JSONEncoder().encode(entry)) as? [String: Any])
        XCTAssertNil(old["creditsStart"], "not written when not known")
        old.removeValue(forKey: "creditsStart")
        let read = try JSONDecoder().decode(HistoryEntry.self, from: JSONSerialization.data(withJSONObject: old))
        XCTAssertEqual(read, entry)
        XCTAssertNil(read.creditsStart)
    }

    /// A position the player cannot tell (NaN, infinite) keeps the one known: JSON has no such number, and one in the
    /// history would make every later save of the library fail.
    func testAnUnknownPositionKeepsTheLibrarySavable() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let store = FileStore(directory: directory)
        XCTAssertTrue(max(Double.nan, 0).isNaN, "max lets NaN through when it comes first")
        var library = UserLibrary()
        library.recordPlayback(HistoryEntry(reference: ref(.movie, "m1"), title: "M1"))
        library.updateProgress(ref(.movie, "m1"), position: 600, duration: 6000)
        for position in [Double.nan, .infinity] {
            library.updateProgress(ref(.movie, "m1"), position: position, duration: 6000)
            XCTAssertEqual(library.progress(for: ref(.movie, "m1"))?.position, 600, "\(position)")
            XCTAssertNoThrow(try store.save(library, name: "library"), "\(position)")
        }
    }

    func testHistoryCap() {
        var library = UserLibrary()
        for i in 0..<(UserLibrary.maxHistory + 20) {
            library.recordPlayback(HistoryEntry(reference: ref(.live, "c\(i)"), title: "C\(i)"))
        }
        XCTAssertEqual(library.history.count, UserLibrary.maxHistory)
        XCTAssertEqual(library.history.first?.title, "C\(UserLibrary.maxHistory + 19)")
    }

    func testCategoriesAndCleanup() throws {
        var library = UserLibrary()
        library.setHidden(true, playlistID: playlistID, categoryID: "live-1")
        XCTAssertTrue(library.isHidden(playlistID: playlistID, categoryID: "live-1"))
        let content = PlaylistContent(liveCategories: [
            MediaCategory(id: "live-xxx", name: "XXX | Adult", type: .live),
            MediaCategory(id: "live-news", name: "News", type: .live),
        ])
        library.lockAdultCategories(playlistID: playlistID, content: content)
        XCTAssertTrue(library.isLocked(playlistID: playlistID, categoryID: "live-xxx"))
        XCTAssertFalse(library.isLocked(playlistID: playlistID, categoryID: "live-news"))

        library.toggleFavorite(ref(.live, "a"), title: "A", imageURL: nil)
        library.recordPlayback(HistoryEntry(reference: ref(.live, "a"), title: "A"))
        let other = MediaReference(playlistID: UUID(), type: .live, itemID: "z")
        library.toggleFavorite(other, title: "Z", imageURL: nil)
        library.removeData(for: playlistID)
        XCTAssertEqual(library.favorites.map(\.title), ["Z"])
        XCTAssertTrue(library.history.isEmpty)
        XCTAssertTrue(library.hiddenCategoryKeys.isEmpty)
        XCTAssertTrue(library.lockedCategoryKeys.isEmpty)
    }

    func testFileStoreRoundTripAndBackup() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let store = FileStore(directory: directory)
        var library = UserLibrary()
        library.toggleFavorite(ref(.live, "a"), title: "A", imageURL: URL(string: "http://img/a.png"))
        try store.save(library, name: "library")
        XCTAssertEqual(store.load(UserLibrary.self, name: "library"), library)

        // A corrupted main file falls back to the previous version.
        try store.save(library, name: "library")
        try Data("{corrupt".utf8).write(to: store.url(for: "library"))
        XCTAssertEqual(store.load(UserLibrary.self, name: "library"), library)

        store.remove(name: "library")
        XCTAssertNil(store.load(UserLibrary.self, name: "library"))
    }

    /// The damaged file must not replace the good backup on the next saves, and must stay recoverable.
    func testADamagedFileIsKeptAsideAndNeverRotatedOverTheBackup() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let store = FileStore(directory: directory)
        var library = UserLibrary()
        library.toggleFavorite(ref(.live, "a"), title: "A", imageURL: nil)
        try store.save(library, name: "library")
        try store.save(library, name: "library")
        try Data("{corrupt".utf8).write(to: store.url(for: "library"))

        let now = Date(timeIntervalSince1970: 1_800_000_000)
        XCTAssertEqual(store.load(UserLibrary.self, name: "library", now: now), library)
        let aside = directory.appendingPathComponent("library.json.corrupt-1800000000.json")
        XCTAssertEqual(try Data(contentsOf: aside), Data("{corrupt".utf8))

        // The next save does not rotate the damaged file into `.bak`: the good version is still there.
        try store.save(UserLibrary(), name: "library")
        try FileManager.default.removeItem(at: store.url(for: "library"))
        XCTAssertEqual(store.load(UserLibrary.self, name: "library"), library)
    }

    func testWithoutAnyReadableVersionNothingIsLost() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let store = FileStore(directory: directory)
        try Data("garbage".utf8).write(to: store.url(for: "playlists"))
        XCTAssertNil(store.load([Playlist].self, name: "playlists", now: Date(timeIntervalSince1970: 7)))
        try store.save([Playlist](), name: "playlists")
        XCTAssertEqual(try Data(contentsOf: directory.appendingPathComponent("playlists.json.corrupt-7.json")), Data("garbage".utf8))
    }

    /// A cache that cannot be read is deleted: kept aside, it would stay for good, counted in the size Settings shows,
    /// and Clear Cache, which removes the documents by name, could not remove it.
    func testADamagedCacheIsDeletedNotKeptAside() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let store = FileStore(directory: directory, disposable: true)
        try store.save(["channel"], name: "content-1")
        try store.save(["channel"], name: "content-1")
        for file in [store.url(for: "content-1"), store.url(for: "content-1").appendingPathExtension("bak")] {
            try Data("{corrupt".utf8).write(to: file)
        }
        XCTAssertNil(store.load([String].self, name: "content-1"))
        store.remove(name: "content-1")
        XCTAssertEqual(try FileManager.default.contentsOfDirectory(atPath: directory.path), [])
        XCTAssertEqual(store.diskUsage(), 0)
    }

    /// A playlist deleted leaves nothing of its login behind: not in the previous version kept as `.bak`, not in a
    /// damaged copy set aside.
    func testSavingWithoutThePreviousVersionLeavesNoCopyOfIt() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let store = FileStore(directory: directory)
        let kept = "http://example.com/kept.m3u"
        let deleted = "http://example.com/get.php?username=viewer&password=gone"
        try store.save([kept, deleted], name: "playlists")
        try store.save([kept, deleted], name: "playlists")
        for aside in ["playlists.json.corrupt-1.json", "playlists.json.bak.corrupt-2.json"] {
            try Data(deleted.utf8).write(to: directory.appendingPathComponent(aside))
        }
        try Data(deleted.utf8).write(to: directory.appendingPathComponent("settings.json.corrupt-3.json"))

        try store.save([kept], name: "playlists", keepingPrevious: false)

        XCTAssertEqual(store.load([String].self, name: "playlists"), [kept])
        let files = try FileManager.default.contentsOfDirectory(atPath: directory.path).sorted()
        XCTAssertEqual(files, ["playlists.json", "settings.json.corrupt-3.json"])
        XCTAssertFalse(String(decoding: try Data(contentsOf: store.url(for: "playlists")), as: UTF8.self).contains("gone"))
        // An ordinary save keeps the previous version again.
        try store.save([kept], name: "playlists")
        XCTAssertTrue(FileManager.default.fileExists(atPath: store.url(for: "playlists").appendingPathExtension("bak").path))
    }

    func testBackupArchive() throws {
        let playlist = Playlist(name: "Mine", source: .xtream(XtreamCredentials(server: URL(string: "http://p")!, username: "u", password: "")))
        var library = UserLibrary()
        library.toggleFavorite(ref(.live, "a"), title: "A", imageURL: nil)
        let data = try BackupArchive(playlists: [playlist], library: library).encoded()
        let decoded = try BackupArchive.decode(data)
        XCTAssertEqual(decoded.playlists, [playlist])
        XCTAssertEqual(decoded.library, library)
    }

    /// When a playlist was downloaded is no change, nor how many streams its account has open.
    func testWhatANewDownloadOfAPlaylistChanges() {
        let movie = Movie(id: "1", name: "Film", categoryID: "a", streamURL: URL(string: "https://example.com/1.mp4")!)
        let old = PlaylistContent(movies: [movie], account: XtreamAccountInfo(username: "viewer", status: "Active", activeConnections: 0),
                                  fetchedAt: Date(timeIntervalSinceReferenceDate: 1_000))
        var fresh = old
        fresh.fetchedAt = Date(timeIntervalSinceReferenceDate: 90_000)
        fresh.account?.activeConnections = 1
        XCTAssertEqual(fresh.change(since: old), .nothing)
        fresh.account?.expiresAt = Date(timeIntervalSinceReferenceDate: 500_000)
        XCTAssertEqual(fresh.change(since: old), .account)
        fresh.movies[0].name = "Film (2020)"
        XCTAssertEqual(fresh.change(since: old), .catalogue)
    }

    func testPlaylistRefreshPolicy() {
        var playlist = Playlist(name: "P", source: .remote(URL(string: "http://x")!), autoRefreshHours: 12)
        XCTAssertTrue(playlist.needsRefresh())
        let now = Date()
        playlist.lastRefreshedAt = now.addingTimeInterval(-3600)
        XCTAssertFalse(playlist.needsRefresh(now: now))
        playlist.lastRefreshedAt = now.addingTimeInterval(-13 * 3600)
        XCTAssertTrue(playlist.needsRefresh(now: now))
        playlist.autoRefreshHours = 0
        XCTAssertFalse(playlist.needsRefresh(now: now))
    }
}

final class PlaylistDecodingTests: XCTestCase {
    func testOldPlaylistJSONWithoutNewFieldsStillDecodes() throws {
        let json = """
        {"id":"7C1C2B8E-3E0B-4F65-9A57-3C0E2D7A1F00","name":"Old","source":{"remote":{"_0":"http://x.example.com/list.m3u"}}}
        """
        let playlist = try JSONDecoder().decode(Playlist.self, from: Data(json.utf8))
        XCTAssertEqual(playlist.name, "Old")
        XCTAssertEqual(playlist.autoRefreshHours, 24)
        XCTAssertFalse(playlist.xtreamForceM3U)
        XCTAssertTrue(playlist.useProviderEPG)
        XCTAssertEqual(playlist.xtreamOutput, .m3u8)
    }

    func testSecrets() {
        let xtream = PlaylistSource.xtream(XtreamCredentials(server: URL(string: "http://p")!, username: "u", password: "pw"))
        XCTAssertEqual(xtream.secret, "pw")
        XCTAssertEqual(xtream.withSecret("new").secret, "new")
        XCTAssertNil(PlaylistSource.local(fileName: "list.m3u").withSecret("new").secret)
        XCTAssertNil(PlaylistSource.remote(URL(string: "http://x")!).secret)
    }

    func testRoundTrip() throws {
        let playlist = Playlist(name: "P", source: .xtream(XtreamCredentials(server: URL(string: "http://p")!, username: "u", password: "p")), xtreamForceM3U: true)
        let decoded = try JSONDecoder().decode(Playlist.self, from: JSONEncoder().encode(playlist))
        XCTAssertEqual(decoded, playlist)
    }

    func testForceM3UUsesGetPHP() async throws {
        let credentials = XtreamCredentials(server: URL(string: "http://panel.example.com:8080")!, username: "demo", password: "pw")
        let http = MockHTTPClient()
        http.routes["api:"] = try Fixture.data("xtream_auth.json")
        http.routes[XtreamURLBuilder(credentials: credentials).m3uURL(format: .m3u8).absoluteString] = try Fixture.data("sample.m3u")
        let playlist = Playlist(name: "P", source: .xtream(credentials), xtreamForceM3U: true)
        let content = try await PlaylistLoader(http: http, localFileURL: { URL(fileURLWithPath: $0) }).load(playlist)
        XCTAssertEqual(content.channels.count, 7)
        XCTAssertEqual(content.account?.maxConnections, 2)
    }

    func testADownloadedPlaylistCannotPointTheGuideAtDeviceFiles() async throws {
        let text = "#EXTM3U url-tvg=\"file:///etc/hosts,http://epg.example.com/guide.xml\"\n#EXTINF:-1,News\nhttp://example.com/news.m3u8\n"
        let http = MockHTTPClient()
        http.routes["http://example.com/list.m3u"] = Data(text.utf8)
        let loader = PlaylistLoader(http: http, localFileURL: { URL(fileURLWithPath: $0) })
        let remote = try await loader.load(Playlist(name: "P", source: .remote(URL(string: "http://example.com/list.m3u")!)))
        XCTAssertEqual(remote.providerEPGURLs.map(\.absoluteString), ["http://epg.example.com/guide.xml"])

        // A playlist file on the device may use a guide file next to it.
        let file = FileManager.default.temporaryDirectory.appendingPathComponent("ondo-\(UUID().uuidString).m3u")
        try Data(text.utf8).write(to: file)
        defer { try? FileManager.default.removeItem(at: file) }
        let local = try await loader.load(Playlist(name: "P", source: .local(fileName: file.path)))
        XCTAssertEqual(local.providerEPGURLs.count, 2)
    }
}

final class LibraryMergeTests: XCTestCase {
    /// Categories hidden on either device stay hidden after a merge, in either order: the two sets are united, the
    /// last copy merged does not replace the other's.
    func testHiddenAndLockedCategoriesOfBothDevicesAreUnited() {
        let playlist = UUID()
        var phone = UserLibrary()
        phone.setHidden(true, playlistID: playlist, categoryID: "c1")
        phone.lockedCategoryKeys = [UserLibrary.categoryKey(playlistID: playlist, categoryID: "l1")]
        var mac = UserLibrary()
        mac.setHidden(true, playlistID: playlist, categoryID: "c2")
        mac.setHidden(true, playlistID: playlist, categoryID: "c1")
        mac.lockedCategoryKeys = [UserLibrary.categoryKey(playlistID: playlist, categoryID: "l2")]
        for merged in [phone.merged(with: mac), mac.merged(with: phone)] {
            XCTAssertEqual(merged.hiddenCategoryKeys, [
                UserLibrary.categoryKey(playlistID: playlist, categoryID: "c1"),
                UserLibrary.categoryKey(playlistID: playlist, categoryID: "c2"),
            ])
            XCTAssertTrue(merged.isHidden(playlistID: playlist, categoryID: "c2"))
            XCTAssertEqual(merged.lockedCategoryKeys, [
                UserLibrary.categoryKey(playlistID: playlist, categoryID: "l1"),
                UserLibrary.categoryKey(playlistID: playlist, categoryID: "l2"),
            ])
        }
    }

    func testMergeConverges() {
        let playlist = UUID()
        func ref(_ id: String) -> MediaReference { MediaReference(playlistID: playlist, type: .movie, itemID: id) }
        let t0 = Date(timeIntervalSince1970: 1_000)

        var phone = UserLibrary()
        phone.toggleFavorite(ref("a"), title: "A", imageURL: nil, now: t0)
        phone.recordPlayback(HistoryEntry(reference: ref("m"), title: "M", lastWatchedAt: t0, position: 100, duration: 1000))
        phone.setHidden(true, playlistID: playlist, categoryID: "c1")

        var mac = UserLibrary()
        mac.toggleFavorite(ref("b"), title: "B", imageURL: nil, now: t0.addingTimeInterval(5))
        mac.recordPlayback(HistoryEntry(reference: ref("m"), title: "M", lastWatchedAt: t0.addingTimeInterval(60), position: 500, duration: 1000))
        mac.customLists = [CustomList(name: "Kids")]

        let onPhone = phone.merged(with: mac)
        let onMac = mac.merged(with: phone)
        XCTAssertEqual(Set(onPhone.favorites.map(\.title)), ["A", "B"])
        XCTAssertEqual(onPhone.history.count, 1)
        XCTAssertEqual(onPhone.history.first?.position, 500, "most recent progress wins")
        XCTAssertEqual(onPhone.hiddenCategoryKeys.count, 1)
        XCTAssertEqual(onPhone.customLists.map(\.name), ["Kids"])
        XCTAssertEqual(onPhone.history, onMac.history)
        XCTAssertEqual(Set(onPhone.favorites.map(\.id)), Set(onMac.favorites.map(\.id)))
        XCTAssertEqual(onPhone.merged(with: onMac).history, onPhone.history, "idempotent")
    }

    func testDeletionsPropagate() {
        let playlist = UUID()
        func ref(_ id: String) -> MediaReference { MediaReference(playlistID: playlist, type: .live, itemID: id) }
        let t0 = Date(timeIntervalSince1970: 1_000)
        var phone = UserLibrary()
        phone.toggleFavorite(ref("a"), title: "A", imageURL: nil, now: t0)
        phone.recordPlayback(HistoryEntry(reference: ref("h"), title: "H", lastWatchedAt: t0))
        var mac = phone

        // Removed on the phone later.
        phone.toggleFavorite(ref("a"), title: "A", imageURL: nil, now: t0.addingTimeInterval(10))
        phone.clearHistory(now: t0.addingTimeInterval(10))

        let merged = mac.merged(with: phone)
        XCTAssertTrue(merged.favorites.isEmpty, "removal wins over an older copy")
        XCTAssertTrue(merged.history.isEmpty)

        // Re-added afterwards on the Mac: the newer addition wins.
        mac = merged
        mac.toggleFavorite(ref("a"), title: "A", imageURL: nil, now: t0.addingTimeInterval(20))
        XCTAssertEqual(mac.merged(with: phone).favorites.count, 1)
    }

    func testOldLibraryJSONDecodes() throws {
        let json = #"{"favorites":[],"history":[],"hiddenCategoryKeys":[],"lockedCategoryKeys":[]}"#
        let library = try JSONDecoder().decode(UserLibrary.self, from: Data(json.utf8))
        XCTAssertTrue(library.customLists.isEmpty)
        XCTAssertNil(library.historyClearedAt)
    }
}

final class CustomListTests: XCTestCase {
    func testListLifecycleAndSync() {
        let playlist = UUID()
        let movie = MediaReference(playlistID: playlist, type: .movie, itemID: "m")
        let channel = MediaReference(playlistID: playlist, type: .live, itemID: "c")
        let t0 = Date(timeIntervalSince1970: 1_000)

        var phone = UserLibrary()
        let kids = phone.createList(named: "Kids", now: t0)
        XCTAssertTrue(phone.toggle(movie, title: "M", imageURL: nil, inList: kids, now: t0))
        XCTAssertTrue(phone.toggle(channel, title: "C", imageURL: nil, inList: kids, now: t0))
        phone.moveItems(inList: kids, fromOffsets: IndexSet(integer: 1), toOffset: 0, now: t0)
        XCTAssertEqual(phone.customLists[0].items.map(\.title), ["C", "M"])
        XCTAssertTrue(phone.customLists[0].contains(movie))

        var mac = phone
        // Phone removes an item later; Mac renames earlier: the latest edit wins for the whole list.
        mac.renameList(kids, to: "Children", now: t0.addingTimeInterval(5))
        XCTAssertFalse(phone.toggle(movie, title: "M", imageURL: nil, inList: kids, now: t0.addingTimeInterval(10)))
        let merged = mac.merged(with: phone)
        XCTAssertEqual(merged.customLists.first?.items.map(\.title), ["C"])
        XCTAssertEqual(merged.customLists.first?.name, "Kids")

        // Deletion propagates.
        var deleted = merged
        deleted.deleteList(kids)
        XCTAssertTrue(merged.merged(with: deleted).customLists.isEmpty)
        XCTAssertTrue(deleted.merged(with: merged).customLists.isEmpty)
    }
}

final class ProfileTests: XCTestCase {
    func testDefaultProfileKeepsHistoricalLibraryName() throws {
        XCTAssertEqual(Profile(id: Profile.defaultID, name: "Me").libraryDocumentName, "library")
        let kid = Profile(name: "Kid", isKids: true)
        XCTAssertEqual(kid.libraryDocumentName, "library-\(kid.id.uuidString)")
        let decoded = try JSONDecoder().decode(Profile.self, from: Data(#"{"id":"00000000-0000-0000-0000-000000000001"}"#.utf8))
        XCTAssertFalse(decoded.isKids)
        XCTAssertFalse(decoded.isProtected)
    }

    /// The avatar reads the symbol as Android does (docs/PROFILES.md): an icon, an emoji, else the initial.
    func testTheAvatarIsAnIconAnEmojiOrTheInitial() {
        XCTAssertEqual(Profile(name: "sam", symbol: "star.fill").avatar, .symbol("star.fill"))
        XCTAssertEqual(Profile(name: "sam", symbol: "🦊").avatar, .emoji("🦊"))
        XCTAssertEqual(Profile(name: "sam", symbol: Profile.initialSymbol).avatar, .initial)
        XCTAssertEqual(Profile(name: "sam", symbol: "unknown.symbol").avatar, .initial, "a symbol this version does not know")
        XCTAssertEqual(Profile(name: " sam").initial, "S")
        XCTAssertEqual(Profile(name: "").initial, "?")
        XCTAssertTrue(Profile.main(name: "Me").isMain)
        XCTAssertEqual(Profile.main(name: "Me").libraryDocumentName, "library")
    }

    /// An Android profile (lower-case id, fields this version does not know) is read.
    func testAnAndroidProfileIsRead() throws {
        let json = #"{"id":"6f9619ff-8b86-d011-b42d-00c04fc964ff","name":"Sam","colorIndex":2,"symbol":"initial","isKids":true,"later":1}"#
        let profile = try JSONDecoder().decode(Profile.self, from: Data(json.utf8))
        XCTAssertEqual(profile.name, "Sam")
        XCTAssertTrue(profile.isKids)
        XCTAssertEqual(profile.avatar, .initial)
    }
}

final class ReminderTests: XCTestCase {
    private let playlistID = UUID()
    private let start = Date.utc(2025, 10, 9, 20, 0)

    private func reminder(_ channel: String, startOffset: TimeInterval = 0) -> ProgramReminder {
        ProgramReminder(
            playlistID: playlistID,
            channelID: channel,
            channelName: channel.capitalized,
            title: "Show on \(channel)",
            start: start.addingTimeInterval(startOffset),
            end: start.addingTimeInterval(startOffset + 3600)
        )
    }

    func testToggleAndOrdering() {
        var library = UserLibrary()
        XCTAssertTrue(library.toggleReminder(reminder("b", startOffset: 600)))
        XCTAssertTrue(library.toggleReminder(reminder("a")))
        XCTAssertEqual(library.reminders.map(\.channelID), ["a", "b"], "soonest first")
        XCTAssertTrue(library.hasReminder(id: reminder("a").id))

        XCTAssertFalse(library.toggleReminder(reminder("a")))
        XCTAssertFalse(library.hasReminder(id: reminder("a").id))
        XCTAssertNotNil(library.reminderTombstones[reminder("a").id])
    }

    /// A backup or a provider can hold a date past Int's range: identifiers are made without trapping, and stay the
    /// same as before for every other date.
    func testDatesPastIntRangeMakeIdentifiersWithoutTrapping() {
        XCTAssertEqual(reminder("a").id, "\(playlistID.uuidString)|a|\(Int(start.timeIntervalSince1970))")
        XCTAssertEqual(Date(timeIntervalSince1970: -0.5).wholeSecondsKey, "0")
        XCTAssertEqual(Date(timeIntervalSince1970: 1_760_000_000.9).wholeSecondsKey, "1760000000")
        let far = Date(timeIntervalSince1970: 1e300)
        var backup = UserLibrary()
        backup.reminders = [ProgramReminder(playlistID: playlistID, channelID: "a", channelName: "A", title: "Far", start: far, end: far)]
        XCTAssertEqual(UserLibrary().merged(with: backup).reminders.count, 1)
        let program = EPGProgram(channelID: "a", title: "Far", start: Date(timeIntervalSince1970: 9.3e18), end: .distantFuture)
        XCTAssertTrue(program.id.hasPrefix("a|"))
    }

    func testUpcomingAndPruning() {
        var library = UserLibrary()
        library.toggleReminder(reminder("a"))
        library.toggleReminder(reminder("b", startOffset: 7200))
        XCTAssertEqual(library.upcomingReminders(at: start.addingTimeInterval(3700)).map(\.channelID), ["b"])
        library.pruneReminders(endedBefore: start.addingTimeInterval(3700))
        XCTAssertEqual(library.reminders.map(\.channelID), ["b"])
    }

    func testDeletionPropagatesAndReAddingWins() {
        let t0 = Date.utc(2025, 10, 1, 8)
        var phone = UserLibrary()
        phone.toggleReminder(reminder("a"), now: t0)
        var mac = phone

        mac.removeReminder(id: reminder("a").id, now: t0.addingTimeInterval(60))
        XCTAssertTrue(phone.merged(with: mac).reminders.isEmpty, "removal on the Mac reaches the phone")
        XCTAssertTrue(mac.merged(with: phone).reminders.isEmpty, "and the phone's old copy does not bring it back")

        phone = phone.merged(with: mac)
        phone.toggleReminder(reminder("a"), now: t0.addingTimeInterval(120))
        XCTAssertEqual(mac.merged(with: phone).reminders.count, 1, "set again later: the newer intent wins")
        XCTAssertEqual(phone.merged(with: mac), mac.merged(with: phone).merged(with: phone), "converges")
    }

    func testRemovingAPlaylistDropsItsReminders() {
        var library = UserLibrary()
        library.toggleReminder(reminder("a"))
        library.removeData(for: playlistID)
        XCTAssertTrue(library.reminders.isEmpty)
    }

    func testLibrariesWithoutRemindersDecode() throws {
        let json = #"{"favorites":[],"history":[]}"#
        let library = try JSONDecoder().decode(UserLibrary.self, from: Data(json.utf8))
        XCTAssertTrue(library.reminders.isEmpty)
        XCTAssertTrue(library.reminderTombstones.isEmpty)
    }
}

final class ChannelManagementTests: XCTestCase {
    private let playlistID = UUID()

    func testEditsRenameAndRenumberButKeepGuideMatching() {
        let content = PlaylistContent(channels: [
            Channel(id: "1", name: "FR: TV1 FHD", number: 1, categoryID: "a", streamURL: URL(string: "http://h/1")!),
            Channel(id: "2", name: "Nation 2", categoryID: "a", streamURL: URL(string: "http://h/2")!, epgName: "nation2"),
            Channel(id: "3", name: "Aria", categoryID: "a", streamURL: URL(string: "http://h/3")!),
        ])
        let edited = content.applying([
            "1": ChannelEdit(name: "TV1", number: 101),
            "2": ChannelEdit(number: 2),
            "x": ChannelEdit(name: "Ghost"),
        ])
        XCTAssertEqual(edited.channels.map(\.name), ["TV1", "Nation 2", "Aria"])
        XCTAssertEqual(edited.channels.map(\.number), [101, 2, nil])
        XCTAssertEqual(edited.channels[0].epgName, "FR: TV1 FHD", "the provider name still matches the guide")
        XCTAssertEqual(edited.channels[1].epgName, "nation2")
        XCTAssertEqual(content.applying([:]), content)
    }

    func testADocumentMovesToAnotherNameAndAnExistingOneStays() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let store = FileStore(directory: directory)
        try store.save(["a"], name: "content-old")
        store.move(name: "content-old", to: "content-new")
        XCTAssertNil(store.load([String].self, name: "content-old"))
        XCTAssertEqual(store.load([String].self, name: "content-new"), ["a"])
        try store.save(["b"], name: "content-other")
        store.move(name: "content-other", to: "content-new")
        XCTAssertEqual(store.load([String].self, name: "content-new"), ["a"], "what the new name has stays")
        XCTAssertNil(store.load([String].self, name: "content-other"))
    }

    func testListEditsAreDatedOneByOne() {
        let t0 = Date.utc(2025, 10, 1, 8)
        var library = UserLibrary()
        let list = library.createList(named: "Weekend", now: t0)
        let movie = MediaReference(playlistID: playlistID, type: .movie, itemID: "m1")
        library.toggle(movie, title: "Glass City", imageURL: nil, inList: list, now: t0.addingTimeInterval(10))
        library.toggle(movie, title: "Glass City", imageURL: nil, inList: list, now: t0.addingTimeInterval(20))
        XCTAssertEqual(library.listItemTombstones, [list.uuidString + "|" + movie.itemKey: t0.addingTimeInterval(20)])
        library.toggle(movie, title: "Glass City", imageURL: nil, inList: list, now: t0.addingTimeInterval(30))
        XCTAssertTrue(library.listItemTombstones.isEmpty, "put back: no longer removed")
        library.renameList(list, to: "Films", now: t0.addingTimeInterval(40))
        library.moveItems(inList: list, fromOffsets: [0], toOffset: 1, now: t0.addingTimeInterval(50))
        let stored = library.customLists[0]
        XCTAssertEqual([stored.renamedAt, stored.orderedAt, stored.updatedAt], [t0.addingTimeInterval(40), t0.addingTimeInterval(50), t0.addingTimeInterval(50)])
        XCTAssertEqual(stored.items.map(\.addedAt), [t0.addingTimeInterval(30)])
    }

    func testShowingACategoryAgainReachesTheOtherCopy() {
        let t0 = Date.utc(2025, 10, 1, 8)
        var phone = UserLibrary()
        phone.setHidden(true, playlistID: playlistID, categoryID: "c1", now: t0)
        var mac = UserLibrary().merged(with: phone)
        XCTAssertTrue(mac.isHidden(playlistID: playlistID, categoryID: "c1"), "hiding reaches the other copy")

        mac.setHidden(false, playlistID: playlistID, categoryID: "c1", now: t0.addingTimeInterval(60))
        XCTAssertFalse(phone.merged(with: mac).isHidden(playlistID: playlistID, categoryID: "c1"), "showing it again reaches it too")
        XCTAssertFalse(mac.merged(with: phone).isHidden(playlistID: playlistID, categoryID: "c1"), "and an old copy does not hide it again")

        phone = phone.merged(with: mac)
        phone.setHidden(true, playlistID: playlistID, categoryID: "c1", now: t0.addingTimeInterval(120))
        XCTAssertTrue(mac.merged(with: phone).isHidden(playlistID: playlistID, categoryID: "c1"), "hidden again later wins")
        XCTAssertTrue(phone.merged(with: mac).isHidden(playlistID: playlistID, categoryID: "c1"))

        // Hidden by an older version (no date): shown again elsewhere, it is shown.
        var old = UserLibrary()
        old.hiddenCategoryKeys = [UserLibrary.categoryKey(playlistID: playlistID, categoryID: "c2")]
        var shown = old
        shown.setHidden(false, playlistID: playlistID, categoryID: "c2", now: t0)
        XCTAssertFalse(old.merged(with: shown).isHidden(playlistID: playlistID, categoryID: "c2"))

        phone.removeData(for: playlistID)
        XCTAssertTrue(phone.categoryHiddenAt.isEmpty && phone.categoryShownAt.isEmpty)
    }

    func testHiddenChannelsSyncBothWays() {
        let t0 = Date.utc(2025, 10, 1, 8)
        var phone = UserLibrary()
        phone.setHidden(true, playlistID: playlistID, channelID: "c1", now: t0)
        XCTAssertTrue(phone.isHidden(playlistID: playlistID, channelID: "c1"))
        XCTAssertEqual(phone.hiddenChannelIDs(playlistID: playlistID), ["c1"])

        var mac = UserLibrary().merged(with: phone)
        XCTAssertTrue(mac.isHidden(playlistID: playlistID, channelID: "c1"), "hiding reaches the other device")

        mac.setHidden(false, playlistID: playlistID, channelID: "c1", now: t0.addingTimeInterval(60))
        XCTAssertFalse(phone.merged(with: mac).isHidden(playlistID: playlistID, channelID: "c1"), "unhiding reaches it too")
        XCTAssertFalse(mac.merged(with: phone).isHidden(playlistID: playlistID, channelID: "c1"), "and an old copy does not hide it again")

        phone = phone.merged(with: mac)
        phone.setHidden(true, playlistID: playlistID, channelID: "c1", now: t0.addingTimeInterval(120))
        XCTAssertTrue(mac.merged(with: phone).isHidden(playlistID: playlistID, channelID: "c1"), "hidden again later wins")

        phone.removeData(for: playlistID)
        XCTAssertTrue(phone.hiddenChannels.isEmpty)
    }

    func testPlaylistChannelEditsDecode() throws {
        var playlist = Playlist(name: "P", source: .remote(URL(string: "http://h/p.m3u")!))
        playlist.channelEdits = ["1": ChannelEdit(name: "TV1", number: 101)]
        let decoded = try JSONDecoder().decode(Playlist.self, from: JSONEncoder().encode(playlist))
        XCTAssertEqual(decoded.channelEdits["1"], ChannelEdit(name: "TV1", number: 101))
    }
}
