# Ondo pour Android — plan

[English](ANDROID.md) · **Français**

## État (version 2.4.0, décembre 2026)

L'app est dans `android/` et se publie avec [RELEASE-ANDROID.fr.md](RELEASE-ANDROID.fr.md) :

- **Cœur** `android/core` : port Kotlin d'IPTVCore (M3U, XSPF, JSON, Xtream, XMLTV, catch-up, recherche,
  éléments de lecture), testé avec les mêmes cas que les tests Swift.
- **App** `android/app` (Compose, Material 3, Navigation type-safe, barre d'onglets ou rail selon l'écran) :
  accueil (carrousel, que Réglages → Ordre des rangées peut masquer, Films en cours, Séries en cours, Ma liste, Nouveaux films, Nouvelles séries, chaînes),
  onglets Films et Séries (Continuer à regarder, Ma liste, Titres primés, une rangée par catégorie,
  grilles filtrables), un appui long qui retire une carte en cours de l'Accueil ou de Continuer à regarder (un menu
  sur un téléphone, OK maintenu et une question sur une TV : `ui/components/Shelves.kt` ; une série dont le dernier
  épisode vu a été fini continue avec le suivant, une carte qui reste jusqu'à ce qu'il soit commencé), fiches film et série
  (reprise, depuis le début, épisode suivant, saisons, titres similaires, prix, casting et réalisation
  cliquables), TV en direct (catégories, Ma liste, programme en cours
  et suivant), grille du guide TV avec rappels de programmes (notifications WorkManager), onglet Ma liste avec
  collections, recherche (chaînes, films, séries, acteurs et réalisateurs ; filtres par années de sortie et
  par festival ou cérémonie), catégories masquées par code de langue ou de pays, par style ou par mot, ou une
  à une, aide, réglages (playlists, catégories adultes masquées par défaut, Mettre à jour les prix
  automatiquement, Langues et catégories, Langue de l'app, mémoires tampons du lecteur, jeton TMDb), accueil pour
  ajouter la première playlist (aucune chaîne ni démo embarquée) et avertissement « lecteur sans contenu ».
- **Profils** ([PROFILES.fr.md](PROFILES.fr.md)) : « Qui regarde ? », PIN de profil, profils enfant, collections
  partagées.
- **Versions** ([VERSIONS.fr.md](VERSIONS.fr.md)) : les versions d'un film ou d'une série font une seule carte, ses
  versions sur sa fiche.
- **Reprise après une panne** ([PLAYBACK-RECOVERY.fr.md](PLAYBACK-RECOVERY.fr.md)) : un film ou un épisode qui
  s'arrête est rouvert là où il en était ; une autre version est demandée, affichée et annulable.
  Les chaînes et le replay n'y changent pas. Aucune actualisation ne tourne tant que le lecteur est ouvert, quelle que
  soit son origine.
- **Une réserve pour les films** ([READ-AHEAD.fr.md](READ-AHEAD.fr.md)) : lue en avance du lecteur, hors de la mémoire de
  l'application, pour qu'une coupure du fournisseur n'arrête pas le film ; sur un stockage externe aussi, si le spectateur l'active.
- **Diagnostic en direct** ([DIAGNOSTICS.fr.md](DIAGNOSTICS.fr.md)) : désactivé sauf si on l'active dans Réglages →
  Diagnostic avec un code de six chiffres (une fois, 10 minutes), ou par *Signaler un problème de lecture* dans le lecteur, sans code (30 minutes au plus) ; tant qu'Ondo est à l'écran, les états du lecteur, la
  mise en mémoire tampon, les erreurs, les étapes de reprise, la vitesse de l'app, les titres et catégories et ce qui est regardé partent vers le relais de diagnostic d'Ondo chez
  Cloudflare (`tools/diagnostics-relay`), gardés 24 heures, jamais une adresse ni un identifiant de connexion.
  Seulement dans les builds avec diagnostic, qui restent en test interne, jamais dans ceux du test fermé ou du store.
- **Note** ([RATING.fr.md](RATING.fr.md)) : la carte de Google Play, rarement, sur téléphones et tablettes ; Noter
  Ondo dans les Réglages.
- **Recherche** : un mot est trouvé n'importe où dans un titre (« dust » trouve « Stardust ») : le titre exact
  d'abord, puis les titres qui commencent par le mot, puis ceux dont un mot commence par lui, puis les autres. Les
  titres et chaînes dont le nom porte lui-même une étiquette de langue masquée (comme « |DE| … », « [DE] … »,
  « DE - … ») sont écartés comme les catégories masquées, là et dans toutes les autres listes (rangées, grilles,
  Accueil, titres d'une personne, d'un genre, d'une année ou d'un prix, titres similaires, TV en direct et guide),
  quelle que soit leur catégorie (`CategoryTags.titleTag` ; « Portugal: … » ou « PTSD … » ne portent pas d'étiquette).
  De même pour les titres dont le nom se termine par une telle étiquette (« … (DE) », « … [DE] », « … - DE »,
  `CategoryTags.trailingTag` ; « (2024) », « (4K) » ou « (Uncut) » n'en sont pas) et, dans une catégorie sans
  étiquette de langue, pour les films et séries dont la description donnée par le fournisseur est dans une langue
  masquée (`PlotLanguage` : ses petits mots, ou son écriture, dans les 400 premiers caractères ;
  `fixtures/plot-language`, partagé avec le cœur Apple). Une langue masquée ne compte pour les descriptions que si
  aucune de ses étiquettes du catalogue n'est gardée (`PlotLanguage.hiddenLanguages` : PT gardé et BR masqué gardent
  les descriptions en portugais), et l'anglais jamais ; les descriptions sont lues une fois par catalogue
  (`PlotLanguageIndex`), seulement quand une telle langue est masquée. Une catégorie étiquetée d'une langue gardée
  garde ses titres ; la description de TMDb, dans la langue de l'app, ne compte jamais. Sur une TV, la Recherche s'ouvre sur son champ, clavier affiché.
- **Champs de texte sur TV** (`ui/tv/TvTextInput.kt`) : chaque champ de texte sur une TV (Recherche, formulaire d'une
  playlist, jeton TMDb, clés et identifiants des services de sous-titres, nom et code d'un profil, code parental, filtre
  et mots des catégories, nom d'une présélection ou d'une collection) est une ligne avec son libellé et sa valeur ou son
  exemple ; la télécommande dessus, un contour blanc, un crayon et « Appuyez sur OK pour écrire ». Le clavier ne s'ouvre
  jamais au passage de la télécommande : OK l'ouvre, le curseur à la fin du texte. Suivant passe au champ dessous,
  clavier ouvert, OK (Terminé) le ferme et passe dessous (ou donne la réponse du formulaire), Retour le ferme et laisse
  la télécommande sur le champ. Clés, mots de passe et codes s'affichent en points, avec un bouton Afficher à leur
  droite ; un code a le clavier de chiffres. `TvTextFieldsEverySurfaceTest` liste chaque champ.
- **Actualisation automatique** (Réglages → Playlists → Actualisation automatique : Seulement sur demande, Toutes
  les 6 heures, Toutes les 12 heures, Chaque jour (par défaut), Chaque semaine), vérifiée à l'ouverture d'Ondo et
  quand il revient au premier plan (`MainActivity.onStart`, `OndoRepository.refreshIfStale`). Un seul réglage pour
  toutes les playlists sur Android (Apple en a un par playlist). Actualiser dans les Réglages affiche un indicateur
  et « Mise à jour de la playlist… », ou indique qu'elle attend tant que le lecteur est ouvert.
- **L'Accueil tout de suite au lancement** (`data/HomeSnapshot.kt`, `ui/HomeSnapshots.kt`) : chaque fois que l'Accueil
  est calculé avec son catalogue et son carrousel, ses titres à la une et les premiers titres de chaque rangée sont
  gardés (`home-<playlist>.json`, à côté du catalogue). Au démarrage suivant, cet Accueil s'affiche aussitôt, l'écran de
  démarrage parti, pendant la lecture du catalogue enregistré et jusqu'à ce que l'Accueil soit recalculé avec lui ;
  avec ou sans carrousel (une playlist dont les titres ne sont pas sortis récemment n'en a pas : ses rangées sont
  gardées quand même, et aucune place n'est réservée à un carrousel au démarrage suivant ; avec un jeton TMDb,
  seulement une fois demandées les dates de sortie qui pourraient en amener un ; le carrousel recalculé sous celui à
  l'écran reste sur le titre affiché s'il l'a encore, sinon sur son premier, Lire gardant le focus) ; un autre jour aussi (le
  premier démarrage d'une journée montre les rangées de la veille jusqu'à ce que celles du jour soient calculées, jamais une
  roue, et le carrousel de ce jour-là : l'Accueil garde aussi celui du lendemain, sa première image chargée d'avance,
  `HomeSnapshot.nextHero` ; une fois montré, c'est le carrousel de ce jour-là, que les rangées du jour laissent tel quel), pour la même playlist et le même profil, avec
  les mêmes catégories, langues et mots masqués, le même ordre des rangées, les mêmes réglages et la même langue de
  l'app : tout changement le laisse de côté. Ses titres en cours
  et Ma liste s'affichent comme la bibliothèque du profil les a à ce démarrage (ce qui a été regardé depuis, dans le
  lecteur, là où il en est ; ce qui n'y est plus, parti), si bien que rien de ce qu'un autre profil a regardé ou gardé
  ne s'affiche jamais. Lire, Reprendre ou une chaîne choisis avant la lecture du catalogue se lancent une fois qu'il
  est lu, sauf si l'Accueil a été quitté entre-temps ; un titre qui a quitté le catalogue s'ouvre et se lit comme tout titre disparu (sa page revient en arrière,
  Lire ne lit rien). L'instantané part avec sa playlist, et tous avec un profil supprimé. Une fois l'Accueil complet,
  ou un onglet (l'Accueil quitté pour lui pendant la lecture du catalogue), les onglets Films et Séries sont calculés en
  arrière-plan par un même chemin, l'un après l'autre, une fois par catalogue et par profil : leur première ouverture
  est immédiate, l'en-tête TV au-dessus de leurs rangées compris (calculé avec l'onglet : le titre de la première carte,
  ses infos et son image de fond). Un onglet ouvert pendant la lecture du catalogue montre ses titres à reprendre,
  chacun avec son titre pour l'en-tête : celui que l'Accueil a gardé, sinon son nom et son image tirés de l'historique ;
  jamais d'en-tête vide au-dessus des rangées. Sans Accueil gardé (un premier lancement, une playlist arrivée par la
  synchronisation), la place du carrousel ne montre jamais une roue seule : elle dit « Préparation de l'accueil »,
  l'étape en mots (« Lecture de la playlist… », « Téléchargement de la playlist… », « Tri des films et des séries… »,
  « Choix des titres à la une… ») et son numéro (« Étape 2 sur 3 »), et elle reste jusqu'à l'arrivée du carrousel : les
  rangées calculées avant lui ne montent plus pour redescendre ensuite (`HomeUiState.pending`, `HomeStep`). Le
  carrousel masqué (Réglages → Ordre des rangées, son interrupteur en tête sous Accueil : la clé `carousel` dans les
  rangées masquées de l'Accueil, propre à chaque profil et synchronisée avec l'ordre), l'Accueil est celui d'une
  playlist sans titres à la une : ni cadre ni cette place, le nom de la playlist au-dessus de sa première rangée, le
  focus sur sa première carte, Haut depuis là menant à la barre ; masqué ou réaffiché depuis les Réglages, le focus va
  là où l'Accueil commence (la première carte, ou Lecture), jamais sur un élément disparu ; aucun titre n'est choisi pour le carrousel et ses dates de
  sortie ne sont pas demandées (`HomeUiState.carouselHidden`, `HomeCarouselHiddenTest`) ; l'Accueil gardé pour le
  démarrage suivant l'est sans lui, et l'interrupteur change son empreinte. Toutes les rangées masquées aussi (aucune laissée n'a de titre ni ne se remplit seule), l'Accueil
  le dit et propose un bouton qui ouvre Ordre des rangées, avec le focus sur une TV (`HomeUiState.everythingHidden`) ; s'il ne
  reste que des rangées vides une fois leur travail fini (Tendances quand TMDb a été interrogé, une présélection sans titre), il dit qu'il n'y a rien à afficher, avec le même bouton (`nothingToShow`).
  `ColdStartTimingTest` (`./gradlew :app:coldStartTest`, un catalogue de 100 000 films, dans
  une JVM de test à part avec un tas de 2 Go, après les autres tests et jamais à côté d'eux) mesure le démarrage à froid : il vérifie toujours que l'Accueil gardé
  s'affiche, au premier démarrage d'un autre jour aussi, avant la lecture du catalogue, sans rien demander au réseau ni
  regrouper de catalogue avant lui, et que l'Accueil est calculé 3 fois au plus (une avec l'Accueil gardé) ; chacune de
  ses étapes a un budget, quatre à cinq fois ce que la CI a mesuré, et ses objectifs de temps (le carrousel en 300 ms
  avec l'Accueil gardé, 3,5 s sans, l'onglet Films et l'onglet Séries chacun en 100 ms) sont exigés dans le run de la
  nuit, et quatre fois plus larges dans tout autre run. `HomeSnapshotTest` vérifie pour quoi l'instantané est gardé, `TabsWorkedOutAheadTest` qu'un
  onglet n'est jamais observé pour rien, `TabsOpenedWhileTheCatalogueIsReadTest` et `TvTabsOpenWithTheirHeaderTest` que
  Films et Séries s'ouvrent de la même façon, leurs rangées et leur en-tête aussitôt.
- **Un premier chargement qui n'attend pas** (`data/OndoRepository.kt`) : un démarrage lit ses documents enregistrés
  (réglages, playlists, profils, bibliothèques) en une fois hors du thread principal, et la lecture du catalogue
  enregistré commence avec eux, avant que le premier écran soit dessiné (`MainActivity.onCreate` la demande) : rien de
  tout cela n'attend le thread principal. Une playlist ajoutée ou actualisée s'affiche d'abord et s'écrit sur
  l'appareil ensuite (des dizaines de mégaoctets sur un gros panel) ; l'ajout ne se termine toujours qu'une fois
  écrite. Sans rien gardé de TMDb (une première playlist, pas de jeton), l'index des titres du catalogue n'est pas
  construit pour ne rien rapprocher. Les titres d'un catalogue sont lus une fois
  (`ui/CatalogueTitles.kt`) : les versions de ses films et de ses séries, et les nombres par lesquels les récompenses et
  les titres de TMDb les retrouvent. Ce qui est trouvé est gardé à côté du catalogue enregistré (`data/TitleFiles.kt`,
  `titles-*.bin`) : exactement le même catalogue ne relit aucun titre au démarrage suivant ni dans la version suivante de
  l'app, et un catalogue actualisé seulement les noms qui n'y étaient pas ; d'autres règles, ou une autre version
  d'Android, les relisent tous. L'app chronomètre elle-même ces moments (`data/LaunchMarks.kt` : des durées
  seulement, dans le journal système sous `OndoLaunch`, depuis le démarrage du processus) : `ready`, `catalogue read`,
  `home kept shown`, `home rows`, `home whole`, `movies tab`, `series tab`, et pour une playlist ajoutée
  `add: downloaded and parsed`, `add: catalogue shown`, `add: catalogue saved` ; le TV release check les affiche
  (« timed by the app »). `ColdStartTimingTest` affiche les mêmes repères, ouvre une fois de plus avec le thread
  principal occupé pendant une seconde (la lecture du catalogue enregistré doit avoir commencé entre-temps) et ajoute
  une playlist de 100 000 films à une app vide (étape 8 : son catalogue dans l'état avant que son fichier soit écrit,
  aucun index de ses titres construit) ; il vérifie aussi que le deuxième démarrage reprend les groupes de films gardés
  par le premier.
- **En-tête sur TV** (`ui/tv/TvFocusHeader.kt`) : sur l'accueil, les onglets Films et Séries et les titres d'une
  catégorie, d'un genre, d'une année ou d'une récompense, un en-tête de hauteur fixe au-dessus des affiches montre
  celle qui a le focus : son image de fond (sinon son affiche floutée) derrière toute la page, bord à bord et jusqu'en
  bas de l'écran, les rangées dessinées par-dessus avec des ombres douces seulement (sombre côté début, plus sombre vers
  le bas), son titre (le logo du titre sur TMDb dans la langue de l'app, sinon en anglais, sinon sans texte, en fondu
  depuis le nom ; le nom sans les étiquettes du fournisseur comme « |FR| » ou « VFF » d'ici là ou sans logo), année et genres
  (sinon sa catégorie), la note de TMDb avec son badge (sinon celle du fournisseur), la date d'ajout (de dernière
  modification pour une série) dans la langue de l'app et deux lignes de résumé (d'abord celui de TMDb dans la langue de l'app, voir plus bas). La page d'un titre sur TV a le même
  emplacement de titre (son logo, sinon son nom sans les étiquettes du fournisseur, rien ne bouge quand le logo
  arrive). Partout ailleurs où un titre s'affiche en texte (légendes des affiches, Reprendre, Recherche, page d'un
  titre sur téléphone, lecteur, À suivre), il se lit aussi sans les étiquettes du fournisseur ; le nom enregistré ne
  change pas. Il suit le focus une fois posé
  200 ms sur une affiche ; 450 ms plus tard, ce qui manque est demandé, un titre à la fois, annulé quand le focus
  bouge : la réponse de TMDb gardée sur l'appareil, puis TMDb avec le jeton, puis `get_vod_info` du fournisseur pour
  un film sans résumé (gardé avec les autres détails) ; rien sans réseau. Les rangées gardent l'affiche qui a le
  focus au même endroit, environ cinq affiches sur la largeur de l'écran (la sixième qui dépasse) ; le cadre du
  carrousel de l'accueil rapetisse et montre l'affiche qui a le focus tant que les rangées l'ont, ses boutons revenant
  avec Haut. Les titres d'une catégorie et les pages de genre, d'année et de prix montrent cinq affiches par rangée ;
  la grille d'une catégorie défile par rangées entières, la rangée sélectionnée en haut, celle d'au-dessus disparue,
  le nom de la catégorie au-dessus de la première rangée.
  Le parcours de la télécommande sur les onglets Films et Séries : le focus sur l'onglet, l'en-tête montre le titre de
  la première carte et la première rangée s'affiche entière juste dessous (pas de filtres entre les deux ; une rangée
  défile pour se montrer, jamais masquée) ; Bas mène à cette carte, son titre déjà dans l'en-tête (la première affiche
  atteinte s'affiche aussitôt, sans attente) ; Bas encore, la rangée suivante monte entière et l'en-tête suit. Les
  rangées sont toujours la page de l'onglet : aucune catégorie n'est choisie au-dessus. Les titres d'une catégorie
  s'ouvrent depuis la carte Tout voir au bout de sa rangée, comme une page par-dessus les rangées : Retour revient à
  la même rangée et à la même carte, les rangées défilées comme avant, et l'onglet choisi dans la barre (OK dessus, ou
  un autre onglet puis celui-ci) montre de nouveau ses rangées. Chaque rangée qui peut contenir plus qu'elle n'affiche
  finit par Tout voir, Nouveaux films, Nouvelles séries et Titres primés compris (sur l'Accueil aussi) : leur page
  liste tous les titres de la rangée dans l'ordre de la rangée (« Ordre par défaut » dans Trier ; un autre ordre choisi
  là ne vaut que pour cette page). Continuer à regarder (des cartes de reprise) et Tendances (toujours complète) n'en
  ont pas. La barre du haut porte les onglets, l'état de la playlist, Recherche et
  Réglages : avant Recherche, une coche et depuis quand la playlist a été mise à jour, en bref (« 5 min »), un petit
  indicateur de chargement à la place de la coche pendant qu'elle est téléchargée de nouveau et un signe
  d'avertissement quand cela a échoué, dans un emplacement que la télécommande saute et qui garde sa largeur (TalkBack
  lit le nom de la playlist et la phrase entière ; `TvPlaylistStatusTest`). Pendant qu'Ondo travaille en arrière-plan,
  l'indicateur tourne et quelques mots avant lui disent ce qu'il fait (`ui/BackgroundActivity.kt`,
  `OndoViewModel.activity`) : « Lecture playlist… » (le catalogue enregistré, l'Accueil gardé à l'écran pendant
  ce temps), « Téléchargement… », « Mise à jour… », « Tri des titres… » (le
  catalogue regroupé et l'Accueil calculé pour lui), « Guide TV : lecture… », « Détails 12/300 » (les titres vraiment
  demandés à TMDb, avant l'ouverture de leurs pages). Une activité à la fois,
  celle qu'on attend le plus ; les mots ne prennent que la place laissée par les onglets (entiers dans les
  sept langues, `TvTextsFitTest`) : rien ne bouge dans la barre quand ils arrivent, changent ou partent, et la
  télécommande ne s'y arrête
  jamais. Un travail fini en moins de 300 ms n'est pas annoncé (pas de mots qui clignotent), et les mots ne sont lus
  que là où ils sont dessinés : la barre et les pages ne sont pas redessinées quand le compteur avance. L'Accueil s'ouvre en haut, Lire
  sélectionné, même quand ses titres à la une arrivent après ses rangées, et Ondo rouvert depuis l'écran d'accueil de
  la TV y revient, le lecteur laissé ouvert fermé (l'entrée TV, `TvLauncherActivity`, ramène `MainActivity` sur
  l'Accueil ; l'icône d'un téléphone revient là où on l'avait laissé ; `TvLauncherOpensHomeTest`,
  `TvHomeOpensAtTheTopTest`). Bas depuis les titres à la
  une montre la première rangée entière, son nom aussi, quel que soit son type (`TvHomeDownFromHeroTest`) ; les catégories
  montrées se choisissent dans Réglages → Langues et catégories. Les titres d'une catégorie et les pages de genre,
  d'année et de prix sur TV commencent par leurs affiches juste sous l'en-tête : pas de rangée Retour (le Retour de la
  télécommande revient en arrière), le nom de la page sur une ligne au-dessus de la première rangée, pas de champ de
  filtre (la Recherche trouve un titre) ; Bas depuis l'onglet mène à la première affiche, son titre aussitôt dans
  l'en-tête. Le festival d'un prix vient après ses titres.
