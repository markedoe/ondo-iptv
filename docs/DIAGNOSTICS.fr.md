# Diagnostic en direct

*[English version](DIAGNOSTICS.md)*

Quand la lecture échoue sur un seul téléviseur (le lecteur met en mémoire tampon ou se reconnecte en boucle), le
rapport de problème ne suffit pas : il montre la fin, pas la boucle. Le diagnostic en direct envoie ce que fait le
lecteur, au moment où il le fait, au relais de diagnostic d'Ondo, où un développeur le suit en direct. L'app Android
envoie aussi sa vitesse, ses pages et le contenu : titres, catégories, noms des playlists, recherches et ce qui est
regardé. L'app iPhone, iPad et Mac n'envoie que des événements de lecture, jamais un titre. Aucune n'envoie jamais un
identifiant de connexion, un mot de passe ou une adresse.

**Seules deux sortes de build l'ont**, toutes deux pour les testeurs internes : un build Android qui reste en test interne sur Google Play, et l'édition
TestFlight interne d'Apple. Tous les autres builds, ceux des stores compris, sont faits sans lui : ni réglage, ni écran de code, ni adresse. Les groupes externes de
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

Une session qui s'arrête pendant que le lecteur est ouvert n'envoie plus rien ; ce qui est lu est de nouveau gardé en
mémoire ([plus bas](#signaler-un-problème-de-lecture-android)), et une nouvelle session continue avec le même lecteur.

L'app interroge le relais avec son propre client : aucune redirection n'est suivie (le jeton ne va qu'au relais ; un
30x vaut « injoignable »), et son User-Agent est `Ondo/<version> diagnostics`, jamais celui du lecteur.

### Signaler un problème de lecture (Android)

Un film tourne mal à un moment que personne n'a choisi : un build de diagnostic garde donc en mémoire, tout le temps, les
dernières minutes de lecture (`PlaybackRecord`) : chaque événement de lecture ci-dessous, le réseau et la mémoire ; 3 000
événements et 1 Mio au plus, les plus anciens partent, jamais rien sur le disque. C'est plus de 5 minutes d'un film qui se
rouvre toutes les 2 secondes, et environ une demi-heure d'un film qui passe bien ; ce qui dit quel flux est lu (`stream.open`,
`tracks`, les formats, les décodeurs) reste, même ancien.

Le lecteur a alors un bouton, **Signaler un problème de lecture** (un drapeau), pour les films, les épisodes et les chaînes : dernier
des commandes d'un téléviseur (après Plus, au bout de la rangée), premier de la rangée du bas sur un téléphone, à
côté de Réessayer sur l'erreur et, sur un téléviseur, dans la question sur une autre source. Il ne met jamais en pause, ne
déplace pas la lecture et ne change pas ce qui est lu. Un appui, sans code :

- ouvre une session (`POST /v1/report`) qui reçoit d'abord `viewer.report` (la position), puis ce qui était gardé, puis la suite
  en direct, jusqu'à ce qu'Ondo quitte l'écran ou pendant 30 minutes ; « Signalement envoyé » et les 8 caractères de la session
  s'affichent une fois que le relais a ce qui était gardé ;
- si l'envoi est impossible, le dit et redemande au relais après 5 secondes, puis de moins en moins souvent (chaque
  minute), tant qu'Ondo est à l'écran ; ce qui était gardé attend, et la suite est gardée aussi. Ondo quitté, l'appui suivant l'envoie ;
- pendant une session, de signalement ou avec un code, ajoute seulement un événement `viewer.report`, et le dit.

« Signaler un problème… », dans le menu Plus du lecteur, est autre chose et reste : un texte lisible que l'utilisateur envoie
lui-même.

