"""Play catch-up (play_catchup.py): closed testing gets the newest internal build once, and a review in progress makes
the promotion wait quietly instead of failing or restarting it.

Run: python3 -m unittest discover -s .github/scripts/tests
"""
import importlib.util
import os
import tempfile
import unittest
from contextlib import redirect_stdout
from io import StringIO
from pathlib import Path
from unittest import mock

SCRIPT = Path(__file__).resolve().parents[1] / "play_catchup.py"
spec = importlib.util.spec_from_file_location("play_catchup", SCRIPT)
play_catchup = importlib.util.module_from_spec(spec)
spec.loader.exec_module(play_catchup)


def tracks(internal=(), alpha=()):
    """Tracks as the API lists them; each release is (version code, status)."""
    def track(name, releases):
        return {"track": name, "releases": [{"versionCodes": [str(code)], "status": status} for code, status in releases]}
    return [track("internal", internal), track("alpha", alpha), track("production", [])]


class FakeClient:
    """Answers the edit calls and records them."""

    def __init__(self, listed):
        self.listed, self.calls = listed, []

    def call(self, method, url, params=None, body=None):
        self.calls.append((method, url.rsplit("/applications/", 1)[1]))
        if method == "POST":
            return {"id": "e1"}
        if url.endswith("/tracks"):
            return {"tracks": self.listed}
        if url.endswith("/bundles"):
            return {"bundles": [{"versionCode": 1054}]}
        return {}


def decide(listed, bundles=(), kinds=None, reached=True):
    """play_catchup.waiting, where [kinds] names the builds that are not ordinary ones (version code to kind), and
    [reached] says whether internal testing received the ones it no longer holds."""
    build = play_catchup.diagnostics_build
    with mock.patch.object(build, "kind", lambda code: (kinds or {}).get(code, build.ORDINARY)), \
            mock.patch.object(build, "reached_internal", lambda code: reached.get(code) if isinstance(reached, dict) else reached):
        return play_catchup.waiting(listed, list(bundles))


class DecideTest(unittest.TestCase):
    def test_a_newer_internal_build_is_promoted(self):
        self.assertEqual(decide(tracks([(1060, "completed")], [(1054, "completed")])), (1060, "ordinary"))

    def test_the_same_build_is_left_alone(self):
        self.assertEqual(decide(tracks([(1054, "completed")], [(1054, "completed")])), (None, None))

    def test_closed_testing_ahead_is_left_alone(self):
        # A tag's build goes straight to closed testing.
        self.assertEqual(decide(tracks([(1054, "completed")], [(1061, "completed")])), (None, None))

    def test_a_draft_in_closed_testing_counts_as_taken(self):
        self.assertEqual(decide(tracks([(1060, "completed")], [(1060, "draft")])), (None, None))

    def test_an_internal_draft_has_reached_no_one(self):
        self.assertEqual(decide(tracks([(1058, "completed"), (1060, "draft")], [(1054, "completed")])), (1058, "ordinary"))

    def test_empty_closed_testing_gets_the_internal_build(self):
        self.assertEqual(decide(tracks([(1060, "completed")])), (1060, "ordinary"))

    def test_no_internal_build_sends_nothing(self):
        self.assertEqual(decide(tracks((), [(1054, "completed")])), (None, None))


class DiagnosticsInInternalTestingTest(unittest.TestCase):
    """Internal testing holds the build with live diagnostics that followed the ordinary one (Release Android)."""
    HELD = tracks([(1063, "completed")], [(1054, "completed")])
    BUNDLES = [1054, 1060, 1061, 1062, 1063]
    KINDS = {1061: "diagnostics", 1063: "diagnostics"}

    def test_the_newest_ordinary_build_waits_never_the_diagnostics_one(self):
        self.assertEqual(decide(self.HELD, self.BUNDLES, self.KINDS), (1062, "ordinary"))

    def test_once_promoted_nothing_waits(self):
        listed = tracks([(1063, "completed")], [(1062, "completed")])
        self.assertEqual(decide(listed, self.BUNDLES, self.KINDS), (None, None))

    def test_only_builds_with_diagnostics_since_closed_testings(self):
        self.assertEqual(decide(tracks([(1063, "completed")], [(1062, "completed")]), [1062, 1063], self.KINDS), (None, None))

    def test_an_origin_that_cannot_be_read_stops_there(self):
        # Nothing older goes in its place, whether it is internal testing's own or one it held before.
        self.assertEqual(decide(self.HELD, self.BUNDLES, {1063: "unknown"}), (1063, "unknown"))
        self.assertEqual(decide(self.HELD, self.BUNDLES, {**self.KINDS, 1062: "unknown"}), (1062, "unknown"))
        self.assertEqual(decide(self.HELD, self.BUNDLES, self.KINDS, {1062: None, 1060: True}), (1062, "unknown"))

    def test_a_build_internal_testing_never_received_is_passed_over(self):
        self.assertEqual(decide(self.HELD, self.BUNDLES, self.KINDS, {1062: False, 1060: True}), (1060, "ordinary"))

    def test_a_bundle_above_internal_testings_is_not_its_own(self):
        self.assertEqual(decide(self.HELD, [*self.BUNDLES, 1070], self.KINDS), (1062, "ordinary"))

    def test_a_build_google_play_no_longer_holds_cannot_go(self):
        self.assertEqual(decide(self.HELD, [1054, 1063], self.KINDS), (None, None))


class ReviewTest(unittest.TestCase):
    def outcome(self, log):
        with tempfile.NamedTemporaryFile("w", suffix=".log", delete=False, encoding="utf-8") as file:
            file.write(log)
        self.addCleanup(os.unlink, file.name)
        output = StringIO()
        with redirect_stdout(output):
            status = play_catchup.main_outcome(file.name)
        return status, output.getvalue()

    def test_a_review_in_progress_waits_quietly(self):
        status, output = self.outcome("[!] Google Api Error: Invalid request - Changes are currently in review and "
                                      "changesInReviewBehavior is ERROR_IF_IN_REVIEW.\n")
        self.assertEqual(status, 0)
        self.assertIn("::notice::", output)
        self.assertIn("closed testing will catch up after Google's review", output)

    def test_any_other_refusal_fails(self):
        status, output = self.outcome("[!] Google Api Error: Invalid request - Changes cannot be sent for review "
                                      "automatically. Please set the query parameter changesNotSentForReview to true.\n")
        self.assertEqual(status, 1)
        self.assertIn("::error::", output)

    def test_a_missing_language_fails(self):
        status, _ = self.outcome("[!] Google Api Error: Invalid request - Language hi-IN is not supported by the app.\n")
        self.assertEqual(status, 1)


class ReadTest(unittest.TestCase):
    def test_the_edit_is_deleted_never_committed(self):
        client = FakeClient(tracks([(1054, "completed")], [(1054, "completed")]))
        self.assertEqual(play_catchup.read_play(client), (client.listed, [1054]))
        methods = [method for method, _ in client.calls]
        self.assertEqual(methods, ["POST", "GET", "GET", "DELETE"])
        self.assertFalse(any(path.endswith(":commit") for _, path in client.calls))


if __name__ == "__main__":
    unittest.main()
