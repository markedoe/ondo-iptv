# Fonctionnalités

*[English version](FEATURES.md)*

Tout ce que fait Ondo, plateforme par plateforme, en détail. Pour apprendre à s'en servir, voir le [README](../README.fr.md).

## iPhone, iPad et Mac

- **Accueil** : films et séries à la une dans un grand cadre arrondi (titre, informations et boutons à
  l'intérieur) : les sorties récentes, selon leur date de sortie, chacune avec son jour de sortie (voir le carrousel plus bas), films et séries en cours (une rangée chacun), Ma liste, nouveautés, tendances ; le direct en
  dernier ; la date de dernière mise à jour de la playlist, au-dessus de son nom. Des pages noires, du blanc pour
  ce qui est choisi ; les cartes se soulèvent sous le pointeur, le focus du clavier ou le doigt.
- **Films & séries** : grilles d'affiches triées par ordre de la playlist, nom, date d'ajout, date de sortie
  ou note (celle de TMDb d'abord avec un jeton, voir TMDb plus bas), **la note TMDb sur chaque affiche et chaque carte de
  Continuer à regarder** (une étoile et « 7,8 » en français, dans le coin inférieur de début ; la même que la note TMDb de
  la fiche du titre, d'après ce que TMDb a dit et ce que l'appareil a gardé, jamais celle du fournisseur ; VoiceOver dit
  « Note TMDb 7,8 » après le titre), une coche sur l'affiche de chaque titre déjà vu (une série
  une fois tous ses épisodes vus), **Marquer comme vu / Marquer comme non vu** sur sa fiche (chaque épisode aussi), films déjà vus masqués si vous le souhaitez (la recherche et Ma liste les gardent), **versions d'un film ou d'une série
  regroupées** (4K, Dolby Vision, HD, VOSTFR… : le titre une fois, ses versions en badges sur sa fiche ;
  [VERSIONS.fr.md](VERSIONS.fr.md)), **le son et les sous-titres choisis gardés pour chaque film et chaque
  série**, avec les langues de chaque profil ([TRACKS.fr.md](TRACKS.fr.md)), fiches (synopsis, casting,
  bande-annonce), saisons /
  épisodes, « Continuer à regarder », reprise, épisode suivant automatique, **tendances TMDb** ; **touchez un
  acteur ou un réalisateur** pour voir ses autres films et séries de la playlist (les séries d'après la liste
  du fournisseur, les films parmi les fiches déjà ouvertes et l'index des personnes gardé sur l'appareil, ou tous
  avec un jeton TMDb) ; un genre, l'année de sortie ou un prix (puis son festival) ouvre les
  titres qui le partagent ; quand l'image de fond du fournisseur manque ou ne se charge pas, la fiche affiche
  celle de TMDb (avec un jeton) ou l'affiche floutée.
- **Recherche** (la loupe en haut de chaque onglet sur iPhone) : chaînes, programmes, films et séries,
  **acteurs et réalisateurs par leur nom**, **filtrables par années de sortie** et **par festival ou cérémonie** (lauréats seulement si vous voulez).
- **Prix** : Palme d'or, Oscars, Lion d'or, Ours d'or, César, BAFTA, Golden Globes… sur les fiches des films
  (lauréat, en compétition ou nommé), Emmy, Golden Globes, BAFTA TV, International Emmy et prix Peabody sur les
  fiches des séries (lauréate ou nommée), et une rangée « Titres primés » dans Films et dans Séries. Les données viennent de
  [Wikidata](https://www.wikidata.org) (CC0), sont embarquées dans l'app et rapprochées sur l'appareil ; un
  workflow mensuel les rafraîchit et les apps récupèrent le fichier plus récent une fois par semaine, sauf si
  c'est désactivé dans les Réglages ([tools/awards](../tools/awards/README.fr.md)).
- **Sources** : playlists M3U / M3U8 (URL ou fichier), comptes **Xtream Codes** (API ou « forcer M3U »),
  XSPF, JSON ; plusieurs playlists, actualisation automatique.
- **TV en direct** : s’ouvre sur Ma liste ; catégories, numéros, logos, programme en cours + progression, récents, recherche ;
  chaînes masquées, renommées ou renumérotées.
- **Guide TV** : XMLTV (gzip), guide du fournisseur et/ou URL personnalisées, grille aux titres
  « collants », fiche programme, décalage horaire, repli sur l'EPG court Xtream, **association manuelle
  chaîne ↔ guide**, **recherche dans les programmes**, **rappels** (notifications locales).
- **Replay** (catch-up) : Xtream `timeshift`, modes M3U `default`, `append`, `shift`, `flussonic` ;
  **redémarrer le programme en cours**, revoir un programme passé et revenir au direct depuis le lecteur,
  **pause du direct** (fenêtre DVR HLS, sinon reprise via l'archive).
- **Lecteur** : deux moteurs — **AVPlayer** (PiP, AirPlay, HDR) et **VLC** (MKV, AVI, TS…) avec bascule
  automatique —, **films MKV remuxés pour AVPlayer** sur iPhone et iPad (VLC les lit sur Mac), sans transcodage (HDR10, HLG, Dolby Vision,
  Dolby Atmos, PiP), VLC lisant ceux qu'il ne sait pas décoder, zapping, pistes audio / sous-titres, **sous-titres SRT externes**, synchronisation des sous-titres, **recherche de
  sous-titres en ligne** (OpenSubtitles, SubDL et SubSource avec votre clé, vérifiée auprès du service à l'enregistrement, Addic7ed sans clé, désactivé par défaut), format d'image,
  vitesse, minuterie, verrouillage, gestes (iPhone), paysage forcé, reconnexion automatique, bascule vers
  une autre version d'une chaîne morte, erreurs expliquées, écran verrouillé / touches média, raccourcis
  clavier, menu Lecture, une fenêtre par flux et **plein écran** (bouton, touche F, double-clic) sur Mac ;
  **reprise** au point exact, **dernière chaîne**, **zapping par numéro**,
  panneau chaînes / guide dans le lecteur ; **mémoire tampon** réglable pour le direct et pour les films et
  séries, **statistiques du flux** qui distinguent un gel dû au réseau d'un gel dû au lecteur et montrent le
  format (MKV, MP4…), et **Signaler un problème…** : un rapport de lecture sans adresse, identifiant ni titre (sur Apple, aussi un bloc sur les données de l'app :
  noms, tailles et dates des fichiers, jamais leur contenu), à
  partager ou envoyer dans un ticket GitHub. Les fiches des films et séries indiquent le format qu'envoie le
  fournisseur.
- **Un film ou un épisode qui s'arrête** est rouvert là où il en était (image figée, connexion coupée, retour du
  réseau), avec une petite ligne « Reconnexion… » ; une autre version n'est lue que si vous dites oui, le changement
  est affiché et peut être annulé ; une source qui reste trop lente n'est pas rouverte sans fin : Ondo demande s'il faut
  réessayer ou la garder telle quelle ; et les actualisations de playlist et de guide attendent la fin
  ([PLAYBACK-RECOVERY.fr.md](PLAYBACK-RECOVERY.fr.md)).
- **Diffusion** : **AirPlay** (iPhone, iPad, Mac : la vidéo part vers la TV, pas seulement le son) et
  **Chromecast** (iPhone, iPad).
- **Multivue** (iPad, Mac) : jusqu'à 4 chaînes, un seul son actif.
- **Profils** (« Qui regarde ? »), PIN de profil, **profils enfant**, contrôle parental par PIN
  ([PROFILES.fr.md](PROFILES.fr.md)).
- **Ma liste** (un onglet sur iPhone) : films, séries et chaînes au même endroit, réordonnables ;
  **collections** pour les regrouper à votre façon.
- **Catégories** : masquez d'un coup une langue ou un pays (les fournisseurs commencent le nom des catégories
  par des codes comme `|PT|` ou `FR:`), une règle qui couvre aussi les catégories ajoutées plus tard et chaque
  film, série ou chaîne dont le nom lui-même commence ou se termine par ce code (`|PT| …`, `[PT] …`, `PT - …`,
  `… (PT)`), où qu'il soit classé, et, dans une catégorie sans code de langue, chaque film ou série dont la
  description donnée par le fournisseur est dans cette langue (sauf si un autre code de cette langue est gardé, comme
  `PT` quand `BR` est masqué ; une description en anglais ne masque jamais rien) ;
  proposé une fois quand une playlist en compte beaucoup (garder vos langues, choisir, ou plus tard) ;
  masquez de la même façon un **style** (manga et anime, enfants, documentaires…) ou n'importe quel mot des noms
  de catégories (Bollywood…) ; ou masquez les catégories une par une. Le bouton de filtre est sur les écrans
  Films, Séries et TV en direct.
- **Ordre des rangées** (Réglages) : les rangées de l'Accueil, Films et Séries dans l'ordre choisi, chacune affichée ou
  masquée (glisser pour déplacer) ; « Tous les films » / « Toutes les séries » en tête par défaut, avec le nombre de
  titres du catalogue : les derniers ajouts, puis Tout voir. Les nouvelles catégories vont à la fin, celle que le
  fournisseur retire garde sa place, et l'ordre se synchronise. Le carrousel de l'Accueil a son propre interrupteur,
  en tête sous Accueil : masqué, l'Accueil commence à sa première rangée. Chaque rangée qui contient plus qu'elle
  n'affiche (Nouveaux films, Nouvelles séries, Titres primés, sur l'Accueil aussi) finit par Tout voir : tous ses
  titres, dans l'ordre de la rangée.
- **Présélections** (Réglages → Mes présélections, ou Ordre des rangées → Nouvelle présélection) : des rangées à vous
  composées de tags (genres, récompenses, décennies, styles), un titre devant avoir l'un des tags ou tous, dans l'Accueil,
  Films ou Séries ; une nouvelle sélection chaque jour, les mieux notés sur TMDb plus souvent en tête et les titres déjà
  vus à la fin, avec Tout voir. Un genre est un seul tag quelle que soit la langue où votre fournisseur le nomme
  (Aventure, Abenteuer et Adventure), affiché dans la vôtre. Elles se déplacent et se masquent comme les autres rangées,
  sont propres à chaque profil, et se synchronisent.
- **Téléchargements** hors ligne (films, épisodes ; édition TestFlight, pas celle de l'App Store), avec leur vitesse et le temps restant, la raison en clair
  quand le fournisseur refuse, limite les connexions ou n'envoie rien, et leurs détails à partager.
- **Données** : sauvegarde / restauration JSON, cache vidable. Les affiches, les vignettes et les pages des films et
  séries restent sur l'appareil : elles s'affichent tout de suite au lancement suivant, et les pages s'ouvrent même
  quand le fournisseur ne répond pas.
- **TMDb**, avec votre propre jeton (Réglages → TMDb, vérifié auprès de TMDb à l'enregistrement, transmis par la
  synchronisation) : une rangée Tendances sur l'accueil ; les dates de sortie et les votes du carrousel de
  l'accueil ; pour les titres de l'accueil et les
  fiches que vous ouvrez, l'image de fond de TMDb quand celle du fournisseur manque ou ne se charge pas, la
  bande-annonce de TMDb (d'abord dans la langue de l'app, puis en anglais) quand le fournisseur n'en donne pas, le
  résumé de TMDb dans la langue de l'app à la place de celui du fournisseur (en anglais seulement quand le fournisseur
  n'en donne aucun), et le nombre de votes à côté de la note ; les photos du casting en rangée sur la fiche d'un titre (pour une série, le
  casting de toutes ses saisons et ses créateurs) ; pour la saison d'une série que vous affichez, l'image et le nom
  donnés par TMDb aux épisodes que le fournisseur laisse sans image ni titre ; les personnes que TMDb connaît dans la recherche, avec leur photo, et tous les
  titres de la playlist sur la page d'un acteur ou d'un réalisateur, sous sa photo. Les réponses de TMDb sont gardées
  sur l'appareil (30 jours, 7 pour un titre que TMDb ne connaît pas) : les fiches les affichent tout de suite, même
  hors connexion, et seul ce qui manque ou est ancien est redemandé, en arrière-plan, quelques requêtes par seconde.
  Un index local des acteurs et réalisateurs, rempli à partir des fiches et des listes de séries du fournisseur et de
  TMDb, trouve les personnes dans la recherche et leurs titres tout de suite, sans réseau. Une image du fournisseur
  cassée n'est plus essayée pendant 7 jours ; une image qui échoue sur une erreur réseau est réessayée une fois. Vider
  le cache efface le tout.
  Triée par note, une grille place d'abord la note TMDb, pondérée par son nombre de votes (un 9,8 donné par quatre
  votes ne passe pas en tête), puis les titres sans note TMDb, selon la note du fournisseur ; elle demande à TMDb en
  arrière-plan jusqu'à 100 de ses titres jamais demandés, et se retrie deux fois, pas à chaque réponse. Sans jeton,
  la note du fournisseur.
- **Synchroniser sur ce réseau** (Réglages, désactivé tant qu'on ne l'active pas) : iPhone, iPad et Mac se
  connectent aux appareils Android du même réseau où Ondo est ouvert et gardent les mêmes playlists, les profils avec
  leur Ma liste, leurs collections, leur progression, l'ordre des rangées, les présélections et les catégories
  masquées, le jeton TMDb et les clés des services de sous-titres (deux appareils Apple se synchronisent via un
  appareil Android). Adresses locales uniquement ([SYNC.fr.md](SYNC.fr.md)).
- **Aide** dans l'app (Réglages, et Aide, Aide Ondo sur Mac) : une page par fonctionnalité, dans chaque langue.
- **Laisser un pourboire** (Réglages) : trois pourboires facultatifs via l'App Store, qui ne débloquent rien ([TIPS.fr.md](TIPS.fr.md)).
- **Noter Ondo** (Réglages) : la page de l'App Store pour écrire un avis ; la demande de note du système, rarement,
  après un titre regardé jusqu'au bout, jamais dans un profil Enfants ([RATING.fr.md](RATING.fr.md)).
- **Langues** : français, anglais, espagnol, portugais, chinois (simplifié), arabe (de droite à gauche) et
  hindi.

## Android (téléphones, tablettes et TV)

- **Accueil** : carrousel des sorties récentes, selon leur date de sortie et jamais selon le jour où le fournisseur
  a ajouté un titre : les films sortis ces 90 derniers jours, les séries avec un épisode sorti ces 30 derniers
  jours (une série de 2014 avec un nouvel épisode cette semaine y est, une série sans rien de nouveau non), rien
  d'annoncé pour plus tard ; une seule carte par série et par film ; un autre choix chaque jour,
  le même toute la journée : d'abord ceux qu'il n'a pas encore montrés au profil, les mieux notés plus souvent en tête (note moyenne de TMDb
  pondérée pour les nouveautés, avec un jeton TMDb ; 5 votes au moins ; un petit bonus pour les plus récents), puis un
  tirage du jour parmi les autres ; un titre vu deux jours se repose deux semaines tant qu'il y en a d'autres, sauf
  nouvel épisode ; films et séries en alternance ; jamais un titre déjà vu, ni un titre en cours sauf si un épisode est sorti depuis ; masqué quand rien n'est sorti récemment ; chaque
  titre indique le jour de sa sortie (une série : « Nouvel
  épisode » et le jour) au lieu de son année. L'Accueil s'affiche aussitôt au lancement tel qu'il était la dernière
  fois, puis est recalculé derrière ; sur une TV, un premier démarrage dit à quelle étape il en est (« Préparation de
  l'accueil », « Étape 2 sur 3 ») et la barre du haut dit ce qui tourne en arrière-plan. Films et séries en
  cours (une rangée chacun ; appuyez longuement sur une carte, ou
  maintenez OK sur une TV, pour la retirer), Ma liste, nouveautés, chaînes ; la date de dernière mise à jour de la
  playlist, au-dessus de son nom.
- **Ordre des rangées** (Réglages) : les rangées de l'Accueil, Films et Séries dans l'ordre choisi, chacune affichée ou
  masquée (glisser sur un téléphone ; sur une TV, OK prend une rangée, Haut et Bas la déplacent, OK la pose, Retour
  annule) ; « Tous les films » / « Toutes les séries » en tête par défaut, avec le nombre de titres du catalogue :
  les derniers ajouts, puis Tout voir. L'ordre se synchronise. Le carrousel de l'Accueil a son propre interrupteur,
  en tête sous Accueil : masqué, l'Accueil commence à sa première rangée (sur une TV, le focus sur sa première carte).
  Chaque rangée qui contient plus qu'elle n'affiche
  (Nouveaux films, Nouvelles séries, Titres primés, sur l'Accueil aussi) finit par Tout voir : tous ses titres, dans
  l'ordre de la rangée.
- **Présélections** (Réglages → Mes présélections, ou Ordre des rangées → Nouvelle présélection) : des rangées à vous
  composées de tags (genres, récompenses, décennies, styles), un titre devant avoir l'un des tags ou tous, dans l'Accueil,
  Films ou Séries ; une nouvelle sélection chaque jour, les mieux notés sur TMDb plus souvent en tête et les titres déjà
  vus à la fin, avec Tout voir. Un genre est un seul tag quelle que soit la langue où votre fournisseur le nomme
  (Aventure, Abenteuer et Adventure), affiché dans la vôtre. Elles se déplacent et se masquent comme les autres rangées,
  sont propres à chaque profil, et se synchronisent.
- **Films & séries** : une rangée par catégorie, grilles filtrables et triées comme sur Apple (date de
  sortie comprise), une coche sur l'affiche de chaque titre déjà vu et Marquer comme vu / non vu sur sa fiche (chaque
  épisode aussi ; OK maintenu sur un épisode sur une TV), films déjà vus masqués si vous le souhaitez, versions d'un film ou d'une série regroupées (badges sur sa fiche,
  pastilles sur une TV ; [VERSIONS.fr.md](VERSIONS.fr.md)), fiches (Reprendre, Depuis le début,
  épisode suivant, saisons, la bande-annonce du fournisseur sur YouTube, Titres similaires) ; le nom d'un réalisateur ou d'un acteur ouvre ses autres
  films et séries (les séries toujours, les films parmi les fiches déjà ouvertes), et un genre, l'année ou un prix les titres qui le
  partagent.
- **TV en direct** : s’ouvre sur Ma liste ; catégories, programme en cours et suivant.
- **Recherche** (la loupe d'Accueil, Films, Séries, TV en direct et Ma liste ; sur une TV, dans la barre du haut après
  les onglets, une page à part que Retour ferme) : chaînes, films, séries et **acteurs et réalisateurs par leur nom**, filtrables
  par années de sortie ou par festival / cérémonie (lauréats seulement, au choix) ; pas de recherche dans les
  programmes. Elle s'ouvre vide à chaque fois, et un onglet choisi ensuite s'ouvre sur sa propre page. Un mot est trouvé n'importe où dans un titre (« dust »
  trouve « Stardust »), les titres exacts d'abord ; les catégories masquées (par langue, style ou mot) et les titres
  d'une langue masquée en sont écartés.