- **Tri** : la grille d'une catégorie et les pages de genre, d'année, de prix et de festival partagent un même ordre
  (`AppSettings.posterSort`, le bouton Trier au-dessus des affiches sur téléphone ; sur TV, la puce « Tri : … » au
  bout de la ligne du nom de la page, que Haut depuis la première rangée atteint, avec une puce Masquer les films déjà
  vus pour les films (`TvSortMenu.kt`) ; Bas depuis l'onglet ne s'y arrête jamais) : ordre de la playlist
  (sur ces pages, leur propre ordre), nom, date d'ajout, date de sortie ou note. Les titres d'un genre trouvés via
  TMDb sont triés avec les autres (`UiMappers.browse`). Par note, avec le jeton TMDb de l'utilisateur : la note TMDb
  pondérée par son nombre de votes d'abord (`WeightedRating.ratingOrder`, les m = 200 et C = 6,5 du carrousel sans
  son minimum de 10 votes), puis les titres sans note TMDb selon la note du fournisseur, à égalité par titre ; la page
  demande à TMDb en arrière-plan jusqu'à 100 de ses titres jamais demandés, deux à la fois au rythme des autres
  requêtes, et se retrie deux fois : après 20 notes et à la fin (`RatingFill`). Sans jeton, la note du fournisseur
  comme avant.
