"""Starts again, once, what GitHub never gave a runner: the jobs of a CI or Android run, and a push's TestFlight delivery
(rerun-unacquired.yml).

GitHub's macOS arm64 runners are sometimes short: a job waits, then GitHub cancels it with "The job was not acquired by
Runner of type hosted even after multiple attempts". Nothing of the job ran (no runner, no step), so the run tells
nothing about the commit, yet it is red: the night's run then holds Ship back a whole day (ship.py).

Such a run is started again once (its failed and cancelled jobs, `rerun-failed-jobs`), and only when every job that
failed or was cancelled is one of these: a run with a job that really failed is left as it is, so no test is ever
tried again. A run already started again (attempt 2 or more) is never started again here.

A Release run (release.yml) is never judged alone: some submit to App Review. `testflight` looks at the whole release
queue instead, after any CI, Android or Release run, and leaves main's newest commit with its TestFlight edition:
  - a Release run waits or runs: nothing (whatever ends it leads back here), so no waiting run is ever pushed out;
  - the last delivery was of what main ships, and no release for App Review came after it: nothing when it passed; when
    its delivery job never got a runner, its first attempt is started again, once; when the second one never got a
    runner either, a new delivery starts once START_AGAIN_AFTER has passed; any other failure is a human's;
  - otherwise (Deliver or release.yml's job "TestFlight edition again" held back because a run was waiting, or a release
    for App Review came after it) a new delivery starts, once the push's CI passed;
  - whatever it would start, nothing starts when Apple has closed the version main carries (ship.py, closed_trains).
Only a run on main whose title (release.yml, run-name) says it is a TestFlight delivery is ever started again, and a new
one is always target builds, edition testflight: neither can submit anything for App Review.

Usage: rerun_unacquired.py RUN_ID | testflight   (GH_TOKEN, GITHUB_REPOSITORY)
"""
import importlib.util
import json
import os
import subprocess
import sys
from datetime import datetime, timedelta, timezone
from pathlib import Path

RELEASE = ".github/workflows/release.yml"
# release.yml's run-name for a TestFlight delivery (target builds, edition testflight), and the end of the title of a
# run that submits for App Review. A title that says neither (an older run's too) is never started again.
DELIVERY_TITLES = ("Release: builds, testflight edition", "Release: builds, testflight edition, external testers")
REVIEW_TITLE_END = ", for App Review"
DELIVERY_JOB = "TestFlight / App Store Connect"
# What the Apple apps ship, as deliver.yml gives it to git diff (ship.py uses it too; test_ship.py compares the two).
APPLE_PATHS = "App Packages :(exclude)Packages/*/Tests/* project.yml fastlane/Fastfile Gemfile Gemfile.lock"
# A push whose CI has just passed is Deliver's to send.
DELIVER_FIRST = timedelta(minutes=15)
START_AGAIN_AFTER = timedelta(hours=6)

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
    if (run.get("path") or "").startswith(RELEASE):
        return False, "a Release run: only `testflight` decides"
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


def when(run: dict) -> datetime:
    return datetime.fromisoformat(run["updated_at"].replace("Z", "+00:00"))


def delivery_unacquired(run: dict, jobs: list, annotations_of) -> bool:
    """Whether the TestFlight delivery [run] failed only because its delivery job never got a runner."""
    red = [job for job in jobs if job.get("conclusion") in ("failure", "cancelled", "timed_out")]
    return run.get("conclusion") in ("failure", "cancelled") and [job.get("name") for job in red] == [DELIVERY_JOB] \
        and unacquired(red[0], annotations_of(red[0]))


def nothing_ran(run: dict, jobs: list) -> bool:
    return run.get("conclusion") == "cancelled" and not any(job.get("steps") for job in jobs)


def never_started(run: dict, jobs: list, annotations_of) -> bool:
    """A run cancelled while it waited in the release queue (a newer one took its place): none of its jobs ran, and not
    for want of a runner."""
    return nothing_ran(run, jobs) and not any(unacquired(job, annotations_of(job)) for job in jobs)


def passed_push(pushes: list, head: str, ships_the_same, now: datetime) -> bool:
    """Whether the newest push that changed what the apps ship is [head]'s app, its CI (or that of a later push of the
    same app) passed long enough ago for Deliver to have sent it. [pushes]: newest first, whatever their conclusion."""
    for push in pushes:
        if not ships_the_same(push["head_sha"], head):
            return False
        if push.get("conclusion") == "success" and now - when(push) >= DELIVER_FIRST:
            return True
    return False