- **En-tête sur TV** : sur l'Accueil, les onglets Films et Séries et les titres d'une catégorie, d'un genre, d'une
  année ou d'un prix, le haut de l'écran montre l'affiche où se trouve la télécommande : son image, son année et ses
  genres, la note de TMDb, sa date d'ajout et son résumé. Maintenez OK sur une affiche pour l'ajouter à Ma liste ou
  l'en retirer. Les pages de genre, d'année et de prix ont le même bouton de tri qu'une catégorie. Dans Ma liste,
  les personnes gardent leur photo.
- **Actualisation automatique** des playlists (Réglages → Playlists) : seulement sur demande, toutes les 6 ou
  12 heures, chaque jour (par défaut) ou chaque semaine.
- **Guide TV** (le bouton calendrier de TV en direct) : une grille des chaînes choisies à cet endroit, et des
  **rappels**, une notification quelques minutes avant le début d'un programme.
- Onglet **Ma liste** : les films, séries et chaînes gardés, et vos **collections** (Collection sur la fiche d'un film
  ou d'une série), comme sur Apple.
- **Catégories** : masquées par code de langue ou de pays (`|PT|`, `FR:`…), par style ou par mot (manga,
  Bollywood…) ou une par une, comme sur Apple.
- **Profils** (« Qui regarde ? »), PIN de profil, **profils enfant**, collections partagées, comme sur Apple
  ([PROFILES.fr.md](PROFILES.fr.md)) ; les catégories adultes sont masquées par défaut.
- **Aide** dans les Réglages.
- **Laisser un pourboire** (Réglages) : trois pourboires facultatifs via Google Play, qui ne débloquent rien ([TIPS.fr.md](TIPS.fr.md)).
- **Noter Ondo** (Réglages) : la page d'Ondo dans le Play Store ; la carte de note de Google Play sur téléphones et
  tablettes, rarement, après un titre regardé jusqu'au bout ([RATING.fr.md](RATING.fr.md)).
- **Prix** sur les fiches des films et des séries et une rangée « Titres primés » dans Films et dans Séries, avec les mêmes données
  embarquées, mises à jour une fois par semaine sauf si c'est désactivé dans les Réglages.
- **Sources** : playlists M3U / M3U8, XSPF, JSON et comptes **Xtream Codes** (même cœur, porté en Kotlin et
  testé avec les mêmes cas).
- **Un film ou un épisode qui s'arrête** est rouvert là où il en était, et une autre version n'est lue que si vous
  dites oui, comme sur Apple ([PLAYBACK-RECOVERY.fr.md](PLAYBACK-RECOVERY.fr.md)).
- **Lecteur** (Media3 / ExoPlayer) : HLS, MPEG-TS, MP4, MKV, en-têtes du fournisseur, adresses de secours,
  reprise, image dans l'image, commandes multimédia ; une chaîne qui prend du retard revient d'elle-même au
  direct ; le **son et les sous-titres** que vous choisissez sont gardés pour le film ou la série, épisodes suivants compris, et
  chaque profil a ses langues pour le reste ([TRACKS.fr.md](TRACKS.fr.md) ; les sous-titres forcés restent affichés avec
  Désactivé) ; Plus → **Format d'image** (Ajuster, Remplir (rogner),
  Étirer, gardé pour les vidéos suivantes), **Taille des sous-titres** (de Petite à Très grande, gardée aussi),
  Sous-titres → **Synchronisation des sous-titres** (plus tôt ou plus tard par 0,1 s, gardée pour le film ou l'épisode) et
  **Minuterie de sommeil** (de 15 à 120 minutes, puis le lecteur se
  met en pause) ; erreurs expliquées, **mémoire tampon** réglable pour le direct et pour les films et séries, une
  mémoire tampon qui tient dans la mémoire de l'app (un film 4K se lit sur un boîtier TV),
  **statistiques du flux** qui distinguent un gel dû au réseau d'un gel dû au lecteur et montrent le format
  (MKV, MP4…), comme sur Apple, et **Signaler un problème…** : un rapport de lecture sans adresse, identifiant
  ni titre, à partager ou envoyer dans un ticket GitHub. Les fiches des films et séries indiquent le format
  qu'envoie le fournisseur.
- **Lecteur du téléphone** : ses propres commandes, avec des gestes : un toucher les affiche, deux touchers sur un
  côté sautent 10 secondes (les touchers s'additionnent), un doigt posé lit en 2×, des glissements règlent la
  luminosité et le volume, un pincement remplit l'écran, un verrou ; Sous-titres, Audio, Vitesse et Format d'image
  dans des volets ; **À suivre** à la fin d'un épisode ; sur une chaîne en direct, une liste **Chaînes** avec ce qui
  passe.
- **Replay**, quand le fournisseur garde une archive : **Lire le replay** sur un programme passé du guide, **Depuis
  le début** sur celui en cours (guide et lecteur), Retour au direct ; une chaîne en direct mise en pause plus de
  10 secondes reprend là où elle a été arrêtée. Une archive Xtream est demandée à l'heure du serveur.
- **Données** : les affiches, les vignettes et les pages des films et séries restent sur l'appareil, comme sur
  Apple : elles s'affichent tout de suite au lancement suivant, et les pages s'ouvrent même quand le fournisseur
  ne répond pas.
- **Synchroniser sur ce réseau** (Réglages, désactivé tant qu'on ne l'active pas) : tant qu'Ondo est ouvert, les
  appareils Android d'un réseau domestique gardent les mêmes playlists, les profils avec leur Ma liste, leurs
  collections, leur progression, l'ordre des rangées, les présélections et les catégories masquées, le jeton TMDb et
  les clés des services de sous-titres, et iPhone, iPad et Mac se synchronisent avec eux ; directement entre les
  appareils, vers des adresses locales
  uniquement, rien ne passe par internet ([SYNC.fr.md](SYNC.fr.md)).
- **TMDb**, avec votre propre jeton (Réglages → TMDb, vérifié auprès de TMDb à l'enregistrement, transmis par la
  synchronisation) : une rangée Tendances sur l'accueil, les dates de sortie et les votes du carrousel de l'accueil,
  l'image de fond de TMDb quand celle du
  fournisseur manque ou ne se charge pas, la bande-annonce de TMDb (d'abord dans la langue de l'app) quand le
  fournisseur n'en donne pas, le résumé de TMDb dans la langue de l'app à la place de celui du fournisseur (en anglais
  seulement quand le fournisseur n'en donne aucun), le nombre de votes à côté de la note et les photos du casting sur la fiche d'un titre
  (pour une série, le casting de toutes ses saisons et ses créateurs), l'image et le nom donnés par TMDb aux
  épisodes que le fournisseur laisse sans image ni titre, les personnes que TMDb connaît dans la recherche, et tous les titres de la playlist sur la page d'un acteur ou d'un
  réalisateur. Les réponses de TMDb sont gardées sur l'appareil (30 jours, 7 pour un titre que TMDb ne connaît pas) :
  les fiches les affichent tout de suite, même hors ligne, et les personnes de ces titres se trouvent dans la
  recherche et sur leur page sans réseau. Une image du fournisseur qui ne mène nulle part n'est pas réessayée
  pendant 7 jours.
  Triée par note, une grille place d'abord la note TMDb, pondérée par son nombre de votes (un 9,8 donné par quatre
  votes ne passe pas en tête), puis les titres sans note TMDb, selon la note du fournisseur ; elle demande à TMDb en
  arrière-plan jusqu'à 100 de ses titres jamais demandés, et se retrie deux fois, pas à chaque réponse. Sans jeton,
  la note du fournisseur.
- **Réglages** : playlists, catégories adultes masquées par défaut, langues et catégories, langue de
  l'app, mise à jour automatique des prix, mémoire tampon du lecteur, jeton TMDb,
  **Préparer les nouveautés** (désactivé au départ : charge à l'avance ce que TMDb dit des nouveautés et des titres les mieux
  notés), **Réserve des films sur un stockage externe** (désactivée au départ : une fois la mémoire pleine, la suite du film
  s'écrit sur une carte microSD ou une clé USB, que cela use ; [READ-AHEAD.fr.md](READ-AHEAD.fr.md)) et, sur une TV avec
  Android 11 ou avant, **Adapter à la cadence du film** ; un écran d'accueil pour ajouter la première playlist
  (Ondo n'embarque ni chaîne ni démo).
- **Android TV / Google TV** : Ondo dans le lanceur de la TV avec sa bannière, chaque écran à la télécommande
  (une sélection bien visible, qui revient sur la carte que vous avez quittée, des mises en page qui restent à
  l'écart des bords de l'écran) ; un lecteur dessiné pour la télécommande : de grands boutons, une barre de
  progression pour se déplacer dans la vidéo, des panneaux Sous-titres et Audio qui listent les pistes par langue (Audio indique si le son multicanal part tel quel vers l'ampli ou est décodé par la TV),
  Vitesse et Plus ; OK met en pause, Gauche et Droite reculent et avancent de 10 secondes quand le flux le permet
  (sinon elles affichent les commandes), Haut et Bas, CH+ / CH−, les chiffres et la chaîne précédente changent de
  chaîne ; un panneau Chaînes avec ce qui passe, Depuis le début, À suivre à la fin d'un épisode ; un film à sa
  propre fréquence d'image quand la TV est réglée pour l'adapter au contenu (Android 12 et plus) ; maintenez OK
  sur une chaîne pour l'ajouter à Ma liste ; Aide, Avec la télécommande. Les règles de
  confidentialité et la page d'aide s'ouvrent dans l'app.
- Sous-titres → Rechercher en ligne… pour les films et les épisodes, avec votre propre clé d'API OpenSubtitles,
  SubDL ou SubSource (vérifiée auprès du service à l'enregistrement, synchronisée avec vos autres appareils comme le jeton TMDb) ou Addic7ed ; une piste
  de sous-titres que l'appareil ne peut pas afficher est listée avec la raison.
- À venir : Chromecast, téléchargements, un second moteur (libVLC). Détails : [ANDROID.fr.md](ANDROID.fr.md).
