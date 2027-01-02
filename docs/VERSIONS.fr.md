# Versions des films

*[English version](VERSIONS.md)*

Les playlists listent souvent le même film plusieurs fois : une copie 4K Dolby Vision, une 4K, une HD, une VOSTFR…
Avec **Regrouper les versions** activé (Réglages, activé par défaut), les apps montrent chaque film une seule fois dans
leurs listes, et sa fiche affiche ses versions en badges à choisir. Désactivé, chaque flux apparaît comme la playlist le
liste, exactement comme avant.

Les règles sont dans les cœurs, avec les mêmes tests sur les deux plateformes : `FilmVersions` dans IPTVCore
(`Packages/IPTVCore/Sources/IPTVCore/Library/FilmVersions.swift`) et dans le cœur Kotlin
(`android/core/src/main/kotlin/com/markedoe/ondo/core/library/FilmVersions.kt`). Elles ne perdent ni ne cachent aucun
flux : chaque flux est dans exactement un groupe. Dans le doute, les flux restent séparés. Les deux cœurs lisent les
mêmes catalogues écrits à la main et leurs groupes attendus (`fixtures/film-versions/golden.json`).

## Quand deux flux sont un seul film

Les films, et les séries selon les mêmes règles ([Séries](#séries) plus bas), seulement dans une même playlist (les
chaînes ne sont jamais regroupées).

- **Le titre** comparé est celui du fournisseur sans ses étiquettes (`CatalogueMatcher.displayTitle` : `|FR|`, `[FR]`,
  `FR -`, `STFR|`, `VFF`, `MULTI`, `4K`, `Dolby Vision` écrit en toutes lettres après ou avant le nom, ceux du son
  `Atmos`, `DTS`, `5.1`…), sans tenir compte de la casse ni des accents : « |FR| Le Transport 4K » et « Le
  Transport VOSTFR » sont tous deux « le transport ». Chaque mot que lit une pastille de version est l'une de ces
  étiquettes (les langues comme `Italiano` ou `Deutsch`, `480p`, `HDR10`, `DOVI`, `3D`, `VOSTEN`, le `CAM` ou le `TS`
  d'une copie), de même que les mots de codec et de source (`x264`, `WEB-DL`, `BluRay`…) et le code de langue ou de
  pays d'un fournisseur avant un tiret ou une barre (`RU -`, `GR |`, `EX-YU -`). `US`, `UK`, `AU`, `CA`, `NZ` et `IE`
  restent dans le titre (« US - The Office » et « UK - The Office » sont deux séries), comme les lettres d'un titre
  (« DC - Titans »). `IT -` reste aussi (« IT - Chapter Two ») ; seuls deux flux d'un même identifiant TMDb sont
  comparés sans lui (« IT - Dune » et « FR - Dune »). `fixtures/film-versions/title-tags.json`
  les liste, avec des mots de titres qui ressemblent seulement à des étiquettes.
  Les apostrophes ne comptent sous aucune forme (`Apostrophes`) : « Don't Wake the Harbor », « Don’t… », « Dont… » et
  « Don t… » sont un seul titre, comme « L'Amour du Phare », « L Amour… » et « LAmour… ». Une forme sans apostrophe qui
  est un autre mot (« Well » pour « We'll », « Lion » pour « L'Ion ») reste un autre titre, sauf si les deux ont le même
  identifiant TMDb. `fixtures/film-versions/apostrophes.json` liste les deux sortes.
- **Règle A, l'identifiant TMDb du fournisseur.** Le champ `tmdb` (ou `tmdb_id`) de la liste Xtream ne compte que s'il
  est un nombre entier supérieur à zéro (`0`, vide, `true`, `12.5` ou du texte ne sont pas un identifiant). L'identifiant
  d'un fournisseur peut être faux (une suite associée au premier film, l'identifiant d'une saga sur chaque film) : deux
  flux du même identifiant ne sont regroupés que si tout concorde :
  - **la même année** quand les deux en ont une (un groupe n'a jamais deux années : « Dune » 1984 et « Dune » 2021
    restent séparés) ;
  - **les mêmes nombres** : un nombre dans un titre que l'autre n'a pas ou écrit autrement (2, IV, deux, two…) fait un
    autre film (« Toy Story » et « Toy Story 3 », « Episode IV » et « Episode V », « Fast and Furious 7 » et « 8 ») ;
  - puis **le même titre**, ou **les mêmes mots** sans les mots courts comme « the », « le » ou « de » (« the matrix » et
    « matrix ») ; ou les mots de l'un sont les premiers mots de l'autre (« le transport » et « le transport heritage »)
    **seulement avec la même année donnée des deux côtés** et aucun mot de suite parmi les autres (partie, chapitre,
    épisode, volume… dans les langues des apps) : « Dune: Part Two » n'est pas « Dune ».

  « Alien » et « Aliens » ne s'accordent pas, ni « Harry Potter and the Chamber of Secrets » et « …the Prisoner of
  Azkaban ». Un flux dont le titre ne s'accorde pas reste à part et est compté (`idTitleMismatches` ; parmi eux,
  `prefixWithoutYears` sont ceux gardés à part seulement faute d'année). **Deux identifiants différents ne sont jamais
  dans le même groupe**, quels que soient les titres.
- **Les noms qui ne disent rien du film** ne sont jamais regroupés : un nom fait seulement des étiquettes des fournisseurs
  (« 4K », « [FR] MULTI »), ou, sans identifiant, un simple nombre (« FR - 2021 »). Les mots qui sont aussi des étiquettes
  (« French Kiss », « Johnny English », « The Good German ») ne sont des étiquettes qu'après un délimiteur (« Dune -
  Italiano », « Dune (Italian) ») ou en capitales à la fin d'un titre qui n'est pas tout en capitales (« Dune
  ITALIANO ») : jamais le premier mot d'un titre (« FRENCH KISS », « HINDI MEDIUM ») ni dans un titre tout en capitales
  (« THE GOOD GERMAN ») ; `3D`, `IT` et `RU` en bout de nom seulement après un
  délimiteur (« Dune - 3D », « Dune (IT) »), car « Piranha 3D » et « IT » sont des titres ; un code avant deux-points
  reste (« IT: Chapter Two ») ; `CAM` et `TS` seulement en capitales.
- **Règle B, pas d'identifiant d'un côté ou des deux.** Exactement le même titre et la même année, présente des deux
  côtés : pas d'année, pas de groupe ; aucune année de tolérance (« Dune » 1984 et « Dune » 2021 sont deux films ;
  « Sandstorm » et « Sandstorm 2 » aussi). Un flux sans identifiant ne rejoint un groupe avec identifiant que si un seul
  identifiant a ce titre et cette année ; si deux en ont, il reste avec les flux sans identifiant (`ambiguousTitles`),
  et ne relie donc jamais deux identifiants.

