# Intégration continue

*[English version](CI.md)*

Comment les workflows GitHub Actions sont organisés, ce qui décide des jobs lancés, ce qu'ils coûtent et ce qui reste à
faire. La publication est décrite dans [RELEASE.fr.md](RELEASE.fr.md) (Apple) et
[RELEASE-ANDROID.fr.md](RELEASE-ANDROID.fr.md) (Google Play).

## Contrôles courts à chaque push, tests longs la nuit

*CI* et *Android* ont chacun des **jobs courts**, qui tournent dans chaque run, et des **jobs longs**, qui ne tournent
que la nuit et à la main :

| | Courts : chaque push sur `main` et pull request (et tout autre run) | Longs : la nuit sur `main`, et à la main |
|---|---|---|
| *CI* | *Lint + IPTVCore tests (Linux)* : SwiftLint, les contrôles de configuration et leurs tests, les tests du cœur Swift sur Linux (environ 2 min) | *Build iOS + macOS (Debug, App Store edition)* et *App tests — unit + UI (iPhone simulator)*, tous deux sur macOS (environ 20 min de durée réelle, 38 minutes de jobs) |
| *Android* | *Core (Kotlin) tests* (environ 2 min, quelques secondes quand le cœur n'a pas changé : cache de build), *App — lint, debug APK, release bundle* (lint, l'APK debug et le bundle release réduit par R8 : environ 6 min), *Google Play listing limits* | *App — unit, Compose and screenshot tests* : les tests unitaires et Compose de l'app avec Robolectric et les captures Roborazzi comparées aux références, réparties sur deux machines (plus bas ; environ 9 min chacune, 14 sur une seule) ; *App — release APK launched on an Android TV emulator* : l'APK release sur le runtime d'Android lui-même, ce que les tests JVM ne sont pas (une playlist de films en plusieurs versions ajoutée à la télécommande, chaque onglet, un démarrage à froid depuis le catalogue enregistré) |

(Durées : les mesures plus bas, 4 novembre 2026.) *TV release check* (le build release sur un émulateur Android TV,
avec ses catalogues plus grands et plus de parcours) reste un run à la main, hors de la nuit.

