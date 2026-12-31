import Foundation
import IPTVCore

/// The sound and subtitles kept per film and per series, and each profile's languages (docs/TRACKS.md): in the open
/// profile's library, on this device; the player asks for them at each stream and tells each choice of the viewer's.
extension AppModel {
    /// The keys `item`'s tracks are kept under: its film's or its series' first (where a choice is kept), then its film's
    /// or its series' other versions, whose choices it takes. Empty for a channel or a replay.
    func trackKeys(for item: PlaybackItem) -> [String] {
        let reference = item.reference
        guard !item.isLive, !item.isCatchup, reference.type == .movie || reference.type == .series else { return [] }
        var keys = [reference.itemKey]
        if reference.type == .movie, let group = films.group(of: reference.itemID) {
            for version in films.versions(group: group) {
                let key = MediaReference(playlistID: reference.playlistID, type: .movie, itemID: version.id).itemKey
                if !keys.contains(key) { keys.append(key) }
            }
        }
        if reference.type == .series, let group = shows.group(of: reference.itemID) {
            for version in shows.versions(group: group) {
                let key = MediaReference(playlistID: reference.playlistID, type: .series, itemID: version.id).itemKey
                if !keys.contains(key) { keys.append(key) }
            }
        }
        return keys
    }

    /// What `item` starts with: the tracks chosen for its title, and the languages of the profile its playback belongs to
    /// (the one open as it started, `playbackProfiles`).
    func titleTracks(for item: PlaybackItem) -> (memory: TitleTracks?, defaults: TrackDefaults?) {
        guard let (other, profile) = otherPlaybackLibrary(of: item) else {
            return (TrackMemory.remembered(library.titleTracks, keys: trackKeys(for: item)), profileTrackDefaults)
        }
        return (TrackMemory.remembered(other.titleTracks, keys: trackKeys(for: item)), profileLanguages(of: other, isMain: profile.isMain))
    }

    /// The library and the profile `item`'s playback belongs to, when it is not the one open.
    private func otherPlaybackLibrary(of item: PlaybackItem) -> (UserLibrary, Profile)? {
        let owner = playbackProfiles[item.reference.playbackKey] ?? activeProfile.id
        guard owner != activeProfile.id, let profile = profiles.first(where: { $0.id == owner }) else { return nil }
        return (otherLibraries[owner] ?? (userStore.load(UserLibrary.self, name: profile.libraryDocumentName) ?? UserLibrary()), profile)
    }

    /// What a subtitle offset is kept under: the version playing (`sourceID`, nil for the one started), another version
    /// being perhaps another cut. Nil for a channel or a replay.
    private static func subtitleOffsetKey(_ item: PlaybackItem, sourceID: String?) -> String? {
        let reference = item.reference
        guard !item.isLive, !item.isCatchup, reference.type != .live else { return nil }
        return [reference.playlistID.uuidString, reference.type.rawValue, sourceKey(item, sourceID: sourceID)].joined(separator: "|")
    }

    /// By how much the subtitles of `item`'s version were moved, with `file` or its own: 0 when they were not.
    func subtitleOffset(for item: PlaybackItem, sourceID: String?, file: String?) -> Double {
        guard let key = Self.subtitleOffsetKey(item, sourceID: sourceID) else { return 0 }
        return SubtitleOffsets.remembered((otherPlaybackLibrary(of: item)?.0 ?? library).subtitleOffsets, key: key, file: file)
    }

    func rememberSubtitleOffset(_ seconds: Double, for item: PlaybackItem, sourceID: String?, file: String?) {
        guard let key = Self.subtitleOffsetKey(item, sourceID: sourceID) else { return }
        let at = Int64(Date().timeIntervalSince1970 * 1000)
        updatePlaybackLibrary(of: item.reference.playbackKey) {
            $0.subtitleOffsets = SubtitleOffsets.remember($0.subtitleOffsets, key: key, file: file, seconds: seconds, at: at)
        }
    }

    /// The open profile's languages: those it set; for the main profile, before it set any, those the player learned on
    /// this device before each profile had its own (`AppSettings.preferredAudioLanguage`…, docs/TRACKS.md "Migration").
    var profileTrackDefaults: TrackDefaults? { profileLanguages(of: library, isMain: activeProfile.isMain) }

    private func profileLanguages(of library: UserLibrary, isMain: Bool) -> TrackDefaults? {
        if let defaults = library.trackDefaults { return defaults }
        guard isMain else { return nil }
        let audio = TrackMemory.language(settings.preferredAudioLanguage)
        let subtitles = settings.subtitlesEnabled ? TrackMemory.language(settings.preferredSubtitleLanguage) : nil
        guard audio != nil || subtitles != nil else { return nil }
        return TrackDefaults(audio: audio, subtitles: subtitles)
    }

    /// The open profile's languages as Settings shows them.
    var trackDefaults: TrackDefaults { profileTrackDefaults ?? TrackDefaults() }

    func setTrackDefaults(_ defaults: TrackDefaults) {
        guard library.trackDefaults != defaults else { return }
        updateLibrary { $0.trackDefaults = defaults }
    }

    /// A choice the viewer made in the player while `item` plays: a sound track, a subtitle track, or subtitles off.
    func rememberTracks(for item: PlaybackItem, audio: TrackPick? = nil, subtitles: TrackPick? = nil, subtitlesOff: Bool = false) {
        let keys = trackKeys(for: item)
        guard !keys.isEmpty, audio != nil || subtitles != nil || subtitlesOff else { return }
        let at = Int64(Date().timeIntervalSince1970 * 1000)
        // The profile the playback belongs to, even when another one opened meanwhile.
        updatePlaybackLibrary(of: item.reference.playbackKey) {
            $0.titleTracks = TrackMemory.remember($0.titleTracks, keys: keys, audio: audio, subtitles: subtitles, subtitlesOff: subtitlesOff, at: at)
        }
    }
}
