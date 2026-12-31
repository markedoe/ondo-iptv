# La réserve d'un film (Android)

*[English version](READ-AHEAD.md)*

Certains fournisseurs coupent la connexion d'un film toutes les demi-minutes, et mettent d'une seconde à une minute à
répondre de nouveau. Le tampon du lecteur est dans la mémoire de l'application (le tas Java, 384 Mo sur beaucoup de box TV
pour toute l'application), ce qui laisse quelques secondes à un film 4K. Une réserve hors de cette mémoire est lue en
avance : une coupure se passe sur la réserve, et le film continue.

Pour les films, les épisodes et les replays qui sont un seul fichier. Jamais pour une chaîne (elle reste au direct) ni pour
une liste HLS (ses segments sont demandés un par un).

Les règles sont dans le cœur (`core/playback/ReadAheadRules.kt`), le travail dans l'application : `player/ReadAhead.kt` (la
réserve et son fil d'exécution), `player/FilmConnection.kt` (la requête), `player/ReserveStore.kt` (la mémoire et le
fichier), `player/ReadAheadWatch.kt` (ce qu'elle dit).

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
  est réessayé deux fois, un fichier absent (404, 410) n'est pas redemandé.
- **Un serveur sans `Range`, ou une autre longueur** à la nouvelle demande : le film ne peut pas reprendre sans qu'on le
  voie. Le lecteur l'apprend une fois la réserve jouée, et fait ce qu'il faisait avant.
- **Un saut** dans la réserve ne demande rien, même pendant une coupure. En dehors, la requête en cours est arrêtée et la
  nouvelle part aussitôt. Ce que le film garde derrière l'image rend le retour de 10 s instantané, quand cela tient dans la
  moitié de la réserve (pas pour les films les plus lourds, où l'avance compte plus).
- **Un film rouvert** par la reprise, par Réessayer ou par une autre source repart de rien : ce qui a été lu peut être ce qui
  a échoué.
- **Derrière l'application**, une coupure attend le retour du spectateur.

### Remplie par étapes

Un fournisseur qui a coupé un film deux fois limite la durée d'une connexion, ou la lenteur de sa lecture. Dès lors, la
réserve se remplit aussi vite que possible, la connexion est fermée une fois pleine, et la suivante s'ouvre quand il en reste
un tiers : un film de 10 Mbit/s demande une connexion toutes les quelques minutes au lieu d'une toutes les 30 secondes, et
aucune n'est coupée. Seulement si la réserve dure alors une minute ou plus ; un film plus lourd garde sa connexion. Un
fournisseur qui ne coupe pas garde une seule connexion pour tout le film, lue au plus deux fois plus vite que le film une
fois 60 s d'avance.

## Où elle est gardée

| | Mémoire (`SharedMemory`) | Disque |
|---|---|---|
| Utilisée | dès le début | pendant 10 minutes après une coupure qu'une mémoire pleine a à peine couverte |
| Taille | un quart de ce qu'Android a de disponible au-dessus du niveau où il ferme des applications, 384 Mo au plus, rien sous 32 Mo | un dixième de l'espace libre, 1 Go au plus, rien sous 2 Go libres |
| Limite | ne grandit que si l'appareil garde une marge ; réduite de moitié quand Android demande de la mémoire, rendue derrière l'application | 4 Go écrits par film |

Cette mémoire est hors de celle de l'application : le ramasse-miettes ne la voit pas. 384 Mo contiennent 50 s d'un film à
65 Mbit/s et plus de 3 minutes d'un film à 15 Mbit/s. Android 8.0 n'a pas cette mémoire : seul le disque y sert.

Le disque vient en second car la mémoire flash s'use à chaque octet écrit : un film de deux heures écrit en entier fait
13,5 Go à 15 Mbit/s et 58 Go à 65. Un disque plein, en panne, ou qui met plus de 1,5 s à écrire est laissé de côté, et le film
continue depuis la mémoire.

Le fichier n'a plus de nom dès qu'il est ouvert : Android le libère quand le film se ferme ou que l'application s'arrête, quelle
que soit la façon, rien d'autre ne peut l'ouvrir, et aucune sauvegarde ne prend le dossier de cache. C'est un passage, pas une
copie du film.

`CacheDataSource` de Media3 n'a pas été retenu : il garde ce que le lecteur lit, au rythme du lecteur ; lire en avance
(`CacheWriter`) est une seconde connexion ; et il garde un index et des fichiers, ce qui est un téléchargement.

## Ce qu'elle dit

[Diagnostic en direct](DIAGNOSTICS.fr.md) : `reserveMs` et `reserveDisk` dans `stats`, `readAhead.cut` pour chaque coupure
non vue, et `readAhead.low` quand il reste moins de 8 s, avec la raison : `SLOW` (quand il répond, le fournisseur envoie moins
que ce que le film demande : aucune réserve ne tient) ou `CUTS` (il envoie assez, mais s'absente trop longtemps). Le rapport du
lecteur dit la même chose.

## Sur Apple

Pas fait. L'équivalent, pour un fichier lu par AVFoundation, serait un `AVAssetResourceLoaderDelegate` qui répond depuis une
telle réserve ; pour le remux MKV de l'iPhone et de l'iPad, la même réserve sous son lecteur.
