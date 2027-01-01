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
import sys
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

    def follows(self, promoted="true", track="internal", status="completed", diagnostics="false") -> bool:
        condition = re.search(r"^    if: (.+)$", self.JOB, re.MULTILINE).group(1)
        return evaluate(condition.replace("needs.deliver.outputs.promoted", "steps.closed.outputs.promoted"), {
            "steps.closed.outputs.promoted": promoted, "github.event.inputs.track": track,
            "github.event.inputs.status": status, "github.event.inputs.diagnostics": diagnostics})

    def test_only_an_ordinary_build_closed_testing_took_is_followed(self):
        self.assertTrue(self.follows())
        self.assertFalse(self.follows(diagnostics="true"), "a loop")
        self.assertFalse(self.follows(promoted=""), "a failed upload, or a build that waits for a review")
        self.assertFalse(self.follows(status="draft"))
        for track in ("", "alpha", "beta", "production"):
            self.assertFalse(self.follows(track=track), track)
        self.assertIn("    needs: deliver\n", self.JOB)
        self.assertNotRegex(self.JOB, r"always\(\)|failure\(\)|secrets\.")
        self.assertIn("      promoted: ${{ steps.closed.outputs.promoted }}\n", RELEASE)
        self.assertIn("        id: closed\n", RELEASE)

    def test_the_output_says_closed_testing_took_the_build_and_nothing_else_does(self):
        catchup = (WORKFLOWS / "play-catchup.yml").read_text(encoding="utf-8")
        script = {"release": step("Closed testing").split("run: |\n", 1)[1],
                  "catchup": catchup.split("name: Promote to closed testing\n", 1)[1].split("run: |\n", 1)[1].split("\n  diagnostics:", 1)[0]}
        review = "Changes are currently in review and changesInReviewBehavior is ERROR_IF_IN_REVIEW."
        for name, text in script.items():
            for status, log in ((0, "ok"), (1, review), (1, "Language hi-IN is not supported")):
                with self.subTest(name, log=log), tempfile.TemporaryDirectory() as folder:
                    for tool, body in (("bundle", f"echo '{log}'; exit {status}"),
                                       ("python3", 'case "$*" in *check_review*) exit 0;; esac; exec ' + sys.executable + ' "$@"')):
                        (Path(folder) / tool).write_text("#!/bin/sh\n" + body + "\n", encoding="utf-8")
                        (Path(folder) / tool).chmod(0o755)
                    output = Path(folder) / "output"
                    output.touch()
                    subprocess.run(["bash", "-e", "-c", text], cwd=ROOT, capture_output=True, text=True, env={
                        **os.environ, "PATH": f"{folder}{os.pathsep}{os.environ['PATH']}", "GITHUB_OUTPUT": str(output),
                        "RUNNER_TEMP": folder, "GITHUB_STEP_SUMMARY": os.devnull, "GITHUB_REPOSITORY": "o/r", "VERSION_CODE": "1060"})
                    self.assertEqual(output.read_text(encoding="utf-8"), "" if status else "promoted=true\n")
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
        self.assertIn(f'.displayTitle != "{build.DIAGNOSTICS_RUN}"', (WORKFLOWS / "deliver.yml").read_text(encoding="utf-8"))
        self.assertEqual({*build.QUEUE, "play-catchup.yml"}, set(ship.QUEUES["android"]))

    def test_a_commit_is_asked_for_with_diagnostics_from_main_only(self):
        condition = value(step("A commit is asked for with diagnostics, from main"), "if")
        for commit, diagnostics, ref, refused in (("", "false", "refs/tags/v1", False), ("a", "true", "refs/heads/main", False),
                                                  ("a", "false", "refs/heads/main", True), ("a", "true", "refs/heads/work", True)):
            context = {"github.event.inputs.commit": commit, "env.DIAGNOSTICS": diagnostics, "github.ref": ref}
            self.assertEqual(bool(evaluate(condition, context)), refused, context)

    def test_the_commit_is_checked_by_mains_scripts_before_anything_is_built(self):
        names = re.findall(r"^      - (?:name|uses): (\S.*)$", RELEASE, re.MULTILINE)
        order = [next(i for i, name in enumerate(names) if name.startswith(start)) for start in
                 ("A commit is asked for", "actions/checkout@", "The commit asked for", "Check secrets", "Signed release bundle")]
        self.assertEqual(order, sorted(order))
        # The checkout names no other commit: it is the run's own, main's.
        checkout = RELEASE.split("      - uses: actions/checkout@", 1)[1].split("      - ", 1)[0]
        self.assertNotIn(" ref:", checkout)
        self.assertIn("fetch-depth: ${{ github.event.inputs.commit != '' && '0' || '1' }}", checkout)

    def test_play_catch_up_starts_the_missing_one_apart_from_the_secrets(self):
        catchup = (WORKFLOWS / "play-catchup.yml").read_text(encoding="utf-8")
        before, job = catchup.split("\n  diagnostics:\n", 1)
        self.assertNotIn("actions: write", before)
        self.assertNotIn("secrets.", job)
        condition = value(job, "if").replace("needs.catchup.outputs.", "steps.decide.")
        for commit, code, promoted, dry_run, starts in (
                ("", "", "", "", False), ("a", "", "", "", True), ("a", "", "", "yes", False),
                ("a", "1060", "true", "no", True), ("a", "1060", "", "", False)):  # the last: a review holds it back
            context = {"steps.decide.diagnostics_commit": commit, "steps.decide.version_code": code,
                       "steps.decide.promoted": promoted, "github.event.inputs.dry_run": dry_run}
            self.assertEqual(bool(evaluate(condition, context)), starts, context)
        self.assertIn("fetch-depth: 0", before)


