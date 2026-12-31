#!/usr/bin/env python3
"""Keeps a build with live diagnostics in internal testing (docs/DIAGNOSTICS.md): no script or workflow promotes it.

Release Android makes one only when it is run by hand with diagnostics on, and names that run DIAGNOSTICS_RUN (its
run-name). Google Play does not know, but the version code tells: 1000 + the number of the run that built it. A run that
cannot be found or read is no proof that the build is an ordinary one, so its build is not promoted either.

    diagnostics_build.py VERSION_CODE     exit 0 for an ordinary build, else 1 with the reason

Needs gh, GH_TOKEN (actions: read) and GITHUB_REPOSITORY. The Fastfile's promote lane runs it before every promotion;
play_catchup.py and ship.py read it too.
"""
import json
import os
import subprocess
import sys

DIAGNOSTICS_RUN = "Release Android with diagnostics"
# release-android.yml: ANDROID_VERSION_CODE=$((1000 + GITHUB_RUN_NUMBER)) (test_diagnostics_build.py checks both).
VERSION_CODE_BASE = 1000

ORDINARY, DIAGNOSTICS, UNKNOWN = "ordinary", "diagnostics", "unknown"
REASONS = {DIAGNOSTICS: "it was built with live diagnostics, for internal testing only",
           UNKNOWN: "the Release Android run that built it could not be read, so it may have live diagnostics"}


def gh_api(path: str):
    return json.loads(subprocess.run(["gh", "api", path], check=True, capture_output=True, text=True).stdout)


def run_title(number: int):
    """The title of the Release Android run number [number], or None. GitHub lists the newest first."""
    page = 1
    while True:
        runs = gh_api(f"repos/{os.environ['GITHUB_REPOSITORY']}/actions/workflows/release-android.yml/runs"
                      f"?per_page=100&page={page}")["workflow_runs"]
        for run in runs:
            if run["run_number"] == number:
                return run["display_title"]
        if not runs or runs[-1]["run_number"] < number:
            return None
        page += 1


def kind(version_code) -> str:
    """ORDINARY, DIAGNOSTICS or UNKNOWN."""
    try:
        title = run_title(int(version_code) - VERSION_CODE_BASE)
    except (subprocess.CalledProcessError, OSError, ValueError, KeyError, TypeError):
        return UNKNOWN
    if not title:
        return UNKNOWN
    return DIAGNOSTICS if title.strip() == DIAGNOSTICS_RUN else ORDINARY


def main(version_code: str) -> int:
    found = kind(version_code)
    if found == ORDINARY:
        print(f"Version code {version_code} is an ordinary build.", flush=True)
        return 0
    print(f"::error::Version code {version_code} is not promoted: {REASONS[found]}.", flush=True)
    return 1


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    sys.exit(main(sys.argv[1]))