## Ce que montrent les apps

- **Les listes** (rangées, grilles, recherche, pages d'une personne, d'un genre, d'une année ou d'une récompense,
  Accueil, Ma liste, Titres similaires) : chaque film une fois. Dans une catégorie, la première de ses versions dans
  cette catégorie le représente : un film est donc dans chaque catégorie où se trouve l'une de ses versions.
  La page d'une personne va plus loin : des copies dont les titres sont dans deux langues, que ces règles laissent
  séparées, n'y apparaissent qu'une fois quand les crédits de TMDb disent que c'est la même œuvre (`CreditedTitles`),
  dans la langue du spectateur si elle y est.
- **La fiche d'un film** : ses versions en pastilles (qu'atteint la télécommande sur une TV). Chaque pastille dit en
  toutes lettres, dans la langue de l'app, ce qui distingue sa version des autres (`FilmVersions.choices`, les mêmes
  règles et la même table dans les deux apps : `fixtures/film-versions/labels.json`). Les tags sont lus dans le nom du
  flux et dans celui de sa catégorie :
  - qualité : 4K (4K, UHD, 2160p), Full HD (FHD, 1080p), HD (HD, 720p), SD (SD, 480p, 576p) ;
  - image : Dolby Vision (DV, DoVi, Dolby Vision), HDR (HDR, HDR10, HDR10+), 3D (3D, SBS, HSBS), IMAX, HEVC (HEVC,
    H.265, x265) ;
  - langue : Multilingue (MULTI, DUAL), Français (France) (VFF, TRUEFRENCH), Français (Québec) (VFQ), Français
    (international) (VFI), Français (VF, FRENCH), Version originale (VO), Anglais, Espagnol, Allemand, Italien,
    Portugais, Arabe (le mot, ou un code en capitales à un bout du nom ou de la catégorie, séparé par un délimiteur du
    fournisseur : « FR - … », « |EN| Movies », « [IT] … », « … (DE) » ; le premier mot de « IT WAITS BELOW » n'est pas
    un code) ;
  - sous-titres : VO, sous-titres français (VOSTFR, STFR, SUBFR, ST FR, FR SUB), VO sous-titrée (VOST, VOSTA,
    SUBBED) ;
  - une copie filmée ou sortie avant la sortie du film : Copie cinéma (CAM) (CAM, HDCAM), (TS) (TS, HDTS, TELESYNC),
    (TC) (TC, TELECINE), (SCR) (SCREENER, SCR, DVDSCR), (R5), (Workprint) (WORKPRINT), lue dans le nom ou la catégorie
    (« Cinema CAM ») ; les courts et « Screener » seulement en capitales, pour que « The Night Cam » garde son mot. Une
    telle copie n'est jamais une même pastille avec une vraie copie, sa pastille vient après les leurs, et elle n'est
    jamais lue en premier (elle passe après toutes les autres versions, quel que soit l'écran).

  Un mot de tag qui est aussi un mot de titre (English, French, Spanish, German, Italian, Portuguese, Arabic, Dual, VO,
  SD) n'est un tag qu'en dehors des mots que partagent les noms de toutes les versions : « The English Orchard » et
  « The English Orchard MULTI » se lisent « Standard » et « Multilingue ». Une espace insécable sépare les mots comme une
  espace.

  **Des versions qui lisent la même chose sont une seule pastille.** Un panel range souvent un même flux dans deux
  catégories (« |FR| AJOUTÉS » et « |FR| DRAME | THRILLER »), parfois avec une autre casse. Des versions aux mêmes
  tags de pastille (qualité, HDR ou Dolby Vision, 3D, IMAX, codec, langue, sous-titres), au même conteneur et au même nom
  une fois normalisé (casse, accents, apostrophes, ponctuation, préfixe du fournisseur comme « |FR| » et année omis :
  `FilmVersions.nameKey`) forment une pastille, nommée comme une seule version : « |FR| Copper Vallée », « |FR| COPPER
  VALLÉE » et « |FR| Copper Vallée 4K DV » se lisent « Standard » et « 4K Dolby Vision ». La pastille lit son flux
  préféré, selon les règles de la version montrée d'abord (plus bas) : celui en cours, sinon le dernier choisi, sinon le
  premier dans l'ordre du catalogue. Ses autres flux ne sont jamais lus d'eux-mêmes : quand le préféré ne
  répond plus, le lecteur le réessaie, puis demande avant de lire un autre flux de la pastille ou une autre version
  ([PLAYBACK-RECOVERY.fr.md](PLAYBACK-RECOVERY.fr.md)). La progression reste celle du flux lancé : une version en
  cours reprend là où elle en était.

  Une pastille ne nomme que ce qui diffère entre les versions, dans cet ordre (« 4K Dolby Vision », « HD · VO,
  sous-titres français ») : un tag que toutes les versions ont est omis. Deux versions qui se liraient pareil ajoutent
  les mots de leur nom que les autres n'ont pas (« Extended Cut ») ; une version sans aucun tag, à côté de versions qui
  en ont, s'appelle « Standard ». Des pastilles encore identiques ajoutent, dans cet ordre, leur conteneur
  (« Standard · MKV », « Standard · MP4 »), puis les mots du fournisseur que les pastilles ne savent pas nommer, tels
  que le nom les écrit (« DUB »). Le nom d'une catégorie ne distingue jamais des pastilles : la fiche d'un film ne montre
  aucune catégorie (seuls les tags qu'on y lit comptent : « FILMS 4K » est de la 4K, « Cinema CAM » une copie
  cinéma). Des pastilles encore identiques
  sont numérotées (« 4K 1 », « 4K 2 » ; « Version 1 », « Version 2 »), en dernier recours. Deux pastilles d'un même film
  ne se lisent jamais pareil, et un film dont toutes les versions lisent la même chose n'a pas de pastille. Un lecteur
  d'écran dit « Version : 4K Dolby Vision ». La version choisie est celle qui est lue ; Lecture, la progression et le
  badge du format sont les siens.
- **Données du titre** : ce que l'app a lu chez le fournisseur pour un titre, à photographier quand une pastille se lit
  mal. Dans le lecteur, Plus, Statistiques du flux les montre à côté des statistiques (les deux apps) : le titre
  affiché, le nom du fournisseur, les identifiants (un numéro du fournisseur seulement, jamais ceux d'une playlist M3U,
  qui sont un hachage de l'adresse du flux), la catégorie (nom et identifiant), l'année, les tags lus, les
  identifiants TMDb (la liste du fournisseur, sa fiche, et sur Android le titre reconnu), le conteneur ; pour les
  versions d'un film (quatre au plus, celle en lecture d'abord), la pastille, le nom, la catégorie, l'identifiant, le
  conteneur et les tags de chacune, celle en lecture, celle lue en premier et pourquoi ; chaque flux reste listé, ceux
  qu'une même pastille réunit marqués « identique à » celui que lit leur pastille ; pour un épisode, son titre brut et
  le nom de sa série. Le titre affiché est celui de l'app dans les deux apps, sans les tags du fournisseur autour du
  nom (`CatalogueMatcher.displayTitle`), comme le montre la fiche du film (la barre du lecteur d'Apple montre encore le
  nom du fournisseur tel quel). Sur une TV, OK maintenu sur la pastille d'une version, sur la page d'un film, montre la même
  chose pour toutes les versions, chacune une étape de la télécommande. Jamais d'adresse, d'identifiant, de mot de passe
  ni de serveur : ceux de la playlist sont masqués partout où ils apparaissent, comme les adresses, `user:password@`,
  les valeurs de requête, les adresses IP et `hôte:port` (`Redaction`, les mêmes règles et la même table sur les deux
  apps : `fixtures/title-data/redaction.json`). Elles ne sont pas dans le rapport de problème.
- **La version montrée d'abord** (et lue depuis une affiche) : celle en cours ; sinon la dernière choisie sur cet
  appareil ; sinon celle que le spectateur comprend le mieux ; parmi celles-ci, celle qui convient le mieux à l'écran ;
  sinon la première. Une copie cinéma et un flux Dolby Vision que cet écran montre en fausses couleurs passent en
  dernier, quelle que soit leur langue.
  - **Les langues du spectateur** sont celles du profil ouvert (Réglages, Lecteur : Langue audio, Langue des
    sous-titres) ; ce qu'il a choisi dans le lecteur pour ce film ou cette série passe avant
    ([TRACKS.fr.md](TRACKS.fr.md)), et « Automatique » est la langue de l'app. Un autre profil, ou une autre langue
    réglée, fait choisir de nouveau aussitôt ; les groupes, communs aux profils, restent tels quels. L'ordre
    (`VersionLanguages`, `fixtures/film-versions/language.json`) : un son dans la langue audio ; puis plusieurs sons dont
    aucun n'est nommé (MULTI, DUAL), sauf si la catégorie ou les autres tags désignent la langue audio : il vaut alors le
    premier et l'écran décide ; puis des sous-titres dans la langue des sous-titres ; puis des sous-titres dans la
    langue audio ; puis rien de dit, ou plusieurs sons avec une autre langue nommée ; puis la langue originale, ou
    d'autres sous-titres ; puis un son dans une autre langue, celle des sous-titres d'abord. Pour un son anglais et des
    sous-titres français, une VOSTFR passe donc avant la version française. Sous-titres désactivés, une
    version dont on sait seulement qu'elle est sous-titrée dans la langue audio passe après une qui ne dit rien.
  - **La langue passe avant l'image** : une version dans la langue du spectateur est lue avant une meilleure image dans une
    autre, même si c'est un fichier Dolby Vision dont le profil n'est pas connu sur un écran sans Dolby Vision (ses
    couleurs peuvent être fausses) ; seule une version qu'on sait en fausses couleurs, ou une copie cinéma, passe en dernier.
  - Une VOSTFR dit la langue de ses sous-titres, pas celle de son son : elle ne compte que par ses sous-titres, après une
    version dont le son est celui du spectateur, sauf si son nom donne aussi le son (« EN - … VOSTFR ») ou si le lecteur
    a lu ses pistes.
  - La langue d'une version est celle de ses pistes une fois que le lecteur les a lues ; sinon ce que dit son nom ; sinon
    ce que dit sa catégorie (« FR | Films »). Les codes des langues et des pays (« RU », « SE », « EX-YU ») se lisent dans
    une table à part (`VersionLanguages`), distincte de celle des langues masquées. Une catégorie qui nomme des doublages et
    des sous-titres (« VF & VOSTFR ») ne dit rien des sous-titres d'une version dont le nom donne la langue. « MULTI SUB »
    veut dire plusieurs sous-titres, pas plusieurs sons. Un code qui est aussi un mot du titre (« IT - … ») n'est pas lu
    quand toutes les versions l'ont. Les apps n'ont pas de réglage « la langue originale d'abord » : qui la veut
    choisit cette version, qui est retenue, ou règle cette langue audio.
  - Tout ce qui choisit une version de soi-même suit cette seule règle : Lecture d'une affiche et du carrousel, la fiche,
    les données du titre, Ma liste. L'épisode suivant reste dans la version en lecture, et le lecteur ne passe de
    lui-même à aucune autre source ([PLAYBACK-RECOVERY.fr.md](PLAYBACK-RECOVERY.fr.md)).
- **Ce que la fiche dit du film** (nom, affiche, description, genre et note du fournisseur) : ce que dit la version
  ouverte, sauf si elle n'est pas dans la langue du spectateur (son ou sous-titres) et qu'une autre l'est : alors ce que
  dit celle-là, quelle que soit la pastille choisie. Les affiches et le carrousel gardent le nom et l'image de la première
  version : ils restent les mêmes d'une actualisation à l'autre, et aucune langue n'est lue pour tout un catalogue.
- **Ce qui convient à l'écran** se lit dans ce qu'on sait de chaque version (mesuré, sinon selon le fournisseur, sinon
  les tags du nom) et dans l'écran (`FilmVersions.score`, `fixtures/film-versions/screen.json`), sans aucun réglage :
  - **La résolution d'abord.** Sur un écran 4K : 4K, 1080p, une version qui n'en dit aucune, 720p (ou « HD »), SD. Sur un
    autre (un téléviseur ou un projecteur 1080p, un téléphone, une tablette) : 1080p, une version qui n'en dit aucune,
    720p, 4K, SD. Une version qui n'en dit aucune est le plus souvent en 1080p. La 4K y passe après le 720p : elle n'y
    montre rien de plus, demande plusieurs fois le réseau, et un tel appareil peut ne pas la décoder. Une taille connue
    passe toujours avant une étiquette, ou son absence. À résolution égale, le Dolby Vision puis le HDR passent d'abord là
    où l'écran les montre. Là où il ne les montre pas, une version HDR passe après toutes les autres (ses couleurs sont
    délavées) : un écran 4K sans HDR joue une version 4K en SDR, sinon celle en 1080p.
  - **L'écran est relu** quand il change : sur Android quand son écran est branché, ou change de taille ou de types HDR (pas de seule fréquence), pendant que l'app
    est affichée, et chaque fois qu'elle revient devant ; sur un Mac quand un écran est branché ou que la fenêtre passe
    sur un autre. La fiche d'un film ou d'une série déjà ouverte sélectionne alors la version qui convient, sans déplacer
    la télécommande. De même pour ce qui n'est lu qu'un instant après le lancement : d'ici là, un écran dont on ne sait
    pas s'il est 4K compte comme non 4K.
  - **la 4K** sur un écran 4K, quel que soit son mode du moment. Sur Android, dans cet ordre : le plus grand de
    `Display.supportedModes` en taille physique (un boîtier qui dessine une interface 1080p, ou qui lit 1080p en
    « auto » tant qu'aucun film ne joue, reste un écran 4K) ; sinon la taille que Media3 lit de l'écran d'une TV
    (`Util.getCurrentDisplayModeSize` : la propriété `vendor.display-size` qu'écrit un boîtier, `sys.display-size` avant
    Android 9, la dalle 4K d'une Sony BRAVIA), pour un boîtier en « auto » qui ne liste que le mode 1080p de son
    interface ; sinon, sur une TV seulement, un écran qui prend le HDR avec un décodeur matériel HEVC ou Dolby Vision
    pour 3840×2160, seulement là où rien d'autre ne peut le dire : l'écran ne liste qu'une taille et Media3 n'a lu
    aucune taille d'affichage à lui (il rend celle du mode du moment quand une TV n'en écrit pas). Une taille
    d'affichage lue sous la 4K n'est pas de la 4K, pas plus qu'un écran qui liste plusieurs tailles toutes sous la 4K
    (une clé ou une TV HDR 1080p, dont le décodeur peut quand même prendre le 2160p). Une TV HDR 1080p derrière un
    boîtier 4K en « auto » se lit encore 4K : ses versions 4K jouent, réduites. Jamais un téléphone ni une tablette pour
    cette dernière règle, jamais un décodeur logiciel. La taille d'affichage est lue en arrière-plan aussitôt, à chaque
    écran ouvert ; les décodeurs une fois, quelques secondes après le lancement ; un film lancé entre-temps joue la
    version choisie avec ce qu'on sait alors. Chez Apple la taille native de l'écran : un
    écran 4K ou 5K de Mac ; aucun iPhone ni iPad n'a 3840 pixels ;
  - **le HDR** (HDR10, HDR10+, HLG) seulement là où l'écran l'annonce (`Display.getHdrCapabilities`, sans les types que
    l'utilisateur a désactivés ; AVFoundation chez Apple) ;
  - **le Dolby Vision** en premier seulement là où l'écran lui-même annonce le Dolby Vision et qu'un décodeur existe
    (sur Android `MediaCodecList`, lu une fois en arrière-plan à la plus basse priorité, après le premier accueil ; le décodeur d'un boîtier ne fait pas afficher le Dolby
    Vision à un téléviseur). Sur un écran qui ne l'a pas, le profil Dolby Vision de la version décide : 8 et 9 (un 10
    avec une couche de base compatible) lisent leur couche de base HDR10, SDR ou HLG et comptent comme elle ; 5 (un 10
    sans couche de base) donne de fausses couleurs et n'est jamais lu en premier ; un profil inconnu (un nom qui dit
    seulement « DV », le profil 7) est pris comme un 5, tout comme un nom qui dit « DV » quand les caractéristiques du
    fournisseur ne montrent pas de Dolby Vision (le ffprobe d'un panel peut ne lire que la couche de base HDR10 d'un
    fichier profil 5) : seule la mesure du lecteur l'emporte sur le nom. Une telle version reste sur sa pastille, à choisir. Le profil
    vient de l'enregistrement de configuration du fournisseur (`dv_profile`, `dv_bl_signal_compatibility_id`), de la
    chaîne de codec de Media3 (« dvhe.08.06 » : le profil seul) ou de l'enregistrement `dvcC` d'AVFoundation.
