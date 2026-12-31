import AVFoundation
import IPTVCore

/// Subtitle files, drawn by `PlayerView`, and the offset of the subtitles (docs/TRACKS.md).
///
/// The offset moves a subtitle file, and the stream's own subtitles when VLC plays it (its public subtitle delay). Those
/// AVPlayer draws are not moved, and nothing is offered for them: it has no delay for them, and drawing them here
/// instead (`AVPlayerItemLegibleOutput`) would take them out of AirPlay and picture in picture, drop the viewer's own
/// caption style and could not show them earlier than AVPlayer hands them over.
extension PlayerController {
    // MARK: Files

    func loadExternalSubtitles(from url: URL) throws {
        let accessing = url.startAccessingSecurityScopedResource()
        defer { if accessing { url.stopAccessingSecurityScopedResource() } }
        _ = loadExternalSubtitles(data: try Data(contentsOf: url), name: url.lastPathComponent)
    }

    /// A subtitle file opened, or downloaded from a subtitle service. False, and nothing changes, when it holds none.
    func loadExternalSubtitles(data: Data, name: String) -> Bool {
        let cues = SubtitleParser.parse(data)
        guard !cues.isEmpty else { return false }
        externalSubtitles = cues
        externalSubtitleName = name
        showSubtitleTrack(nil)
        restoreSubtitleOffset()
        return true
    }

    func removeExternalSubtitles() {
        externalSubtitles = []
        externalSubtitleName = nil
        restoreSubtitleOffset()
    }

    // MARK: The line on screen

    /// Where the picture is now. The engines tell `currentTime` four times a second: a line read from it came up to a
    /// quarter of a second late.
    var subtitleClock: Double {
        if let subtitleClockForTests { return subtitleClockForTests() }
        guard pendingStart == nil else { return currentTime }
        if activeEngine == .vlc {
            // VLC says the time every quarter of a second only: it goes on from there, no longer than two of them.
            guard isPlaying, let toldAt = vlcTimeToldAt else { return currentTime }
            return currentTime + min(max(clock - toldAt, 0), 0.5) * Double(rate)
        }
        // Without an item (a remux opening) the clock says 0.
        guard player.currentItem != nil else { return currentTime }
        let seconds = player.currentTime().seconds
        return seconds.isFinite ? seconds : currentTime
    }

    /// Shows the file's line for where the picture is, and comes back when it changes: at each time the engines tell, and
    /// between two of them.
    func updateSubtitleLine() {
        subtitleLineTask?.cancel()
        subtitleLineTask = nil
        guard !externalSubtitles.isEmpty else {
            if currentExternalCue != nil { currentExternalCue = nil }
            return
        }
        let time = subtitleClock - subtitleOffset
        let cue = SubtitleParser.cue(at: time, in: externalSubtitles)
        if cue != currentExternalCue { currentExternalCue = cue }
        guard isPlaying, rate > 0, let next = SubtitleParser.nextChange(after: time, in: externalSubtitles) else { return }
        // Further than the next time told: looked at again then.
        let wait = (next - time) / Double(rate)
        guard wait < 0.5 else { return }
        subtitleLineTask = Task { [weak self] in
            try? await Task.sleep(for: .seconds(max(wait, 0.01)))
            guard !Task.isCancelled else { return }
            self?.updateSubtitleLine()
        }
    }

    // MARK: The offset

    /// How far the subtitles on screen can be moved; nil when they cannot (none, or those AVPlayer draws).
    var subtitleOffsetRange: ClosedRange<Double>? {
        Self.subtitleOffsetRange(file: externalSubtitleName != nil, engine: activeEngine, track: selectedSubtitleTrackID != nil)
    }

    /// VLC shows its own subtitles earlier by playing the rest later: the picture stands still for as long as they are
    /// moved, once. Past ten seconds that would be taken for a stream that stopped (`PlaybackRecovery`).
    nonisolated static func subtitleOffsetRange(file: Bool, engine: PlayerEngine, track: Bool) -> ClosedRange<Double>? {
        if file { return SubtitleOffsets.range }
        return engine == .vlc && track ? -10...SubtitleOffsets.range.upperBound : nil
    }

    /// Moves the subtitles by `seconds` more (later when positive), while the film goes on.
    func moveSubtitles(by seconds: Double) { setSubtitleOffset(subtitleOffset + seconds) }

    func setSubtitleOffset(_ seconds: Double) {
        guard let range = subtitleOffsetRange else { return }
        let offset = SubtitleOffsets.rounded(seconds, in: range)
        guard offset != subtitleOffset else { return }
        subtitleOffset = offset
        applySubtitleOffset()
        keepSubtitleOffset()
    }

    /// The offset kept for the version playing and the subtitles shown: 0 for a film nothing was set for.
    func restoreSubtitleOffset() {
        saveSubtitleOffset()
        subtitleOffset = item.flatMap { keptSubtitleOffset?($0, sources.current?.id, externalSubtitleName) } ?? 0
        applySubtitleOffset()
    }

    /// What VLC is told: nothing of a file's offset, whose lines are drawn here.
    var vlcSubtitleOffset: Double {
        guard externalSubtitleName == nil, let range = Self.subtitleOffsetRange(file: false, engine: .vlc, track: true) else { return 0 }
        return SubtitleOffsets.rounded(subtitleOffset, in: range)
    }

    func applySubtitleOffset() {
        #if canImport(VLCKitSPM)
        if activeEngine == .vlc { vlcBackend?.setSubtitleDelay(vlcSubtitleOffset) }
        #endif
        updateSubtitleLine()
    }

    /// Kept once the viewer stops moving it: a held button changes it several times a second.
    private func keepSubtitleOffset() {
        guard let item, let onSubtitleOffset else { return }
        let (source, file, offset) = (sources.current?.id, externalSubtitleName, subtitleOffset)
        let note = "subtitles moved by \(offset) s"
        subtitleOffsetSave = { [weak self] in
            self?.note(note)
            onSubtitleOffset(item, source, file, offset)
        }
        subtitleOffsetTask?.cancel()
        subtitleOffsetTask = Task { [weak self] in
            try? await Task.sleep(for: .seconds(1))
            guard !Task.isCancelled else { return }
            self?.saveSubtitleOffset()
        }
    }

    /// Keeps now what waits to be (another film, another version, the player closing).
    func saveSubtitleOffset() {
        subtitleOffsetTask?.cancel()
        subtitleOffsetTask = nil
        let save = subtitleOffsetSave
        subtitleOffsetSave = nil
        save?()
    }

    /// An offset in words: "In sync", "0.5 s later", "1.2 s earlier".
    nonisolated static func subtitleOffsetText(_ seconds: Double) -> String {
        let amount = abs(seconds).formatted(.number.precision(.fractionLength(1)))
        if seconds > 0 { return String(localized: "\(amount) s later") }
        return seconds < 0 ? String(localized: "\(amount) s earlier") : String(localized: "In sync")
    }
}