- **Affiches sur TV** : maintenir OK sur une affiche ajoute le titre à Ma liste ou l'en retire (un
  court message dit lequel), et une coche marque les titres de Ma liste. Dans Ma liste, les personnes gardées ont
  leur photo (complétée depuis leur page ou les titres gardés sur l'appareil).
- **Note TMDb sur les vignettes** (TV et téléphone) : chaque affiche, et chaque carte de Reprendre la lecture à côté de
  son icône de lecture, montre la note de TMDb dans son coin inférieur de début (une étoile et « 7,8 » en français ; en
  miroir de droite à gauche), la même que celle de l'en-tête sur TV, d'après ce que TMDb a dit pendant la session et ce
  que l'appareil a gardé (`UiMappers.posterScores`, calculé hors du fil principal par `OndoViewModel.posterScores`, de
  nouveau quand l'appareil en garde davantage ; chaque carte fait une seule recherche). Rien tant que la note de TMDb
  n'est pas connue : aucun espace réservé, jamais celle du fournisseur. L'accueil gardé du dernier lancement garde les
  notes de ses titres, qui s'affichent donc dès le lancement, avant la lecture de ce que l'appareil a gardé. TalkBack dit
  « Note TMDb 7,8 ».
- **TMDb** avec le jeton de l'utilisateur (`core/library/Tmdb.kt`, `OndoRepository.checkAndSaveTmdbToken`) :
  vérifié par `/authentication` de TMDb avant d'être enregistré (accepté, refusé, injoignable), gardé dans le
  stockage privé de l'app et transmis par la synchronisation (`key:tmdb`, docs/SYNC.fr.md) ; une rangée Tendances, les
  dates de sortie et les votes du carrousel, l'image de fond de TMDb quand celle du fournisseur manque ou ne se charge pas,
  sa bande-annonce, sa note avec le nombre de votes et les photos de son casting et de ses réalisateurs
  (`TmdbClient.titleInfo`, un seul appel, par l'identifiant TMDb du fournisseur ou le titre ; pour une série, ses
  `aggregate_credits`, le casting de toutes ses saisons, et ses créateurs, `created_by`), les personnes de TMDb
  dans la recherche, et les titres d'une personne d'après ses crédits TMDb.
  Le résumé d'un titre est celui de TMDb dans la langue de l'app (`TitleOverview`, `ui/TitlePlots.kt`) sur sa fiche, dans
  l'en-tête sur TV et dans le carrousel de l'accueil ; sinon celui du fournisseur ; celui de TMDb en anglais seulement
  quand le fournisseur n'en donne aucun. Il vient dans le même appel (`translations`), avec les noms de langues de TMDb
  (`TmdbLanguage` : pt-BR, zh-CN…), et est gardé avec sa langue dans une table à part (`overview`), lue seulement pour les
  titres à l'écran, jamais au démarrage ; une autre langue ou une autre correspondance le redemande quand le titre
  s'affiche. Un texte à l'écran change une fois au plus, dans les deux secondes de son affichage (`SteadyPlot`), jamais
  pendant sa lecture. Les mêmes règles valent sur Apple.
  La saison qu'affiche la fiche d'une série
  reçoit de TMDb les images et les noms des épisodes que le fournisseur donne sans (`TmdbClient.seasonEpisodes`,
  `/tv/{id}/season/{n}`, un appel par saison, gardé sous `tv:<id>:<saison>`) ; chaque écran qui nomme un épisode
  montre son propre titre, sans le nom de la série, les étiquettes ni le code (`EpisodeTitles`, comme sur Apple). Les réponses de TMDb sont gardées sur
  l'appareil (`SqliteMetadataStore`, `metadata.sqlite`, comme sur les appareils Apple ; clés
  `movie:603` ou `movie:sandstorm:2021`) : les fiches les affichent tout de suite, TMDb n'est redemandé qu'après
  30 jours (7 pour un titre qu'il ne connaît pas), et le carrousel de l'accueil suit la date de sortie gardée
  (`RecentReleases`, comme sur Apple) : la `release_date` d'un film, le dernier épisode d'une série
  (`last_episode_to_air`, `last_air_date`), sinon sa dernière saison, sinon sa `first_air_date`, lus dans le même
  appel `/movie/{id}` ou `/tv/{id}` et gardés en `release_date` (sinon la date complète du fournisseur d'une fiche
  ouverte ; une année seule n'est pas une date). Les films sortis ces 90 derniers jours et les séries avec un épisode ces 30 derniers
  jours, jamais une date à venir, une seule carte par film et par série (`RecentReleases.identity` : une série par son
  nom nettoyé sans l'épisode, si bien qu'un fournisseur qui la liste une fois par nouvel épisode ou sous plusieurs
  catégories donne une carte, la plus récente), classés par la note moyenne de TMDb pondérée pour les nouveautés
  (`(v·R + 50·6,5)/(v+50)`, `carouselRating` ; les nouveautés ont des dizaines ou des centaines de votes, la moyenne a
  priori pèse donc comme 50 votes et non 200), 5 votes au moins, plus un bonus de fraîcheur de 0,5 le jour de la
  sortie qui décroît régulièrement jusqu'à 0 à la fin de la fenêtre (`freshness`). Parmi eux,
  le carrousel montre un autre choix chaque jour (`CarouselRotation`, le même sur Apple, avec des vecteurs communs dans
  `fixtures/carousel`), si bien que chaque journée s'ouvre sur d'autres titres que la veille, qu'on regarde une page ou
  toutes : d'abord les sorties qu'il n'a jamais proposées au profil (et une série qui a un nouvel épisode depuis) ; puis
  celles proposées sans avoir été vues ; puis celles vues ; puis celles au repos, celle vue il y a le plus longtemps
  d'abord ; les titres du dernier carrousel seulement s'il n'y en a pas assez d'autres, ses trois premiers tout à la fin.
  Dans chaque groupe, un tirage du jour : le score du titre (un titre avec trop peu de votes compte comme moyen, 6,5) plus
  1 point au plus pour ceux jamais proposés, pour qu'une sortie bien notée arrive dans ses premiers jours, 2 au plus pour
  les autres, tirés du profil, du jour et du titre, si bien que chaque démarrage de la journée donne le même. Un titre vu
  (sa page à l'écran 2 secondes, Ondo au premier plan, sur une TV tant que les rangées n'ont pas le focus) 2 jours se
  repose 14 jours, sauf si un nouvel épisode d'une série sort. Un titre noté sous 5,5 par 20 votes ou plus ne vient que
  s'il n'y a rien d'autre. Films et séries en alternance, deux titres du même genre principal séparés quand le choix le
  permet. Choisi une fois par jour : les titres gardent leur place jusqu'à ce que l'Accueil revienne à l'écran un autre
  jour (jamais à minuit sous les yeux, et ce qui est vu après minuit compte encore pour cette soirée) ; un titre qui part
  (vu, masqué) est remplacé à la fin. Au retour du lecteur un autre jour, le nouveau carrousel s'ouvre sur le titre qui
  était à l'écran. Le jour est celui de l'appareil, sauf si son horloge ne peut pas être juste (`CarouselRotation.day` :
  une TV démarre avant d'avoir reçu l'heure du réseau) : jamais avant le téléchargement du catalogue ni avant le jour du
  dernier carrousel ; une fois l'horloge à l'heure, le carrousel est celui de ce jour en moins d'une minute. Ce qui a été
  proposé à un profil et ce qu'il a vu (500 titres au plus, les derniers) et le
  choix du jour sont dans `carousel-<bibliothèque>.json`, sur cet appareil seulement, jamais synchronisés, supprimés avec
  le profil. Moins de 15 : ceux qu'il y a ; rien de sorti récemment, pas de carrousel (jamais de titres plus anciens). Une image est requise (affiche ou image de fond) ; catégories, langues et mots masqués
  et limites du profil s'appliquent ; un titre vu (un film, une série vue jusqu'à son dernier épisode, comme le dit la
  coche de son affiche) n'y est jamais, quels que soient les réglages, les sorties suivantes prenant sa place ; un titre
  en cours n'est pas choisi, sauf une série dont un épisode est sorti depuis qu'elle a été regardée (lancé depuis le
  carrousel, un titre y reste ce jour-là). Les dates arrivent sans rafale sur l'accueil : avec le jeton de
  l'utilisateur, tant qu'Ondo est à l'écran, les titres peut-être récents (sortis cette année ou l'an dernier, ou
  modifiés par le fournisseur ces 90 derniers jours, comme une série avec un nouvel épisode) dont l'appareil ne
  connaît pas la date, ou que le fournisseur a modifiés depuis la question à TMDb, sont demandés en arrière-plan,
  100 au plus par catalogue, deux à la fois au rythme des autres requêtes (`RatingFill`), et l'accueil les relit deux
  fois ; un titre gardé avant les dates de sortie est redemandé quand il s'affiche (comme pour les genres), les crédits gardés trouvent les personnes dans la recherche et leurs titres sans réseau, et une adresse
  d'image morte est retenue 7 jours. Un 401 plus tard (un
  jeton révoqué, ou arrivé par la synchronisation) s'affiche comme refusé dans les Réglages, et plus rien n'est demandé.
