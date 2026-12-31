# Reprise de la lecture

*[English version](PLAYBACK-RECOVERY.md)*

Un film ou un épisode qui s'arrête doit repartir tout seul, et ne doit jamais être remplacé par autre chose sans que
le spectateur dise oui. Cette page explique comment les lecteurs s'y prennent. Elle ne concerne que les films et les
épisodes de séries : les chaînes et les replays gardent la reconnexion qu'ils avaient, inchangée.

Les décisions sont dans les cœurs, avec les mêmes cas sur les deux plateformes : `PlaybackRecovery`,
`PlaybackAlternates` et `SourceMemory` dans IPTVCore (`Packages/IPTVCore/Sources/IPTVCore/Playback/`) et dans le cœur
Kotlin (`android/core/src/main/kotlin/com/markedoe/ondo/core/playback/`). Les deux suites de tests rejouent un même
fichier, `fixtures/playback-recovery/ladder.json`. Les apps ne font qu'exécuter les décisions : `RecoveryDriver` et
`SourceSwitching` sur Android (`android/app/src/main/kotlin/com/markedoe/ondo/player/`), `PlayerController+Recovery`
et `SourceSwitching` sur Apple (`App/Player/`).

## Ce qui est remarqué

- **Une erreur** du lecteur : la connexion, un délai dépassé, une réponse du serveur (403, 404, 429, 5xx…), le
  décodeur.
- **Un film qui ne démarre jamais** : rien n'a été lu 25 secondes après son ouverture (30 quand il reprend loin dans
  le fichier).
- **Un film qui s'arrête sans erreur** : l'image n'a pas bougé depuis 12 secondes et rien n'est arrivé du réseau non
  plus, ou l'image n'a pas bougé depuis 30 secondes quoi qu'il arrive. Une pause, un déplacement et le temps où
  l'appareil dormait ne sont pas un blocage.
- **Un lecteur bloqué avec sa réserve pleine** (Android, `StuckPlayer`) : il devrait lire, 12 secondes ou plus sont
  chargées d'avance (ou 2 une fois le chargement d'un film arrêté), et depuis 8 secondes ni la position ni le décodeur n'ont bougé.
  ExoPlayer attend ainsi pour toujours, sans erreur, quand l'une de ses parties n'est jamais prête. Un démarrage lent,
  une pause, un déplacement et un décodeur encore en route vers l'image n'en sont pas. La même règle surveille les
  chaînes et le replay.
