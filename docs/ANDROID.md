# Ondo for Android — plan

**English** · [Français](ANDROID.fr.md)

## Status (version 2.4.0, December 2026)

The app lives in `android/` and is released following [RELEASE-ANDROID.md](RELEASE-ANDROID.md):

- **Core** `android/core`: Kotlin port of IPTVCore (M3U, XSPF, JSON, Xtream, XMLTV, catch-up, search,
  playback items), tested with the same cases as the Swift tests.
- **App** `android/app` (Compose, Material 3, type-safe Navigation, tab bar or rail depending on the screen):
  home (carousel, which Settings → Row order can hide, Movies in Progress, Series in Progress, My List, New Movies, New Series, channels),
  Movies and Series tabs (Continue Watching, My List, Award winners, one row per category, filterable
  grids), a long press that takes a card in progress out of Home or Continue Watching (a menu on a phone, OK held
  and a question on a TV: `ui/components/Shelves.kt`; a series whose last episode watched was finished goes on with the
  next one, a card that stays until that one is started), movie and series pages (Resume, From Start, next episode,
  seasons, More Like This, awards, tappable cast and director), live TV (categories, My List, current and next programme), TV guide grid with programme
  reminders (WorkManager notifications), My List tab with collections, search (channels, movies, series, actors
  and directors; filters by release years and by festival or ceremony), categories hidden by language or
  country code, by style or word, or one by one, help, settings (playlists, adult categories hidden
  by default, Update awards automatically, Languages and categories, App language, player buffers, TMDb token),
  welcome screen to add the first playlist (no channels and no demo are shipped) and a "player without content"
  disclaimer.
- **Profiles** ([PROFILES.md](PROFILES.md)): "Who's watching?", profile PIN, Kids profiles, shared collections.
- **Versions** ([VERSIONS.md](VERSIONS.md)): a film's or a series' versions show as one card, its versions on its page.
- **Playback recovery** ([PLAYBACK-RECOVERY.md](PLAYBACK-RECOVERY.md)): a film or an episode that stops is opened
  again where it was; another version is asked, shown and can be undone.
  Channels and replays are unchanged there. No refresh runs while the player is open, whoever asks for it.
- **A reserve for films** ([READ-AHEAD.md](READ-AHEAD.md)): read ahead of the player outside the app's own memory, so that a
  provider's cut does not stop the film; on external storage too, for a viewer who turns it on.
- **Live diagnostics** ([DIAGNOSTICS.md](DIAGNOSTICS.md)): off unless turned on in Settings → Diagnostics with a
  six-digit code (once, 10 minutes), or by the player's *Report a playback problem* without one (30 minutes at most); while Ondo is on screen, the player's states, buffering, errors and recovery steps
  the app's speed, the titles and categories and what is watched go to Ondo's diagnostics relay on Cloudflare
  (`tools/diagnostics-relay`), kept 24 hours, never an address or a login. Only in the builds with diagnostics, which stay in internal testing, never in closed testing's or the store's.
- **Rating** ([RATING.md](RATING.md)): Google Play's own card, rarely, on phones and tablets; Rate Ondo in Settings.
- **Search** finds a word anywhere in a title ("dust" finds "Stardust"): the exact title first, then titles starting
  with it, then a word starting with it, then the others. Titles and channels whose own name carries a hidden
  language tag (such as "|DE| …", "[DE] …", "DE - …") are left out like hidden categories, there and in every other
  list (rows, grids, Home, a person's, genre's, year's or award's titles, similar titles, Live TV and the guide),
  whatever their category (`CategoryTags.titleTag`; "Portugal: …" or "PTSD …" carry no tag). So are the titles whose
  name ends with one ("… (DE)", "… [DE]", "… - DE", `CategoryTags.trailingTag`; "(2024)", "(4K)" or "(Uncut)" are
  none), and, in a category with no language tag of its own, the movies and series whose description from the
  provider is in a hidden language (`PlotLanguage`: its little words, or its script, in the first 400 characters;
  `fixtures/plot-language`, shared with the Apple core). A hidden language counts for descriptions only when none of
  its tags in the catalogue is kept (`PlotLanguage.hiddenLanguages`: PT kept and BR hidden keep the descriptions in
  Portuguese), and English never does; the descriptions are read once per catalogue (`PlotLanguageIndex`), only once
  such a language is hidden. A category tagged with a language kept keeps its titles; TMDb's description, in the app's language, never counts. On a TV, Search opens on its field with the
  keyboard up.