- **Les builds des testeurs partent après les jobs courts.** Un push sur `main` ne lance que les jobs courts ; une fois
  ce run vert, *Deliver* envoie le push sur TestFlight (testeurs internes et externes) et en test interne puis fermé
  sur Google Play, une fois par push. Les jobs longs ne le retiennent pas. Le test interne de Google Play reçoit ensuite un second build
  de la même app, avec le diagnostic en direct, qui ne va nulle part ailleurs : *Release Android* le lance, environ
  6 minutes de plus sous Linux par livraison Android ([DIAGNOSTICS.fr.md](DIAGNOSTICS.fr.md#ladresse-du-relais)).
- **La nuit** (`schedule`, 01:47 UTC : 02:47 à Paris en hiver) lance les jobs longs sur le dernier commit de `main`, sauf
  si ce commit précis a déjà réussi le même workflow avec ses jobs longs (une nuit précédente ou un run à la main) : *What to run* les saute alors en quelques secondes. Une nuit en échec ne compte pas : la nuit
  suivante relance. La nuit publie les branches `ci-screenshots` et `android-screenshots` (un run à la main sur `main`
  aussi).
- **À la main** (*Run workflow*, ou `gh workflow run ci.yml --ref <branche ou tag>`) : le run complet, jobs courts et
  longs (sur une branche de travail, à travers le filtre de chemins ci-dessous).
- **La production exige les jobs longs sur son commit.** Une soumission à App Review (un tag `v*`, *Release* cible
  `release` avec `submit`, cible `submit`) et la production Google Play (*Release Android* piste `production`) refusent
  de continuer si aucun run du workflow de la plateforme n'a réussi **sur ce commit précis** avec ses jobs longs : celui
  de la nuit, ou un run à la main (`ci_scope.py production`). Sinon le run s'arrête aussitôt avec une erreur qui dit
  d'attendre la nuit ou de lancer le workflow à la main sur le commit, puis de relancer la release. Quand les runs ne
  peuvent pas être lus, il refuse aussi. Pour un tag poussé dans la journée : `gh workflow run ci.yml --ref v1.2.0` (et
  `android.yml` pour la production), puis *Re-run all jobs* sur la release du tag une fois le run vert. La cible
  `submit`, qui soumet des builds déjà envoyés par leur numéro, ne part que d'un tag de version, avec les numéros de
  build du lancement de release de ce tag (App Store Connect ne dit pas de quel commit vient un build). **Seules les
  références créées après ce changement portent ces verrous** : un lancement à la main utilise le fichier de workflow de
  la référence d'où il part, donc un tag ou une branche plus ancien n'en a pas ; ne soumettez et ne publiez en
  production que depuis un tag créé après ce changement.
- Les deux sortes de runs ne s'annulent jamais : le run d'un push et un run de nuit ou à la main sont dans des groupes
  de concurrence différents (`…-short`, `…-long`), et *Deliver* garde une file par source et par événement.

## La règle : dans le doute, tout lancer

Un job n'est sauté que lorsqu'il est certain qu'il ne testerait rien de nouveau. Le moindre doute le lance : un chemin
inconnu, une recherche qui échoue, une branche sans différence avec `main`, pas de `main` à comparer. Le contrôle des
fuites et les contrôles de neutralité et de l'édition App Store (`security.yml`) tournent sur chaque push sur `main` et
chaque pull request. Le job Linux de la CI (`core-linux` : SwiftLint, `check_app_store.py` et les autres contrôles de
configuration, les tests du cœur Swift) tourne dans chaque run *CI*, jamais sauté par *What to run* ; mais un push ou
une pull request que le filtre de chemins de *CI* écarte ne lance aucun run *CI*, donc pas `core-linux` (`security.yml`
lance quand même `check_app_store.py`).

Limites connues de `check_app_store.py` (il lit le code avec des motifs, pas comme le compilateur), donc les règles
d'App Review demandent encore une relecture :
- Hors des types qui portent des interrupteurs (`FeatureFlags`, `…FeatureFlags`, `…Switches`, `…Toggles`,
  `…Experiments`), une valeur toujours fausse n'est un drapeau dormant que pour un `static let`, un `static var` ou un
  `let` de premier niveau nommé comme un interrupteur (`enable…`, `…Enabled`, `isEnabled`, `show…`, `allow…`, `use…`,
  `feature…`, `…Feature`, `…Flag`). Un `let` d'instance, un `override`, une fonction, la valeur par défaut d'une
  extension de protocole ou un autre nom ne sont pas lus.
- Le code mort écrit sur place n'est pas vu : `if false { … }`, `guard true else`, `#if false`, une condition sur une
  constante d'un autre fichier.
- Un interrupteur lu à l'exécution n'est trouvé que dans ces types, et un argument de lancement seulement par
  `ProcessInfo` (y compris un nom qui lui est lié) ou `CommandLine`.

## Workflows

| Workflow | Quand | Jobs (machine) | Ce qu'il vérifie ou fait |
|---|---|---|---|
| *CI* (`ci.yml`) | push sur `main` et pull requests à travers son filtre de chemins (jobs courts) ; chaque nuit sur `main` et à la main (jobs longs aussi) | *What to run* (Linux), *Lint + IPTVCore tests* (Linux), *Build iOS + macOS (Debug, App Store edition)* (macOS, long), *App tests — unit + UI* (macOS, long), *Publish screenshots* (Linux, la nuit et les runs à la main sur `main`) | SwiftLint, contrôles de configuration, tests du cœur Swift sur Linux et (long) macOS, build debug macOS et son lancement, builds Release de l'édition App Store (iOS et macOS) et, sauf la nuit, de l'édition TestFlight (iOS), tests unitaires et UI de l'app sur un simulateur iPhone |
| *Android* (`android.yml`) | push sur `main` et pull requests à travers son filtre de chemins (jobs courts) ; chaque nuit sur `main` et à la main, *record_screenshots* (job long aussi) | *What to run*, *Core (Kotlin) tests*, *App — lint, debug APK, release bundle*, *Google Play listing limits*, *App — unit, Compose and screenshot tests* (long), *App — release APK launched on an Android TV emulator* (long), jobs de publication (tous Linux) | tests du cœur Kotlin, lint, APK debug et bundle release, longueurs de la fiche ; (long) tests Robolectric et Compose, captures Roborazzi comparées aux références, l'APK release lancé sur un émulateur TV |
| *Security* (`security.yml`) | chaque push sur `main`, chaque pull request, à la main | deux jobs Linux | garde anti-fuite et gitleaks sur chaque commit de chaque branche ; contrôles de neutralité, de l'édition App Store et de la playlist de review |
| *Deliver* (`deliver.yml`) | après un run *CI* ou *Android* vert d'un push sur `main` (jobs courts) | Linux | lance *Release* (TestFlight : l'édition TestFlight pour les testeurs internes, l'édition App Store pour les testeurs externes) ou *Release Android* (test interne) quand ce que l'app embarque a changé |
| *Ship* (`ship.yml`) | chaque jour à 13 h 17 et 19 h 17 UTC, après la nuit ; à la main (simulation par défaut) | Linux, sa propre file | quand les conditions sont réunies (plus bas), pose le tag de la version suivante sur le commit testé la nuit et lance *Release* et *Release Android* depuis ce tag, comme le push d'un tag |
| *Release* (`release.yml`) | tag `v*` ; à la main | *Long tests passed on this commit* (Linux : une soumission à App Review exige les jobs longs de *CI* réussis sur le commit), *App Store screenshots* (appelé, macOS), *TestFlight / App Store Connect* (macOS), *TestFlight edition again* (Linux), *External testers* (Linux : lance *TestFlight external*) | voir RELEASE.fr.md |
| *TestFlight external* (`testflight-external.yml`) | lancé par *Release* seulement, sur `main` | Linux, sa propre file | attend le traitement d'App Store Connect et envoie les builds de l'édition App Store aux testeurs externes par la Beta App Review |
| *TestFlight status* (`testflight-status.yml`) | à la main | Linux | lecture seule : groupes TestFlight, nombre de testeurs et builds iOS sur les Mac à puce Apple (actifs ou non), présence d'une version macOS sur le Mac App Store, Informations de test par langue, contact de la Beta App Review (rempli ou non), derniers builds avec leur édition, leurs états et leur « À tester » |
| *App Store screenshots* (`appstore-screenshots.yml`) | appelé par *Release* ; à la main | un job macOS par appareil (iPhone, iPad, Mac), *Publish* (Linux) | prend les captures de la fiche en anglais et en français et les publie sur la branche `appstore-screenshots` ; le job iPhone prend aussi la capture des pourboires pour la review (artefact `iap-review-screenshot`, hors de la branche) |
| *Release Android*, *Promote Android*, *Play catch-up*, *Google Play status* | tag, *Deliver*, toutes les heures ou à la main | Linux | voir RELEASE-ANDROID.fr.md |
| *Website* (`pages.yml`) | push sur `main` touchant `site/` ; chaque semaine ; à la main | Linux | GitHub Pages |
| *Runner not given* (`rerun-unacquired.yml`) | après un run de *CI*, *Android* ou *Release* (pas celui d'une pull request) | Linux | relance une fois un run rouge de *CI* ou *Android* quand GitHub n'a donné de machine à aucun de ses jobs rouges, et veille à ce que le dernier commit de `main` ait son édition TestFlight (plus bas) |
| *Playback lab*, *TV release check*, *Mutation testing*, *Awards data*, *App Store header and search results*, *Support pages* | leurs chemins, leurs horaires ou à la main | Linux | voir l'en-tête de chaque workflow |

Chaque job macOS utilise le même Xcode (`DEVELOPER_DIR`, à relever dans chaque job macOS et dans RELEASE.fr.md à la fois).

## Quels jobs tournent

### Filtres de chemins

*CI* et *Android* filtrent les push et les pull requests avec une liste ordonnée de motifs, dans la syntaxe de GitHub :
`**` désigne n'importe quel chemin, `*` n'importe quel nom dans un dossier, `!` exclut, et le dernier motif qui
correspond l'emporte. Les listes se trouvent dans `.github/scripts/ci_scope.py` (`PATHS`) et sont recopiées à
l'identique dans les workflows ; `test_ci_scope.py` échoue si elles diffèrent.

- *CI* saute : `android/**`, `fastlane/metadata-android/**`, `site/**`, `docs/**` et les fichiers Markdown à la racine
  du dépôt.
- *Android* saute : `App/**`, `AppTests/**`, `UITests/**`, `MacUITests/**`, `Packages/**`, `project.yml`,
  `fastlane/metadata/**`, `site/**`, `docs/**` et les fichiers Markdown à la racine du dépôt.
- Tout le reste lance les deux. Les changements de workflows ou de scripts ne sont pas sautés. GitHub documente `**`
  comme correspondant à n'importe quel caractère, `/` compris, sans rien dire des noms qui commencent par un point : les
  deux listes incluent donc aussi `.*` et `.*/**` explicitement (`.github/`, `.claude/`, `.githooks/`, `.swiftlint.yml`).

**Chemins partagés : ils lancent toujours les deux plateformes.** Aucune liste ne doit les exclure :

- `fixtures/**` (`sync`, `film-versions`, `showcase`) : lus par les tests des deux cœurs et les captures des deux apps ;
- `docs/SYNC*` et `docs/PROFILES*` : les spécifications que suivent les deux cœurs ;
- `.github/**` (workflows et scripts), `.claude/**` ;
- `fastlane/Fastfile`, `fastlane/Appfile`, `fastlane/creative/**`, `Gemfile`, `Gemfile.lock` ;
- `funding/**`, `tools/**`, `LICENSE`, et tout dossier que les listes ci-dessus ne nomment pas.

**Quand apparaît un nouveau dossier lu par les deux apps, vérifiez qu'aucune liste ne l'exclut** et ajoutez un chemin
de ce dossier à `test_shared_folders_always_run_both` dans `test_ci_scope.py`.

### Un run lancé à la main sur une branche de travail

GitHub n'applique aucun filtre de chemins à un run lancé à la main (`gh workflow run ci.yml --ref <branche>`). Le
premier job, *What to run*, applique la même liste à chaque fichier que la branche a changé depuis sa base commune avec
`main` (`git diff --no-renames` : un fichier sorti de `App/` compte aussi) ; les fusions de `main` dans la branche ne
comptent pas. Quand aucun fichier changé n'est dans la liste, les jobs longs (macOS pour *CI*, les tests de l'app pour
*Android*) sont sautés. Un run qui enregistre les captures de référence Android tourne toujours.

### La nuit, quand `main` a déjà réussi

*What to run* cherche un run réussi du même workflow (une nuit ou un run à la main, ou un push, dont les jobs longs sont
toujours sautés et qui ne compte donc jamais ; jamais une pull request, qui teste un commit de fusion) sur le même
commit (pas un autre commit au même arbre : la production exige un succès sur son commit exact), dont tous les jobs
longs ont tourné et réussi et, pour *Android*, qui n'a pas
enregistré les captures de référence. S'il en existe un, `main` n'a pas changé et les jobs longs sont sautés ; sinon,
ou si les runs ne peuvent pas être lus, ils tournent. (Un push sur `main` déjà testé sur sa branche sautait ainsi ses
jobs lourds : un push ne les lance plus du tout.)

### Ce que veut dire un job sauté

Un job sauté par son `if:` apparaît *skipped* ; GitHub le compte comme réussi pour les contrôles requis et le run se
termine en *success*, donc *Deliver* démarre quand même après le run d'un push, dont les jobs longs sont sautés : c'est
la règle (les builds des testeurs attendent les jobs courts). Un run de nuit ou à la main n'atteint jamais *Deliver*
(qui ne réagit qu'aux push sur `main`). Un job long sauté ne prouve jamais un commit : *Release* ne saute ses tests du
cœur pour un build TestFlight que si un run de *CI* sur ce commit ou cet arbre a fait tourner et réussir ses jobs macOS
(`ci_scope.py passed ci`), ce que le run d'un push n'a jamais, donc le build TestFlight d'un push les lance sur sa
machine macOS ; et les verrous de production (`ci_scope.py production`) ne comptent qu'un run dont les jobs longs ont
réussi sur ce commit précis. Si *What to run* échoue lui-même, les jobs longs sont sautés et le run est rouge, jamais
vert.

### Simulation

Le seul changement d'une branche de travail, et ce que lance un run à la main (`test_ci_scope.py` rejoue ces cas) :

| Changement | Jobs macOS de *CI* | Tests de l'app d'*Android* (job long) |
|---|---|---|
| `android/…` seulement | sautés | lancés |
| `App/…` ou `Packages/…` seulement | lancés | sautés |
| `fixtures/…` seulement | lancés | lancés |
| `docs/RELEASE.md` seulement | sautés | sautés |
| `.github/workflows/…` seulement | lancés | lancés |
| `docs/SYNC.md` seulement | lancés | lancés |

## Les tests de l'app Android en deux parties

*App — unit, Compose and screenshot tests* est un job qui attend ses parties et ne réussit que si toutes ont réussi (une
partie en échec, annulée ou sautée le fait échouer) : c'est le nom que lisent `ci_scope.py` (`HEAVY_JOBS`), Ship et les
garde-fous de production, qui demandent donc ce qu'ils demandaient avant. Ses parties, côte à côte sur deux machines,
lancent la même commande Gradle avec `-Pondo.testPart` : `listed` lance les classes de `android/app/test-parts.txt` (les
plus longues : `TelevisionCatalogueTest` seule prenait un tiers du temps des tests) puis la mesure du démarrage à froid,
`rest` toutes les autres classes (`app/build.gradle.kts`). Une classe est dans une seule partie, une nouvelle dans
`rest` ; `test_test_parts.py` vérifie que chaque classe listée existe. Enregistrer les captures de référence à la main
lance tout dans une seule partie (`all`), pour que les références viennent d'une seule machine. Chaque partie a ses
propres artefacts (`app-test-reports-<partie>`, `android-screenshot-diffs-<partie>`, `android-screenshots-<partie>`) ;
la nuit publie ensemble les captures des parties.

## Tests instables et infrastructure

Un test qui échoue une fois et réussit sur le même commit est un bug, dans le test ou dans l'app : il est corrigé là où
il y a course, jamais sauté, relancé ni mis en quarantaine. Seule l'infrastructure hors des tests est réessayée :

- **L'émulateur Android TV** (`tv_emulator.sh`, le lancement TV d'*Android*, *TV release check*, *TV audio switch*) : il
  démarre dans une étape à lui, en arrière-plan pendant la compilation de l'APK release ; un démarrage raté (l'émulateur
  *offline*, `emulator-5554` perdu, environ un run de *TV release check* sur quatre) est réessayé depuis un appareil
  effacé, trois fois au plus, et le téléchargement de l'image système aussi. Ce qui tourne sur l'émulateur tourne une
  fois. L'image système et l'AVD sont faits avant le démarrage en arrière-plan (`ANDROID_AVD_HOME=~/.android/avd`,
  comme l'action le réglait) : un AVD absent fait échouer cette étape tout de suite, et l'attente s'arrête dès que le
  démarrage a fini, avec son journal.
- **Un job à qui GitHub n'a jamais donné de machine** (*Runner not given*, `rerun_unacquired.py`) : GitHub annule un job
  macOS pour lequel il n'a pas trouvé de machine au bout d'environ 15 min (« not acquired by Runner ») ; rien n'en a
  tourné. Quand tous les jobs rouges d'un run de *CI* ou *Android* sont de ceux-là, le run est relancé une fois
  (tentative 2) ; un run dont un job a vraiment échoué est laissé tel quel. Les jobs qui suivent un tel job (*Publish
  screenshots* de *CI*, le job qui valide les *App tests* d'*Android*) sont alors sautés, pas en échec faute de ce
  qu'il produit.
- **Une livraison TestFlight** (même workflow, job *TestFlight edition of main delivered*) : après chaque run de *CI*,
  *Android* ou *Release*, quand aucun run de *Release* n'attend ni ne tourne, `rerun_unacquired.py testflight` vérifie
  que le dernier commit de `main` a eu son édition TestFlight. Une livraison dont le job macOS n'a jamais eu de machine
  est relancée une fois ; si la deuxième tentative n'en a pas non plus, une nouvelle livraison part au premier run qui se
  termine après six heures.
  Une livraison retenue parce qu'un autre run attendait est lancée. Celle qui a exécuté une étape puis échoué est
  laissée à un humain. Seule la cible `builds` en édition TestFlight, sur `main`, est lancée ainsi : jamais un run qui
  soumet à App Review (un tag, les cibles `submit` et `release`). Le script lit la nature d'un run dans son titre
  (`run-name` de `release.yml`). Quand Apple a approuvé la version que porte `main` (ou une plus haute), elle refuse tout
  nouveau build de cette version : *Deliver* et ce job ne lancent alors rien et disent de monter la version
  (`ship.py train`, lecture seule). Une seule plateforme approuvée, iOS ou macOS, suffit à retenir les deux jusqu'à ce
  que la version soit montée. Pour arrêter une livraison à la main pour de bon, annulez-la une fois commencée : celle
  qui attend encore dans la file est relancée.

Tests instables trouvés et corrigés (décembre 2026) :

| Test | Cause | Correction |
|---|---|---|
| `XtreamTest.theCatalogueIsAskedForTwoListsAtATime` (cœur Kotlin) | le chevauchement de deux requêtes se mesurait avec un `delay` virtuel alors que les fichiers des listes sont créés sur `Dispatchers.IO` : l'horloge virtuelle dépassait le délai avant que la deuxième requête ait quitté son thread | chaque requête de liste est retenue, sur une vraie horloge, jusqu'à ce qu'une deuxième soit ouverte (ou qu'elle soit la dernière) : exactement deux à la fois, un client en série échoue vite |
| `TelevisionLibraryTest` et les tests Compose TV (*Detected multithreaded access to SnapshotStateObserver*) | les états d'écran du view model (`flowOn(computation).stateIn`) étaient posés depuis un thread de calcul (`stateIn` fusionne avec le `flowOn`) ; la composition d'un test Compose collecte sans changer de thread, elle recomposait donc sur ce thread à côté du principal | l'app ne change pas ; les tests Compose donnent au view model le thread principal pour calculer (`composeTestComputation`), `ScreenStateThreadTest` vérifie chaque état et `test_compose_test_computation.py` chaque test Compose |
| `AppStoreScreenshots.testMultiviewScreenshot` (iPad, en-US) | 30 s pour le multiview, qui s'ouvre une fois la vitrine prête : le premier lancement sur un simulateur neuf prenait plus | attend le multiview (120 s), ses quatre tuiles (`multiviewTile`) et la disparition du spinner de chacune, pas une pause fixe |
| `ColdStartTimingTest` (budgets, novembre) | mesuré à côté des forks Robolectric des tests unitaires | déjà corrigé : `coldStartTest` tourne après toutes les autres tâches de tests (`test_cold_start_alone.py`) ; avec les parties, sur une seule machine |
| `HomeSnapshotTest`, `WatchedEpisodesEverywhereTest` | une étape sautée par un flow conflaté ; le travail d'un test précédent qui finissait après `resetMain` | déjà corrigés (`endAndJoin`, une étape sautée admise) |

Les échecs sur des branches de travail qui venaient de la branche elle-même (un test écrit rouge d'abord, une capture
de référence enregistrée à la main) ne sont pas des instabilités : un run qui *enregistre* les références réussit quelles
que soient les captures, donc une comparaison rouge puis un enregistrement vert sur le même commit n'en est pas une.

## Ship : la version suivante après une nuit au vert

Les tests longs de la nuit sont ce qu'attend la production, donc la nuit décide aussi de ce qui part en review :
*Ship* (`ship.yml`, `.github/scripts/ship.py`, testé par `test_ship.py`) prend le commit sur lequel les derniers
runs planifiés de *CI* et d'*Android* ont tous deux réussi, jamais un `main` plus récent, et le vérifie avec
`ci_scope.py production` comme le fait *Release*. Il publie ce commit en `vX.Y.Z` seulement si la version des apps
(la même dans les deux) y dépasse le dernier tag de version et que ce tag n'existe pas encore, si les notes de
version ont changé dans chaque langue de l'App Store et de Google Play, si quelque chose de ce que les apps
embarquent a changé (les chemins de *Deliver*) et si aucune file de publication n'est occupée. Apple exige en plus
un App Store Connect libre (rien en review, en attente, approuvé non publié ou refusé) ; Google Play part sans cela.
Au moindre doute (une nuit encore en cours, une réponse illisible), rien ne part à ce moment-là ; le second lancement du jour, puis le lendemain, réessaient.
Son horaire laisse quelques heures après 01 h 47, car GitHub lance souvent les runs de la nuit en retard. Un
lancement à la main est une simulation tant que `dry_run` reste coché, et seul `main` publie. Détails et reprise :
[RELEASE.fr.md](RELEASE.fr.md#d-publier), étape 2. Android passe par le test interne avec la fiche et
`KEEP_PLAY_REVIEW`, donc un examen Google Play en cours n'est jamais annulé, et attend tant que le test fermé est
en retard sur le dernier build ordinaire du test interne. Quand une plateforme n'a pas reçu une version déjà taguée, un lancement suivant lance
sa publication sur ce tag (rattrapage, sans nouveau tag) : Apple seulement si aucun *Release* n'a tourné sur le tag,
Google Play quand il ne détient aucun bundle du run du tag, une fois de plus au maximum ; une publication sur le tag
qui n'a échoué que dans l'infrastructure, avant tout envoi (pas de runner, un runner perdu, un téléchargement de
dépendance refusé), est relancée une fois, et tout autre échec fait passer *Ship* au rouge pour un humain jusqu'à ce que la publication
d'un tag plus récent réussisse sur cette plateforme. Un tag dépassé par une version plus récente sur main n'est pas
rattrapé, et des changements embarqués sur main
sous une version déjà taguée donnent un avertissement : monter la version et réécrire les notes. À la
main, `baseline_tag` et `baseline_sha` créent seulement le premier tag de version. *Ship* ne monte jamais la version
et n'écrit jamais les notes :
le propriétaire fait les deux en intégrant le travail.

## Captures App Store

*App Store screenshots* ne tourne plus sur les push : rien ne lit ses captures entre deux releases. *Release* l'appelle
pour les runs qui envoient la fiche (un tag, cibles `release`, `all`, `metadata*`), et l'envoi l'attend. Un job par
appareil compile une fois (`build-for-testing`) et prend l'anglais et le français sur ce build
(`test-without-building`) : trois jobs macOS au lieu de six. Quand une capture iPhone ou iPad échoue, rien n'est
publié ; quand seule la capture Mac échoue, les captures Mac déjà sur la branche sont gardées à côté des nouvelles.

**La fiche doit correspondre au build** (CLAUDE.md) : quand une capture échoue, un tag et les cibles `release` et `all`
s'arrêtent à leur première étape (*App Store screenshots captured*), avant toute compilation, tout envoi et toute
soumission, avec une erreur qui dit de relancer les captures puis la release (*Re-run all jobs*). Seules les cibles
`metadata*`, qui ne soumettent rien, continuent avec les captures déjà sur la branche `appstore-screenshots` (un
avertissement le dit). Lancez-le à la main pour voir les captures avant une release.

Ce qui est perdu : un test de capture cassé à l'exécution se voit à la release plutôt qu'au push (la *CI* compile ce
test à chaque run, sans le lancer) ; la branche ne montre plus l'interface de chaque push (`ci-screenshots` montre celle
de `main` après chaque nuit, à partir des tests UI de l'app).

## Machines macOS

Le compte ne peut faire tourner qu'un nombre limité de jobs macOS à la fois (5 avec l'offre Free de GitHub : vérifiez
l'offre du compte). Un run *CI* avec ses jobs longs prend deux jobs macOS (trois avant ce changement), *App Store
screenshots* trois, *Release* un ; le run *CI* d'un push n'en prend aucun. D'où la règle de travail : **au plus deux
branches lancent *CI* à la main à la fois**, ce qui laisse une machine macOS à *Release* ou aux captures. GitHub démarre un job en quelques secondes tant qu'une machine est libre ; les longues
attentes viennent de cette règle.

## Mesures (4 novembre 2026, avant ce changement)

Les 40 derniers runs de chaque workflow :

| | *CI* | *Android* |
|---|---|---|
| Période couverte | 17 h | 3 h |
| Lancement | 28 à la main, 9 push sur `main`, 3 pull requests | 37 à la main, 3 push sur `main` |
| Annulés | 17 sur 38 terminés (45 %) ; 12 remplacés par un run plus récent de la même branche | 5 |
| Attente d'une machine | médiane 0 min, au plus 21 min | 0 min |
| Run vert, durée réelle | médiane 20 min | médiane 19 min |
| Jobs, médiane | `apple` 5,1 min, `release-build` 14,2, `ui-tests` 18,9, `core-linux` 2,0 | `app` 18,4, `core` 2,1 |
| Étapes les plus lentes | `xcodebuild test` 14 à 20 min, choix et démarrage du simulateur 2 à 6, chaque build Release 4 à 6 | tests Robolectric et Roborazzi 12,0, bundle 2,8, lint 1,9 |
| Minutes de jobs macOS | 1 741, dont 653 (37 %) dans des runs annulés | aucune |

*App Store screenshots* : 30 runs en 21 jours, six jobs macOS (environ 55 minutes de jobs) chacun ; ses propres jobs ont
attendu jusqu'à 50 min une machine, et les runs *CI* attendaient derrière. Sur 8 push sur `main` de l'échantillon, 3
étaient des commits déjà réussis sur leur branche. Les caches Gradle sont trouvés (environ 1,3 Go restaurés par run).

**Pour mesurer à nouveau** (le dépôt est public, l'API n'exige pas de jeton en lecture) :

```bash
repo=markedoe/ondo-iptv
gh api "repos/$repo/actions/workflows/ci.yml/runs?per_page=40" \
  --jq '.workflow_runs[] | [.id, .event, .conclusion, .head_branch, .created_at, .updated_at] | @tsv'
gh api "repos/$repo/actions/runs/<id du run>/jobs" \
  --jq '.jobs[] | [.name, .conclusion, .created_at, .started_at, .completed_at] | @tsv'
```

L'attente d'un job est `started_at − created_at`, sa durée `completed_at − started_at` ; les `steps` de chaque job
donnent la même chose pour ses étapes.

## Mesures (28 décembre 2026) et le changement de décembre

Les 200 derniers runs de *CI*, *Android*, *Release*, *Ship*, *Release Android* et *TV release check* (runs verts avec
leurs jobs longs, médianes) :

| | Avant | Attendu après | Comment |
|---|---|---|---|
| *Android*, une nuit ou un run à la main (durée réelle) | 15,9 min : lancement TV 15,1 (APK release 4,6, émulateur 10,1), tests de l'app 14,1 (tests 10, compilation 2, démarrage à froid 1) | environ 13 min : tests de l'app environ 9,5 par partie, lancement TV environ 13 | deux parties ; l'émulateur démarre pendant la compilation de l'APK |
| *Android*, un push (durée réelle) | 2,3 min : tests du cœur 2,1 (recompilés et relancés à chaque run) | environ 1,2 min quand le cœur n'a pas changé | cache de build pour le cœur compilé seul (`android/core/gradle.properties`) ; ce que ses tests lisent par chemin (`fixtures/`, le `src/main` de l'app) est déclaré en entrées des tests, vérifié par `test_core_test_inputs.py` |
| *CI*, une nuit ou un run à la main (durée réelle) | 26,5 min : tests iPhone 23,4 (choix et démarrage du simulateur 2,5, compilation et tests 19,5), job de build 20,8 | environ 24 min | le simulateur démarre pendant `build-for-testing`, puis `test-without-building` |
| *TV release check* | 41 runs rouges sur 89 ; sur les 40 lus, 23 avaient perdu l'émulateur avant le test | le démarrage réessayé, le test une fois | `tv_emulator.sh` |
| Un job macOS de la nuit sans machine | une nuit rouge, Ship attend un jour | relancé une fois de lui-même | *Runner not given* |

Les minutes Linux augmentent d'environ 5 par nuit *Android* (la deuxième partie ; gratuites pour un dépôt public) ; les
minutes macOS ne changent pas.

## Ce que fait ce changement, et pourquoi

| Changement | Pourquoi | Gain attendu |
|---|---|---|
| *What to run* applique le filtre de chemins aux runs lancés à la main sur une branche | la plupart des runs de branche sont lancés à la main, ce qui ignore `paths` | environ 43 minutes de jobs macOS par run sauté |
| Le filtre d'*Android* est la liste inverse (`fixtures/**`, scripts et workflows le lancent désormais) | un push ne touchant que les fixtures sautait les tests Android qui les lisent | aucun : un trou bouché |
| Un push sur `main` saute ses jobs lourds quand son commit ou son arbre a déjà réussi avec eux | 3 push sur `main` sur 8 étaient testés deux fois | environ 43 minutes de jobs macOS par push concerné |
| *App Store screenshots* au moment de la release, un job par appareil | environ 75 minutes de jobs macOS par jour, et des machines prises à *CI* | l'essentiel ; environ 40 minutes de jobs par release |
| `apple` fusionné dans le job de build | un run *CI* prend deux machines macOS au lieu de trois | environ 2 min de préparation par run ; deux branches tiennent à côté d'une release |
| Jobs longs (jobs macOS de *CI*, tests de l'app d'*Android*) la nuit et à la main seulement ; la production verrouillée sur eux | les builds des testeurs les attendaient environ 20 min à chaque push | environ 38 minutes de jobs macOS par push ; les livraisons partent après environ 6 min |

## Pas encore fait, prêt à reprendre

| Proposition | Gain attendu | Risque | Comment |
|---|---|---|---|
| Lancer un run à la main une fois par lot de commits, ou passer par une pull request | l'essentiel des 37 % de minutes macOS perdues dans des runs annulés | aucun | pousser les commits, lancer *CI* une fois après le dernier ; ou ouvrir une pull request brouillon : filtres de chemins et annulation par branche s'appliquent d'eux-mêmes (ses runs ne comptent pas pour le saut des doublons) |
| Une troisième partie des tests Android, ou plus de forks | une partie : environ 9 → 6 min | la classe la plus longue (environ 5 min) borne une partie ; plus de forks sur quatre cœurs ralentissent les tests mesurés | découper `TelevisionCatalogueTest`, ou lister les classes les plus longues suivantes dans `test-parts.txt` d'après le rapport d'une nuit |
| `cache-encryption-key` de Gradle | 10 à 20 s par run Android (cache de configuration réutilisé) | c'est un secret du dépôt : un job qui le lit ne peut pas tourner sur les machines auto-hébergées (docs/RUNNERS.md sur la branche des runners) | `openssl rand -base64 16` dans un secret, passé à `setup-gradle` comme `cache-encryption-key` |

## Écarté

- **Mettre DerivedData en cache** : le checkout donne une nouvelle date à chaque fichier, donc Xcode recompile quand
  même ; les paquets Swift sont déjà en cache (restaurés en 0,3 à 0,4 min).
- **Ne compiler l'édition App Store que sur `main` et les tags** : c'est le build que voit App Review (CLAUDE.md).
  Depuis que les jobs longs sont passés la nuit, une casse propre à cette édition atteint `main` et se voit dans le run
  *Release* du push (il compile l'édition App Store pour les testeurs externes) et dans le run de la nuit, qui bloque
  alors la soumission.
- **Changer les caches Gradle** : ils sont déjà trouvés ; le cache de build sert ce qui n'a pas changé.
- **Des machines Linux auto-hébergées en priorité** : les minutes Linux sont gratuites pour un dépôt public et Linux
  n'est pas le goulot ; leur gain est un cache Gradle chaud. Quand elles viendront, seuls nos propres lancements les
  utiliseront et aucun secret de publication ne les atteindra.