- **Un film qui arrive au compte-gouttes** : une fois lancé, l'image est restée immobile 40 secondes en tout sur les 90
  dernières, en courts arrêts (il joue un instant, puis attend de nouveau pendant que les données arrivent peu à peu).
  Chaque arrêt seul est plus court que les limites ci-dessus. La première fois la même source est rouverte ; la
  suivante le spectateur est interrogé : sur une autre source ou, quand il n'y en a pas à proposer, « Cette source est
  trop lente : la vidéo s'arrête sans cesse. » avec **Réessayer** (la source est rouverte là où en est le film) et
  **Continuer d'essayer**. Après Continuer d'essayer la source continue telle quelle, lente mais regardable, jusqu'à
  Réessayer, une autre source ou un déplacement hors de ce qui était chargé (de même après Continuer d'essayer à la question sur une autre source) ; après 2 secondes d'attente de l'image, une petite ligne dit
  « Source lente : en attente de la vidéo… ». Sans réponse, une minute de bonne lecture ferme la question et la source
  est de nouveau surveillée. Un compte-gouttes ne mène jamais à
  l'erreur : seuls les arrêts au-delà des limites ci-dessus et les erreurs y mènent.
- **Une fin loin de la fin** : le serveur a fermé la connexion et le lecteur l'a prise pour la fin du fichier. Plus de
  30 secondes (ou 2 % de la durée) avant la fin, c'est une panne, et le film n'est pas marqué comme vu. Un flux de
  durée inconnue se termine quand il se termine.
- **Le réseau** qui part et qui revient.

## Ce qui est tenté, sur la même source

Chaque panne prend la marche suivante d'une courte échelle, affichée « Reconnexion… 2/4 » dans une petite ligne qui
ne prend pas le focus et ne bloque rien :

1. Trois fois, la connexion est fermée, puis rouverte après une attente qui double à chaque fois (1 s, 2 s, 4 s…
   30 s au plus), avec une part de hasard pour que beaucoup de lecteurs ne reviennent pas ensemble.
2. La quatrième fois, le lecteur lui-même est reconstruit avant que la source rouvre.
3. Ensuite l'erreur s'affiche, avec Réessayer, qui reprend l'échelle au début. La connexion est fermée derrière elle.

Un lecteur bloqué avec sa réserve pleine a ses propres marches, comptées à part, chacune après 5 secondes de blocage de plus : un déplacement
d'une demi-seconde dans ce qui est chargé, puis un lecteur neuf (décodeurs et sortie audio neufs aussi), puis l'erreur
avec les autres sources. Quand une image s'affiche et que les compteurs disent qu'aucun son n'est sorti même après ces
deux marches, l'image est lue sans le son et une ligne le dit : jamais avant, une sortie audio peut n'être que lente à
s'ouvrir. Le lecteur neuf garde la vitesse et le sous-titre téléchargé. Le panneau Audio ou l'ouverture suivante essaie de nouveau le son.

Rien n'est tenté quand l'app n'est pas à l'écran : une attente est coupée, le retour du réseau est seulement noté, et
ce qui attendait est fait au retour de l'app.

Une erreur de décodeur a ses deux marches à elle : la source est préparée de nouveau tout de suite, puis le lecteur
est reconstruit.

Des règles qui valent à chaque marche :

- **Jamais depuis le début** : le film rouvre deux secondes avant le dernier endroit lu.
- **Jamais deux connexions** : l'ancienne est fermée avant que la nouvelle s'ouvre. Beaucoup de fournisseurs
  autorisent une connexion par compte, et une seconde est refusée ou coupe la première.
- **La parole du fournisseur est respectée** : une réponse « occupé » (429, 503) attend le temps que demande son
  `Retry-After` (deux minutes au plus) et le dit (« Le fournisseur est occupé. Nouvel essai dans 12 s »). Un refus
  (401, 403) n'est essayé que deux fois, à trois secondes d'écart ; un fichier absent (404, 410) n'est pas réessayé : l'erreur s'affiche avec les autres sources. Une réponse qui ne se lit pas comme un film est d'abord rouverte deux fois : un fournisseur occupé répond souvent une page, ou rien, à la place du film.
- **Sans réseau rien n'est tenté et aucune marche n'est dépensée** : « En attente du réseau… », puis le film continue
  au retour du réseau, depuis l'écran d'erreur aussi. L'attente a une fin : une minute si l'appareil a malgré tout un
  réseau qui fonctionne, trois minutes sinon ; les marches reprennent alors jusqu'à la question et l'erreur, et le
  réseau annoncé de retour plus tard réessaie encore l'erreur une fois.
- **Une minute de bonne lecture** rend l'échelle entière. Pas plus de 12 marches en cinq minutes, quoi qu'il arrive.
  Trois pannes en dix minutes font quand même demander une autre source (plus bas), avec ou sans bonnes minutes entre elles ;
  une bonne minute après cette question la ferme, et la panne suivante la pose à nouveau.
- **Une pause reste une pause** : le film rouvert, même dans un nouveau lecteur, reste en pause si le spectateur ou la
  minuterie de sommeil l'y avait mis. Réessayer et un changement de source le lancent.
- **Jamais l'indicateur d'attente seul** : l'image ne reste pas immobile plus de 30 secondes sans une question, une ligne
  qui dit ce qui se passe ou l'erreur à l'écran, que le titre ait d'autres sources ou non.

## Une autre source : demandée, montrée, annulable

Un titre a souvent plusieurs sources : les autres flux de sa pastille, ses autres qualités, ses autres langues
([VERSIONS.fr.md](VERSIONS.fr.md)) ; pour un épisode, la même saison et le même numéro d'épisode dans les autres
versions de la série.

- **Demandée.** Le lecteur ne change jamais de source tout seul. Après la deuxième panne de suite, la troisième en dix minutes, ou dès qu'une réponse du serveur met la source en cause, il demande, par-dessus
  la vidéo, qui continue d'être essayée : « Cette source ne répond pas. Passer à HD · Français ? » avec **Changer** et
  **Continuer d'essayer**. Elle s'affiche dès qu'elle est due. Sur une TV les commandes et leurs panneaux se ferment pour elle et ne s'ouvrent pas par-dessus tant qu'elle n'a pas de réponse, et « À suivre » attend derrière elle ; Lecture/Pause, retour et avance rapides n'y font rien, sauf Lecture sur un film déjà en pause ; sur un téléphone elle s'affiche par-dessus les commandes, qui restent, au-dessus de la barre de temps et de ses boutons, et pas quand l'écran est verrouillé : elle s'affiche une fois déverrouillé. Pour une source trop lente elle dit « Cette source est trop lente. Passer à HD · Anglais ? ». Les autres sources mettent un moment à être trouvées : si la source se remet à bien jouer entre-temps, ou si la minuterie arrive à son terme, rien n'est demandé. La minuterie de sommeil, à son terme, met le film en pause et ferme la question, qui peut revenir une fois la lecture reprise. Sur une TV, Continuer d'essayer a le focus (OK pressé sur une image figée ne change rien) et Retour continue d'essayer. Une source refusée n'est plus
  proposée pour ce titre. Une autre langue est dite dans la question (« HD · Anglais (autre langue) ») et vient après
  la même langue. Quand tous les essais ont échoué, l'erreur liste jusqu'à trois autres sources sous Réessayer.
- **Montrée.** Un changement est dit pendant huit secondes : « Changement : Full HD · Français → HD · Français ». Le bloc
  du titre porte ensuite la source en lecture.
- **Annulable.** « Revenir à la version précédente » est dans cet avis et reste dans le menu du lecteur jusqu'à la
  fermeture du titre. Il lit la source précédente là où le film en est.
- **Rien n'est gardé.** Un changement vaut pour cette lecture. La version choisie pour le titre, celle que sa fiche
  ouvre et sa progression ne sont pas touchées.
- **Noté.** Chaque changement (heure, de, vers, pourquoi) est dans le panneau d'informations du lecteur et dans le
  rapport de problème, sans aucune adresse.

Une source qui a échoué à tous les essais est retenue 30 minutes, par playlist, sur l'appareil seulement (jamais
synchronisée). Elle ne change que l'ordre des propositions : une source qui a échoué est proposée en dernier. Rien
n'est retenu contre une source quand l'appareil est hors ligne. Dès
qu'elle relit une minute d'affilée (pas à sa première image : une source qui saccade et revient un instant reste
retenue), elle est oubliée et proposée à sa place.

