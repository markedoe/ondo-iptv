# Live diagnostics

*[Version française](DIAGNOSTICS.fr.md)*

When playback fails on one TV and nowhere else (the player buffers or reconnects in a loop), the problem report is
not enough: it shows the end, not the loop. Live diagnostics sends what the player does, as it does it, to Ondo's
diagnostics relay, where a developer watches it live. The Android app also sends its speed, its pages and the content:
titles, categories, playlists' names, searches and what is watched. The iPhone, iPad and Mac app sends playback events
only, never a title. Neither ever sends a login, a password or an address.

**Only two kinds of build have it**, both for internal testers: an Android build that stays in Google Play internal testing, and Apple's internal
TestFlight edition. Every other build, the stores' included, is made without it: no setting, no code screen, no address. External TestFlight groups receive the App Store edition, so they do not have it
either. This page describes both apps; what differs on Apple devices is [below](#iphone-ipad-and-mac).

## For the viewer

Settings → Diagnostics → Live diagnostics (on a TV, the Diagnostics part of Settings) has one switch. Turned on, it
asks for a **diagnostics code**: six digits, on the number keys (the remote's or the screen's), given by whoever
troubleshoots. "Ask for a diagnostics code; it works once, for 10 minutes." **Start** sends it to the relay
(`POST /v1/claim`), whose address is built into the app ([below](#the-relays-address)), and
says what happened:

- accepted: the session starts and its code (8 letters and digits, no 0/O or 1/I/L) shows in large type;
- refused: the code is wrong, already used or expired (401), and the switch stays off;
- "Too many tries, try again later": the relay takes 20 code entries an hour from everyone (429);
- unreachable: no answer, or an answer that is not the relay's (a redirect, a 5xx).

The relay answers an accepted code with the session's id and a long random token. The token is kept in memory only,
never written to the disk; every activation needs a new code. Nothing of Live diagnostics is saved: no address, no
key, no preference file, and a new launch starts with it off.

While a session runs, a red dot with "Diagnostics on" shows at the bottom left of the player and of every page of
the app, Home included (the dot alone in picture in picture). Nothing about it is hidden, and nothing is ever sent
while it cannot be seen. The session ends:

- when the switch is turned off;
- as soon as Ondo leaves the screen (not in picture in picture, where it goes on;
  the process stops: Home, another app, the TV asleep), and so at the next launch
  too; a code answered after that starts nothing;
- when the relay refuses the token (401) or is full for the session (429 with its reason), with a message under the
  switch.

A session that ends while the player is open sends nothing more; what plays is kept in memory again
([below](#report-a-playback-problem-android)), and a new session goes on with the same player.

The app asks the relay with its own client: no redirect is followed (the token goes to the relay and nowhere else; a
30x is "unreachable"), and its User-Agent is `Ondo/<version> diagnostics`, never the player's.

### Report a playback problem (Android)

A film goes wrong at a moment nobody chose, so a build with diagnostics keeps the last minutes of playback in memory all the
time (`PlaybackRecord`): every playback event below, the network and the memory; 3,000 events and 1 MiB at most, the
oldest let go, never on the disk. That is over 5 minutes of a film that opens again every 2 seconds, and about half an hour of
one that plays; what says which stream plays (`stream.open`, `tracks`, the formats, the decoders) stays however old.

The player then has a button, **Report a playback problem** (a flag), for films, episodes and channels: last of a
TV's controls (after More, at the end of the row), first of the bottom row on a phone, beside Try Again on the error, and on a TV in the
question about another source. It never pauses, seeks or changes what plays. A press, without a code:

- opens a session (`POST /v1/report`) that gets `viewer.report` first (the position), then what was kept, then the
  rest live, until Ondo leaves the screen or for 30 minutes; "Report sent" with the session's 8 characters shows once the relay
  has what was kept;
- when it cannot be sent, says so and asks the relay again after 5 seconds, then less and less often (every minute),
  while Ondo is on screen; what was kept waits, and goes on being kept. Ondo left, the next press sends it;
- during a session, a report's or a code's, only adds a `viewer.report` event, and says so.

"Report a Problem…", in the player's More menu, is something else and stays: a readable text the viewer sends themselves.

The button is there to find one playback problem and goes away with it. Its places: `player/PlaybackReport.kt` (the button on
the error, the message), its uses in `PlayerActivity`, `TvPlayerControls`, `PhonePlayerControls` and `SourceSwitchViews`
(`LocalPlaybackReport`), `LiveDiagnostics.report` and `StopReason.TIME_OVER`, `RelayClient.report`, `DiagEvent.VIEWER_REPORT`,
the `report_playback*` texts and the sentences that name the button in `live_diagnostics_hint` and
`help_privacy_diagnostics` (seven languages), `/v1/report` in the relay, `PlaybackReportButtonTest`, this section and the privacy
page's sentence. `PlaybackRecord` may stay: a session with a code begins with it too.

## What is sent

Batches of at most 200 events (48 KiB), every 2 seconds, off the main thread, to `POST /v1/<session>/events` with the
session's token in `X-Ondo-Diag-Token`. Events wait in a queue of 5,000; past it the oldest go, and the next batch says how many
(`queue.dropped`). A batch the relay could not take (network down, a 429 without the relay's reason) goes back in
the queue and is sent again. A batch it refuses as too large (413) or malformed (400) is dropped, counted, said in a
later batch (`batch.rejected`), and the session goes on.

Each event is `{"t": <ms since the session started>, "type": …, …fields}`; the relay adds `seq` and `rx` (the time it
received it). On Android, the launch and the refreshes happen before the code is typed: a build with diagnostics keeps the first 30
events of its launch, the last 60 others (`startup`, `refresh.*`, `rows.built`, the slow reads) and [the last minutes of
playback](#report-a-playback-problem-android) in memory, never on the disk, and a session begins with them, their `t` below zero.

"All" is Android, iPhone, iPad and Mac. The fields are Android's; [Apple's differences](#iphone-ipad-and-mac) are below.

| Event | Sent by | Fields |
|---|---|---|
| `session.start` | all | `app`, `versionCode`, `model` (manufacturer and model), `android`, `sdk`, `tv`, `network` (wifi, ethernet, cellular, vpn, other, none), `maxHeapMb` |
| `memory` (every 10 s) | all | `javaUsedMb`, `javaMaxMb`, `nativeUsedMb`, `nativeHeapMb`; since the app started, `gcCount`, `gcMs`, `gcBlockingCount`, `gcBlockingMs` (garbage collections, and those the app waited for) |
| `memory.blocked` (player open) | Android | a garbage collection the whole app waited for, what plays too: `stoppedMs`, `beforeMb`, `afterMb`, `playing`, `positionMs`, `aheadMs`, `bufferMb` (what the player's buffer holds) and `limitMb` (what it may) |
| `screen.mode` (TV before Android 12, setting on) | Android | the display mode for a film: `filmRate`, `source` (`stream`, `pictures`, `known`), `width`, `height`, `beforeHz`, `askedHz` (absent when the screen stays as it is), `obtainedHz`, `tookMs` |
| `memory.full` (player open) | Android | the buffer is full below its best and the memory has no room to try more; once until the next collection: `usedMb`, `maxMb`, `bufferMb`, `limitMb`, `positionMs`, `aheadMs` |
| `memory.trim`, `thermal` | Android | Android asks for memory: `level`; the device's heat: `status` (0 none to 6 shutdown, Android 10 and later) |
| `network.available`, `network.lost`, `network.capabilities` | all | `network` (as in `session.start`), `validated`, `downKbps` |
| `player.created` | all | a new player (each title, each rebuild) |
| `stream.open` | all | `content` (live, replay, episode, vod), `title`, `subtitle`, `item` (hash of the item's internal key), `stream` (below), `address` / `addresses` (which of the title's addresses), `positionMs` |
| `player.state` | all | `from`, `state` (IDLE, BUFFERING, READY, ENDED): every change |
| `buffering.start`, `buffering.end` | all | `positionMs`; `durationMs`, `to` |
| `player.playWhenReady`, `player.isPlaying`, `player.suppression` | all; `player.suppression`: Android | `value`, `reason` |
| `player.discontinuity` | all | `reason`, `fromMs`, `toMs` |
| `format.video`, `format.audio` | Android | `mime`, `container`, `codecs`, `bitrate`, `peakBitrate`, `width`, `height`, `fps`, `channels`, `sampleRate`, `language` |
| `format.chosen` | all | the same, with `track` and `reason`: the bitrate and resolution the player chose to load |
| `tracks` | all | `groups`: each group's `type`, `count` and selected format |
| `decoder.video`, `decoder.audio` | Android | `name`, `initMs` |
| `video.firstFrame`, `video.size`, `video.droppedFrames`, `audio.underrun` | all; `audio.underrun`: Android | `after` (open, zap, next) and `sinceAskedMs` (from the key pressed), `sinceOpenMs`; `width`, `height`; `count`, `elapsedMs`; `bufferMs`, `sinceFeedMs` |
| `audio.gap` | Android | the sound came more than 200 ms after what it should have followed: `lateMs`, `atStart` (the beginning of the film, or where it was moved to; otherwise a hole in the middle), `did`, `silentMs` (how much the picture ran in silence: less than `lateMs` when the viewer moved elsewhere or changed the track), `jumpedMs` (how much was passed over). `did`: WAITED (the picture ran until the sound was due), JUMPED (the picture had the gap too, or the memory was full before its next one, or the silence was over 1 minute, 10 at the beginning; always so for a channel, a replay, HLS or a format other than Matroska and MP4, left to Media3), WAITED_AND_JUMPED, WRONG_TIME (one sound stamped too far ahead, or sound due after the film's end: not waited for). Said when the silence ends |
| `audio.clock` | Android | once for each opening, jump or change of track of a sound that goes out as it is (Dolby, DTS), after it played 1 s: `stale` (the output's count of what was played is not believed), `leadMs` (the position Media3 takes from that count, less the time played: a little under 0 when right), `givenMs` (the same for the position the player follows), `elapsedMs` (the time played), `countMs` (the count as the device says it), `beforeMs` (the one it ended with before the jump: the same when it is stale), `timestampMs` (where the output's timestamp says the sound is) |
| `audio.staleCount` | Android | such a count was over 200 ms ahead of the time played, which no sound can be: when met, `countMs`, `beforeMs`, `timestampMs`, `elapsedMs`, `leadMs`, `writtenMs` (the position Media3 took from it: what was written so far); then `did` (what the clock followed instead: TIMESTAMP, or ELAPSED, the time played, without a sane timestamp), `lastedMs` and `until`: RIGHT (the count was right again) or LEFT (another jump, another track, or the player closed). Said at its end. It can also come from a healthy device whose count runs ahead of the speaker for a while: there `countMs` differs from `beforeMs` (or there is no `beforeMs`, on a first opening) and is no more than about `writtenMs`, and `until` is soon RIGHT; on a device that keeps the count of before the jump, `countMs` is `beforeMs`, most often far past `writtenMs`, and lasts until the sound has played that long |
| `stats` (each second while playing or buffering, not paused) | all | `state`, `playWhenReady`, `positionMs`, `bufferedMs`, `aheadMs`, `receivedBps` (the bytes really received since the last line), `bandwidthBps` (Media3's estimate, only once it rests on data: it is made when a transfer ends, and a film or a channel is one transfer), `loading`, `loadingMs` and `loads` (the time spent loading since the last line, and how many times it started); for a film with [a reserve](READ-AHEAD.md), `reserveMs` (what it holds beyond the buffer), `reserveMb` (the memory it takes) and `card`, [its external storage](READ-AHEAD.md#on-external-storage-if-the-viewer-asks-for-it): `OFF`, `WAITING` (on, the memory is enough so far), `USED`, or why it was left (`ABSENT`, `FULL`, `SLOW`, `FAILED`, `EJECTED`, `MEMORY`); when it is on, `cardMb` (what it holds), `cardWrittenMb` (written in this film) and `cardSlowestWriteMs` (the longest write of a 2 MB piece) |
| `player.error` | all | `code` (`PlaybackException` code name), `causes` (class names of the cause chain), `http`, `positionMs` |
| `load.error` | all | `stream`, `dataType`, `track`, `loadMs`, `bytes`, `canceled`, `code`, `causes`, `http` |
| `player.stuck` | Android | the player stands still with enough loaded and no error: `verdict` (STUCK, WITHOUT_SOUND), `aheadMs`, and what each decoder was given, drew or played, and skipped: `videoIn`, `videoOut`, `videoSkipped`, `audioIn`, `audioOut`, `audioSkipped` |
| `playlist.askedAgain` | Android | a reload of a redirected live playlist was refused (`http`) and the channel's own address asked instead; no `load.error` when it answers |
| `readAhead.cut`, `readAhead.low` | Android | a cut lived through on [the reserve](READ-AHEAD.md): `waitMs`, `reserveMs`, `bufferedMs`, `hidden` and `shown` (the cuts so far), `requests`; less than 8 s left: `why` (`SLOW`, the provider sends less than the film needs while it answers; `CUTS`, it is away too long), `aheadMs`, `receivedBps` (while it answers, over the last minute), `filmBps`, `withoutConnectionPct`, `hidden`, `shown` |
| `policy.retry` | Android | `StreamLoadErrorPolicy`'s answer: `refused`, `retry`, `delayMs`, `errorCount`, `dataType`, `http`, `cause` |
| `recovery.error` | all | `RecoveryDriver` hears an error: `fault`, `retryAfterS`, `phase` |
| `recovery.decision` | all | every decision: `action` (REPREPARE, RECONNECT, REBUILD, WAIT_FOR_NETWORK, GIVE_UP, FINISHED), `fault`, `attempt`, `of`, `afterS`, `phase`, `resumeMs` |
| `recovery.retry`, `recovery.step` | all | a retry and its `delayMs`; the step taken once the wait is over |
| `watchdog` | all | the samples saw a stall: `action`, `fault` (NOT_STARTED, STALLED), `positionMs`, `receivedBytes` |
| `source.prompt`, `source.accept`, `source.keepTrying`, `source.switch` | all | the source questions and changes, by kind (SAME_VERSION, QUALITY, LANGUAGE, original), `reason`, `positionMs` |
| `live.decision` | all | what a channel that stopped does (`LiveRecovery`; `LiveReconnects` on Apple): `cause` (ended, failed, tooLong; behindWindow on Android, stalled on Apple), `step` (Reconnect, BackToLiveEdge, NextAddress, Error), `afterMs` (the wait before a reconnection or the next address), `count` and `of` (the reconnections of a channel with one address; with several, all the channel's openings), `played` |
| `subtitle.sync` | Android | the subtitles moved (Subtitle sync): `offsetMs` (positive: later), `kept` (from an earlier play, not just set), `downloaded` (a downloaded subtitle), `positionMs` |
| `player.seek` | Android | `ms` until the player is ready again, `toMs` |
| `startup` | Android | a moment of the launch: `mark` (ready, home kept shown, first screen, catalogue read, home rows, home whole…), `sinceStartMs` (since the process started), `tookMs` |
| `refresh.start`, `refresh.end` | Android | `refresh` (catalogue: the saved one read; playlist; guide), `trigger` (launch, playlistChanged, viewer, stale, missing, add, sync, afterPlayback, catalogue), `playing`, `scrolling`; `result` (ok, kept, none, failed, canceled, heldForPlayback), `totalMs`, each step (`readMs`, `loadMs`: download and reading, `namesMs`, `indexMs`, `saveMs`), `downloadMs`, `requests`, `bytes`, `channels`, `movies`, `series`, `categories`, `programs`, `cause`, `http` |
| `rows.built` (50 ms or more) | Android | `rows` (home, movies, series; filmGroups, filmGroupsKept, seriesGroups, seriesGroupsKept: the versions grouped), `ms`, `scrolling` |
| `metadata`, `images` (every 10 s when any) | Android | titles asked of TMDb: `count`, `p50Ms`, `p95Ms`, `maxMs`, `failed`; pictures: `memory`, `disk`, `network`, `failed`, `canceled`, and the same times for those not in memory |
| `sync` | Android | a session with another device: `role`, `regular`, `probe`, `bytes`, `worked`, `exchangedMs`, `totalMs`, `playing` |
| `db.slow` (100 ms or more) | Android | `query` (the function's name, or the document's kind), `action`, `ms`, `bytes`, `main` (on the main thread) |
| `frames`, `keys` (every 5 s while something moves, for one screen) | Android | `screen` (the page's kind, Player); `count`, `p50Ms`, `p95Ms`, `maxMs`, `slow` (over two refreshes of the screen), `frozen` (over 700 ms), `uiP95Ms`, `uiMaxMs` (the main thread's part), `lost`; `vertical`, `horizontal`, `other` keys, the time from the key to the frame that shows it (`measured`, `p50Ms`, `p95Ms`, `maxMs`), `withoutFrame` (keys no frame showed within a second) |
| `key.slow` (over 200 ms) | Android | `screen`, `key` (up, down, left, right, ok, back, channel, other: never which letter), `ms`, `handledMs`; a key whose screen is left before its frame is not timed |
| `main.stall` (over 250 ms) | Android | `screen`, `ms`, `scrolling`, `stacks`: where the main thread was, one or two times (class and method names, line numbers) |
| `page.open`, `page.state`, `page.close`, `page.stuck` | Android | `page` (its kind), `title` (a film's or a series' page); `from`, `to` (OPENING, LOADING, CONTENT, EMPTY, ERROR), `afterMs`, `sinceOpenMs`; `state`, `openMs`; `page.stuck`: nothing to show 5 s after it opened |
| `rows` | Android | Home's rows when they change: `carousel` (its count), `pending` (what is still worked out), `rows`: each one's name, whether it is shown, empty or hidden, and its count |
| `focus` | Android | the remote's focus: `what` (lost: its item left the page; placed: put on the page's first item; nowhere: the page took none for 5 s), `screen` |
| `search` | Android | `query`, `filtered`, `ms`, `movies`, `series`, `channels` (how many found), `first` (three titles) |
| `content.summary` | Android | per `kind` (movies, series, channels): `playlist`, `count`, `categories`, `emptyCategories`, `hiddenCategories`, `withoutCategory`, `withoutPicture`, `withoutYear`, `withoutTmdbId` (none from the provider), `tmdbKept` (found on TMDb by the app) |
| `content.labels` | Android | what the names say: `found` (how many titles have each label: UHD, HDR, MULTI, VOSTFR…), `without` (how many have none for the quality, range, language, subtitles), `soundInName` (names that tell their sound, which the app does not read) |
| `content.categories` | Android | `from`, `items`: each category's name, the tag read from it, its count, whether it is hidden |
| `content.groups` | Android | the versions grouped: `titles`, `groups`, `sizes` (how many groups of each size), `suspects`, `apart` |
| `content.suspects` | Android | groups that look wrong: why (many: over 12 versions; years: more than a year apart; ids: different films on TMDb; episode: an episode among the films), the size, then for each of 8 versions its name, year, TMDb id and category's place in `content.categories` |
| `content.apart` | Android | two groups of one title that may be one: why (undated, sameYear), then the first version of each, as above |
| `content.titles` | Android | as many titles as fit, those of several versions first: the name the app shows (empty when it is the provider's), then for each version its name, its labels and its category's place; at the end, `several`, `sent`, `of` |
| `playback.match` (10 s into each stream) | Android | what the app said: `title`, `subtitle`, `name`, `category`, `versions`, `chip`, `playsFirst` and `firstWhy` (whether it is the version offered first, and why), `shown` (the badges) and `shownFrom` (MEASURED, PROVIDER, NAME), `labels`, `switched`; what the stream holds: `found` (size, range, codec, sound), `audio` and `text` (10 tracks at most: language, codec, channels, selected / unsupported / default / forced, name), `tracksWhy` (stream, remembered, setting, viewer); `mismatch`: quality, qualityShown, qualityUnsaid, range, rangeShown, rangeUnsaid, codec, sound, atmos, language, languageUnknown, multi, subtitles |
| `viewer.report` | Android | the viewer pressed Report a playback problem: `positionMs`, `state`, `playWhenReady`, `shown` (player, question, error) |
| `queue.dropped` | all | `events` lost because the queue was full |
| `batch.rejected` | all | `events` dropped because the relay refused their request, `reason` (tooLarge, bad) |

A **stream** is `{"id": …, "scheme": …, "ext": …}`: `id` is the first 12 hex digits of SHA-256 over this
session's random salt, kept in memory only, and the address (the same stream keeps its id within a session, never
across sessions; nobody without the salt can test an address against it), `scheme` is `http`, `https`, `rtmp`…, `ext` is a known extension only (`m3u8`, `ts`, `mkv`, `mp4`…).

### Never sent

The addresses of streams and playlists, the host, the login, the password, the query string, any path, e-mail addresses,
API keys: on no platform. On iPhone, iPad and Mac, no title, category or name either ([below](#iphone-ipad-and-mac)).

On Android, titles, categories, playlists' names, searches and what is watched **are** sent, and the screen says so. What
leaves is checked last, before a batch goes (`DiagnosticsJson`): the hosts, logins, query values and path parts of what played,
of every playlist and of the keys saved in the app, the domains above each host and the catalogue's stream hosts
are masked wherever they would show. In a title (`Title`), what looks like
an address, a login, an e-mail or a key is masked too, and its own signs stay ("Copper Valley: Night / Day?"). Any
other string that could still hold an address (`/`, `\`, `@`, `?`, `=`, `&`, `%`, `#`, `host:port`, `www.`) is replaced by
`[removed]`. The stream's own strings are sent only when they look like what they are (`StreamWords`): a BCP-47 language
tag, an RFC 6381 codecs string, a MIME type, a decoder's name. Error messages are never read: only code names and class
names. Every kind of event is one entry of `DiagEvent`; `DiagnosticsPrivacyTest` puts the address, host, username,
password and query of a fake Xtream stream in all of them, in titles too, and checks that none is in the batches.

## iPhone, iPad and Mac

The internal TestFlight edition has the same switch, codes and relay as Android, and sends playback events only: the
rows marked "all" above, without a title or any other name. What differs:

- **Leaving the screen** is, on iPhone and iPad, the app going to the background and, on a Mac, all its windows hidden,
  minimised, closed or covered. Picture in picture keeps the session, but its window cannot show the red dot.
- **A player already open** when the session starts is followed at once.
- `session.start` has `app`, `versionCode`, `model` (`iPhone16,1`), `system` (iOS, iPadOS, macOS), `systemVersion` and
  `tv` (false); `memory` has `usedMb`; `network.capabilities` has `network` only (wifi, ethernet, cellular, other, none).
- `stream.open` has no `title` or `subtitle` and adds `engine`: `AVPlayer`, `AVPlayer remux` (an MKV film converted on the device) or `VLC`.
- An error is where it comes from and its number (`NSURL -1011`), in `code` and `causes`; `load.error` has `code` and
  `http`. VLC does not say why it failed (`VLC 0`), and gives no bitrate and no end of what is loaded.
- `format.chosen` has `track` and `bitrate`; `tracks` has the count of audio and subtitle tracks; `recovery.error` has
  no `retryAfterS`; a channel has `live.decision` and no `recovery.*` event; `stats` has no `receivedBps`, `loading`, `loadingMs` or `loads`; `video.firstFrame` has no field.

**No title, login or address** holds by the types: an event is made of numbers, the app's own enums, error numbers, versions and models
of a checked shape and a stream's hash, never of a free string (`DiagEvent`). `DiagnosticsPrivacyTests` makes one event of
each kind from a fake Xtream address, its login, a title and an error that holds them, and finds none of them in the batches.

## Cost (Android)

In an ordinary build nothing is made: no session, no listener on the player, no timer, nothing read at launch, and `Diag`
keeps nothing. In a build with diagnostics, off, the short list of the launch and refreshes is kept, and while the player is
open what it does (`PlaybackRecord`): one small object a second for a film that plays, neither serialized nor hashed again nor
sent (`PlaybackRecordTest` counts it).
`RecoveryDriver`, `StreamLoadErrorPolicy` and `SourceSwitching` hold `DiagnosticsSink.None`, whose `isOn` is false, so
they build no event. `PlayerDiagnosticsTest` checks that an ordinary build's player makes no collector and is not
listened to. On, each event is one small object in a synchronized queue; serialization and the network run on
`Dispatchers.IO` every 2 seconds. Frames come from Android's own `FrameMetrics` on a thread of the recorder, and are only
counted there (`FrameStats`); a second thread asks the main one for an answer ten times a second (`MainThreadWatch`);
the pictures and the titles asked of TMDb are only counted. Both threads stop with the session.

The catalogue is looked at 10 seconds after the session starts and after each refresh (`ContentReport`), on a thread of
the lowest priority that waits while the remote moves and for 15 seconds after something is played: about three events a
second, 40 titles each. It never groups the versions itself. An event over the relay's 4 KiB only says that it was too long.

A film takes about 1 MB an hour (3,600 `stats` lines of 250 bytes, the memory and the rest), browsing without a pause
about 0.6 MB. The catalogue's report takes 2.5 MiB at most, all its refreshes together: about 45,000 titles in five
minutes, so all of an ordinary playlist and a bit less than half of one of 100,000 titles (its counts, its categories and its
doubtful groups come first). A session of 8 MiB then still lasts more than five hours. Sending 100,000 titles would take
about 6 MB: a relay that keeps 16 MiB a session (`MAX_SESSION_BYTES`) and a larger `ContentReport.BUDGET`.

## The relay

`tools/diagnostics-relay/` is Ondo's relay: a small Cloudflare Worker with one Durable Object per session (SQLite
storage, part of Workers' free plan; KV's daily write limit is too low for a batch every 2 seconds). Its
[README](../tools/diagnostics-relay/README.md) says how to deploy it, set its read key, make a code with `code.sh`
and read a session with `curl`, `tail.sh` or its viewer page. A code is made with the read key, valid 10 minutes and
used once; the relay keeps only the SHA-256 of each session's token, and a token writes only its own session. The only
limits are on traffic: 20 code entries an hour in all, right or wrong, and 20 sessions an hour opened without a code by
[Report a playback problem](#report-a-playback-problem-android), marked `report` in the list of sessions. Data is deleted 24 hours after a session
started, and the list of recent sessions forgets it then too; a session holds 8 MiB at most, a request 64 KiB and
200 events.

### The relay's address

The address is not in this repository. Gradle reads it from the `ONDO_DIAGNOSTICS_RELAY` environment variable at build
time (`https://` and a host, nothing else) into `BuildConfig.DIAGNOSTICS_RELAY`. **Without the variable, the build has
no Live diagnostics in Settings**: that is the case of a local build, of CI and of the tests, which use
`https://relay.example.com`.

**Internal testers get one after each ordinary build** (a push's or Ship's). Once closed testing has taken that build, *Release Android* starts itself again, from `main`, for the same commit with diagnostics:
its version code is higher, so it takes the ordinary build's place in internal testing, and only there. Between the two,
about 6 minutes, internal testers may get the ordinary build. **While Google reviews something and holds that build back,
internal testers have the ordinary build, without diagnostics**: Google Play soon stops listing a build that only internal
testing had once another replaces it, and closed testing would never get it. *Play catch-up* sends it once the review is
over, then starts the build with diagnostics. For the same reason a run with *diagnostics*, by hand too, is refused while
an ordinary build waits.

The second run is `main`'s: its workflow, `.github/scripts`, fastlane and gems are those of `main`'s last commit. Only
`android/` is taken from the commit asked for, so that commit's Gradle files build the bundle, with its own version
name, and read the relay's address and the signing key; the Google Play key goes to `main`'s fastlane only. Before anything is
built, the run refuses, with the reason, a commit that is not on `main`'s history, one older than the newest ordinary build
internal testing received (a late run would put internal testing back), and one whose `build.gradle.kts` does not read
the relay's address or the version code.

It is not started while another run waits or runs in the release queue, and a warning on the first run says so. *Play
catch-up* (every hour) then starts it, when nothing waits for closed testing. Two tries in all per ordinary build, whatever
became of them; a green run that Google Play took nothing from is one (then by hand: from `main`, with *diagnostics* and
the full *commit*). A push's delivery replaces one that still waits, and brings its own.

By hand, for a branch's code: *GitHub → Actions → Release Android → Run workflow*, on that branch, track `internal`,
*diagnostics* ticked. Only a run with *diagnostics* takes the address, from the GitHub secret of the same name
(so its logs mask it); *diagnostics* with a tag or another track stops the run, and an ordinary build never has it. The build goes without the listing, its bundle is not kept as a public artifact, and it stays in internal testing:
the run is titled "Release Android with diagnostics", and closed testing's step, *Play catch-up* and *Promote Android*
find the run from the version code (its number is the code minus 1000) and refuse such a build, or one whose run they
cannot read (`.github/scripts/diagnostics_build.py`). An ordinary build it replaced before closed
testing had it is still looked for among the bundles Google Play holds. The Play Console has no such check: never promote this build by hand there.

On Apple devices, each push to `main` builds the internal TestFlight edition with it: `release.yml` gives the secret to
that edition's builds only, and fastlane writes it in their Info.plist, then takes it out. The code is under
`#if TESTFLIGHT_DOWNLOADS || DEBUG` and the texts are in `Diagnostics.xcstrings`, which Release builds leave out unless the
TestFlight edition asks for it; `check_app_store.py` and a look inside the built app in CI keep both out of the App Store
edition.

```sh
ONDO_DIAGNOSTICS_RELAY=https://<relay> ./gradlew :app:assembleDebug
```

It is kept out of the repository and the logs, but it is no secret from whoever has the app: it can be read in the
bundle and in the app's traffic. Give the relay an address that says nothing private.

## Code

- `android/app/src/main/kotlin/com/markedoe/ondo/diagnostics/`: `LiveDiagnostics` (the code, the switch, sessions,
  reports), `DiagnosticsSession` (queue, batches), `PlaybackRecord` (the last minutes of playback), `DiagnosticsData` (`Anonymizer`, `DiagnosticsJson`,
  `DiagnosticsSecrets`, `DiagnosticsQueue`), `RelayClient`, `DeviceFacts`, `DiagnosticsSink`; `Diag` (what
  the rest of the app calls, `EarlyEvents`, `Durations`), `UiRecorder` (frames, keys, stalls), `PageWatch`,
  `RefreshRecord`, `ImageStats`, `ContentReport` (the catalogue).
- `android/app/src/main/kotlin/com/markedoe/ondo/player/PlayerDiagnostics.kt`: the `AnalyticsListener` and the stats
  line, made by `PlayerActivity` only in a build with diagnostics; `PlaybackReport.kt`: its button; `PlaybackMatch.kt` next to it: what was said of a title against
  its stream.
- `android/app/src/main/kotlin/com/markedoe/ondo/ui/components/LiveDiagnosticsSettings.kt`: the settings and the
  indicator.
- Apple: `App/Diagnostics/` (the session, the queue, the events, the relay's client),
  `App/Player/PlayerDiagnostics.swift` (what a player tells) and `App/Features/Settings/LiveDiagnosticsView.swift` (the
  settings and the indicator).
