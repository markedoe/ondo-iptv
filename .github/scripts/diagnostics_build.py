#!/usr/bin/env python3
"""Keeps a build with live diagnostics in internal testing (docs/DIAGNOSTICS.md), and gives internal testing one after
each ordinary build. No script or workflow promotes it.

Release Android makes one only when it is started with diagnostics on, and names that run DIAGNOSTICS_RUN (its
run-name). Google Play does not know, but the version code tells: 1000 + the number of the run that built it. A run that
cannot be found or read is no proof that the build is an ordinary one, so its build is not promoted either.

    diagnostics_build.py VERSION_CODE     exit 0 for an ordinary build, else 1 with the reason
    diagnostics_build.py follow COMMIT    starts the diagnostics run of COMMIT, the ordinary build internal testing has
                                          just received, or warns why not
    diagnostics_build.py take COMMIT      in that run: android/ becomes COMMIT's, everything else stays main's; exit 1
                                          with the reason when COMMIT may not be built
follow and take run in a checkout of main with its whole history.

Needs gh, GH_TOKEN (actions: read; write for follow) and GITHUB_REPOSITORY. The Fastfile's promote lane runs the first
before every promotion, Release Android's last job and Play catch-up's the second; play_catchup.py and ship.py read this file too.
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
# The workflows whose waiting run a new one of the release-android group would replace, as deliver.yml has them.
QUEUE = ("release-android.yml", "promote-android.yml", "play-status.yml", "play-images.yml", "play-tips.yml")
# Builds with diagnostics tried after one ordinary build, the one Release Android starts itself included.
DIAGNOSTICS_TRIES = 2
GRADLE = "android/app/build.gradle.kts"
# What a commit's Gradle build must read, or its bundle would quietly have no diagnostics or a wrong version code.
GRADLE_READS = ("ONDO_DIAGNOSTICS_RELAY", "ANDROID_VERSION_CODE")
ERRORS = (subprocess.CalledProcessError, OSError, ValueError, KeyError, TypeError, IndexError)

ORDINARY, DIAGNOSTICS, UNKNOWN = "ordinary", "diagnostics", "unknown"
REASONS = {DIAGNOSTICS: "it was built with live diagnostics, for internal testing only",
           UNKNOWN: "the Release Android run that built it could not be read, so it may have live diagnostics"}


def gh_api(path: str):
    return json.loads(subprocess.run(["gh", "api", path], check=True, capture_output=True, text=True).stdout)


def release_runs(page: int = 1) -> list:
    return gh_api(f"repos/{os.environ['GITHUB_REPOSITORY']}/actions/workflows/release-android.yml/runs"
                  f"?per_page=100&page={page}")["workflow_runs"]


def run_of(number: int):
    """The Release Android run number [number], or None. GitHub lists the newest first."""
    page = 1
    while True:
        runs = release_runs(page)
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
    except ERRORS:
        return UNKNOWN
    if not title:
        return UNKNOWN
    return DIAGNOSTICS if title.strip() == DIAGNOSTICS_RUN else ORDINARY


def went_to_closed_testing(run: dict) -> bool:
    """Whether the run went on to the closed testing step: Google Play had taken its ordinary build in internal testing."""
    jobs = gh_api(f"repos/{os.environ['GITHUB_REPOSITORY']}/actions/runs/{run['id']}/jobs?per_page=100")["jobs"]
    return any(step["name"] == CLOSED_TESTING_STEP and step["conclusion"] not in (None, "skipped")
               for job in jobs for step in job.get("steps") or [])


def reached_internal(version_code):
    """Whether Google Play took this ordinary build in internal testing, which may hold a newer one since. None when
    GitHub does not say."""
    try:
        return went_to_closed_testing(run_of(int(version_code) - VERSION_CODE_BASE))
    except ERRORS:
        return None


def git(*args: str) -> str:
    return subprocess.run(["git", *args], check=True, capture_output=True, text=True).stdout.strip()


def descends(commit: str, older: str) -> bool:
    """Whether [commit] is [older] or comes after it."""
    return git("merge-base", commit, older) == git("rev-parse", f"{older}^{{commit}}")


def refusal(commit: str):
    """Why no build with diagnostics is made of [commit], or None: only main's own history, never older than the newest
    ordinary build internal testing received (a late run would put it back), and able to hold the diagnostics."""
    try:
        if git("rev-parse", "--verify", f"{commit}^{{commit}}") != commit:
            return f"{commit} is not a commit, in full"
        if not descends("HEAD", commit):
            return f"{commit} is not on main's history"
        newest = next((run for run in release_runs()
                       if run["display_title"] != DIAGNOSTICS_RUN and went_to_closed_testing(run)), None)
        if newest is None:
            return "no ordinary build of internal testing was found to compare it with"
        if not descends(commit, newest["head_sha"]):
            return f"internal testing received a newer ordinary build, of {newest['head_sha']} (run {newest['run_number']})"
        gradle = git("show", f"{commit}:{GRADLE}")
        lacking = [name for name in GRADLE_READS if name not in gradle]
        if lacking:
            return f"its {GRADLE} does not read {', '.join(lacking)}: the commit is too old for diagnostics"
    except ERRORS as error:
        return f"it could not be checked ({type(error).__name__}: {(getattr(error, 'stderr', None) or str(error)).strip()})"
    return None


def missing(version_code):
    """The commit of the ordinary build [version_code], the newest internal testing holds, when its diagnostics build can
    still be made; else None. A green try that left internal testing as it is delivered nothing: DIAGNOSTICS_TRIES in all,
    whatever became of them."""
    try:
        number = int(version_code) - VERSION_CODE_BASE
        tries = [run for run in release_runs() if run["run_number"] > number and run["display_title"] == DIAGNOSTICS_RUN]
        if len(tries) >= DIAGNOSTICS_TRIES or any(run["status"] != "completed" for run in tries):
            return None
        commit = run_of(number)["head_sha"]
    except ERRORS:
        return None
    reason = refusal(commit)
    if reason:
        print(f"Internal testing keeps the ordinary build {version_code}, without live diagnostics: {reason}.", flush=True)
        return None
    return commit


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

    reason = refusal(commit)
    if reason:
        return without(reason)
    try:
        # GitHub keeps one waiting run per group and a new one cancels it; one running may be a newer ordinary build.
        for workflow in QUEUE:
            runs = gh_api(f"repos/{repository}/actions/workflows/{workflow}/runs?per_page=20")["workflow_runs"]
            if any(run["status"] != "completed" and str(run["id"]) != os.environ.get("GITHUB_RUN_ID") for run in runs):
                return without(f"a {workflow} run is waiting or running. Play catch-up starts it later, if still needed.")
        subprocess.run(follow_command(commit, repository), check=True, capture_output=True, text=True)
    except ERRORS as error:
        return without(f"its run could not be started ({type(error).__name__}: "
                       f"{(getattr(error, 'stderr', None) or str(error)).strip()})")
    print(f"Internal testing then gets a build of {commit} with live diagnostics: Release Android started.", flush=True)
    return 0


def take(commit: str) -> int:
    reason = refusal(commit)
    if reason:
        print(f"::error::No build with live diagnostics: {reason}.", flush=True)
        return 1
    git("restore", f"--source={commit}", "--staged", "--worktree", "--", "android")
    print(f"android/ is {commit}'s; the workflow, .github/scripts and fastlane are main's.", flush=True)
    return 0


def main(version_code: str) -> int:
    found = kind(version_code)
    if found == ORDINARY:
        print(f"Version code {version_code} is an ordinary build.", flush=True)
        return 0
    print(f"::error::Version code {version_code} is not promoted: {REASONS[found]}.", flush=True)
    return 1


if __name__ == "__main__":
    if len(sys.argv) == 3 and sys.argv[1] in ("follow", "take"):
        sys.exit({"follow": follow, "take": take}[sys.argv[1]](sys.argv[2]))
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    sys.exit(main(sys.argv[1]))