## Les actualisations attendent la fin de la lecture

Tant qu'un lecteur est ouvert (film, épisode, chaîne ou replay ; en pause, en image dans l'image, en arrière-plan ou
en multivue compris), aucune actualisation de playlist, de catalogue, de guide ou de métadonnées ne tourne, quelle que
soit son origine : elle partagerait la connexion du fournisseur, le réseau, le processeur et la mémoire avec le flux.
Une actualisation déjà en cours quand la lecture commence est arrêtée ; le catalogue et le guide affichés et
enregistrés restent entiers. Ce qui a été retenu ou arrêté s'exécute une fois, 30 secondes après la fin de la
lecture ; passer à un autre titre, épisode ou chaîne ne le lance pas. La lecture retient tout aussi longtemps qu'elle
dure : une chaîne laissée toute la journée garde son catalogue jusqu'à sa fermeture. Une lecture en échec (son erreur
à l'écran), ou en pause depuis plus de 30 minutes sans interruption, ne compte plus comme une lecture : ce qui
attendait s'exécute alors, et s'arrête de nouveau quand la lecture reprend. Ce qui est retenu ou arrêté depuis plus de
24 heures s'exécute dès la fin de la lecture au lieu de 30 secondes après. La progression et l'historique restent
enregistrés. Ce qui manque et sert tout de suite est toujours demandé : les épisodes d'une série, le programme en
cours de la chaîne regardée. Une actualisation demandée entre-temps indique qu'elle attend. Ajouter une playlist, ou
changer son adresse, n'est pas une actualisation : elle est vérifiée auprès du fournisseur et chargée tout de suite ;
seul son guide attend la fin de la lecture. Une actualisation qui rapporte la même playlist n'enregistre, ne
reconstruit et ne redessine rien : seule la date de dernière mise à jour change.

Sur Android, le travail sur tout un catalogue (ses versions regroupées, les rangées de l'accueil et des onglets
calculées) et l'index du guide attendent de la même façon, et le programme en cours d'une chaîne vient du guide gardé
sur l'appareil, lu une fois un moment après son image quand Ondo s'est ouvert sur cette chaîne. La même playlist
téléchargée de nouveau ne change rien : les titres qui n'ont pas changé restent tels quels, en mémoire comme sur le
disque, et rien de ce qui en est tiré n'est refait.

