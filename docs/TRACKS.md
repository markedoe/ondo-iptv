# Sound and subtitle tracks

*[Version française](TRACKS.fr.md)*

Ondo remembers the sound and the subtitles the viewer chooses, per film and per series, and each profile has its own
languages for the titles it never chose for. Both apps follow the same rules, in their cores: `TrackMemory` in IPTVCore
(`Packages/IPTVCore/Sources/IPTVCore/Playback/TrackMemory.swift`) and in the Kotlin core
(`android/core/src/main/kotlin/com/markedoe/ondo/core/playback/TrackMemory.kt`), with the same cases
(`fixtures/track-memory`).

## What is remembered

- **A series**: a sound track or subtitles chosen (or subtitles turned off) during an episode are kept for the series.
  Every next episode starts with them, whether it plays on its own at the end, from Next Episode, or from the series'
  page. The series' other versions (MULTI VFF, 4K, VOSTFR…, docs/VERSIONS.md) take the choice too, where they have the
  language.
- **A film**: kept for the film, so that it starts with them again, from where it was left or from the start. The
  film's other versions (4K, HD, VOSTFR…, docs/VERSIONS.md) take the choice too, where they have the language.
- Each part is kept only once chosen: subtitles chosen alone leave the sound to the profile's language.
- **Live channels** keep nothing per channel. They open with the profile's languages, as a request to the player before
  the stream (Android adds no choice once the channel lists its tracks, so zapping waits for nothing more); a choice on
  a channel is no longer carried to the next one, as it was when the device learned one language for everything.

A choice is kept by what tells the track apart, never by its place in the stream (two episodes list their tracks in
different orders): its language (`fre`, `fra`, `fr-CA` and `fr` are one), whether it is forced (foreign dialogue only)
or for the deaf and hard of hearing, its name when it has no language, and the sound's codec. The stream's track most
like it is chosen; the one the player already plays in that language is kept unless it differs by more than its codec, so
that a start does not switch the sound for nothing.

## When it is missing

A stream starts with the title's choice; when it lacks that language, with the profile's language (Settings, Player);
when it lacks that too, with its own sound track and no subtitles (Android still shows forced subtitles, as Media3's
own Off does). Subtitles turned off for a title stay off whatever the profile's language.

## A profile's languages

Settings, Player: **Audio language** (Automatic, or a language) and **Subtitle language** (Off, or a language), for the
profile open. Automatic is the device's languages, then the stream's default track. They are local settings: nothing
is checked with an outside service.

They also choose **the version played first** of a film or a series listed in several ([VERSIONS.md](VERSIONS.md), "The
version shown first"): a version with the audio language's sound, else one subtitled in the subtitle language. What was
chosen for the title goes before them there too: German sound picked for a film makes its German version the one its
card plays, unless another is in progress or was picked on its page.

## Where it is kept

In the profile's library document (`titleTracks` and `trackDefaults`), next to its history: the choices of the 500
latest titles, under the film's or the series' key (`playlist|kind|id`, as their progress). Another profile starts with
nothing of them. They stay on the device: sync does not carry the playback settings (docs/SYNC.md).

## The players

- **Android** (phone and TV, Media3): the languages are asked of Media3's track selector before the stream opens, then,
  once the stream lists its tracks, the tracks are chosen by the rules above, once per film or episode opened (not again
  at a retry or another address) and never over a track the viewer chose meanwhile; a change of sound is followed by
  the same short seek as a choice in the Audio panel, which keeps the picture with the sound. Settings read late keep
  the tracks already chosen. A change of the selection the viewer
  makes (the Audio and Subtitles panels, Media3's phone controls) is kept; one the app makes (these tracks, a subtitle
  downloaded) is not.
- **Apple** (iPhone, iPad, Mac): the system player's media selection, once its options are read; the MKV films remuxed
  on iPhone and iPad ask for the same sound languages; VLC (MKV films on a Mac, streams the system player refuses)
  chooses among the tracks it lists by the language its track names give (`Track 1 - [French]`), else by the name, the
  subtitles once it lists them (often later than the sound); it turns its own subtitles (forced ones) off only for the
  title's or the profile's Off. What the viewer chose on an item stays when the stream is opened again (a retry, a
  reconnection), a channel's included. A subtitle file loaded is no choice of the viewer's. A choice is kept in the
  library of the profile the playback began in, even when another profile opened meanwhile.

## Subtitle sync

Subtitles that come too early or too late are moved in the player (audio and subtitles menu, **Subtitle sync**), by
steps of 0.1 s, up to 60 s either way, while the film goes on. The offset is kept for that version of the film or the
episode (another version may be another cut) and for the subtitles it was set for (a file by its name, or the stream's
own), and found again next time; any other film starts in sync. It is kept in the profile's library document
(`subtitleOffsets`, the 500 latest), on the device only.

On Android (`SubtitleOffsets` in `android/core/src/main/kotlin/com/markedoe/ondo/core/playback/SubtitleOffset.kt`):

- **Kept per stream**, not per title: a film's version, an episode of a version. Another version can be another cut and
  each episode's file has its own timing, so a new one starts in sync. A subtitle downloaded starts in sync too: it is
  another file. In the profile's library (`subtitleOffsets`, the 500 latest), on the device only, as the tracks.
- **Not on a live channel.** A replay has it, for that playback only.
- **Every track**: text or picture, in the file or downloaded. On Android, Media3's text renderer is told a time moved by
  the offset (`player/SubtitleShift.kt`): nothing is loaded again, paused or playing.
- **Limits.** Earlier than what the player has loaded ahead, the subtitles inside a film are not there yet and do not
  show (a downloaded file is loaded whole). Later, after a jump past what was read, those of the first seconds (as many as
  the offset) are missing.

What Apple moves:

- **A subtitle file**, opened or downloaded: the app draws it, with either engine.
- **The stream's own subtitles when VLC plays it**: VLC's subtitle delay. To show them earlier, VLC holds the picture
  once for as long, so 10 s earlier at most.
- **Not the subtitles the system player draws itself** (HLS, MP4): it has no delay for them. Drawing them in the app
  would take them out of AirPlay and Picture in Picture and drop the viewer's own caption style. The player offers
  nothing for them; More, Player Engine, VLC does where VLC can play the stream.

An offset does not mend subtitles that drift apart little by little: they were made for another frame rate or cut, and
another file is needed.

## Migration

The apps used to learn one sound and one subtitle language for the whole device from every choice in the player. They
no longer learn them: they are read only as the main profile's languages, until that profile sets its own in Settings.
The other profiles start with none.
