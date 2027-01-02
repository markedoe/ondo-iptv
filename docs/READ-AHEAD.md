# The reserve of a film (Android)

*[Version française](READ-AHEAD.fr.md)*

Some providers cut a film's connection every half minute, and take from one second to a minute to answer again. The
player's own buffer lives in the app's memory (the Java heap, 384 MB on many TV boxes for the whole app), which leaves a
4K film a few seconds. A reserve outside that memory is read ahead of it: a cut is lived through on the reserve, and the
film goes on.

For films, episodes and replays that are one file. Never for a channel (it stays at its edge) nor for an HLS playlist (its
segments are asked for one by one).

The rules are in the core (`core/playback/ReadAheadRules.kt`), the work in the app: `player/ReadAhead.kt` (the reserve and
its thread), `player/FilmConnection.kt` (the request), `player/ReserveStore.kt` (the memory), `player/ExternalReserve.kt` (the card),
`player/ReadAheadWatch.kt` (what it tells).

## How it works

- **One connection, one thread.** The thread asks for the film and fills the reserve; the player reads from the reserve and
  never from the network. One request at a time in the whole app, whatever screen asks: the one in the way is ended, then
  the next one leaves. The request is the one Media3 makes (same network stack, same headers, same redirects).
- **Nothing is added to the start.** The first bytes go to the player as they arrive.
- **A cut** is answered by the same film asked from the byte reached (`Range`), after 0.5 s, then 1, 2, 4… 15 s. A server
  that sends nothing for 10 s in the middle of a film is treated as a cut.
- **A real failure is kept, not hidden.** Once the reserve is played, the player gets the server's very answer or the cut,
  with its own buffer still ahead of the picture, and [recovery](PLAYBACK-RECOVERY.md) goes on as without a reserve: from
  then on only the player asks. Meanwhile "busy" (429, 503) waits for its `Retry-After`; a refusal (401, 403) is
  tried twice more, then every 20 to 30 s, and once when little is left; a missing file (404, 410) is not asked again, nor a
  server whose last 8 connections brought next to nothing. Whatever goes wrong in the thread (a header the system refuses,
  no memory left) is such a failure too, never the end of the app.
- **An answer is checked**: one that gives a part of the film is followed by a request for the next, one that starts
  earlier than asked is passed over up to there, a packed one is unpacked.
- **A server without ranges, or another length** when asked again, after a cut or a connection closed on purpose: the film
  cannot be taken up unseen. The player is told
  once the reserve is played, and does what it did before.
- **A jump** inside the reserve asks nothing, even during a cut. Outside, the request under way is ended and the new one
  leaves at once. The film keeps up to a minute behind the picture, in half of the reserve at most (a quarter of the memory once the card serves), so that a few steps back
  of 10 s in a row are instant; a little only when not even one step fits there (the heaviest films, where the time ahead
  matters more).
- **A film opened again** by recovery, by Try Again or by another source starts from nothing: what was read may be what
  failed. A stuck player's successor keeps the reserve: the film's first bytes and its index are kept aside for it, so that
  it opens the film without asking anything. So does the same player preparing again after a decoder's error; the new player
  tried next starts from nothing, as the bytes may be what the decoder cannot read.
- **Behind the app, and after 30 minutes of pause**, the connection is closed and all of the memory given back. Behind the
  app nothing is asked, for the player either, until the viewer is back; the film then goes on from where it was.
