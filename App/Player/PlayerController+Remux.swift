import AVFoundation
import IPTVCore

/// MKV films through the system player on iPhone and iPad: their tracks are copied into HLS made of fragmented MP4 (no
/// transcoding, `MatroskaRemux`) and served on 127.0.0.1 (`RemuxServer`), so that HDR10, HLG and Dolby Vision show,
/// Dolby Atmos plays and Picture in Picture works. VLC plays the film when the system player cannot: a codec it does
/// not decode (DTS, TrueHD…), a file without index, a server that does not send parts of the file, or an error while
/// playing. On the Mac, VLC plays MKV films: listening on 127.0.0.1 would need the sandbox's network.server
/// entitlement, which App Review refuses to a player (CLAUDE.md, App Store).
extension PlayerController {
    /// Whether `url` of `item` is an MKV film to remux for the system player.
    func canRemux(url: URL, item: PlaybackItem) -> Bool {
        #if os(iOS)
        enginePreference != .vlc && !forceVLCForItem && !item.isLive && !item.isCatchup && url.pathExtension.lowercased() == "mkv"
            && !(isExternalPlaybackActive || player.isExternalPlaybackActive)
        #else
        false
        #endif
    }

    /// Starts the remux of an MKV film when it applies; false lets VLC play it.
    func startRemux(url: URL, item: PlaybackItem) -> Bool {
        #if os(iOS)
        guard canRemux(url: url, item: item) else { return false }
        if showsElsewhere {
            // Picture in picture closes with an empty player: what it shows stays, paused, while the film opens.
            holdItem()
        } else {
            emptyPlayer()
        }
        noteAttempt(url, engine: "the system player (MKV remuxed)")
        let headers = item.headers.dictionary
        // The title's sound language, then the profile's, then the device's (docs/TRACKS.md).
        let wanted = wantedTracks(for: item)
        let languages = TrackMemory.audioLanguages(memory: wanted.memory, defaults: wanted.defaults) + Locale.preferredLanguages
        let opened = clock
        remuxTask = Task { [weak self] in
            do {
                let source = HTTPByteSource(url: url, headers: headers)
                let remux = try await MatroskaRemux.open(source, preferredLanguages: languages)
                let server = try RemuxServer(remux: remux, source: source)
                let address = try await server.start()
                guard let self, !Task.isCancelled, self.item?.id == item.id else {
                    server.stop()
                    return
                }
                server.onFailure = { [weak self] failure in
                    Task { @MainActor in self?.note("remux: \(failure)") }
                }
                server.onRequest = { [weak self] request in
                    Task { @MainActor in self?.note("remux served \(request)") }
                }
                server.onListenerFailure = { [weak self, weak server] failure in
                    Task { @MainActor in
                        guard let server else { return }
                        self?.remuxServerFailed(server, failure)
                    }
                }
                self.remuxServer = server
                if let duration = remux.file.duration,
                   let credits = CreditsChapter.start(in: remux.file.chapters, duration: duration) {
                    self.creditsStart = credits
                }
                let codecs = remux.tracks.map { FragmentWriter.codecName($0.codec) }.joined(separator: ", ")
                let wait = String(format: "%.1f", self.clock - opened)
                self.note("remux ready after \(wait) s: \(codecs), \(remux.videoRange), \(remux.segments.count) segments")
                // The playlist lives on this device: a TV reached by AirPlay could not read it.
                self.player.allowsExternalPlayback = false
                self.startApple(url: address, headers: [:])
            } catch {
                guard let self, !Task.isCancelled, self.item?.id == item.id else { return }
                self.remuxTask = nil
                self.remuxFailed(error)
            }
        }
        return true
        #else
        return false
        #endif
    }

    /// The remux could not start: VLC plays the film, unless the Apple engine is chosen, which cannot open the MKV file
    /// itself (AVPlayer would fail with a message about Xtream's HLS format): a message names the engines that can.
    func remuxFailed(_ error: Error) {
        if enginePreference != .apple, keepsOffVLC {
            // VLC draws in the app only: the picture in picture window would close.
            note("remux not possible (\(error)), in picture in picture")
            let message = String(localized: "Playback failed.")
            if recover(from: Self.recoveryFault(error), saying: (message, .provider)) { return }
            state = .failed(message: message, attribution: .provider)
            lookUpSources()
            return
        }
        guard enginePreference == .apple else {
            note("remux not possible (\(error)): VLC plays the film")
            forceVLCForItem = true
            loadCurrentCandidate()
            return
        }
        // Not forced to VLC: a retry tries the remux again, rather than AVPlayer opening the MKV file itself.
        note("remux not possible (\(error)): the Apple engine cannot open the MKV file")
        let message = String(localized: "The Apple engine cannot play this MKV film. Choose Automatic or VLC (More, Player Engine).")
        state = .failed(message: message, attribution: .app)
    }

