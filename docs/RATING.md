# Rating Ondo (App Store and Google Play)

**English** · [Français](RATING.fr.md)

Ondo asks for a rating the way both stores recommend: rarely, at a natural pause, and only through the system's own
prompt. There is no "Do you like Ondo?" question of its own, no reward and no dialog of ours: Apple's guideline 5.6.1
disallows custom review prompts and Google Play forbids asking anything before its card.

## When the prompt may show

The apps ask the system (SwiftUI `requestReview` on iPhone, iPad and Mac; Google Play's In-App Review API on Android
phones and tablets) only when all of this holds; the system then decides whether its prompt shows (Apple: at most three
times in 365 days; Google Play: its own quota).

- The viewer is back on a page, for two seconds, after a film or an episode was watched to the end: never at launch,
  never during playback (picture in picture and multiview included), never during onboarding.
- The viewer is engaged: at least **5 titles** watched to the end, the first one at least **7 days** ago, and the
  playlist in use loads.
- Never in a **Kids** profile (its titles are not counted either), never after a playback error.
- At most **once per version** of the app, and at least **120 days** between two asks.
- Never on a **TV**. Google's In-App Review works on TVs with Google TV only, not on every Android TV, and a card in
  front of the remote is not worth the risk.

The rules are one small pure class in each core, `RatePrompt` (Kotlin and Swift), with the same cases for both in
`fixtures/rate-prompt`. A title is counted once, as it ends (`HistoryEntry.isFinished`, the rule that marks it watched);
"Mark as watched" does not count.

## What is kept

The first title watched to the end, the number of them, the last ask and the version asked for: on this device only
(Apple: the `rate-prompt` document of the app's own folder; Android: the `rate_prompt` preferences file), never synced,
never in a backup. Nothing is read at launch: only once a title was watched to the end.

## Rate Ondo in Settings

On Android, Settings → About → **Rate Ondo** opens Ondo's page in the Play Store (in a browser when the device has no
Play Store). On a TV it shows only where an app opens that page. It is kept apart from the tips and never calls the
In-App Review card, which may show nothing.

On iPhone, iPad and Mac, the same row is to open the App Store's write-a-review page
(`https://apps.apple.com/app/id<App Store ID>?action=write-review`). It is not there yet: the app's App Store ID is not
in the repository, and the row is added with it.

`check_app_store.py` fails if an app asks for the rating prompt from a button, without the rules first, with
`SKStoreReviewController`, with a question of its own, or in some editions only.
