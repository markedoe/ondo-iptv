# Publishing Ondo on Google Play (Android)

**English** · [Français](RELEASE-ANDROID.fr.md)

Building, testing, store listing screenshots, signing and uploading to Google Play are automated
(Gradle + fastlane + GitHub Actions). What remains manual depends on your Google Play account and only has
to be done once. Allow an hour, plus Google's delays (account verification, 14-day closed test for a recent
personal account).

Procedure written on October 13, 2026. Play Console labels change often: when in doubt, follow the Play
Console help, which is authoritative.

## A. Google Play Console account

1. Create the account at <https://play.google.com/console/signup> (one-time registration fee of $25).
   - **Personal account**: identity verification (ID document, phone). For a personal account created
     after November 13, 2023, Google requires a **closed test with at least 12 opted-in testers for
     14 consecutive days** before production can be opened (see E2).
   - **Organization account**: D-U-N-S number required, no mandatory closed test.
2. Turn on 2-Step Verification for the Google account you use.

## B. Create the app in the Play Console

*Home → Create app*:

| Field | Value |
|---|---|
| App name | `Ondo` |
| Default language | English (United States) – en-US |
| App or game | App |
| Free or paid | Free (cannot be changed later) |
| Declarations | check the Developer Program Policies and the US export laws |

The package name is set on the first upload: `com.markedoe.ondo` (debug builds use `com.markedoe.ondo.debug`
and never go to the Play Store).

## C. Upload key and GitHub secrets

Google Play signs the distributed app (**Play App Signing**, mandatory for AABs). You only keep the
**upload key**, which signs the bundle you upload.

### C1. Create the upload key (once, on your computer)

```sh
keytool -genkeypair -v -keystore ondo-upload.jks -alias upload -keyalg RSA -keysize 4096 -validity 10000
```

`keytool` ships with Java (Android Studio includes it). Choose a strong password, and keep the `.jks` file
and its password **outside the repository** (password manager). If the key is lost, it can be reset from
the Play Console (*App integrity*), without republishing the app.

### C2. Service account for the Google Play API

1. *Play Console → Setup → API access* (or *Users and permissions*, depending on the console version):
   follow the link to Google Cloud, create a project if needed and enable the
   **Google Play Android Developer API**.
2. In Google Cloud: *IAM & Admin → Service accounts → Create service account* (`ondo-release`), with no
   Cloud role. In the *Keys* tab, *Add key → JSON*: a JSON file is downloaded.
3. In the Play Console: *Users and permissions → Invite new users*: the service account's address, with
   permissions **for the Ondo app**: *Release apps to testing tracks*, *Manage store presence*, *Release to
   production, exclude devices, and use Play App Signing* (if you want to release to production from
   GitHub).

### C3. Repository secrets

*GitHub → Settings → Secrets and variables → Actions → New repository secret*:

| Secret | Value |
|---|---|
| `ANDROID_KEYSTORE_BASE64` | the `.jks` file in base64: `base64 -i ondo-upload.jks \| pbcopy` (macOS) or `base64 -w0 ondo-upload.jks` (Linux) |
| `ANDROID_KEYSTORE_PASSWORD` | keystore password |
| `ANDROID_KEY_ALIAS` | `upload` (the alias chosen in C1) |
| `ANDROID_KEY_PASSWORD` | key password (often the same) |
| `PLAY_SERVICE_ACCOUNT_JSON` | the whole content of the service account's JSON file |
| `ONDO_DIAGNOSTICS_RELAY` (optional) | the diagnostics relay's `https://` address ([DIAGNOSTICS.md](DIAGNOSTICS.md)), a secret so that the logs mask it; only a run of *Release Android* with *diagnostics* takes it: the one that follows each ordinary build of internal testing, which fails without it, or one by hand |

Never put the `.jks` or the JSON in the repository: `*.jks`, `*.keystore` and `secrets/` are ignored by git
and rejected by the leak guard (`.claude/hooks/leak_guard.py`).

## D. Store listing and declarations (Play Console → *Monitor and improve* / *Policy and programs*)

