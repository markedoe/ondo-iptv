"""Live diagnostics is only in an Android build made for it by hand, for internal testing: nothing else gets the relay's
address, no public artifact holds it, and no workflow or script promotes such a build.

Run: python3 -m unittest discover -s .github/scripts/tests
"""
import importlib.util
import itertools
import json
import os
import re
import subprocess
import tempfile
import unittest
from contextlib import redirect_stdout
from io import StringIO
from pathlib import Path
from unittest import mock

ROOT = Path(__file__).resolve().parents[3]
WORKFLOWS = ROOT / ".github/workflows"
RELEASE = (WORKFLOWS / "release-android.yml").read_text(encoding="utf-8")

spec = importlib.util.spec_from_file_location("play_catchup", ROOT / ".github/scripts/play_catchup.py")
play_catchup = importlib.util.module_from_spec(spec)
spec.loader.exec_module(play_catchup)
build = play_catchup.diagnostics_build


def step(name: str) -> str:
    """The step of Release Android called [name], comments out."""
    body = RELEASE.split(f"      - name: {name}\n", 1)[1]
    body = re.split(r"^      - ", body, maxsplit=1, flags=re.MULTILINE)[0]
    return "\n".join(line for line in body.splitlines() if not line.lstrip().startswith("#"))


def value(text: str, key: str) -> str:
    """What the only `key: ${{ ... }}` (or `if: ...`) of [text] holds."""
    found = re.findall(rf"^\s*{key}: (?:\$\{{\{{ )?(.+?)(?: \}}\}})?$", text, re.MULTILINE)
    assert len(found) == 1, f"{key}: {found}"
    return found[0]


def evaluate(expression: str, contexts: dict):
    """A GitHub expression made of ==, !=, && and ||."""
    names = r"\b(?:github|env|secrets|steps)\.[\w.]+"
    expression = re.sub(names, lambda name: repr(contexts[name.group(0)]), expression)
    return eval(expression.replace("&&", " and ").replace("||", " or "), {"__builtins__": {}})


class Run:
    """What Release Android does for one way of starting it."""

    def __init__(self, diagnostics: str, track: str, ref: str, listing: str = "upload"):
        self.contexts = {"github.event.inputs.diagnostics": diagnostics, "github.event.inputs.track": track,
                         "github.event.inputs.listing": listing, "github.ref_type": ref,
                         "secrets.ONDO_DIAGNOSTICS_RELAY": "address", "steps.upload.outputs.delivered": "true"}
        for key in ("TRACK", "LISTING", "DIAGNOSTICS"):
            result = evaluate(value(RELEASE, key), self.contexts)
            self.contexts[f"env.{key}"] = str(result).lower() if isinstance(result, bool) else result

    def runs(self, name: str) -> bool:
        return evaluate(value(step(name), "if"), self.contexts)

    @property
    def address(self) -> str:
        return evaluate(value(step("Signed release bundle"), "ONDO_DIAGNOSTICS_RELAY"), self.contexts)

    @property
    def title(self) -> str:
        return evaluate(value(RELEASE, "run-name"), self.contexts)


# A tag's push has no inputs (the empty strings); deliver.yml and ship.py give no diagnostics, which GitHub reads as false.
EVERY_RUN = list(itertools.product(("", "false", "true"), ("", "internal", "alpha", "beta", "production"), ("branch", "tag")))


class ReleaseAndroidTests(unittest.TestCase):
    def test_only_a_run_for_diagnostics_in_internal_testing_gets_the_address(self):
        for case in EVERY_RUN:
            with self.subTest(case):
                run, expected = Run(*case), case == ("true", "internal", "branch")
                self.assertEqual(run.address, "address" if expected else "")
                # Asked for anywhere else: the run stops before anything is built.
                self.assertEqual(run.runs("Diagnostics go to internal testing only"), case[0] == "true" and not expected)

    def test_such_a_build_is_marked_and_stays_in_internal_testing_without_the_listing(self):
        for case in EVERY_RUN:
            with self.subTest(case):
                run = Run(*case)
                self.assertEqual(run.title, build.DIAGNOSTICS_RUN if case[0] == "true" else "")
                if run.address:
                    self.assertEqual(run.title, build.DIAGNOSTICS_RUN)
                    self.assertEqual(run.contexts["env.LISTING"], "skip")
                    self.assertFalse(run.runs("Closed testing"))
                    self.assertFalse(run.runs("Release bundle"), "anyone can download the artifact")
        ordinary = Run("false", "internal", "branch")
        self.assertTrue(ordinary.runs("Closed testing"))
        self.assertTrue(ordinary.runs("Release bundle"))
        self.assertEqual(ordinary.contexts["env.LISTING"], "upload")

    def test_the_refusal_comes_first_and_stops_the_run(self):
        self.assertTrue(RELEASE.split("    steps:\n", 1)[1].startswith("      - name: Diagnostics go to internal testing only\n"))
        self.assertIn("exit 1", step("Diagnostics go to internal testing only"))

    def test_nothing_else_of_the_run_can_publish_the_address(self):
        self.assertEqual(RELEASE.count("actions/upload-artifact"), 1)
        self.assertNotIn("actions/cache", RELEASE)
        self.assertIn("cache-read-only: true", RELEASE)
        self.assertEqual(RELEASE.count("secrets.ONDO_DIAGNOSTICS_RELAY"), 1)
        self.assertNotRegex(RELEASE, r"(?:DIAGNOSTICS|TRACK|LISTING)=[^\n]*GITHUB_ENV")

    def test_no_other_workflow_gets_the_address_or_asks_for_such_a_build(self):
        for workflow in WORKFLOWS.glob("*.y*ml"):
            text = workflow.read_text(encoding="utf-8")
            with self.subTest(workflow.name):
                self.assertNotRegex(text, r"secrets: inherit|toJSON\(secrets\)|secrets\[")
                # release.yml builds the Apple apps, which have their own rule.
                if workflow.name not in ("release-android.yml", "release.yml"):
                    self.assertNotIn("ONDO_DIAGNOSTICS_RELAY", text)
                self.assertNotRegex(text, r"-f diagnostics=")
        self.assertNotIn("diagnostics=", (ROOT / ".github/scripts/ship.py").read_text(encoding="utf-8"))