- **Les données gardées restent par flux** : favoris, historique, progression et synchronisation ne changent pas, et
  rien de nouveau n'est synchronisé. Un film est vu (et écarté par « Masquer les films déjà vus ») quand l'une de ses
  versions est terminée, et dans Ma liste quand l'une de ses versions y est ; ajouter un film depuis son affiche ajoute
  sa version montrée d'abord, le retirer retire toutes les versions gardées. « Continuer à regarder » montre un film une
  fois, par la version regardée en dernier, avec sa pastille (retirer l'affiche retire les positions de toutes ses versions),
  jusqu'à ce que le film soit vu : une version terminée ou marquée comme vue retire le
  film de cette rangée (et du carrousel), même si une autre version a été laissée en cours ; marqué à nouveau comme
  non vu, cette version revient avec son point de reprise. La dernière version choisie reste sur l'appareil.

### Où un film reprend

Chaque version garde sa propre position, et seule la sienne est enregistrée et synchronisée. Quand une version est ouverte
ou lue, sa position est déduite de toutes (`SharedResume` dans les deux cœurs, `fixtures/film-versions/resume.json`) :

- **La position d'une autre version ne compte que si c'est le même montage** : les deux durées connues, à moins de
  60 secondes l'une de l'autre. Sinon rien n'est partagé : une version longue, ou une copie à 25 images par seconde au lieu
  de 24 (4 % plus courte), reprendrait à la mauvaise scène.
- **La position de la version regardée en dernier l'emporte** : une version dont rien n'a été regardé, ou regardée avant une
  autre, reprend là où l'autre s'est arrêtée, dix secondes plus tôt (jamais avant le début). Sa fiche dit Reprendre, avec
  cette position et sa barre. La position est ensuite la sienne. Lire depuis le début la lance à son début.
- **Jamais en arrière de sa propre position** : une version laissée en cours ne prend la position d'une autre que si elle est
  plus loin. Un bref coup d'œil à une autre version, ou une autre relancée depuis le début, la laisse où elle était.
- **La durée** est celle que le lecteur a lue, gardée avec la position ; sinon celle du fournisseur, si ses détails sont déjà
  sur l'appareil. Rien n'est demandé pour elle : une version dont la durée n'est pas connue dit Lire, puis Reprendre une
  fois ses détails arrivés.
- **Lancée avant que sa durée soit connue**, elle part de sa propre position, et le lecteur compare une fois la durée lue. Si
  c'est le même montage, il propose « Reprendre à 1:11:50 ? » par-dessus le film, pendant 20 secondes
  (`SharedResume.offer`). Le film continue et ne bouge jamais sans un oui ; Plus tard, Retour ou l'absence de réponse le
  laissent où il est, et sa fiche dit ensuite Reprendre. Rien n'est proposé après Depuis le début, sur un
  Chromecast, ni pour un film où l'on ne peut pas se déplacer (Android). Une question sur la source passe d'abord, et la
  proposition après sa réponse ; les 20 secondes sont celles passées à l'écran. Elle disparaît dès que le film a
  dépassé cet endroit.
- **Les positions des autres versions restent telles quelles.** Une version vue ne donne aucune position : marquée à nouveau comme non vue,
  les autres reviennent avec la leur.
- Seules comptent les versions que le spectateur peut voir (aucune catégorie masquée), du profil ouvert. Avec « Regrouper
  les versions » désactivé, aucune.
- **Changer de source dans le lecteur** est autre chose : la lecture continue à la même seconde quelles que soient les
  durées, et la position est enregistrée sous la version lancée ([PLAYBACK-RECOVERY.fr.md](PLAYBACK-RECOVERY.fr.md)).

## Séries

Une série que la playlist liste en plusieurs versions (« The Body MULTI VFF », « The Body 4K DOLBY VISION », « |FR| The
Body |VOSTFR| ») n'apparaît elle aussi qu'une fois, avec **Regrouper les versions** activé, et sa fiche propose ses
versions en pastilles. Les règles sont celles des films (`SeriesVersions` dans les deux cœurs applique `FilmVersions`
aux séries, les mêmes tests des deux côtés : `fixtures/series-versions/golden.json`), dans une même playlist :

- **Règle A**, l'identifiant TMDb du fournisseur, quand la liste des séries Xtream en donne un (`tmdb` ou `tmdb_id`),
  comme pour les films.
- **Règle B**, le même titre sans les étiquettes du fournisseur (comme plus haut) **et la même année** : deux années,
  deux séries (« Harbour Lights » 1980 et 2024) ; un nombre que l'autre n'a pas, une autre série (« Harbour Lights 2 »).
- **Une série listée sans année** (les listes de séries n'en donnent souvent pas) et sans identifiant rejoint la série
  de son titre quand ce titre en a exactement une avec une année ; quand aucune série de son titre n'a d'année, elle
  rejoint la série de son titre avec un identifiant et sans année quand il y en a exactement une, sinon les versions de
  ce titre sans année forment une seule série ; quand le titre a deux séries ou plus avec une année (ou, sans année,
  deux identifiants), elle
  reste seule (une affiche de plus, jamais une série cachée). Calculé une fois toutes les séries avec une année
  placées : le résultat ne dépend pas de l'ordre de la liste, et une série ne réunit jamais deux années.
- **Les listes** (les rangées et Tout de l'onglet Séries, ses grilles, les rangées et le carrousel de l'accueil, la
  recherche, Ma liste, « Continuer à regarder », les sorties que le carrousel demande, la page d'une personne, d'un
  genre, d'une année ou d'un prix, une collection, les sélections, Titres similaires, les listes d'un profil Enfants) :
  chaque série une fois, la première de ses versions la représentant, dans chaque catégorie où se trouve l'une de ses
  versions.
- **Sa fiche** : ses versions en pastilles, chacune disant ce qui la distingue dans la langue de l'app (« 4K Dolby
  Vision », « Multilingue · Français (France) », « VO, sous-titres français »), lu dans son nom et dans celui de sa
  catégorie comme pour un film. Des versions d'années différentes ne sont jamais une seule pastille, et quand les années
  des pastilles diffèrent (une sans année à côté d'une avec une année) chaque pastille avec une année la dit
  (« Standard · 2024 »), pour que chaque version reste accessible. Chaque version est une série à part chez le
  fournisseur (son identifiant, ses saisons, ses épisodes) : la pastille choisie montre ses saisons, ses épisodes et sa
  progression, et Lecture, Ma liste et Marquer comme vu agissent sur elle. Pas de caractéristiques de flux : les pastilles d'une série ne disent que les
  étiquettes de son nom.
- **La version montrée d'abord** (et ouverte depuis une affiche) : celle regardée en dernier ; sinon celle choisie en
  dernier sur cet appareil (gardée à part de celles des films, une série et un film pouvant partager un identifiant) ;
  sinon, parmi celles que le spectateur comprend le mieux (comme pour un film, d'après leurs noms et leurs catégories),
  celle qui convient le mieux à l'écran d'après les étiquettes de son nom ; sinon la première. Sa fiche est celle de cette
  version : nom, affiche et description.
- **Les données gardées restent par identifiant de série** : favoris, historique, progression, mémoire des pistes et
  synchronisation ne changent pas, et rien de nouveau n'est synchronisé. Une série est vue (sa coche sur l'affiche de
  chaque version, hors du carrousel) quand sa version regardée en dernier est vue jusqu'à son dernier épisode : la
  version que son affiche ouvre, parmi celles que le spectateur voit. Les épisodes d'une autre version ne sont pas les mêmes (l'une en avance, l'autre avec la
  saison 1 seulement), donc une version vue jusqu'au bout ne dit rien des autres : une fiche dit vu quand la version
  qu'elle montre l'est, Marquer comme vu et Marquer comme non vu n'agissent que sur cette version, et un épisode laissé
  en cours dans une version garde son affiche dans « Continuer à regarder » même si une autre version, vue après, donne
  sa coche à la série. Elle est dans Ma
  liste, et dans une collection, quand l'une de ses versions y est ; l'ajouter depuis son affiche ou sa fiche ajoute la
  version montrée, la retirer retire toutes les versions gardées. « Continuer à regarder » montre la série une fois, par la version regardée en dernier (comme un
  film). Le son et les sous-titres choisis pour une version sont
  aussi ceux des autres ([TRACKS.fr.md](TRACKS.fr.md)). La progression des épisodes reste celle de chaque version :
  l'épisode d'une autre version démarre à son début.
- **Coût** : regroupées une fois par catalogue, hors du fil principal, en un passage (les tables des films), à chaque
  démarrage (les séries sont une fraction des films ; rien n'est gardé entre deux démarrages).

## De quoi une version est faite

La pastille d'une version et sa page disent de quoi son flux est fait, autant qu'on le sait, jamais plus
(`StreamSpecs`, les mêmes règles et les mêmes mots sur les deux apps : `fixtures/stream-specs/specs.json`). Trois
sources, la meilleure d'abord, champ par champ :

1. **Ce que le lecteur a mesuré** pendant la lecture : la taille, la plage (HDR10, HLG, Dolby Vision, ou SDR) et le
   codec de l'image, le codec, les canaux et l'Atmos (E-AC-3 JOC) du son, d'après les pistes de Media3 sur Android et
   les descriptions de format d'AVFoundation chez Apple (le rendu le plus haut d'un flux adaptatif ; chez Apple un flux
   HLS ne liste pas ses pistes, son image est donc laissée au fournisseur ou au nom). Le son est la piste par défaut du
   flux, sinon celle qui a le plus de canaux, jamais le choix du moment de l'utilisateur ; un flux déjà lu n'est relu
   que si son image a grandi. Gardé sur l'appareil pour les 2 000 derniers films lus, par la playlist d'où le film est
   lu et par flux (`MeasuredSpecs`, `measured-specs.json`), lu hors du fil principal : sur Apple derrière
   l'ouverture d'une playlist, pour qu'une carte de « Continuer à regarder » dise la même image que la page du film ; sur
   Android la première fois que la page d'un film ou le lecteur en a besoin. Une image mesurée SDR n'est pas une image HDR, quoi que dise son nom ; une mesure
   n'enlève jamais l'Atmos du fournisseur (AVFoundation n'en nomme aucun, Media3 aucun en TrueHD ni dans l'E-AC-3
   d'un MKV). L'E-AC-3 JOC de Media3, ou le `ec+3` d'une playlist HLS, est de l'Atmos ; son DTS Express est du DTS-HD
   et son DTS UHD (profil 2) du DTS:X, comme les profils « DTS:X » de ffprobe.
2. **Les détails du fournisseur** (`info.video`, `info.audio` et `info.bitrate` de `get_vod_info`, ce qu'a lu le ffprobe
   du panneau), gardés avec les détails. Un champ absent, vide, nul ou inconnu reste inconnu. Seuls les champs qui le
   disent sont lus, jamais un texte libre comme le titre d'un flux : le Dolby Vision d'après `codec_tag_string`, le
   `profile` de la vidéo ou un enregistrement de configuration dans `side_data_list`, le HDR10+ seulement d'après des
   métadonnées SMPTE ST 2094 à cet endroit, le HDR10 et le HLG d'après `color_transfer` (jamais d'après un seul profil
   10 bits), l'Atmos d'après le `profile` du son, sa disposition d'après `channel_layout` (« 5.1(side) » est du 5.1,
   « 4.1 » et « 3.0 » restent tels quels ; le nombre de canaux seulement sans elle). La page du film demande déjà les
   détails de sa propre version ; une fois ouverte et au repos un moment, elle demande ceux de ses autres versions :
   six au plus à chaque ouverture, à 400 ms d'intervalle, annulés quand elle se ferme, arrêtés au premier refus (cette
   version n'est plus demandée avant le redémarrage de l'app), et jamais tant que le lecteur est par-dessus (la page
   reprend à son retour). Ils sont gardés à part des pages ouvertes par l'utilisateur (`DetailsArchive.versions`, 300
   au plus), pour ne jamais les en chasser. La navigation (rangées, en-têtes, recherche) n'en demande aucun.
