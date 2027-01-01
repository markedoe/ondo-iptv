"""Live diagnostics is only in an Android build made for internal testing, by hand or after each ordinary build: nothing
else gets the relay's address, no public artifact holds it, and no workflow or script promotes such a build.

Run: python3 -m unittest discover -s .github/scripts/tests
"""
import importlib.util
import itertools
import json
import os
import re
import shutil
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
spec = importlib.util.spec_from_file_location("ship", ROOT / ".github/scripts/ship.py")
ship = importlib.util.module_from_spec(spec)
spec.loader.exec_module(ship)


def step(name: str) -> str:
    """The step of Release Android called [name], comments out."""
    body = RELEASE.split(f"      - name: {name}\n", 1)[1]
    body = re.split(r"^(?:      - |  \w)", body, maxsplit=1, flags=re.MULTILINE)[0]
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
        # diagnostics_build.py alone starts one, in internal testing, from main.
        for script in (ROOT / ".github/scripts").glob("*.py"):
            asked = re.findall(r'"diagnostics=\w*"', script.read_text(encoding="utf-8"))
            self.assertEqual(asked, ['"diagnostics=true"'] if script.name == "diagnostics_build.py" else [], script.name)
        command = " ".join(build.follow_command("a" * 40, "o/r"))
        self.assertEqual(command, "gh workflow run release-android.yml --repo o/r --ref main -f track=internal -f status=completed "
                                  f"-f listing=skip -f diagnostics=true -f commit={'a' * 40}")


class FollowTests(unittest.TestCase):
    """Internal testing gets a build with diagnostics after each ordinary one (the job "diagnostics" of Release Android)."""
    JOB = RELEASE.split("\n  diagnostics:\n", 1)[1]

    def follows(self, delivered="true", track="internal", status="completed", diagnostics="false") -> bool:
        condition = re.search(r"^    if: (.+)$", self.JOB, re.MULTILINE).group(1)
        return evaluate(condition.replace("needs.deliver.outputs.delivered", "steps.upload.outputs.delivered"), {
            "steps.upload.outputs.delivered": delivered, "github.event.inputs.track": track,
            "github.event.inputs.status": status, "github.event.inputs.diagnostics": diagnostics})

    def test_only_an_ordinary_build_internal_testing_received_is_followed(self):
        self.assertTrue(self.follows())
        self.assertFalse(self.follows(diagnostics="true"), "a loop")
        self.assertFalse(self.follows(delivered=""), "a failed upload, or one refused during a review")
        self.assertFalse(self.follows(status="draft"))
        for track in ("", "alpha", "beta", "production"):
            self.assertFalse(self.follows(track=track), track)
        # After the Closed testing step, whatever it said; a failed release has no output and stops here.
        self.assertIn("    needs: deliver\n", self.JOB)
        self.assertNotRegex(self.JOB, r"always\(\)|failure\(\)|secrets\.")
        self.assertIn("      delivered: ${{ steps.upload.outputs.delivered }}\n", RELEASE)
        self.assertIn("    continue-on-error: true\n", self.JOB)

    def test_only_a_tag_or_a_dispatch_starts_release_android(self):
        # Never a pull request, a fork's among them.
        events = RELEASE.split("\non:\n", 1)[1].split("\nconcurrency:", 1)[0]
        self.assertEqual(re.findall(r"^  (\w+):", events, re.MULTILINE), ["push", "workflow_dispatch"])
        self.assertIn('  push:\n    tags: ["v*"]\n', events)

    def test_the_actions_token_is_apart_from_the_tools_and_the_secrets(self):
        self.assertEqual(re.findall(r"^\s+actions: write$", RELEASE.split("\n  diagnostics:\n", 1)[0], re.MULTILINE), [])
        self.assertIn("actions: write", self.JOB)

    def test_runs_stay_one_at_a_time_without_cancelling(self):
        self.assertIn("concurrency:\n  group: release-android\n  cancel-in-progress: false\n", RELEASE)
        # Play catch-up's waiting run costs nothing (deliver.yml).
        self.assertEqual({*build.QUEUE, "play-catchup.yml"}, set(ship.QUEUES["android"]))
        self.assertEqual(build.WAITING | {"in_progress"}, ship.BUSY)
        self.assertEqual(build.ANDROID_PATHS, ship.DELIVER_PATHS["android"])

    def test_the_run_builds_the_commit_asked_for_or_stops(self):
        script = step("The commit asked for").split("run: |\n", 1)[1]
        for sha, status in (("a" * 40, 0), ("b" * 40, 1)):
            result = subprocess.run(["bash", "-e", "-c", script], capture_output=True, text=True, env={
                **os.environ, "GITHUB_SHA": sha, "COMMIT": "a" * 40, "GITHUB_REF_NAME": "main"})
            self.assertEqual(result.returncode, status, result.stdout)
        self.assertLess(RELEASE.index("name: The commit asked for"), RELEASE.index("actions/checkout@"))