def testflight(runs: list, pushes: list, head: str, ships_the_same, jobs_of, annotations_of, now: datetime) -> tuple:
    """(what to do, why) for the TestFlight edition of main's newest commit [head]: None, ("rerun", run id) or ("start",
    whether the external testers get their build too). [runs]: Release's runs; [pushes]: CI's runs of pushes to main,
    newest first; `ships_the_same(a, b)`: whether two commits ship the same Apple app."""
    if any(run.get("status") != "completed" for run in runs):
        return None, "a Release run waits or runs: its end leads back here"
    # One release runs at a time: the order they ended in is the order of their builds.
    ended = sorted((run for run in runs if run.get("head_branch") == "main" or
                    (run.get("head_branch") or "").startswith("v")), key=when)
    last = next((run for run in reversed(ended) if run.get("display_title") in DELIVERY_TITLES and
                 not (run.get("conclusion") == "cancelled" and never_started(run, jobs_of(run), annotations_of))), None)
    review = next((run for run in reversed(ended) if run.get("conclusion") == "success" and
                   (run.get("display_title") or "").endswith(REVIEW_TITLE_END)), None)
    if last and ships_the_same(last["head_sha"], head) and not (review and when(review) > when(last)):
        name = f"Release run {last['id']}"
        if last.get("conclusion") == "success":
            return None, f"{name} delivered what main ships"
        jobs = jobs_of(last)
        lost = delivery_unacquired(last, jobs, annotations_of)
        if not lost and not nothing_ran(last, jobs):
            return None, f"{name} ended {last.get('conclusion')}, not for want of a runner: a human looks"
        if lost and last.get("run_attempt") == 1 and last.get("head_branch") == "main" and last.get("event") == "workflow_dispatch":
            return ("rerun", last["id"]), f"{name} was never given a runner"
        if last.get("head_branch") == "main" and now - when(last) < START_AGAIN_AFTER:
            return None, f"{name} was never given a runner: a new delivery starts later"
        why = f"{name} was never given a runner"
    else:
        why = "main's newest commit has no TestFlight edition build after the last release"
    if not passed_push(pushes, head, ships_the_same, now):
        return None, f"{why}, but its CI has not passed, or only just (Deliver sends it)"
    # The code of a release for App Review: its App Store edition already went to App Review, not to external testers.
    return ("start", not (review and ships_the_same(review["head_sha"], head))), why


def ships_the_same(one: str, other: str) -> bool:
    if one == other:
        return True
    # A commit git does not have (a branch rewritten since) is not the same app.
    return subprocess.run(["git", "diff", "--quiet", one, other, "--", *APPLE_PATHS.split()]).returncode == 0


def closed_train():
    """Why Apple would refuse every build of the version main carries, or None (ship.py, which loads this file)."""
    spec = importlib.util.spec_from_file_location("ship", Path(__file__).resolve().parent / "ship.py")
    ship = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(ship)
    return ship.main_train()


def deliver_testflight(repository: str) -> int:
    base = f"repos/{repository}/actions"

    def release_runs() -> list:
        return gh_api(f"{base}/workflows/release.yml/runs?per_page=100")["workflow_runs"]

    head = subprocess.run(["git", "rev-parse", "HEAD"], check=True, capture_output=True, text=True).stdout.strip()
    action, why = testflight(
        release_runs(), gh_api(f"{base}/workflows/ci.yml/runs?event=push&branch=main&per_page=50")["workflow_runs"],
        head, ships_the_same, lambda run: gh_api(f"{base}/runs/{run['id']}/jobs?per_page=100")["jobs"],
        lambda job: gh_api(f"repos/{repository}/check-runs/{job['id']}/annotations") or [], datetime.now(timezone.utc))
    closed = closed_train() if action else None
    if closed:
        print(f"::warning::{closed}")
        return 0
    # Read again just before acting: a release may have started, or main moved, meanwhile.
    if action and any(run.get("status") != "completed" for run in release_runs()):
        action, why = None, "a Release run has just started: its end leads back here"
    if action and gh_api(f"repos/{repository}/commits/main")["sha"] != head:
        action, why = None, "main has just moved: the next run that ends decides for its new commit"
    if not action:
        print(f"TestFlight: nothing to start: {why}")
        return 0
    kind, value = action
    if kind == "rerun":
        gh_api(f"{base}/runs/{value}/rerun-failed-jobs", method="POST")
        print(f"::warning::Release run {value} started again: {why}")
        return 0
    command = ["gh", "workflow", "run", "release.yml", "--repo", repository, "--ref", "main",
               "-f", "target=builds", "-f", "edition=testflight"]
    subprocess.run(command + (["-f", "external=true"] if value else []), check=True)
    print(f"::warning::A TestFlight delivery of main ({head}) started: {why}")
    return 0


def main(argv: list) -> int:
    if len(argv) != 2:
        print(__doc__, file=sys.stderr)
        return 2
    repository = os.environ["GITHUB_REPOSITORY"]
    if argv[1] == "testflight":
        return deliver_testflight(repository)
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
