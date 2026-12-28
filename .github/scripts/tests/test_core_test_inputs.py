"""Every file the Android tests read by path is a declared input of their Gradle test tasks.

The build cache restores a test task's result when its declared inputs did not change. A test that reads a file Gradle
does not know of (a shared fixture, the app's awards.json) would then pass from the cache after that file changed,
without running. So each path a core or app test opens outside its own classpath must lie in a declared input:
the shared fixtures (`fixtures/`), the app's main sources (`android/app/src/main`).

Run: python3 -m unittest discover -s .github/scripts/tests
"""
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
ANDROID = ROOT / "android"
OPENED = re.compile(r'File\("((?:\.\./|src/)[^"$]*)')


def opened(module: str) -> list:
    """(test file, path it opens, resolved) for each literal path the module's tests open."""
    found = []
    for test in sorted((ANDROID / module / "src" / "test").rglob("*.kt")):
        for path in OPENED.findall(test.read_text(encoding="utf-8")):
            if path != "..":
                found.append((test.name, path, (ANDROID / module / path).resolve()))
    return found


class TestInputsTest(unittest.TestCase):
    def assert_declared(self, module: str, declared: list):
        paths = opened(module)
        self.assertTrue(paths)
        for test, path, resolved in paths:
            with self.subTest(module=module, test=test, path=path):
                self.assertTrue(any(resolved == root or root in resolved.parents for root in declared),
                                f"{test} reads {path}, which no input of the {module} test tasks declares")

    def test_the_core_tests_read_only_declared_files(self):
        build = (ANDROID / "core" / "build.gradle.kts").read_text(encoding="utf-8")
        self.assertIn('inputs.dir(layout.projectDirectory.dir("../../fixtures"))', build)
        self.assertIn('inputs.dir(layout.projectDirectory.dir("../app/src/main"))', build)
        self.assertIn("org.gradle.caching=true", (ANDROID / "core" / "gradle.properties").read_text(encoding="utf-8"))
        self.assert_declared("core", [ROOT / "fixtures", ANDROID / "app" / "src" / "main", ANDROID / "core" / "src" / "main"])

    def test_every_module_whose_sources_a_core_test_reads_is_declared(self):
        # PortableRegexTest reads the main sources of every module under android/: a new module is declared too.
        build = (ANDROID / "core" / "build.gradle.kts").read_text(encoding="utf-8")
        for main in sorted(ANDROID.glob("*/src/main")):
            module = main.parent.parent.name
            if module == "core":
                continue  # its own sources: compiled, so an input already
            with self.subTest(module):
                self.assertIn(f'inputs.dir(layout.projectDirectory.dir("../{module}/src/main"))', build)

    def test_the_app_tests_read_only_declared_files(self):
        build = (ANDROID / "app" / "build.gradle.kts").read_text(encoding="utf-8")
        self.assertIn('inputs.dir(rootProject.file("../fixtures"))', build)
        self.assertIn('inputs.dir(layout.projectDirectory.dir("src/main"))', build)
        self.assert_declared("app", [ROOT / "fixtures", ANDROID / "app" / "src" / "main"])


if __name__ == "__main__":
    unittest.main()