@unittest.skipUnless(shutil.which("git"), "git is needed")
class FollowCommitTests(unittest.TestCase):
    """diagnostics_build.py follow, in a real repository checked out at main; gh is not called."""

    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)
        self.git("init", "-q", "-b", "main")
        self.delivered = self.commit("android/app/src/main/Main.kt")

    def git(self, *args: str) -> str:
        return subprocess.run(["git", "-c", "user.name=ci", "-c", "user.email=ci@users.noreply.github.com", *args],
                              cwd=self.root, check=True, capture_output=True, text=True).stdout.strip()

    def commit(self, path: str) -> str:
        file = self.root / path
        file.parent.mkdir(parents=True, exist_ok=True)
        with file.open("a", encoding="utf-8") as text:
            text.write("line\n")
        self.git("add", path)
        self.git("commit", "-q", "-m", path)
        return self.git("rev-parse", "HEAD")

    def follow(self, runs=None, refused=False, commit=None) -> tuple:
        """What it starts and prints, always with status 0. [runs]: workflow to the statuses of its runs, None unreadable."""
        started, output = [], StringIO()

        def api(path):
            statuses = (runs or {}).get(path.split("/workflows/", 1)[1].split("/", 1)[0], ["completed"])
            if statuses is None:
                raise subprocess.CalledProcessError(1, ["gh", "api", path])
            return {"workflow_runs": [{"status": status} for status in statuses]}

        def dispatch(command, **_):
            if refused:
                raise subprocess.CalledProcessError(1, command, stderr="HTTP 403")
            started.append(command)
        with mock.patch.object(build, "git", self.git), mock.patch.object(build, "gh_api", api), \
                mock.patch.object(build.subprocess, "run", self.only_gh(dispatch)), \
                mock.patch.dict(os.environ, {"GITHUB_REPOSITORY": "o/r"}), redirect_stdout(output):
            self.assertEqual(build.follow(commit or self.delivered), 0)
        return started, output.getvalue()

    @staticmethod
    def only_gh(dispatch):
        real = subprocess.run
        return lambda command, **options: dispatch(command, **options) if command[0] == "gh" else real(command, **options)

    def test_main_at_the_same_commit_is_built(self):
        started, output = self.follow({"release-android.yml": ["in_progress", "completed"]})
        self.assertEqual(started, [build.follow_command(self.delivered, "o/r")])
        self.assertNotIn("::", output)

    def test_main_with_the_same_android_app_is_built_and_said(self):
        self.commit("App/OndoApp.swift")
        main = self.commit("android/app/src/test/MainTest.kt")
        started, output = self.follow()
        self.assertEqual(started, [build.follow_command(main, "o/r")])
        self.assertIn(f"a build of {self.delivered} with live diagnostics, from main at {main}, which ships the same Android app", output)

    def test_another_android_app_on_main_is_never_built_in_its_place(self):
        main = self.commit("android/core/src/main/Core.kt")
        # A tag on an older commit, and a tag main's history does not hold.
        self.git("checkout", "-q", "-b", "side", self.delivered)
        side = self.commit("android/app/src/main/Side.kt")
        self.git("checkout", "-q", "main")
        for commit in (self.delivered, side):
            started, output = self.follow(commit=commit)
            self.assertEqual(started, [])
            self.assertIn(f"::warning::Internal testing keeps the ordinary build of {commit}, without live diagnostics: main is now at {main}", output)

    def test_a_waiting_run_is_never_pushed_out(self):
        for workflow in build.QUEUE:
            for status in build.WAITING:
                with self.subTest(workflow=workflow, status=status):
                    started, output = self.follow({workflow: [status]})
                    self.assertEqual(started, [])
                    self.assertIn(f"::warning::Internal testing keeps the ordinary build of {self.delivered}", output)
                    self.assertIn(f"a {workflow} run is waiting", output)

    def test_what_fails_is_said_and_turns_nothing_red(self):
        for case in ({"runs": {"play-tips.yml": None}}, {"refused": True}, {"commit": "f" * 40}):
            with self.subTest(case):
                started, output = self.follow(**case)
                self.assertEqual(started, [])
                self.assertIn("its run could not be started", output)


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

    def test_internal_testing_received_it_when_its_run_offered_it_to_closed_testing(self):
        cases = ({"conclusion": "success"}, True), ({"conclusion": "failure"}, True), ({"conclusion": "skipped"}, False), \
            ({"conclusion": None}, False), ({"name": "Upload to Google Play", "conclusion": "success"}, False), (None, None)
        for found, expected in cases:
            def api(path):
                if "/jobs" not in path:
                    return {"workflow_runs": [{"run_number": 60, "id": 9}]}
                self.assertTrue(path.startswith("repos/o/r/actions/runs/9/jobs"), path)
                if found is None:
                    raise subprocess.CalledProcessError(1, ["gh", "api", path])
                return {"jobs": [{"steps": [{"name": build.CLOSED_TESTING_STEP, **found}]}, {"steps": None}]}
            with self.subTest(found), mock.patch.object(build, "gh_api", api), mock.patch.dict(os.environ, {"GITHUB_REPOSITORY": "o/r"}):
                self.assertIs(build.reached_internal(1060), expected)
        self.assertIn(f"      - name: {build.CLOSED_TESTING_STEP}\n", RELEASE)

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
                    mock.patch.object(play_catchup, "read_play", return_value=(tracks, [1054, 1060])), \
                    mock.patch.object(build, "kind", return_value=kind), redirect_stdout(output):
                status = play_catchup.main_decide()
            return status, output.getvalue(), file.read_text(encoding="utf-8")

    def test_play_catch_up_promotes_an_ordinary_build_only_and_stays_quiet(self):
        self.assertEqual(self.catch_up(build.ORDINARY)[2], "version_code=1060\n")
        for kind, said in ((build.DIAGNOSTICS, "has the newest ordinary build"), (build.UNKNOWN, "1060 is not promoted")):
            with self.subTest(kind):
                status, output, written = self.catch_up(kind)
                self.assertEqual((status, written), (0, ""))
                self.assertNotIn("::", output)
                self.assertIn(said, output)

    def test_every_promotion_goes_through_the_lane_that_checks_first(self):
        fastfile = (ROOT / "fastlane/Fastfile").read_text(encoding="utf-8")
        self.assertEqual(fastfile.count("track_promote_to:"), 1)
        lane = fastfile.split("  lane :promote do\n", 1)[1].split("\n  end\n", 1)[0]
        self.assertLess(lane.index("diagnostics_build.py"), lane.index("UI.user_error!"))
        self.assertLess(lane.index("UI.user_error!"), lane.index("upload_to_play_store("))
        # And the other lane that uploads a build refuses it on any other track.
        deploy = fastfile.split("  lane :deploy do\n", 1)[1].split("\n  end\n", 1)[0]
        self.assertLess(deploy.index('if ENV["DIAGNOSTICS"] == "true" && ENV["TRACK"] != "internal"'), deploy.index("upload_to_play_store("))
        for path in [*WORKFLOWS.glob("*.y*ml"), *(ROOT / ".github/scripts").glob("*.py")]:
            with self.subTest(path.name):
                text = path.read_text(encoding="utf-8")
                self.assertNotRegex(text, r"track_promote_to|fastlane supply|upload_to_play_store\(")
                if "fastlane android promote" in text:
                    # What the check needs to read the runs.
                    self.assertIn("actions: read", text)
                    before = text.split("fastlane android promote", 1)[0].rsplit("      - name:", 1)[1]
                    self.assertIn("GH_TOKEN: ${{ github.token }}", before)


