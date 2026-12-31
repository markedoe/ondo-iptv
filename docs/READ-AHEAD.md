# The reserve of a film (Android)

*[Version française](READ-AHEAD.fr.md)*

Some providers cut a film's connection every half minute, and take from one second to a minute to answer again. The
player's own buffer lives in the app's memory (the Java heap, 384 MB on many TV boxes for the whole app), which leaves a
4K film a few seconds. A reserve outside that memory is read ahead of it: a cut is lived through on the reserve, and the
film goes on.

For films, episodes and replays that are one file. Never for a channel (it stays at its edge) nor for an HLS playlist (its
segments are asked for one by one).

The rules are in the core (`core/playback/ReadAheadRules.kt`), the work in the app: `player/ReadAhead.kt` (the reserve and
its thread), `player/FilmConnection.kt` (the request), `player/ReserveStore.kt` (the memory and the file),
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
  then on only the player asks. Meanwhile "busy" (429, 503) waits for its `Retry-After`, a refusal is tried twice more,
  a missing file (404, 410) is not asked again.
- **A server without ranges, or another length** when asked again: the film cannot be taken up unseen. The player is told
  once the reserve is played, and does what it did before.
- **A jump** inside the reserve asks nothing, even during a cut. Outside, the request under way is ended and the new one
  leaves at once. What the film keeps behind the picture makes a step back of 10 s instant, when that fits in half of the
  reserve (it does not for the heaviest films, where the time ahead matters more).
- **A film opened again** by recovery, by Try Again or by another source starts from nothing: what was read may be what failed.
- **Behind the app** a cut is not answered until the viewer is back.

### Filled in turns

A provider that has cut a film twice limits how long a connection lasts, or how slowly it may be read. From then on the
reserve is filled as fast as it comes, the connection is closed once it is full, and the next one opens when a third is
left: a 10 Mbit/s film needs a connection every few minutes instead of every 30 seconds, and none is cut. It is done only
when the reserve then lasts a minute or more; a heavier film keeps its connection. A provider that does not cut keeps one
connection for the whole film, read at most twice as fast as the film plays once 60 s are ahead.

## Where it is kept

| | Memory (`SharedMemory`) | Disk |
|---|---|---|
| Used | from the start | for 10 minutes after a cut that a full memory hardly covered |
| Size | a quarter of what Android has available above the level where it closes apps, 384 MB at most, none under 32 MB | a tenth of the free space, 1 GB at most, none under 2 GB free |
| Limit | grows only while the device keeps a margin; halved when Android asks for memory, let go of behind the app | 4 GB written per film |

The memory is outside the app's own, so the garbage collector never sees it. 384 MB hold 50 s of a 65 Mbit/s film and more
than 3 minutes of a 15 Mbit/s one. Android 8.0 has no such memory: only the disk serves there.

The disk comes second because flash memory wears with each byte written: a two-hour film written whole is 13.5 GB at
15 Mbit/s and 58 GB at 65. A disk that is full, fails, or takes more than 1.5 s for a write is left alone, and the film
goes on from memory.

The file has no name as soon as it is open: Android frees it when the film closes or the app ends in any way, nothing else
can open it, and no backup takes the cache folder. It is a passage, not a copy of the film.

Media3's `CacheDataSource` was not used: it stores what the player reads, at the player's pace; reading ahead of it
(`CacheWriter`) is a second connection; and it keeps an index and files, which is a download.

## What it tells

[Live diagnostics](DIAGNOSTICS.md): `reserveMs` and `reserveDisk` in `stats`, `readAhead.cut` for each cut not seen, and
`readAhead.low` when less than 8 s are left, with the reason: `SLOW` (while it answers, the provider sends less than the
film needs: no reserve lasts) or `CUTS` (it sends enough, but is away too long). The player's own report says the same.

## On Apple

Not done. The equivalent for a file AVFoundation plays would be an `AVAssetResourceLoaderDelegate` that answers from such a
reserve; for the MKV remux of the iPhone and the iPad, the same reserve under its reader.
