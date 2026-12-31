# Le carrousel de l'Accueil

Le choix du jour du carrousel de l'Accueil (docs/ANDROID.fr.md), lu par les deux cœurs : `CarouselRotationTest`
d'Android et `CarouselRotationTests` d'Apple. Tous les titres sont inventés ; les jours se comptent depuis le 1970-01-01.

- `cases` : des candidats, ce que le carrousel a montré au profil avant (`memory` : `last`, le dernier jour où un titre
  a été vu, sur combien de `days`, ce qui était sorti alors (`released`), le dernier jour où il était dans le carrousel
  (`listed`) et à quelle `place` ; 0 : jamais), ce qui était déjà choisi ce jour-là (`planned`), le titre à l'écran
  (`lead`), et le carrousel que les deux cœurs doivent donner (`expected`). L'ordre des candidats ne compte pas.
- `days` : le jour que suit le carrousel (`expected`) quand l'horloge de l'appareil dit `today`, que le catalogue a été
  téléchargé le jour `fetched` et que le dernier carrousel était du jour `known`.
- `month` : trente jours ouverts de suite, une soixantaine de titres dans leur fenêtre chaque jour (`releases` : la
  sortie d'un film, les épisodes d'une série), et le carrousel de chaque jour, pour qui voit tous ses titres
  (`expected`) et pour qui ne voit que le premier (`glanced`).

Un changement de la règle ou d'une constante change les deux cœurs et ces valeurs ensemble.
