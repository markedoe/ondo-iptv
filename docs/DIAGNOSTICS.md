# Live diagnostics

*[Version française](DIAGNOSTICS.fr.md)*

When playback fails on one TV and nowhere else (the player buffers or reconnects in a loop), the problem report is
not enough: it shows the end, not the loop. Live diagnostics sends what the player does, as it does it, to Ondo's
diagnostics relay, where a developer watches it live. **Only two kinds of build have it**: an Android build made
on purpose for internal testing, and Apple's internal TestFlight edition. Every other build is made without it: no
setting, no code screen, no address. External TestFlight groups receive the App Store edition, so they do not have it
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
received it).

| Event | Fields |
|---|---|
| `session.start` | `app`, `versionCode`, `model` (manufacturer and model), `android`, `sdk`, `tv`, `network` (wifi, ethernet, cellular, vpn, other, none), `maxHeapMb` |
| `memory` (every 10 s) | `javaUsedMb`, `javaMaxMb`, `nativeUsedMb`, `nativeHeapMb` |
| `network.available`, `network.lost`, `network.capabilities` | `network` (as in `session.start`), `validated`, `downKbps` |
| `player.created` | a new player (each title, each rebuild) |
| `stream.open` | `content` (live, replay, episode, vod), `item` (hash of the item's internal key), `stream` (below), `address` / `addresses` (which of the title's addresses), `positionMs` |
| `player.state` | `from`, `state` (IDLE, BUFFERING, READY, ENDED): every change |
| `buffering.start`, `buffering.end` | `positionMs`; `durationMs`, `to` |
| `loading.start`, `loading.end` | `durationMs` (Media3's `isLoading`) |
| `player.playWhenReady`, `player.isPlaying`, `player.suppression` | `value`, `reason` |
| `player.discontinuity` | `reason`, `fromMs`, `toMs` |
| `format.video`, `format.audio` | `mime`, `container`, `codecs`, `bitrate`, `peakBitrate`, `width`, `height`, `fps`, `channels`, `sampleRate`, `language` |
| `format.chosen` | the same, with `track` and `reason`: the bitrate and resolution the player chose to load |
| `tracks` | `groups`: each group's `type`, `count` and selected format |
| `decoder.video`, `decoder.audio` | `name`, `initMs` |
| `video.firstFrame`, `video.size`, `video.droppedFrames`, `audio.underrun` | `width`, `height`; `count`, `elapsedMs`; `bufferMs`, `sinceFeedMs` |
| `stats` (each second while playing or buffering, not paused) | `state`, `playWhenReady`, `positionMs`, `bufferedMs`, `aheadMs`, `bandwidthBps`, `loading` |
| `player.error` | `code` (`PlaybackException` code name), `causes` (class names of the cause chain), `http`, `positionMs` |
| `load.error` | `stream`, `dataType`, `track`, `loadMs`, `bytes`, `canceled`, `code`, `causes`, `http` |
| `policy.retry` | `StreamLoadErrorPolicy`'s answer: `refused`, `retry`, `delayMs`, `errorCount`, `dataType`, `http`, `cause` |
| `recovery.error` | `RecoveryDriver` hears an error: `fault`, `retryAfterS`, `phase` |
| `recovery.decision` | every decision: `action` (REPREPARE, RECONNECT, REBUILD, WAIT_FOR_NETWORK, GIVE_UP, FINISHED), `fault`, `attempt`, `of`, `afterS`, `phase`, `resumeMs` |
| `recovery.retry`, `recovery.step` | a retry and its `delayMs`; the step taken once the wait is over |
| `watchdog` | the samples saw a stall: `action`, `fault` (NOT_STARTED, STALLED), `positionMs`, `receivedBytes` |
| `source.prompt`, `source.accept`, `source.keepTrying`, `source.switch` | the source questions and changes, by kind (SAME_VERSION, QUALITY, LANGUAGE, original), `reason`, `positionMs` |
| `queue.dropped` | `events` lost because the queue was full |
| `batch.rejected` | `events` dropped because the relay refused their request, `reason` (tooLarge, bad) |

A **stream** is `{"id": …, "scheme": …, "ext": …}`: `id` is the first 12 hex digits of SHA-256 over this
session's random salt, kept in memory only, and the address (the same stream keeps its id within a session, never
across sessions; nobody without the salt can test an address against it), `scheme` is `http`, `https`, `rtmp`…, `ext` is a known extension only (`m3u8`, `ts`, `mkv`, `mp4`…).