Le bouton sert à trouver un problème de lecture et partira avec lui. Ses endroits : `player/PlaybackReport.kt` (le bouton
sur l'erreur, le message), ses usages dans `PlayerActivity`, `TvPlayerControls`, `PhonePlayerControls` et `SourceSwitchViews`
(`LocalPlaybackReport`), `LiveDiagnostics.report` et `StopReason.TIME_OVER`, `RelayClient.report`, `DiagEvent.VIEWER_REPORT`, les
textes `report_playback*` et les phrases qui nomment le bouton dans `live_diagnostics_hint` et `help_privacy_diagnostics` (sept
langues), `/v1/report` dans le relais, `PlaybackReportButtonTest`, cette section et la phrase de la page de confidentialité.
`PlaybackRecord` peut rester : une session avec un code commence aussi par lui.

## Ce qui est envoyé

Des lots de 200 événements au plus (48 Kio), toutes les 2 secondes, hors du fil principal, à
`POST /v1/<session>/events` avec le jeton de la session dans `X-Ondo-Diag-Token`. Les événements attendent dans une file de 5 000 ;
au-delà les plus anciens partent, et le lot suivant dit combien (`queue.dropped`). Un lot que le relais n'a pas pu
prendre (réseau coupé, un 429 sans la raison du relais) retourne dans la file et repart. Un lot qu'il refuse comme
trop gros (413) ou mal formé (400) est abandonné, compté, signalé dans un lot suivant (`batch.rejected`), et la session
continue.

Chaque événement est `{"t": <ms depuis le début de la session>, "type": …, …champs}` ; le relais ajoute `seq` et `rx`
(l'heure de réception). Sur Android, le lancement et les
actualisations ont lieu avant la saisie du code : un build de diagnostic garde en mémoire, jamais sur le disque, les 30
premiers événements de son lancement, les 60 derniers autres (`startup`, `refresh.*`, `rows.built`, les lectures lentes) et
[les dernières minutes de lecture](#signaler-un-problème-de-lecture-android), et une session commence par eux, avec un `t` négatif.

« Tous », c'est Android, iPhone, iPad et Mac. Les champs sont ceux d'Android ; [ce qui diffère chez
Apple](#iphone-ipad-et-mac) est plus bas.

| Événement | Envoyé par | Champs |
|---|---|---|
| `session.start` | tous | `app`, `versionCode`, `model` (fabricant et modèle), `android`, `sdk`, `tv`, `network` (wifi, ethernet, cellular, vpn, other, none), `maxHeapMb` |
| `memory` (toutes les 10 s) | tous | `javaUsedMb`, `javaMaxMb`, `nativeUsedMb`, `nativeHeapMb` ; depuis le lancement, `gcCount`, `gcMs`, `gcBlockingCount`, `gcBlockingMs` (ramasse-miettes, et ceux que l'app a attendus) |
| `memory.blocked` (lecteur ouvert) | Android | un nettoyage de la mémoire que toute l'app a attendu, la lecture aussi : `stoppedMs`, `beforeMb`, `afterMb`, `playing`, `positionMs`, `aheadMs`, `bufferMb` (ce que tient la réserve du lecteur) et `limitMb` (ce qu'elle peut tenir) |
| `screen.mode` (TV avant Android 12, réglage activé) | Android | le mode d'affichage pour un film : `filmRate`, `source` (`stream`, `pictures`, `known`), `width`, `height`, `beforeHz`, `askedHz` (absent quand l'écran reste comme il est), `obtainedHz`, `tookMs` |
| `memory.full` (lecteur ouvert) | Android | la réserve est pleine sous sa meilleure taille et la mémoire n'a pas la place d'en essayer plus ; une fois jusqu'au prochain nettoyage : `usedMb`, `maxMb`, `bufferMb`, `limitMb`, `positionMs`, `aheadMs` |
| `memory.trim`, `thermal` | Android | Android demande de la mémoire : `level` ; la chaleur de l'appareil : `status` (0 aucune à 6 arrêt, Android 10 et plus) |
| `network.available`, `network.lost`, `network.capabilities` | tous | `network` (comme dans `session.start`), `validated`, `downKbps` |
| `player.created` | tous | un nouveau lecteur (chaque titre, chaque reconstruction) |
| `stream.open` | tous | `content` (live, replay, episode, vod), `title`, `subtitle`, `item` (hachage de la clé interne de l'élément), `stream` (plus bas), `address` / `addresses` (laquelle des adresses du titre), `positionMs` |
| `player.state` | tous | `from`, `state` (IDLE, BUFFERING, READY, ENDED) : chaque changement |
| `buffering.start`, `buffering.end` | tous | `positionMs` ; `durationMs`, `to` |
| `player.playWhenReady`, `player.isPlaying`, `player.suppression` | tous ; `player.suppression` : Android | `value`, `reason` |
| `player.discontinuity` | tous | `reason`, `fromMs`, `toMs` |
| `format.video`, `format.audio` | Android | `mime`, `container`, `codecs`, `bitrate`, `peakBitrate`, `width`, `height`, `fps`, `channels`, `sampleRate`, `language` |
| `format.chosen` | tous | les mêmes, avec `track` et `reason` : le débit et la résolution que le lecteur a choisi de charger |
| `tracks` | tous | `groups` : le `type`, le `count` et le format choisi de chaque groupe |
| `decoder.video`, `decoder.audio` | Android | `name`, `initMs` |
| `video.firstFrame`, `video.size`, `video.droppedFrames`, `audio.underrun` | tous ; `audio.underrun` : Android | `after` (open, zap, next) et `sinceAskedMs` (depuis la touche pressée), `sinceOpenMs` ; `width`, `height` ; `count`, `elapsedMs` ; `bufferMs`, `sinceFeedMs` |
| `audio.gap` | Android | le son est arrivé plus de 200 ms après ce qu'il devait suivre : `lateMs`, `atStart` (le début du film, ou l'endroit où il a été déplacé ; sinon un trou au milieu), `did`, `silentMs` (ce que l'image a joué en silence : moins que `lateMs` quand le spectateur est allé ailleurs ou a changé de piste), `jumpedMs` (ce qui a été sauté). `did` : WAITED (l'image a continué jusqu'à l'heure du son), JUMPED (l'image avait le même trou, ou la mémoire était pleine avant la suivante, ou le silence dépassait 1 minute, 10 au début ; toujours ainsi pour une chaîne, un replay, le HLS ou un format autre que Matroska et MP4, laissés à Media3), WAITED_AND_JUMPED, WRONG_TIME (un son daté trop loin, ou du son prévu après la fin du film : pas attendu). Dit à la fin du silence |
| `audio.clock` | Android | une fois par ouverture, saut ou changement de piste d'un son envoyé tel quel (Dolby, DTS), après 1 s de lecture : `stale` (le compte de ce qui a été joué, donné par la sortie, n'est pas cru), `leadMs` (la position que Media3 tire de ce compte, moins le temps joué : un peu sous 0 quand il est juste), `givenMs` (de même pour la position que suit le lecteur), `elapsedMs` (le temps joué), `countMs` (le compte tel que l'appareil le dit), `beforeMs` (celui d'avant le saut à sa fin : le même quand il est périmé), `timestampMs` (où l'horodatage de la sortie place le son) |
| `audio.staleCount` | Android | un tel compte avait plus de 200 ms d'avance sur le temps joué, ce qu'aucun son ne peut avoir : à ce moment, `countMs`, `beforeMs`, `timestampMs`, `elapsedMs`, `leadMs`, `writtenMs` (la position que Media3 en tirait : ce qui était écrit jusque-là) ; puis `did` (ce que l'horloge a suivi à la place : TIMESTAMP, ou ELAPSED, le temps joué, sans horodatage sensé), `lastedMs` et `until` : RIGHT (le compte est redevenu juste) ou LEFT (un autre saut, une autre piste, ou le lecteur fermé). Dit à la fin. Peut aussi venir d'un appareil sain dont le compte a un moment de l'avance sur le haut-parleur : `countMs` diffère alors de `beforeMs` (ou il n'y a pas de `beforeMs`, à une première ouverture) et ne dépasse guère `writtenMs`, et `until` est vite RIGHT ; sur un appareil qui garde le compte d'avant le saut, `countMs` vaut `beforeMs`, le plus souvent bien au-delà de `writtenMs`, et le reste tant que le son n'a pas joué aussi longtemps |
| `stats` (chaque seconde en lecture ou en mise en mémoire tampon, pas en pause) | tous | `state`, `playWhenReady`, `positionMs`, `bufferedMs`, `aheadMs`, `receivedBps` (les octets vraiment reçus depuis la ligne précédente), `bandwidthBps` (l'estimation de Media3, seulement une fois fondée sur des données : elle est faite à la fin d'un transfert, et un film ou une chaîne est un seul transfert), `loading`, `loadingMs` et `loads` (le temps passé à charger depuis la ligne précédente, et le nombre de départs) ; pour un film avec [une réserve](READ-AHEAD.fr.md), `reserveMs` (ce qu'elle contient au-delà du tampon), `reserveMb` (la mémoire qu'elle prend) et `card`, [son stockage externe](READ-AHEAD.fr.md#sur-un-stockage-externe-si-le-spectateur-le-demande) : `OFF`, `WAITING` (activé, la mémoire suffit pour l'instant), `USED`, ou pourquoi il a été abandonné (`ABSENT`, `FULL`, `SLOW`, `FAILED`, `EJECTED`, `MEMORY`) ; quand il est activé, `cardMb` (ce qu'il contient), `cardWrittenMb` (écrit pendant ce film) et `cardSlowestWriteMs` (la plus longue écriture d'un morceau de 2 Mo) |
| `player.error` | tous | `code` (nom du code de `PlaybackException`), `causes` (noms de classe de la chaîne des causes), `http`, `positionMs` |
| `load.error` | tous | `stream`, `dataType`, `track`, `loadMs`, `bytes`, `canceled`, `code`, `causes`, `http` |
| `player.stuck` | Android | le lecteur est immobile avec assez de réserve et sans erreur : `verdict` (STUCK, WITHOUT_SOUND), `aheadMs`, et ce que chaque décodeur a reçu, rendu et sauté : `videoIn`, `videoOut`, `videoSkipped`, `audioIn`, `audioOut`, `audioSkipped` |
| `playlist.askedAgain` | Android | un rechargement de la liste d'un direct redirigé a été refusé (`http`) et l'adresse de la chaîne demandée à la place ; pas de `load.error` quand elle répond |
| `readAhead.cut`, `readAhead.low` | Android | une coupure passée sur [la réserve](READ-AHEAD.fr.md) : `waitMs`, `reserveMs`, `bufferedMs`, `hidden` et `shown` (les coupures jusque-là), `requests` ; moins de 8 s restantes : `why` (`SLOW`, le fournisseur envoie moins que ce que le film demande quand il répond ; `CUTS`, il s'absente trop longtemps), `aheadMs`, `receivedBps` (quand il répond, sur la dernière minute), `filmBps`, `withoutConnectionPct`, `hidden`, `shown` |
| `policy.retry` | Android | la réponse de `StreamLoadErrorPolicy` : `refused`, `retry`, `delayMs`, `errorCount`, `dataType`, `http`, `cause` |
| `recovery.error` | tous | `RecoveryDriver` reçoit une erreur : `fault`, `retryAfterS`, `phase` |
| `recovery.decision` | tous | chaque décision : `action` (REPREPARE, RECONNECT, REBUILD, WAIT_FOR_NETWORK, GIVE_UP, FINISHED), `fault`, `attempt`, `of`, `afterS`, `phase`, `resumeMs` |
| `recovery.retry`, `recovery.step` | tous | un nouvel essai et son `delayMs` ; l'étape faite une fois l'attente finie |
| `watchdog` | tous | les échantillons ont vu un blocage : `action`, `fault` (NOT_STARTED, STALLED), `positionMs`, `receivedBytes` |
| `source.prompt`, `source.accept`, `source.keepTrying`, `source.switch` | tous | les questions et changements de source, par type (SAME_VERSION, QUALITY, LANGUAGE, original), `reason`, `positionMs` |
| `live.decision` | tous | ce que fait une chaîne qui s'est arrêtée (`LiveRecovery` ; `LiveReconnects` sur Apple) : `cause` (ended, failed, tooLong ; behindWindow sur Android, stalled sur Apple), `step` (Reconnect, BackToLiveEdge, NextAddress, Error), `afterMs` (l'attente avant une reconnexion ou l'adresse suivante), `count` et `of` (les reconnexions d'une chaîne à une adresse ; avec plusieurs, toutes les ouvertures de la chaîne), `played` |
| `subtitle.sync` | Android | les sous-titres décalés (Synchronisation des sous-titres) : `offsetMs` (positif : plus tard), `kept` (repris d'une lecture précédente, pas réglé à l'instant), `downloaded` (un sous-titre téléchargé), `positionMs` |
| `player.seek` | Android | `ms` jusqu'à ce que le lecteur soit prêt, `toMs` |
| `startup` | Android | un moment du lancement : `mark` (ready, home kept shown, first screen, catalogue read, home rows, home whole…), `sinceStartMs` (depuis le départ du processus), `tookMs` |
| `refresh.start`, `refresh.end` | Android | `refresh` (catalogue : celui enregistré est lu ; playlist ; guide), `trigger` (launch, playlistChanged, viewer, stale, missing, add, sync, afterPlayback, catalogue), `playing`, `scrolling` ; `result` (ok, kept, none, failed, canceled, heldForPlayback), `totalMs`, chaque étape (`readMs`, `loadMs` : téléchargement et lecture, `namesMs`, `indexMs`, `saveMs`), `downloadMs`, `requests`, `bytes`, `channels`, `movies`, `series`, `categories`, `programs`, `cause`, `http` |
| `rows.built` (50 ms ou plus) | Android | `rows` (home, movies, series ; filmGroups, filmGroupsKept, seriesGroups, seriesGroupsKept : les versions regroupées), `ms`, `scrolling` |
| `metadata`, `images` (toutes les 10 s s'il y en a) | Android | titres demandés à TMDb : `count`, `p50Ms`, `p95Ms`, `maxMs`, `failed` ; images : `memory`, `disk`, `network`, `failed`, `canceled`, et les mêmes durées pour celles qui n'étaient pas en mémoire |
| `sync` | Android | une session avec un autre appareil : `role`, `regular`, `probe`, `bytes`, `worked`, `exchangedMs`, `totalMs`, `playing` |
| `db.slow` (100 ms ou plus) | Android | `query` (le nom de la fonction, ou le type du document), `action`, `ms`, `bytes`, `main` (sur le fil principal) |
| `frames`, `keys` (toutes les 5 s quand quelque chose bouge, pour un écran) | Android | `screen` (le type de page, Player) ; `count`, `p50Ms`, `p95Ms`, `maxMs`, `slow` (plus de deux rafraîchissements de l'écran), `frozen` (plus de 700 ms), `uiP95Ms`, `uiMaxMs` (la part du fil principal), `lost` ; touches `vertical`, `horizontal`, `other`, le temps de la touche à l'image qui la montre (`measured`, `p50Ms`, `p95Ms`, `maxMs`), `withoutFrame` (touches qu'aucune image n'a montrées en une seconde) |
| `key.slow` (plus de 200 ms) | Android | `screen`, `key` (up, down, left, right, ok, back, channel, other : jamais quelle lettre), `ms`, `handledMs` ; une touche dont l'écran est quitté avant son image n'est pas mesurée |
| `main.stall` (plus de 250 ms) | Android | `screen`, `ms`, `scrolling`, `stacks` : où était le fil principal, une ou deux fois (noms de classes et de méthodes, numéros de ligne) |
| `page.open`, `page.state`, `page.close`, `page.stuck` | Android | `page` (son type), `title` (la page d'un film ou d'une série) ; `from`, `to` (OPENING, LOADING, CONTENT, EMPTY, ERROR), `afterMs`, `sinceOpenMs` ; `state`, `openMs` ; `page.stuck` : rien à montrer 5 s après son ouverture |
| `rows` | Android | les rangées de l'accueil quand elles changent : `carousel` (son nombre), `pending` (ce qui est encore en calcul), `rows` : le nom de chacune, si elle est affichée, vide ou masquée (shown, empty, hidden), et son nombre |
| `focus` | Android | le focus de la télécommande : `what` (lost : son élément a quitté la page ; placed : mis sur le premier élément de la page ; nowhere : la page n'en a pris aucun pendant 5 s), `screen` |
| `search` | Android | `query`, `filtered`, `ms`, `movies`, `series`, `channels` (combien de trouvés), `first` (trois titres) |
| `content.summary` | Android | par `kind` (movies, series, channels) : `playlist`, `count`, `categories`, `emptyCategories`, `hiddenCategories`, `withoutCategory`, `withoutPicture`, `withoutYear`, `withoutTmdbId` (aucun du fournisseur), `tmdbKept` (trouvés sur TMDb par l'app) |
| `content.labels` | Android | ce que disent les noms : `found` (combien de titres ont chaque étiquette : UHD, HDR, MULTI, VOSTFR…), `without` (combien n'en ont aucune pour la qualité, la plage dynamique, la langue, les sous-titres), `soundInName` (les noms qui disent leur son, que l'app ne lit pas) |
| `content.categories` | Android | `from`, `items` : le nom de chaque catégorie, l'étiquette lue dedans, son nombre, si elle est masquée |
| `content.groups` | Android | les versions regroupées : `titles`, `groups`, `sizes` (combien de groupes de chaque taille), `suspects`, `apart` |
| `content.suspects` | Android | les groupes qui semblent faux : pourquoi (many : plus de 12 versions ; years : plus d'un an d'écart ; ids : des films différents sur TMDb ; episode : un épisode parmi les films), la taille, puis pour 8 versions au plus le nom, l'année, l'id TMDb et la place de la catégorie dans `content.categories` |
| `content.apart` | Android | deux groupes d'un même titre qui n'en font peut-être qu'un : pourquoi (undated, sameYear), puis la première version de chacun, comme ci-dessus |
| `content.titles` | Android | autant de titres qu'il en tient, ceux à plusieurs versions d'abord : le nom affiché par l'app (vide quand c'est celui du fournisseur), puis pour chaque version son nom, ses étiquettes et la place de sa catégorie ; à la fin, `several`, `sent`, `of` |
| `playback.match` (10 s après le début de chaque flux) | Android | ce que l'app disait : `title`, `subtitle`, `name`, `category`, `versions`, `chip`, `playsFirst` et `firstWhy` (si c'est la version proposée d'abord, et pourquoi), `shown` (les badges) et `shownFrom` (MEASURED, PROVIDER, NAME), `labels`, `switched` ; ce que le flux contient : `found` (taille, plage dynamique, codec, son), `audio` et `text` (10 pistes au plus : langue, codec, canaux, selected / unsupported / default / forced, nom), `tracksWhy` (stream, remembered, setting, viewer) ; `mismatch` : quality, qualityShown, qualityUnsaid, range, rangeShown, rangeUnsaid, codec, sound, atmos, language, languageUnknown, multi, subtitles |
| `viewer.report` | Android | l'utilisateur a appuyé sur Signaler un problème de lecture : `positionMs`, `state`, `playWhenReady`, `shown` (player, question, error) |
| `queue.dropped` | tous | `events` perdus parce que la file était pleine |
| `batch.rejected` | tous | `events` abandonnés parce que le relais a refusé leur requête, `reason` (tooLarge, bad) |

Un **flux** est `{"id": …, "scheme": …, "ext": …}` : `id` est formé des 12 premiers chiffres hexadécimaux du SHA-256
du sel aléatoire de cette session, gardé en mémoire seulement, et de l'adresse (le même flux garde son id pendant une
session, jamais d'une session à l'autre ; sans le sel, personne ne peut tester une adresse), `scheme` vaut `http`, `https`, `rtmp`…, `ext` n'est qu'une extension connue (`m3u8`, `ts`,
`mkv`, `mp4`…).

### Jamais envoyé

Les adresses des flux et des playlists, l'hôte, l'identifiant, le mot de passe, les paramètres, aucun chemin, les
adresses e-mail, les clés d'API : sur aucune plateforme. Sur iPhone, iPad et Mac, aucun titre, aucune catégorie ni aucun
nom non plus ([plus bas](#iphone-ipad-et-mac)).

Sur Android, les titres, les catégories, les noms des playlists, les recherches et ce qui est regardé **sont** envoyés, et
l'écran le dit. Ce qui part est vérifié en dernier, avant le départ d'un lot (`DiagnosticsJson`) : les hôtes,
identifiants, valeurs de paramètres et parties de chemin de ce qui a été lu, de toutes les playlists et des clés
enregistrées dans l'app, les domaines dont dépend chaque hôte et les hôtes des flux du catalogue sont masqués partout où
ils apparaîtraient. Dans un titre (`Title`), ce qui ressemble à une adresse,
un identifiant, un e-mail ou une clé est masqué aussi, et ses propres signes restent (« Copper Valley: Night /
Day? »). Toute autre chaîne qui pourrait encore contenir une adresse (`/`, `\`, `@`, `?`, `=`, `&`, `%`, `#`,
`hôte:port`, `www.`) est remplacée par `[removed]`. Les chaînes du flux lui-même ne sont envoyées que si elles ont la
forme attendue (`StreamWords`) : une étiquette de langue BCP-47, une chaîne de codecs RFC 6381, un type MIME, un nom de
décodeur. Les messages d'erreur ne sont jamais lus : seulement les noms de code et de classe. Chaque type d'événement
est une entrée de `DiagEvent` ; `DiagnosticsPrivacyTest` met l'adresse, l'hôte, l'identifiant, le mot de passe et les
paramètres d'un faux flux Xtream dans chacun, titres compris, et vérifie qu'aucun n'est dans les lots.

## iPhone, iPad et Mac

L'édition TestFlight interne a le même interrupteur, les mêmes codes et le même relais qu'Android, et n'envoie que des
événements de lecture : les lignes marquées « tous » ci-dessus, sans titre ni aucun autre nom. Ce qui diffère :

- **Quitter l'écran**, c'est, sur iPhone et iPad, l'app qui passe en arrière-plan et, sur Mac, toutes ses fenêtres
  masquées, réduites, fermées ou recouvertes. L'image dans l'image garde la session, mais sa fenêtre ne peut pas montrer
  le point rouge.
- **Un lecteur déjà ouvert** quand la session démarre est suivi aussitôt.
- `session.start` a `app`, `versionCode`, `model` (`iPhone16,1`), `system` (iOS, iPadOS, macOS), `systemVersion` et `tv`
  (false) ; `memory` a `usedMb` ; `network.capabilities` n'a que `network` (wifi, ethernet, cellular, other, none).
- `stream.open` n'a ni `title` ni `subtitle` et ajoute `engine` : `AVPlayer`, `AVPlayer remux` (un film MKV converti sur l'appareil) ou `VLC`.
- Une erreur est son origine et son numéro (`NSURL -1011`), dans `code` et `causes` ; `load.error` a `code` et `http`.
  VLC ne dit pas pourquoi il a échoué (`VLC 0`) et ne donne ni débit ni fin de ce qui est chargé.
- `format.chosen` a `track` et `bitrate` ; `tracks` a le nombre de pistes audio et de sous-titres ; `recovery.error` n'a
  pas `retryAfterS` ; une chaîne a `live.decision` et aucun événement `recovery.*` ; `stats` n'a ni `receivedBps`, ni `loading`, ni `loadingMs`, ni `loads` ; `video.firstFrame` n'a
  aucun champ.

**Ni titre, ni identifiant, ni adresse** : les types l'assurent. Un événement est fait de nombres, des énumérations de l'app, de numéros d'erreur,
de versions et de modèles à la forme vérifiée et du hachage d'un flux, jamais d'une chaîne libre (`DiagEvent`).
`DiagnosticsPrivacyTests` fait un événement de chaque type à partir d'une fausse adresse Xtream, de son identifiant, d'un
titre et d'une erreur qui les contient, et n'en retrouve aucun dans les lots.

## Coût (Android)

Dans un build ordinaire, rien n'est créé : aucune session, aucun écouteur sur le lecteur, aucun minuteur, rien de lu au
lancement, et `Diag` ne garde rien. Dans un build de diagnostic, désactivé, la courte liste du lancement et des actualisations
est gardée et, tant que le lecteur est ouvert, ce qu'il fait (`PlaybackRecord`) : un petit objet par seconde pour un film qui
passe bien, ni sérialisé, ni haché de nouveau, ni envoyé (`PlaybackRecordTest` les compte). `RecoveryDriver`, `StreamLoadErrorPolicy` et `SourceSwitching` gardent
`DiagnosticsSink.None`, dont `isOn` est faux : ils ne construisent aucun événement. `PlayerDiagnosticsTest` vérifie
que le lecteur d'un build ordinaire ne crée aucun collecteur et n'est pas écouté. Activé, chaque événement est un petit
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
garde que le SHA-256 du jeton de chaque session, et un jeton n'écrit que dans sa propre session. Les seules
limites portent sur le trafic : 20 saisies de code par heure au total, justes ou fausses, et 20 sessions par heure ouvertes sans
code par [Signaler un problème de lecture](#signaler-un-problème-de-lecture-android), marquées `report` dans la liste des sessions. Les données sont effacées 24 heures
après le début d'une session, et la liste des sessions récentes l'oublie alors aussi ; une session garde 8 Mio au
plus, une requête 64 Kio et 200 événements.

### L'adresse du relais

L'adresse n'est pas dans ce dépôt. Gradle la lit dans la variable d'environnement `ONDO_DIAGNOSTICS_RELAY` au moment du
build (`https://` et un hôte, rien d'autre) vers `BuildConfig.DIAGNOSTICS_RELAY`. **Sans la variable, le build n'a pas
de diagnostic en direct dans les Réglages** : c'est le cas d'un build local, de la CI et des tests, qui utilisent
`https://relay.example.com`.

**Les testeurs internes en reçoivent un après chaque build ordinaire** (celui d'un push ou de *Ship*). Une fois que le test
fermé a pris ce build, *Release Android* se relance lui-même, depuis `main`,
pour le même commit avec le diagnostic : son version code est plus élevé, il prend donc la place du build ordinaire en
test interne, et seulement là. Entre les deux, environ 6 minutes, les testeurs internes peuvent recevoir le build ordinaire.
**Tant que Google examine quelque chose et retient ce build, les testeurs internes ont le build ordinaire, sans
diagnostic** : Google Play cesse vite de lister un build que seul le test interne avait une fois qu'un autre le remplace,
et le test fermé ne l'aurait jamais. *Play catch-up* l'envoie une fois l'examen terminé, puis lance le build avec
diagnostic. Pour la même raison, une exécution avec *diagnostics*, même à la main, est refusée tant qu'un build ordinaire
attend.

La seconde exécution est celle de `main` : son workflow, `.github/scripts`, fastlane et ses gems sont ceux du dernier
commit de `main`. Seul `android/` vient du commit demandé : les fichiers Gradle de ce commit construisent donc le
bundle, avec son propre nom de version, et lisent l'adresse du relais et la clé de signature ; la clé Google Play ne va
qu'au fastlane de `main`. Avant toute construction, elle refuse, en disant pourquoi, un commit qui n'est pas dans l'historique de `main`, un
commit plus ancien que le dernier build ordinaire reçu en test interne (une exécution tardive ferait reculer le test
interne), et un commit dont le `build.gradle.kts` ne lit pas l'adresse du relais ou le version code.

Elle n'est pas lancée tant qu'une autre exécution attend ou tourne dans la file de publication, et un avertissement sur la
première le dit. *Play catch-up* (toutes les heures) la lance alors, quand rien n'attend le test fermé. Deux essais en
tout par build ordinaire, quel qu'en soit le résultat ; une exécution verte dont Google Play n'a rien pris en est un
(ensuite à la main : depuis `main`, avec *diagnostics* et le *commit* complet). La livraison d'un push remplace celle qui
attend encore, et apporte la sienne.

À la main, pour le code d'une branche : *GitHub → Actions → Release Android → Run workflow*, sur cette branche, piste
`internal`, *diagnostics* coché. Seule une exécution avec *diagnostics* prend l'adresse, dans le secret GitHub du même nom
(ses journaux la masquent donc) ; *diagnostics* avec un tag ou une autre piste arrête l'exécution, et un build ordinaire
ne l'a jamais. Le build part sans la fiche, son bundle n'est pas gardé en artefact public, et il reste en
test interne : l'exécution a pour titre « Release Android with diagnostics », et l'étape du test fermé, *Play catch-up*
et *Promote Android* retrouvent l'exécution d'après le version code (son numéro est le code moins 1000) et refusent un
tel build, ou un build dont ils ne peuvent pas lire l'exécution (`.github/scripts/diagnostics_build.py`). Un build
ordinaire qu'il aurait remplacé avant que le test fermé ne l'ait est encore cherché parmi les bundles que Google Play
détient. La Play Console n'a pas ce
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
  sessions, signalements), `DiagnosticsSession` (file, lots), `PlaybackRecord` (les dernières minutes de lecture), `DiagnosticsData` (`Anonymizer`,
  `DiagnosticsJson`, `DiagnosticsSecrets`, `DiagnosticsQueue`), `RelayClient`, `DeviceFacts`, `DiagnosticsSink` ;
  `Diag` (ce que le reste de l'app appelle, `EarlyEvents`, `Durations`), `UiRecorder` (images, touches, blocages),
  `PageWatch`, `RefreshRecord`, `ImageStats`, `ContentReport` (le catalogue).
- `android/app/src/main/kotlin/com/markedoe/ondo/player/PlayerDiagnostics.kt` : l'`AnalyticsListener` et la ligne de
  statistiques, créés par `PlayerActivity` seulement dans un build de diagnostic ; `PlaybackReport.kt` : son bouton ; à côté, `PlaybackMatch.kt` : ce qui était dit
  d'un titre face à son flux.
- `android/app/src/main/kotlin/com/markedoe/ondo/ui/components/LiveDiagnosticsSettings.kt` : les réglages et
  l'indicateur.
- Apple : `App/Diagnostics/` (la session, la file, les événements, le client du relais),
  `App/Player/PlayerDiagnostics.swift` (ce que dit un lecteur) et `App/Features/Settings/LiveDiagnosticsView.swift` (les
  réglages et l'indicateur).
