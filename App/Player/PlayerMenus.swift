import SwiftUI
import IPTVCore

/// Audio and subtitle tracks, external subtitle file and offset.
struct PlayerTracksMenu: View {
    let controller: PlayerController
    var onImportSubtitles: () -> Void
    var onSearchSubtitles: () -> Void
    var onSyncSubtitles: () -> Void

    var body: some View {
        Menu {
            if !controller.audioTracks.isEmpty {
                Section("Audio") {
                    ForEach(controller.audioTracks) { track in
                        Button {
                            controller.selectAudioTrack(track)
                        } label: {
                            if controller.selectedAudioTrackID == track.id {
                                Label(track.name, systemImage: "checkmark")
                            } else {
                                Text(track.name)
                            }
                        }
                    }
                }
            }
            Section("Subtitles") {
                Button {
                    onSearchSubtitles()
                } label: {
                    Label("Find Subtitles Online…", systemImage: "magnifyingglass")
                }
                Button {
                    onImportSubtitles()
                } label: {
                    Label("Load Subtitle File…", systemImage: "doc.badge.plus")
                }
                if let name = controller.externalSubtitleName {
                    Button {
                        controller.removeExternalSubtitles()
                    } label: {
                        Label("Remove \(name)", systemImage: "xmark.circle")
                    }
                }
                // Not for the subtitles AVPlayer draws itself, which it cannot move.
                if controller.subtitleOffsetRange != nil {
                    Button {
                        onSyncSubtitles()
                    } label: {
                        Label("Subtitle sync", systemImage: "timer")
                        Text(verbatim: PlayerController.subtitleOffsetText(controller.subtitleOffset))
                    }
                    .accessibilityIdentifier("menuSubtitleSync")
                }
                Button {
                    controller.selectSubtitleTrack(nil)
                } label: {
                    if controller.selectedSubtitleTrackID == nil {
                        Label("Off", systemImage: "checkmark")
                    } else {
                        Text("Off")
                    }
                }
                ForEach(controller.subtitleTracks) { track in
                    Button {
                        controller.selectSubtitleTrack(track)
                    } label: {
                        if controller.selectedSubtitleTrackID == track.id {
                            Label(track.name, systemImage: "checkmark")
                        } else {
                            Text(track.name)
                        }
                    }
                }
            }
        } label: {
            Image(systemName: "captions.bubble")
        }
        .help("Audio & subtitles")
        .accessibilityLabel("Audio & subtitles")
    }
}

/// Speed, aspect ratio, sleep timer, engine and stream information.
struct PlayerMoreMenu: View {
    @Environment(AppModel.self) private var model
    let controller: PlayerController
    let item: PlaybackItem?
    var onReportProblem: () -> Void = {}

    var body: some View {
        Menu {
            if controller.canSeek {
                Picker("Speed", selection: Binding(get: { controller.rate }, set: { controller.rate = $0 })) {
                    ForEach([0.5, 0.75, 1.0, 1.25, 1.5, 2.0] as [Float], id: \.self) { rate in
                        // 1.25 as "1.25×" (not "1.2x"), with the viewer's decimal separator.
                        Text(rate == 1 ? String(localized: "Normal") : rate.formatted(.number.precision(.fractionLength(0...2))) + "×").tag(rate)
                    }
                }
            }
            Picker("Aspect ratio", selection: Binding(get: { controller.aspect }, set: { controller.aspect = $0 })) {
                ForEach(VideoAspect.allCases) { aspect in
                    Text(aspect.label).tag(aspect)
                }
            }
            Menu("Sleep Timer") {
                Button("Off") { controller.setSleepTimer(minutes: nil) }
                ForEach([15, 30, 45, 60, 90, 120], id: \.self) { minutes in
                    Button("\(minutes) min") { controller.setSleepTimer(minutes: minutes) }
                }
            }
            if PlayerEngine.isVLCAvailable {
                Picker("Player Engine", selection: Binding(
                    get: { controller.activeEngine == .vlc ? PlayerEngine.vlc : PlayerEngine.apple },
                    set: { controller.switchEngine(to: $0) }
                )) {
                    Text("Apple (AVPlayer)").tag(PlayerEngine.apple)
                    Text("VLC").tag(PlayerEngine.vlc)
                }
            }
            if let size = controller.videoResolution {
                Text("Video: \(String(Int(size.width)))×\(String(Int(size.height)))")
            }
            Toggle("Stream Statistics", isOn: Binding(get: { controller.showsStatistics }, set: { controller.showsStatistics = $0 }))
            // For the rest of this playback, once the viewer switched to another source.
            if let previous = controller.sources.previous {
                Button {
                    controller.sources.back()
                } label: {
                    Text("Back to the previous version")
                    Text(verbatim: previous.label)
                }
                .accessibilityIdentifier("menuPreviousVersion")
            }
            Button("Report a Problem…", action: onReportProblem)
            // The address carries the provider login: not under parental control (it could re-add the playlist).
            if let item, !model.isParentalControlActive {
                Button("Copy Stream URL") { Pasteboard.copy(item.streamURL.absoluteString) }
            }
        } label: {
            Image(systemName: "ellipsis.circle")
        }
        .help("More")
        .accessibilityLabel("More")
    }
}
