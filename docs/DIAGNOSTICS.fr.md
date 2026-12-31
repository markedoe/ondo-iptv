# Diagnostic en direct

*[English version](DIAGNOSTICS.md)*

Quand la lecture échoue sur un seul téléviseur (le lecteur met en mémoire tampon ou se reconnecte en boucle), le
rapport de problème ne suffit pas : il montre la fin, pas la boucle. Le diagnostic en direct envoie ce que fait le
lecteur, au moment où il le fait, au relais de diagnostic d'Ondo, où un développeur le suit en direct, avec la vitesse de l'app, ses pages et ce qu'elle a fait du catalogue. **Seules deux
sortes de build l'ont** : un build Android fait exprès pour le test interne, et l'édition TestFlight interne d'Apple.
Tous les autres builds sont faits sans lui : ni réglage, ni écran de code, ni adresse. Le reste de cette page décrit
l'app Android.

## Pour l'utilisateur

Réglages → Diagnostic → Diagnostic en direct (sur un téléviseur, la partie Diagnostic des Réglages) a un seul
interrupteur. Activé, il demande un **code de diagnostic** : six chiffres, sur les touches numériques (celles de la
télécommande ou de l'écran), donnés par qui fait le dépannage. « Demandez un code de diagnostic ; il sert une fois,
pendant 10 minutes. » **Démarrer** l'envoie au relais (`POST /v1/claim`), dont l'adresse est intégrée à l'app
([plus bas](#ladresse-du-relais)), et dit ce qui s'est passé :

- accepté : la session démarre et son code (8 lettres et chiffres, sans 0/O ni 1/I/L) s'affiche en grand ;
- refusé : le code est faux, déjà utilisé ou expiré (401), et l'interrupteur reste désactivé ;
- « Trop d'essais, réessayez plus tard » : le relais prend 20 saisies de code par heure au total (429) ;
- injoignable : pas de réponse, ou une réponse qui n'est pas celle du relais (une redirection, un 5xx).

Le relais répond à un code accepté par l'identifiant de la session et un long jeton aléatoire. Le jeton n'est gardé
qu'en mémoire, jamais écrit sur le disque ; chaque activation demande un nouveau code. Rien du diagnostic en direct
n'est enregistré : ni adresse, ni clé, ni fichier de préférences, et un nouveau lancement démarre désactivé.

Pendant une session, un point rouge et « Diagnostic activé » s'affichent en bas à gauche du lecteur et de chaque page
de l'app, l'accueil compris (le point seul en image dans l'image). Rien n'en est caché, et rien n'est jamais envoyé
quand il n'est pas visible. La session s'arrête :

- quand on désactive l'interrupteur ;
- dès qu'Ondo quitte l'écran (pas en image dans l'image, où il continue ;
  le processus s'arrête : accueil du système, une autre app, le téléviseur en veille), et
  donc aussi au lancement suivant ; un code dont la réponse arrive après ne démarre rien ;
- quand le relais refuse le jeton (401) ou est plein pour la session (429 avec sa raison), avec un message sous
  l'interrupteur.

Une session qui s'arrête pendant que le lecteur est ouvert le libère aussitôt (son écouteur retiré) ; une nouvelle
session est prise par le prochain lecteur ouvert.

L'app interroge le relais avec son propre client : aucune redirection n'est suivie (le jeton ne va qu'au relais ; un
30x vaut « injoignable »), et son User-Agent est `Ondo/<version> diagnostics`, jamais celui du lecteur.

## Ce qui est envoyé

Des lots de 200 événements au plus (48 Kio), toutes les 2 secondes, hors du fil principal, à
`POST /v1/<session>/events` avec le jeton de la session dans `X-Ondo-Diag-Token`. Les événements attendent dans une file de 5 000 ;
au-delà les plus anciens partent, et le lot suivant dit combien (`queue.dropped`). Un lot que le relais n'a pas pu
prendre (réseau coupé, un 429 sans la raison du relais) retourne dans la file et repart. Un lot qu'il refuse comme
trop gros (413) ou mal formé (400) est abandonné, compté, signalé dans un lot suivant (`batch.rejected`), et la session
continue.

Chaque événement est `{"t": <ms depuis le début de la session>, "type": …, …champs}` ; le relais ajoute `seq` et `rx`
(l'heure de réception). Le lancement et les
actualisations ont lieu avant la saisie du code : un build de diagnostic garde en mémoire, jamais sur le disque, les 30
premiers événements de son lancement et les 60 derniers autres (`startup`, `refresh.*`, `rows.built`, les lectures lentes),
et une session commence par eux, avec un `t` négatif.

| Événement | Champs |
|---|---|
| `session.start` | `app`, `versionCode`, `model` (fabricant et modèle), `android`, `sdk`, `tv`, `network` (wifi, ethernet, cellular, vpn, other, none), `maxHeapMb` |
| `memory` (toutes les 10 s) | `javaUsedMb`, `javaMaxMb`, `nativeUsedMb`, `nativeHeapMb` ; depuis le lancement, `gcCount`, `gcMs`, `gcBlockingCount`, `gcBlockingMs` (ramasse-miettes, et ceux que l'app a attendus) |
| `memory.trim`, `thermal` | Android demande de la mémoire : `level` ; la chaleur de l'appareil : `status` (0 aucune à 6 arrêt, Android 10 et plus) |
| `network.available`, `network.lost`, `network.capabilities` | `type`, `validated`, `downKbps` |
| `player.created` | un nouveau lecteur (chaque titre, chaque reconstruction) |
| `stream.open` | `content` (live, replay, episode, vod), `title`, `subtitle`, `item` (hachage de la clé interne de l'élément), `stream` (plus bas), `address` / `addresses` (laquelle des adresses du titre), `positionMs` |
| `player.state` | `from`, `state` (IDLE, BUFFERING, READY, ENDED) : chaque changement |
| `buffering.start`, `buffering.end` | `positionMs` ; `durationMs`, `to` |
| `player.playWhenReady`, `player.isPlaying`, `player.suppression` | `value`, `reason` |
| `player.discontinuity` | `reason`, `fromMs`, `toMs` |
| `format.video`, `format.audio` | `mime`, `container`, `codecs`, `bitrate`, `peakBitrate`, `width`, `height`, `fps`, `channels`, `sampleRate`, `language` |
| `format.chosen` | les mêmes, avec `track` et `reason` : le débit et la résolution que le lecteur a choisi de charger |
| `tracks` | `groups` : le `type`, le `count` et le format choisi de chaque groupe |
| `decoder.video`, `decoder.audio` | `name`, `initMs` |
| `video.firstFrame`, `video.size`, `video.droppedFrames`, `audio.underrun` | `after` (open, zap, next) et `sinceAskedMs` (depuis la touche pressée), `sinceOpenMs` ; `width`, `height` ; `count`, `elapsedMs` ; `bufferMs`, `sinceFeedMs` |
| `stats` (chaque seconde en lecture ou en mise en mémoire tampon, pas en pause) | `state`, `playWhenReady`, `positionMs`, `bufferedMs`, `aheadMs`, `receivedBps` (les octets vraiment reçus depuis la ligne précédente), `bandwidthBps` (l'estimation de Media3, seulement une fois fondée sur des données : elle est faite à la fin d'un transfert, et un film ou une chaîne est un seul transfert), `loading`, `loadingMs` et `loads` (le temps passé à charger depuis la ligne précédente, et le nombre de départs) |
| `player.error` | `code` (nom du code de `PlaybackException`), `causes` (noms de classe de la chaîne des causes), `http`, `positionMs` |
| `load.error` | `stream`, `dataType`, `track`, `loadMs`, `bytes`, `canceled`, `code`, `causes`, `http` |
| `policy.retry` | la réponse de `StreamLoadErrorPolicy` : `refused`, `retry`, `delayMs`, `errorCount`, `dataType`, `http`, `cause` |
| `recovery.error` | `RecoveryDriver` reçoit une erreur : `fault`, `retryAfterS`, `phase` |
| `recovery.decision` | chaque décision : `action` (REPREPARE, RECONNECT, REBUILD, WAIT_FOR_NETWORK, GIVE_UP, FINISHED), `fault`, `attempt`, `of`, `afterS`, `phase`, `resumeMs` |
| `recovery.retry`, `recovery.step` | un nouvel essai et son `delayMs` ; l'étape faite une fois l'attente finie |
| `watchdog` | les échantillons ont vu un blocage : `action`, `fault` (NOT_STARTED, STALLED), `positionMs`, `receivedBytes` |
| `source.prompt`, `source.accept`, `source.keepTrying`, `source.switch` | les questions et changements de source, par type (SAME_VERSION, QUALITY, LANGUAGE, original), `reason`, `positionMs` |
| `live.decision` | ce que fait une chaîne qui s'est arrêtée (`LiveRecovery`) : `cause` (ended, failed, behindWindow, tooLong), `step` (Reconnect, BackToLiveEdge, NextAddress, Error), `afterMs`, `count`, `of`, `played` |
| `player.seek` | `ms` jusqu'à ce que le lecteur soit prêt, `toMs` |
| `startup` | un moment du lancement : `mark` (ready, home kept shown, first screen, catalogue read, home rows, home whole…), `sinceStartMs` (depuis le départ du processus), `tookMs` |
| `refresh.start`, `refresh.end` | `refresh` (catalogue : celui enregistré est lu ; playlist ; guide), `trigger` (launch, playlistChanged, viewer, stale, missing, add, sync, afterPlayback, catalogue), `playing`, `scrolling` ; `result` (ok, kept, none, failed, canceled, heldForPlayback), `totalMs`, chaque étape (`readMs`, `loadMs` : téléchargement et lecture, `namesMs`, `indexMs`, `saveMs`), `downloadMs`, `requests`, `bytes`, `channels`, `movies`, `series`, `categories`, `programs`, `cause`, `http` |
| `rows.built` (50 ms ou plus) | `rows` (home, movies, series ; filmGroups, filmGroupsKept, seriesGroups : les versions regroupées), `ms`, `scrolling` |
| `metadata`, `images` (toutes les 10 s s'il y en a) | titres demandés à TMDb : `count`, `p50Ms`, `p95Ms`, `maxMs`, `failed` ; images : `memory`, `disk`, `network`, `failed`, `canceled`, et les mêmes durées pour celles qui n'étaient pas en mémoire |
| `sync` | une session avec un autre appareil : `role`, `regular`, `probe`, `bytes`, `worked`, `exchangedMs`, `totalMs`, `playing` |
| `db.slow` (100 ms ou plus) | `query` (le nom de la fonction, ou le type du document), `action`, `ms`, `bytes`, `main` (sur le fil principal) |
| `frames`, `keys` (toutes les 5 s quand quelque chose bouge, pour un écran) | `screen` (le type de page, Player) ; `count`, `p50Ms`, `p95Ms`, `maxMs`, `slow` (plus de deux rafraîchissements de l'écran), `frozen` (plus de 700 ms), `uiP95Ms`, `uiMaxMs` (la part du fil principal), `lost` ; touches `vertical`, `horizontal`, `other`, le temps de la touche à l'image qui la montre (`measured`, `p50Ms`, `p95Ms`, `maxMs`), `withoutFrame` |
| `key.slow` (plus de 200 ms) | `screen`, `key` (up, down, left, right, ok, back, channel, other : jamais quelle lettre), `ms`, `handledMs` |
| `main.stall` (plus de 250 ms) | `screen`, `ms`, `scrolling`, `stacks` : où était le fil principal, une ou deux fois (noms de classes et de méthodes, numéros de ligne) |
| `page.open`, `page.state`, `page.close`, `page.stuck` | `page` (son type), `title` (la page d'un film ou d'une série) ; `from`, `to` (OPENING, LOADING, CONTENT, EMPTY, ERROR), `afterMs`, `sinceOpenMs` ; `state`, `openMs` ; `page.stuck` : rien à montrer 5 s après son ouverture |
| `rows` | les rangées de l'accueil quand elles changent : `carousel` (son nombre), `pending` (ce qui est encore en calcul), `rows` : le nom de chacune, si elle est affichée, vide ou masquée (shown, empty, hidden), et son nombre |
| `focus` | le focus de la télécommande : `what` (lost : son élément a quitté la page ; placed : mis sur le premier élément de la page ; nowhere : la page n'en a pris aucun pendant 5 s), `screen` |
| `search` | `query`, `filtered`, `ms`, `movies`, `series`, `channels` (combien de trouvés), `first` (trois titres) |
| `content.summary` | par `kind` (movies, series, channels) : `playlist`, `count`, `categories`, `emptyCategories`, `hiddenCategories`, `withoutCategory`, `withoutPicture`, `withoutYear`, `withoutTmdbId` (aucun du fournisseur), `tmdbKept` (trouvés sur TMDb par l'app) |
| `content.labels` | ce que disent les noms : `found` (combien de titres ont chaque étiquette : UHD, HDR, MULTI, VOSTFR…), `without` (combien n'en ont aucune pour la qualité, la plage dynamique, la langue, les sous-titres), `soundInName` (les noms qui disent leur son, que l'app ne lit pas) |
| `content.categories` | `from`, `items` : le nom de chaque catégorie, l'étiquette lue dedans, son nombre, si elle est masquée |
| `content.groups` | les versions regroupées : `titles`, `groups`, `sizes` (combien de groupes de chaque taille), `suspects`, `apart` |
| `content.suspects` | les groupes qui semblent faux : pourquoi (many : plus de 12 versions ; years : plus d'un an d'écart ; ids : des films différents sur TMDb ; episode : un épisode parmi les films), la taille, puis pour 8 versions au plus le nom, l'année, l'id TMDb et la place de la catégorie dans `content.categories` |
| `content.apart` | deux groupes d'un même titre qui n'en font peut-être qu'un : pourquoi (undated, sameYear), puis la première version de chacun, comme ci-dessus |
| `content.titles` | autant de titres qu'il en tient, ceux à plusieurs versions d'abord : le nom affiché par l'app (vide quand c'est celui du fournisseur), puis pour chaque version son nom, ses étiquettes et la place de sa catégorie ; à la fin, `several`, `sent`, `of` |
| `playback.match` (10 s après le début de chaque flux) | ce que l'app disait : `title`, `subtitle`, `name`, `category`, `versions`, `chip`, `playsFirst` et `firstWhy` (si c'est la version proposée d'abord, et pourquoi), `shown` (les badges) et `shownFrom` (MEASURED, PROVIDER, NAME), `labels`, `switched` ; ce que le flux contient : `found` (taille, plage dynamique, codec, son), `audio` et `text` (12 pistes au plus : langue, codec, canaux, selected / unsupported / default / forced, nom), `tracksWhy` (stream, remembered, setting, viewer) ; `mismatch` : quality, qualityShown, qualityUnsaid, range, rangeShown, rangeUnsaid, codec, sound, atmos, language, languageUnknown, multi, subtitles |
| `queue.dropped` | `events` perdus parce que la file était pleine |
| `batch.rejected` | `events` abandonnés parce que le relais a refusé leur requête, `reason` (tooLarge, bad) |

Un **flux** est `{"id": …, "scheme": …, "ext": …}` : `id` est formé des 12 premiers chiffres hexadécimaux du SHA-256
du sel aléatoire de cette session, gardé en mémoire seulement, et de l'adresse (le même flux garde son id pendant une
session, jamais d'une session à l'autre ; sans le sel, personne ne peut tester une adresse), `scheme` vaut `http`, `https`, `rtmp`…, `ext` n'est qu'une extension connue (`m3u8`, `ts`,
`mkv`, `mp4`…).

### Jamais envoyé

Les adresses des flux et des playlists, l'hôte, l'identifiant, le mot de passe, les paramètres, aucun chemin, les
adresses e-mail, les clés d'API. Les titres, les catégories, les noms des playlists, les recherches et ce qui est regardé
**sont** envoyés, et l'écran le dit. C'est vérifié en dernier, avant le départ d'un lot (`DiagnosticsJson`) : les hôtes,
identifiants, valeurs de paramètres et parties de chemin de ce qui a été lu, de toutes les playlists et des clés
enregistrées dans l'app, les domaines dont dépend chaque hôte et les hôtes des flux du catalogue sont masqués partout où ils apparaîtraient. Dans un titre (`Title`), ce qui ressemble à une
adresse, un identifiant, un e-mail ou une clé est masqué aussi, et ses propres signes restent (« Copper Valley: Night /
Day? »). Toute autre chaîne qui pourrait encore contenir une adresse (`/`, `\`, `@`, `?`, `=`, `&`, `%`, `#`,
`hôte:port`, `www.`) est remplacée par `[removed]`. Les chaînes du flux lui-même ne sont envoyées que si elles ont la
forme attendue (`StreamWords`) : une étiquette de langue BCP-47, une chaîne de codecs RFC 6381, un type MIME, un nom de
décodeur. Les messages d'erreur ne sont jamais lus : seulement les noms de code et de classe. Chaque type d'événement
est une entrée de `DiagEvent` ; `DiagnosticsPrivacyTest` met l'adresse, l'hôte, l'identifiant, le mot de passe et les
paramètres d'un faux flux Xtream dans chacun, titres compris, et vérifie qu'aucun n'est dans les lots.

## Coût

Désactivé (par défaut), rien n'est créé : aucune session, aucun écouteur sur le lecteur, aucun minuteur, rien de
lu au lancement. Dans un build ordinaire, `Diag` ne garde rien non plus ; dans un build de diagnostic, seulement la courte
liste de son lancement et de ses actualisations. `RecoveryDriver`, `StreamLoadErrorPolicy` et `SourceSwitching` gardent
`DiagnosticsSink.None`, dont `isOn` est faux : ils ne construisent aucun événement. `PlayerDiagnosticsTest` vérifie
qu'un lecteur ouvert sans lui ne crée aucun collecteur et n'est pas écouté. Activé, chaque événement est un petit
objet dans une file synchronisée ; la sérialisation et le réseau tournent sur `Dispatchers.IO` toutes les 2 secondes.

Les images viennent de la mesure d'Android, `FrameMetrics`, sur un fil de l'enregistreur, où elles sont seulement
comptées (`FrameStats`) ; un second fil demande une réponse au fil principal dix fois par seconde (`MainThreadWatch`) ;
les affiches et les titres demandés à TMDb sont seulement comptés. Les deux fils s'arrêtent avec la session.

Le catalogue est examiné 10 secondes après le début de la session et après chaque actualisation (`ContentReport`), sur un
fil de la plus basse priorité qui attend tant que la télécommande bouge et pendant 15 secondes après une lecture lancée :
environ trois événements par seconde, de 40 titres chacun. Il ne regroupe jamais les versions lui-même. Un événement
au-delà des 4 Kio du relais dit seulement qu'il était trop long.

Un film prend environ 1 Mo par heure (3 600 lignes `stats` de 250 octets, la mémoire et le reste), une navigation sans
pause environ 0,6 Mo. Le rapport du catalogue prend 2,5 Mio au plus, toutes actualisations comprises : environ 45 000
titres en cinq minutes, donc toute une playlist ordinaire et un peu moins de la moitié d'une playlist de 100 000 titres (ses
nombres, ses catégories et ses groupes douteux passent d'abord). Une session de 8 Mio dure alors encore plus de cinq
heures. Envoyer 100 000 titres prendrait environ 6 Mo : un relais qui garde 16 Mio par session (`MAX_SESSION_BYTES`) et
un `ContentReport.BUDGET` plus grand.

## Le relais

`tools/diagnostics-relay/` est le relais d'Ondo : un petit Cloudflare Worker avec un Durable Object par session
(stockage SQLite, compris dans l'offre gratuite de Workers ; la limite quotidienne d'écritures de KV est trop basse
pour un lot toutes les 2 secondes). Son [README](../tools/diagnostics-relay/README.fr.md) explique comment le
déployer, définir sa clé de lecture, créer un code avec `code.sh` et lire une session avec `curl`, `tail.sh` ou sa page
de visualisation. Un code est créé avec la clé de lecture, valable 10 minutes et utilisable une fois ; le relais ne
garde que le SHA-256 du jeton de chaque session, et un jeton n'écrit que dans sa propre session. La seule limite sur
les codes porte sur le trafic : 20 saisies par heure au total, justes ou fausses. Les données sont effacées 24 heures
après le début d'une session, et la liste des sessions récentes l'oublie alors aussi ; une session garde 8 Mio au
plus, une requête 64 Kio et 200 événements.

### L'adresse du relais

L'adresse n'est pas dans ce dépôt. Gradle la lit dans la variable d'environnement `ONDO_DIAGNOSTICS_RELAY` au moment du
build (`https://` et un hôte, rien d'autre) vers `BuildConfig.DIAGNOSTICS_RELAY`. **Sans la variable, le build n'a pas
de diagnostic en direct dans les Réglages** : c'est le cas d'un build local, de la CI et des tests, qui utilisent
`https://relay.example.com`.

Pour envoyer un build qui l'a aux testeurs internes : *GitHub → Actions → Release Android → Run workflow*, sur une
branche, piste `internal`, *diagnostics* coché. Seule cette exécution prend l'adresse, dans le secret GitHub du même nom
(ses journaux la masquent donc) ; *diagnostics* avec un tag ou une autre piste arrête l'exécution, et le build d'un push
ou d'un tag ne l'a jamais. Le build part sans la fiche, son bundle n'est pas gardé en artefact public, et il reste en
test interne : l'exécution a pour titre « Release Android with diagnostics », et l'étape du test fermé, *Play catch-up*
et *Promote Android* retrouvent l'exécution d'après le version code (son numéro est le code moins 1000) et refusent un
tel build, ou un build dont ils ne peuvent pas lire l'exécution (`.github/scripts/diagnostics_build.py`). Le build
ordinaire suivant le remplace en test interne et va en test fermé comme d'habitude. La Play Console n'a pas ce
contrôle : n'y promouvez jamais ce build à la main.

```sh
ONDO_DIAGNOSTICS_RELAY=https://<relais> ./gradlew :app:assembleDebug
```

Elle reste hors du dépôt et des journaux, mais ce n'est pas un secret pour qui a l'app : on peut la lire dans le
bundle et dans le trafic de l'app. Donnez au relais une adresse qui ne dit rien de privé.

## Code

- `android/app/src/main/kotlin/com/markedoe/ondo/diagnostics/` : `LiveDiagnostics` (le code, l'interrupteur,
  sessions), `DiagnosticsSession` (file, lots), `DiagnosticsData` (`Anonymizer`,
  `DiagnosticsJson`, `DiagnosticsSecrets`, `DiagnosticsQueue`), `RelayClient`, `DeviceFacts`, `DiagnosticsSink` ;
  `Diag` (ce que le reste de l'app appelle, `EarlyEvents`, `Durations`), `UiRecorder` (images, touches, blocages),
  `PageWatch`, `RefreshRecord`, `ImageStats`, `ContentReport` (le catalogue).
- `android/app/src/main/kotlin/com/markedoe/ondo/player/PlayerDiagnostics.kt` : l'`AnalyticsListener` et la ligne de
  statistiques, créés par `PlayerActivity` seulement pendant une session ; à côté, `PlaybackMatch.kt` : ce qui était dit
  d'un titre face à son flux.
- `android/app/src/main/kotlin/com/markedoe/ondo/ui/components/LiveDiagnosticsSettings.kt` : les réglages et
  l'indicateur.