@unittest.skipUnless(shutil.which("git"), "git is needed")
class FollowCommitTests(unittest.TestCase):
    """diagnostics_build.py follow and take, in a real repository checked out at main; gh is not called."""

    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)
        self.git("init", "-q", "-b", "main")
        self.old = self.commit("android/app/build.gradle.kts", "ANDROID_VERSION_CODE")
        self.first = self.commit("android/app/build.gradle.kts", "ONDO_DIAGNOSTICS_RELAY")
        self.delivered = self.commit("android/app/src/main/Main.kt")
        # Release Android's runs, newest first: number, title, commit, whether it went on to closed testing.
        self.releases = [(62, "Release Android", self.delivered, True), (61, build.DIAGNOSTICS_RUN, self.first, False),
                         (60, "Release Android", self.first, True)]

    def git(self, *args: str) -> str:
        return subprocess.run(["git", "-c", "user.name=ci", "-c", "user.email=ci@users.noreply.github.com", *args],
                              cwd=self.root, check=True, capture_output=True, text=True).stdout.strip()

    def commit(self, path: str, line="line") -> str:
        file = self.root / path
        file.parent.mkdir(parents=True, exist_ok=True)
        with file.open("a", encoding="utf-8") as text:
            text.write(line + "\n")
        self.git("add", path)
        self.git("commit", "-q", "-m", path)
        return self.git("rev-parse", "HEAD")

    def call(self, command, commit, runs=None, refused=False) -> tuple:
        """Its status, the runs it starts and what it prints. [runs]: workflow to the status of a run more, None unreadable."""
        started, output, real = [], StringIO(), subprocess.run

        def api(path):
            if "/jobs" in path:
                number = int(path.split("/runs/", 1)[1].split("/", 1)[0])
                offered = next(offered for release, _, _, offered in self.releases if release == number)
                return {"jobs": [{"steps": [{"name": build.CLOSED_TESTING_STEP, "conclusion": "success" if offered else "skipped"}]}]}
            workflow = path.split("/workflows/", 1)[1].split("/", 1)[0]
            listed = [{"run_number": number, "id": number, "display_title": title, "head_sha": sha,
                       "status": "in_progress" if number == 62 else "completed"}
                      for number, title, sha, _ in self.releases] if workflow == "release-android.yml" else []
            if workflow in (runs or {}):
                if runs[workflow] is None:
                    raise subprocess.CalledProcessError(1, ["gh", "api", path])
                listed = [*listed, {"id": 1, "run_number": 1, "display_title": "", "status": runs[workflow]}]
            return {"workflow_runs": listed}

        def run(command, **options):
            if command[0] != "gh":
                return real(command, **options)
            if refused:
                raise subprocess.CalledProcessError(1, command, stderr="HTTP 403")
            started.append(command)
        # Run 62 is the one that follows its own build.
        with mock.patch.object(build, "git", self.git), mock.patch.object(build, "gh_api", api), \
                mock.patch.object(build.subprocess, "run", run), redirect_stdout(output), \
                mock.patch.dict(os.environ, {"GITHUB_REPOSITORY": "o/r", "GITHUB_RUN_ID": "62"}):
            status = command(commit)
        return status, started, output.getvalue()

    def test_the_delivered_commit_is_built_wherever_main_is(self):
        for path in (None, "README.md", "android/core/src/main/Core.kt"):
            if path:
                self.commit(path)
            with self.subTest(path):
                status, started, output = self.call(build.follow, self.delivered)
                self.assertEqual((status, started), (0, [build.follow_command(self.delivered, "o/r")]))
                self.assertNotIn("::", output)

    def test_only_android_becomes_the_commits(self):
        self.commit("android/app/src/main/Later.kt")
        self.commit("android/app/src/main/Main.kt")
        self.commit("fastlane/Fastfile")
        self.assertEqual(self.call(build.take, self.delivered)[0], 0)
        self.assertEqual(self.git("diff", "--cached", "--name-only", self.delivered), "fastlane/Fastfile")
        self.assertEqual(self.git("diff", "--name-only"), "")
        self.assertFalse((self.root / "android/app/src/main/Later.kt").exists())
        self.assertTrue((self.root / "fastlane/Fastfile").exists())

    def test_any_other_commit_is_refused_and_nothing_changes(self):
        self.git("checkout", "-q", "-b", "side")
        side = self.commit("android/app/src/main/Side.kt")
        self.git("checkout", "-q", "main")
        self.commit("README.md")
        for commit, reason in ((side, "is not on main's history"), (self.first, f"a newer ordinary build, of {self.delivered} (run 62)"),
                               (self.delivered[:12], "is not a commit, in full"), ("f" * 40, "could not be checked"),
                               ("--help", "could not be checked")):
            with self.subTest(reason):
                status, started, output = self.call(build.follow, commit)
                self.assertEqual((status, started), (0, []))
                self.assertIn(f"::warning::Internal testing keeps the ordinary build of {commit}, without live diagnostics: ", output)
                self.assertIn(reason, output)
                status, _, output = self.call(build.take, commit)
                self.assertEqual(status, 1)
                self.assertIn("::error::", output)
                self.assertIn(reason, output)
                self.assertEqual(self.git("status", "--porcelain"), "")

    def test_a_tag_on_an_earlier_commit_than_mains_last_delivery_is_followed(self):
        # Ship tags the night's commit after a push's delivery of a newer one: the tag's build is the newest.
        self.releases = [(62, "Release Android", self.first, True), (60, "Release Android", self.delivered, True)]
        self.assertEqual(self.call(build.follow, self.first)[1], [build.follow_command(self.first, "o/r")])

    def test_a_build_that_never_reached_internal_testing_does_not_count(self):
        newer = self.commit("android/app/src/main/Newer.kt")
        self.releases.insert(0, (63, "Release Android", newer, False))
        self.assertEqual(self.call(build.take, self.delivered)[0], 0)
        self.releases = [(61, build.DIAGNOSTICS_RUN, self.first, False)]
        self.assertIn("no ordinary build", self.call(build.take, self.delivered)[2])

    def test_a_commit_too_old_for_diagnostics_fails_clearly(self):
        self.releases = [(60, "Release Android", self.old, True)]
        status, _, output = self.call(build.take, self.old)
        self.assertEqual(status, 1)
        self.assertIn("android/app/build.gradle.kts does not read ONDO_DIAGNOSTICS_RELAY: the commit is too old", output)
        gradle = (ROOT / build.GRADLE).read_text(encoding="utf-8")
        for name in build.GRADLE_READS:
            self.assertIn(f'System.getenv("{name}")', gradle)

    def test_another_run_waiting_or_running_is_left_alone(self):
        for workflow in build.QUEUE:
            for status in ship.BUSY:
                with self.subTest(workflow=workflow, status=status):
                    _, started, output = self.call(build.follow, self.delivered, {workflow: status})
                    self.assertEqual(started, [])
                    self.assertIn(f"::warning::Internal testing keeps the ordinary build of {self.delivered}", output)
                    self.assertIn(f"a {workflow} run is waiting or running", output)

    def test_what_fails_is_said_and_turns_nothing_red(self):
        for case in ({"runs": {"play-tips.yml": None}}, {"refused": True}):
            with self.subTest(case):
                status, started, output = self.call(build.follow, self.delivered, **case)
                self.assertEqual((status, started), (0, []))
                self.assertIn("its run could not be started", output)