Le catalogue Xtream est demandé deux listes à la fois au lieu des six ensemble.

## Points ouverts

- Apple : AVFoundation ne donne pas le `Retry-After` de la réponse, donc un fournisseur occupé est attendu avec les
  délais ordinaires. Ses codes de réponse sont lus dans le journal d'erreurs quand il les a.
- Apple : le second moteur (VLC) ne prend que l'agent utilisateur et le référent ; les autres en-têtes de la playlist
  ne sont pas envoyés avec lui.
- Apple : pour les films et les épisodes, l'agent utilisateur passe désormais par la clé publique
  `AVURLAssetHTTPUserAgentKey`. Les autres en-têtes de la playlist, et tous les en-têtes d'une chaîne, passent encore
  par l'option `"AVURLAssetHTTPHeaderFieldsKey"`, qu'AVFoundation ne documente pas. Son usage n'a pas été étendu ; la
  remplacer (un chargeur de ressources) reste à décider.
- Chaînes : rien ici ne s'applique. Une chaîne bloquée, une autre version d'une chaîne et la même chaîne dans une autre
  playlist ne sont pas traitées. Sur Apple, une chaîne que le fournisseur ferme, qui se bloque ou qui échoue après
  s'être ouverte se reconnecte d'elle-même 5 fois de suite au plus, aussitôt la première fois, puis après 1, 2, 4
  et 8 s (avec la variation aléatoire), puis affiche l'erreur avec Réessayer (`LiveReconnects`) ; le compte est oublié
  après une minute d'images qui avancent sans interruption, pas quand le flux s'ouvre. Android suit la même règle,
  les mêmes nombres et les mêmes attentes (`LiveReconnects` aussi) pour une chaîne que son serveur ferme et pour une
  chaîne qui échoue après avoir joué ; une chaîne qui ne s'est jamais ouverte affiche l'erreur aussitôt, un blocage
  attend les délais du lecteur lui-même, et les autres adresses de la chaîne sont essayées avant l'erreur : une adresse
  fermée deux fois laisse la place à la suivante, qui a ses deux fermetures et ses reconnexions à elle. Les attentes suivent la
  chaîne, pas l'adresse : seule la première ouverture après une minute d'images est immédiate, chacune des suivantes
  attend plus longtemps (8 s au plus), changement d'adresse compris, et il y en a 10 au plus en tout, changements comptés. Une fois la
  chaîne arrêtée, une minute sans image qui avance mène à l'erreur dans tous les cas. Changer de
  chaîne et Réessayer n'attendent jamais. Sur AirPlay ou en image dans
  l'image, le lecteur reste ouvert, en pause, pendant l'attente, pour que ni l'un ni l'autre ne s'arrête.
- Sur Android, une chaîne dont l'adresse redirige est rechargée là où elle a été menée, comme le fait Media3 ; quand cet
  endroit refuse (HTTP 4xx), la même requête redemande l'adresse de la chaîne et continue de là (`RedirectedPlaylists`) :
  pas de coupure, et aucune reconnexion comptée. Sur Apple, AVFoundation recharge la liste lui-même et ne dit pas depuis
  quelle adresse : un refus finit dans les reconnexions ci-dessus.
- Sur Android, une chaîne ou un replay bloqué avec sa réserve pleine suit les mêmes marches (un petit déplacement, un lecteur
  neuf), puis l'adresse suivante de la chaîne, puis l'erreur ; elles repartent du début après une minute d'images.
- Sur Apple, une chaîne en direct immobile pendant 12 s compte comme une chaîne fermée par son fournisseur.
- Sur Apple, une chaîne ou un replay dont le lecteur a de quoi lire (AVPlayer le dit, 2 secondes ou plus d'avance) et qui
  reste immobile 8 secondes suit les mêmes marches : un petit déplacement, 5 secondes plus tard un lecteur neuf, 5
  secondes plus tard l'adresse suivante, sinon l'erreur avec Réessayer. Un replay lu par VLC, qui ne dit pas ce qu'il a
  en réserve, reçoit un lecteur neuf après 30 secondes, puis l'adresse suivante ou l'erreur après 30 de plus. Les films et
  les épisodes sont surveillés par la règle de blocage ci-dessus. Reconnexion automatique désactivée, le petit
  déplacement est suivi de l'erreur.
