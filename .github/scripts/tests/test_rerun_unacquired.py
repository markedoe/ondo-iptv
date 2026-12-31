"""rerun_unacquired.py starts again only a run whose red jobs never got a runner, and only once; and main's newest commit
always gets its TestFlight edition, without ever submitting anything for App Review.

Run: python3 -m unittest discover -s .github/scripts/tests
"""
import contextlib
import importlib.util
import io
import re
import unittest
from datetime import datetime, timedelta, timezone
from pathlib import Path
from types import SimpleNamespace
from unittest import mock

SCRIPTS = Path(__file__).resolve().parents[1]
WORKFLOWS = SCRIPTS.parent / "workflows"
spec = importlib.util.spec_from_file_location("rerun_unacquired", SCRIPTS / "rerun_unacquired.py")
rerun = importlib.util.module_from_spec(spec)
spec.loader.exec_module(rerun)

GITHUB = "The job was not acquired by Runner of type hosted even after multiple attempts"


def job(name, conclusion, runner="", steps=(), job_id=1):
    return {"id": job_id, "name": name, "conclusion": conclusion, "runner_name": runner, "steps": list(steps)}


# The run of 28 December 2026: the macOS build passed, the iPhone tests waited 15 min and were never given a runner.
DECEMBER = [
    job("What to run", "success", "GitHub Actions 1", [{"name": "Heavy jobs needed"}], 1),
    job("Build iOS + macOS (Debug, App Store edition)", "success", "GitHub Actions 2", [{"name": "Xcode"}], 2),
    job("App tests — unit + UI (iPhone simulator)", "cancelled", job_id=3),
]
ANNOTATIONS = {3: [{"message": GITHUB}, {"message": "Due to capacity constraints, jobs targeting macOS arm64 runners may experience longer queue times."}]}


def annotations_of(item):
    return ANNOTATIONS.get(item["id"], [])


class RerunUnacquiredTest(unittest.TestCase):
    def test_a_job_never_given_a_runner_starts_the_run_again(self):
        again, why = rerun.decide({"run_attempt": 1, "conclusion": "failure"}, DECEMBER, annotations_of)
        self.assertTrue(again, why)
        self.assertIn("App tests", why)

    def test_the_night_with_its_screenshots_job_skipped(self):
        # The night's case: the UI tests never got a runner, so the screenshots they make are not published (that job is
        # skipped, not failed for want of them), and the run is started again.
        night = DECEMBER + [job("Publish screenshots to the ci-screenshots branch", "skipped", job_id=6)]
        self.assertTrue(rerun.decide({"run_attempt": 1, "conclusion": "failure"}, night, annotations_of)[0])

    def test_android_parts_never_given_a_runner(self):
        # Both parts cancelled before a runner: the job that proves them is skipped, the publishing jobs after it too.
        parts = [
            job("What to run", "success", "GitHub Actions 1", [{"name": "Heavy jobs needed"}], 1),
            job("App — unit, Compose and screenshot tests (listed)", "cancelled", job_id=3),
            job("App — unit, Compose and screenshot tests (rest)", "cancelled", job_id=4),
            job("App — unit, Compose and screenshot tests", "skipped", job_id=5),
            job("Publish screenshots to the android-screenshots branch", "skipped", job_id=6),
        ]
        again, why = rerun.decide({"run_attempt": 1, "conclusion": "failure"}, parts,
                                  lambda item: [{"message": GITHUB}] if item["id"] in (3, 4) else [])
        self.assertTrue(again, why)

    def test_jobs_after_a_long_job_skip_when_it_never_ran(self):
        # A job that runs whatever its long job did (always(), !cancelled()) would fail for want of what that job
        # makes, and that failure would keep the run from being started again: it runs only when the long job ran.
        for file, jobs in (("ci.yml", {"publish-screenshots": "ui-tests"}), ("android.yml", {"app-tests": "app-tests-part"})):
            text = (WORKFLOWS / file).read_text(encoding="utf-8")
            for name, producer in jobs.items():
                block = text[text.index(f"\n  {name}:\n"):]
                block = block[:block.index("\n    steps:")]
                condition = next(line for line in block.splitlines() if line.startswith("    if: "))
                with self.subTest(file=file, job=name):
                    self.assertTrue(f"needs.{producer}.result != 'cancelled'" in condition or
                                    (f"needs.{producer}.result == 'success'" in condition and
                                     f"needs.{producer}.result == 'failure'" in condition), condition)

    def test_only_once(self):
        again, _ = rerun.decide({"run_attempt": 2, "conclusion": "failure"}, DECEMBER, annotations_of)
        self.assertFalse(again)

    def test_a_job_that_really_failed_is_never_started_again(self):
        failed = DECEMBER + [job("Lint + IPTVCore tests (Linux)", "failure", "GitHub Actions 3", [{"name": "Tests"}], 4)]
        again, why = rerun.decide({"run_attempt": 1, "conclusion": "failure"}, failed, annotations_of)
        self.assertFalse(again)
        self.assertIn("Lint", why)

    def test_a_job_cancelled_by_a_newer_run_is_not_one(self):
        # Cancelled before a runner too, but by the concurrency group: GitHub's message is another one.
        cancelled = [job("App tests — unit + UI (iPhone simulator)", "cancelled", job_id=5)]
        again, _ = rerun.decide({"run_attempt": 1, "conclusion": "cancelled"}, cancelled,
                                lambda _: [{"message": "Canceling since a higher priority waiting request for 'ci' exists"}])
        self.assertFalse(again)

    def test_a_job_that_had_a_runner_is_not_one(self):
        self.assertFalse(rerun.unacquired(job("x", "cancelled", "GitHub Actions 9"), [{"message": GITHUB}]))
        self.assertFalse(rerun.unacquired(job("x", "cancelled", steps=[{"name": "Xcode"}]), [{"message": GITHUB}]))

    def test_a_green_run_is_left_alone(self):
        self.assertFalse(rerun.decide({"run_attempt": 1, "conclusion": "success"}, DECEMBER, annotations_of)[0])

    def test_the_workflow_watches_the_long_tests_only_and_never_a_pull_request(self):
        workflow = (WORKFLOWS / "rerun-unacquired.yml").read_text(encoding="utf-8")
        self.assertIn("workflows: [CI, Android, Release]", workflow)
        # A Release run (a tag's among them) never goes through the general rule.
        self.assertIn("!startsWith(github.event.workflow_run.path, '.github/workflows/release.yml')", workflow)
        self.assertIn("github.event.workflow_run.run_attempt == 1", workflow)
        self.assertIn("github.event.workflow_run.event != 'pull_request'", workflow)
        # The default branch's script, never the code of the run it looks at.
        self.assertNotIn("head_sha", workflow)

    def test_a_release_run_is_never_started_again_by_the_general_rule(self):
        run = {"run_attempt": 1, "conclusion": "failure", "path": ".github/workflows/release.yml"}
        self.assertFalse(rerun.decide(run, DECEMBER, annotations_of)[0])


