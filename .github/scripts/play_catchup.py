#!/usr/bin/env python3
"""Closed testing catches up with internal testing (.github/workflows/play-catchup.yml, release-android.yml).

Every ordinary build of internal testing also goes to closed testing (CLAUDE.md). While Google reviews a closed testing
release, the next one waits: promoting commits with changesInReviewBehavior ERROR_IF_IN_REVIEW (Fastfile,
KEEP_PLAY_REVIEW), so Google Play refuses it rather than cancel and restart that review. No API shows whether a review is
pending; that refusal is how it shows. Once the review is over, the newest ordinary build is promoted, once: alpha then
holds it. A build with live diagnostics never is (diagnostics_build.py). It usually holds internal testing, in the place
of the ordinary build of the same commit (Release Android): that one is then found among the bundles Google Play holds.
When the run that made a build cannot be read, nothing older is promoted in its place.

  play_catchup.py decide           reads the tracks inside an edit that is deleted, never committed, and writes
                                   version_code=<code> to GITHUB_OUTPUT when an ordinary build is ahead of closed testing,
                                   and diagnostics_commit=<sha> when internal testing misses its diagnostics build
  play_catchup.py guard            exit 1 when an ordinary build waits for closed testing: before a build with diagnostics
  play_catchup.py outcome LOG      after a refused promotion: a notice and exit 0 when Google Play refused it because
                                   changes are in review, an error and exit 1 for anything else

Standard library only, with play_status.py's token and client; the log gets version codes and statuses only.
"""
import importlib.util
import json
import os
import re
import sys
from pathlib import Path


def _load(name: str):
    spec = importlib.util.spec_from_file_location(name, Path(__file__).resolve().parent / f"{name}.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


play_status, diagnostics_build = _load("play_status"), _load("diagnostics_build")

# Releases testers get: a draft of internal testing has reached no one.
DELIVERED = {"completed", "inProgress", "halted"}

# Google Play's refusal of a commit made with ERROR_IF_IN_REVIEW while changes are in review. "Sent for review" (managed
# publishing on, changesNotSentForReview) is another refusal, which must not pass for this one.
IN_REVIEW = re.compile(r"(?i)\bin review\b|ERROR_IF_IN_REVIEW|currently being reviewed|\bunder review\b")


def newest(tracks: list, name: str, statuses=None):
    """The highest version code of track [name] among its releases of [statuses] (all when None), or None."""
    codes = [
        int(code)
        for track in tracks if track.get("track") == name
        for release in track.get("releases", []) if statuses is None or release.get("status") in statuses
        for code in release.get("versionCodes", []) if str(code).isdigit()
    ]
    return max(codes) if codes else None


def waiting(tracks: list, bundles: list) -> tuple:
    """(version code, ORDINARY) of the build closed testing waits for: the newest ordinary one internal testing received
    after the one closed testing holds (any status: a draft put there by hand counts as taken). (version code, UNKNOWN)
    when a newer build's origin cannot be read, and (None, None) when closed testing is up to date. [bundles]: the
    version codes Google Play holds, since a track lists only its active release."""
    internal, alpha = newest(tracks, "internal", DELIVERED), newest(tracks, "alpha") or 0
    if internal is None:
        return None, None
    for code in sorted({internal, *(code for code in bundles if code < internal)}, reverse=True):
        if code <= alpha:
            break
        kind = diagnostics_build.kind(code)
        if kind == diagnostics_build.ORDINARY and code != internal:
            # Another track's build, or one that reached no one, is not internal testing's.
            reached = diagnostics_build.reached_internal(code)
            if reached is False:
                continue
            kind = diagnostics_build.ORDINARY if reached else diagnostics_build.UNKNOWN
        if kind != diagnostics_build.DIAGNOSTICS:
            return code, kind
    return None, None


def refused_for_review(log: str) -> bool:
    return bool(IN_REVIEW.search(log))


def read_play(client, package: str = play_status.PACKAGE) -> tuple:
    """(tracks, version codes of the bundles), read inside an edit that is always deleted, never committed."""
    base = f"{play_status.PUBLISHER}{package}/edits"
    edit = client.call("POST", base, body={})
    try:
        tracks = client.call("GET", f"{base}/{edit['id']}/tracks").get("tracks", [])
        bundles = client.call("GET", f"{base}/{edit['id']}/bundles").get("bundles", [])
    finally:
        client.call("DELETE", f"{base}/{edit['id']}")
    return tracks, [int(bundle["versionCode"]) for bundle in bundles if str(bundle.get("versionCode", "")).isdigit()]


def write_output(line: str) -> None:
    output = os.environ.get("GITHUB_OUTPUT")
    if output:
        with open(output, "a", encoding="utf-8") as file:
            file.write(line + "\n")


def read():
    """read_play with the service account's key, or None once the reason is said."""
    raw = os.environ.get("PLAY_SERVICE_ACCOUNT_JSON", "")
    if not raw.strip():
        print("::error::The secret PLAY_SERVICE_ACCOUNT_JSON is not set")
        return None
    try:
        return read_play(play_status.Client(play_status.access_token(json.loads(raw))))
    except (ValueError, KeyError):
        print("::error::PLAY_SERVICE_ACCOUNT_JSON is not a service account key (JSON with client_email and private_key)")
    except (play_status.ApiError, RuntimeError, OSError) as error:
        print(play_status.safe(f"::error::Google Play could not be read: {error}"))
    return None


def main_decide() -> int:
    held = read()
    if held is None:
        return 1
    tracks, bundles = held
    internal, alpha = newest(tracks, "internal", DELIVERED), newest(tracks, "alpha")
    print(f"Internal testing: {internal or 'nothing'}; closed testing: {alpha or 'nothing'}")
    code, kind = waiting(tracks, bundles)
    if code is None:
        print("Closed testing has the newest ordinary build: nothing to do.")
    elif kind != diagnostics_build.ORDINARY:
        print(f"Version code {code} is not promoted: {diagnostics_build.REASONS[kind]}. Nothing to do.")
        return 0
    else:
        print(f"Closed testing is behind: version code {code} goes there, unless a review is in progress.")
        write_output(f"version_code={code}")
    if internal is not None and diagnostics_build.kind(internal) == diagnostics_build.ORDINARY:
        commit = diagnostics_build.missing(internal)
        if commit:
            print(f"Internal testing holds the ordinary build {internal}: its build with diagnostics is missing.")
            write_output(f"diagnostics_commit={commit}")
    return 0


def main_guard() -> int:
    held = read()
    if held is None:
        return 1
    code, _ = waiting(*held)
    if code is None:
        return 0
    print(f"::error::Version code {code} waits for closed testing (a Google Play review, most likely): a build with live "
          "diagnostics would take its place in internal testing, and Google Play could stop holding it. Run this again "
          "once Play catch-up has sent it.")
    return 1


def main_outcome(path: str) -> int:
    log = Path(path).read_text(encoding="utf-8", errors="replace")
    if refused_for_review(log):
        print("::notice::Google Play has changes in review: closed testing will catch up after Google's review "
              "(Play catch-up, every hour).")
        return 0
    print("::error::Google Play refused the closed testing release (see the log above): internal testing has it, closed "
          "testing does not yet. Play catch-up tries again every hour; Promote Android sends it by hand.")
    return 1


def main(argv: list) -> int:
    if argv[1:2] == ["decide"]:
        return main_decide()
    if argv[1:2] == ["guard"]:
        return main_guard()
    if argv[1:2] == ["outcome"] and len(argv) == 3:
        return main_outcome(argv[2])
    print("usage: play_catchup.py decide | guard | outcome LOG", file=sys.stderr)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv))