def pages(title="A commit", number: int = 60) -> dict:
    """GitHub's answers, by page: run 60 built version code 1060."""
    return {1: [{"run_number": 70, "display_title": "Newer"}],
            2: [{"run_number": number, "display_title": title}, {"run_number": 58, "display_title": "Older"}], 3: []}


class KindTests(unittest.TestCase):
    def kind(self, answers, code="1060") -> str:
        def api(path):
            if answers is None:
                raise subprocess.CalledProcessError(1, ["gh", "api", path])
            self.assertTrue(path.startswith("repos/o/r/actions/workflows/release-android.yml/runs?"), path)
            return {"workflow_runs": answers[int(path.rsplit("page=", 1)[1])]}
        with mock.patch.object(build, "gh_api", api), mock.patch.dict(os.environ, {"GITHUB_REPOSITORY": "o/r"}):
            return build.kind(code)

    def test_the_title_of_the_run_that_built_it_tells(self):
        self.assertEqual(self.kind(pages()), build.ORDINARY)
        self.assertEqual(self.kind(pages(build.DIAGNOSTICS_RUN)), build.DIAGNOSTICS)

    def test_any_doubt_is_unknown(self):
        cases = {"GitHub does not answer": (None, "1060"), "no such run": (pages(number=61), "1060"),
                 "no title": (pages(title=None), "1060"), "older than every run": (pages(), "1001"),
                 "an unexpected answer": ({1: [{}]}, "1060"), "no number": (pages(), "latest")}
        for name, (answers, code) in cases.items():
            with self.subTest(name):
                self.assertEqual(self.kind(answers, code), build.UNKNOWN)

    def test_the_command_refuses_all_but_an_ordinary_build(self):
        for kind, status in ((build.ORDINARY, 0), (build.DIAGNOSTICS, 1), (build.UNKNOWN, 1)):
            output = StringIO()
            with self.subTest(kind), mock.patch.object(build, "kind", return_value=kind), redirect_stdout(output):
                self.assertEqual(build.main("1060"), status)
                self.assertEqual("::error::" in output.getvalue(), status == 1)

    def test_the_version_code_is_release_androids(self):
        self.assertIn(f"ANDROID_VERSION_CODE=$(({build.VERSION_CODE_BASE} + GITHUB_RUN_NUMBER))", RELEASE)


class PromotionTests(unittest.TestCase):
    def catch_up(self, kind: str) -> tuple:
        """main_decide with version code 1060 waiting in internal testing: status, log, outputs."""
        tracks = [{"track": name, "releases": [{"versionCodes": [code], "status": "completed"}]}
                  for name, code in (("internal", "1060"), ("alpha", "1054"))]
        output = StringIO()
        with tempfile.TemporaryDirectory() as folder:
            file = Path(folder) / "output"
            file.write_text("", encoding="utf-8")
            with mock.patch.dict(os.environ, {"PLAY_SERVICE_ACCOUNT_JSON": json.dumps({}), "GITHUB_OUTPUT": str(file)}), \
                    mock.patch.object(play_catchup.play_status, "access_token", return_value="none"), \
                    mock.patch.object(play_catchup, "read_tracks", return_value=tracks), \
                    mock.patch.object(build, "kind", return_value=kind), redirect_stdout(output):
                status = play_catchup.main_decide()
            return status, output.getvalue(), file.read_text(encoding="utf-8")

    def test_play_catch_up_promotes_an_ordinary_build_only_and_stays_quiet(self):
        self.assertEqual(self.catch_up(build.ORDINARY)[2], "version_code=1060\n")
        for kind in (build.DIAGNOSTICS, build.UNKNOWN):
            with self.subTest(kind):
                status, output, written = self.catch_up(kind)
                self.assertEqual((status, written), (0, ""))
                self.assertNotIn("::", output)
                self.assertIn("stays in internal testing", output)

    def test_every_promotion_goes_through_the_lane_that_checks_first(self):
        fastfile = (ROOT / "fastlane/Fastfile").read_text(encoding="utf-8")
        self.assertEqual(fastfile.count("track_promote_to:"), 1)
        lane = fastfile.split("  lane :promote do\n", 1)[1].split("\n  end\n", 1)[0]
        self.assertLess(lane.index("diagnostics_build.py"), lane.index("UI.user_error!"))
        self.assertLess(lane.index("UI.user_error!"), lane.index("upload_to_play_store("))
        for path in [*WORKFLOWS.glob("*.y*ml"), *(ROOT / ".github/scripts").glob("*.py")]:
            with self.subTest(path.name):
                text = path.read_text(encoding="utf-8")
                self.assertNotRegex(text, r"track_promote_to|fastlane supply|upload_to_play_store\(")
                if "fastlane android promote" in text:
                    # What the check needs to read the runs.
                    self.assertIn("actions: read", text)
                    before = text.split("fastlane android promote", 1)[0].rsplit("      - name:", 1)[1]
                    self.assertIn("GH_TOKEN: ${{ github.token }}", before)


