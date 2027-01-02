# La réserve d'un film (Android)

*[English version](READ-AHEAD.md)*

Certains fournisseurs coupent la connexion d'un film toutes les demi-minutes, et mettent d'une seconde à une minute à
répondre de nouveau. Le tampon du lecteur est dans la mémoire de l'application (le tas Java, 384 Mo sur beaucoup de box TV
pour toute l'application), ce qui laisse quelques secondes à un film 4K. Une réserve hors de cette mémoire est lue en
avance : une coupure se passe sur la réserve, et le film continue.

Pour les films, les épisodes et les replays qui sont un seul fichier. Jamais pour une chaîne (elle reste au direct) ni pour
une liste HLS (ses segments sont demandés un par un).

Les règles sont dans le cœur (`core/playback/ReadAheadRules.kt`), le travail dans l'application : `player/ReadAhead.kt` (la
réserve et son fil d'exécution), `player/FilmConnection.kt` (la requête), `player/ReserveStore.kt` (la
mémoire), `player/ExternalReserve.kt` (la carte), `player/ReadAheadWatch.kt` (ce qu'elle dit).

## Comment ça marche

- **Une connexion, un fil d'exécution.** Il demande le film et remplit la réserve ; le lecteur lit dans la réserve, jamais
  sur le réseau. Une requête à la fois dans toute l'application, quel que soit l'écran : celle qui gêne est arrêtée, puis la
  suivante part. La requête est celle de Media3 (même pile réseau, mêmes en-têtes, mêmes redirections).
- **Rien ne s'ajoute au démarrage.** Les premiers octets vont au lecteur dès qu'ils arrivent.
- **Une coupure** : le même film est demandé à partir de l'octet atteint (`Range`), après 0,5 s, puis 1, 2, 4… 15 s. Un
  serveur qui n'envoie rien pendant 10 s au milieu d'un film compte comme une coupure.
- **Une vraie panne est gardée, pas cachée.** Une fois la réserve jouée, le lecteur reçoit la réponse même du serveur ou la
  coupure, avec son propre tampon encore devant l'image, et la [reprise](PLAYBACK-RECOVERY.fr.md) se fait comme sans
  réserve : à partir de là, seul le lecteur demande. En attendant, « occupé » (429, 503) attend son `Retry-After`, un refus
  (401, 403) est réessayé deux fois, puis toutes les 20 à 30 s, et une fois quand il reste peu ; un fichier absent (404, 410)
  n'est pas redemandé, ni un serveur dont les 8 dernières connexions n'ont presque rien donné. Tout ce qui peut échouer dans
  ce fil (un en-tête refusé par le système, plus de mémoire) est une panne de ce genre, jamais la fin de l'application.
- **Une réponse est vérifiée** : si elle donne une partie du film, la suivante est demandée ; si elle commence plus tôt que
  demandé, ce qui précède est passé ; si elle est compressée, elle est décompressée.
- **Un serveur sans `Range`, ou une autre longueur** à la nouvelle demande, après une coupure ou une connexion fermée
  exprès : le film ne peut pas reprendre sans qu'on le voie. Le lecteur l'apprend une fois la réserve jouée, et fait ce qu'il faisait avant.
- **Un saut** dans la réserve ne demande rien, même pendant une coupure. En dehors, la requête en cours est arrêtée et la
  nouvelle part aussitôt. Le film garde jusqu'à une minute derrière l'image, dans la moitié de la réserve au plus (un quart de la mémoire quand la carte sert), pour que
  quelques retours de 10 s à la suite soient instantanés ; un peu seulement quand pas même un retour n'y tient (les films
  les plus lourds, où l'avance compte plus).
- **Un film rouvert** par la reprise, par Réessayer ou par une autre source repart de rien : ce qui a été lu peut être ce qui
  a échoué. Le successeur d'un lecteur bloqué garde la réserve : les premiers octets du film et son index sont mis de côté
  pour lui, il ouvre donc le film sans rien demander. Le même lecteur préparé de nouveau après une erreur de décodeur aussi ;
  le nouveau lecteur essayé ensuite repart de rien, car ces octets peuvent être ce que le décodeur ne sait pas lire.
- **Derrière l'application, et après 30 minutes de pause**, la connexion est fermée et toute la mémoire rendue. Derrière
  l'application, rien n'est demandé, pour le lecteur non plus, jusqu'au retour du spectateur ; le film reprend où il en était.
- **Sur un réseau au volume compté** (le forfait d'un téléphone), pas plus de 60 s d'avance.
- **Les règles du lecteur voient ce qu'il faut** : un figement est jugé sur les octets pris par le lecteur, un fournisseur
  muet sur ceux qui arrivent.

### Remplie par étapes

Un fournisseur qui a coupé un film deux fois limite la durée d'une connexion, ou la lenteur de sa lecture. Dès lors, la
réserve se remplit aussi vite que possible, la connexion est fermée une fois pleine, et la suivante s'ouvre quand il en reste
un tiers : un film de 10 Mbit/s demande une connexion toutes les quelques minutes au lieu d'une toutes les 30 secondes, et
aucune n'est coupée. Seulement si la réserve dure alors une minute ou plus ; un film plus lourd garde sa connexion. Un
fournisseur qui ne coupe pas garde une seule connexion pour tout le film, lue au plus deux fois plus vite que le film une
fois 60 s d'avance.

## Où elle est gardée

En mémoire, hors de celle de l'application (`SharedMemory`), que le ramasse-miettes ne voit pas : un quart de ce qu'Android
a de disponible au-dessus du niveau où il ferme des applications, 384 Mo au plus, rien sous 32 Mo. Cela fait 50 s d'un film à
65 Mbit/s et plus de 3 minutes d'un film à 15 Mbit/s. Sans cette mémoire (Android 8.0, ou un appareil qui en manque), trois
morceaux de 2 Mo de l'application portent le film comme il vient.

Android 14 à 17 ne disent plus à une application à l'écran que la mémoire manque : le fil d'exécution regarde donc chaque
seconde, quel que soit celui qui l'a prise. Sous une fois et demie ce niveau, rien de plus n'est pris, et la moitié est
rendue si cela dure 10 s ; à ce niveau, la moitié est rendue aussitôt, puis au plus toutes les 5 s. Une
minute après le manque, et au film suivant, l'appareil est mesuré de nouveau. La première mesure vient après les premiers
octets du film, jamais avant.

Sauf si le spectateur a activé ce qui suit, rien n'est écrit sur le disque. `CacheDataSource` de Media3 n'a pas été retenu : il garde ce que le lecteur lit, au rythme du
lecteur ; lire en avance (`CacheWriter`) est une seconde connexion ; et il garde un index et des fichiers, ce qui est un
téléchargement.

### Sur un stockage externe, si le spectateur le demande

Réglages → Lecteur → **Réserve des films sur un stockage externe**, désactivé au départ et activé seulement après un
avertissement : chaque film est écrit sur une carte microSD ou une clé USB (« la carte » ci-dessous) pendant sa lecture, et la mémoire flash s'use à l'écriture. Le réglage est
propre à l'appareil : la synchronisation ne transporte aucun réglage, et les données d'Ondo sont exclues des sauvegardes et
des transferts d'Android.

- **Où** : le dossier de cache de l'application sur un stockage qu'Android dit monté, amovible et *non* émulé. Jamais le
  stockage de l'appareil, ni une carte configurée comme une partie de celui-ci. Android n'a pas de moyen public de distinguer une
  carte microSD d'une clé USB : une clé qu'il propose aux applications de la même façon sert aussi. Les Réglages et
  l'avertissement montrent celui qui servira, sous le nom que lui donne Android, et son espace libre : le premier qui a la place, dans
  l'ordre d'Android. C'est celui-là qui est retenu, et aucun autre n'est jamais écrit à sa place : s'il n'est plus là, le film se
  joue avec la mémoire seule, et les Réglages le disent. Sans aucun, le réglage ne s'active pas. Tant qu'il est désactivé, rien
  n'est créé sur aucun d'eux, même à l'ouverture des Réglages.
- **Combien** : un quart de l'espace libre, 2 Go au plus, rien sous 2 Go libres. Cela fait 11 minutes d'un film à 25 Mbit/s.
- **Quand** : une fois la mémoire pleine, dès le premier film. Les prochains morceaux à jouer restent en mémoire ; les suivants
  vont sur la carte, l'un après l'autre, dans un seul fichier dont les places resservent à tour de rôle : une carte est donc
  écrite dans l'ordre, sans trou (FAT32 et exFAT le rempliraient de zéros). Ils reviennent en mémoire avant que le lecteur n'y
  arrive. Il faut pour cela 32 Mo de réserve en mémoire, et au moins 4 s à jouer avant les morceaux de la carte,
  tampon du lecteur compris : une carte qui ne répond plus doit être repérée avant qu'ils soient joués.
- **Seulement avec un serveur qui donne un film à partir du milieu** : il l'a dit (`Accept-Ranges: bytes`, `Content-Range`) ou
  l'a fait. Sinon, ce que contenait une carte perdue ne pourrait pas être redemandé, et le film s'arrêterait là où il continue sans carte.
- **Personne n'attend la carte.** Elle a son propre fil d'exécution. Après un saut vers un morceau qui est sur la carte, le
  fournisseur est demandé à sa place au bout d'une demi-seconde. Une carte qui met pour un morceau la moitié du temps qui reste à jouer avant les siens (1 à 5 s, au moins 2 s juste après un saut), qui ne le rend pas
  avant que le tampon du lecteur soit presque vide, qui échoue, qui est pleine ou qui rend autre chose que ce qui a été écrit (chaque
  morceau a une somme de contrôle) est abandonnée pour le reste du film ; ce qu'elle contenait est redemandé au fournisseur
  pendant que la mémoire se joue ; les quelques morceaux déjà lus au-delà sont gardés s'ils sont au moins aussi nombreux. Après un échec, elle n'est pas réessayée avant la fermeture du lecteur.
- **Une carte retirée** : dès qu'Android l'annonce, le fichier est fermé (Android arrête les applications qui en gardent
  un ouvert) et le film continue.
- **Effacé** à la fermeture du film, quand le réglage est désactivé pendant sa lecture, derrière l'application et après 30 minutes de pause. Le fichier garde son nom tant qu'il
  est ouvert : le système de fichiers d'une carte ne rend pas la place d'un fichier sans nom après une coupure de courant. Ce
  qu'a laissé une application arrêtée brusquement est effacé à la prochaine utilisation de la carte, ou à l'ouverture des Réglages.

## Ce qu'elle dit

[Diagnostic en direct](DIAGNOSTICS.fr.md) : `reserveMs`, `reserveMb` et les champs de la carte dans `stats`, `readAhead.cut`
pour chaque coupure non vue, et `readAhead.low` quand il reste moins de 8 s, avec la raison : `SLOW` (quand il répond, le
fournisseur envoie moins que ce que le film demande : aucune réserve ne tient) ou `CUTS` (il envoie assez, mais s'absente
trop longtemps). Après un départ ou un saut, qui vident la réserve par nature, ce n'est dit qu'une fois la réserve remplie
de nouveau ou au bout de 20 s ; et `CUTS` seulement avec une coupure, ou du temps sans connexion, depuis ce moment et dans
la dernière minute. Le rapport du lecteur dit la même chose, et quand la carte commence à servir ou est abandonnée. Aucun
des deux ne contient le nom, l'identifiant ni le chemin de la carte.

## Sur Apple

Pas fait. L'équivalent, pour un fichier lu par AVFoundation, serait un `AVAssetResourceLoaderDelegate` qui répond depuis une
telle réserve ; pour le remux MKV de l'iPhone et de l'iPad, la même réserve sous son lecteur.
