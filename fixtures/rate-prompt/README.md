# Rate prompt

*[Version française](README.fr.md)*

When the apps may ask the system to show its rating prompt (docs/RATING.md), read by both cores: Android's
`RatePromptTest` and Apple's `RatePromptTests`. Times are seconds since 1970.

`cases.json` holds:

- `thresholds`: the titles watched to the end, the days since the first one and the days between two asks;
- `asks`: what is kept on the device (`state`), the moment (a title just finished, the profile, whether something
  still plays, the playlist, an error, a television, the app's version) and whether the prompt is asked for;
- `finished`: what is kept, a title watched to the end (its progress key), and what is kept then: each title counted
  once, until the fifth (`countedKeys`, emptied then);
- `asked`: what is kept, an ask for a version, and what is kept then.

A rule changed in one core is changed in the other, with a case here.