KOTLIN = ROOT / "android/app/src/main/kotlin/com/markedoe/ondo"


class ReportButton(unittest.TestCase):
    """The player's "Report a playback problem" is made in a build with diagnostics only, in the few places
    docs/DIAGNOSTICS.md lists: it goes away once the problem is found."""

    PLACES = {
        "OndoApplication.kt", "diagnostics/Diag.kt", "diagnostics/DiagnosticsData.kt", "diagnostics/DiagnosticsSession.kt",
        "diagnostics/DiagnosticsSink.kt", "diagnostics/DeviceFacts.kt", "diagnostics/LiveDiagnostics.kt", "diagnostics/PlaybackRecord.kt",
        "diagnostics/RelayClient.kt", "player/PhonePlayerControls.kt", "player/PlaybackReport.kt", "player/PlayerActivity.kt",
        "player/PlayerDiagnostics.kt", "player/SourceSwitchViews.kt", "player/TvPlayerControls.kt",
    }
    NAMES = re.compile(r"\b(?:LocalPlaybackReport|WithPlaybackReport|PlaybackReport(?:Line)?|PlaybackRecord(?:er)?|ReportAnswer|"
                       r"VIEWER_REPORT|report_playback\w*|openSession)\b|viewer\.report|v1/report|\"report\"")

    def test_it_is_in_the_listed_places_only(self):
        found = {path.relative_to(KOTLIN).as_posix() for path in KOTLIN.rglob("*.kt") if self.NAMES.search(path.read_text(encoding="utf-8"))}
        self.assertEqual(found - self.PLACES, set())

    def test_only_a_build_with_the_relays_address_makes_it(self):
        everything = {path: path.read_text(encoding="utf-8") for path in KOTLIN.rglob("*.kt")}
        # The button: made once, where Live diagnostics is available; the views show it only when it was made.
        made = [line.strip() for text in everything.values() for line in text.splitlines() if re.search(r"\bPlaybackReport\(it,", line)]
        self.assertEqual(made, ["playbackReport = live.takeIf { it.isAvailable }?.let { PlaybackReport(it, lifecycleScope, ::reportedMoment) }"])
        self.assertIn("staticCompositionLocalOf<(() -> Unit)?> { null }", everything[KOTLIN / "player/PlaybackReport.kt"])
        for name in ("TvPlayerControls", "PhonePlayerControls", "SourceSwitchViews"):
            uses = re.findall(r"LocalPlaybackReport\.current.*", everything[KOTLIN / f"player/{name}.kt"])
            self.assertEqual([use.startswith("LocalPlaybackReport.current?.let {") for use in uses], [True], name)
        self.assertIn("val isAvailable: Boolean get() = address.isNotEmpty()", everything[KOTLIN / "diagnostics/LiveDiagnostics.kt"])
        # The memory of the last minutes: started once, behind the build's constant.
        calls = [path.name for path, text in everything.items() for _ in re.findall(r"\bDiag\.keepEarly\(", text)]
        self.assertEqual(calls, ["OndoApplication.kt"])
        self.assertRegex(everything[KOTLIN / "OndoApplication.kt"],
                         r"if \(BuildConfig\.DIAGNOSTICS_RELAY\.isNotEmpty\(\)\) \{\n\s+com\.markedoe\.ondo\.diagnostics\.Diag\.keepEarly\(")

    def test_the_store_listing_does_not_speak_of_it(self):
        text = "\n".join(path.read_text(encoding="utf-8") for path in (ROOT / "fastlane/metadata").rglob("*.txt"))
        for folder in ("values", "values-fr", "values-es", "values-pt", "values-zh-rCN", "values-ar", "values-hi"):
            strings = (ROOT / "android/app/src/main/res" / folder / "strings.xml").read_text(encoding="utf-8")
            button = re.search(r'name="report_playback">(.+?)<', strings).group(1)
            self.assertNotIn(button.lower(), text.lower())


if __name__ == "__main__":
    unittest.main()
