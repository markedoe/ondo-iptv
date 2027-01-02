# Features

*[Version française](FEATURES.fr.md)*

Everything Ondo does, platform by platform, in detail. To learn how to use it, see the [README](../README.md).

## iPhone, iPad and Mac

- **Home**: featured movies and series in a large rounded frame (title, facts and buttons inside it): the recent
  releases, by release date, each with the day it came out (see the carousel below), movies and series in progress (one row each), My List, new releases, trending; live TV last; when the playlist was last
  updated, above its name. Black pages, white for what is chosen; cards rise under the pointer, the keyboard focus
  or a finger.
- **Movies & series**: poster grids sorted by playlist order, name, date added, release date or rating (TMDb's
  first with a token, see TMDb below),
  **TMDb's score on every poster and Continue Watching card** (a star and "7.8", "7,8" in French, in the bottom leading
  corner; the same as the title page's TMDb rating, from what TMDb said and what the device kept, never the provider's;
  VoiceOver says "TMDb rating 7.8" after the title),
  a check mark on the poster of every title watched (a series once all its episodes are), **Mark as Watched / Mark as
  Unwatched** on its page (each episode too), watched movies hidden if you like (Search and My List keep them), **a film's or a series' versions grouped** (4K, Dolby Vision,
  HD, VOSTFR…: the title once, its versions as badges on its page; [VERSIONS.md](VERSIONS.md)), **the sound and
  subtitles you choose kept for each film and series**, with each profile's languages ([TRACKS.md](TRACKS.md)),
  detail pages (plot, cast, trailer), seasons / episodes,
  "Continue Watching", resume, automatic next episode, **TMDb trending**; **tap an actor or a director** to
  see their other movies and series in the playlist (series from the provider's list, movies from the pages
  already opened and the people index kept on the device, or all of them with a TMDb token); a genre, the release year or an award (then its festival) opens the titles that share it; when the
  provider's background image is missing or broken, the page shows TMDb's (with a token) or the blurred poster.
- **Search** (the magnifying glass at the top of each iPhone tab): channels, programmes, movies and series,
  **actors and directors by name**, **filtered by release years** and **by festival or ceremony** (winners only if you like).
