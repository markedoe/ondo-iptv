# Ondo

**English** · [Français](README.fr.md)

[![CI](https://github.com/markedoe/ondo-iptv/actions/workflows/ci.yml/badge.svg)](https://github.com/markedoe/ondo-iptv/actions/workflows/ci.yml) [![Android](https://github.com/markedoe/ondo-iptv/actions/workflows/android.yml/badge.svg)](https://github.com/markedoe/ondo-iptv/actions/workflows/android.yml) [![Security](https://github.com/markedoe/ondo-iptv/actions/workflows/security.yml/badge.svg)](https://github.com/markedoe/ondo-iptv/actions/workflows/security.yml) [![License: FSL-1.1-MIT](https://img.shields.io/badge/license-FSL--1.1--MIT-blue.svg)](LICENSE)

IPTV player for **iPhone / iPad**, **macOS** and **Android** (phones, tablets and Android TV) — movies, series and live TV —, native on each
platform (Swift / SwiftUI, Kotlin / Jetpack Compose). It runs on iOS / iPadOS 17, macOS 14 and Android 8.0
(API 26) or later. Design and roadmap: [docs/PLAN.md](docs/PLAN.md), Android version:
[docs/ANDROID.md](docs/ANDROID.md).

> Ondo is **only a player**: it does not host, provide or sell any content, channel, playlist or IPTV
> subscription. It plays the sources that users add themselves and are allowed to watch.

> **New here?** [What Ondo does, and where to find it](#what-ondo-does-and-where-to-find-it), with pictures ·
> [Test it on Android](#test-ondo-on-android)

> Feedback and bug reports are welcome in the [issues](https://github.com/markedoe/ondo-iptv/issues).

## Screenshots

A screenshot catalogue of open films and fictional channels (`fixtures/showcase`), taken by CI each time the
interface changes.

<p align="center">
  <img src="https://raw.githubusercontent.com/markedoe/ondo-iptv/appstore-screenshots/en-US/01-home-iphone-max.png" width="200" alt="Home on iPhone">
  <img src="https://raw.githubusercontent.com/markedoe/ondo-iptv/appstore-screenshots/en-US/02-movie-iphone-max.png" width="200" alt="A movie page on iPhone">
  <img src="https://raw.githubusercontent.com/markedoe/ondo-iptv/appstore-screenshots/en-US/03-series-iphone-max.png" width="200" alt="A series page on iPhone">
</p>
<p align="center">
  <img src="https://raw.githubusercontent.com/markedoe/ondo-iptv/appstore-screenshots/en-US/01-home-ipad-13.png" width="410" alt="Home on iPad">
  <img src="https://raw.githubusercontent.com/markedoe/ondo-iptv/appstore-screenshots/mac/en-US/01-home-mac.png" width="410" alt="Home on the Mac">
</p>
<p align="center">
  <img src="https://raw.githubusercontent.com/markedoe/ondo-iptv/android-screenshots/play/en-US/phoneScreenshots/01-home.png" width="200" alt="Home on Android">
  <img src="https://raw.githubusercontent.com/markedoe/ondo-iptv/android-screenshots/play/en-US/phoneScreenshots/02-movie.png" width="200" alt="A movie page on Android">
  <img src="https://raw.githubusercontent.com/markedoe/ondo-iptv/android-screenshots/play/en-US/phoneScreenshots/05-live.png" width="200" alt="Live TV on Android">
</p>
<p align="center">
  <img src="https://raw.githubusercontent.com/markedoe/ondo-iptv/android-screenshots/play/en-US/tvScreenshots/01-home.png" width="410" alt="Home on Android TV">
  <img src="https://raw.githubusercontent.com/markedoe/ondo-iptv/android-screenshots/play/en-US/tvScreenshots/02-movie.png" width="410" alt="A movie page on Android TV">
</p>

## What Ondo does, and where to find it

On Android (phone, tablet, TV) and on iPhone, iPad and Mac. Names in **bold** are those shown in the app; the Apple app
writes some of them with capitals (Row Order, My Selections). The same help is in the app: **Settings → Help**.

[Where to find it](#where-to-find-it) ·
[Playlists](#playlists) ·
[Categories](#categories-choose-what-you-see) ·
[Rows and carousel](#rows-and-carousel-arrange-your-screens) ·
[My selections](#my-selections-rows-of-your-own) ·
[Sync](#sync-your-devices) ·
[Profiles](#profiles-and-children) ·
[My List](#my-list-collections-and-watched-titles) ·
[Find a title](#find-a-title) ·
[Languages, subtitles, quality](#languages-subtitles-and-quality) ·
[In the player](#in-the-player) ·
[Live TV](#live-tv-and-guide) ·
[TMDb](#tmdb-ratings-photos-and-trends) ·
[Problems](#when-something-does-not-work) ·
[Your data](#your-data)

### Where to find it

| I want to… | Where |
|---|---|
| Add or change a playlist | Settings, **Add a Playlist** (Apple: **Manage Playlists**) |
| Hide a language, a country, a style or a category | Settings, **Languages and categories**, or the filter button of Movies, Series and Live TV (on a TV, Live TV only) |
| Move or hide a row, hide Home's carousel | Settings, **Row order** |
| Make a row of my own (Comedy from the 90s…) | Settings, **My selections** |
| Have the same thing on all my devices | Settings, **Sync on this network** |
| Add a person or a child | The round avatar at the top right, or Settings, **Profiles** (Apple) |
| Choose the sound and subtitle languages | Settings, **Player** |
| Move subtitles that come too early or too late | In the player, **Subtitles → Subtitle sync** |
| Hide the movies already watched | Settings, **Hide watched movies** |
| See one title once instead of its 4K, HD… copies | Settings, **Group versions** (on by default) |
| Change the language of the app | Settings, **App language** |

### Playlists

- **Add one**: an M3U link, a file, or an Xtream Codes login (server, username, password) from your provider.
- **Several playlists**: tap one in the list of playlists to switch to it.
- **Update**: the round arrow at the top of Settings on an Android phone or tablet; **Refresh** beside the playlist on a TV,
  in its menu on Apple. **Automatic refresh** (Apple: **Auto refresh**, behind the pencil beside the playlist) does it every 6 or 12 hours, every day (default), every week, or only when you ask. Nothing is updated while a
  film plays: the update waits for the end.
- **On iPhone, iPad and Mac**, the pencil beside a playlist also changes its TV guide addresses, the guide's time shift and
  the live stream format.

### Categories: choose what you see

<p align="center">
  <img src="android/app/src/test/snapshots/guide/en-US/categories-tv.png" width="560" alt="The categories on a TV: languages and countries with their switches">
  <img src="android/app/src/test/snapshots/guide/en-US/categories-phone.png" width="190" alt="The categories on a phone, with the styles and a word to hide">
</p>

Open **Settings → Languages and categories**, or the filter button on Movies, Series and Live TV (on a TV, only
Live TV has one: **Categories**). You can hide, from the widest to the finest:

1. **A language or a country.** Many providers start their categories with a code (`|PT|`, `FR:`…). Turning a code off hides
   all its categories, and the titles and channels that carry that code in their own name. Categories the provider adds later
   follow the same rule.
2. **A style**: Manga & anime, Children, Animation, Documentaries, Sport, Horror, Music, or a **word to hide** of your own
   (Bollywood…). Only the names of categories count, not the genre of each movie.
3. **One category at a time**, for Movies, Series and Live TV separately. **Show all** and **Hide all** do the whole list;
   the search field finds a category by name.

The first time a playlist has many languages, Ondo offers to **keep only** yours. Languages, styles and words count for every
playlist. What you hide also disappears from Home and Search, it belongs to your profile, and you can show it again at any
time: nothing is deleted.

- **Adult categories** (Android): hidden everywhere until **Show adult categories** is on. Apple: see
  [Profiles](#profiles-and-children) for the locks.
- **Order of the categories**: in **Row order**, below. The names of the categories are your provider's and cannot be changed.
- **Channels one by one** (iPhone, iPad, Mac): press and hold a channel, or right-click it, to hide, rename or renumber it.
  Settings, **Hidden Channels** brings it back.

### Rows and carousel: arrange your screens

<p align="center">
  <img src="android/app/src/test/snapshots/tv/en-US/row-order-carousel-off.png" width="560" alt="Row order on a TV, Home’s carousel hidden">
  <img src="android/app/src/test/snapshots/guide/en-US/selection-phone.png" width="190" alt="A new selection and its tags on a phone">
</p>

**Settings → Row order** has one list for Home, one for Movies and one for Series.

| | Phone, tablet, Mac | TV |
|---|---|---|
| Move a row | drag it by its handle | OK to pick it up, Up and Down, OK to put it down (Back cancels) |
| Hide a row | its switch | its switch |
| Start again | **Default order** | **Default order** |

- **Home's carousel** has its own switch, first under Home. Without it, Home starts at its first row.
- A new category from your provider goes to the end; one that disappears finds its place again if it comes back.
- The carousel shows recent releases only (movies of the last 90 days, series with an episode in the last 30), never a title
  already watched, and changes every day. It hides when nothing came out.

### My selections: rows of your own

**Settings → My selections → New selection**. Choose tags (genres, awards, decades, styles), the tabs where the row shows
(Home, Movies, Series) and a name if you like. A title needs one of the tags, or every one of them with **All tags**.

The row is a new pick every day, the titles already watched last; **See all** opens all of them. It moves and hides in
**Row order** like the others.

### Sync your devices

<p align="center">
  <img src="android/app/src/test/snapshots/guide/en-US/sync-tv.png" width="560" alt="Sync turned on on a TV, with two devices synced">
  <img src="android/app/src/test/snapshots/guide/en-US/sync-phone.png" width="190" alt="The same setting on a phone">
</p>

Ondo has no account. Your devices talk directly to each other at home, and nothing goes through the internet.

**To turn it on**

1. Connect the devices to the same home network (Wi-Fi or cable).
2. On each one, turn on **Settings → Sync on this network**. A new Android device with no playlist can do it from the welcome
   screen: it then receives yours. On a new iPhone, iPad or Mac, add a playlist or restore a backup first.
3. Keep Ondo open on both. Under the setting, each device shows **Synced at** with the time.

Changes then go across within about a minute. Without Ondo open on both sides, they wait for the next time.

**At least one Android device is needed**: two Apple devices sync through an Android TV, phone or tablet, not with each other.

| Kept the same everywhere | Stays on each device |
|---|---|
| Playlists, with their logins | Playlists imported from a file |
| Profiles | Profile PINs, "Always open this profile" |
| My List and collections, shared ones too | Sound and subtitles chosen for each title, and their languages |
| Where you stopped, what is watched | Buffer, subtitle size, the other player settings |
| Row order, hidden carousel, My selections | Hidden or renamed channels, category locks (Apple) |
| Hidden categories, languages and styles, per profile | Reminders |
| TMDb token, keys of the subtitle services | Posters kept on the device |

**If a device is not found**: check that Ondo is open on both, that the setting is on for both, and that neither is on a guest
network (many keep devices apart) or on mobile data. On iPhone, iPad and Mac, also allow Ondo under Privacy & Security, Local
Network, in the system's settings.

**Turn it on at home only**: logins and keys are not encrypted on the network. Details: [docs/SYNC.md](docs/SYNC.md).

### Profiles and children

<p align="center">
  <img src="android/app/src/test/snapshots/guide/en-US/profiles-phone.png" width="190" alt="Three profiles on a phone: one with a PIN, one for children">
</p>

The round avatar at the top right changes profile and adds one: a name, a color, an avatar, and a PIN of 4 to 8 digits if you
like. **Always open this profile** skips the question at launch.

| Each profile has its own | Shared by everyone |
|---|---|
| My List, collections, history and resume points | Playlists |
| Hidden categories, languages and styles | TMDb token, subtitle keys |
| Row order, carousel, My selections | Buffers, subtitle size |
| Sound and subtitle languages | Collections **Shared with all profiles** |

- **Kids profile**: never shows adult categories. Once a parent's PIN is set, Settings ask for it. Set one: without any PIN,
  nothing protects the settings.
- **Parental control** (iPhone, iPad, Mac): Settings, **Parental Control** locks the categories you choose behind a PIN;
  locked ones are left out of Home, Search and My List.

More: [docs/PROFILES.md](docs/PROFILES.md).

### My List, collections and watched titles

- **My List**: the button on a movie's or a series' page; for a channel, press and hold it. On a TV, hold OK on a poster or a
  channel.
- **Collections**: groups of your own (Weekend, Holidays…), with **Collection** on a title's page. Find them in My List.
- **Continue Watching** (on Home, **Movies in Progress** and **Series in Progress**): to take a title out of the row, press and hold its card (hold OK on a TV).
- **Watched**: a check mark shows on the poster. **Mark as watched** and **Mark as unwatched** are on the title's page, for one
  episode or a whole season too. **Hide watched movies** leaves watched movies out of the lists; Search and My List keep them.

### Find a title

- **Search** (the magnifying glass): movies, series, channels, actors and directors. Its filters keep a range of years, or a
  festival or a ceremony.
- **Sort** a category by playlist order, name, date added, release date or rating.
- On a title's page, tap an actor, a director, a genre, the year or an award to see the titles that share it.
- **See all** at the end of a row opens all of its titles.

### Languages, subtitles and quality

<p align="center">
  <img src="android/app/src/test/snapshots/tv/en-US/subtitle-sync.png" width="560" alt="Subtitle sync in the player of a TV">
  <img src="android/app/src/test/snapshots/guide/en-US/languages-phone.png" width="190" alt="The sound and subtitle languages on a phone">
</p>

- **Your languages**: Settings, Player, **Audio language** and **Subtitle language**, for each profile.
- **Your choices are kept**: the sound or subtitles chosen during an episode are used for the next ones, and kept for a film.
- **Versions**: when the playlist has the same title several times (4K, HD, another language), its page shows them as badges.
  The one that plays first follows your languages, then your screen: 4K on a 4K screen, 1080p on a 1080p screen or projector.
  Another one is a tap away. Details: [docs/VERSIONS.md](docs/VERSIONS.md).
- **Late or early subtitles**: **Subtitles → Subtitle sync**, while the film plays. Text after the voices: **Earlier**; before
  them: **Later**. It is kept for that film or episode.
- **Missing subtitles**: **Subtitles → Search online…** (Apple: **Find Subtitles Online…**), with your own key for OpenSubtitles, SubDL or SubSource, or with
  Addic7ed without a key (to turn on in **Settings → Subtitle services**, on Apple
  **Online Subtitles**).

### In the player

| | Phone and tablet (Android) | TV |
|---|---|---|
| Show the controls | tap | OK |
| Pause | double-tap the middle | OK |
| Back or forward 10 s | double-tap a side, again for 10 more | Left or Right, again for 10 more |
| Move further | the progress bar | Up to the progress bar, then Left or Right, held to go faster |
| Brightness, volume | slide on the left, on the right | the TV's remote |
| Play twice as fast | hold a finger on the video | **Speed** |
| Fill the screen | spread two fingers | **More → Aspect ratio** |
| Change channel | **Channels** | Up and Down, the channel keys or the numbers |

- **More** also has the subtitle size (Android), the **sleep timer** and the stream statistics.
- **At the end of an episode**, the next one starts on its own unless you decline.
- **On a big screen**: AirPlay and Chromecast from an iPhone or iPad, AirPlay from a Mac. Picture-in-picture on phones, tablets
  and the Mac. **Multiview** (iPad, Mac) shows up to four channels.

### Live TV and guide

<p align="center">
  <img src="https://raw.githubusercontent.com/markedoe/ondo-iptv/android-screenshots/play/en-US/tvScreenshots/06-guide.png" width="560" alt="The TV guide on a TV">
  <img src="https://raw.githubusercontent.com/markedoe/ondo-iptv/android-screenshots/play/en-US/phoneScreenshots/05-live.png" width="190" alt="Live TV on a phone">
</p>

- Live TV opens on the channels in My List.
- **TV guide**: the calendar button. Open a programme to come and set a **reminder**: a notification arrives a few minutes
  before.
- **Replay**, when your provider keeps an archive: **Play replay** on a past programme, **Restart** on the one on now, then
  **Back to live**.

### TMDb: ratings, photos and trends

With your own token from themoviedb.org (account → Settings → API, **API Read Access Token**), pasted in **Settings → TMDb**,
Ondo adds the Trending row, the ratings, the photos of the cast, the summaries in your language and the full list of an
actor's titles in your playlist. Ondo checks the token before saving it, and sync takes it to your other devices: no need to
type it on the TV.

### When something does not work

| What happens | What to do |
|---|---|
| A stream does not start | Read the message: it says whether the provider, the network or the format is at fault. Most providers allow one or two streams at a time. |
| A film stops or freezes | Ondo opens it again where it was. If it lasts, try a longer buffer (Settings, **Buffer for movies & series**) or another version of the title. |
| Long cuts from the provider, on Android | **Film reserve on external storage** keeps more of the film ahead, on a microSD card or a USB drive. Off by default: it wears them out. |
| Films move in small jerks on a TV (Android 11 or earlier) | Settings, Player, **Match the film's frame rate**. From Android 12, this is a setting of the TV. |
| A title is missing | Look in **Languages and categories**: its category may be hidden. Then **Hide watched movies**. |
| Not sure where it comes from | In the player, **More → Report a Problem…** makes a report with no address, login or title, to share or send in an [issue](https://github.com/markedoe/ondo-iptv/issues). |

Issues are public: never write your provider's address, username or password there.

### Your data

- No account, no ads, no analytics. Playlists, history and settings stay on your devices.
- **Backup** (iPhone, iPad, Mac): **Settings → Export Backup…** and **Restore Backup…**. The file holds your logins: keep it
  private.
- **Clear Cache** (iPhone, iPad, Mac) removes posters and pages kept on the device, never your lists.

Privacy policy: <https://markedoe.github.io/ondo-iptv/privacy.html>.

The full list of features, platform by platform: [docs/FEATURES.md](docs/FEATURES.md).

## Test Ondo on Android

Testers are welcome, on a phone, a tablet or a TV. It takes two minutes, with the same Google account at each step:

1. Sign in to Google, then join the group (*Join group*): <https://groups.google.com/g/ondo-beta-testers/about>
2. Accept the test: <https://play.google.com/apps/testing/com.markedoe.ondo>
3. Install the app: <https://play.google.com/store/apps/details?id=com.markedoe.ondo> (the page opens once the test is
   accepted)

Please stay in the test for at least 14 days, open Ondo now and then, and tell us what works and what does not in the
[issues](https://github.com/markedoe/ondo-iptv/issues). They are public: never write your provider's address, username or
password there. Ondo comes with no channels; to try it without a subscription, add this test playlist:
`https://markedoe.github.io/ondo-iptv/review/ondo-review.m3u`

## Languages

The apps (iPhone, iPad, Mac and Android) are available in seven languages, picked from the device settings, or
for Ondo alone from the system's per-app language setting. **Settings → App Language** opens it: Ondo's page in
the Settings app (iPhone, iPad), System Settings → General → Language & Region, where Ondo is under Applications
(Mac), or Ondo's language page (Android 13+). Below Android 13, which has no per-app setting, it opens the
device's languages:

| Language | Apple (`App/Resources/Localizable.xcstrings`) | Android (`android/app/src/main/res/`) |
|---|---|---|
| English (development language) | `en` | `values/` |
| French | `fr` | `values-fr/` |
| Spanish | `es` | `values-es/` |
| Portuguese (Brazilian wording) | `pt` | `values-pt/` |
| Chinese (Simplified) | `zh-Hans` | `values-zh-rCN/` |
| Arabic (right to left) | `ar` | `values-ar/` |
| Hindi | `hi` | `values-hi/` |

Every text of a new feature is translated into all seven languages in the same change, plural forms included.
CI enforces it: `check_translations.py` fails on a missing Apple translation or one whose placeholders (`%@`,
`%lld`) or plural forms differ, Android lint on a missing Android one, and `TranslationFormatsTest` on an Android
translation that cannot be formatted. The store listings, the website and this documentation are in English and
French.

## Structure

```
App/                    SwiftUI app (single iOS + macOS target)
AppTests/               App unit tests
UITests/, MacUITests/   UI tests and App Store screenshots (iPhone and iPad, Mac)
Packages/IPTVCore/      Business logic (Foundation and the system zlib, tested on Linux and macOS)
android/app/            Android app (Jetpack Compose, Media3)
android/core/           Business logic in pure Kotlin (port of IPTVCore, same test cases)
fastlane/               App Store and Google Play publishing, listings of both stores
funding/                Support pages on Stripe, per app (docs/FUNDING.md)
docs/                   Plan, Android version, features (versions, profiles, sync…), publishing, CI, support pages
site/                   Website (GitHub Pages): home, support, privacy
tools/                  Awards data generator, playback lab
project.yml             XcodeGen project
```

## Building

Requirements: Xcode 26 (used by CI and releases) and [XcodeGen](https://github.com/yonaskolb/XcodeGen).

```bash
brew install xcodegen
xcodegen generate
open Ondo.xcodeproj
```

Choose the **Ondo** scheme, then an iPhone (simulator or device) or **My Mac**. For a device, select your
signing team in the *Signing & Capabilities* tab.

A Debug build (the default) includes the TestFlight edition's downloads (`#if TESTFLIGHT_DOWNLOADS || DEBUG`);
the App Store edition is a Release build without `TESTFLIGHT_DOWNLOADS` ([docs/RELEASE.md](docs/RELEASE.md)).

### Dependencies

Apple:

- [IPTVCore](Packages/IPTVCore) (this repository)
- [VLCKit](https://code.videolan.org/videolan/VLCKit) 3.6 (LGPL 2.1) via
  [vlckit-spm](https://github.com/tylerjonesio/vlckit-spm), for the formats AVFoundation does not support.
- [Google Cast SDK](https://developers.google.com/cast) 4.8 (iPhone/iPad) via
  [google-cast-sdk](https://github.com/SRGSSR/google-cast-sdk), to cast to Chromecast. Unlike the others, the
  SDK is proprietary: Google's, under Google's terms.
- [Nuke / NukeUI](https://github.com/kean/Nuke) 12 (MIT), loading and caching of logos and posters.

Android (`android/gradle/libs.versions.toml`), all under the Apache 2.0 licence:

- [AndroidX Media3](https://developer.android.com/media/media3) 1.11 (ExoPlayer, HLS, MediaSession), the player.
- [Jetpack Compose](https://developer.android.com/compose) (BOM 2026.09), Material 3, Navigation, Lifecycle.
- [WorkManager](https://developer.android.com/topic/libraries/architecture/workmanager) 2.12, programme
  reminders.
- [Coil](https://github.com/coil-kt/coil) 3.6, loading and caching of logos and posters.
- [OkHttp](https://github.com/square/okhttp) 5.5, network requests.
- [kotlinx.coroutines](https://github.com/Kotlin/kotlinx.coroutines) 1.11 and
  [kotlinx.serialization](https://github.com/Kotlin/kotlinx.serialization) 1.12.

Core tests:

```bash
cd Packages/IPTVCore && swift test
```

### What CI checks beyond unit tests

Which workflow runs when, what decides the jobs a change runs, and the CI's costs: [docs/CI.md](docs/CI.md).

Some defects only show up in real conditions, where tests on simulated data cannot see them:

- **Adding a playlist end to end** (`AppTests/PlaylistOverHTTPTests.swift`, UI test
  `testAddingAPlaylistByURL`): a real local HTTP server, a redirect, the "player" identity sent to servers,
  HTTP errors, and an Xtream panel that decodes like PHP. A password with `+ / & =` must arrive intact.
- **Resume on a real stream** (`ResumePlaybackTests`): playback starts at the saved position, a pause made
  while the film opens stays paused, and the beginning of the film never overwrites the resume point.
- **Plain HTTP allowed everywhere** (`AppTransportSecurityTests`, `NetworkSecurityConfigTest` on Android).
- **Shipped configuration** (`ShippedConfigurationTests`): Chromecast discovery, lock screen audio, export
  compliance question, privacy manifest.
- **Scripts** (`.github/scripts/check_*.py`, runnable locally): texts translated into every language, a privacy
  manifest covering the APIs used by the shipped code, Mac sandbox entitlements, the same awards data in both
  apps, repository neutrality (no other IPTV app named, IPTV never called free, fictional channels in tests),
  and the App Store edition: no download code or dormant feature, no private API, never "beta", the tips in every
  edition, a listing and review notes App Review accepts (also checked on every change and before each release).
- **Release builds of the App Store edition** (iOS and macOS, in the job *Build iOS + macOS (Debug, App Store
  edition)*, beside the macOS debug build and its launch): the `#if DEBUG` code and the TestFlight edition's downloads
  (`#if TESTFLIGHT_DOWNLOADS || DEBUG`) are left out, as in the build that is submitted.
- **Playback lab** (`tools/playback-lab`, when the VLC engine or the playback code changes): libVLC, the library
  of the VLC engine, plays generated streams from a provider that misbehaves on purpose; freezes, film start
  and seek times, the resume position and the app's freeze verdict are checked against limits.
- **Release build on an Android TV emulator** (*TV release check*, run by hand): the R8 build driven with the
  remote's keys against a made-up Xtream panel, from adding a playlist to the player, the guide, sync and a movie
  at a 4K film's bitrate; a crash, an ANR or Android ending the app fails it. A TV box's memory limit is asked
  for, applied when the emulator allows it; the limit in force is printed.
- **Mutation testing** of the Kotlin core, once a week (Pitest): small bugs are planted in the code and those
  no test catches are reported; it does not fail the build.
- **Before each release**: the test playlist that Apple's and Google's reviewers use, hosted on the project's
  site ([site/review](site/review/README.md)), must answer: its streams and its guide, from our own site and a
  short list of hosts of open films (`check_review_playlist.py`).

## Android

Requirements: JDK 17+ and the Android SDK (Android Studio). Open the `android/` folder in Android Studio, or
from the command line:

```bash
cd android
./gradlew -p core test                 # Kotlin core
./gradlew :app:testDebugUnitTest       # unit and Compose tests (Robolectric)
./gradlew :app:recordRoborazziDebug    # + Google Play listing screenshots
./gradlew :app:assembleDebug           # debug APK
```

To test the app on a phone without Google Play, install the debug APK from the **android-builds** artifact
of the latest *Android* workflow run. Publishing to Google Play: [docs/RELEASE-ANDROID.md](docs/RELEASE-ANDROID.md).

## Secrets and privacy

The repository is public: publishing keys live only in GitHub secrets ([docs/RELEASE.md](docs/RELEASE.md),
[docs/RELEASE-ANDROID.md](docs/RELEASE-ANDROID.md)).
A guard blocks secrets and personal data before any commit: a Claude Code hook (`.claude/settings.json`), a
git hook (`git config core.hooksPath .githooks`) and CI (`.claude/hooks/leak_guard.py` + gitleaks on the
whole history).

## Support the project

Ondo has no ads and no tracking. If you find it useful, you can support its development
[once, with the amount you choose](https://buy.stripe.com/00w14n5x6gc12kO6qL5Rm06), or every month: [€3](https://buy.stripe.com/aFaeVd0cM8Jz6B4aH15Rm02), [€5](https://buy.stripe.com/6oU3cve3C9NDe3wg1l5Rm04) or [€10](https://buy.stripe.com/dRm4gzaRqf7XcZs2av5Rm00).
By card, Apple Pay or Google Pay, without creating an account. Inside the apps, money goes only through the App
Store and Google Play, as their rules require: the apps link to no other way to pay.

## License

[Functional Source License 1.1, MIT Future License](LICENSE) (FSL-1.1-MIT). You may use, study, modify and
share Ondo for any purpose except offering a competing commercial product or service built on it; two years after
each version is published, that version is also available under the MIT license. Versions published before this
change remain under the MIT license.