class MissingTests(unittest.TestCase):
    """Play catch-up starts the diagnostics build internal testing misses."""

    def missing(self, *later, refused=None):
        runs = [{"run_number": 61 + i, "display_title": title, "conclusion": conclusion,
                 "status": "completed" if conclusion else "pending"} for i, (title, conclusion) in enumerate(later)][::-1]
        runs += [{"run_number": 60, "display_title": "Release Android", "status": "completed", "head_sha": "s60"},
                 {"run_number": 59, "display_title": build.DIAGNOSTICS_RUN, "status": "completed"}]
        with mock.patch.object(build, "gh_api", return_value={"workflow_runs": runs}), \
                mock.patch.object(build, "refusal", return_value=refused), redirect_stdout(StringIO()) as output, \
                mock.patch.dict(os.environ, {"GITHUB_REPOSITORY": "o/r"}):
            found = build.missing(1060)
        self.assertEqual(bool(refused and refused in output.getvalue()), bool(refused))
        return found

    def test_two_tries_in_all_whatever_became_of_them(self):
        tried = build.DIAGNOSTICS_RUN
        self.assertEqual(self.missing(), "s60")
        self.assertEqual(self.missing(("Release Android", "failure")), "s60")
        # A green one too: internal testing still holds the ordinary build, so Google Play did not take it.
        for conclusion in ("failure", "success", "timed_out", "cancelled"):
            self.assertEqual(self.missing((tried, conclusion)), "s60", conclusion)
            self.assertIsNone(self.missing((tried, conclusion), (tried, "cancelled")), conclusion)
        self.assertIsNone(self.missing((tried, None)), "under way")

    def test_a_build_by_hand_from_a_branch_asks_for_nothing(self):
        self.assertIsNone(self.missing(refused="s60 is not on main's history"))

    def test_any_doubt_starts_nothing(self):
        with mock.patch.object(build, "gh_api", side_effect=OSError), mock.patch.dict(os.environ, {"GITHUB_REPOSITORY": "o/r"}):
            self.assertIsNone(build.missing(1060))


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
    def catch_up(self, kind: str, alpha="1054", command="main_decide") -> tuple:
        """[command] with version code 1060 waiting in internal testing: status, log, outputs."""
        tracks = [{"track": name, "releases": [{"versionCodes": [code], "status": "completed"}]}
                  for name, code in (("internal", "1060"), ("alpha", alpha))]
        output = StringIO()
        with tempfile.TemporaryDirectory() as folder:
            file = Path(folder) / "output"
            file.write_text("", encoding="utf-8")
            with mock.patch.dict(os.environ, {"PLAY_SERVICE_ACCOUNT_JSON": json.dumps({}), "GITHUB_OUTPUT": str(file)}), \
                    mock.patch.object(play_catchup.play_status, "access_token", return_value="none"), \
                    mock.patch.object(play_catchup, "read_play", return_value=(tracks, [1054, 1060])), \
                    mock.patch.object(build, "kind", return_value=kind), redirect_stdout(output):
                status = getattr(play_catchup, command)()
            return status, output.getvalue(), file.read_text(encoding="utf-8")

    def test_play_catch_up_promotes_an_ordinary_build_only_and_stays_quiet(self):
        with mock.patch.object(build, "missing", return_value=None):
            self.assertEqual(self.catch_up(build.ORDINARY)[2], "version_code=1060\n")
        for kind, said in ((build.DIAGNOSTICS, "has the newest ordinary build"), (build.UNKNOWN, "1060 is not promoted")):
            with self.subTest(kind):
                status, output, written = self.catch_up(kind)
                self.assertEqual((status, written), (0, ""))
                self.assertNotIn("::", output)
                self.assertIn(said, output)

    def test_play_catch_up_asks_for_the_missing_build(self):
        with mock.patch.object(build, "missing", return_value="sha"):
            # The job waits for that promotion.
            self.assertEqual(self.catch_up(build.ORDINARY)[2], "version_code=1060\ndiagnostics_commit=sha\n")
            self.assertEqual(self.catch_up(build.ORDINARY, alpha="1060")[2], "diagnostics_commit=sha\n")
            for kind in (build.DIAGNOSTICS, build.UNKNOWN):
                self.assertEqual(self.catch_up(kind, alpha="1060")[2], "")
        with mock.patch.object(build, "missing", return_value=None):
            self.assertEqual(self.catch_up(build.ORDINARY, alpha="1060")[2], "")

    def test_no_build_with_diagnostics_while_an_ordinary_one_waits(self):
        for kind, alpha, status in ((build.ORDINARY, "1054", 1), (build.UNKNOWN, "1054", 1), (build.DIAGNOSTICS, "1054", 0),
                                    (build.ORDINARY, "1060", 0)):
            found, output, _ = self.catch_up(kind, alpha, "main_guard")
            self.assertEqual(found, status, (kind, alpha))
            self.assertEqual("::error::Version code 1060 waits for closed testing" in output, status == 1)
        guard = step("No ordinary build waits for closed testing")
        self.assertIn("if: env.DIAGNOSTICS == 'true'", guard)
        self.assertIn("play_catchup.py guard", guard)
        self.assertLess(RELEASE.index("name: No ordinary build waits"), RELEASE.index("name: Signed release bundle"))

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