- **Awards**: Palme d'Or, Oscars, Golden Lion, Golden Bear, Césars, BAFTAs, Golden Globes… on movie pages
  (won, in competition or nominated), Emmys, Golden Globes, BAFTA TV Awards, International Emmys and Peabody Awards
  on series pages (won or nominated), and an "Award Winners" row in Movies and in Series. The data comes from
  [Wikidata](https://www.wikidata.org) (CC0), is bundled with the app and matched on the device; a monthly
  workflow refreshes it and the apps fetch the newer file once a week, unless turned off in Settings
  ([tools/awards](../tools/awards/README.md)).
- **Sources**: M3U / M3U8 playlists (URL or file), **Xtream Codes** accounts (API or "force M3U"), XSPF,
  JSON; several playlists, automatic refresh.
- **Live TV**: opens on My List; categories, numbers, logos, current programme and its progress, recents, search;
  hidden, renamed or renumbered channels.
- **TV Guide**: XMLTV (gzip), the provider's guide and/or custom URLs, grid with sticky titles, programme
  details, time offset, fallback to the Xtream short EPG, **manual channel ↔ guide matching**, **programme
  search**, **reminders** (local notifications).
- **Catch-up**: Xtream `timeshift`, M3U modes `default`, `append`, `shift`, `flussonic`; **restart the
  current programme**, watch a past programme and go back to live from the player, **live pause** (HLS DVR
  window, otherwise resumed from the archive).
- **Player**: two engines, **AVPlayer** (PiP, AirPlay, HDR) and **VLC** (MKV, AVI, TS…), with automatic
  switching; **MKV films remuxed for AVPlayer** on iPhone and iPad (VLC plays them on the Mac), without transcoding (HDR10, HLG, Dolby Vision,
  Dolby Atmos, PiP), VLC playing those it cannot decode; zapping, audio / subtitle tracks, **external SRT subtitles**, subtitle sync, **online subtitle search**
  (OpenSubtitles, SubDL and SubSource with your key, checked with the service when saved, Addic7ed without one, off by default), aspect ratio, speed, sleep timer,
  lock, gestures (iPhone), forced landscape, automatic reconnection, switch to another version of a dead
  channel, explained errors, lock screen / media keys, keyboard shortcuts, Playback menu, one window per
  stream and **full screen** (button, F key, double-click) on the Mac; **exact resume**, **last channel**,
  **zapping by number**, channels / guide panel in the player; **buffer length** for live TV and for movies &
  series, **stream statistics** that tell a network freeze from a player one and show the format (MKV, MP4…),
  and **Report a Problem…**: a playback report with no address, login or title (on Apple, also a block on the
  app's data: file names, sizes and dates, never their content), to share or send in a GitHub
  issue. Movie and series pages show the format their provider sends.
- **A film or an episode that stops** is opened again where it was (a stall, a cut connection, the network coming
  back), with a small "Reconnecting…" line; another version is only played if you say yes, the change is shown and can
  be undone; a source that stays too slow is not reopened endlessly: Ondo asks whether to try again or keep it as it is;
  and playlist and guide refreshes wait for the end
  ([PLAYBACK-RECOVERY.md](PLAYBACK-RECOVERY.md)).
- **Casting**: **AirPlay** (iPhone, iPad, Mac: the video goes to the TV, not only the sound) and
  **Chromecast** (iPhone, iPad).
- **Multiview** (iPad, Mac): up to 4 channels, a single active sound.
- **Profiles** ("Who's watching?"), profile PIN, **kids profiles**, parental control by PIN
  ([PROFILES.md](PROFILES.md)).
- **My List** (a tab on iPhone): movies, series and channels kept in one place, reorderable; **collections**
  to group them your way.
- **Categories**: hide a whole language or country in one go (providers start category names with codes
  such as `|PT|` or `FR:`), a rule that also covers the categories added later and every movie, series or
  channel whose own name starts or ends with that code (`|PT| …`, `[PT] …`, `PT - …`, `… (PT)`) wherever it is filed,
  and, in a category with no language code, every movie or series whose description from the provider is in that
  language (unless another code of that language is kept, such as `PT` while `BR` is hidden; English descriptions
  never hide anything); offered once when a playlist
  has many of them (keep your languages, choose, or not now); hide a **style** (manga & anime, children,
  documentaries…) or any word of category names (Bollywood…) the same way; or hide categories one by one.
  The filter button is on the Movies, Series and Live TV screens.
- **Row order** (Settings): the rows of Home, Movies and Series in the order you choose, each shown or hidden (drag
  to move); "All Movies" / "All Series" at the top by default, with the catalogue's count: the latest additions, then
  See All. New categories go to the end, one the provider removes keeps its place, and the order syncs. Home's
  carousel has its own switch, first under Home: hidden, Home starts at its first row. Every row
  that holds more than it shows (New Movies, New Series, Award Winners, on Home too) ends with See All: all its
  titles, in the row's order.
- **Selections** (Settings → My selections, or Row order → New selection): rows of your own made of tags (genres,
  awards, decades, styles), a title needing any tag or all of them, in Home, Movies or Series; a new pick every day,
  the best rated on TMDb more often first and the titles watched last, with See All. A genre is one tag whatever the
  language your provider names it in (Aventure, Abenteuer and Adventure), shown in yours. They move and hide like the
  other rows, belong to each profile, and sync.
- **Offline downloads** (movies, episodes; TestFlight edition, not the App Store one), with their speed and time left, the reason in plain words when the
  provider refuses, limits connections or sends nothing, and their details to share.
- **Data**: JSON backup / restore, clearable cache. Posters, thumbnails and the movie and series pages stay on the
  device: they show at once at the next launch, and the pages still open when the provider cannot be reached.
- **TMDb**, with the viewer's own token (Settings → TMDb, checked with TMDb when saved, carried by sync): a Trending
  row on Home; the release dates and votes of Home's carousel; for the titles of Home and the pages you open, TMDb's background image when the
  provider's is missing or broken, TMDb's trailer (in the app's language first, then English) when the provider
  gives none, TMDb's description in the app's language in place of the provider's (its English one only when the
  provider gives none), and the number of votes next to the rating; the cast's photos in a row on a title's page (a series' cast
  of every season, its creators); for the season of a series you show, TMDb's picture and name of the episodes the
  provider gives without them; the people TMDb knows in Search, with their photo, and all
  the titles of the playlist on an actor's or a director's page, under their photo. What TMDb answers is kept on the
  device (30 days, 7 for a title TMDb does not know): pages show it at once, offline too, and only what is missing or
  old is asked again, in the background, a few requests a second. A local index of actors and directors, filled
  from the provider's pages and series lists and from TMDb, finds people in Search and their titles at once, without
  the network. A provider picture that is broken is not tried again for 7 days; one that fails on a network error is
  tried once more. Clear Cache removes all of it.
  Sorted by rating, a grid puts TMDb's rating first, weighted by its number of votes (a 9.8 from four votes does not
  top it), then the titles TMDb has no rating for, by the provider's; it asks TMDb in the background for up to 100
  of its titles never asked about, and sorts again twice, not at each answer. Without a token, the provider's rating.
- **Sync on this network** (Settings, off until turned on): iPhone, iPad and Mac connect to the Android devices
  with Ondo open on the same network and keep the same playlists, profiles with their My List, collections, progress,
  row order, selections and hidden categories, TMDb token and subtitle service keys (two Apple devices sync through an
  Android one). Local addresses only ([SYNC.md](SYNC.md)).
- **Help** in the app (Settings, and Help, Ondo Help on the Mac): one page per feature, in every language.
- **Leave a tip** (Settings): three optional tips through the App Store, which unlock nothing ([TIPS.md](TIPS.md)).
- **Rate Ondo** (Settings): the App Store's page to write a review; the system's own rating prompt, rarely, after a
  title watched to the end, never in a Kids profile ([RATING.md](RATING.md)).
- **Languages**: English, French, Spanish, Portuguese, Chinese (Simplified), Arabic (right to left) and Hindi.

## Android (phones, tablets and TV)

- **Home**: carousel of recent releases, by release date and never by the day the provider added a title: movies
  released in the last 90 days, series with an episode out in the last 30 days (a series from 2014 with a new episode
  this week is in, one with nothing new is not), nothing announced for later; one card per series and per film; another choice every day,
  the same all day: first those it has not shown the profile yet, the best rated more often ahead (TMDb's average vote weighted
  for new titles, with a TMDb token; 5 votes at least; a small bonus for the newest), then a daily draw among the
  others; a title seen on two days rests for two weeks while there are others, unless a new episode comes out; movies and series in
  turn; never a title already watched, nor one in progress unless a new episode came out since; hidden when nothing came out lately;
  each title says the day it came out (a series: "New episode" and
  the day) in place of its year. Home shows at once at launch as it was last, and is worked out anew behind; on a TV,
  a first start says which step it is at ("Getting Home ready", "Step 2 of 3") and the top bar says what runs in the
  background. Movies
  and series in progress (one row each; long-press a card, or hold OK on a TV, to take
  it out), My List, new releases, channels; when the playlist was last updated, above its name.
- **Row order** (Settings): the rows of Home, Movies and Series in the order you choose, each shown or hidden (drag on
  a phone; on a TV, OK picks a row up, Up and Down move it, OK puts it down, Back cancels); "All movies" / "All
  series" at the top by default, with the catalogue's count: the latest additions, then See all. The order syncs.
  Home's carousel has its own switch, first under Home: hidden, Home starts at its first row (on a TV, its first card
  focused). Every row that holds more than it shows (New movies, New series, Award winners, on Home too) ends with See all:
  all its titles, in the row's order.
