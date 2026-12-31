# Home's carousel

The choice of the day for Home's carousel (docs/ANDROID.md), read by both cores: Android's `CarouselRotationTest` and
Apple's `CarouselRotationTests`. Every title is made up; days are counted from 1970-01-01.

- `cases`: candidates, what the profile saw before (`memory`: the last day, on how many days, the release then), what
  was already chosen that day (`planned`), the title on screen (`lead`), and the carousel both cores must give
  (`expected`). The order of the candidates does not matter.
- `month`: thirty days opened in a row, about sixty titles in their window each day (`releases`: a film's release, a
  series' episodes), every title of the carousel seen, and each day's carousel.

A change of the rule or of a constant changes both cores and these values together.
