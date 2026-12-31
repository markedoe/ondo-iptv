# Live diagnostics

*[Version française](DIAGNOSTICS.fr.md)*

When playback fails on one TV and nowhere else (the player buffers or reconnects in a loop), the problem report is
not enough: it shows the end, not the loop. Live diagnostics sends what the player does, as it does it, to Ondo's
diagnostics relay, where a developer watches it live, with the app's speed, its pages and what it made of the catalogue. **Only two kinds of build have it**: an Android build made
on purpose for internal testing, and Apple's internal TestFlight edition. Every other build is made without it: no
setting, no code screen, no address. The rest of this page describes the Android app.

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

A session that ends while the player is open lets the player go at once (its listener removed); a new session is
taken by the next player opened.

The app asks the relay with its own client: no redirect is followed (the token goes to the relay and nowhere else; a
30x is "unreachable"), and its User-Agent is `Ondo/<version> diagnostics`, never the player's.

## What is sent

Batches of at most 200 events (48 KiB), every 2 seconds, off the main thread, to `POST /v1/<session>/events` with the
session's token in `X-Ondo-Diag-Token`. Events wait in a queue of 5,000; past it the oldest go, and the next batch says how many
(`queue.dropped`). A batch the relay could not take (network down, a 429 without the relay's reason) goes back in
the queue and is sent again. A batch it refuses as too large (413) or malformed (400) is dropped, counted, said in a
later batch (`batch.rejected`), and the session goes on.

Each event is `{"t": <ms since the session started>, "type": …, …fields}`; the relay adds `seq` and `rx` (the time it
received it). The launch and the refreshes happen before the code is typed: a build with diagnostics keeps the first 30
events of its launch and the last 60 others (`startup`, `refresh.*`, `rows.built`, the slow reads) in memory, never on the
disk, and a session begins with them, their `t` below zero.

| Event | Fields |
|---|---|
| `session.start` | `app`, `versionCode`, `model` (manufacturer and model), `android`, `sdk`, `tv`, `network` (wifi, ethernet, cellular, vpn, other, none), `maxHeapMb` |
| `memory` (every 10 s) | `javaUsedMb`, `javaMaxMb`, `nativeUsedMb`, `nativeHeapMb`; since the app started, `gcCount`, `gcMs`, `gcBlockingCount`, `gcBlockingMs` (garbage collections, and those the app waited for) |
| `memory.trim`, `thermal` | Android asks for memory: `level`; the device's heat: `status` (0 none to 6 shutdown, Android 10 and later) |
| `network.available`, `network.lost`, `network.capabilities` | `type`, `validated`, `downKbps` |
| `player.created` | a new player (each title, each rebuild) |
| `stream.open` | `content` (live, replay, episode, vod), `title`, `subtitle`, `item` (hash of the item's internal key), `stream` (below), `address` / `addresses` (which of the title's addresses), `positionMs` |
| `player.state` | `from`, `state` (IDLE, BUFFERING, READY, ENDED): every change |
| `buffering.start`, `buffering.end` | `positionMs`; `durationMs`, `to` |
| `player.playWhenReady`, `player.isPlaying`, `player.suppression` | `value`, `reason` |
| `player.discontinuity` | `reason`, `fromMs`, `toMs` |
| `format.video`, `format.audio` | `mime`, `container`, `codecs`, `bitrate`, `peakBitrate`, `width`, `height`, `fps`, `channels`, `sampleRate`, `language` |
| `format.chosen` | the same, with `track` and `reason`: the bitrate and resolution the player chose to load |
| `tracks` | `groups`: each group's `type`, `count` and selected format |
| `decoder.video`, `decoder.audio` | `name`, `initMs` |
| `video.firstFrame`, `video.size`, `video.droppedFrames`, `audio.underrun` | `after` (open, zap, next) and `sinceAskedMs` (from the key pressed), `sinceOpenMs`; `width`, `height`; `count`, `elapsedMs`; `bufferMs`, `sinceFeedMs` |
| `stats` (each second while playing or buffering, not paused) | `state`, `playWhenReady`, `positionMs`, `bufferedMs`, `aheadMs`, `receivedBps` (the bytes really received since the last line), `bandwidthBps` (Media3's estimate, only once it rests on data: it is made when a transfer ends, and a film or a channel is one transfer), `loading`, `loadingMs` and `loads` (the time spent loading since the last line, and how many times it started) |
| `player.error` | `code` (`PlaybackException` code name), `causes` (class names of the cause chain), `http`, `positionMs` |
| `load.error` | `stream`, `dataType`, `track`, `loadMs`, `bytes`, `canceled`, `code`, `causes`, `http` |
| `policy.retry` | `StreamLoadErrorPolicy`'s answer: `refused`, `retry`, `delayMs`, `errorCount`, `dataType`, `http`, `cause` |
| `recovery.error` | `RecoveryDriver` hears an error: `fault`, `retryAfterS`, `phase` |
| `recovery.decision` | every decision: `action` (REPREPARE, RECONNECT, REBUILD, WAIT_FOR_NETWORK, GIVE_UP, FINISHED), `fault`, `attempt`, `of`, `afterS`, `phase`, `resumeMs` |
| `recovery.retry`, `recovery.step` | a retry and its `delayMs`; the step taken once the wait is over |
| `watchdog` | the samples saw a stall: `action`, `fault` (NOT_STARTED, STALLED), `positionMs`, `receivedBytes` |
| `source.prompt`, `source.accept`, `source.keepTrying`, `source.switch` | the source questions and changes, by kind (SAME_VERSION, QUALITY, LANGUAGE, original), `reason`, `positionMs` |
| `live.decision` | what a channel that stopped does (`LiveRecovery`): `cause` (ended, failed, behindWindow, tooLong), `step` (Reconnect, BackToLiveEdge, NextAddress, Error), `afterMs`, `count`, `of`, `played` |
| `player.seek` | `ms` until the player is ready again, `toMs` |
| `startup` | a moment of the launch: `mark` (ready, home kept shown, first screen, catalogue read, home rows, home whole…), `sinceStartMs` (since the process started), `tookMs` |
| `refresh.start`, `refresh.end` | `refresh` (catalogue: the saved one read; playlist; guide), `trigger` (launch, playlistChanged, viewer, stale, missing, add, sync, afterPlayback, catalogue), `playing`, `scrolling`; `result` (ok, kept, none, failed, canceled, heldForPlayback), `totalMs`, each step (`readMs`, `loadMs`: download and reading, `namesMs`, `indexMs`, `saveMs`), `downloadMs`, `requests`, `bytes`, `channels`, `movies`, `series`, `categories`, `programs`, `cause`, `http` |
| `rows.built` (50 ms or more) | `rows` (home, movies, series; filmGroups, filmGroupsKept, seriesGroups: the versions grouped), `ms`, `scrolling` |
| `metadata`, `images` (every 10 s when any) | titles asked of TMDb: `count`, `p50Ms`, `p95Ms`, `maxMs`, `failed`; pictures: `memory`, `disk`, `network`, `failed`, `canceled`, and the same times for those not in memory |
| `sync` | a session with another device: `role`, `regular`, `probe`, `bytes`, `worked`, `exchangedMs`, `totalMs`, `playing` |
| `db.slow` (100 ms or more) | `query` (the function's name, or the document's kind), `action`, `ms`, `bytes`, `main` (on the main thread) |
| `frames`, `keys` (every 5 s while something moves, for one screen) | `screen` (the page's kind, Player); `count`, `p50Ms`, `p95Ms`, `maxMs`, `slow` (over two refreshes of the screen), `frozen` (over 700 ms), `uiP95Ms`, `uiMaxMs` (the main thread's part), `lost`; `vertical`, `horizontal`, `other` keys, the time from the key to the frame that shows it (`measured`, `p50Ms`, `p95Ms`, `maxMs`), `withoutFrame` |
| `key.slow` (over 200 ms) | `screen`, `key` (up, down, left, right, ok, back, channel, other: never which letter), `ms`, `handledMs` |
| `main.stall` (over 250 ms) | `screen`, `ms`, `scrolling`, `stacks`: where the main thread was, one or two times (class and method names, line numbers) |
| `page.open`, `page.state`, `page.close`, `page.stuck` | `page` (its kind), `title` (a film's or a series' page); `from`, `to` (OPENING, LOADING, CONTENT, EMPTY, ERROR), `afterMs`, `sinceOpenMs`; `state`, `openMs`; `page.stuck`: nothing to show 5 s after it opened |
| `rows` | Home's rows when they change: `carousel` (its count), `pending` (what is still worked out), `rows`: each one's name, whether it is shown, empty or hidden, and its count |
| `focus` | the remote's focus: `what` (lost: its item left the page; placed: put on the page's first item; nowhere: the page took none for 5 s), `screen` |
| `search` | `query`, `filtered`, `ms`, `movies`, `series`, `channels` (how many found), `first` (three titles) |
| `content.summary` | per `kind` (movies, series, channels): `playlist`, `count`, `categories`, `emptyCategories`, `hiddenCategories`, `withoutCategory`, `withoutPicture`, `withoutYear`, `withoutTmdbId` (none from the provider), `tmdbKept` (found on TMDb by the app) |
| `content.labels` | what the names say: `found` (how many titles have each label: UHD, HDR, MULTI, VOSTFR…), `without` (how many have none for the quality, range, language, subtitles), `soundInName` (names that tell their sound, which the app does not read) |
| `content.categories` | `from`, `items`: each category's name, the tag read from it, its count, whether it is hidden |
| `content.groups` | the versions grouped: `titles`, `groups`, `sizes` (how many groups of each size), `suspects`, `apart` |
| `content.suspects` | groups that look wrong: why (many: over 12 versions; years: more than a year apart; ids: different films on TMDb; episode: an episode among the films), the size, then for each of 8 versions its name, year, TMDb id and category's place in `content.categories` |
| `content.apart` | two groups of one title that may be one: why (undated, sameYear), then the first version of each, as above |
| `content.titles` | as many titles as fit, those of several versions first: the name the app shows (empty when it is the provider's), then for each version its name, its labels and its category's place; at the end, `several`, `sent`, `of` |
| `playback.match` (10 s into each stream) | what the app said: `title`, `subtitle`, `name`, `category`, `versions`, `chip`, `playsFirst` and `firstWhy` (whether it is the version offered first, and why), `shown` (the badges) and `shownFrom` (MEASURED, PROVIDER, NAME), `labels`, `switched`; what the stream holds: `found` (size, range, codec, sound), `audio` and `text` (12 tracks at most: language, codec, channels, selected / unsupported / default / forced, name), `tracksWhy` (stream, remembered, setting, viewer); `mismatch`: quality, qualityShown, qualityUnsaid, range, rangeShown, rangeUnsaid, codec, sound, atmos, language, languageUnknown, multi, subtitles |
| `queue.dropped` | `events` lost because the queue was full |
| `batch.rejected` | `events` dropped because the relay refused their request, `reason` (tooLarge, bad) |

A **stream** is `{"id": …, "scheme": …, "ext": …}`: `id` is the first 12 hex digits of SHA-256 over this
session's random salt, kept in memory only, and the address (the same stream keeps its id within a session, never
across sessions; nobody without the salt can test an address against it), `scheme` is `http`, `https`, `rtmp`…, `ext` is a known extension only (`m3u8`, `ts`, `mkv`, `mp4`…).

### Never sent

The addresses of streams and playlists, the host, the login, the password, the query string, any path, e-mail addresses,
API keys. Titles, categories, playlists' names, searches and what is watched **are** sent, and the screen says so. It is
checked last, before a batch leaves (`DiagnosticsJson`): the hosts, logins, query values and path parts of what played,
of every playlist and of the keys saved in the app, the domains above each host and the catalogue's stream hosts are masked wherever they would show. In a title (`Title`), what looks
like an address, a login, an e-mail or a key is masked too, and its own signs stay ("Copper Valley: Night / Day?"). Any
other string that could still hold an address (`/`, `\`, `@`, `?`, `=`, `&`, `%`, `#`, `host:port`, `www.`) is replaced by
`[removed]`. The stream's own strings are sent only when they look like what they are (`StreamWords`): a BCP-47 language
tag, an RFC 6381 codecs string, a MIME type, a decoder's name. Error messages are never read: only code names and class
names. Every kind of event is one entry of `DiagEvent`; `DiagnosticsPrivacyTest` puts the address, host, username,
password and query of a fake Xtream stream in all of them, in titles too, and checks that none is in the batches.

## Cost

Off (the default), nothing is made: no session, no listener on the player, no timer, nothing read at launch. In an
ordinary build `Diag` keeps nothing either; in a build with diagnostics only the short list of its launch and refreshes is.
`RecoveryDriver`, `StreamLoadErrorPolicy` and `SourceSwitching` hold `DiagnosticsSink.None`, whose `isOn` is false, so
they build no event. `PlayerDiagnosticsTest` checks that a player opened with it off makes no collector and is not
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
used once; the relay keeps only the SHA-256 of each session's token, and a token writes only its own session. The one
limit on codes is on traffic: 20 entries an hour in all, right or wrong. Data is deleted 24 hours after a session
started, and the list of recent sessions forgets it then too; a session holds 8 MiB at most, a request 64 KiB and
200 events.

### The relay's address

The address is not in this repository. Gradle reads it from the `ONDO_DIAGNOSTICS_RELAY` environment variable at build
time (`https://` and a host, nothing else) into `BuildConfig.DIAGNOSTICS_RELAY`. **Without the variable, the build has
no Live diagnostics in Settings**: that is the case of a local build, of CI and of the tests, which use
`https://relay.example.com`.

To get a build with it on the internal testers' devices: *GitHub → Actions → Release Android → Run workflow*, on a
branch, track `internal`, *diagnostics* ticked. Only that run takes the address, from the GitHub secret of the same name
(so its logs mask it); *diagnostics* with a tag or another track stops the run, and a push's or a tag's build never has
it. The build goes without the listing, its bundle is not kept as a public artifact, and it stays in internal testing:
the run is titled "Release Android with diagnostics", and closed testing's step, *Play catch-up* and *Promote Android*
find the run from the version code (its number is the code minus 1000) and refuse such a build, or one whose run they
cannot read (`.github/scripts/diagnostics_build.py`). The next ordinary build replaces it in internal testing and goes to
closed testing as usual. The Play Console has no such check: never promote this build by hand there.

```sh
ONDO_DIAGNOSTICS_RELAY=https://<relay> ./gradlew :app:assembleDebug
```

It is kept out of the repository and the logs, but it is no secret from whoever has the app: it can be read in the
bundle and in the app's traffic. Give the relay an address that says nothing private.

## Code

- `android/app/src/main/kotlin/com/markedoe/ondo/diagnostics/`: `LiveDiagnostics` (the code, the switch, sessions),
  `DiagnosticsSession` (queue, batches), `DiagnosticsData` (`Anonymizer`, `DiagnosticsJson`,
  `DiagnosticsSecrets`, `DiagnosticsQueue`), `RelayClient`, `DeviceFacts`, `DiagnosticsSink`; `Diag` (what
  the rest of the app calls, `EarlyEvents`, `Durations`), `UiRecorder` (frames, keys, stalls), `PageWatch`,
  `RefreshRecord`, `ImageStats`, `ContentReport` (the catalogue).
- `android/app/src/main/kotlin/com/markedoe/ondo/player/PlayerDiagnostics.kt`: the `AnalyticsListener` and the stats
  line, made by `PlayerActivity` only while a session runs; `PlaybackMatch.kt` next to it: what was said of a title against
  its stream.
- `android/app/src/main/kotlin/com/markedoe/ondo/ui/components/LiveDiagnosticsSettings.kt`: the settings and the
  indicator.