3. **Les étiquettes du nom** (« 4K », « DV », « HEVC »), comme avant. Une exception : un nom qui dit Dolby Vision
   l'emporte sur la plage dynamique donnée par le fournisseur, car le ffprobe d'un panneau peut ne lire que la couche de
   base HDR10 ; seule la mesure du lecteur l'emporte sur le nom. « Continuer à regarder », les pastilles et la page suivent
   toutes cette même règle (`StreamSpecs.labelled`).

- **Classes de définition** : 4K, 1080p, 720p ou SD, d'après la hauteur ou la largeur, la première qui atteint une
  classe : un film en scope (1920×802) est en 1080p, 3840×1600 en 4K, un 1440×1080 anamorphosé en 1080p.
- **La ligne d'informations**, après le format (« MKV »), pour la version qui serait lue : sa classe, sa plage (HDR10,
  HDR10+, HLG, Dolby Vision), son codec vidéo (H.264, HEVC, AV1) et son son (« 5.1 AAC », « 2.0 AC-3 », « Atmos »). Les
  lecteurs d'écran les disent en une phrase dans la langue de l'utilisateur (« 4K, Dolby Vision, HEVC, Son surround
  5.1, AAC »).
- **Les pastilles** disent la classe, la plage et le son d'une version là où on les connaît (« 1080p · 5.1 », « 4K
  Dolby Vision · Atmos »), les étiquettes de son nom ailleurs ; « Standard » seulement pour une version dont on ne sait
  rien. Deux versions que les règles ci-dessus réunissent en une pastille restent séparées quand leurs caractéristiques
  connues diffèrent ; celle dont on ne sait rien reste avec la première. Des pastilles qui se liraient pareil sont
  départagées par leur codec vidéo, puis le codec de leur son, puis comme avant. Sans caractéristiques, les pastilles
  sont celles d'avant (`fixtures/film-versions/labels.json`). Chaque pastille est connue par l'identifiant de sa
  première version : une pastille qui se divise à l'arrivée des caractéristiques n'en déplace aucune autre, et le focus
  reste sur la version où était la télécommande.
