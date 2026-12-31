# Playback recovery

*[Version française](PLAYBACK-RECOVERY.fr.md)*

A film or an episode that stops must start again by itself, and must never be replaced by something else without the
viewer saying yes. This page says how the players do it. It covers films and series episodes only: channels and
replays keep the reconnection they had, unchanged.

The decisions are in the cores, with the same cases on both platforms: `PlaybackRecovery`, `PlaybackAlternates` and
`SourceMemory` in IPTVCore (`Packages/IPTVCore/Sources/IPTVCore/Playback/`) and in the Kotlin core
(`android/core/src/main/kotlin/com/markedoe/ondo/core/playback/`). Both test suites replay one file,
`fixtures/playback-recovery/ladder.json`. The apps only carry the decisions out: `RecoveryDriver` and
`SourceSwitching` on Android (`android/app/src/main/kotlin/com/markedoe/ondo/player/`), `PlayerController+Recovery`
and `SourceSwitching` on Apple (`App/Player/`).

## What is noticed

- **An error** of the player: the connection, a timeout, an answer of the server (403, 404, 429, 5xx…), the decoder.
- **A film that never starts**: nothing played 25 seconds after it was opened (30 when it resumes far into the file).
- **A film that stops without an error**: the picture has not moved for 12 seconds and nothing has arrived from the
  network either, or the picture has not moved for 30 seconds whatever arrives. A pause, a seek and the time the
  device slept are not a stall.
- **A player stuck with its buffer full** (Android, `StuckPlayer`): meant to play, 12 seconds or more loaded ahead (or 2
  once it stopped loading a film), and for 8 seconds neither the position nor the decoder moved. ExoPlayer waits like that
  for good, without an error, when one of its parts never becomes ready. A slow start, a pause, a seek and a decoder
  still on its way to the picture are none of this. The same rule watches channels and replays.
- **A film that drips**: once started, the picture stood still 40 seconds in all within the last 90, in short stops
  (it plays a moment, then waits again while the data trickles in). Each stop alone is shorter than the bounds above.
  The first time the same source is opened again; the next time the viewer is asked: about another source or, when there is none to offer,
  "This source is too slow: the video keeps stopping." with **Try Again** (the source opens again where the film is)
  and **Keep trying**. After Keep trying the source plays on as it is, slow but watchable, until Try Again, another
  source or a seek outside what was loaded (the same after Keep trying to the question about another source); once the picture has waited 2 seconds, a small line says
  "Slow source: waiting for the video…". Without an answer, a minute of good playback closes the question and the source is watched again. A drip
  never leads to the error: only stops past the bounds above and errors do.
- **An end far from the end**: the server closed the connection and the player took it for the end of the file. More
  than 30 seconds (or 2 % of the length) before the end is a fault, and the film is not marked as watched. A stream
  of unknown length ends when it ends.
- **The network** going away and coming back.

## What is tried, on the same source

Each fault takes the next step of a short ladder, shown as "Reconnecting… 2/4" in a small line that takes no focus
and blocks nothing:

1. Three times, the connection is closed, then opened again after a wait that doubles each time (1 s, 2 s, 4 s…
   30 s at most), with a random part so that many players do not come back together.
2. The fourth time the player itself is rebuilt before the source opens again.
3. After that the error shows, with Retry, which starts the ladder again. The connection is closed behind it.

A player stuck with its buffer full has its own steps, counted apart, each after 5 more seconds stuck: a seek of half a second in what is
loaded, then a new player (decoders and audio output new too), then the error with the other sources. When a picture shows
and the counts say that no sound came out even after these two steps, the picture plays without the sound and a line says
so: never before, an audio output may only be slow to open. The new player keeps the speed and the downloaded subtitle. The Audio panel or the next opening
tries the sound again.

Nothing is tried while the app is not on screen: a wait is cut, the network coming back is only noted, and what was
waiting is done when the app is back.

A decoder error has its own two steps: the source is prepared again at once, then the player is rebuilt.

Rules that hold at every step:

- **Never from the beginning**: the film opens again two seconds before the last place that played.
- **Never two connections**: the old one is closed before the new one opens. Many providers allow one connection per
  account, and a second one is refused or cuts the first.
- **The provider's word is kept**: a "busy" answer (429, 503) waits the time its `Retry-After` asks for (two minutes
  at most) and says so ("The provider is busy. Trying again in 12 s"). A refusal (401, 403) is tried twice only,
  three seconds apart; a missing file (404, 410) is not tried again: the error shows with the other sources. An answer that cannot be read as a film is opened again twice first: a busy provider often answers a page or nothing where the film should be.
- **Without a network nothing is tried and no step is spent**: "Waiting for the network…", then the film goes on
  when the network is back, from the error screen too. The wait has an end: after a minute if the device has a
  working network all the same, after three minutes otherwise; the steps then go on to the question and the error,
  and the network said back later still tries the error again once.
- **A minute of good playback** makes the ladder whole again. No more than 12 steps in five minutes, whatever
  happens. Three faults within ten minutes still ask about another source (below), good minutes between them or not; a good minute after
  that question closes it, and the next fault asks again.
- **A pause stays a pause**: the film opened again, in a new player too, stays paused when the viewer or the sleep
  timer paused it. Try Again and a change of source play it.
- **Never only the spinner**: the picture does not stand still for more than 30 seconds without a question, a line
  saying what happens or the error on screen, whether the title has other sources or not.

## Another source: asked, shown, undone

A title often has several sources: the other streams of its chip, its other qualities, its other languages
([VERSIONS.md](VERSIONS.md)); for an episode, the same season and episode number in the series' other versions.

- **Asked.** The player never changes source by itself. After the second fault in a row, the third within ten minutes, or as soon as an answer of the server puts the source in question, it asks, over the video,
  which keeps being tried: "This source isn't responding. Switch to HD · French?" with **Switch** and **Keep
  trying**. It shows as soon as it is due. On a TV the controls and their panels close for it and do not open over it until it is answered, and Up next waits behind it; Play/Pause, rewind and forward do nothing under it, but for Play on a film already paused; on a phone it shows over the controls, which stay, above the time bar and its buttons, and not while the screen is locked: it shows once unlocked. About a source too slow it says "This source is too slow. Switch to HD · English?". The other sources take a moment to be looked up: if the source plays well again meanwhile, or the sleep timer's time is up, nothing is asked. The sleep timer, when its time is up, pauses the film and closes the question, which may come back once the film plays again. On a TV, Keep trying has the focus (OK pressed on a frozen picture changes nothing) and Back keeps trying. A source refused is not asked about again for this
  title. Another language is said in the question ("HD · English (another language)") and comes after the same
  language. When every try failed, the error lists up to three other sources under Retry.
- **Shown.** A change is said for eight seconds: "Switched: Full HD · French → HD · French". The title block then
  carries the source playing.
- **Undone.** "Back to the previous version" is in that notice and stays in the player's menu until the title is
  closed. It plays the previous source where the film is now.
- **Nothing kept.** A change lasts for this playback. The version chosen for the title, the one its page opens and
  its progress are not touched.
- **Recorded.** Each change (time, from, to, why) is in the player's information panel and in the problem report,
  without any address.

A source that failed every try is remembered for 30 minutes, per playlist, on the device only (never synced). It
only changes the order of the offers: a source that failed is offered last. Nothing is held against a source while the
device is offline. Once it plays a minute in a row again
(not its first picture: a source that stutters and comes back for a moment stays marked), it is forgotten and offered
in its own place.

## Refreshes wait for playback

