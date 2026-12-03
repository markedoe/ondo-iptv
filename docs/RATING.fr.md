# Noter Ondo (App Store et Google Play)

[English](RATING.md) · **Français**

Ondo demande une note comme les deux stores le recommandent : rarement, à une pause naturelle, et seulement par la
demande du système. Aucune question à lui (« Vous aimez Ondo ? »), aucune récompense, aucune fenêtre à nous : la règle
5.6.1 d'Apple refuse les demandes de note maison et Google Play interdit de poser une question avant sa carte.

## Quand la demande peut s'afficher

Les apps demandent au système (`requestReview` de SwiftUI sur iPhone, iPad et Mac ; l'API In-App Review de Google Play
sur les téléphones et tablettes Android) seulement quand tout ceci est vrai ; le système décide ensuite d'afficher ou
non sa demande (Apple : trois fois au plus en 365 jours ; Google Play : son propre quota).

- Le spectateur est revenu sur une page, depuis deux secondes, après un film ou un épisode regardé jusqu'au bout :
  jamais au lancement, jamais pendant la lecture (image dans l'image et multivision comprises), jamais pendant
  l'accueil.
- Le spectateur est engagé : au moins **5 titres** regardés jusqu'au bout, le premier il y a au moins **7 jours**, et
  la playlist utilisée se charge.
- Jamais dans un profil **Enfants** (ses titres ne sont pas comptés non plus), jamais après une erreur de lecture
  (une erreur est oubliée dès qu'un autre flux démarre).
- Seulement tant qu'Ondo reste au premier plan : un titre terminé avant qu'Ondo passe en arrière-plan n'est plus un
  moment pour demander.
- Au plus **une fois par version** de l'app, et au moins **120 jours** entre deux demandes.
- Jamais sur un **téléviseur**. L'In-App Review de Google ne fonctionne que sur les téléviseurs Google TV, pas sur
  tous les Android TV, et une carte devant la télécommande ne vaut pas le risque.

Les règles sont une petite classe pure dans chaque cœur, `RatePrompt` (Kotlin et Swift), avec les mêmes cas pour les
deux dans `fixtures/rate-prompt`. Un titre est compté quand il se termine (`HistoryEntry.isFinished`, la règle qui le
marque vu), et une seule fois : revenu en arrière après sa fin ou revu, il n'est pas compté deux fois (sa clé de
progression est gardée jusqu'au cinquième titre, après quoi plus rien n'est compté). « Marquer comme vu » ne compte
pas.

## Ce qui est gardé

Le premier titre regardé jusqu'au bout, leur nombre (et, jusqu'au cinquième, leurs clés de progression), la dernière
demande et la version demandée : sur cet appareil seulement (Apple : le document `rate-prompt` du dossier de l'app,
exclu des sauvegardes de l'appareil ; Android : le fichier de préférences `rate_prompt`, l'app n'ayant pas de
sauvegarde), jamais synchronisés. Rien n'est lu au lancement : seulement une fois un titre regardé jusqu'au bout, puis
gardé en mémoire ; le fichier est lu et écrit hors du fil principal.

## Noter Ondo dans les Réglages

Réglages → À propos → **Noter Ondo** est là pour le spectateur qui veut noter Ondo, quand il le choisit, séparé des
pourboires. La ligne n'appelle jamais la demande du système ni la carte de Google, qui peuvent ne rien afficher depuis
un bouton.

- iPhone, iPad et Mac, toutes les éditions : la page « Écrire un avis » de l'App Store,
  `https://apps.apple.com/app/id6822389653?action=write-review` (l'identifiant App Store public est
  `AppStoreListing.appID`).
- Android : la page d'Ondo dans le Play Store (dans un navigateur quand l'appareil n'a pas de Play Store). Sur un
  téléviseur, la ligne n'apparaît que si une app ouvre cette page.

`check_app_store.py` échoue si une app demande une note depuis un bouton, sans les règles d'abord, avec
`SKStoreReviewController`, avec une question à elle, ou dans certaines éditions seulement ; et si Noter Ondo n'est pas
dans toutes les éditions ou si son adresse n'est pas la page « Écrire un avis » d'un identifiant App Store numérique.