NOW = datetime(2026, 12, 31, 12, 0, tzinfo=timezone.utc)
DELIVERY = "Release: builds, testflight edition, external testers"
REVIEW = "Release: release, for App Review"


def ago(hours: float) -> str:
    return (NOW - timedelta(hours=hours)).strftime("%Y-%m-%dT%H:%M:%SZ")


def release(ident, hours, conclusion="success", sha="new", title=DELIVERY, status="completed", attempt=1, branch="main",
            event="workflow_dispatch"):
    return {"id": ident, "status": status, "conclusion": conclusion, "head_sha": sha, "display_title": title,
            "run_attempt": attempt, "head_branch": branch, "event": event, "updated_at": ago(hours)}


def push(sha, hours, conclusion="success"):
    return {"head_sha": sha, "conclusion": conclusion, "updated_at": ago(hours)}


# The jobs of run 52871743867: the delivery was cancelled without a runner, everything after it skipped.
LOST = [job("Long tests passed on this commit", "success", "GitHub Actions 1", [{"name": "Set up job"}], 1),
        job(rerun.DELIVERY_JOB, "cancelled", job_id=3),
        job("App Store screenshots", "skipped", job_id=4), job("External testers", "skipped", job_id=5)]
START = ("start", True)


class TestFlightDeliveryTest(unittest.TestCase):
    """`testflight`: main's newest commit ("new"; "new docs" ships the same app) gets its TestFlight edition."""

    def decide(self, runs, jobs=LOST, pushes=None, head="new"):
        pushes = [push("new", 9)] if pushes is None else pushes
        return rerun.testflight(runs, pushes, head, lambda a, b: a.split()[0] == b.split()[0], lambda run: jobs,
                                annotations_of, NOW)

    def test_a_delivery_never_given_a_runner_is_started_again_once(self):
        lost = release(7, 1, "failure")
        self.assertEqual(self.decide([lost, release(6, 9, sha="old")])[0], ("rerun", 7))
        self.assertEqual(self.decide([lost], head="new docs")[0], ("rerun", 7))
        # The second attempt too: that run never again, a new delivery only hours later.
        self.assertIsNone(self.decide([release(7, 1, "failure", attempt=2)])[0])
        self.assertEqual(self.decide([release(7, 7, "failure", attempt=2)])[0], START)

    def test_never_after_a_job_that_ran_a_step(self):
        ran = [LOST[0], job(rerun.DELIVERY_JOB, "failure", "GitHub Actions 2", [{"name": "Core tests"}], 3)]
        lost_later = [LOST[0], job(rerun.DELIVERY_JOB, "cancelled", steps=[{"name": "Xcode"}], job_id=3)]
        other = LOST + [job("Something else", "failure", "GitHub Actions 2", [{"name": "x"}], 8)]
        by_hand = [LOST[0], job(rerun.DELIVERY_JOB, "cancelled", job_id=9)]  # no message of GitHub's: someone cancelled it
        for jobs in (ran, lost_later, other, by_hand):
            with self.subTest(jobs=jobs):
                self.assertIsNone(self.decide([release(7, 50, "failure")], jobs)[0])

    def test_never_while_a_release_waits_or_runs(self):
        for status in ("queued", "pending", "waiting", "requested", "in_progress"):
            for title in (DELIVERY, REVIEW, "Release: status, testflight edition"):
                with self.subTest(status=status, title=title):
                    self.assertIsNone(self.decide([release(8, 0, None, title=title, status=status),
                                                   release(7, 1, "failure")])[0])

    def test_a_run_that_submits_for_app_review_is_never_started_again(self):
        for title in (REVIEW, "Release: submit, for App Review", "Release: v2.3.1, for App Review", "Release: release",
                      "Release: all, testflight edition", "Release: builds, app-store edition", "Release"):
            for branch, event in (("main", "workflow_dispatch"), ("v2.3.1", "workflow_dispatch"), ("v2.3.1", "push")):
                with self.subTest(title=title, branch=branch):
                    action, _ = self.decide([release(7, 1, "failure", title=title, branch=branch, event=event)])
                    self.assertNotEqual((action or ("",))[0], "rerun")
        # A tag's TestFlight edition again: that run never, main's delivery instead.
        self.assertEqual(self.decide([release(7, 1, "failure", branch="v2.3.1")])[0], START)

    def test_a_newer_delivery_makes_the_older_one_useless(self):
        self.assertIsNone(self.decide([release(8, 1), release(7, 2, "failure", sha="old")])[0])
        self.assertIsNone(self.decide([release(8, 1, "failure"), release(7, 2, "failure", sha="old")],
                                      [job(rerun.DELIVERY_JOB, "failure", "GitHub Actions 2", [{"name": "x"}])])[0])

    def test_a_push_held_back_by_a_waiting_run_is_delivered_after_it(self):
        self.assertEqual(self.decide([release(7, 1, sha="old")])[0], START)
        # Its CI passed just now: Deliver sends it. Not passed: nothing.
        self.assertIsNone(self.decide([release(7, 1, sha="old")], pushes=[push("new", 0.1)])[0])
        self.assertIsNone(self.decide([release(7, 1, sha="old")], pushes=[push("old", 9)])[0])
        self.assertIsNone(self.decide([release(7, 1, sha="old")], pushes=[push("new", 9, "failure")])[0])
        # A later push that ships the same app does not start the wait again.
        self.assertEqual(self.decide([release(7, 1, sha="old")], pushes=[push("new docs", 0.1), push("new", 9)])[0], START)

    def test_a_revert_is_judged_by_its_own_push(self):
        # main is back to an app whose CI passed long ago: only the revert's push counts, and Deliver sends it.
        pushes = [push("new revert", 0.1), push("old", 5), push("new", 9)]
        self.assertIsNone(self.decide([release(7, 1, sha="old")], pushes=pushes, head="new revert")[0])

    def test_a_delivery_pushed_out_while_it_waited_does_not_count(self):
        # Cancelled in the queue by a newer waiting run (an App Review release, a status): it delivered nothing.
        pushed_out = [release(9, 1, title="Release: status, testflight edition"), release(8, 2, "cancelled"),
                      release(7, 5, sha="old")]
        for jobs in ([], [job("Long tests passed on this commit", "cancelled")]):
            self.assertEqual(self.decide(pushed_out, jobs)[0], START)

    def test_a_run_whose_first_job_never_got_a_runner_waits_six_hours(self):
        # Nothing of it ran either, but runners are short: not started at once, over and over.
        jobs = [job("Long tests passed on this commit", "cancelled", job_id=3), job(rerun.DELIVERY_JOB, "skipped", job_id=4)]
        self.assertIsNone(self.decide([release(7, 1, "cancelled"), release(6, 9, sha="old")], jobs)[0])
        self.assertEqual(self.decide([release(7, 7, "cancelled"), release(6, 9, sha="old")], jobs)[0], START)

    def test_only_main_and_version_tags_count(self):
        # A Release run by hand on a branch says nothing about main's newest commit.
        self.assertEqual(self.decide([release(8, 1, branch="claude/x"), release(7, 5, sha="old")])[0], START)
        self.assertEqual(self.decide([release(8, 1, title=REVIEW, branch="claude/x"), release(7, 5, "failure")])[0], ("rerun", 7))

    def test_a_missing_commit_is_not_the_same_app(self):
        with mock.patch.object(rerun.subprocess, "run", lambda *_, **__: SimpleNamespace(returncode=128)):
            self.assertFalse(rerun.ships_the_same("gone", "new"))

    def test_the_testflight_edition_follows_a_release_for_app_review(self):
        # "TestFlight edition again" held back by a run that delivered nothing. The same code already went to App Review:
        # no external testers.
        review = release(8, 2, title=REVIEW, branch="v2.3.1")
        status = release(9, 1, title="Release: status, testflight edition")
        self.assertEqual(self.decide([status, review, release(7, 9)])[0], ("start", False))
        # Held back by a push's delivery that then never got a runner (30 December 2026).
        self.assertEqual(self.decide([release(9, 1, "failure"), review, release(7, 9)])[0], ("rerun", 9))
        self.assertIsNone(self.decide([release(9, 1), review])[0])

    def test_what_is_started(self):
        moved, closed = "moved", "closed"
        for runs, busy_later, expected in (
                ([release(7, 1, "failure")], moved, None),
                ([release(7, 1, sha="old")], moved, None),
                ([release(7, 1, "failure")], closed, None),
                ([release(7, 1, sha="old")], closed, None),
                ([release(7, 1, "failure")], False, "gh api --method POST repos/o/r/actions/runs/7/rerun-failed-jobs"),
                ([release(7, 1, sha="old")], False, "gh workflow run release.yml --repo o/r --ref main -f target=builds "
                                                    "-f edition=testflight -f external=true"),
                ([release(7, 1, "failure")], True, None)):
            started, reads = [], []

            def run(command, **_):
                text = " ".join(command)
                if command[:2] == ["git", "rev-parse"]:
                    return SimpleNamespace(stdout="new\n", returncode=0)
                if command[0] == "git":
                    return SimpleNamespace(returncode=0 if command[3] == command[4] else 1)
                if "POST" in command or command[1] == "workflow":
                    started.append(text)
                    return SimpleNamespace(stdout="", returncode=0)
                if "release.yml/runs" in text:
                    reads.append(text)
                    late = [release(9, 0, None, title=REVIEW, status="queued")] if busy_later is True and len(reads) > 1 else []
                    answer = {"workflow_runs": late + runs}
                elif "ci.yml/runs" in text:
                    answer = {"workflow_runs": [push("new", 9)]}
                elif "commits/main" in text:
                    answer = {"sha": "newer" if busy_later == moved else "new"}
                elif "/jobs" in text:
                    answer = {"jobs": LOST}
                else:
                    answer = [{"message": GITHUB}]
                return SimpleNamespace(stdout=rerun.json.dumps(answer), returncode=0)

            with self.subTest(expected=expected, change=busy_later), \
                    mock.patch.object(rerun, "closed_train", lambda: "Bump the version" if busy_later == closed else None), \
                    mock.patch.object(rerun.subprocess, "run", run), \
                    mock.patch.dict(rerun.os.environ, {"GITHUB_REPOSITORY": "o/r"}), \
                    contextlib.redirect_stdout(io.StringIO()):
                self.assertEqual(rerun.main(["x", "testflight"]), 0)
                self.assertEqual(started, [expected] if expected else [])

    def test_the_titles_release_yml_gives(self):
        text = (WORKFLOWS / "release.yml").read_text(encoding="utf-8")
        template = re.search(r'^run-name: "(.*)"$', text, re.MULTILINE).group(1)

        def title(event="workflow_dispatch", target="", edition="testflight", submit=False, external=False):
            names = {"github": SimpleNamespace(event_name=event, ref_name="v2.3.1"), "format": str.format,
                     "inputs": SimpleNamespace(target=target, edition=edition, submit=submit, external=external)}
            # GitHub's && and || give an operand back, as Python's and / or do.
            return re.sub(r"\$\{\{(.*?)\}\}", lambda found: str(eval(  # noqa: S307 - this repository's own text
                found.group(1).strip().replace("&&", " and ").replace("||", " or "), names)), template)

        self.assertEqual({title(target="builds"), title(target="builds", external=True)}, set(rerun.DELIVERY_TITLES))
        self.assertEqual(title("push", edition=""), "Release: v2.3.1, for App Review")
        for given in (title(target="release", submit=True), title(target="submit")):
            self.assertTrue(given.endswith(rerun.REVIEW_TITLE_END), given)
        self.assertEqual(title(target="release"), "Release: release")
        for target in ("all", "ios", "mac", "metadata", "release", "submit", "status", "withdraw-ios"):
            for submit in (False, True):
                self.assertNotIn(title(target=target, submit=submit), rerun.DELIVERY_TITLES)
        self.assertNotIn(title(target="builds", edition="app-store"), rerun.DELIVERY_TITLES)


if __name__ == "__main__":
    unittest.main()