- **Lecteur** Media3 / ExoPlayer : HLS, MPEG-TS, MP4, MKV, en-têtes du fournisseur, adresses de secours,
  reprise, image dans l'image, MediaSession, pistes audio et sous-titres (une piste de sous-titres que l'appareil
  ne peut pas afficher, comme un format image sans son décodeur, est listée avec son format et la raison, pas
  masquée : `player/TrackChoices.kt`), Sous-titres → Rechercher en ligne… pour les films et les épisodes
  (OpenSubtitles.com, SubDL et SubSource avec la propre clé d'API du spectateur, Addic7ed via Gestdown une fois
  activé ; par l'identifiant TMDb quand le fournisseur le donne, sinon par le titre sans ses étiquettes, son année,
  sa saison et son épisode ; la langue de sous-titres du spectateur d'abord ; le sous-titre choisi est chargé à côté
  de la vidéo et gardé pour le titre sur l'appareil : `core/subtitles/`, `player/OnlineSubtitles.kt` ; les clés se
  règlent dans Réglages → Services de sous-titres, sont vérifiées auprès de chaque service à l'enregistrement et
  sont gardées dans un fichier privé de l'app et synchronisées avec les autres appareils de l'utilisateur comme le
  jeton TMDb), les langues de l'audio et des
  sous-titres apprises des choix du spectateur et utilisées d'abord pour les flux suivants, les sous-titres forcés
  toujours affichés avec les sous-titres désactivés (`player/TrackPreferences.kt`), mémoires tampons distinctes
  pour le direct et pour les films et séries, jamais plus de la moitié de la mémoire
  qui reste à l'app ni de 5/16 du total (120 Mo sur 384, 15 s d'un film à 65 Mb/s), un sixième restant libre mais jamais moins
  d'un douzième (32 Mo), choisis de nouveau après chaque nettoyage (à la baisse seulement quand deux de suite le disent ; après 10 s sans nettoyage, une réserve pleine prend quelques mégaoctets
  de plus, ce qui le provoque, un douzième restant libre), ses blocs gardés d'une ouverture à l'autre et rendus après une
  demi-heure de pause (Lecture rouvre le film là où il était), pour que les coupures d'un fournisseur ne se voient pas et
  qu'un film 4K ne remplisse pas la mémoire d'un boîtier TV (`player/BufferRoom.kt`, `player/PlayerLoadControl.kt`, `core/playback/PlaybackBuffer.kt`), retour automatique au direct quand une
  chaîne prend du retard, Plus → Format d'image (Ajuster, Remplir (rogner), Étirer, gardé pour les vidéos
  suivantes), Plus → Taille des sous-titres (de 75 % à 160 % de la taille donnée par les réglages de sous-titres
  d'Android, gardée aussi : `player/SubtitleSizing.kt`), Sous-titres → Synchronisation des sous-titres (par 0,1 s,
  gardée par version de film et par épisode : `player/SubtitleShift.kt`, docs/TRACKS.fr.md), un film dont le son
  commence tard ou a un trou continue en silence jusqu'à son heure, là où Media3 seul y saute
  (`player/LateSound.kt` ; pas quand l'image a le même trou, ni pour un silence plus long que le tampon, dont le son
  suivant doit d'abord être chargé), un son Dolby ou DTS envoyé tel quel reste avec son image après un saut sur un
  appareil qui compte encore ce qui a été joué avant (`player/SoundClock.kt` : le temps joué et l'horodatage de la sortie
  sont suivis jusqu'à ce que le compte soit juste), Plus → Minuterie de sommeil (Désactivé, 15, 30, 45, 60, 90, 120 min ; le lecteur se met en pause
  quand elle arrive à son terme : `player/SleepTimer.kt`), Plus → Statistiques du flux (format, débits de la
  vidéo et reçu, fluidité, gels et images perdues, et s'ils viennent du réseau ou du lecteur : `core/playback/PlaybackHealth.kt`, les règles d'Apple), Plus → Signaler un
  problème… (un rapport de lecture sans adresse, identifiant ni titre). Les fiches des films et séries indiquent
  le format (MKV, HLS…).
  Sur un téléphone, ses propres commandes Compose par-dessus la vue vidéo de Media3 (`player/PhonePlayerControls.kt`,
  les commandes de Media3 désactivées) : un toucher les affiche, deux touchers sur un tiers latéral sautent 10 s (les
  touchers s'additionnent), un doigt posé 500 ms lit en 2×, des glissements règlent la luminosité (celle de la
  fenêtre) et le volume (celui de la musique), un pincement remplit ou ajuste, un verrou ; Sous-titres, Audio,
  Vitesse, Format d'image et Plus dans des volets ; image dans l'image. À suivre (`player/UpNext.kt`) : les
  20 dernières secondes d'un épisode proposent le suivant, lu à la fin sauf refus. La liste Chaînes d'une chaîne en
  direct (`player/ChannelList.kt`, un volet sur un téléphone, un panneau latéral sur une TV).
- **Replay** depuis l'archive du fournisseur (`OndoRepository.replayRequest`, `core/catchup/`) : Lire le replay sur
  un programme passé du guide, Depuis le début sur celui en cours (guide, commandes du téléphone et de la TV),
  Retour au direct ; un replay garde sa chaîne (touches de chaîne, liste Chaînes), n'entre dans aucun historique, et
  l'archive Xtream est demandée à l'heure du serveur (`content.account`). Une chaîne en direct sans fenêtre où
  reculer, mise en pause par le spectateur 10 s ou plus, reprend depuis l'archive là où elle a été arrêtée
  (`player/LivePause.kt`, comme sur Apple).
- **Dernier plantage** (Réglages → À propos, `data/CrashLog.kt`) : gardé sur l'appareil seulement, sans adresses
  ni identifiants, avec la mémoire dont dispose l'appareil. Une erreur non interceptée, ou la façon dont Android a
  arrêté la dernière exécution quand elle était à l'écran (mémoire épuisée, app qui ne répond pas avec la pile du
  fil principal, plantage en code natif : `ApplicationExitInfo`, Android 11 et plus), et un redémarrage de tout
  l'appareil pendant la lecture : le lecteur garde ce qui est lu (formats, HDR ou Dolby Vision, décodeurs, mémoire
  tampon, mémoire, état thermique ; jamais une adresse, un fournisseur ni un titre) dans un petit fichier réécrit
  toutes les 30 s et supprimé quand la lecture s'arrête normalement (`data/PlayingNow.kt`) ; trouvé au démarrage
  suivant, après un redémarrage de l'appareil, il devient le dernier plantage (« the device restarted during
  playback »).
