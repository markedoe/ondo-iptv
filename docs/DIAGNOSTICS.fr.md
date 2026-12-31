# Diagnostic en direct

*[English version](DIAGNOSTICS.md)*

Quand la lecture échoue sur un seul téléviseur (le lecteur met en mémoire tampon ou se reconnecte en boucle), le
rapport de problème ne suffit pas : il montre la fin, pas la boucle. Le diagnostic en direct envoie ce que fait le
lecteur, au moment où il le fait, au relais de diagnostic d'Ondo, où un développeur le suit en direct. **Seules deux
sortes de build l'ont** : un build Android fait exprès pour le test interne, et l'édition TestFlight interne d'Apple.
Tous les autres builds sont faits sans lui : ni réglage, ni écran de code, ni adresse. Les groupes externes de
TestFlight reçoivent l'édition App Store et ne l'ont donc pas non plus. Cette page décrit les deux apps ; ce qui diffère
sur les appareils Apple est [plus bas](#iphone-ipad-et-mac).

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
(l'heure de réception).

| Événement | Champs |
|---|---|
| `session.start` | `app`, `versionCode`, `model` (fabricant et modèle), `android`, `sdk`, `tv`, `network` (wifi, ethernet, cellular, vpn, other, none), `maxHeapMb` |
| `memory` (toutes les 10 s) | `javaUsedMb`, `javaMaxMb`, `nativeUsedMb`, `nativeHeapMb` |
| `network.available`, `network.lost`, `network.capabilities` | `network` (comme dans `session.start`), `validated`, `downKbps` |
| `player.created` | un nouveau lecteur (chaque titre, chaque reconstruction) |
| `stream.open` | `content` (live, replay, episode, vod), `item` (hachage de la clé interne de l'élément), `stream` (plus bas), `address` / `addresses` (laquelle des adresses du titre), `positionMs` |
| `player.state` | `from`, `state` (IDLE, BUFFERING, READY, ENDED) : chaque changement |
| `buffering.start`, `buffering.end` | `positionMs` ; `durationMs`, `to` |
| `loading.start`, `loading.end` | `durationMs` (le `isLoading` de Media3) |
| `player.playWhenReady`, `player.isPlaying`, `player.suppression` | `value`, `reason` |
| `player.discontinuity` | `reason`, `fromMs`, `toMs` |
| `format.video`, `format.audio` | `mime`, `container`, `codecs`, `bitrate`, `peakBitrate`, `width`, `height`, `fps`, `channels`, `sampleRate`, `language` |
| `format.chosen` | les mêmes, avec `track` et `reason` : le débit et la résolution que le lecteur a choisi de charger |
| `tracks` | `groups` : le `type`, le `count` et le format choisi de chaque groupe |
| `decoder.video`, `decoder.audio` | `name`, `initMs` |
| `video.firstFrame`, `video.size`, `video.droppedFrames`, `audio.underrun` | `width`, `height` ; `count`, `elapsedMs` ; `bufferMs`, `sinceFeedMs` |
| `stats` (chaque seconde en lecture ou en mise en mémoire tampon, pas en pause) | `state`, `playWhenReady`, `positionMs`, `bufferedMs`, `aheadMs`, `bandwidthBps`, `loading` |
| `player.error` | `code` (nom du code de `PlaybackException`), `causes` (noms de classe de la chaîne des causes), `http`, `positionMs` |
| `load.error` | `stream`, `dataType`, `track`, `loadMs`, `bytes`, `canceled`, `code`, `causes`, `http` |
| `policy.retry` | la réponse de `StreamLoadErrorPolicy` : `refused`, `retry`, `delayMs`, `errorCount`, `dataType`, `http`, `cause` |
| `recovery.error` | `RecoveryDriver` reçoit une erreur : `fault`, `retryAfterS`, `phase` |
| `recovery.decision` | chaque décision : `action` (REPREPARE, RECONNECT, REBUILD, WAIT_FOR_NETWORK, GIVE_UP, FINISHED), `fault`, `attempt`, `of`, `afterS`, `phase`, `resumeMs` |
| `recovery.retry`, `recovery.step` | un nouvel essai et son `delayMs` ; l'étape faite une fois l'attente finie |
| `watchdog` | les échantillons ont vu un blocage : `action`, `fault` (NOT_STARTED, STALLED), `positionMs`, `receivedBytes` |
| `source.prompt`, `source.accept`, `source.keepTrying`, `source.switch` | les questions et changements de source, par type (SAME_VERSION, QUALITY, LANGUAGE, original), `reason`, `positionMs` |
| `queue.dropped` | `events` perdus parce que la file était pleine |
| `batch.rejected` | `events` abandonnés parce que le relais a refusé leur requête, `reason` (tooLarge, bad) |

Un **flux** est `{"id": …, "scheme": …, "ext": …}` : `id` est formé des 12 premiers chiffres hexadécimaux du SHA-256
du sel aléatoire de cette session, gardé en mémoire seulement, et de l'adresse (le même flux garde son id pendant une
session, jamais d'une session à l'autre ; sans le sel, personne ne peut tester une adresse), `scheme` vaut `http`, `https`, `rtmp`…, `ext` n'est qu'une extension connue (`m3u8`, `ts`,
`mkv`, `mp4`…).

### Jamais envoyé

L'adresse de la playlist, l'hôte, l'identifiant, le mot de passe, les paramètres, aucun chemin, les titres et les
sous-titres. C'est vrai par construction et vérifié deux fois avant le départ d'un lot (`DiagnosticsJson`) : les
hôtes, parties utilisateur, valeurs de paramètres, parties de chemin, titre et sous-titre de ce qui a été lu sont
masqués partout où ils apparaîtraient dans du texte libre (les mots de l'app, ses états, types et noms de classe, ne
sont jamais masqués : un titre « Ready » laisse `READY` tel quel), et une chaîne qui pourrait encore contenir une
adresse (`/`, `\`, `@`, `?`, `=`, `&`, `%`, `#`, `hôte:port`, `www.`) est remplacée par `[removed]`. Les chaînes du
flux lui-même ne sont envoyées que si elles ont la forme attendue (`StreamWords`) : une étiquette de langue BCP-47, une
chaîne de codecs RFC 6381, un type MIME, un nom de décodeur. Les messages d'erreur ne sont jamais lus : seulement les
noms de code et de classe. Chaque type d'événement est une entrée de `DiagEvent` ; `DiagnosticsPrivacyTest` fait
produire chacun par la partie de l'app qui le produit, avec l'adresse, l'hôte, l'identifiant, le mot de passe, les
paramètres et le titre d'un faux flux Xtream, et vérifie qu'aucun n'est dans les lots.

## iPhone, iPad et Mac

L'édition TestFlight interne a le même interrupteur, les mêmes codes, le même relais et les mêmes noms d'événements
qu'Android. Ce qui diffère :

- **Quitter l'écran**, c'est, sur iPhone et iPad, l'app qui passe en arrière-plan et, sur Mac, toutes ses fenêtres
  masquées, réduites, fermées ou recouvertes. L'image dans l'image garde la session, mais sa fenêtre ne peut pas montrer
  le point rouge.
- **Un lecteur déjà ouvert** quand la session démarre est suivi aussitôt.
- `session.start` a `app`, `versionCode`, `model` (`iPhone16,1`), `system` (iOS, iPadOS, macOS), `systemVersion` et `tv`
  (false) ; `memory` a `usedMb` ; `network.capabilities` n'a que `network` (wifi, ethernet, cellular, other, none).
- `stream.open` ajoute `engine` : `AVPlayer`, `AVPlayer remux` (un film MKV converti sur l'appareil) ou `VLC`.
- Une erreur est son origine et son numéro (`NSURL -1011`), dans `code` et `causes` ; `load.error` a `code` et `http`.
  VLC ne dit pas pourquoi il a échoué (`VLC 0`) et ne donne ni débit ni fin de ce qui est chargé.
- `format.chosen` a `track` et `bitrate` ; `tracks` a le nombre de pistes audio et de sous-titres ; `recovery.error` n'a
  pas `retryAfterS` ; `stats` n'a pas `loading`.
- Il n'y a ni `loading.*`, ni `player.suppression`, ni `format.video`, ni `format.audio`, ni `decoder.*`, ni
  `audio.underrun`, ni `policy.retry` : le lecteur du système et VLC n'ont rien de tel à dire.

**Jamais envoyé** tient par les types : un événement est fait de nombres, des énumérations de l'app, de numéros d'erreur,
de versions et de modèles à la forme vérifiée et du hachage d'un flux, jamais d'une chaîne libre (`DiagEvent`).
`DiagnosticsPrivacyTests` fait un événement de chaque type à partir d'une fausse adresse Xtream, de son identifiant, d'un
titre et d'une erreur qui les contient, et n'en retrouve aucun dans les lots.

## Coût

Désactivé (par défaut), rien n'est créé : aucune session, aucun écouteur sur le lecteur, aucun minuteur, rien de
lu au lancement. `RecoveryDriver`, `StreamLoadErrorPolicy` et `SourceSwitching` gardent
`DiagnosticsSink.None`, dont `isOn` est faux : ils ne construisent aucun événement. `PlayerDiagnosticsTest` vérifie
qu'un lecteur ouvert sans lui ne crée aucun collecteur et n'est pas écouté. Activé, chaque événement est un petit
objet dans une file synchronisée ; la sérialisation et le réseau tournent sur `Dispatchers.IO` toutes les 2 secondes.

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

Sur les appareils Apple, chaque push sur `main` construit l'édition TestFlight interne avec elle : `release.yml` ne donne
le secret qu'aux builds de cette édition, et fastlane l'écrit dans leur Info.plist, puis l'en retire. Le code est sous
`#if TESTFLIGHT_DOWNLOADS || DEBUG` et les textes sont dans `Diagnostics.xcstrings`, que les builds Release laissent de côté
sauf si l'édition TestFlight le demande ; `check_app_store.py` et un contrôle de l'app construite, en CI, gardent les deux
hors de l'édition App Store.

```sh
ONDO_DIAGNOSTICS_RELAY=https://<relais> ./gradlew :app:assembleDebug
```

Elle reste hors du dépôt et des journaux, mais ce n'est pas un secret pour qui a l'app : on peut la lire dans le
bundle et dans le trafic de l'app. Donnez au relais une adresse qui ne dit rien de privé.

## Code

- `android/app/src/main/kotlin/com/markedoe/ondo/diagnostics/` : `LiveDiagnostics` (le code, l'interrupteur,
  sessions), `DiagnosticsSession` (file, lots), `DiagnosticsData` (`Anonymizer`,
  `DiagnosticsJson`, `DiagnosticsSecrets`, `DiagnosticsQueue`), `RelayClient`, `DeviceFacts`, `DiagnosticsSink`.
- `android/app/src/main/kotlin/com/markedoe/ondo/player/PlayerDiagnostics.kt` : l'`AnalyticsListener` et la ligne de
  statistiques, créés par `PlayerActivity` seulement pendant une session.
- `android/app/src/main/kotlin/com/markedoe/ondo/ui/components/LiveDiagnosticsSettings.kt` : les réglages et
  l'indicateur.
- Apple : `App/Diagnostics/` (la session, la file, les événements, le client du relais),
  `App/Player/PlayerDiagnostics.swift` (ce que dit un lecteur) et `App/Features/Settings/LiveDiagnosticsView.swift` (les
  réglages et l'indicateur).
