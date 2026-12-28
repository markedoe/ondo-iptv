"""The Android app's tests split over two runners (android.yml, app/build.gradle.kts, app/test-parts.txt).

Each class runs in exactly one part: the listed classes in one, every other class in the other, so a class missing from
the list still runs. A listed class must exist, or its part would run fewer tests than meant.

Run: python3 -m unittest discover -s .github/scripts/tests
"""
import json
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
APP = ROOT / "android" / "app"
WORKFLOW = ROOT / ".github" / "workflows" / "android.yml"


def listed() -> list:
    lines = (APP / "test-parts.txt").read_text(encoding="utf-8").splitlines()
    return [line.split("#", 1)[0].strip() for line in lines if line.split("#", 1)[0].strip()]


class TestPartsTest(unittest.TestCase):
    def test_every_listed_class_is_a_test_class(self):
        self.assertTrue(listed())
        for name in listed():
            with self.subTest(name):
                path = APP / "src" / "test" / "kotlin" / (name.replace(".", "/") + ".kt")
                self.assertTrue(path.is_file(), f"{name}: no {path.relative_to(ROOT)}")
                self.assertRegex(path.read_text(encoding="utf-8"), rf"\bclass {re.escape(name.rsplit('.', 1)[1])}\b")

    def test_the_build_keeps_the_listed_classes_or_all_the_others(self):
        build = (APP / "build.gradle.kts").read_text(encoding="utf-8")
        self.assertIn('providers.gradleProperty("ondo.testPart")', build)
        self.assertIn('layout.projectDirectory.file("test-parts.txt")', build)
        self.assertIn('if (testPart == "listed") testPartListed.forEach { includeTestsMatching(it) } '
                      'else testPartListed.forEach { excludeTestsMatching(it) }', build)

    def test_the_workflow_runs_both_parts_or_everything_when_recording(self):
        workflow = WORKFLOW.read_text(encoding="utf-8")
        matrix = re.search(r"part: \$\{\{ fromJSON\(\(github\.event_name == 'workflow_dispatch' && inputs\.record_screenshots\) "
                           r"&& '(\[.*?\])' \|\| '(\[.*?\])'\) \}\}", workflow)
        self.assertIsNotNone(matrix, "the parts' matrix")
        recording, parts = json.loads(matrix.group(1)), json.loads(matrix.group(2))
        self.assertEqual([part["part"] for part in recording], [""], "recording: every test on one runner")
        self.assertEqual(sorted(part["part"] for part in parts), ["listed", "rest"])
        # The cold start's timing on one runner only, in every case.
        self.assertEqual([part["cold"] for part in recording], ["true"])
        self.assertEqual(sorted(part["cold"] for part in parts), ["", "true"])
        self.assertIn("${PART:+-Pondo.testPart=$PART}", workflow)


if __name__ == "__main__":
    unittest.main()