- **Fréquence d'image** sur une TV avant Android 12 : rien au départ. Avec Réglages → Lecteur → Adapter à la cadence du
  film, un film, un épisode ou un replay demande le mode d'affichage de même définition qui lui va le mieux (sa propre
  fréquence, sinon un multiple, sinon 24 Hz pour 23,976 ; jamais 25 ni 30 Hz, où les commandes traîneraient) par
  `preferredDisplayModeId`, et le lecteur attend l'écran, 5 s au plus, comme Lecture au retour de l'accueil de la TV ;
  l'écran revient à son mode quand le lecteur se ferme. La fréquence est celle du flux, ou lue sur les 3,2 premières
  secondes d'images pendant leur chargement si elle manque ou peut être arrondie (le chiffre du flux reste si elles sont
  irrégulières) ; inconnue, rien ne change. Une autre source choisie pendant le film a sa propre fréquence
  (`player/FrameRateMatching.kt`, `player/FilmRate.kt`).
- **Fréquence d'image** sur une TV Android 12 ou plus : un film, un épisode ou un replay demande à l'écran sa propre
  fréquence avec `Surface.setFrameRate(…, CHANGE_FRAME_RATE_ALWAYS)`, comme Google le recommande pour les films ;
  Android ne change que si le spectateur a réglé la TV pour adapter sa fréquence au contenu, et le lecteur attend
  l'écran pendant ce temps (`player/FrameRateMatching.kt`). Les chaînes en direct gardent l'écran tel quel (chaque
  changement de chaîne le noircirait).
