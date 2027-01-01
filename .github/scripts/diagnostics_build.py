#!/usr/bin/env python3
"""Keeps a build with live diagnostics in internal testing (docs/DIAGNOSTICS.md), and gives internal testing one after
each ordinary build. No script or workflow promotes it.

Release Android makes one only when it is started with diagnostics on, and names that run DIAGNOSTICS_RUN (its
run-name). Google Play does not know, but the version code tells: 1000 + the number of the run that built it. A run that
cannot be found or read is no proof that the build is an ordinary one, so its build is not promoted either.

    diagnostics_build.py VERSION_CODE     exit 0 for an ordinary build, else 1 with the reason
    diagnostics_build.py follow COMMIT    starts the diagnostics run of COMMIT, the ordinary build internal testing has
                                          just received, or warns why not; in a checkout of main with its whole history

Needs gh, GH_TOKEN (actions: read; write for follow) and GITHUB_REPOSITORY. The Fastfile's promote lane runs the first
before every promotion, Release Android's last job the second; play_catchup.py and ship.py read this file too.
"""
import json
import os
import subprocess
import sys

DIAGNOSTICS_RUN = "Release Android with diagnostics"
# release-android.yml: ANDROID_VERSION_CODE=$((1000 + GITHUB_RUN_NUMBER)) (test_diagnostics_build.py checks both).
VERSION_CODE_BASE = 1000
# The step that offers an internal build to closed testing: it runs only once Google Play took an ordinary one.
CLOSED_TESTING_STEP = "Closed testing"
# What the Android app ships and the workflows whose waiting run a new one of the release-android group would replace, as
# deliver.yml has them (test_diagnostics_build.py compares).
ANDROID_PATHS = "android :(exclude)android/*/src/test/*"
QUEUE = ("release-android.yml", "promote-android.yml", "play-status.yml", "play-images.yml", "play-tips.yml")
WAITING = {"queued", "pending", "waiting", "requested"}

ORDINARY, DIAGNOSTICS, UNKNOWN = "ordinary", "diagnostics", "unknown"
REASONS = {DIAGNOSTICS: "it was built with live diagnostics, for internal testing only",
           UNKNOWN: "the Release Android run that built it could not be read, so it may have live diagnostics"}


def gh_api(path: str):
    return json.loads(subprocess.run(["gh", "api", path], check=True, capture_output=True, text=True).stdout)


def run_of(number: int):
    """The Release Android run number [number], or None. GitHub lists the newest first."""
    page = 1
    while True:
        runs = gh_api(f"repos/{os.environ['GITHUB_REPOSITORY']}/actions/workflows/release-android.yml/runs"
                      f"?per_page=100&page={page}")["workflow_runs"]
        for run in runs:
            if run["run_number"] == number:
                return run
        if not runs or runs[-1]["run_number"] < number:
            return None
        page += 1


def kind(version_code) -> str:
    """ORDINARY, DIAGNOSTICS or UNKNOWN."""
    try:
        run = run_of(int(version_code) - VERSION_CODE_BASE)
        title = run["display_title"] if run else None
    except (subprocess.CalledProcessError, OSError, ValueError, KeyError, TypeError):
        return UNKNOWN
    if not title:
        return UNKNOWN
    return DIAGNOSTICS if title.strip() == DIAGNOSTICS_RUN else ORDINARY


def reached_internal(version_code):
    """Whether Google Play took this ordinary build in internal testing, which may hold a newer one since: its run went
    on to the closed testing step. None when GitHub does not say."""
    try:
        run = run_of(int(version_code) - VERSION_CODE_BASE)
        jobs = gh_api(f"repos/{os.environ['GITHUB_REPOSITORY']}/actions/runs/{run['id']}/jobs?per_page=100")["jobs"]
        return any(step["name"] == CLOSED_TESTING_STEP and step["conclusion"] not in (None, "skipped")
                   for job in jobs for step in job.get("steps") or [])
    except (subprocess.CalledProcessError, OSError, ValueError, KeyError, TypeError):
        return None


def git(*args: str) -> str:
    return subprocess.run(["git", *args], check=True, capture_output=True, text=True).stdout.strip()


def follow_command(commit: str, repository: str) -> list:
    return ["gh", "workflow", "run", "release-android.yml", "--repo", repository, "--ref", "main", "-f", "track=internal",
            "-f", "status=completed", "-f", "listing=skip", "-f", "diagnostics=true", "-f", f"commit={commit}"]


def follow(commit: str) -> int:
    """Starts the diagnostics run of [commit], from main: the relay's address is given to a branch's run only. Never
    fails: the ordinary build is delivered, and a red run on a tag would call a human (ship.py)."""
    repository = os.environ["GITHUB_REPOSITORY"]

    def without(reason: str) -> int:
        print(f"::warning::Internal testing keeps the ordinary build of {commit}, without live diagnostics: {reason}", flush=True)
        return 0

    try:
        main_commit = git("rev-parse", "HEAD")
        changed = git("diff", "--name-only", commit, main_commit, "--", *ANDROID_PATHS.split()).splitlines()
        if changed:
            return without(f"main is now at {main_commit}, another Android app ({len(changed)} files such as {changed[0]}), "
                           "and no other commit is built in its place. The next Android delivery brings one.")
        # GitHub keeps one waiting run per group and a new one cancels it.
        for workflow in QUEUE:
            runs = gh_api(f"repos/{repository}/actions/workflows/{workflow}/runs?per_page=20")["workflow_runs"]
            if any(run["status"] in WAITING for run in runs):
                return without(f"a {workflow} run is waiting and would be cancelled. A Release Android brings its own; after "
                               f"another, by hand: {' '.join(follow_command(main_commit, repository))}")
        subprocess.run(follow_command(main_commit, repository), check=True, capture_output=True, text=True)
    except (subprocess.CalledProcessError, OSError, ValueError, KeyError, TypeError) as error:
        return without(f"its run could not be started ({type(error).__name__}: "
                       f"{(getattr(error, 'stderr', None) or str(error)).strip()})")
    same = "" if main_commit == commit else f", from main at {main_commit}, which ships the same Android app"
    print(f"Internal testing then gets a build of {commit} with live diagnostics{same}: Release Android started.", flush=True)
    return 0


def main(version_code: str) -> int:
    found = kind(version_code)
    if found == ORDINARY:
        print(f"Version code {version_code} is an ordinary build.", flush=True)
        return 0
    print(f"::error::Version code {version_code} is not promoted: {REASONS[found]}.", flush=True)
    return 1


if __name__ == "__main__":
    if len(sys.argv) == 3 and sys.argv[1] == "follow":
        sys.exit(follow(sys.argv[2]))
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    sys.exit(main(sys.argv[1]))
