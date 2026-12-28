"""Starts again, once, the jobs of a CI or Android run that GitHub never gave a runner (rerun-unacquired.yml).

GitHub's macOS arm64 runners are sometimes short: a job waits, then GitHub cancels it with "The job was not acquired by
Runner of type hosted even after multiple attempts". Nothing of the job ran (no runner, no step), so the run tells
nothing about the commit, yet it is red: the night's run then holds Ship back a whole day (ship.py).

Such a run is started again once (its failed and cancelled jobs, `rerun-failed-jobs`), and only when every job that
failed or was cancelled is one of these: a run with a job that really failed is left as it is, so no test is ever
tried again. A run already started again (attempt 2 or more) is never started again here.

Usage: rerun_unacquired.py RUN_ID   (GH_TOKEN, GITHUB_REPOSITORY)
"""
import json
import os
import subprocess
import sys

NOT_ACQUIRED = "was not acquired by Runner"


def gh_api(path: str, method: str = "GET"):
    out = subprocess.run(["gh", "api", "--method", method, path], check=True, capture_output=True, text=True).stdout
    return json.loads(out) if out.strip() else None


def unacquired(job: dict, annotations: list) -> bool:
    """A job GitHub cancelled without ever giving it a runner: no runner, no step, GitHub's message."""
    if job.get("conclusion") not in ("cancelled", "failure"):
        return False
    if job.get("runner_name") or job.get("steps"):
        return False
    return any(NOT_ACQUIRED in (annotation.get("message") or "") for annotation in annotations)


def decide(run: dict, jobs: list, annotations_of) -> tuple:
    """(whether to start the run again, why). `annotations_of(job)` gives a job's annotations."""
    if run.get("run_attempt", 1) != 1:
        return False, f"attempt {run.get('run_attempt')}: started again once already"
    if run.get("conclusion") not in ("failure", "cancelled"):
        return False, f"concluded {run.get('conclusion')}"
    red = [job for job in jobs if job.get("conclusion") in ("failure", "cancelled", "timed_out")]
    if not red:
        return False, "no failed or cancelled job"
    others = [job["name"] for job in red if not unacquired(job, annotations_of(job))]
    if others:
        return False, "a job failed or was cancelled for another reason: " + ", ".join(others)
    return True, "never given a runner: " + ", ".join(job["name"] for job in red)


def main(argv: list) -> int:
    if len(argv) != 2:
        print(__doc__, file=sys.stderr)
        return 2
    repository = os.environ["GITHUB_REPOSITORY"]
    run_id = argv[1]
    run = gh_api(f"repos/{repository}/actions/runs/{run_id}")
    jobs = gh_api(f"repos/{repository}/actions/runs/{run_id}/jobs?per_page=100")["jobs"]

    def annotations_of(job: dict) -> list:
        return gh_api(f"repos/{repository}/check-runs/{job['id']}/annotations") or []

    again, why = decide(run, jobs, annotations_of)
    print(f"Run {run_id} ({run.get('name')}, attempt {run.get('run_attempt')}): {why}")
    summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if again:
        gh_api(f"repos/{repository}/actions/runs/{run_id}/rerun-failed-jobs", method="POST")
        print(f"::warning::{run.get('name')} run {run_id} started again: {why}")
    if summary:
        with open(summary, "a", encoding="utf-8") as out:
            out.write(f"### {run.get('name')} run {run_id}: {'started again' if again else 'left as it is'}\n\n{why}\n")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