The store listing (title, descriptions, icon, feature graphic, phone, tablet and TV screenshots, TV banner, in
in the app's seven languages: English, French, Spanish, Portuguese, Chinese, Arabic and Hindi) is uploaded by fastlane from
`fastlane/metadata-android/`; the screenshots are produced by the
Roborazzi tests on every release, in each listing language (`es-419` shows the Spanish ones), and the feature
graphic, in each language too, by `fastlane/creative/render.mjs --tv`. To send the images alone (no build, no text,
no release notes), run *Google Play images* (`play-images.yml`): `upload: no` renders them into the
**google-play-images** artifact to look at first, `upload: yes` sends them. Its commit uses `ERROR_IF_IN_REVIEW`:
while Google reviews something, Google Play refuses it and nothing changes, the review goes on; otherwise the new
images go to Google's review of the listing. The release notes, `fastlane/metadata-android/<language>/changelogs/default.txt`
(500 characters at most, checked by the *Android* workflow and `check_app_store.py`), are sent with every release
that carries the listing (a tag) and with the closed testing release that follows each internal build of a push:
keep every language up to date. The internal build itself goes alone, without notes. A language the listing does not
have yet would make Google Play refuse the release: add it to the listing (a tag) before its release notes. The rest is declared once in the console, in the *Set up your app*
section of the dashboard:

### D1. Privacy policy

URL: `https://markedoe.github.io/ondo-iptv/privacy.html` (the site is published by the *Website* workflow).

### D2. Sign-in details (App access)

*Is any part of your app restricted?* **No**: Ondo has no account, no payment and locks nothing. The Xtream
fields (server, username, password) take the details of the user's own provider, like a playlist address: they
are not a sign-in to Ondo. Do not choose the restricted option: Play then asks for working login credentials
("Missing sign in details"). The app ships no channels and no demo: reviewers test it with the test playlist
hosted on the project's site, `https://markedoe.github.io/ondo-iptv/review/ondo-review.m3u` ([site/review](../site/review/README.md): our own
test channel and series, short excerpts of Blender Foundation films under CC BY), given in the instructions below.

If Play still reports "Missing sign in details" (its checks see the Xtream fields), answer **Yes** and add one set
of instructions: name `Test playlist – no account`, username `No account needed`, password `No password needed`,
and in *Any other instructions*: "Ondo has no accounts and no payments, and ships no channels. On the welcome
screen, tap Add a Playlist, choose M3U link and enter https://markedoe.github.io/ondo-iptv/review/ondo-review.m3u : a test playlist hosted on the
project's own site, with only content we have the rights to (a test channel and series we produce, and short
excerpts of Blender Foundation films under Creative Commons, which end early by design). Every screen of the app can be reviewed with it. The Xtream fields
(server, username, password) are for the user's own provider: Ondo provides no server and no content." Never give
the credentials of a real IPTV subscription.

### D3. Ads

*No, my app does not contain ads.*

### D4. Content rating (IARC questionnaire)

Category: **All Other App Types** (not a game). Answer honestly: no violence, sexuality, crude language,
substances, gambling or location sharing in the app itself. For the question about user-generated or
user-provided content / access to unfiltered content, state that the app plays streams chosen by the user.
Categories whose name looks adult-only are hidden by default (*Show adult categories* setting).

### D5. Target audience

**18 and over**: the content depends on the user's sources. This rules out the Families program
requirements.

### D6. Data safety

Ondo has no server, no account, no analytics, no ads and no crash reporting: all data stays on the device.
Network requests go to the servers the user has entered, and once a week, unless turned off in Settings (*Update awards automatically*), to
GitHub for the public awards file; nothing about the user is sent (see the privacy policy). With a TMDb token the
user entered (or that came by sync), the app also asks TMDb, with that token, for trending titles, backdrops,
people and their credits: like the user's own servers, a service the user set up, asked at the user's request.

- *Does your app collect or share any of the required user data types?* **No.**
- The form then only asks you to confirm. (No Google Cast on Android, unlike the iPhone: nothing to
  declare on that front.)

**Live diagnostics** ([DIAGNOSTICS.md](DIAGNOSTICS.md)) is only in builds that stay in internal testing, and the
form stays as above while no such build leaves internal testing. **If one ever has to** (closed testing included), the
form changes first, with the answers below.