- **Stockage** : documents JSON dans le stockage privé de l'app (`data/AppStore.kt`), exclus des sauvegardes
  (`res/xml/backup_rules.xml`, `data_extraction_rules.xml`) : réglages, playlists avec leurs identifiants, Ma
  liste, collections, progression et rappels, catalogue et guide de chaque playlist (le guide servi 6 heures avant
  d'être téléchargé à nouveau, comme sur les appareils Apple ; Actualiser le télécharge tout de suite ; en mémoire,
  ses programmes sont quelques tableaux, leurs textes lus dans un fichier temporaire sans nom,
  `core/model/PackedPrograms.kt`), et fiches de films et de séries
  ouvertes (jusqu'à 1 000 films et 300 séries par playlist, téléchargées à nouveau après 7 jours pour un film
  et 12 heures pour une série, toujours affichées quand le fournisseur est injoignable ;
  `data/DetailsArchive.kt`). Affiches et vignettes sont gardées sur le disque par Coil 3 jusqu'à la désinstallation
  de l'app (dans son propre stockage, pas le dossier de cache qu'Android vide ; jusqu'à un dixième de l'espace libre,
  de 256 Mo à 2 Go ; `OndoApplication.kt`).
- **Synchronisation sur le réseau local** (Réglages → Synchroniser sur ce réseau, désactivée tant qu'on ne l'active
  pas ; `data/LocalSync.kt`, `data/SyncData.kt`, `core/sync/`, spécifiée dans [SYNC.fr.md](SYNC.fr.md)) : tant
  qu'Ondo est au premier plan, l'appareil s'annonce avec Bonjour (`NsdManager`, `_ondo._tcp`), répond aux sessions
  sur un port TCP, trouve les autres appareils Android et se synchronise avec eux ; iPhone, iPad et Mac s'y
  connectent. Playlists, Ma liste (avec les acteurs et réalisateurs gardés), collections (avec leurs personnes),
  progression, profils, ordre des rangées, présélections, catégories masquées, jeton TMDb et clés des services de
  sous-titres ; seules des adresses locales sont contactées ou acceptées.
- **Langues** : anglais, français, espagnol, portugais, chinois (simplifié), arabe (de droite à gauche) et
  hindi (`res/values-*`), proposées aussi dans le réglage de langue par app d'Android 13
  (`res/xml/locales_config.xml`).