- **Selections** (Settings → My selections, or Row order → New selection): rows of your own made of tags (genres,
  awards, decades, styles), a title needing any tag or all of them, in Home, Movies or Series; a new pick every day,
  the best rated on TMDb more often first and the titles watched last, with See all. A genre is one tag whatever the
  language your provider names it in (Aventure, Abenteuer and Adventure), shown in yours. They move and hide like the
  other rows, belong to each profile, and sync.
- **Movies & series**: one row per category, filterable grids sorted like on Apple (release date
  included), a check mark on the poster of every title watched and Mark as watched / unwatched on its page (each
  episode too; OK held on an episode on a TV), watched movies hidden if you like, a film's or a series' versions grouped (badges on its page, chips on a TV;
  [VERSIONS.md](VERSIONS.md)), detail pages (Resume, From Start, next
  episode, seasons, the provider's trailer on YouTube, More Like This); a director's or an actor's name opens their other movies and series
  (series always, movies among the pages already opened), and a genre, the year or an award the titles that share it.
- **Live TV**: opens on My List; categories, current and next programme.
- **Search** (the magnifying glass of Home, Movies, Series, Live TV and My List; on a TV, in the top bar after the
  tabs, a page of its own that Back closes): channels, movies, series and **actors and directors by name**, filtered by
  release years or by festival / ceremony (winners only, if you like); no programme search. It opens empty each
  time, and a tab chosen afterwards opens on its own page. A word is found anywhere in a title ("dust" finds
  "Stardust"), exact titles first; hidden categories (by language, style or word) and titles of a hidden language
  stay out of it.
- **TV header**: on Home, the Movies and Series tabs and the titles of a category, a genre, a year or an award, the
  top of the screen shows the poster the remote is on: its picture, year and genres, TMDb's rating, the date added
  and its synopsis. Hold OK on a poster to add it to My List or take it out. Genre, year and award pages have the
  same Sort button as a category. In My List, people keep their photo.
- **Automatic refresh** of the playlists (Settings → Playlists): only when asked, every 6 or 12 hours, every day
  (default) or every week.
- **TV guide** (the calendar button of Live TV): a grid of the channels chosen there, and **reminders**, a
  notification a few minutes before a programme starts.
- **My List** tab: the movies, series and channels kept, and your **collections** (Collection on a movie or series
  page), as on Apple.
- **Categories**: hidden by language or country code (`|PT|`, `FR:`…), by style or word (manga, Bollywood…) or one
  by one, like on Apple.
- **Profiles** ("Who's watching?"), profile PIN, **kids profiles**, shared collections, as on Apple
  ([PROFILES.md](PROFILES.md)); adult categories are hidden by default.
- **Help** in Settings.
- **Leave a tip** (Settings): three optional tips through Google Play, which unlock nothing ([TIPS.md](TIPS.md)).
- **Rate Ondo** (Settings): Ondo's page in the Play Store; Google Play's own rating card on phones and tablets, rarely,
  after a title watched to the end ([RATING.md](RATING.md)).
- **Awards** on movie and series pages and an "Award winners" row in Movies and in Series, from the same bundled data, updated once a
  week unless turned off in Settings.
- **Sources**: M3U / M3U8, XSPF, JSON playlists and **Xtream Codes** accounts (same core, ported to Kotlin
  and tested with the same cases).
- **A film or an episode that stops** is opened again where it was, and another version is only played if you say
  yes, as on Apple ([PLAYBACK-RECOVERY.md](PLAYBACK-RECOVERY.md)).
- **Player** (Media3 / ExoPlayer): HLS, MPEG-TS, MP4, MKV, provider headers, fallback addresses, resume,
  picture-in-picture, media controls; a channel that falls behind goes back to the live edge on its own; the
  **sound and subtitles** you pick are kept for the film or the series, its next episodes included, and each profile has its
  own languages for the rest ([TRACKS.md](TRACKS.md); forced subtitles still show with Off);
  More → **Aspect ratio** (Fit, Fill (crop), Stretch, kept for the next videos), **Subtitle size** (Small to Extra
  large, kept too), Subtitles → **Subtitle sync** (earlier or later by 0.1 s, kept for the film or episode) and **Sleep timer** (15 to 120 minutes, then the player pauses); explained errors, **buffer length** for live TV and for movies & series, a
  buffer that fits in the app's memory (a 4K film plays on a TV box), **stream statistics** that tell a
  network freeze from a player one and show the format (MKV, MP4…), as on Apple, and **Report a Problem…**: a
  playback report with no address, login or title, to share or send in a GitHub issue. Movie and series pages
  show the format their provider sends.
- **Phone player**: its own controls, with gestures: a tap shows them, a double tap on a side skips 10 seconds
  (taps add up), a finger held plays at 2×, slides change the brightness and the volume, a pinch fills the screen,
  a lock; Subtitles, Audio, Speed and Aspect ratio in sheets; **Up next** at the end of an episode; on a live
  channel, a **Channels** list with what is on now.
- **Replay**, when the provider keeps an archive: **Play replay** on a past programme of the guide, **Restart** on
  the one on now (guide and player), Back to live; a live channel paused for more than 10 seconds resumes where it
  was paused. An Xtream archive is asked for in the panel's time zone.
- **Data**: posters, thumbnails and the movie and series pages stay on the device, like on Apple: they show at
  once at the next launch, and the pages still open when the provider cannot be reached.
- **Sync on this network** (Settings, off until turned on): while Ondo is open, the Android devices of a home
  network keep the same playlists, profiles with their My List, collections, progress, row order, selections and
  hidden categories, TMDb token and subtitle service keys, and iPhone, iPad and Mac sync with them; directly between
  the devices, to local addresses only, nothing through the internet
  ([SYNC.md](SYNC.md)).
- **TMDb**, with the viewer's own token (Settings → TMDb, checked with TMDb when saved, carried by sync): a
  Trending row on Home, the release dates and votes of Home's carousel, TMDb's background image when the provider's is missing or broken, TMDb's
  trailer (in the app's language first) when the provider gives none, TMDb's description in the app's language in place of
  the provider's (its English one only when the provider gives none), the number of votes next to the rating and photos
  of the cast on a title's page (a series' cast of every season, its creators), TMDb's picture and name of the
  episodes a provider gives without them, the people TMDb knows in Search, and all the titles of the playlist on an actor's
  or a director's page. What TMDb answers is kept on the device (30 days, 7 for a title TMDb does not know): pages
  show it at once, offline too, and the people of those titles are found in Search and on their page without
  network. A provider image that leads nowhere is not tried again for 7 days.
  Sorted by rating, a grid puts TMDb's rating first, weighted by its number of votes (a 9.8 from four votes does not
  top it), then the titles TMDb has no rating for, by the provider's; it asks TMDb in the background for up to 100
  of its titles never asked about, and sorts again twice, not at each answer. Without a token, the provider's rating.
