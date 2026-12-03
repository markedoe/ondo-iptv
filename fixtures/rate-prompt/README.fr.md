# Demande de note

*[English version](README.md)*

Quand les apps peuvent demander au système d'afficher sa demande de note (docs/RATING.fr.md), lu par les deux cœurs :
`RatePromptTest` sur Android et `RatePromptTests` sur Apple. Les heures sont en secondes depuis 1970.

`cases.json` contient :

- `thresholds` : les titres regardés jusqu'au bout, les jours depuis le premier et les jours entre deux demandes ;
- `asks` : ce qui est gardé sur l'appareil (`state`), le moment (un titre qui vient de finir, le profil, si quelque
  chose joue encore, la playlist, une erreur, un téléviseur, la version de l'app) et si la demande est faite ;
- `finished` : ce qui est gardé, un titre regardé jusqu'au bout (sa clé de progression), et ce qui est gardé ensuite :
  chaque titre compté une fois, jusqu'au cinquième (`countedKeys`, vidé alors) ;
- `asked` : ce qui est gardé, une demande pour une version, et ce qui est gardé ensuite.

Une règle changée dans un cœur l'est dans l'autre, avec un cas ici.
