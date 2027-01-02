# Ondo

[English](README.md) · **Français**

[![CI](https://github.com/markedoe/ondo-iptv/actions/workflows/ci.yml/badge.svg)](https://github.com/markedoe/ondo-iptv/actions/workflows/ci.yml) [![Android](https://github.com/markedoe/ondo-iptv/actions/workflows/android.yml/badge.svg)](https://github.com/markedoe/ondo-iptv/actions/workflows/android.yml) [![Security](https://github.com/markedoe/ondo-iptv/actions/workflows/security.yml/badge.svg)](https://github.com/markedoe/ondo-iptv/actions/workflows/security.yml) [![License: FSL-1.1-MIT](https://img.shields.io/badge/license-FSL--1.1--MIT-blue.svg)](LICENSE)

Lecteur IPTV pour **iPhone / iPad**, **macOS** et **Android** (téléphones, tablettes et Android TV) — films, séries et TV en direct —, natif sur
chaque plateforme (Swift / SwiftUI, Kotlin / Jetpack Compose). Il fonctionne à partir d'iOS / iPadOS 17, de
macOS 14 et d'Android 8.0 (API 26). Conception et feuille de route : [docs/PLAN.fr.md](docs/PLAN.fr.md),
version Android : [docs/ANDROID.fr.md](docs/ANDROID.fr.md).

> Ondo est **uniquement un lecteur** : il n'héberge, ne fournit ni ne vend aucun contenu, chaîne, playlist
> ou abonnement IPTV. Il lit les sources que l'utilisateur ajoute lui-même et qu'il est autorisé à regarder.

> **Vous découvrez Ondo ?** [Ce que fait Ondo, et où le trouver](#ce-que-fait-ondo-et-où-le-trouver), en images ·
> [Le tester sur Android](#tester-ondo-sur-android)

> Vos retours et signalements de bugs sont les bienvenus dans les [issues](https://github.com/markedoe/ondo-iptv/issues).

## Captures

Un catalogue de captures fait de films libres et de chaînes fictives (`fixtures/showcase`), capturé par la CI à
chaque changement de l'interface.

<p align="center">
  <img src="https://raw.githubusercontent.com/markedoe/ondo-iptv/appstore-screenshots/fr-FR/01-home-iphone-max.png" width="200" alt="L'accueil sur iPhone">
  <img src="https://raw.githubusercontent.com/markedoe/ondo-iptv/appstore-screenshots/fr-FR/02-movie-iphone-max.png" width="200" alt="Une fiche film sur iPhone">
  <img src="https://raw.githubusercontent.com/markedoe/ondo-iptv/appstore-screenshots/fr-FR/03-series-iphone-max.png" width="200" alt="Une fiche série sur iPhone">
</p>
<p align="center">
  <img src="https://raw.githubusercontent.com/markedoe/ondo-iptv/appstore-screenshots/fr-FR/01-home-ipad-13.png" width="410" alt="L'accueil sur iPad">
  <img src="https://raw.githubusercontent.com/markedoe/ondo-iptv/appstore-screenshots/mac/fr-FR/01-home-mac.png" width="410" alt="L'accueil sur Mac">
</p>
<p align="center">
  <img src="https://raw.githubusercontent.com/markedoe/ondo-iptv/android-screenshots/play/fr-FR/phoneScreenshots/01-home.png" width="200" alt="L'accueil sur Android">
  <img src="https://raw.githubusercontent.com/markedoe/ondo-iptv/android-screenshots/play/fr-FR/phoneScreenshots/02-movie.png" width="200" alt="Une fiche film sur Android">
  <img src="https://raw.githubusercontent.com/markedoe/ondo-iptv/android-screenshots/play/fr-FR/phoneScreenshots/05-live.png" width="200" alt="La TV en direct sur Android">
</p>
<p align="center">
  <img src="https://raw.githubusercontent.com/markedoe/ondo-iptv/android-screenshots/play/fr-FR/tvScreenshots/01-home.png" width="410" alt="L'accueil sur Android TV">
  <img src="https://raw.githubusercontent.com/markedoe/ondo-iptv/android-screenshots/play/fr-FR/tvScreenshots/02-movie.png" width="410" alt="La fiche d'un film sur Android TV">
</p>

## Ce que fait Ondo, et où le trouver

Sur Android (téléphone, tablette, TV) et sur iPhone, iPad et Mac. Les noms en **gras** sont ceux affichés dans l'app. La
même aide est dans l'app : **Réglages → Aide**.

[Où le trouver](#où-le-trouver) ·
[Playlists](#playlists) ·
[Catégories](#catégories--choisir-ce-que-vous-voyez) ·
[Rangées et carrousel](#rangées-et-carrousel--organiser-vos-écrans) ·
[Présélections](#mes-présélections--des-rangées-bien-à-vous) ·
[Synchronisation](#synchroniser-vos-appareils) ·
[Profils](#profils-et-enfants) ·
[Ma liste](#ma-liste-collections-et-titres-déjà-vus) ·
[Trouver un titre](#trouver-un-titre) ·
[Langues, sous-titres, qualité](#langues-sous-titres-et-qualité) ·
[Dans le lecteur](#dans-le-lecteur) ·
[TV en direct](#tv-en-direct-et-guide) ·
[TMDb](#tmdb--notes-photos-et-tendances) ·
[Problèmes](#quand-quelque-chose-ne-marche-pas) ·
[Vos données](#vos-données)

### Où le trouver

| Je veux… | Où |
|---|---|
| Ajouter ou changer de playlist | Réglages, **Ajouter une playlist** (Apple : **Gérer les playlists**) |
| Masquer une langue, un pays, un style ou une catégorie | Réglages, **Langues et catégories**, ou le bouton de filtre de Films, Séries et TV en direct (sur une TV, seulement dans TV en direct) |
| Déplacer ou masquer une rangée, masquer le carrousel de l'Accueil | Réglages, **Ordre des rangées** |
| Créer ma propre rangée (comédies des années 90…) | Réglages, **Mes présélections** |
| Retrouver la même chose sur tous mes appareils | Réglages, **Synchroniser sur ce réseau** |
| Ajouter une personne ou un enfant | L'avatar rond en haut à droite, ou Réglages, **Profils** (Apple) |
| Choisir la langue du son et des sous-titres | Réglages, **Lecteur** |
| Décaler des sous-titres en avance ou en retard | Dans le lecteur, **Sous-titres → Synchronisation des sous-titres** |
| Masquer les films déjà vus | Réglages, **Masquer les films déjà vus** |
| Voir un titre une seule fois au lieu de ses copies 4K, HD… | Réglages, **Regrouper les versions** (activé au départ) |
| Changer la langue de l'app | Réglages, **Langue de l'app** |

### Playlists

- **En ajouter une** : un lien M3U, un fichier, ou un accès Xtream Codes (serveur, identifiant, mot de passe) de votre
  fournisseur.
- **Plusieurs playlists** : touchez-en une dans la liste des playlists pour passer à celle-ci.
- **Mettre à jour** : la flèche ronde en haut des Réglages sur un téléphone ou une tablette Android ; **Actualiser** à côté de
  la playlist sur une TV, dans son menu sur Apple. L'**actualisation automatique** (Apple : **Actualisation auto**, derrière le
  crayon à côté de la playlist) le fait toutes les 6 ou 12 heures, chaque jour (au départ), chaque semaine, ou seulement
  quand vous le demandez. Rien n'est mis à jour pendant un film : la mise à jour attend la fin.
- **Sur iPhone, iPad et Mac**, le crayon à côté d'une playlist change aussi les adresses de son guide TV, le décalage horaire
  du guide et le format des flux en direct.

### Catégories : choisir ce que vous voyez

<p align="center">
  <img src="android/app/src/test/snapshots/guide/fr-FR/categories-tv.png" width="560" alt="Les catégories sur une TV : langues et pays avec leurs interrupteurs">
  <img src="android/app/src/test/snapshots/guide/fr-FR/categories-phone.png" width="190" alt="Les catégories sur un téléphone, avec les styles et un mot à masquer">
</p>

Ouvrez **Réglages → Langues et catégories**, ou le bouton de filtre de Films, Séries et TV en direct (sur une TV, seul
TV en direct en a un : **Catégories**). Vous pouvez masquer, du plus large au plus précis :

1. **Une langue ou un pays.** Beaucoup de fournisseurs commencent leurs catégories par un code (`|PT|`, `FR:`…). Désactiver un
   code masque toutes ses catégories, ainsi que les titres et les chaînes qui portent ce code dans leur nom. Les catégories
   que le fournisseur ajoute plus tard suivent la même règle.
2. **Un style** : Manga et anime, Enfants, Animation, Documentaires, Sport, Horreur, Musique, ou un **mot à masquer** de votre
   choix (Bollywood…). Seuls les noms de catégories comptent, pas le genre de chaque film.
3. **Une catégorie à la fois**, séparément pour Films, Séries et TV en direct. **Tout afficher** et **Tout masquer** agissent
   sur toute la liste ; le champ de recherche trouve une catégorie par son nom.

La première fois qu'une playlist contient beaucoup de langues, Ondo propose de **ne garder que** les vôtres. Les langues, les
styles et les mots valent pour toutes les playlists. Ce que vous masquez disparaît aussi de l'Accueil et de la recherche,
appartient à votre profil, et se réaffiche à tout moment : rien n'est supprimé.

- **Catégories adultes** (Android) : masquées partout tant que **Afficher les catégories adultes** n'est pas activé. Sur
  Apple, voir les verrous dans [Profils](#profils-et-enfants).
- **Ordre des catégories** : dans **Ordre des rangées**, ci-dessous. Les noms des catégories sont ceux de votre fournisseur et
  ne se modifient pas.
- **Chaînes une par une** (iPhone, iPad, Mac) : appui long ou clic droit sur une chaîne pour la masquer, la renommer ou la
  renuméroter. Réglages, **Chaînes masquées** la fait revenir.

### Rangées et carrousel : organiser vos écrans

<p align="center">
  <img src="android/app/src/test/snapshots/tv/fr-FR/row-order-carousel-off.png" width="560" alt="L’ordre des rangées sur une TV, carrousel de l’Accueil masqué">
  <img src="android/app/src/test/snapshots/guide/fr-FR/selection-phone.png" width="190" alt="Une nouvelle présélection et ses tags sur un téléphone">
</p>

**Réglages → Ordre des rangées** contient une liste pour l'Accueil, une pour Films et une pour Séries.

| | Téléphone, tablette, Mac | TV |
|---|---|---|
| Déplacer une rangée | la faire glisser par sa poignée | OK pour la prendre, Haut et Bas, OK pour la poser (Retour annule) |
| Masquer une rangée | son interrupteur | son interrupteur |
| Revenir au départ | **Ordre par défaut** | **Ordre par défaut** |

- **Le carrousel de l'Accueil** a son propre interrupteur, le premier sous Accueil. Sans lui, l'Accueil commence à sa première
  rangée.
- Une nouvelle catégorie de votre fournisseur va à la fin ; celle qui disparaît retrouve sa place si elle revient.
- Le carrousel montre seulement les sorties récentes (films des 90 derniers jours, séries avec un épisode dans les 30
  derniers), jamais un titre déjà vu, et change chaque jour. Il se cache quand rien n'est sorti.

### Mes présélections : des rangées bien à vous

**Réglages → Mes présélections → Nouvelle présélection**. Choisissez des tags (genres, récompenses, décennies, styles), les
onglets où la rangée s'affiche (Accueil, Films, Séries) et un nom si vous voulez. Un titre doit avoir l'un des tags, ou tous
avec **Tous les tags**.

La rangée est un nouveau tirage chaque jour, les titres déjà vus en dernier ; **Tout voir** les ouvre tous. Elle se déplace et
se masque dans **Ordre des rangées**, comme les autres.

### Synchroniser vos appareils

<p align="center">
  <img src="android/app/src/test/snapshots/guide/fr-FR/sync-tv.png" width="560" alt="La synchronisation activée sur une TV, avec deux appareils synchronisés">
  <img src="android/app/src/test/snapshots/guide/fr-FR/sync-phone.png" width="190" alt="Le même réglage sur un téléphone">
</p>

Ondo n'a pas de compte. Vos appareils se parlent directement à la maison, et rien ne passe par internet.

**Pour l'activer**

1. Connectez les appareils au même réseau de la maison (Wi-Fi ou câble).
2. Sur chacun, activez **Réglages → Synchroniser sur ce réseau**. Un nouvel appareil Android sans playlist peut le faire
   depuis l'écran de bienvenue : il reçoit alors les vôtres. Sur un nouvel iPhone, iPad ou Mac, ajoutez d'abord une playlist
   ou restaurez une sauvegarde.
3. Gardez Ondo ouvert sur les deux. Sous le réglage, chaque appareil affiche **Synchronisé à** avec l'heure.

Les changements passent ensuite en une minute environ. Si Ondo n'est pas ouvert des deux côtés, ils attendent la prochaine fois.

**Il faut au moins un appareil Android** : deux appareils Apple se synchronisent via une TV, un téléphone ou une tablette
Android, pas entre eux.

| Identique partout | Reste sur chaque appareil |
|---|---|
| Les playlists, avec leurs identifiants | Les playlists importées d'un fichier |
| Les profils | Les codes PIN des profils, « Toujours ouvrir ce profil » |
| Ma liste et les collections, même partagées | Le son et les sous-titres choisis pour chaque titre, et leurs langues |
| Où vous vous êtes arrêté, ce qui est vu | La mémoire tampon, la taille des sous-titres, les autres réglages du lecteur |
| L'ordre des rangées, le carrousel masqué, Mes présélections | Les chaînes masquées ou renommées, les verrous de catégories (Apple) |
| Les catégories, langues et styles masqués, par profil | Les rappels |
| Le jeton TMDb, les clés des services de sous-titres | Les affiches gardées sur l'appareil |

**Si un appareil n'est pas trouvé** : vérifiez qu'Ondo est ouvert sur les deux, que le réglage est activé sur les deux, et
qu'aucun n'est sur un réseau invité (beaucoup isolent les appareils) ou en données mobiles. Sur iPhone, iPad et Mac, autorisez
aussi Ondo dans Confidentialité et sécurité, Réseau local, dans les réglages du système.

**À activer seulement chez vous** : les identifiants et les clés circulent sans chiffrement sur le réseau. Détails :
[docs/SYNC.fr.md](docs/SYNC.fr.md).

### Profils et enfants

<p align="center">
  <img src="android/app/src/test/snapshots/guide/fr-FR/profiles-phone.png" width="190" alt="Trois profils sur un téléphone : un avec code PIN, un pour les enfants">
</p>

L'avatar rond en haut à droite change de profil et en ajoute : un nom, une couleur, un avatar, et un code PIN de 4 à 8
chiffres si vous voulez. **Toujours ouvrir ce profil** évite la question au lancement.

| Propre à chaque profil | Partagé par tous |
|---|---|
| Ma liste, collections, historique et reprises de lecture | Les playlists |
| Catégories, langues et styles masqués | Le jeton TMDb, les clés de sous-titres |
| Ordre des rangées, carrousel, Mes présélections | La mémoire tampon, la taille des sous-titres |
| Langues du son et des sous-titres | Les collections **Partagées avec tous les profils** |

- **Profil enfant** : n'affiche jamais les catégories adultes. Une fois le code PIN d'un parent défini, les Réglages le
  demandent. Définissez-en un : sans aucun code PIN, rien ne protège les réglages.
- **Contrôle parental** (iPhone, iPad, Mac) : Réglages, **Contrôle parental** verrouille par un code PIN les catégories que
  vous choisissez ; elles n'apparaissent plus dans l'Accueil, la recherche ni Ma liste.

Pour en savoir plus : [docs/PROFILES.fr.md](docs/PROFILES.fr.md).

### Ma liste, collections et titres déjà vus

- **Ma liste** : le bouton sur la page d'un film ou d'une série ; pour une chaîne, un appui long. Sur une TV, maintenez OK sur
  une affiche ou une chaîne.
- **Collections** : vos propres groupes (Week-end, Vacances…), avec **Collection** sur la page d'un titre. Retrouvez-les dans
  Ma liste.
- **Continuer à regarder** (sur l'Accueil, **Films en cours** et **Séries en cours**) : pour retirer un titre de la rangée, appui long sur sa carte (maintenez OK sur une TV).
- **Déjà vus** : une coche s'affiche sur l'affiche. **Marquer comme vu** et **Marquer comme non vu** sont sur la page du titre,
  aussi pour un épisode ou une saison entière. **Masquer les films déjà vus** les retire des listes ; la recherche et Ma liste
  les gardent.

### Trouver un titre

- **Recherche** (la loupe) : films, séries, chaînes, acteurs et réalisateurs. Ses filtres gardent une période, ou un festival
  ou une cérémonie.
- **Triez** une catégorie par ordre de la playlist, nom, date d'ajout, date de sortie ou note.
- Sur la page d'un titre, touchez un acteur, un réalisateur, un genre, l'année ou une récompense pour voir les titres qui les
  partagent.
- **Tout voir**, au bout d'une rangée, ouvre tous ses titres.

### Langues, sous-titres et qualité

<p align="center">
  <img src="android/app/src/test/snapshots/tv/fr-FR/subtitle-sync.png" width="560" alt="La synchronisation des sous-titres dans le lecteur d’une TV">
  <img src="android/app/src/test/snapshots/guide/fr-FR/languages-phone.png" width="190" alt="Les langues du son et des sous-titres sur un téléphone">
</p>

- **Vos langues** : Réglages, Lecteur, **Langue audio** et **Langue des sous-titres**, pour chaque profil.
- **Vos choix sont gardés** : le son ou les sous-titres choisis pendant un épisode servent pour les suivants, et restent pour
  un film.
- **Versions** : quand la playlist contient plusieurs fois le même titre (4K, HD, autre langue), sa page les montre en badges.
  Celle qui se lance d'abord suit vos langues, puis votre écran : 4K sur un écran 4K, 1080p sur un écran ou un projecteur
  1080p. Vous pouvez en choisir une autre à tout moment. Détails : [docs/VERSIONS.fr.md](docs/VERSIONS.fr.md).
- **Sous-titres décalés** : **Sous-titres → Synchronisation des sous-titres**, pendant le film. Texte après les voix : **Plus
  tôt** ; avant les voix : **Plus tard**. Le réglage est gardé pour ce film ou cet épisode.
- **Sous-titres absents** : **Sous-titres → Rechercher en ligne…** (Apple : **Chercher des sous-titres en ligne…**), avec votre propre clé OpenSubtitles, SubDL ou SubSource, ou
  avec Addic7ed sans clé (à activer dans **Réglages → Services de sous-titres**, sur Apple **Sous-titres en ligne**).

### Dans le lecteur

| | Téléphone et tablette (Android) | TV |
|---|---|---|
| Afficher les commandes | toucher | OK |
| Pause | toucher deux fois le milieu | OK |
| Reculer ou avancer de 10 s | toucher deux fois un côté, encore pour 10 de plus | Gauche ou Droite, encore pour 10 de plus |
| Aller plus loin | la barre de progression | Haut jusqu'à la barre, puis Gauche ou Droite, maintenu pour aller plus vite |
| Luminosité, volume | glisser à gauche, à droite | la télécommande de la TV |
| Lire deux fois plus vite | laisser un doigt sur la vidéo | **Vitesse** |
| Remplir l'écran | écarter deux doigts | **Plus → Format d'image** |
| Changer de chaîne | **Chaînes** | Haut et Bas, les touches de chaîne ou les chiffres |

- **Plus** contient aussi la taille des sous-titres (Android), la **minuterie de sommeil** et les statistiques du flux.
- **À la fin d'un épisode**, le suivant démarre tout seul, sauf si vous refusez.
- **Sur un grand écran** : AirPlay et Chromecast depuis un iPhone ou un iPad, AirPlay depuis un Mac. Image dans l'image sur
  téléphone, tablette et Mac. La **multivue** (iPad, Mac) affiche jusqu'à quatre chaînes.

### TV en direct et guide

<p align="center">
  <img src="https://raw.githubusercontent.com/markedoe/ondo-iptv/android-screenshots/play/fr-FR/tvScreenshots/06-guide.png" width="560" alt="Le guide TV sur une TV">
  <img src="https://raw.githubusercontent.com/markedoe/ondo-iptv/android-screenshots/play/fr-FR/phoneScreenshots/05-live.png" width="190" alt="La TV en direct sur un téléphone">
</p>

- TV en direct s'ouvre sur les chaînes de Ma liste.
- **Guide TV** : le bouton calendrier. Ouvrez un programme à venir et créez un **rappel** : une notification arrive quelques
  minutes avant.
- **Replay**, quand votre fournisseur garde une archive : **Lire le replay** sur un programme passé, **Depuis le début** sur
  celui en cours, puis **Retour au direct**.

### TMDb : notes, photos et tendances

Avec votre propre jeton de themoviedb.org (compte → Paramètres → API, **API Read Access Token**), collé dans **Réglages →
TMDb**, Ondo ajoute la rangée Tendances, les notes, les photos de la distribution, les résumés dans votre langue et la liste
complète des titres d'un acteur dans votre playlist. Ondo vérifie le jeton avant de l'enregistrer, et la synchronisation
l'apporte à vos autres appareils : inutile de le taper sur la TV.

### Quand quelque chose ne marche pas

| Ce qui arrive | Que faire |
|---|---|
| Un flux ne démarre pas | Lisez le message : il dit si le fournisseur, le réseau ou le format est en cause. La plupart des fournisseurs autorisent un ou deux flux à la fois. |
| Un film s'arrête ou se fige | Ondo le rouvre là où il était. Si cela dure, essayez une mémoire tampon plus longue (Réglages, **Mémoire tampon des films et séries**) ou une autre version du titre. |
| Longues coupures du fournisseur, sur Android | **Réserve des films sur un stockage externe** garde plus de film d'avance, sur une carte microSD ou une clé USB. Désactivée au départ : cela les use. |
| Les films avancent par petits à-coups sur une TV (Android 11 ou avant) | Réglages, Lecteur, **Adapter à la cadence du film**. À partir d'Android 12, c'est un réglage de la TV. |
| Un titre manque | Regardez dans **Langues et catégories** : sa catégorie est peut-être masquée. Puis **Masquer les films déjà vus**. |
| Vous ne savez pas d'où cela vient | Dans le lecteur, **Plus → Signaler un problème…** prépare un rapport sans adresse, identifiant ni titre, à partager ou à envoyer dans une [issue](https://github.com/markedoe/ondo-iptv/issues). |

Les issues sont publiques : n'y écrivez jamais l'adresse, l'identifiant ou le mot de passe de votre fournisseur.

### Vos données

- Ni compte, ni publicité, ni mesure d'audience. Les playlists, l'historique et les réglages restent sur vos appareils.
- **Sauvegarde** (iPhone, iPad, Mac) : **Réglages → Exporter une sauvegarde…** et **Restaurer une sauvegarde…**. Le fichier
  contient vos identifiants : gardez-le pour vous.
- **Vider le cache** (iPhone, iPad, Mac) retire les affiches et les pages gardées sur l'appareil, jamais vos listes.

Politique de confidentialité : <https://markedoe.github.io/ondo-iptv/privacy.html>.

La liste complète des fonctions, plateforme par plateforme : [docs/FEATURES.fr.md](docs/FEATURES.fr.md).

## Tester Ondo sur Android

Les testeurs sont les bienvenus, sur téléphone, tablette ou TV. Cela prend deux minutes, avec le même compte Google à
chaque étape :

1. Connectez-vous à Google, puis rejoignez le groupe (*Rejoindre le groupe*) :
   <https://groups.google.com/g/ondo-beta-testers/about>
2. Acceptez le test : <https://play.google.com/apps/testing/com.markedoe.ondo>
3. Installez l'app : <https://play.google.com/store/apps/details?id=com.markedoe.ondo> (la page s'ouvre une fois le test
   accepté)

Restez inscrit au moins 14 jours, ouvrez Ondo de temps en temps et dites-nous ce qui va ou non dans les
[issues](https://github.com/markedoe/ondo-iptv/issues). Elles sont publiques : n'y écrivez jamais l'adresse, l'identifiant
ou le mot de passe de votre fournisseur. Ondo ne contient aucune chaîne ; pour l'essayer sans abonnement, ajoutez cette
playlist de test : `https://markedoe.github.io/ondo-iptv/review/ondo-review.m3u`

## Langues

Les apps (iPhone, iPad, Mac et Android) existent en sept langues, choisies d'après les réglages de l'appareil, ou
pour Ondo seul dans le réglage de langue par app du système. **Réglages → Langue de l'app** l'ouvre : la page
d'Ondo dans l'app Réglages (iPhone, iPad), Réglages Système → Général → Langue et région, où Ondo est sous
Applications (Mac), ou la page de langue d'Ondo (Android 13 et plus). Avant Android 13, qui n'a pas de réglage
par app, il ouvre les langues de l'appareil :

| Langue | Apple (`App/Resources/Localizable.xcstrings`) | Android (`android/app/src/main/res/`) |
|---|---|---|
| Anglais (langue de développement) | `en` | `values/` |
| Français | `fr` | `values-fr/` |
| Espagnol | `es` | `values-es/` |
| Portugais (formulations brésiliennes) | `pt` | `values-pt/` |
| Chinois (simplifié) | `zh-Hans` | `values-zh-rCN/` |
| Arabe (de droite à gauche) | `ar` | `values-ar/` |
| Hindi | `hi` | `values-hi/` |

Chaque texte d'une nouvelle fonctionnalité est traduit dans les sept langues dans le même changement, pluriels
compris. La CI y veille : `check_translations.py` échoue s'il manque une traduction Apple ou si ses paramètres
(`%@`, `%lld`) ou ses formes du pluriel diffèrent, le lint Android s'il en manque une sur Android, et
`TranslationFormatsTest` si une traduction Android ne peut pas être formatée. Les fiches des stores, le site et
cette documentation sont en anglais et en français.

## Structure

```
App/                    Application SwiftUI (cible unique iOS + macOS)
AppTests/               Tests unitaires de l'app
UITests/, MacUITests/   Tests UI et captures App Store (iPhone et iPad, Mac)
Packages/IPTVCore/      Logique métier (Foundation et la zlib du système, testée sous Linux et macOS)
android/app/            Application Android (Jetpack Compose, Media3)
android/core/           Logique métier en Kotlin pur (port d'IPTVCore, mêmes cas de test)
fastlane/               Publication App Store et Google Play, fiches des deux stores
funding/                Pages de soutien sur Stripe, par app (docs/FUNDING.fr.md)
docs/                   Plan, version Android, fonctions (versions, profils, synchro…), publication, CI, pages de soutien
site/                   Site web (GitHub Pages) : accueil, assistance, confidentialité
tools/                  Générateur des données de prix, banc de test de la lecture
project.yml             Projet XcodeGen
```

## Compiler

Prérequis : Xcode 26 (celui de la CI et des publications) et [XcodeGen](https://github.com/yonaskolb/XcodeGen).

```bash
brew install xcodegen
xcodegen generate
open Ondo.xcodeproj
```

Choisissez le schéma **Ondo** puis un iPhone (simulateur ou appareil) ou **My Mac**. Pour un appareil,
sélectionnez votre équipe de signature dans l'onglet *Signing & Capabilities*.

Un build Debug (par défaut) comprend les téléchargements de l'édition TestFlight
(`#if TESTFLIGHT_DOWNLOADS || DEBUG`) ; l'édition App Store est un build Release sans `TESTFLIGHT_DOWNLOADS`
([docs/RELEASE.fr.md](docs/RELEASE.fr.md)).

### Dépendances

Apple :

- [IPTVCore](Packages/IPTVCore) (ce dépôt)
- [VLCKit](https://code.videolan.org/videolan/VLCKit) 3.6 (LGPL 2.1) via
  [vlckit-spm](https://github.com/tylerjonesio/vlckit-spm), pour les formats non pris en charge par AVFoundation.
- [Google Cast SDK](https://developers.google.com/cast) 4.8 (iPhone/iPad) via
  [google-cast-sdk](https://github.com/SRGSSR/google-cast-sdk), pour diffuser sur Chromecast. Contrairement aux
  autres, le SDK est propriétaire : il appartient à Google et relève de ses conditions.
- [Nuke / NukeUI](https://github.com/kean/Nuke) 12 (MIT), chargement et cache des logos et affiches.

Android (`android/gradle/libs.versions.toml`), tous sous licence Apache 2.0 :

- [AndroidX Media3](https://developer.android.com/media/media3) 1.11 (ExoPlayer, HLS, MediaSession), le lecteur.
- [Jetpack Compose](https://developer.android.com/compose) (BOM 2026.09), Material 3, Navigation, Lifecycle.
- [WorkManager](https://developer.android.com/topic/libraries/architecture/workmanager) 2.12, rappels de
  programmes.
- [Coil](https://github.com/coil-kt/coil) 3.6, chargement et cache des logos et affiches.
- [OkHttp](https://github.com/square/okhttp) 5.5, requêtes réseau.
- [kotlinx.coroutines](https://github.com/Kotlin/kotlinx.coroutines) 1.11 et
  [kotlinx.serialization](https://github.com/Kotlin/kotlinx.serialization) 1.12.

Tests du cœur :

```bash
cd Packages/IPTVCore && swift test
```

### Ce que vérifie la CI en plus des tests unitaires

Quel workflow tourne quand, ce qui décide des jobs que lance un changement, et ce que coûte la CI :
[docs/CI.fr.md](docs/CI.fr.md).

Certains défauts n'apparaissent qu'en conditions réelles. Les tests sur données simulées ne les voient pas :

- **Ajout d'une playlist de bout en bout** (`AppTests/PlaylistOverHTTPTests.swift`, test UI
  `testAddingAPlaylistByURL`) : un vrai serveur HTTP local, une redirection, l'identité « lecteur »
  envoyée aux serveurs, les erreurs HTTP, et un panel Xtream qui décode comme PHP. Un mot de passe avec
  `+ / & =` doit arriver intact.
- **Reprise sur un vrai flux** (`ResumePlaybackTests`) : la lecture démarre à la position enregistrée, une
  pause faite pendant l'ouverture reste en pause, et le début du film n'écrase jamais le point de reprise.
- **HTTP en clair autorisé partout** (`AppTransportSecurityTests`, `NetworkSecurityConfigTest` sur Android).
- **Configuration livrée** (`ShippedConfigurationTests`) : découverte Chromecast, son écran verrouillé,
  question d'export, manifeste de confidentialité.
- **Scripts** (`.github/scripts/check_*.py`, exécutables en local) : textes traduits dans toutes les langues,
  manifeste de confidentialité couvrant les API utilisées par le code livré, entitlements du bac à sable Mac,
  mêmes données de prix dans les deux apps, neutralité du dépôt (aucune autre app IPTV citée, jamais
  « gratuit » pour qualifier l’IPTV, chaînes fictives dans les tests), et l'édition App Store : aucun code
  de téléchargement ni fonction dormante, aucune API privée, jamais « bêta », les pourboires dans toutes
  les éditions, une fiche et des notes pour la review qu'App Review accepte (vérifiée aussi à chaque changement et avant chaque publication).
- **Compilations Release de l'édition App Store** (iOS et macOS, dans le job *Build iOS + macOS (Debug, App Store
  edition)*, à côté du build debug macOS et de son lancement) : le code `#if DEBUG` et les téléchargements de l'édition
  TestFlight (`#if TESTFLIGHT_DOWNLOADS || DEBUG`) en sont exclus, comme dans le build soumis.
- **Banc de test de la lecture** (`tools/playback-lab`, quand le moteur VLC ou le code de lecture change) :
  libVLC, la bibliothèque du moteur VLC, lit des flux générés servis par un fournisseur qui se comporte mal
  exprès ; gels, temps de démarrage et de saut des films, position de reprise et diagnostic des gels de l'app
  sont comparés à des limites.
- **Build de release sur un émulateur Android TV** (*TV release check*, lancé à la main) : le build R8 piloté avec
  les touches de la télécommande face à un panel Xtream fictif, de l'ajout d'une playlist au lecteur, au guide, à
  la synchronisation et à un film au débit d'un film 4K ; un plantage, un ANR ou Android qui arrête l'app le fait
  échouer. La limite de mémoire d'un boîtier TV est demandée, appliquée quand l'émulateur le permet ; la limite en
  vigueur est affichée.
- **Tests de mutation** du cœur Kotlin, une fois par semaine (Pitest) : de petits bugs sont introduits dans le
  code et ceux qu'aucun test ne détecte sont signalés ; ils ne font pas échouer la CI.
- **Avant chaque publication** : la playlist de test qu'utilisent les reviews d'Apple et de Google, hébergée sur
  le site du projet ([site/review](site/review/README.fr.md)), doit répondre : ses flux et son guide, sur notre
  propre site et une courte liste d'hôtes de films libres (`check_review_playlist.py`).

## Android

Prérequis : JDK 17+ et le SDK Android (Android Studio). Ouvrez le dossier `android/` dans Android Studio,
ou en ligne de commande :

```bash
cd android
./gradlew -p core test                 # cœur Kotlin
./gradlew :app:testDebugUnitTest       # tests unitaires et Compose (Robolectric)
./gradlew :app:recordRoborazziDebug    # + captures de la fiche Google Play
./gradlew :app:assembleDebug           # APK de debug
```

Pour tester sur un téléphone sans Google Play, installez l'APK de debug de l'artefact **android-builds** du
dernier passage du workflow *Android*. Publication sur Google Play : [docs/RELEASE-ANDROID.fr.md](docs/RELEASE-ANDROID.fr.md).

## Secrets et vie privée

Le dépôt est public : les clés de publication vivent uniquement dans les secrets GitHub
([docs/RELEASE.fr.md](docs/RELEASE.fr.md), [docs/RELEASE-ANDROID.fr.md](docs/RELEASE-ANDROID.fr.md)). Un
garde-fou bloque les secrets et données personnelles avant tout commit — hook Claude Code
(`.claude/settings.json`), hook git (`git config core.hooksPath .githooks`) et CI
(`.claude/hooks/leak_guard.py` + gitleaks sur tout l'historique).

## Soutenir le projet

Ondo n'a ni publicité ni pistage. S'il vous est utile, vous pouvez soutenir son développement
[une fois, du montant de votre choix](https://buy.stripe.com/6oU3cv4t24tjf7AaH15Rm07), ou chaque mois : [3 €](https://buy.stripe.com/4gM00j1gQ2lb3oS3ez5Rm03), [5 €](https://buy.stripe.com/bJebJ1gbKbVLcZs2av5Rm05) ou
[10 €](https://buy.stripe.com/6oU7sL7FecZP9NgeXh5Rm01). Par carte, Apple Pay ou Google Pay, sans créer de compte. Dans les apps, l'argent ne passe que par
l'App Store et Google Play, comme leurs règles l'exigent : les apps ne mènent à aucun autre moyen de payer.

## Licence

[Functional Source License 1.1, MIT Future License](LICENSE) (FSL-1.1-MIT). Vous pouvez utiliser, étudier,
modifier et partager Ondo pour tout usage, sauf proposer un produit ou un service commercial concurrent fondé sur
lui ; deux ans après la publication de chaque version, cette version est aussi disponible sous licence MIT. Les
versions publiées avant ce changement restent sous licence MIT.