Live diagnostics sends playback events to Ondo's own diagnostics relay, a Cloudflare Worker the developer runs
(`tools/diagnostics-relay`), so the answer would be **Yes**. It is off by default,
turned on by the user with a one-time code for one session, or by the player's "Report a playback problem" for 30 minutes at most, shown on screen the whole time ("Diagnostics on"), and it
ends when Ondo leaves the screen or when turned off; the relay deletes a session's data 24 hours after it started.
Cloudflare runs the relay for the developer (a service provider), so nothing is *shared*. What it sends, and nothing
else:

- the app version and versionCode, the device's manufacturer and model, the Android version and SDK level, whether
  it is a TV, the network type (wifi, ethernet, cellular, VPN), its validation and downstream bandwidth;
- the player's states, buffering and loading with their durations, playWhenReady and isPlaying, positions (playback,
  buffered, ahead), the bandwidth estimate, the formats chosen (MIME type, codecs, bitrate, resolution, frame rate,
  channels, sample rate, language tag), the decoders' names, dropped frames and audio underruns;
- errors as their code names, cause class names and HTTP statuses; the load error policy's, recovery's and the
  source switching's decisions, by kind;
- Java and native memory use every 10 seconds, garbage collections, the device's heat;
- the app's speed: frames drawn, the time a key takes, stalls of the main thread (class and method names), the kind of
  page opened, the launch's and the refreshes' times with how many titles came, slow storage requests by function name,
  pictures and sync sessions counted;
- the titles, categories and playlists' names, how the app sorts and groups them, what is watched and searched for, a
  title's tracks;
- a stream as a hash salted per session with its scheme and extension, the item as such a hash, whether it is live, a
  replay, an episode or a film.

Never a stream or playlist address, a host, a login, a password or a query string. The session id is random
for each session and the salt lives in memory for that session only: neither identifies the device or the user across
sessions, so *Device or other IDs* is not declared. (If Google Play ever asks otherwise, add *Device or other IDs*
with the same answers as Diagnostics.)

The form, in Play Console, App content → Data safety, would then be:

1. *Does your app collect or share any of the required user data types?* **Yes.**
2. *Is all of the user data collected by your app encrypted in transit?* **Yes** (HTTPS only).
3. *Which of the following methods of account creation does your app support?* **My app does not allow users to
   create an account** (or the form's equivalent).
4. *Do you provide a way for users to request that their data is deleted?* **No**: there is no account; the data is
   deleted automatically 24 hours after the session started, as the privacy policy says.
5. Data types: tick **App info and performance → Diagnostics**, and under **App activity**, *App interactions*, *In-app
   search history* and *Other user-generated content* (titles, what is watched, playlists' names). Nothing under Personal
   info, Financial info, Location, Web browsing, Device or other IDs or the others; not *Crash logs* (no crash reporting).
6. *Diagnostics*, and the same for each of *App activity*:
   - *Is this data collected, shared, or both?* **Collected** (not shared).
   - *Is this data processed ephemerally?* **No** (kept 24 hours).
   - *Is this data required for your app, or can users choose whether it's collected?* **Users can choose whether
     this data is collected.**
   - *Why is this user data collected?* **App functionality** and **Analytics** (finding why playback fails).
7. Preview and save.

### D7. Other declarations

News app: **no**. Government, financial and health apps: **no**.
Advertising ID: **no** (the app does not use it). Financial features: **none**.

### D8. Main store listing

Category: **Video Players & Editors** (or *Entertainment*). Contact email address: an address dedicated to
support (public on the store listing). Website: `https://markedoe.github.io/ondo-iptv/`.

## E. First upload and testing

### E1. First bundle

1. *GitHub → Actions → Release Android → Run workflow* (track `internal`, status `draft`): the workflow sends
   the bundle, the listing texts and the screenshots, and creates a draft release on the internal track.
   If Google refuses it because the app has no release yet, download the **ondo-release-bundle** artifact
   (file `app-release.aab`) from the run and upload it in *Internal testing → Create new release* (a run with
   *diagnostics* keeps no artifact).
2. *Play Console → Test and release → Testing → Internal testing*: in *Testers*, create an email list with
   your Google account and save. Then *Releases* → the draft → *Edit* → *Next* → *Save and publish*. Open
   the *Join on Android* link on the phone and install Ondo from Google Play. *Test and release → App
   integrity* shows that Google Play signs the app (Play App Signing); the upload key stays yours.
3. Subsequent releases go out from GitHub by themselves:
   - **a push to `main`**: once the *Android* workflow's short checks are green (Kotlin core tests, lint, debug APK
     and release bundle; the app's unit, Compose and screenshot tests run at night,
     [CI.md](CI.md#short-checks-on-every-push-long-tests-at-night)), *Deliver* sends the build alone (not the
     listing) to **internal testing**, rolled out at once, when `android/` changed (tests left out). Then the same
     job releases the same version code on **closed testing** (`alpha`), status `completed` with the release notes,
     so Google reviews it: closed testing receives the latest ordinary build once any review in progress is over.
     Every commit a push to `main` makes uses `ERROR_IF_IN_REVIEW`: by default a commit cancels the changes in review and
     sends them again, which would restart that review. So, while Google reviews something (closed testing, the
     listing, the Android TV opt-in), Google Play refuses the closed testing release and the *Closed testing* step
     ends with a notice, "closed testing will catch up after Google's review"; *Play catch-up* (every hour) sends
     the newest ordinary build there once the review is over, one update at a time. Any other refusal (a language
     the listing lacks) turns that step red with an error; the internal build stays delivered either way. If Google
     Play also refuses the internal build itself during a review, the run says "internal paused while Google
     reviews closed testing; it resumes automatically": the next push after the review sends one.
     Last, once closed testing has taken the build (right away, or through *Play catch-up* after a review), the run starts a second one of the same commit **with live
     diagnostics**, for internal testing only ([DIAGNOSTICS.md](DIAGNOSTICS.md#the-relays-address)): it has a higher
     version code and takes the ordinary build's place there. About 6 minutes of Linux runner more per build (4 to 7 in
     December 2026), plus under a minute to start it;
   - **a version tag** (`git tag v1.2.0 && git push origin v1.2.0`, the same tag as the App Store, equal to
     `versionName` in `android/app/build.gradle.kts` and `MARKETING_VERSION` in `project.yml`, or the run stops):
     the build **with the listing** goes to **closed testing**, status `completed`, so Google Play sends it for
     review at once. This needs **managed publishing off** (*Publishing overview → Managed publishing*); with it
     on, Google refuses the automatic sending and the run fails, saying so.
   - **Ship**, after each green night (the owner's standing go, CLAUDE.md): the *Ship* workflow (`ship.yml`) creates
     the next version tag itself on the commit the night tested, then starts this workflow from that tag with the
     `internal` track, status `completed` and the listing (`upload`): the build and the listing go up as a push's
     delivery sends them, with `KEEP_PLAY_REVIEW` (every commit asks `ERROR_IF_IN_REVIEW`), so **a review in progress
     is never cancelled or restarted**; the *Closed testing* step then sends the build to closed testing for review,
     or *Play catch-up* does once the review is over. If Google Play refuses even the internal upload during a review,
     the run ends green with a warning and that tag's build stays out: a later Ship run sees that Google Play holds
     no bundle of the run's version code (1000 + run number) and starts this workflow on the tag again, once at most,
     only while closed testing is not behind internal testing's newest ordinary build (the sign of a review going on); a second green run
     without delivery, or a failed run, turns Ship red for a human. Ship also holds Android back when closed testing is
     behind internal testing or Google Play cannot be read. (A tag made by a workflow fires no push, so Ship starts
     the run; a tag you push starts it through its push, on `alpha`, and Ship then only catches up if that run
     delivered nothing.) The build with diagnostics follows Ship's too, of the tag's commit even when `main` has moved
     on. A tag you push goes to closed testing alone, and internal testing keeps the build it has. Ship ships only
     when the long *CI* and *Android* tests passed on that very commit, the version (equal in both apps) is above the
     last tag, the release notes changed in every App Store and Google Play language (`changelogs/default.txt` here),
     something the apps ship changed, and no release queue is busy; App Store Connect blocking Apple does not hold
     Google Play back. Never production. Gates, dry run and recovery: [RELEASE.md](RELEASE.md#d-publish), step 2.
     Ship never writes the release notes nor raises the version: you do, with the work.
   - or *Run workflow* with the desired track.

   The `versionCode` increases on every run (1000 + run number). The `versionName` comes from the tag; a run
   started from a branch keeps the default in `android/app/build.gradle.kts` (currently 1.1.0). After a release,
   raise it with `MARKETING_VERSION` in `project.yml` to the next version.

### E2. Closed test (recent personal account)

*Test and release → Closed testing → Create track*: add at least **12 testers** (email list or Google
Group), send them the opt-in link, and keep them opted in for **14 consecutive days** (if the number drops
below 12, the counter restarts from zero). Ask them to actually use the app (the test playlist, their
own playlists). Then: *Dashboard → Apply for production* and answer the questionnaire about the test.

A version tag publishes to this track by itself (above). By hand: *Run workflow* with the `alpha` track (`alpha`
= closed testing, `beta` = open testing); status `completed` (the default) sends it for review at once, `draft`
leaves it to review and roll out in the Play Console. A push to `main` sends each internal build there too (E1). To
send testers the very bundle internal testing received at once, without a new build, run *Promote Android* with
the ordinary build's version code (the build with diagnostics has taken its place in internal testing, but Google Play still holds it) and the track: it lands there with the release notes, status `completed` (sent for review at once)
by default, or `draft` (*release_status*) to review and roll out in the Play Console. A build with Live diagnostics is
refused ([DIAGNOSTICS.md](DIAGNOSTICS.md#the-relays-address)); the Play Console would not refuse it, so never promote one
there.

### E3. Production

*Production → Create new release* (or the workflow with the `production` track: the release is created as
a draft, to check and send for review in the console). Start that run from the version's `vX.Y.Z` tag,
chosen in *Use workflow from → Tags*: the workflow refuses `production` from a branch, whose bundle would keep
the default `versionName`. It also refuses `production` unless the *Android* workflow passed **on that commit** with
its long job (the app's unit, Compose and screenshot tests): the night's run on `main`, or *Android* started by hand on
the tag (`gh workflow run android.yml --ref vX.Y.Z`); then run it again. The check is in the workflow file of the tag the
run starts from: a tag cut before this change has none, so publish production only from a tag cut after it. Publish production from a bundle built for it
(the workflow with the `production` track), not by promoting a test release. Choose the countries, then *Send changes for
review*. The review takes from a few hours to a few days.

### E4. Android TV

The same app and bundle serve Android TV and Google TV: the manifest declares the TV launcher, the workflow
sends the TV screenshots (`tvScreenshots`, 1920 × 1080) and the TV banner (`images/tvBanner.png`, 1280 × 720),
and the description names Android TV, as Google asks.

1. **Before opting in, try it on your own TV**: the app is not on the TV's Play Store until Google approves it
   for TV. Install the debug build (`com.markedoe.ondo.debug`, next to the Play version) from the
   **android-builds** artifact of the latest *Android* workflow run: on the TV, *Settings → Device Preferences →
   About*, select *Build* seven times, then *Developer options → USB debugging* (or *Network debugging*); on a
   computer on the same network, `adb connect <TV address>` then `adb install app-debug.apk`. Go through every
   screen with the remote only.
2. **Opt in**: *Test and release → Setup → Advanced settings → Form factors → Add release type → Android TV*,
   accept the TV review policy. Google then checks the app against its TV app quality criteria (from a few days
   to a few weeks) and emails the result; the status is under *Android TV* in the app's settings.
3. Until the TV review passes, the phone releases continue as before. If Google refuses the TV version and it
   holds back a phone update, remove the TV release type and opt in again once fixed.

## F. Things to check before the review

- The store listing clearly states that Ondo **does not provide any content** and does not sell
  subscriptions (already in the descriptions and on the app's home screen). Do not use any wording that
  suggests "free" channels or movies: it is the main reason IPTV players get rejected.
- The screenshots show only content we may show: open films with their pictures, used under their licences
  (`fixtures/showcase/CREDITS.md`), and fictional channels. None shows the poster or the brand of another film or channel.
- `targetSdk` = 36: this is the minimum Google Play requires for new apps and updates since
  August 31, 2026. On large screens (≥ 600 dp), Android 16 ignores orientation locks: Ondo does not use
  any.
- Test the debug APK (**android-builds** artifact of the *Android* workflow) on a phone and a tablet:
  adding an Xtream and an M3U playlist, playing a movie with resume, next episode, live, picture-in-picture,
  light and dark theme, rotation, and going back from the player.
- Then install **the internal test release** (the release bundle, shrunk and optimized by R8, which CI only
  assembles without running it) from the Play Console test link, and redo at least: first launch, adding
  a playlist, opening a detail page, playback, going back and reopening the app (playlists and progress
  must be kept). This is the version testers and then the public will use.
- If the app stops, *Settings → About* shows the last crash recorded on the device (addresses and logins left
  out), with the device's memory figures: a photo of it is enough to report it. A restart of the whole device
  during playback is recorded there too, with what was playing: video and audio format, HDR or Dolby Vision,
  decoders, buffer, memory and the device's thermal status (never the address or the title).

## G. What CI does

| Workflow | When | What it does |
|---|---|---|
| *Android* | pushes to `main` and pull requests through its path filter (anything but Apple-only, documentation, website and App Store listing changes: `android/`, `fixtures/`, scripts and workflows run it); every night on `main` and manual (the long job too), where a run by hand applies the same filter to the branch's changes since `main` and the night skips the long job when `main` already passed it ([CI.md](CI.md)) | short, on every push: Kotlin core tests, lint, debug APK and release bundle, listing lengths (below); long, at night and by hand: unit and Compose tests (Robolectric), Roborazzi screenshots compared with the committed references (`verifyRoborazziDebug`; the differences in the job summary and the **android-screenshot-diffs-<part>** artifacts; recorded instead while none is committed), published to the `android-screenshots` branch after the night's run; run by hand on a working branch with *record_screenshots*, it records the references and commits them to that branch (never `main` or a tag, see [ANDROID.md](ANDROID.md#screenshots-and-regressions)); short: lint (`lintRelease`), debug APK and release bundle (**android-builds** artifact), Google Play listing lengths (title 30, short description 80, full description 4000, release notes 500 characters) |
| *TV release check* (`tv-release-check.yml`) | manual | the release APK (shrunk by R8, signed with the debug key) on an Android TV emulator, driven with the remote's keys (`.github/scripts/tv_drive.py`): first launch, an Xtream playlist added from a made-up panel (small, large or huge catalogue; a wrong password first if asked), every tab, then the paths chosen, each from a fresh start, on streams made with ffmpeg (rows: the remote along the Movies tab's rows of posters, filmed; settings, search, details, player, guide, mylist, playlists, restore, browse, sync, keyboard, bitrate: a movie at a 4K film's bitrate beside the catalogue, crash). A crash, an ANR or Android ending the app fails the run, and so do a path the remote cannot finish and Back from a page of Settings that does not land on the row that opened it. It asks for a TV box's memory limit (`heap-size`), applied only when the emulator lets adb run as root, which the Android TV image usually does not: the limit in force is printed (`.github/scripts/tv_heap_limit.sh`). Screenshots, logcat, exit reasons, memory use and R8's mapping are kept as an artifact |
| *TV audio switch check* (`tv-audio-switch.yml`) | manual | the release APK on an Android TV emulator: films with two audio languages made with ffmpeg (`.github/scripts/audio_switch_films.sh`: AAC + AC-3 5.1, AAC + AAC, AAC + AAC 5.1, 48 + 44.1 kHz), the language changed with the remote's audio key (path `audioswitch` of `tv_drive.py`), after a run that only opens and closes the panel. Before and twice after the switch: the pictures the app counts lost, the video frames SurfaceFlinger presented and their gaps, UI jank (gfxinfo), the CPU of each of the app's threads and the log's skipped frames; how late the film ends tells the speed. Many more of them after the switch, or a later end, fail the run. The table is in the run's summary; screenshots, the app's problem reports, AudioFlinger and logcat are kept as an artifact |
| *Release Android* | `v*` tag (closed testing, listing, sent for review), *Deliver* after a green push (internal testing, build alone, then closed testing) or manual | refuses `production` outside a `v*` tag or without the *Android* long job passed on the commit, checks that the tag equals the apps' version, checks that the five secrets are set and that the demo playlist answers, tests, screenshots copied into the store listing, bundle signed with the upload key (the same app on every track: no beta badge in any edition), **ondo-release-bundle** artifact (not with *diagnostics*), upload to Google Play with R8's mapping file (crashes in Android vitals show the app's own names and lines), the store listing and release notes (`listing: skip`: the build and its release notes alone, the listing under review untouched); after an internal build Google Play took, the same version code on closed testing, `completed` with the release notes (a review in progress gives a notice and *Play catch-up* follows up, any other refusal turns that step red; the internal build stays delivered) |
| *Promote Android* | manual | releases an ordinary build internal testing received on closed (`alpha`) or open (`beta`) testing with the release notes, `completed` (sent for review) or `draft` (*release_status*), without a new build (a build with Live diagnostics is refused); a push to `main` does this for closed testing by itself, and a `vX.Y.Z` tag sends a new build there |
| *Play catch-up* (`play-catchup.yml`) | every hour, manual (*dry_run*: says what it would do) | waits when a run of the `release-android` group is waiting (never pushes it out), reads the internal and closed testing tracks and the bundles Google Play holds inside an edit it deletes, and when internal testing received a newer ordinary build (the one with diagnostics that holds its place since is passed over), checks the review playlist and releases it on closed testing, `completed` with the release notes, committed with `ERROR_IF_IN_REVIEW`: a review in progress gives a notice and the next hour tries again; any other refusal fails the run. With nothing to release, or once it is released, starts the build with diagnostics internal testing misses (two tries in all per ordinary build) |
| *Google Play images* (`play-images.yml`) | manual (*languages*: listing languages or `all`, default the six beyond English and French; *upload*: `no` by default) | renders the listing screenshots (`PlayStoreScreenshots`) in each language asked for, puts them with the feature graphic, TV banner and icon of `fastlane/metadata-android/<language>/images` (no metadata in the PNGs), **google-play-images** artifact; with `upload: yes`, in the `release-android` group, sends those images alone (`fastlane android listing_images`: no build, no track, no text, no release notes; an image already on Google Play is not sent again), committed with `ERROR_IF_IN_REVIEW`: during a review in progress, Google Play refuses it, nothing changes and the run fails saying so; otherwise the images go to Google's review of the listing |
| *Google Play status* | manual | read only: tracks and releases, bundles Play holds, store listing (lengths, number of images of each kind, TV screenshots and banner included), testers' Google Groups, countries, in-app products (the tips `tip_small`, `tip_medium`, `tip_large` of `Tips.kt`, read from the one-time products API and the legacy in-app products API: each product's state, purchase options, prices, listing title per language, and the tips Play lacks), the last week's reviews (count and stars), APKs generated from the latest bundle, crashes and ANRs (Reporting API, to be enabled in the service account's Google Cloud project). Opens an edit and deletes it, never commits it; the log holds no address, e-mail or review text. The review of changes and the Android TV review are in no API |
| *Google Play tips* (`play-tips.yml`) | manual (*action*: `status` by default, or `create`) | `status`: read only, the in-app products as *Google Play status* shows them and what each tip still lacks. `create`: creates or completes the tips `tip_small`, `tip_medium`, `tip_large` from `fastlane/tips.json` with the one-time products API: one purchase option `buy` (legacy compatible, the app reads a single offer), a listing in every Play listing language (the apps' own names and a description), 1.99, 4.99 or 9.99 EUR (tax included) in every euro region and Play's conversion elsewhere and in the new regions (`convertRegionPrices` takes a price without tax: the French price without its 20 % VAT, so other regions follow it as Apple equalizes from its France base), then activates the option. Idempotent: a tip already right is left alone, nothing is deleted, and an update keeps what Play Console set on the `buy` option (tax and compliance settings, offer tags). Needs the developer account's **payments profile** (Play Console → Settings → Payments profile), which no API can set or read: without it the run says so and stops. Same `release-android` queue |