SUPPLY = """
module FastlaneCore; module UI; def self.user_error!(text); puts "REFUSED #{text}"; exit 1; end; end; end
module AndroidPublisher
  Track = Struct.new(:track, :releases, keyword_init: true)
  TrackRelease = Struct.new(:version_codes, :status, keyword_init: true)
end
class Client
  def tracks(*names)
    [["internal", ["1063"]], ["alpha", ["1054"]]].select { |name, _| names.include?(name) }.map { |name, codes|
      AndroidPublisher::Track.new(track: name, releases: [AndroidPublisher::TrackRelease.new(version_codes: codes, status: "completed")]) }
  end
  def aab_version_codes = [1050, 1054, 1062, 1063]
end
"""


@unittest.skipUnless(shutil.which("ruby"), "ruby is needed")
class PromoteReplacedBuildTests(unittest.TestCase):
    """fastlane/Fastfile: supply promotes what a track lists, and a build with diagnostics holds internal testing."""

    def listed(self, code: str, track="internal") -> str:
        fastfile = (ROOT / "fastlane/Fastfile").read_text(encoding="utf-8")
        module = "module PromoteReplacedBuild\n" + fastfile.split("module PromoteReplacedBuild\n", 1)[1].split("\nend\n", 1)[0] + "\nend\n"
        script = SUPPLY + module + f'Client.prepend(PromoteReplacedBuild)\nputs Client.new.tracks("{track}").map {{ |t| ' \
            '"#{t.track} #{t.releases.map { |r| [r.version_codes, r.status].join(" ") }.join(",")}" }\n'
        return subprocess.run(["ruby", "-e", script], capture_output=True, text=True,
                              env={**os.environ, "VERSION_CODE": code, "TRACK": "alpha"}).stdout.strip()

    def test_the_replaced_build_is_handed_to_supply(self):
        self.assertEqual(self.listed("1062"), "internal 1062 completed")
        self.assertEqual(self.listed("1063"), "internal 1063 completed")
        self.assertEqual(self.listed("1062", "alpha"), "alpha 1054 completed")

    def test_a_lost_or_an_older_build_is_refused(self):
        self.assertIn("REFUSED Google Play does not hold version code 1061", self.listed("1061"))
        for code in ("1050", "1054"):
            self.assertIn("REFUSED alpha holds version code 1054", self.listed(code))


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
