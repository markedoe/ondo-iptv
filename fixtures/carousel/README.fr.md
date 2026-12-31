# Le carrousel de l'Accueil

Le choix du jour du carrousel de l'Accueil (docs/ANDROID.fr.md), lu par les deux cœurs : `CarouselRotationTest`
d'Android et `CarouselRotationTests` d'Apple. Tous les titres sont inventés ; les jours se comptent depuis le 1970-01-01.

- `cases` : des candidats, ce que le profil a vu avant (`memory` : le dernier jour, sur combien de jours, la sortie
  d'alors), ce qui était déjà choisi ce jour-là (`planned`), le titre à l'écran (`lead`), et le carrousel que les deux
  cœurs doivent donner (`expected`). L'ordre des candidats ne compte pas.
- `month` : trente jours ouverts de suite, une soixantaine de titres dans leur fenêtre chaque jour (`releases` : la
  sortie d'un film, les épisodes d'une série), chaque titre du carrousel vu, et le carrousel de chaque jour.

Un changement de la règle ou d'une constante change les deux cœurs et ces valeurs ensemble.