### Never sent

The playlist's address, the host, the login, the password, the query string, any path, the titles and the
subtitles. This holds by construction and is checked twice before a batch leaves (`DiagnosticsJson`): the hosts,
user parts, query values, path parts, title and subtitle of what played are masked wherever they would show in free
text (the app's own words, its states, kinds and class names, are never masked: a title "Ready" leaves `READY` as it
is), and a string that could still hold an address (`/`, `\`, `@`, `?`, `=`, `&`, `%`, `#`, `host:port`, `www.`) is
replaced by `[removed]`. The stream's own strings are sent only when they look like what they are (`StreamWords`): a
BCP-47 language tag, an RFC 6381 codecs string, a MIME type, a decoder's name. Error messages are never read: only
code names and class names. Every kind of event is one entry of `DiagEvent`; `DiagnosticsPrivacyTest` makes each of
them from the part of the app that makes it, with the address, host, username, password, query and title of a fake
Xtream stream, and checks that none of them is in the batches.

## iPhone, iPad and Mac

The internal TestFlight edition has the same switch, codes, relay and event names as Android. What differs:

- **Leaving the screen** is, on iPhone and iPad, the app going to the background and, on a Mac, all its windows hidden,
  minimised, closed or covered. Picture in picture keeps the session, but its window cannot show the red dot.
- **A player already open** when the session starts is followed at once.
- `session.start` has `app`, `versionCode`, `model` (`iPhone16,1`), `system` (iOS, iPadOS, macOS), `systemVersion` and
  `tv` (false); `memory` has `usedMb`; `network.capabilities` has `network` only (wifi, ethernet, cellular, other, none).
- `stream.open` adds `engine`: `AVPlayer`, `AVPlayer remux` (an MKV film converted on the device) or `VLC`.
- An error is where it comes from and its number (`NSURL -1011`), in `code` and `causes`; `load.error` has `code` and
  `http`. VLC does not say why it failed (`VLC 0`), and gives no bitrate and no end of what is loaded.
- `format.chosen` has `track` and `bitrate`; `tracks` has the count of audio and subtitle tracks; `recovery.error` has
  no `retryAfterS`; `stats` has no `loading`.
- There is no `loading.*`, `player.suppression`, `format.video`, `format.audio`, `decoder.*`, `audio.underrun` or
  `policy.retry`: the system's player and VLC have no such thing to tell.

**Never sent** holds by the types: an event is made of numbers, the app's own enums, error numbers, versions and models
of a checked shape and a stream's hash, never of a free string (`DiagEvent`). `DiagnosticsPrivacyTests` makes one event of
each kind from a fake Xtream address, its login, a title and an error that holds them, and finds none of them in the batches.

## Cost

Off (the default), nothing is made: no session, no listener on the player, no timer, nothing read at launch.
`RecoveryDriver`, `StreamLoadErrorPolicy` and `SourceSwitching` hold `DiagnosticsSink.None`, whose `isOn` is false, so
they build no event. `PlayerDiagnosticsTest` checks that a player opened with it off makes no collector and is not
listened to. On, each event is one small object in a synchronized queue; serialization and the network run on
`Dispatchers.IO` every 2 seconds.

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

- `android/app/src/main/kotlin/com/markedoe/ondo/diagnostics/`: `LiveDiagnostics` (the code, the switch, sessions),
  `DiagnosticsSession` (queue, batches), `DiagnosticsData` (`Anonymizer`, `DiagnosticsJson`,
  `DiagnosticsSecrets`, `DiagnosticsQueue`), `RelayClient`, `DeviceFacts`, `DiagnosticsSink`.
- `android/app/src/main/kotlin/com/markedoe/ondo/player/PlayerDiagnostics.kt`: the `AnalyticsListener` and the stats
  line, made by `PlayerActivity` only while a session runs.
- `android/app/src/main/kotlin/com/markedoe/ondo/ui/components/LiveDiagnosticsSettings.kt`: the settings and the
  indicator.
- Apple: `App/Diagnostics/` (the session, the queue, the events, the relay's client),
  `App/Player/PlayerDiagnostics.swift` (what a player tells) and `App/Features/Settings/LiveDiagnosticsView.swift` (the
  settings and the indicator).