- **On a network that counts what it carries** (a phone's plan), no more than 60 s are read ahead.
- **The player's rules see what they should**: a freeze is judged by the bytes the player took, a silent provider by those
  that came.

### Filled in turns

A provider that has cut a film twice limits how long a connection lasts, or how slowly it may be read. From then on the
reserve is filled as fast as it comes, the connection is closed once it is full, and the next one opens when a third is
left: a 10 Mbit/s film needs a connection every few minutes instead of every 30 seconds, and none is cut. It is done only
when the reserve then lasts a minute or more; a heavier film keeps its connection. A provider that does not cut keeps one
connection for the whole film, read at most twice as fast as the film plays once 60 s are ahead.

## Where it is kept

In memory outside the app's own (`SharedMemory`), which the garbage collector never sees: a quarter of what Android has
available above the level where it closes apps, 384 MB at most, none under 32 MB. That is 50 s of a 65 Mbit/s film and more
than 3 minutes of a 15 Mbit/s one. Without such memory (Android 8.0, or a device short of it), three pieces of 2 MB of the
app's own carry the film as it comes.

Android 14 to 17 no longer tell an app on screen that memory is short, so the thread looks every second, whoever took
it: under one and a half times that level nothing more is taken, and half goes back if it lasts 10 s; at that level half goes
back at once, then at most every 5 s. A minute after the shortage, and at the next film, the device is measured again. The
first measure comes after the film's first bytes, never before.

Unless the viewer turned on what follows, nothing is written to disk. Media3's `CacheDataSource` was not used: it stores what the player reads, at the player's pace;
reading ahead of it (`CacheWriter`) is a second connection; and it keeps an index and files, which is a download.

### On external storage, if the viewer asks for it

Settings → Player → **Film reserve on external storage**, off at first and turned on only through a warning: each film is
written to a microSD card or a USB drive ("the card" below) while it plays, and flash memory wears out with writing. The setting belongs to the device: sync carries
no setting, and Ondo's data is left out of Android's backups and transfers.

- **Where**: the app's cache folder of a storage Android calls mounted, removable and *not* emulated. Never the device's own
  storage, nor a card set up as a part of it. Android has no public way to tell a microSD card from a USB drive: a drive it
  offers to apps in the same way serves too. Settings and the warning show which one will be used, by the name Android gives
  it, and its free space: the first one with room, in Android's order. That one is remembered, and no other is ever written to
  in its place: if it is gone, the film plays from the memory alone, and Settings says so. Without any, the setting cannot be
  turned on. While it is off, nothing is made on any of them, Settings open or not.
- **How much**: a quarter of what is free, 2 GB at most, nothing under 2 GB free. That is 11 minutes of a 25 Mbit/s film.
- **When**: once the memory is full, from the first film on. The pieces next to play stay in memory; those further ahead go to
  the card, one after the other in one file whose places serve again in turn, so a card is written in order and never left
  with a hole (FAT32 and exFAT would fill it with zeros). They come back to memory before the player gets there. This needs
  32 MB of reserve in memory, and at least 4 s to play ahead of the card's pieces, the player's own buffer included: a card that
  stops answering must be seen before they are played.
- **Only for a server that gives a film from the middle**: it said so (`Accept-Ranges: bytes`, `Content-Range`) or did. What a
  lost card held could not be asked again otherwise, and the film would end where it plays on without a card.
- **Nobody waits for the card.** It has a thread of its own. After a jump to a piece that is on the card, the provider is asked
  instead after half a second. A card that takes over a piece half of the time left to play before its own (1 to 5 s, 2 s at least just after a jump), that does not bring one back before the player's own
  buffer runs low, that fails, fills up, or gives back something else than what was written (each piece has a checksum) is left for the rest
  of the film; what it held is asked of the provider again, while the memory plays; the few
  pieces already read past it are kept when they are at least as many. One that failed is not tried again
  until the player is closed.
- **A card taken out**: at Android's announcement the file is closed at once (Android ends apps that keep one open) and the
  film goes on.
- **Erased** when the film closes, when the setting is turned off during it, behind the app and after 30 minutes of pause. The file keeps its name while it is open: a
  card's file system does not give back the room of a nameless one after a power cut. What an app stopped short left behind
  is erased the next time the card is used, or when Settings is opened.

## What it tells

[Live diagnostics](DIAGNOSTICS.md): `reserveMs`, `reserveMb` and the card's fields in `stats`, `readAhead.cut` for each cut
not seen, and `readAhead.low` when less than 8 s are left, with the reason: `SLOW` (while it answers, the provider sends
less than the film needs: no reserve lasts) or `CUTS` (it sends enough, but is away too long). After a start or a jump,
which empty the reserve by nature, it is said only once the reserve was filled again or 20 s have passed; and `CUTS` only
with a cut, or time without a connection, since then and in the last minute. The player's own report says the same, and when
the card starts to be used or is left. Neither ever holds the card's name, identifier or path.

## On Apple

Not done. The equivalent for a file AVFoundation plays would be an `AVAssetResourceLoaderDelegate` that answers from such a
reserve; for the MKV remux of the iPhone and the iPad, the same reserve under its reader.
