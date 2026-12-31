# Home's carousel

The choice of the day for Home's carousel (docs/ANDROID.md), read by both cores: Android's `CarouselRotationTest` and
Apple's `CarouselRotationTests`. Every title is made up; days are counted from 1970-01-01.

- `cases`: candidates, what the carousel showed the profile before (`memory`: `last`, the last day a title was seen, on
  how many `days`, what was `released` then, the last day it was `listed` in the carousel and at which `place`; 0:
  never), what was already chosen that day (`planned`), the title on screen (`lead`), and the carousel both cores must
  give (`expected`). The order of the candidates does not matter.
- `days`: the day the carousel goes by (`expected`) when the device's clock says `today`, the catalogue was downloaded on
  `fetched` and the last carousel was of `known`.
- `month`: thirty days opened in a row, about sixty titles in their window each day (`releases`: a film's release, a
  series' episodes), and each day's carousel, for a viewer who sees all of its titles (`expected`) and for one who sees
  the first only (`glanced`).

A change of the rule or of a constant changes both cores and these values together.