- **Android TV / Google TV** (`ui/tv/`) : une entrée et une bannière dans le lanceur Leanback
  (320 × 180 en xhdpi, dessinée par `fastlane/creative/render.mjs --tv`), écran tactile non requis. Compose for TV
  (`androidx.tv:tv-material`) en noir et blanc avec la police Inter (`TvDesign.kt`, `ui/theme/Theme.kt`) : une barre en haut avec les onglets, Recherche et
  Réglages, qui reste à l'écran quand la page défile dessous (`TvShell.kt` ; elle reste sur les titres d'une catégorie et sur les pages de genre, d'année et de prix ; Retour mène en haut de la page et à la barre, revient d'une page sur ces pages, puis mène à l'Accueil ; sur l'Accueil il ne fait rien, c'est le bouton Accueil de la télécommande qui quitte Ondo), un Accueil ouvert
  par une image encadrée (`TvHomeScreen.kt`) et des fiches film et série (`TvDetailScreens.kt`) avec l'image de fond derrière le
  texte et des boutons ronds à côté de Lecture, des Réglages en deux volets où chaque playlist a ses boutons à portée de télécommande (`TvSettingsScreen.kt` ;
  Supprimer demande d'abord, en commençant sur Annuler), des cartes qui se soulèvent avec une ombre douce et un reflet à la sélection et des rangées qui dépassent du bord droit ;
  les autres pages sont les écrans Compose dans la zone sûre de la TV (48 × 27 dp). Une sélection qui revient sur
  la carte quittée (`FocusMemory`) et entre d'elle-même dans chaque page (`FocusEntry`), des rangées qui défilent
  jusqu'au tiers. Gauche et Droite suivent une ligne et s'arrêtent à ses bouts, sur chaque page (`keepsToItsLine`). Lecteur : ses propres commandes pour la télécommande, par-dessus la vue vidéo de Media3
  (`player/TvPlayerControls.kt`, `player/PlayerControls.kt`) : de grands boutons ronds, une barre de progression dont la
  cible avance par pas de plus en plus grands, la vidéo s'y rendant quand la télécommande s'arrête (un saut par
  déplacement), des panneaux Sous-titres, Audio, Vitesse et Plus avec les pistes nommées par langue
  (`player/TrackChoices.kt`) ; pendant la lecture, les commandes se masquent 5 s après la dernière touche. OK met en
  pause, Gauche / Droite reculent et avancent de 10 s quand le flux le permet (sinon elles affichent les commandes),
  Haut / Bas, CH+ / CH−, les chiffres et la chaîne précédente changent de chaîne (`player/RemoteKeys.kt`, `core/library/ChannelZapping.kt`), un bandeau de chaîne, Retour ferme
  un panneau, puis les commandes.
  Qualité des apps TV de Google : pas d'image dans l'image sur une TV, l'écran gardé allumé seulement pendant la
  lecture, pas de navigateur (les règles de confidentialité et la page d'aide s'ouvrent dans une page de l'app
  limitée à elles), pas de sélecteur de fichier ni de bouton de partage quand la TV n'en a pas, un cache d'images
  en mémoire plus petit sur un appareil à peu de mémoire.
- **Grands catalogues** : ce que les écrans tirent d'un catalogue entier est calculé une fois par catalogue, en
  arrière-plan, dès qu'il arrive (`OndoViewModel`) : les versions d'un film sont regroupées (l'accueil en a besoin
  d'abord), puis les films et les séries sont rapprochés des récompenses (`MovieAwards.prepare`), si bien que la
  première ouverture de Films et de Séries ne fait que les lire (`TabFirstOpenTest`). Des sections de trace
  (`Ondo.prepareCatalogue`, `Ondo.awards.*`, `Ondo.vod.*`) montrent ces étapes dans une trace système.
- **Tests** : unitaires (bibliothèque, vitrine, écrans, dépôt, ViewModel), Compose (Robolectric), la
  télécommande sur une TV (`TelevisionTest`, `PlayerRemoteTest`, `TvPlayerRemoteTest`, `TvPlayerControlsTest`), les gestes du
  lecteur du téléphone (`PhonePlayerOverlayTest`), captures Roborazzi qui servent de captures
  Google Play (téléphone, tablettes 7" et 10", TV, dans chaque langue de la fiche, l'arabe de droite à gauche), comparées à des références versionnées
  (voir [Captures d'écran et régressions](#captures-décran-et-régressions)).
  Chaque classe de test prend `HangGuard` comme première règle (`check_hang_guard.py` en CI) : un test qui dure plus
  de 120 s échoue avec la pile de chaque thread dans le journal et dans `build/reports/tests/hang-guard`, et chaque
  test est nommé quand il commence et quand il finit : un test bloqué est nommé au lieu d'un job qui attend en
  silence son délai.
  Robolectric ne télécharge jamais Android pendant les tests : son jar `android-all-instrumented` pour chaque niveau
  de SDK des tests (`sdk=35` dans `robolectric.properties`, tout `@Config(sdk = ...)`) est déclaré dans la
  configuration `robolectricRuntime` de `app/build.gradle.kts` : Gradle le télécharge avec ses nouvelles tentatives et
  son cache, et chaque tâche Test (`coldStartTest` comprise) lit sa copie avec `robolectric.offline=true`. Un test
  fixé sur un nouveau niveau de SDK, ou une nouvelle version de Robolectric, demande d'y ajouter son jar (la version
  donnée par `DefaultSdkProvider` de Robolectric) : `test_robolectric_offline.py` (CI) échoue tant qu'il manque.

Prévu ensuite (pas encore inclus) : Chromecast, téléchargements, un second moteur libVLC ; sur une TV, chaînes du
lanceur et recherche vocale.

## Captures d'écran et régressions

Les tests Roborazzi prennent deux sortes de captures à partir du catalogue de démonstration (titres fictifs, films
libres, chaînes inventées, adresses `example.com`) :

- **Captures de la fiche du store**, en taille réelle, dans `android/app/src/test/screenshots/play/<langue>/` (non
  versionnées : le workflow de release les refait), dans chaque langue de la fiche Google Play
  (`PlayStoreScreenshots.LOCALES` : les sept langues de l'app ; `es-419` reprend celles d'`es-ES`). Les textes du
  catalogue de démonstration (résumés, guide, nom de la playlist) existent dans les sept langues
  (`fixtures/showcase/tools`) ; titres, noms de chaînes et catégories sont ceux du fournisseur et ne changent pas.
- **Les images du guide d'utilisation** (`GuideScreenshots`, anglais et français, dans
  `android/app/src/test/snapshots/guide/`) : les écrans de réglages avec des catégories et des appareils inventés, montrés
  par `README.md` et `README.fr.md`, comparés comme les autres.
- **Captures de référence**, en demi-taille, versionnées dans `android/app/src/test/snapshots/` : les écrans du store
  de la TV (anglais et français) et du téléphone (anglais), et les onglets de la TV tels que la télécommande les laisse
  (`TvScreenshots` : Films avec une rangée sélectionnée, le parcours onglet → Bas → Bas sur Films et sur Séries
  (`movies-tab-focused`, `movies-down-1`, `movies-down-2`, `series-…`), les titres d'une catégorie depuis l'onglet
  puis Bas (`grid-category`, `grid-down-1`), leurs puces de tri atteintes avec Haut (`grid-sort-chips`) et loin dans
  une longue grille (`grid-down-3`), les rangées après Retour depuis les titres d'une catégorie, le focus sur sa carte
  Tout voir (`rows-after-back`), la carte Tout voir de la rangée Nouveaux films (`movies-new-see-all`) et la page
  qu'elle ouvre avec ses puces de tri (`grid-new`, `grid-new-sort-chips`), les titres d'un genre (`browse-genre`), Accueil avec la télécommande dans ses
  rangées).

Le workflow *Android* compare chaque capture à sa référence (`./gradlew :app:verifyRoborazziDebug`) ; au plus 0,1 %
des pixels peuvent différer (anticrénelage, `screenshots/Baselines.kt`). Une capture qui a changé fait échouer le
run : le résumé du job les liste et l'artefact **android-screenshot-diffs-<partie>** de la partie où elle a tourné (`listed`, `rest`, ou `all` à l'enregistrement ; docs/CI.fr.md) contient, pour chacune, la référence, la
nouvelle image et leur différence. Tant qu'aucune référence n'est versionnée, les captures sont enregistrées, pas
comparées, et le résumé le dit.

Un changement voulu de l'interface enregistre de nouvelles références, sur la branche de travail, jamais sur `main`
ni sur un tag : lancer à la main le workflow *Android* sur cette branche avec *record_screenshots* coché
(`gh workflow run android.yml --ref <branche> -f record_screenshots=true`). Ses tests doivent passer ; un job à part,
le seul autorisé à écrire, versionne alors les nouvelles références sur cette branche (auteur `ci`, une adresse
`noreply`, les métadonnées des images retirées). Récupérer la branche ensuite, et regarder les images du commit avant
de la fusionner.

Ce qu'une image ne prouve pas a ses propres tests : `TvLayoutRegressionTest` (l'image de l'en-tête depuis le haut de
l'écran et cadrée vers son haut, aucune ligne de playlist écrite dans la barre du haut (Accueil, Films, Séries, titres d'une
catégorie et d'un genre : son état seulement), chaque type de rangée entier sous l'en-tête en 960 × 540 dp, le parcours onglet → Bas → Bas
sur Films et Séries avec l'en-tête sur le titre sélectionné avant son attente, une barre du haut avec les seuls
onglets, Recherche et Réglages, le nom d'une catégorie entier sur sa ligne, les titres d'une catégorie et d'un genre
sans rangée à eux au-dessus des affiches, Bas depuis l'onglet sur la première affiche et jamais sur une puce de tri,
l'ordre choisi avec la puce Tri atteinte par Haut depuis la première rangée, la grille d'une catégorie à cinq affiches
par rangée qui défile par rangées entières vers le bas et vers le haut, et une rangée de Films d'environ cinq affiches
de large) ; `TvRowsClearOfTheBottomEverySurfaceTest` (sur chaque page à rangées d'affiches, la carte sélectionnée,
agrandie par le focus, à l'écart des 5 % qu'un téléviseur peut rogner ; sous un en-tête (Accueil, Films, Séries, titres
d'une catégorie et d'un genre), l'affiche sélectionnée et sa rangée entières dans leur liste, qui descend jusqu'à ces 5 %
comme celle de l'Accueil, et un déplacement le long d'une rangée ne déplace jamais les rangées vers le haut ou le bas) ; `SeeAllEverywhereTest` (chaque rangée de l'Accueil, de Films et de
Séries, sur une TV et sur un téléphone : Tout voir là où la rangée peut contenir plus qu'elle n'affiche, qui ouvre la
grille commençant par les titres de la rangée dans son ordre ; les rangées sans Tout voir nommées avec la raison) ;
`TelevisionFocusTest` (Tout voir ouvre les titres d'une catégorie et Retour revient à la même rangée et à
la même carte, défilées comme avant ; un autre onglet puis Films de nouveau montre les rangées ; Ondo relancé montre
les rangées).

### Avant de modifier un écran TV (liste anti-régressions)

1. Lancer les tests et les captures sur la branche (le workflow *Android*) avant le changement : ils doivent passer.
2. Faire le changement ; ajouter ou mettre à jour un test du comportement qu'il doit garder (positions, textes,
   focus), comme dans `TvLayoutRegressionTest`.