- **TV text fields** (`ui/tv/TvTextInput.kt`): every text field on a TV (Search, a playlist's form, the TMDb token,
  the subtitle services' keys and logins, a profile's name and PIN, the parent PIN, the categories' filter and words, a
  selection's or a collection's name) is a row with its label and its value or placeholder; with the remote on it, a
  white ring, a pencil and "Press OK to type". The keyboard never opens as the remote passes: OK opens it, the caret at
  the end of the text. Next goes on to the field below with the keyboard open, Done closes it and goes on below (or
  gives the form's answer), Back closes it and leaves the remote on the field. Keys, passwords and PINs show dots, with
  a Show button to their right; a PIN gets the digits keyboard. `TvTextFieldsEverySurfaceTest` lists every field.
- **Automatic refresh** (Settings → Playlists → Automatic refresh: Only when I ask, Every 6 hours, Every 12 hours,
  Every day (default), Every week), checked when Ondo opens and when it comes back to the front
  (`MainActivity.onStart`, `OndoRepository.refreshIfStale`). One setting for all the playlists on Android (Apple has
  one per playlist). Refresh in Settings shows a spinner and "Updating the playlist…", or that it waits while the player is open.
- **Home at once at launch** (`data/HomeSnapshot.kt`, `ui/HomeSnapshots.kt`): each time Home is worked out with its
  catalogue, its featured titles and the first titles of each row are kept (`home-<playlist>.json`,
  next to the catalogue), with or without a carousel (a playlist whose titles were not released lately has none: its
  rows are kept all the same, and no place is held for a carousel at the next start; with a TMDb token, only once the
  release dates that could bring one were asked). The carousel worked out anew under the one on screen stays on the
  title shown when it still has it, else on its first, Play keeping the focus. At the next start that Home
  shows at once, the splash screen gone, while the saved catalogue
  is read and until Home is worked out anew with it; on a later day too (the
  first start of a day shows yesterday's rows until today's are worked out, never a wheel, and that day's own carousel:
  Home keeps the next day's too, its first picture fetched ahead, `HomeSnapshot.nextHero`; shown, it is that day's
  carousel, which today's rows leave as it is), for the same playlist and profile, with the same hidden categories, languages and words, row order, settings and app language:
  any change leaves it unused. Its titles in
  progress and My List show as the profile's library has them at that start (what was watched since, in the player,
  where it is now; what is no longer there, gone), so nothing another profile watched or kept ever shows. Play, Resume
  or a channel chosen before the catalogue is read play once it is, unless Home was left meanwhile; a title that has left the catalogue opens and
  plays like any title gone (its page goes back, Play plays nothing). The snapshot goes with its playlist, and every
  one with a deleted profile. Once Home is whole, or a tab is (Home left for it while the catalogue was read), the
  Movies and Series tabs are worked out in the background by one shared path, one after the other, once per catalogue
  and profile: their first opening is at once, the TV's header above their rows included (worked out with the tab: the
  first card's title, facts and backdrop). A tab opened while the catalogue is read shows its titles to continue
  watching, each with its title for the header: the one Home kept, else its name and picture from the history; never
  an empty header over the rows. Without Home kept (a first
  launch, a playlist that came by sync), the carousel's place never shows a wheel alone: it says "Getting Home ready",
  the step in words ("Reading the playlist…", "Downloading the playlist…", "Sorting movies and series…", "Choosing the
  featured titles…") and its number ("Step 2 of 3"), and it stays until the carousel is there, so the rows worked out
  before the carousel never come up and go down again (`HomeUiState.pending`, `HomeStep`). With the carousel hidden
  (Settings → Row order, its switch first under Home: the key `carousel` in Home's hidden rows, each profile's and
  synced with the order), Home is one without featured titles: no frame and no such place, the playlist's name above
  its first row, the focus on its first card, Up from there reaching the bar; hidden or shown again from Settings, the
  focus lands where Home starts (the first card, or Play), never on an item gone; no title is picked for
  the carousel and its release dates are not asked (`HomeUiState.carouselHidden`, `HomeCarouselHiddenTest`); Home kept
  for the next start is kept without it, and the switch changes its fingerprint. With every row hidden too (none left on that has something or fills by itself), Home says so
  and has a button that opens Row order, focused on a TV (`HomeUiState.everythingHidden`); with only rows left on that stay empty once their work
  is done (Trending when TMDb was asked, a selection without titles), it says there is nothing to show, with the same button (`nothingToShow`). `ColdStartTimingTest`
  (`./gradlew :app:coldStartTest`, a 100,000-movie catalogue, in a test JVM of its own with a 2 GB heap, after the other
  tests and never beside them) times the cold
  start: it always checks that Home kept is shown, on the first start of another day too, before the catalogue is read,
  with nothing asked of the network and no catalogue grouped before it, and that Home is worked out 3 times at most
  (once with Home kept); each of its stages has a budget, four to five times what CI measured, and its time targets
  (the carousel within 300 ms with Home kept, 3.5 s without, the Movies tab and the Series tab each within 100 ms) hold
  in the night's run, four times them in any other run. `HomeSnapshotTest` checks what the snapshot is kept for,
  `TabsWorkedOutAheadTest` that a tab is never watched for nothing, `TabsOpenedWhileTheCatalogueIsReadTest` and
  `TvTabsOpenWithTheirHeaderTest` that Movies and Series open alike, their rows and their header at once.
- **A first load that does not wait** (`data/OndoRepository.kt`): a start reads its saved documents (settings,
  playlists, profiles, libraries) in one go off the main thread, and the saved catalogue's read starts with them,
  before the first screen is drawn (`MainActivity.onCreate` asks for it): none of it waits for the main thread. A
  playlist added or refreshed is shown first and written to the device after (tens of megabytes on a large panel);
  adding still ends once it is written. With nothing kept of TMDb (a first playlist, no token), the index of the
  catalogue's titles is not built to match nothing. A catalogue's titles are read
  once (`ui/CatalogueTitles.kt`): the versions of its films and series, and the numbers the awards and TMDb's titles
  find them by. What was found is kept next to the saved catalogue (`data/TitleFiles.kt`, `titles-*.bin`): the very
  same catalogue reads no title at the next start nor in the next version of the app, and a refreshed one only the
  names that were not in it; other rules, or another version of Android, read them all again. The app times these moments itself (`data/LaunchMarks.kt`:
  durations only, in the system log under `OndoLaunch`, from the process's start): `ready`, `catalogue read`,
  `home kept shown`, `home rows`, `home whole`, `movies tab`, `series tab`, and for a playlist added
  `add: downloaded and parsed`, `add: catalogue shown`, `add: catalogue saved`; the TV release check prints them
  ("timed by the app"). `ColdStartTimingTest` prints the same marks, opens once more with the main thread busy for a
  second (the saved catalogue's read must have started meanwhile) and adds a playlist of 100,000 movies to an empty app
  (stage 8: its catalogue in the state before its file is written, no index of its titles built); it also checks that
  the second start takes the films' groups kept by the first.
- **TV header** (`ui/tv/TvFocusHeader.kt`): on Home, the Movies and Series tabs and a category's, genre's, year's or
  award's titles, a header of fixed height pinned above the posters shows the one with the focus: its backdrop (else
  its poster, blurred) behind the whole page, edge to edge and down to the screen's bottom, the rows drawn over it
  with soft shades only (dark at the start side, darker towards the bottom), its title (TMDb's logo of the title in
  the app's language, else English, else one without words, crossfading from the name; the name without the
  provider's tags such as "|FR|" or "VFF" until then or without one), year and genres (else its category), TMDb's rating with its badge
  (else the provider's), the date added (last changed for a series) in the app's language and two lines of synopsis (TMDb's in the app's language first, below).
  A title's page on a TV has the same title slot (its logo, else its name without the provider's tags, nothing moving
  when the logo arrives). Everywhere else a title shows as text (posters' captions, Continue watching, Search, a phone's
  title page, the player, Up next), it reads without the provider's tags too; the stored name is unchanged.
  It follows the focus once it rests 200 ms on a poster; 450 ms later, what is missing is fetched, one title at a time
  and cancelled when the focus moves on: TMDb's answer kept on the device, then TMDb with the token, then the
  provider's `get_vod_info` for a movie without a plot (saved with the other details); nothing without a network.
  The rows below keep the focused poster at the same place, about five posters across the screen (the sixth peeking);
  Home's carousel frame becomes smaller and shows the focused poster while the rows have the focus, its buttons coming
  back with Up. A category's titles and the genre, year and award pages show five posters a row; a category's grid
  scrolls by whole rows, the focused row at its top, the row above it gone, the category's name above the first row.
  The remote's path on the Movies and Series tabs: with the focus on the tab, the header shows the first card's title
  and the first row shows whole right below it (no chips between; a row is scrolled into view, never hidden); Down
  goes to that card, its title already in the header (the first poster reached shows at once, with no wait); Down
  again, the next row comes up whole and the header follows. The rows are always the tab's page: no category is
  chosen above them. A category's titles open from the See all card at the end of its row, as a page over the rows:
  Back comes back to the same row and card, the rows scrolled as they were, and the tab chosen on the bar (OK on it,
  or another tab then this one) shows its rows again. Every row that can hold more than it shows ends with See all,
  New movies, New series and Award winners included (on Home too): their page lists all the row's titles in the row's
  own order ("Default order" in Sort; another order chosen there is that page's only). Continue watching (resume
  cards) and Trending (always whole) have none. The top bar holds the tabs, the playlist's status, Search and
  Settings: before Search, a check and how long ago the playlist was updated, short ("5 min"), a small spinner in
  the check's place while it is fetched again and a warning sign when that failed, in one slot that the remote passes
  over and that keeps its width (TalkBack reads the playlist's name and the whole sentence; `TvPlaylistStatusTest`).
  While Ondo works in the background, the spinner turns and a few words before it say what it does
  (`ui/BackgroundActivity.kt`, `OndoViewModel.activity`): "Reading playlist…" (the saved catalogue, Home kept on
  screen meanwhile), "Downloading playlist…", "Updating playlist…", "Sorting titles…" (the
  catalogue grouped and Home worked out for it), "Loading TV guide…", "Details 12/300"
  (titles TMDb is really asked about, ahead of their pages). One activity at a time, the one waited for most; the
  words take only the room the tabs leave (whole in the seven languages, `TvTextsFitTest`), so nothing in the
  bar moves when they come, change
  or go, and the remote never stops on them. Work over within 300 ms is not said (no words flashing by), and the
  words are read only where they are drawn: the bar and the pages are not drawn again as the count goes up.
  Home opens at its top with Play focused, also when its featured titles come after its rows, and Ondo opened again
  from the TV's home screen goes back to it, the player left open closed (the TV's entry, `TvLauncherActivity`,
  brings `MainActivity` back for Home; a phone's icon comes back where it was left; `TvLauncherOpensHomeTest`,
  `TvHomeOpensAtTheTopTest`). Down from the featured titles shows the first row whole, its name too, whatever kind of
  row it is (`TvHomeDownFromHeroTest`); which categories show is in Settings → Languages
  and categories. A category's titles and the genre, year and award pages on a TV start with their posters right
  under the header: no Back row (the remote's Back goes back), the page's name on one line above the first row, no
  filter field (Search finds a title); Down from the tab lands on the first poster, its title in the header at once.
  An award's festival comes after its titles.
- **Sort**: a category's grid and the genre, year, award and festival pages share one order (`AppSettings.posterSort`,
  the Sort button above the posters on a phone; on a TV, the "Sort: …" chip at the end of the page's name line, which
  Up from the first row reaches, with a Hide watched chip for movies (`TvSortMenu.kt`); Down from the tab never lands
  on them): playlist order (on those pages, their own order),
  name, date added, release date or rating. A genre's titles found through TMDb are sorted with the others
  (`UiMappers.browse`). By rating, with the viewer's TMDb token: TMDb's rating weighted by its number of votes first
  (`WeightedRating.ratingOrder`, the carousel's m = 200 and C = 6.5 without its 10-vote floor), then the titles TMDb
  has no rating for by the provider's, ties by title; the page asks TMDb in the background for up to 100 of its titles
  never asked about, two at a time at the pace of the other requests, and sorts again twice: after 20 ratings and
  at the end (`RatingFill`). Without a token, the provider's rating as before.
- **TV posters**: holding OK on a poster adds the title to My List or takes it out (a short message says which), and a check mark
  marks the titles in My List. In My List, the people kept get their photo (filled from their page or from the titles
  kept on the device).
- **TMDb score on the thumbnails** (TV and phone): every poster, and every Continue Watching card next to its play
  icon, shows TMDb's rating in its bottom start corner (a star and "7.8", "7,8" in French; mirrored right to left), the
  same as the TV header's, from what TMDb said this session and what the device kept (`UiMappers.posterScores`, worked
  out off the main thread by `OndoViewModel.posterScores`, again when more is kept; each card does one lookup). Nothing
  while TMDb's rating is unknown: no placeholder, never the provider's. Home kept from the last start carries its titles'
  scores, so they show at launch before what the device kept is read. TalkBack says "TMDb rating 7.8".
- **TMDb** with the viewer's own token (`core/library/Tmdb.kt`, `OndoRepository.checkAndSaveTmdbToken`): checked
  with TMDb's `/authentication` before it is saved (accepted, refused, unreachable), kept in the app's private
  storage and carried by sync (`key:tmdb`, docs/SYNC.md); a Trending row, the carousel's release dates and votes, TMDb's backdrop when
  the provider's is missing or does not load, its trailer, rating with votes and the photos of its cast and directors
  (`TmdbClient.titleInfo`, one call, by the provider's TMDb id or the title; a series' `aggregate_credits`, every
  season's cast, and its creators, `created_by`), TMDb's people in Search, and a person's titles from TMDb's credits.
  What a title is about is TMDb's overview in the app's language (`TitleOverview`, `ui/TitlePlots.kt`) on its page, in the
  TV header and in Home's carousel; else the provider's text; TMDb's English one only when the provider gives none. It
  comes in the same call (`translations`), in TMDb's names of the languages (`TmdbLanguage`: pt-BR, zh-CN…), and is kept
  with its language in a table of its own (`overview`), read for the titles on screen only, never at launch; another
  language or another match asks again when the title shows. A text on screen changes once at most, within two seconds of
  showing (`SteadyPlot`), never while it is read. The same rules hold on Apple.
  The season a series' page shows gets TMDb's stills and names for the episodes its provider leaves without them
  (`TmdbClient.seasonEpisodes`, `/tv/{id}/season/{n}`, one call per season, kept as `tv:<id>:<season>`); every screen
  naming an episode shows its own title, without the series' name, tags or code (`EpisodeTitles`, as on Apple). What TMDb answers is kept on the device (`SqliteMetadataStore`, `metadata.sqlite`, like
  the store on Apple devices; keys `movie:603` or `movie:sandstorm:2021`): pages show it at once, TMDb is asked
  again only after 30 days (7 for a title it does not know), and Home's carousel goes by the release date it keeps
  (`RecentReleases`, as on Apple): a movie's `release_date`, a series' latest episode (`last_episode_to_air`,
  `last_air_date`), else its latest season, else its `first_air_date`, read from the same `/movie/{id}` or `/tv/{id}`
  call and kept as `release_date` (else the provider's full date from a page opened; a year alone is no date). The
  movies released in the last 90 days and the series with an episode in the last 30, never a date to come, one card
  per film and per series (`RecentReleases.identity`: a series by its cleaned name without the episode, so a provider
  listing it once per new episode or under several categories gives one card, the latest), ranked by TMDb's average
  vote weighted for new titles (`(v·R + 50·6.5)/(v+50)`, `carouselRating`; new releases have tens or hundreds of votes,
  so the prior weighs as 50 votes, not 200), 5 votes at least, plus a freshness bonus of 0.5 on the release day falling
  evenly to 0 at the end of the window (`freshness`). Of
  them, the carousel shows another choice each day (`CarouselRotation`, the same on Apple, with shared vectors in
  `fixtures/carousel`), so that each day opens on other titles than the day before, whether the viewer looks at one page
  or at all of them: first the releases it never listed for the profile (and a series with a new episode since); then
  those listed but not seen; then those seen; then those at rest, the one seen longest ago first; the titles of the last
  carousel only when there are not enough others, its first three at the very end. Within each, a draw of the day: the
  title's score (a title with too few votes counts as average, 6.5) plus up to 1 point for the titles never listed, so
  that a well rated release comes within its first days, up to 2 for the others, drawn from the profile, the day and the
  title, so any start of the day gives the same. A title seen (its page on screen 2 seconds, Ondo in front, on a TV while
  the rows do not have the focus) on 2 days rests for 14 days, unless a series' new episode comes out. One rated under
  5.5 by 20 votes or more comes only when there is nothing else. Movies and series take turns, two titles of the same
  main genre apart when the choice allows. Chosen once a day: the titles keep their places until Home comes on screen
  another day (never at midnight under the viewer, and what is seen past midnight still counts for that evening); one
  that leaves (watched, hidden) is replaced at the end. Back from the player on another day, the new carousel opens on the
  title that was on screen. The day is the device's, unless its clock cannot be right (`CarouselRotation.day`: a TV starts
  before it has the time from the network): never earlier than the catalogue's download nor than the last carousel's day; once
  the clock is set, the carousel is that day's within a minute. What a profile was shown and saw (500 titles at most, the latest) and
  the day's choice are in `carousel-<library>.json`, on this device only, never synced, deleted with the profile. Fewer than
  15: those there are; nothing released lately, no carousel (never older titles). Artwork required (a poster or a backdrop); hidden categories, languages, words
  and the profile's limits apply; a title watched (a movie, a series watched to its last episode, as its poster's check
  mark says) is never in it, whatever Settings says, the next releases taking its place; one in Continue
  Watching is not chosen, unless it is a series with an episode out since it was last watched (started from the
  carousel, a title stays in it that day). The dates come without a burst on Home: with the viewer's token,
  while Ondo is on screen, the titles that may be recent (released this year or last, or changed by the provider in
  the last 90 days, as a series with a new episode) whose date the device does not know, or that the provider
  changed since TMDb was asked, are asked in the background, 100 at most per catalogue, two at a time at the pace of
  the other requests (`RatingFill`), and Home reads them again twice; a title kept before release dates is asked
  again as it shows (as genres were),
  the credits kept find people in Search and their titles without network, and a dead image address is remembered
  for 7 days.
  A 401 later (a token revoked, or one that came by sync) shows as refused in Settings, and nothing more is asked.
- **Player** Media3 / ExoPlayer: HLS, MPEG-TS, MP4, MKV, provider headers, fallback addresses,
  resume, picture-in-picture, MediaSession, audio and subtitle tracks (a subtitle track the device cannot show, such
  as a picture format without its decoder, is listed with its format and why, not hidden: `player/TrackChoices.kt`),
  Subtitles → Search online… for films and episodes (OpenSubtitles.com, SubDL and SubSource with the viewer's own API
  key, Addic7ed through Gestdown when turned on; by TMDb's id when the provider gives it, else by the title without
  its tags, its year, season and episode; the viewer's subtitle language first; the subtitle chosen is loaded beside
  the video and kept for the title on the device: `core/subtitles/`, `player/OnlineSubtitles.kt`; the keys are set in
  Settings → Subtitle services, checked with each service when saved, kept in a private file of the app and synced with the user's other devices like
  the TMDb token), the viewer's audio and subtitle languages
  learned from their choices and used first for the next streams, forced subtitles still shown with subtitles off
  (`player/TrackPreferences.kt`), separate buffers for live TV and for movies & series, never more than half of
  the memory the app has left nor 5/16 of it all (120 MB of 384, 15 s of a 65 Mb/s film), a sixth staying free but never less than a
  twelfth (32 MB), chosen again after each collection (lowered only when two in a row agree; after 10 s without one, a full buffer takes a few
  megabytes more, which brings it, a twelfth staying free), its blocks kept from one opening to the next and given back after
  half an hour of pause (Play opens the film again where it was), so that a provider's cuts stay unseen and
  a 4K film does not fill a TV box's memory (`player/BufferRoom.kt`, `player/PlayerLoadControl.kt`, `core/playback/PlaybackBuffer.kt`), back to the live edge on its own when
  a channel falls behind, More → Aspect ratio (Fit, Fill (crop), Stretch, kept for the next videos), More → Subtitle
  size (75 % to 160 % of the size Android's caption settings give, kept too: `player/SubtitleSizing.kt`),
  a film whose sound starts late or has a hole plays on in silence until it is due, where Media3 alone jumps to it
  (`player/LateSound.kt`; not when the picture has the same gap, nor for a silence longer than the buffer, whose next
  sound has to be loaded first), a Dolby or DTS sound that goes out as it is keeps its picture after a jump on a device
  that still counts what played before it (`player/SoundClock.kt`: the time played and the output's timestamp are followed
  until the count is right),
  Subtitles → Subtitle sync (by 0.1 s, kept per film version and episode: `player/SubtitleShift.kt`, docs/TRACKS.md), More → Sleep
  timer (Off, 15, 30, 45, 60, 90, 120 min; the player pauses when it is up: `player/SleepTimer.kt`), More → Stream
  Statistics (format, video and received bitrates, smoothness, freezes and lost pictures, and whether they come from the
  network or the player: `core/playback/PlaybackHealth.kt`, the Apple rules), More → Report a Problem… (a
  playback report with no address, login or title). Movie and series pages show the format (MKV, HLS…).
  On a phone, its own Compose controls over Media3's video view (`player/PhonePlayerControls.kt`, Media3's own
  controller off): a tap shows them, a double tap on a side third skips 10 s (taps add up), a finger held 500 ms
  plays at 2×, slides change the brightness (the window's) and the volume (the music stream's), a pinch fills or
  fits, a lock; Subtitles, Audio, Speed, Aspect ratio and More in bottom sheets; Picture-in-Picture. Up next
  (`player/UpNext.kt`): the last 20 seconds of an episode offer the next one, played at the end unless declined. A
  live channel's Channels list (`player/ChannelList.kt`, a sheet on a phone, a side panel on a TV).
- **Replay** from the provider's archive (`OndoRepository.replayRequest`, `core/catchup/`): Play replay on a past
  programme of the guide, Restart on the one on now (guide, phone and TV controls), Back to live; a replay keeps its
  channel (channel keys, Channels list), goes in no history, and the Xtream archive is asked for in the panel's time
  zone (`content.account`). A live channel without a window to seek in, paused by the viewer for 10 s or more,
  resumes from the archive where it was paused (`player/LivePause.kt`, as on Apple).
- **Last crash** (Settings → About, `data/CrashLog.kt`): kept on the device only, addresses and logins left out,
  with the device's memory figures. An uncaught error, or how Android ended the last run while it was on screen
  (out of memory, not responding with the main thread's stack, native crash: `ApplicationExitInfo`, Android 11 and
  later), and a restart of the whole device during playback: the player keeps what plays (formats, HDR or Dolby
  Vision, decoders, buffer, memory, thermal status; never an address, a provider or a title) in a small file
  rewritten every 30 s and deleted when playback stops as it should (`data/PlayingNow.kt`); found at the next start
  after the device started again, it becomes the last crash ("the device restarted during playback").
- **Frame rate** on a TV before Android 12: nothing at first. With Settings → Player → Match the film's frame rate, a film,
  an episode or a replay asks for the display mode of the same resolution that fits it best (its own rate, else a multiple,
  else 24 Hz for 23.976; never 25 or 30 Hz, at which the controls would drag) through `preferredDisplayModeId`, and the
  player waits for the screen, at most 5 s, as Play does on coming back from the TV's home; the screen goes back to its own
  mode when the player closes. The rate is the stream's, or read from the first 3.2 s of pictures as they load when it is
  missing or may be rounded (the stream's figure stays when they are uneven); not known, nothing changes. Another source
  chosen during the film has its own rate (`player/FrameRateMatching.kt`, `player/FilmRate.kt`).
- **Frame rate** on a TV with Android 12 or later: a film, an episode or a replay asks the screen for its own frame
  rate with `Surface.setFrameRate(…, CHANGE_FRAME_RATE_ALWAYS)`, as Google recommends for movies; Android switches
  only if the viewer set the TV to match the content's frame rate, and the player waits for the screen meanwhile
  (`player/FrameRateMatching.kt`). Live channels keep the screen as it is (each channel change would blank it).
- **Storage**: JSON documents in the app's private storage (`data/AppStore.kt`), left out of backups
  (`res/xml/backup_rules.xml`, `data_extraction_rules.xml`): settings, playlists with their logins, My List,
  collections, progress and reminders, each playlist's catalogue and guide (the guide used for 6 hours before it is
  downloaded again, as on Apple devices; Refresh downloads it at once; in memory its programmes are a few arrays,
  their texts read from a nameless temporary file, `core/model/PackedPrograms.kt`), and the movie and series pages
  opened (up to 1,000 movies and 300 series per playlist, fetched again after 7 days for a movie and 12 hours for a
  series, still shown when the provider cannot be reached; `data/DetailsArchive.kt`). Posters and thumbnails are
  kept on disk by Coil 3 until the app is uninstalled (in its own storage, not the cache folder Android empties; up
  to a tenth of the free space, 256 MB to 2 GB; `OndoApplication.kt`).
- **Sync on the local network** (Settings → Sync on this network, off until turned on; `data/LocalSync.kt`,
  `data/SyncData.kt`, `core/sync/`, specified in [SYNC.md](SYNC.md)): while Ondo is in front, the device announces
  itself with Bonjour (`NsdManager`, `_ondo._tcp`), answers sessions on a TCP port, finds the other Android devices
  and syncs with them; iPhone, iPad and Mac connect to it. Playlists, My List (with the actors and directors kept),
  collections (with their people), progress, profiles, row order, selections, hidden categories, the TMDb token and
  the subtitle services' keys; only local addresses are reached or answered.
- **Languages**: English, French, Spanish, Portuguese, Chinese (Simplified), Arabic (right to left) and Hindi
  (`res/values-*`), also offered in Android 13's per-app language setting (`res/xml/locales_config.xml`).
- **Android TV / Google TV** (`ui/tv/`): a Leanback launcher entry and banner (320 × 180 at xhdpi,
  drawn by `fastlane/creative/render.mjs --tv`), touch screen not required. Compose for TV (`androidx.tv:tv-material`)
  in black and white with the Inter typeface (`TvDesign.kt`, `ui/theme/Theme.kt`): a top bar with the tabs, Search and Settings, which stays on screen as the page
  scrolls under it (`TvShell.kt`; it stays over a category's titles and the genre, year and award pages; Back goes to the page's top and the bar, back one page on those pages, then to Home; on Home it does nothing, the remote's Home button leaves Ondo), a Home led by a framed picture (`TvHomeScreen.kt`) and movie and series
  pages (`TvDetailScreens.kt`) with backdrops behind the text and round buttons beside Play, Settings in two panes with each playlist's buttons in
  reach of the remote (`TvSettingsScreen.kt`; Delete asks first, starting on Cancel), cards that rise with a soft shadow and a sheen on focus and
  rows peeking past the right edge; the other pages are the Compose screens within the TV's safe area
  (48 × 27 dp). A focus that comes back to the card left (`FocusMemory`) and enters each page by itself
  (`FocusEntry`), rows scrolled to a third of the way. Left and Right move along a line and stop at its ends, on every page (`keepsToItsLine`). Player: its own controls for the remote over Media3's video
  view (`player/TvPlayerControls.kt`, `player/PlayerControls.kt`): large round buttons, a progress bar whose target moves
  in growing steps and is reached once the remote stops (one seek per move), Subtitles, Audio, Speed and More panels
  with the tracks named by language (`player/TrackChoices.kt`), hidden 5 s after the last key while playing; OK
  pauses, Left / Right go back and forward 10 s where the stream allows it (else they show the controls), Up / Down,
  CH+ / CH−, the number keys and Last Channel change channel (`player/RemoteKeys.kt`, `core/library/ChannelZapping.kt`), a channel banner, Back closes a panel, then the controls. Google's
  TV app quality: no Picture-in-Picture on a TV, the screen kept on while playing only, no browser (the privacy
  policy and support pages open in an in-app page limited to them), no file picker or share button where the TV
  has none, a smaller image memory cache on a low-memory device.
- **Large catalogues**: what every screen needs from a whole catalogue is worked out once per catalogue, in the
  background, as it arrives (`OndoViewModel`): a film's versions are grouped (Home needs them first), then the movies
  and series are matched with the awards (`MovieAwards.prepare`), so that the first opening of Movies and Series only
  reads them (`TabFirstOpenTest`). Trace sections (`Ondo.prepareCatalogue`, `Ondo.awards.*`, `Ondo.vod.*`) show these
  steps in a system trace.
- **Tests**: unit (library, showcase, screens, repository, ViewModel), Compose (Robolectric), the remote on a TV
  (`TelevisionTest`, `PlayerRemoteTest`, `TvPlayerRemoteTest`, `TvPlayerControlsTest`), the phone player's gestures
  (`PhonePlayerOverlayTest`), Roborazzi screenshots that double as Google Play screenshots (phone,
  7" and 10" tablets, TV, in each language of the listing, Arabic right to left), compared with committed references (see
  [Screenshots and regressions](#screenshots-and-regressions)).
  Every test class takes `HangGuard` as its first rule (`check_hang_guard.py` in CI): a test that runs over 120 s
  fails with every thread's stack in the log and in `build/reports/tests/hang-guard`, and each test is named as it
  starts and ends, so a test that hangs is named instead of the job waiting in silence for its timeout.
  Robolectric never downloads Android while the tests run: its `android-all-instrumented` jar for each SDK level the
  tests use (`sdk=35` in `robolectric.properties`, any `@Config(sdk = ...)`) is declared in the `robolectricRuntime`
  configuration of `app/build.gradle.kts`, so Gradle downloads it with its retries and its cache, and every Test task
  (`coldStartTest` included) reads its copy with `robolectric.offline=true`. A test pinned to a new SDK level, or a
  new Robolectric version, needs its jar there (the version from Robolectric's `DefaultSdkProvider`):
  `test_robolectric_offline.py` (CI) fails until it is declared.

Planned next (not included yet): Chromecast, downloads, a second libVLC engine; on a TV, launcher channels and voice
search.

## Screenshots and regressions

The Roborazzi tests take two kinds of screenshots from the demo catalogue (fictional titles, open films, made-up
channels, `example.com` addresses):

- **Store listing screenshots**, full size, in `android/app/src/test/screenshots/play/<locale>/` (not committed: the
  release workflow makes them anew), in each language of the Google Play listing (`PlayStoreScreenshots.LOCALES`:
  the app's seven languages; `es-419` shows the `es-ES` ones). The demo catalogue's texts (summaries, guide, playlist
  name) exist in the seven languages (`fixtures/showcase/tools`); titles, channel names and categories are the
  provider's and stay as they are.
- **The user guide's pictures** (`GuideScreenshots`, English and French, in `android/app/src/test/snapshots/guide/`): the
  settings screens with made up categories and devices, shown by `README.md` and `README.fr.md`, compared like the others.
- **Reference screenshots**, half size, committed in `android/app/src/test/snapshots/`: the TV's (English and French)
  and the phone's (English) store screens, and the TV's tab pages as the remote leaves them (`TvScreenshots`: Movies
  with a row focused, the path tab → Down → Down on Movies and on Series (`movies-tab-focused`, `movies-down-1`,
  `movies-down-2`, `series-…`), a category's titles from the tab then Down (`grid-category`, `grid-down-1`), their
  sort chips reached with Up (`grid-sort-chips`) and deep in a long grid (`grid-down-3`), the rows after Back from a
  category's titles, the focus on its See all card (`rows-after-back`), the New movies row's See all card
  (`movies-new-see-all`) and the page it opens with its sort chips (`grid-new`, `grid-new-sort-chips`), a genre's titles (`browse-genre`), Home with the remote in its rows).

The *Android* workflow compares every screenshot with its reference (`./gradlew :app:verifyRoborazziDebug`); at most
0.1 % of the pixels may differ (anti-aliasing, `screenshots/Baselines.kt`). A screenshot that changed fails the run:
the job summary lists them and the **android-screenshot-diffs-<part>** artifact of the part the screenshot ran in (`listed`, `rest`, or `all` when recording; docs/CI.md) holds, for each, the reference, the new
image and their difference. While no reference is committed, the screenshots are recorded, not compared, and the
summary says so.

A change of the interface made on purpose records the references anew, on the working branch, never on `main` or a
tag: run the *Android* workflow by hand on that branch with *record_screenshots* checked
(`gh workflow run android.yml --ref <branch> -f record_screenshots=true`). Its tests must pass; a job of its own,
the only one allowed to write, then commits the new references to that branch (author `ci`, a `noreply` address,
the images' metadata removed). Pull the branch afterwards, and look at the images in the commit before merging it.

Behaviour that a picture does not prove has its own tests: `TvLayoutRegressionTest` (the header's backdrop from the
screen's top and cropped towards its top, no playlist line written in the top bar (Home, Movies, Series, a category's and a
genre's titles: its status only), each row type whole under the header at 960 × 540 dp, the path tab → Down → Down on Movies and
Series with the header on the focused title before its wait, a top bar of tabs, Search and Settings only, a category's
name whole on its line, a category's and a genre's titles with no row of their own above the posters, Down from the
tab on the first poster and never on a sort chip, the order chosen with the Sort chip reached by Up from the first row,
a category's grid five posters a row scrolled by whole rows down and up, and a Movies row about five posters across);
`TvRowsClearOfTheBottomEverySurfaceTest` (on every page with poster rows, the focused card grown by its focus
clear of the 5 % a TV may crop; under a header (Home, Movies, Series, a category's and a genre's titles), the focused
poster and its row inside their list, which reaches that 5 % as Home's does, and a move along a row never moving the rows up or down);
`SeeAllEverywhereTest` (every row of Home, Movies and Series, on a TV and on a phone: See all where the
row can hold more than it shows, opening the grid that starts with the row's titles in its order; the rows without one
named with the reason); `TelevisionFocusTest` (See all opens a category's titles and Back comes back to the same row and card, scrolled as
before; another tab then Movies again shows the rows; Ondo started anew shows the rows).

### Before changing a TV screen (regressions checklist)

1. Run the tests and the screenshots on the branch (the *Android* workflow) before the change: they must pass.
2. Make the change; add or update a behavioural test for what it must keep (bounds, texts, focus), as in
   `TvLayoutRegressionTest`.
3. Run the workflow again. A screenshot that changed: open the **android-screenshot-diffs-<part>** artifacts and look at each difference.
4. Every difference is wanted: record the references anew (*record_screenshots*) and check the committed images.
   One is not: fix the change, never the reference.
5. Check at 960 × 540 dp that each row (its name, its cards and their lines) fits under the header, that the top bar
   shows the playlist's status (an icon and a short time) and no playlist line, and that a category's name reads whole above its titles.
6. Check the path tab → Down → Down with screenshots, on Movies and on Series (`movies-tab-focused`,
   `movies-down-1`, `movies-down-2` and the same for `series`): on the tab, the first row whole under the header and
   no empty area; each Down, the focused card's title in the header at once. The same on a category's titles
   (`grid-category`, `grid-down-1`, `grid-down-3`): the posters right under the header, no row of their own above
   them, five a row, the focused row whole at the top and none cut above it.

## Initial plan

Written before v1, which differs: JSON documents in private storage instead of Room, DataStore and the Android
Keystore, no Hilt, core tests on JUnit 4, fastlane instead of Gradle Play Publisher, and no DASH, FFmpeg
extension, Cast or playback foreground service yet.

To be started once the iPhone / iPad / Mac version is validated and published. Goal: the same app, native,
with no compromise on quality, reusing everything that can be reused (specifications, test suites,
texts, icon, store listing) rather than Swift code.

## 1. Technical choices

| Topic | Choice | Why |
|---|---|---|
| Language / UI | Kotlin, Jetpack Compose, Material 3 (Ondo theme) | current Android standard |
| Targets | Android 8+ phones and tablets (API 26), **Android TV / Google TV** (Compose for TV) | IPTV is mostly watched on TV |
| Playback | **AndroidX Media3 / ExoPlayer** (HLS, DASH, MPEG-TS, subtitles), FFmpeg extension for audio codecs | Android's standard player, PiP, MediaSession |
| Second engine | libVLC Android (LGPL) as a fallback, as on iOS | MKV / AVI / exotic streams |
| Casting | Google Cast (Media3 `CastPlayer`) | native Chromecast |
| Networking | OkHttp + Kotlin coroutines / Flow | |
| Storage | Room (catalogue, guide), DataStore (settings), Android Keystore (passwords) | |
| Images | Coil 3 | equivalent of Nuke |
| Sync | Google Drive *appDataFolder* (optional) instead of iCloud, same JSON format | |
| Injection | Hilt | |
| Tests | JUnit 5 + Turbine (core), Compose UI tests, Roborazzi (screenshots) | |
| CI/CD | GitHub Actions (lint, tests, build), Gradle Play Publisher → Google Play (internal track then production) | |

## 2. Core: `core` (pure Kotlin, no Android)

Faithful port of `IPTVCore`, driven by the **same test files** (`Packages/IPTVCore/Tests/IPTVCoreTests/Fixtures`
and the Swift test cases) to guarantee identical behavior:

- M3U (byte-by-byte parser, `tvg-*` and `catchup*` attributes, `#EXTVLCOPT` headers), XSPF, JSON
- Xtream Codes (tolerant decoding), streaming XMLTV (gzip, window / channel filters)
- Catch-up URLs (default, append, shift, flussonic, Xtream), numbering, EPG matching
  (automatic, suggestions, manual choice), search
- Library: favorites, history, lists, reminders, hidden channels — with the **same deterministic
  merge** (timestamped markers) so that sync stays compatible

## 3. Screens (parity with iOS)

Home, Live TV, Guide (grid + channel guide), Movies, Series, Search (including programmes), Favorites
and lists, Downloads, Settings, Profiles / parental control, Player (channels / guide panel,
restart / rewatch / live, Last Channel, zapping by number including from the remote, tracks,
subtitles, PiP, sleep timer), Multiview (tablet / TV).

Android TV specifics: D-pad navigation, full-screen guide, CH+/CH− keys, digits, "Info",
launch from the home screen (recommended channels).

## 4. Milestones

1. `core` + tests ported from the Swift suite (Linux CI)
2. Phone app: sources, Live TV, Media3 player, guide
3. Movies / series, search, library, profiles, reminders (WorkManager + notifications)
4. Android TV (Compose for TV), multiview, Cast
5. Sync, backup / restore compatible with iOS
6. Google Play listing (texts and screenshots reused), privacy policy (same page), release

## 5. Google Play considerations

- "Unauthorized content / intellectual property" policy: as on the App Store, no channels
  provided and no demo, clear disclaimer; reviewers test with a playlist hosted on the project's site that holds
  only content we have the rights to (site/review).
- Declarations: no data collection (*Data safety* form; builds with Live diagnostics stay in internal testing:
  [RELEASE-ANDROID.md](RELEASE-ANDROID.md), D6), minimal permissions
  (network, notifications, foreground for playback).