While a player is open (film, episode, channel or replay; paused, in picture in picture, heard in the background or
side by side included), no playlist, catalogue, guide or metadata refresh runs, whoever asks for it: it would share
the provider's connection, the network, the processor and the memory with the stream. A refresh already running when
playback starts is stopped, and the catalogue and guide on screen and on disk stay whole. What was held or stopped
runs once, 30 seconds after playback ends; going to another title, episode or channel does not start it. Playback
holds for as long as it lasts: a channel left on all day keeps its catalogue until it is closed. A session that failed
(its error on screen), or one paused for more than 30 minutes without interruption, no longer counts as playback: what
waited then runs, and stops again when playback resumes. Held or stopped for more than 24 hours, it runs as soon as
playback ends instead of 30 seconds after. Progress and history are still saved. What is missing and needed at once is
still fetched: a series' episodes, the current programme of the channel being watched. A refresh asked for meanwhile
says that it waits. Adding a playlist, or changing its address, is not a refresh: it is checked with the provider and
loaded at once, and only its guide waits for playback to end. A refresh that brings the same playlist saves, rebuilds
and redraws nothing: only the date of the last update moves.

On Android, the work over a whole catalogue (its versions grouped, the rows of Home and of the tabs worked out) and
the guide's index wait the same way, and the current programme of a channel comes from the guide kept on the device,
read once a while after its picture when Ondo opened on that channel. The same playlist downloaded again changes
nothing: the titles that did not change are kept as they are, in memory and on disk, and nothing made from them is
made again.

The Xtream catalogue is asked for two lists at a time instead of all six together.

## Open items

- Apple: AVFoundation does not give the answer's `Retry-After`, so a busy provider is waited for with the ordinary
  delays. Its status codes are read from the error log when it has them.
- Apple: the second engine (VLC) takes the user agent and the referrer only; other playlist headers are not sent
  with it.
- Apple: for films and episodes the user agent now goes through the public `AVURLAssetHTTPUserAgentKey`. Other
  playlist headers, and every header of a channel, still go through the `"AVURLAssetHTTPHeaderFieldsKey"` option,
  which AVFoundation does not document. Its use was not widened; replacing it (a resource loader) is to be decided.
- Channels: nothing here applies. A stalled channel, another version of a channel and the same channel in another
  playlist are not handled. On Apple, a channel that the provider closes, that stalls or that fails after opening is
  reconnected by itself at most 5 times in a row, at once the first time, then after 1, 2, 4 and 8 s (with the jitter),
  then shows the error with Retry (`LiveReconnects`); the count is forgotten after a minute of pictures moving in a
  row, not when the stream opens. Android follows the same rule, counts and waits (`LiveReconnects` too) for a channel
  its server closes and for one that fails after it played; one that never opened shows the error at once, a stall
  waits for the player's own time limits, and the channel's other addresses are tried before the error: an address closed twice
  gives way to the next, which has its own two closes and its own reconnections. The waits follow the channel, not the
  address: only the first opening after a minute of pictures is at once, each later one waits longer (8 s at
  most), a change of address included, and there are 10 at most in all, changes counted. Once a channel has stopped, a minute
  without a moving picture ends it all on the error. Zapping and Retry never wait. Over AirPlay or in picture in picture the player stays open, paused, during the
  wait, so that neither ends.
- On Android, a channel whose address redirects is reloaded where it was led to, as Media3 does; when that place refuses
  (HTTP 4xx), the same request asks the channel's own address again and goes on from there (`RedirectedPlaylists`): no
  cut, and no reconnection counted. On Apple, AVFoundation reloads the playlist itself and does not say from which address: a
  refusal ends in the reconnections above.
- On Android, a channel or a replay stuck with its buffer full takes the same steps (a small seek, a new player), then the
  channel's next address, then the error; they start again after a minute of pictures.
- On Apple, a live channel that stands still for 12 s counts as one its provider closed.
- On Apple, a channel or a replay whose player holds enough to play (AVPlayer says so, 2 seconds or more ahead) and stands
  still for 8 seconds takes the same steps: a small seek, 5 seconds later a new player, 5 seconds later the next address,
  else the error with Try Again. A replay VLC plays, which does not say what it holds, gets a new player after 30
  seconds, then the next address or the error after 30 more. Films and episodes are watched by the stall rule above. With
  automatic reconnection off, the small seek is followed by the error.