3. Relancer le workflow. Une capture a changé : ouvrir les artefacts **android-screenshot-diffs-<partie>** et regarder chaque différence.
4. Toutes les différences sont voulues : enregistrer de nouvelles références (*record_screenshots*) et vérifier les
   images versionnées. L'une ne l'est pas : corriger le changement, jamais la référence.
5. Vérifier en 960 × 540 dp que chaque rangée (son nom, ses cartes et leurs lignes) tient sous l'en-tête, que la
   barre du haut affiche l'état de la playlist (une icône et une durée brève) et aucune ligne de playlist, et que le nom d'une catégorie se lit en entier au-dessus de ses titres.
6. Vérifier le parcours onglet → Bas → Bas avec les captures, sur Films et sur Séries (`movies-tab-focused`,
   `movies-down-1`, `movies-down-2` et de même pour `series`) : sur l'onglet, la première rangée entière sous
   l'en-tête et aucune zone vide ; à chaque Bas, le titre de la carte sélectionnée aussitôt dans l'en-tête. De même
   sur les titres d'une catégorie (`grid-category`, `grid-down-1`, `grid-down-3`) : les affiches juste sous
   l'en-tête, sans rangée à elles au-dessus, cinq par rangée, la rangée sélectionnée entière en haut et aucune coupée
   au-dessus.

## Plan initial

Écrit avant la v1, qui en diffère : documents JSON dans le stockage privé au lieu de Room, DataStore et
l'Android Keystore, pas de Hilt, tests du cœur sous JUnit 4, fastlane au lieu de Gradle Play Publisher, et
pas encore de DASH, d'extension FFmpeg, de Cast ni de service de premier plan pour la lecture.

À démarrer une fois la version iPhone / iPad / Mac validée et publiée. Objectif : la même app, native,
sans compromis sur la qualité, en réutilisant tout ce qui peut l'être (spécifications, jeux de test,
textes, icône, fiche) plutôt que du code Swift.

## 1. Choix techniques

| Sujet | Choix | Pourquoi |
|---|---|---|
| Langage / UI | Kotlin, Jetpack Compose, Material 3 (thème Ondo) | standard Android actuel |
| Cibles | téléphones et tablettes Android 8+ (API 26), **Android TV / Google TV** (Compose for TV) | l'IPTV se regarde surtout sur la TV |
| Lecture | **AndroidX Media3 / ExoPlayer** (HLS, DASH, MPEG-TS, sous-titres), extension FFmpeg pour les codecs audio | lecteur standard d'Android, PiP, MediaSession |
| Second moteur | libVLC Android (LGPL) en repli, comme sur iOS | MKV / AVI / flux exotiques |
| Diffusion | Google Cast (Media3 `CastPlayer`) | Chromecast natif |
| Réseau | OkHttp + Kotlin coroutines / Flow | |
| Stockage | Room (catalogue, guide), DataStore (réglages), Android Keystore (mots de passe) | |
| Images | Coil 3 | équivalent de Nuke |
| Synchro | Google Drive *appDataFolder* (optionnelle) au lieu d'iCloud, même format JSON | |
| Injection | Hilt | |
| Tests | JUnit 5 + Turbine (cœur), Compose UI tests, Roborazzi (captures) | |
| CI/CD | GitHub Actions (lint, tests, build), Gradle Play Publisher → Google Play (piste interne puis production) | |

## 2. Cœur `core` (Kotlin pur, sans Android)

Port fidèle d'`IPTVCore`, piloté par les **mêmes fichiers de test** (`Packages/IPTVCore/Tests/IPTVCoreTests/Fixtures`
et les cas des tests Swift) pour garantir un comportement identique :

- M3U (parseur octet par octet, attributs `tvg-*`, `catchup*`, en-têtes `#EXTVLCOPT`), XSPF, JSON
- Xtream Codes (décodage tolérant), XMLTV en flux (gzip, filtres fenêtre / chaînes)
- URL de catch-up (default, append, shift, flussonic, Xtream), numérotation, correspondance EPG
  (automatique, suggestions, choix manuel), recherche
- Bibliothèque : favoris, historique, listes, rappels, chaînes masquées — avec la **même fusion
  déterministe** (marqueurs datés) pour que la synchro reste compatible

## 3. Écrans (parité avec iOS)

Accueil, Live TV, Guide (grille + guide de chaîne), Films, Séries, Recherche (dont programmes), Favoris
et listes, Téléchargements, Réglages, Profils / contrôle parental, Lecteur (panneau chaînes / guide,
redémarrer / revoir / direct, dernière chaîne, zapping par numéro y compris télécommande, pistes,
sous-titres, PiP, minuterie), Multivue (tablette / TV).

Spécifique Android TV : navigation au D-pad, guide plein écran, touches CH+/CH−, chiffres, « Info »,
lancement depuis l'écran d'accueil (chaînes recommandées).

## 4. Jalons

1. `core` + tests portés depuis la suite Swift (CI Linux)
2. App téléphone : sources, Live TV, lecteur Media3, guide
3. Films / séries, recherche, bibliothèque, profils, rappels (WorkManager + notifications)
4. Android TV (Compose for TV), multivue, Cast
5. Synchro, sauvegarde / restauration compatibles avec iOS
6. Fiche Google Play (textes et captures réutilisés), politique de confidentialité (même page), publication

## 5. Points d'attention Google Play

- Politique « Contenu non autorisé / propriété intellectuelle » : comme sur l'App Store, aucune chaîne
  fournie et pas de démo, avertissement clair ; les examinateurs testent avec une playlist hébergée sur le site
  du projet, qui ne contient que du contenu dont nous avons les droits (site/review).
- Déclarations : pas de collecte de données (formulaire *Data safety* ; les builds avec le diagnostic en direct restent
  en test interne : [RELEASE-ANDROID.fr.md](RELEASE-ANDROID.fr.md), D6), autorisations minimales
  (réseau, notifications, premier plan pour la lecture).