- **Settings**: playlists, adult categories hidden by default, languages and categories, app language,
  automatic awards updates, player buffers, TMDb token, **Prepare new titles** (off at first: fetches ahead what TMDb says
  of the new and best rated titles), **Film reserve on external storage** (off at first: once the memory is full, the film
  goes on ahead on a microSD card or a USB drive, which this wears out; [READ-AHEAD.md](READ-AHEAD.md)) and, on a TV with
  Android 11 or earlier, **Match the film's frame rate**; a welcome screen to add the first playlist (Ondo ships
  no channels and no demo).
- **Android TV / Google TV**: Ondo in the TV's launcher with its banner, every screen with the remote (a visible
  focus that comes back to the card you left, layouts that keep clear of the screen's edges); a player drawn for
  the remote: large buttons, a progress bar to move through the video, Subtitles and Audio panels that list the
  tracks by language (Audio says whether surround sound goes to the amplifier as it is or is decoded by the TV), Speed and More; OK pauses, Left and Right go back and forward 10 seconds where the stream
  allows it (otherwise they show the controls), Up and Down, CH+ / CH−, the number keys and Last Channel change
  channel; a Channels panel with what is on now, Restart, Up next at the end of an episode; a film at its own frame
  rate when the TV is set to match the content (Android 12 and later); hold OK on a channel
  to add it to My List; Help, With the remote. The privacy policy and support pages
  open inside the app.
- Subtitles → Search online… for films and episodes, with your own OpenSubtitles, SubDL or SubSource API key
  (checked with the service when saved, synced with your other devices like the TMDb token) or Addic7ed; a subtitle track the device cannot show is
  listed with why.
- Coming next: Chromecast, downloads, a second engine (libVLC).
  Details: [ANDROID.md](ANDROID.md).