    #if os(iOS)
    /// The film's server stopped listening: iOS takes back the sockets of an app left suspended a while (a paused film,
    /// the phone locked). The remux starts again where the film was, paused if it was, rather than VLC taking over
    /// (which has no HDR, Dolby Atmos or Picture in Picture).
    func remuxServerFailed(_ server: RemuxServer, _ failure: String) {
        guard remuxServer === server, item != nil else { return }
        if state == .ended {
            // Nothing is left to play: the provider is not reached again (subscriptions often allow a single
            // connection) and the film does not end a second time. Playing it again starts a new remux.
            note("remux server failed (\(failure)) after the end: the remux starts again when the film is played")
            stopRemux()
            player.replaceCurrentItem(with: nil)
            remuxStoppedAfterTheEnd = true
            return
        }
        note("remux server failed (\(failure)): the remux starts again")
        keepPositionForFallback()
        loadCurrentCandidate()
    }
    #endif

    /// AVPlayer failed on a remuxed film whose server stopped listening before the player heard of it: the remux starts
    /// again (`remuxServerFailed`) instead of VLC taking over. True when it does.
    func restartRemuxIfItsServerFailed() -> Bool {
        #if os(iOS)
        guard let server = remuxServer, server.hasFailed else { return false }
        remuxServerFailed(server, "the system player could not reach it")
        // A film that had ended, played again or moved in before the server's failure was heard of: it starts again
        // where the viewer asked (at its end, nothing is left to play).
        if duration <= 0 || currentTime < duration - 1 { _ = restartRemuxStoppedAfterTheEnd(at: currentTime) }
        return true
        #else
        return false
        #endif
    }

    /// Ends the remux of the film that played (a new item, a fallback, the player closing): while it opens, cancelling
    /// its task stops its requests; once it plays, the server's `stop()` closes the remux and its source, so that the
    /// provider sends nothing more for it (subscriptions often allow a single connection).
    func stopRemux() {
        remuxTask?.cancel()
        remuxTask = nil
        remuxStoppedAfterTheEnd = false
        #if os(iOS)
        remuxServer?.stop()
        remuxServer = nil
        player.allowsExternalPlayback = true
        #endif
    }

    /// What AVPlayer said when it failed, for the log: its error, the one beneath, and the last entries of the item's
    /// error log (their addresses left out).
    func noteAppleFailure(_ error: Error?, item: AVPlayerItem) {
        #if TESTFLIGHT_DOWNLOADS || DEBUG
        diagnostics?.failed(error, item: item)
        #endif
        guard let error = error as NSError? else {
            note("AVPlayer failed without an error")
            return
        }
        var line = "AVPlayer failed: \(error.domain) \(error.code), \(error.localizedDescription)"
        if let underlying = error.userInfo[NSUnderlyingErrorKey] as? NSError {
            line += " (\(underlying.domain) \(underlying.code), \(underlying.localizedDescription))"
        }
        note(line)
        for event in (item.errorLog()?.events ?? []).suffix(3) {
            note("AVPlayer error log: \(event.errorDomain) \(event.errorStatusCode), \(event.errorComment ?? "")")
        }
        for event in (item.accessLog()?.events ?? []).suffix(3) {
            // The file's type only: its name could be the film's title.
            let type = event.uri.flatMap { URL(string: $0)?.pathExtension }.flatMap { $0.isEmpty ? nil : $0 } ?? "-"
            note("AVPlayer access log: \(type) file, \(event.numberOfBytesTransferred) bytes, \(Int(event.indicatedBitrate)) b/s")
        }
    }

    /// The format playing, for Stream Statistics: "MKV", or "MKV, converted for the system player" while the film is
    /// remuxed for AVPlayer.
    var formatDescription: String? {
        guard candidates.indices.contains(candidateIndex), let format = MediaFormat.label(for: candidates[candidateIndex]) else {
            return nil
        }
        #if os(iOS)
        if remuxServer != nil { return String(localized: "\(format), converted for the system player") }
        #endif
        return format
    }

    /// The engine as the problem report names it.
    var engineName: String {
        if activeEngine == .vlc { return "VLC" }
        #if os(iOS)
        if remuxServer != nil { return "AVPlayer (MKV remuxed)" }
        #endif
        return "AVPlayer"
    }
}