- **Les données du titre** listent les caractéristiques de chaque version et leur source (mesurées par le lecteur,
  selon le fournisseur, d'après le nom), et, pour savoir pourquoi une version n'a pas de caractéristiques ou n'est pas
  lue en premier :
  - ce que tenaient les détails de son fournisseur : non demandées, aucune pour cette playlist (M3U), échec (un statut
    HTTP ou « timeout », « DNS », « TLS », « JSON »), gardées par une version précédente (redemandées), demandées sans
    bloc technique, vidéo + audio, vidéo seule, audio seul ; si elles sont gardées sur l'appareil ; les noms des champs
    de `info` (les noms seuls, simples, triés, 40 au plus, jamais une valeur : une valeur peut contenir une adresse) ;
  - son profil Dolby Vision (« P8.1 », « P5 », inconnu) et ce qu'elle demande à l'écran sans l'obtenir (« Dolby Vision
    non pris en charge par cet écran : profil inconnu, pas lu en premier », « HDR non pris en charge par cet écran »,
    « 4K au-delà du plus grand mode de cet écran ») ;
  - pour l'écran, après les versions : le mode du moment et le plus grand mode (Android), HDR10, HDR10+, HLG et Dolby
    Vision oui ou non, les décodeurs Dolby Vision et HEVC Main 10, ce que prend la sortie son (Android : ses canaux
    (le plus grand des agencements de haut-parleurs de Media3, ou ce que dit la prise HDMI sur une sortie HDMI, jamais
    les 10 par défaut de Media3) et les encodages qu'elle transmet tels quels à la TV ou à l'ampli, d'après `AudioCapabilities` de Media3, relu
    chaque fois que le panneau est recalculé ; iPhone et iPad : ses canaux et l'audio spatial), s'il est 4K et pourquoi (ses modes, sa taille
    d'affichage, un écran HDR avec un décodeur 4K) avec la taille d'affichage que lit Media3 (Android), ce pour quoi les
    versions sont choisies (« 4K · HDR »), et la version et le build de l'app, pour qu'une photo dise de quel build il
    s'agit.

  Le panneau ne dépasse jamais le bas de l'écran : quand il ne tient pas, il défile, sur une TV avec Haut et Bas de la
  télécommande tant que les commandes sont masquées (en haut Haut, en bas Bas, font ce qu'ils font sans lui), sur un
  iPhone, un iPad ou un Mac d'un glissement ou à la molette.

  Un film seul a aussi sa ligne. Dans le lecteur, le panneau est recalculé quand arrivent la mesure du lecteur, les
  détails d'une version ou un échec.
- Les détails gardés par une version de l'app qui ne notait pas ce que tenait la réponse du fournisseur (avant la
  lecture des caractéristiques) sont montrés, et redemandés comme s'ils étaient anciens : ceux de la page à son
  ouverture, ceux des autres versions quand elle est au repos.
- Une mesure de même taille d'un flux déjà mesuré ajoute ce que la première ne savait pas (son profil Dolby Vision) ;
  une plus petite ou un autre son ne change rien. Un film lu par VLC (un MKV sur Mac, un flux refusé par AVPlayer) est
  mesuré aussi, la taille de son image seulement.

- Le lecteur lit aussi les langues des sons et des sous-titres d'un film (sans les sous-titres forcés), pour la version
  montrée d'abord seulement : aucune pastille ne les dit. Une piste sans langue laisse le mot du nom ; VLC et un MKV
  remultiplexé n'en disent aucune.

## Limites connues

Elles gardent séparées deux versions d'un même film ou d'une même série (une affiche de plus, jamais un titre caché) :

- Une série listée sans année à côté de deux séries de son titre avec une année (un remake) reste une affiche à part :
  on ne peut pas dire laquelle elle est.

- Une étiquette écrite avec une seule majuscule (« Sandstorm French », « Sandstorm Dual ») reste un mot du titre :
  « French », « English », « Dubbed », « Subbed » et « Dual » ne sont des étiquettes qu'en capitales, pour que « French
  Kiss » et « Johnny English » gardent leur nom.
- Une année du fournisseur différente d'un an entre deux versions (les dates de sortie varient selon les pays) fait deux
  films sous un même identifiant.
- Sans les deux années, une version dont le nom ajoute des mots à celui du film (« Le Transport : Héritage ») reste à
  part (`prefixWithoutYears`).
- Une année à la fin d'un nom (« Dune 2021 ») est prise pour l'année du flux quand c'est la sienne, ou quand il n'en a
  pas et que le nombre est une année jusqu'à l'an prochain ; « Blade Runner 2049 » garde son nombre.

## Coût

Les groupes sont construits une fois par catalogue, hors du fil principal, en un passage sur les films (tables de
hachage, sans comparer chaque paire), et gardés sous forme de tableaux d'indices dans le catalogue : 100 000 films sont
regroupés dans le tas de 64 Mo du test de mémoire du cœur Kotlin.
