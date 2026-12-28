"""rerun_unacquired.py starts again only a run whose red jobs never got a runner, and only once.

Run: python3 -m unittest discover -s .github/scripts/tests
"""
import importlib.util
import unittest
from pathlib import Path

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
        self.assertIn("workflows: [CI, Android]", workflow)
        self.assertIn("github.event.workflow_run.run_attempt == 1", workflow)
        self.assertIn("github.event.workflow_run.event != 'pull_request'", workflow)
        # The default branch's script, never the code of the run it looks at.
        self.assertNotIn("head_sha", workflow)


if __name__ == "__main__":
    unittest.main()
