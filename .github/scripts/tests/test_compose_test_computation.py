"""Every Android Compose test that builds the real view model gives it the main thread to compute on.

With the app's Dispatchers.Default, the view model's screen states are set from a computation thread and a Compose
test's composition (the v1 rules) recomposes there, beside the main thread's frame: "Detected multithreaded access to
SnapshotStateObserver" (TelevisionLibraryTest, December 2026). `composeTestComputation` (ComposeTestComputation.kt)
is the main thread's dispatcher; ScreenStateThreadTest checks it. A new Compose test is checked here too.

Run: python3 -m unittest discover -s .github/scripts/tests
"""
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
TESTS = ROOT / "android" / "app" / "src" / "test" / "kotlin"
COMPOSE_RULE = re.compile(r"\bcreate(?:Android)?ComposeRule\b")
BUILT = re.compile(r"\bOndoViewModel\((?!\))")


class ComposeTestComputationTest(unittest.TestCase):
    def test_every_compose_test_with_a_view_model_computes_on_the_main_thread(self):
        checked = 0
        for test in sorted(TESTS.rglob("*.kt")):
            text = test.read_text(encoding="utf-8")
            if not COMPOSE_RULE.search(text):
                continue
            for match in BUILT.finditer(text):
                call = text[match.start():text.index("\n", match.start())]
                checked += 1
                with self.subTest(test=test.name, call=call.strip()):
                    self.assertIn("computation = composeTestComputation", call)
        self.assertGreater(checked, 15, "the Compose tests that build the view model")

    def test_the_dispatcher_is_the_main_threads(self):
        source = (TESTS / "com" / "markedoe" / "ondo" / "ui" / "ComposeTestComputation.kt").read_text(encoding="utf-8")
        self.assertIn("val composeTestComputation: CoroutineDispatcher get() = Dispatchers.Main", source)


if __name__ == "__main__":
    unittest.main()
