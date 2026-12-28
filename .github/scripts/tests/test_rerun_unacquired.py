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
