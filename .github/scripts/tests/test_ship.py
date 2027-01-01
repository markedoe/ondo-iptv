"""ship.py sends the next version to review after a green night (ship.yml): every gate, and nothing when unsure.

Run: python3 -m unittest discover -s .github/scripts/tests
"""
import contextlib
import importlib.util
import io
import os
import re
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest import mock

# Not a key: a PEM header split so that secret scanners do not take it for one, and one letter.
FAKE_KEY = "-----BEGIN " + "PRIVATE KEY-----\nx"

SCRIPTS = Path(__file__).resolve().parents[1]
WORKFLOWS = SCRIPTS.parent / "workflows"
spec = importlib.util.spec_from_file_location("ship", SCRIPTS / "ship.py")
ship = importlib.util.module_from_spec(spec)
spec.loader.exec_module(ship)

GIT_ENVIRONMENT = {"GIT_CONFIG_NOSYSTEM": "1", "GIT_CONFIG_GLOBAL": os.devnull, "GIT_AUTHOR_NAME": "ci",
                   "GIT_AUTHOR_EMAIL": "ci@users.noreply.github.com", "GIT_COMMITTER_NAME": "ci",
                   "GIT_COMMITTER_EMAIL": "ci@users.noreply.github.com"}
APPLE_LOCALES = ["en-US", "fr-FR"]
PLAY_LOCALES = ["en-US", "fr-FR"]


def night(sha: str, status: str = "completed", conclusion: str = "success", event: str = "schedule", ident: int = 1) -> dict:
    return {"id": ident, "head_sha": sha, "status": status, "conclusion": conclusion, "event": event, "head_branch": "main"}


def version(platform: str, string: str, store: str, app_version: str = None) -> dict:
    return {"attributes": {"platform": platform, "versionString": string, "appStoreState": store,
                           "appVersionState": app_version or store}}


def tag_run(branch: str, number: int, conclusion: str = "success", status: str = "completed") -> dict:
    return {"head_branch": branch, "run_number": number, "status": status,
            "conclusion": conclusion if status == "completed" else None}


def job(ident: int, name: str, conclusion: str = "success", failed_step: str = None, steps: list = None,
        runner: str = "GitHub Actions 1") -> dict:
    """A job of a run as GitHub lists it: [steps] (name, conclusion) or one step per name, [failed_step] failed."""
    if steps is None:
        steps = [("Set up job", "success")] + ([(failed_step, "failure")] if failed_step else [])
    return {"id": ident, "name": name, "conclusion": conclusion, "runner_name": runner,
            "steps": [{"name": step, "conclusion": result} for step, result in steps]}


def unacquired_job(ident: int, name: str) -> dict:
    return {"id": ident, "name": name, "conclusion": "cancelled", "runner_name": "", "steps": []}


NOT_ACQUIRED = [{"message": "The job was not acquired by Runner of type hosted even after multiple attempts"}]
REFUSED_429 = ("* What went wrong:\n> Could not resolve all files for configuration ':app:robolectricRuntime'.\n"
               "   > Could not GET 'https://repo.maven.apache.org/maven2/x.jar'.\n"
               "      > Received status code 429 from server: Too Many Requests\nBUILD FAILED in 17s\n")


def step_log(body: str, earlier: str = "") -> str:
    """A job log as GitHub writes it: an [earlier] step, then the failed step's lines and its error."""
    return ("##[group]Run ./gradlew dependencies\n" + earlier + "##[endgroup]\n" if earlier else "") + \
        "##[group]Run ./gradlew -p core test --stacktrace\n" + body + "##[error]Process completed with exit code 1.\n"


MAVEN_429 = step_log(REFUSED_429)
# Release v2.3.1 (run 52610604622): two screenshot jobs never got a macOS runner, so the upload job stopped at its gate.
UNACQUIRED_RELEASE = [job(1, "Long tests passed on this commit"), job(2, "App Store screenshots / iphone-max"),
                      unacquired_job(3, "App Store screenshots / ipad-13"), unacquired_job(4, "App Store screenshots / mac"),
                      job(5, "TestFlight / App Store Connect", "failure", steps=[
                          ("Run actions/checkout", "success"), ("App Store screenshots captured", "failure"),
                          ("Xcode", "skipped"), ("iOS → TestFlight", "skipped"), ("Submit iOS for review", "skipped"),
                          ("What to Test", "success"), ("Build log", "success")]),
                      job(6, "TestFlight edition again", "skipped", steps=[])]


SETTLED = [version("IOS", "2.0.0", "READY_FOR_SALE", "READY_FOR_DISTRIBUTION"),
           version("MAC_OS", "2.0.0", "READY_FOR_SALE", "READY_FOR_DISTRIBUTION")]


class VersionTests(unittest.TestCase):
    def test_versions_compare_as_numbers(self):
        self.assertTrue(ship.newer("2.0.10", "v2.0.9"))
        self.assertFalse(ship.newer("2.0.9", "v2.0.10"))
        self.assertTrue(ship.newer("2.1", "v2.0.9"))
        self.assertTrue(ship.newer("10.0.0", "v9.9.9"))
        self.assertFalse(ship.newer("2.0.0", "v2.0.0"))
        self.assertFalse(ship.newer("2.0", "v2.0.0"))

    def test_only_versions_the_fastfile_accepts(self):
        for text in ("2", "2.0.0.1", "v2.0.0", "2.0.0-beta", "", "2.0.x"):
            self.assertIsNone(ship.parse_version(text), text)
        self.assertEqual(ship.parse_version("1.2"), (1, 2, 0))

    def test_the_highest_tag_by_version_not_by_name(self):
        self.assertEqual(ship.latest_tag(["v2.0.9", "v2.0.10", "v1.9.0", "other"]), ("v2.0.10", None))

    def test_no_tag_ships_nothing(self):
        tag, why = ship.latest_tag(["other"])
        self.assertIsNone(tag)
        self.assertIn("baseline_tag", why)

    def test_a_v_tag_that_is_not_a_version_ships_nothing(self):
        tag, why = ship.latest_tag(["v2.0.0", "vnext"])
        self.assertIsNone(tag)
        self.assertIn("vnext", why)

    def test_both_apps_carry_the_same_version(self):
        project = 'settings:\n  base:\n    MARKETING_VERSION: "2.0.1"\n'
        gradle = 'versionName = System.getenv("ANDROID_VERSION_NAME") ?: "2.0.1"\n'
        self.assertEqual(ship.apps_version(project, gradle), ("2.0.1", None))
        version_, why = ship.apps_version(project, gradle.replace("2.0.1", "2.0.2"))
        self.assertIsNone(version_)
        self.assertIn("differ", why)
        self.assertIsNone(ship.apps_version("", gradle)[0])
        self.assertIsNone(ship.apps_version(project.replace("2.0.1", "two"), gradle.replace("2.0.1", "two"))[0])

    def test_the_versions_are_read_where_the_release_workflows_read_them(self):
        root = SCRIPTS.parents[1]
        self.assertEqual(ship.apps_version((root / "project.yml").read_text(encoding="utf-8"),
                                           (root / "android/app/build.gradle.kts").read_text(encoding="utf-8"))[1], None)
        for workflow in ("release.yml", "release-android.yml"):
            text = (WORKFLOWS / workflow).read_text(encoding="utf-8")
            self.assertIn("""sed -n 's/^ *MARKETING_VERSION: *"\\([^"]*\\)".*/\\1/p' project.yml""", text)
            self.assertIn("""sed -n 's/.*ANDROID_VERSION_NAME") ?: "\\([^"]*\\)".*/\\1/p' android/app/build.gradle.kts""", text)

    def test_a_version_bump_alone_ships_nothing(self):
        bump = '--- a/project.yml\n+++ b/project.yml\n@@ -18 +18 @@\n-    MARKETING_VERSION: "2.0.0"\n+    MARKETING_VERSION: "2.0.1"\n'
        self.assertTrue(ship.version_only(bump))
        android = '-        versionName = System.getenv("ANDROID_VERSION_NAME") ?: "2.0.0"\n+        versionName = System.getenv("ANDROID_VERSION_NAME") ?: "2.0.1"\n'
        self.assertTrue(ship.version_only(android))
        self.assertFalse(ship.version_only(bump + "+    SWIFT_VERSION: 6\n"))
        self.assertFalse(ship.version_only(""))


class NightTests(unittest.TestCase):
    def test_both_nights_passed_on_the_same_commit(self):
        self.assertEqual(ship.night_sha([night("a" * 40)], [night("a" * 40)]), ("a" * 40, None))

    def test_nights_on_different_commits_ship_nothing(self):
        sha, why = ship.night_sha([night("a" * 40)], [night("b" * 40)])
        self.assertIsNone(sha)
        self.assertIn("different commits", why)

    def test_a_night_running_or_red_ships_nothing(self):
        for run in (night("a" * 40, status="in_progress", conclusion=None), night("a" * 40, conclusion="failure"),
                    night("a" * 40, conclusion="cancelled")):
            with self.subTest(run=run):
                self.assertIsNone(ship.night_sha([run, night("a" * 40, ident=0)], [night("a" * 40)])[0])
                self.assertIsNone(ship.night_sha([night("a" * 40)], [run])[0])

    def test_only_the_latest_scheduled_run_on_main_counts(self):
        # A push's run is not a night; an older green night does not stand for a red newer one.
        self.assertEqual(ship.night_sha([night("c" * 40, event="push"), night("a" * 40)], [night("a" * 40)])[0], "a" * 40)
        self.assertIsNone(ship.night_sha([night("a" * 40, conclusion="failure"), night("b" * 40)], [night("b" * 40)])[0])
        self.assertIsNone(ship.night_sha([], [night("a" * 40)])[0])


class NotesTests(unittest.TestCase):
    def paths(self):
        return ([ship.APPLE_NOTES.format(locale=locale) for locale in APPLE_LOCALES] +
                [ship.PLAY_NOTES.format(locale=locale) for locale in PLAY_LOCALES])

    def test_every_language_rewritten(self):
        texts = {path: "New." for path in self.paths()}
        self.assertEqual(ship.missing_notes(self.paths(), APPLE_LOCALES, PLAY_LOCALES, texts), [])

    def test_one_language_left_out_ships_nothing(self):
        for left_out in self.paths():
            with self.subTest(left_out):
                texts = {path: "New." for path in self.paths()}
                changed = [path for path in self.paths() if path != left_out]
                self.assertEqual(ship.missing_notes(changed, APPLE_LOCALES, PLAY_LOCALES, texts), [left_out])

    def test_emptied_or_absent_notes_ship_nothing(self):
        texts = {path: "New." for path in self.paths()}
        texts[self.paths()[0]] = "  \n"
        texts[self.paths()[-1]] = None
        self.assertEqual(ship.missing_notes(self.paths(), APPLE_LOCALES, PLAY_LOCALES, texts),
                         [self.paths()[0], self.paths()[-1]])

    def test_no_language_ships_nothing(self):
        self.assertTrue(ship.missing_notes([], [], PLAY_LOCALES, {}))


class AppleTests(unittest.TestCase):
    def test_settled_versions_let_apple_go(self):
        self.assertEqual(ship.apple_blockers(SETTLED, [], "2.0.1"), [])
        prepared = SETTLED + [version("IOS", "2.0.1", "PREPARE_FOR_SUBMISSION")]
        self.assertEqual(ship.apple_blockers(prepared, [], "2.0.1"), [])

    def test_a_version_in_flight_or_rejected_blocks_apple(self):
        for state in ("WAITING_FOR_REVIEW", "IN_REVIEW", "PENDING_DEVELOPER_RELEASE", "PROCESSING_FOR_APP_STORE",
                      "REJECTED", "METADATA_REJECTED", "PENDING_APPLE_RELEASE", "WAITING_FOR_EXPORT_COMPLIANCE",
                      "INVALID_BINARY", "ACCEPTED", "READY_FOR_REVIEW", "SOME_NEW_STATE"):
            for platform in ("IOS", "MAC_OS"):
                for field in ("store", "app_version"):
                    with self.subTest(state=state, platform=platform, field=field):
                        flying = version(platform, "1.9.0", state if field == "store" else "READY_FOR_SALE",
                                         state if field == "app_version" else "READY_FOR_DISTRIBUTION")
                        blockers = ship.apple_blockers(SETTLED + [flying], [], "2.0.1")
                        self.assertTrue(any(state in line for line in blockers), blockers)

    def test_a_review_submission_under_way_blocks_apple(self):
        for state in ("WAITING_FOR_REVIEW", "IN_REVIEW", "UNRESOLVED_ISSUES", "CANCELING", "COMPLETING"):
            with self.subTest(state):
                submission = {"attributes": {"platform": "MAC_OS", "state": state}}
                self.assertTrue(ship.apple_blockers(SETTLED, [submission], "2.0.1"))
        done = {"attributes": {"platform": "IOS", "state": "COMPLETE"}}
        self.assertEqual(ship.apple_blockers(SETTLED, [done], "2.0.1"), [])

    def test_this_version_already_released_or_a_newer_one_blocks_apple(self):
        self.assertTrue(ship.apple_blockers(SETTLED, [], "2.0.0"))
        self.assertTrue(ship.apple_blockers(SETTLED + [version("MAC_OS", "2.1.0", "READY_FOR_SALE")], [], "2.0.1"))

    def test_an_unread_or_missing_platform_blocks_apple(self):
        self.assertEqual(ship.apple_blockers(None, [], "2.0.1"), ["App Store Connect could not be read"])
        self.assertEqual(ship.apple_blockers(SETTLED, None, "2.0.1"), ["App Store Connect could not be read"])
        self.assertTrue(ship.apple_blockers(SETTLED[:1], [], "2.0.1"))

    def test_an_api_error_blocks_apple(self):
        # ApiError is a SystemExit: an `except Exception` alone would let it end the run instead of blocking Apple.
        class Refusing:
            def __init__(self, *args):
                pass

            def call(self, method, path, body=None, query=None):
                raise ship.asset_library.ApiError(401, "GET /v1/apps: HTTP 401 NOT_AUTHORIZED")

            def all(self, path, query=None):
                return self.call("GET", path)

            def close(self):
                pass

        environment = {"ASC_KEY_ID": "id", "ASC_ISSUER_ID": "issuer", "ASC_KEY_P8": FAKE_KEY}
        with mock.patch.dict(os.environ, environment), mock.patch.object(ship.asset_library, "Client", Refusing):
            self.assertEqual(ship.read_apple(), (None, None))
        with mock.patch.dict(os.environ, {"ASC_KEY_ID": ""}):
            self.assertEqual(ship.read_apple(), (None, None))

    def test_the_apple_reads_are_get_only(self):
        calls = []

        class Recording:
            def __init__(self, *args):
                pass

            def call(self, method, path, body=None, query=None):
                calls.append(method)
                return {"data": [{"id": "1"}]} if path == "/v1/apps" else {"data": []}

            def all(self, path, query=None):
                calls.append("GET")
                return []

            def close(self):
                pass

        environment = {"ASC_KEY_ID": "id", "ASC_ISSUER_ID": "issuer", "ASC_KEY_P8": FAKE_KEY}
        with mock.patch.dict(os.environ, environment), mock.patch.object(ship.asset_library, "Client", Recording):
            self.assertEqual(ship.read_apple(), ([], []))
        self.assertEqual(set(calls), {"GET"})


class CatchupTests(unittest.TestCase):
    def test_tagged_but_never_submitted_goes(self):
        self.assertEqual(ship.apple_catchup_blockers(SETTLED, [], "2.0.1"), [])
        prepared = SETTLED + [version("IOS", "2.0.1", "PREPARE_FOR_SUBMISSION")]
        self.assertEqual(ship.apple_catchup_blockers(prepared, [], "2.0.1"), [])

    def test_that_version_submitted_approved_or_live_waits(self):
        for state in ("WAITING_FOR_REVIEW", "IN_REVIEW", "PENDING_DEVELOPER_RELEASE", "READY_FOR_SALE"):
            for platform in ("IOS", "MAC_OS"):
                with self.subTest(state=state, platform=platform):
                    self.assertTrue(ship.apple_catchup_blockers(SETTLED + [version(platform, "2.0.1", state)], [], "2.0.1"))

    def test_that_version_rejected_or_withdrawn_is_left_to_a_human(self):
        for state in ("REJECTED", "METADATA_REJECTED", "DEVELOPER_REJECTED"):
            with self.subTest(state):
                blockers = ship.apple_catchup_blockers(SETTLED + [version("IOS", "2.0.1", state)], [], "2.0.1")
                self.assertTrue(blockers)
        withdrawn = ship.apple_catchup_blockers(SETTLED + [version("IOS", "2.0.1", "DEVELOPER_REJECTED")], [], "2.0.1")
        self.assertTrue(any("a human decides" in line for line in withdrawn), withdrawn)

    def test_unreadable_app_store_connect_waits(self):
        self.assertTrue(ship.apple_catchup_blockers(None, None, "2.0.1"))

    def test_the_catchup_starts_release_on_the_existing_tag_and_creates_none(self):
        commands = ship.plan("catchup", "a" * 40, "v2.0.1", ["apple"], "o/r", "false", "refs/heads/main")
        self.assertEqual([" ".join(command) for command in commands],
                         ["gh workflow run release.yml --repo o/r --ref v2.0.1 -f target=release -f submit=true"])
        android = ship.plan("catchup", "a" * 40, "v2.0.1", ["android"], "o/r", "false", "refs/heads/main")
        self.assertEqual([" ".join(command) for command in android], [
            "gh workflow run release-android.yml --repo o/r --ref v2.0.1 -f track=internal -f status=completed -f listing=upload"])
        self.assertEqual(ship.plan("catchup", "a" * 40, "v2.0.1", ["apple"], "o/r", "true", "refs/heads/main"), [])


class CatchupRulesTests(unittest.TestCase):
    def setUp(self):
        # GitHub is not asked: the runs on the tag did not reach internal testing.
        reached = mock.patch.object(ship.play_catchup.diagnostics_build, "reached_internal", return_value=False)
        reached.start()
        self.addCleanup(reached.stop)

    def test_runs_on_a_tag(self):
        self.assertEqual(ship.tag_runs([], "v2.0.1"), ("none", []))
        self.assertEqual(ship.tag_runs([tag_run("main", 1, "failure")], "v2.0.1"), ("none", []))
        self.assertEqual(ship.tag_runs([tag_run("v2.0.1", 4), tag_run("v2.0.1", 2)], "v2.0.1"), ("passed", [2, 4]))
        self.assertEqual(ship.tag_runs([tag_run("v2.0.1", 4), tag_run("v2.0.1", 5, "cancelled")], "v2.0.1")[0], "failed")
        self.assertEqual(ship.tag_runs([tag_run("v2.0.1", 4, "failure"), tag_run("v2.0.1", 5, status="queued")],
                                       "v2.0.1")[0], "running")

    def test_apple_catchup_rules(self):
        self.assertEqual(ship.apple_catchup("none", [], "v2.0.1")[0::2], (True, False))
        self.assertEqual(ship.apple_catchup("none", ["IOS 2.0.1: IN_REVIEW"], "v2.0.1")[0::2], (False, False))
        self.assertEqual(ship.apple_catchup("running", [], "v2.0.1")[0::2], (False, False))
        self.assertEqual(ship.apple_catchup("failed", [], "v2.0.1")[0::2], (False, True))
        self.assertEqual(ship.apple_catchup("passed", [], "v2.0.1")[0::2], (False, False))

    def test_android_catchup_rules(self):
        self.assertEqual(ship.android_catchup("none", [], [], [], "v2.0.1")[0::2], (True, False))
        self.assertEqual(ship.android_catchup("passed", [7], [1007], [], "v2.0.1")[0::2], (False, False))
        self.assertEqual(ship.android_catchup("passed", [7], [1006], [], "v2.0.1")[0::2], (True, False))
        self.assertEqual(ship.android_catchup("passed", [7, 8], [], [], "v2.0.1")[0::2], (False, True))
        self.assertEqual(ship.android_catchup("failed", [], [], [], "v2.0.1")[0::2], (False, True))
        self.assertEqual(ship.android_catchup("running", [], [], [], "v2.0.1")[0::2], (False, False))
        self.assertEqual(ship.android_catchup("none", [], None, None, "v2.0.1")[0::2], (False, False))

    def test_a_closed_testing_promotion_waiting_is_a_review_in_progress(self):
        self.assertEqual(ship.play_blockers([], []), [])
        same = [{"track": "internal", "releases": [{"status": "completed", "versionCodes": ["1009"]}]},
                {"track": "alpha", "releases": [{"status": "completed", "versionCodes": ["1009"]}]}]
        self.assertEqual(ship.play_blockers(same, [1009]), [])
        behind = [same[0] | {"releases": [{"status": "completed", "versionCodes": ["1010"]}]}, same[1]]
        # A build with live diagnostics stays in internal testing on purpose: no sign of a review.
        for kind, blocked in (("ordinary", True), ("unknown", True), ("diagnostics", False)):
            with self.subTest(kind), mock.patch.object(ship.play_catchup.diagnostics_build, "kind", return_value=kind):
                self.assertEqual(bool(ship.play_blockers(behind, [1009, 1010])), blocked)
        self.assertTrue(ship.play_blockers(None, None))

    def test_the_diagnostics_build_after_each_ordinary_one_does_not_hold_ship_back(self):
        def play(alpha):
            return ([{"track": name, "releases": [{"status": "completed", "versionCodes": [code]}]}
                     for name, code in (("internal", "1011"), ("alpha", alpha))], [1009, 1010, 1011])
        build = ship.play_catchup.diagnostics_build
        with mock.patch.object(build, "kind", lambda code: build.DIAGNOSTICS if code == 1011 else build.ORDINARY), \
                mock.patch.object(build, "reached_internal", return_value=True):
            self.assertEqual(ship.play_blockers(*play("1010")), [])
            # The ordinary build it replaced still waits for a review to end.
            self.assertIn("version code 1010 waits", ship.play_blockers(*play("1009"))[0])

    def test_a_tags_build_google_play_stopped_listing_is_not_sent_again(self):
        for reached, answer in ((True, "internal testing received"), (None, "could not be read")):
            with mock.patch.object(ship.play_catchup.diagnostics_build, "reached_internal", return_value=reached):
                go, lines, human = ship.android_catchup("passed", [7], [1012], [], "v2.0.1")
                self.assertEqual((go, human), (False, False))
                self.assertIn(answer, lines[0])

    def test_a_diagnostics_run_on_main_is_not_the_tags(self):
        runs = [{"head_branch": "main", "status": "completed", "conclusion": "failure", "run_number": 8},
                {"head_branch": "v2.0.1", "status": "completed", "conclusion": "success", "run_number": 7}]
        self.assertEqual(ship.tag_runs(runs, "v2.0.1"), ("passed", [7]))

    def test_the_version_code_is_release_androids(self):
        android = (WORKFLOWS / "release-android.yml").read_text(encoding="utf-8")
        self.assertIn(f"ANDROID_VERSION_CODE=$(({ship.VERSION_CODE_BASE} + GITHUB_RUN_NUMBER))", android)
        ship_yml = (WORKFLOWS / "ship.yml").read_text(encoding="utf-8")
        self.assertIn("PLAY_SERVICE_ACCOUNT_JSON: ${{ secrets.PLAY_SERVICE_ACCOUNT_JSON }}", ship_yml)

    def test_the_google_play_read_never_commits(self):
        calls = []

        class Recording:
            def __init__(self, token):
                pass

            def call(self, method, url, params=None, body=None):
                calls.append((method, url.rsplit("/", 1)[-1]))
                if method == "POST":
                    return {"id": "e1"}
                return {"tracks": []} if url.endswith("/tracks") else {"bundles": [{"versionCode": 1007}]}

        with mock.patch.dict(os.environ, {"PLAY_SERVICE_ACCOUNT_JSON": "{}"}), \
                mock.patch.object(ship.play_status, "Client", Recording), \
                mock.patch.object(ship.play_status, "access_token", lambda account: "token"):
            self.assertEqual(ship.read_play(), ([], [1007]))
        self.assertEqual([method for method, _ in calls], ["POST", "GET", "GET", "DELETE"])
        self.assertFalse(any(":commit" in name for _, name in calls))
        with mock.patch.dict(os.environ, {"PLAY_SERVICE_ACCOUNT_JSON": ""}), mock.patch("builtins.print"):
            self.assertEqual(ship.read_play(), (None, None))


class InfrastructureFailureTests(unittest.TestCase):
    """A failed release is started again once when the infrastructure alone failed it, before any upload; never a test."""

    def decide(self, workflow, jobs, logs=None, attempt=1, annotations=None):
        annotations = annotations or {}
        return ship.infrastructure_failure(
            workflow, {"id": 9, "run_attempt": attempt}, jobs,
            lambda job: annotations.get(job["id"], NOT_ACQUIRED if not job["steps"] else []),
            lambda job: (logs or {}).get(job["id"], ""))

    def test_jobs_never_given_a_runner_and_the_gate_they_stopped_are_infrastructure(self):
        again, why = self.decide("release.yml", UNACQUIRED_RELEASE)
        self.assertTrue(again, why)
        self.assertIn("ipad-13: never given a runner", why)

    def test_a_dependency_download_refused_is_infrastructure(self):
        # Release Android v2.2.0 (run 46073701700): Maven Central's 429 while the tests resolved their jars.
        jobs = [job(1, "Google Play", "failure", steps=[("Check secrets", "success"), ("Tests and listing screenshots", "failure"),
                                                        ("Upload to Google Play", "skipped"), ("Closed testing", "skipped")])]
        again, why = self.decide("release-android.yml", jobs, {1: MAVEN_429})
        self.assertTrue(again, why)
        self.assertIn("429", why)

    def test_a_runner_lost_is_infrastructure(self):
        jobs = [job(1, "Google Play", "failure", "Tests and listing screenshots")]
        again, why = self.decide("release-android.yml", jobs, annotations={
            1: [{"message": "The runner has received a shutdown signal."}]})
        self.assertTrue(again, why)

    def test_a_test_that_failed_is_never_started_again(self):
        # Release v2.3.0 (run 47144063490): a screenshot test failed on the iPad; the gate stopped the upload.
        jobs = [job(1, "App Store screenshots / ipad-13", "failure", "Capture and export, each language"),
                job(2, "TestFlight / App Store Connect", "failure", "App Store screenshots captured")]
        again, why = self.decide("release.yml", jobs, {1: "XCTAssertTrue failed\n** TEST EXECUTE FAILED **\n"})
        self.assertFalse(again, why)
        self.assertIn("ipad-13 failed in Capture and export", why)
        # A test failure is a test failure even when a download was refused in the same log.
        android = [job(1, "Google Play", "failure", "Tests and listing screenshots")]
        log = step_log(REFUSED_429 + "PlayerTest > zaps FAILED\n10 tests completed, 1 failed\n")
        self.assertFalse(self.decide("release-android.yml", android, {1: log})[0])
        # A plain build error, with no network refusal.
        self.assertFalse(self.decide("release-android.yml", android, {1: "e: Unresolved reference: foo\nBUILD FAILED\n"})[0])

    def test_a_refusal_outside_the_failed_steps_error_is_not_its_cause(self):
        android = [job(1, "Google Play", "failure", "Tests and listing screenshots")]
        compile_error = "* What went wrong:\nExecution failed for task ':app:compileDebugKotlin'.\ne: Unresolved reference: foo\n"
        retried = ("Could not GET 'https://repo.maven.apache.org/maven2/x.jar'. Received status code 429 from server: "
                   "Too Many Requests. Retrying.\n")
        for name, log in (("in an earlier step", step_log(compile_error, earlier=retried)),
                          ("earlier in the failed step", step_log(retried + "BUILD OK so far\n" + compile_error)),
                          ("in a log without an error line", REFUSED_429)):
            with self.subTest(name):
                again, why = self.decide("release-android.yml", android, {1: log})
                self.assertFalse(again, why)

    def test_a_run_cancelled_as_a_whole_is_not_the_infrastructure(self):
        jobs = [job(1, "Google Play", "cancelled", "Tests and listing screenshots")]
        again, why = ship.infrastructure_failure("release-android.yml", {"id": 9, "run_attempt": 1, "conclusion": "cancelled"},
                                                 jobs, lambda job: [], lambda job: MAVEN_429)
        self.assertFalse(again, why)
        self.assertIn("cancelled", why)
        # GitHub cancels a run whose only jobs never got a runner: that one is the infrastructure's.
        again, why = ship.infrastructure_failure("release.yml", {"id": 9, "run_attempt": 1, "conclusion": "cancelled"},
                                                 [unacquired_job(3, "App Store screenshots / mac")],
                                                 lambda job: NOT_ACQUIRED, lambda job: "")
        self.assertTrue(again, why)

    def test_never_after_an_upload_step_ran_a_timeout_a_second_attempt_or_a_gate_alone(self):
        uploaded = [unacquired_job(3, "App Store screenshots / mac"),
                    job(5, "TestFlight / App Store Connect", "failure", steps=[
                        ("App Store screenshots captured", "success"), ("iOS → TestFlight", "success"),
                        ("macOS → TestFlight", "failure")])]
        for workflow, jobs, attempt, reason in (
                ("release.yml", uploaded, 1, "step iOS → TestFlight ran"),
                ("release-android.yml", [job(1, "Google Play", "timed_out", "Tests and listing screenshots")], 1, "timed out"),
                ("release.yml", UNACQUIRED_RELEASE, 2, "attempt 2"),
                ("release.yml", [job(5, "TestFlight / App Store Connect", "failure", "App Store screenshots captured")], 1,
                 "only a gate failed")):
            with self.subTest(reason=reason):
                again, why = self.decide(workflow, jobs, attempt=attempt)
                self.assertFalse(again, why)
                self.assertIn(reason, why)

    def test_the_upload_steps_named_are_the_release_workflows_own(self):
        for workflow, names in (("release.yml", ["iOS → TestFlight", "macOS → App Review", "Submit iOS for review",
                                                 "App Store listing", "App Store screenshots"]),
                                ("release-android.yml", ["Upload to Google Play", "Closed testing"])):
            steps = re.findall(r"^      - name: (.+)$", (WORKFLOWS / workflow).read_text(encoding="utf-8"), re.MULTILINE)
            for name in names:
                with self.subTest(workflow=workflow, step=name):
                    self.assertIn(name, steps)
                    self.assertTrue(ship.UPLOAD_STEPS[workflow].search(name))
            for name in ship.CONSEQUENCE_STEPS.get(workflow, ()):
                self.assertIn(name, steps)


class BaselineTests(unittest.TestCase):
    def test_a_good_baseline(self):
        self.assertEqual(ship.baseline_problems("v2.0.0", "2.0.0", True, False), [])

    def test_a_wrong_baseline_is_refused(self):
        for args, reason in ((("v2.0", "2.0.0", True, False), "not 2.0"), (("v2.0.0", "2.0.1", True, False), "not 2.0.0"), (("v2.0.0", "2.0.0", False, False), "not on main"),
                             (("v2.0.0", "2.0.0", True, True), "already exists"), (("2.0.0", "2.0.0", True, False), "not vX.Y"),
                             (("vnext", "2.0.0", True, False), "not vX.Y"), (("v2.0.0", None, True, False), "could not be read")):
            with self.subTest(args):
                problems = ship.baseline_problems(*args)
                self.assertTrue(any(reason in line for line in problems), problems)

    def test_a_baseline_creates_the_tag_alone(self):
        commands = ship.plan("baseline", "a" * 40, "v2.0.0", ["baseline"], "o/r", "false", "refs/heads/main")
        self.assertEqual([" ".join(command) for command in commands],
                         [f"gh api -X POST repos/o/r/git/refs -f ref=refs/tags/v2.0.0 -f sha={'a' * 40}"])
        self.assertEqual(ship.plan("baseline", "a" * 40, "v2.0.0", ["baseline"], "o/r", "true", "refs/heads/main"), [])
        self.assertEqual(ship.plan("baseline", "a" * 40, "v2.0.0", ["baseline"], "o/r", "false", "refs/heads/x"), [])


class PlayReviewTests(unittest.TestCase):
    """CLAUDE.md: a push never cancels or restarts a Google Play review; Ship's Android release neither."""

    def test_ship_sends_android_through_internal_testing_never_straight_to_a_reviewed_track(self):
        commands = ship.plan("ship", "a" * 40, "v2.0.1", ["apple", "android"], "o/r", "false", "refs/heads/main")
        android = next(command for command in commands if "release-android.yml" in command)
        self.assertIn("track=internal", android)
        self.assertIn("listing=upload", android)
        script = (SCRIPTS / "ship.py").read_text(encoding="utf-8")
        for track in ("alpha", "beta", "production"):
            self.assertNotIn(f"track={track}", script)

    def test_internal_testing_keeps_the_review_and_then_goes_to_closed_testing(self):
        android = (WORKFLOWS / "release-android.yml").read_text(encoding="utf-8")
        # Every edit of an internal run commits with ERROR_IF_IN_REVIEW (Fastfile KeepPlayReview), its promotion too.
        self.assertIn("KEEP_PLAY_REVIEW: ${{ (github.event.inputs.track || 'alpha') == 'internal' }}", android)
        self.assertIn("if: env.TRACK == 'internal' && env.DIAGNOSTICS != 'true' && steps.upload.outputs.delivered == 'true'", android)
        self.assertIn("TRACK=alpha RELEASE_STATUS=completed bundle exec fastlane android promote", android)
        # The listing goes up with an internal run when asked (a push's delivery skips it).
        self.assertIn("if: env.TRACK != 'internal' || env.LISTING != 'skip'", android)
        fastfile = (SCRIPTS.parents[1] / "fastlane/Fastfile").read_text(encoding="utf-8")
        self.assertIn('changes_in_review_behavior: "ERROR_IF_IN_REVIEW"', fastfile)
        self.assertIn('keep_review = ENV["KEEP_PLAY_REVIEW"] == "true"', fastfile)
        self.assertIn("skip_upload_changelogs: skip_listing", fastfile)


class PlatformsTests(unittest.TestCase):
    def test_a_shared_gate_stops_both(self):
        self.assertEqual(ship.platforms_to_ship(["no tag"], [], [])[0], [])

    def test_apple_blocked_android_still_goes(self):
        platforms, lines = ship.platforms_to_ship([], ["IOS 2.0.0: IN_REVIEW"], [])
        self.assertEqual(platforms, ["android"])
        self.assertIn("Apple blocked: IOS 2.0.0: IN_REVIEW", lines)

    def test_both_go(self):
        self.assertEqual(ship.platforms_to_ship([], [], [])[0], ["apple", "android"])
        self.assertEqual(ship.platforms_to_ship([], [], ["x"])[0], ["apple"])

    def test_a_busy_release_queue_holds_everything(self):
        idle = {workflow: [{"status": "completed"}] for names in ship.QUEUES.values() for workflow in names}
        self.assertEqual(ship.busy_queues(idle), [])
        for workflow in idle:
            for status in ("queued", "pending", "waiting", "requested", "in_progress"):
                with self.subTest(workflow=workflow, status=status):
                    self.assertEqual(ship.busy_queues({**idle, workflow: [{"status": status}]}), [workflow])
            self.assertTrue(ship.busy_queues({**idle, workflow: None}))


class PlanTests(unittest.TestCase):
    SHA = "a" * 40

    def test_a_dry_run_does_nothing(self):
        for dry_run in ("true", "", "False", "no", "0"):
            with self.subTest(dry_run=dry_run):
                self.assertEqual(ship.plan("ship", self.SHA, "v2.0.1", ["apple", "android"], "o/r", dry_run, "refs/heads/main"), [])

    def test_only_main_ships(self):
        self.assertEqual(ship.plan("ship", self.SHA, "v2.0.1", ["apple", "android"], "o/r", "false", "refs/heads/work"), [])

    def test_the_tag_first_then_what_a_tag_push_starts(self):
        commands = ship.plan("ship", self.SHA, "v2.0.1", ["apple", "android"], "o/r", "false", "refs/heads/main")
        self.assertEqual([" ".join(command) for command in commands], [
            f"gh api -X POST repos/o/r/git/refs -f ref=refs/tags/v2.0.1 -f sha={self.SHA}",
            "gh workflow run release.yml --repo o/r --ref v2.0.1 -f target=release -f submit=true",
            "gh workflow run release-android.yml --repo o/r --ref v2.0.1 -f track=internal -f status=completed -f listing=upload",
        ])

    def test_android_only(self):
        commands = ship.plan("ship", self.SHA, "v2.0.1", ["android"], "o/r", "false", "refs/heads/main")
        self.assertEqual([command[3] for command in commands], ["POST", "release-android.yml"])
        self.assertEqual(ship.plan("ship", self.SHA, "v2.0.1", [], "o/r", "false", "refs/heads/main"), [])


class WorkflowTests(unittest.TestCase):
    def test_the_shipped_paths_are_delivers_own(self):
        deliver = (WORKFLOWS / "deliver.yml").read_text(encoding="utf-8")
        for paths in ship.DELIVER_PATHS.values():
            self.assertIn(f'paths="{paths}"', deliver)

    def test_the_dispatched_inputs_are_what_a_tag_push_does(self):
        release = (WORKFLOWS / "release.yml").read_text(encoding="utf-8")
        # A tag push: TARGET release, the App Store edition, SUBMIT true; by hand the same with these inputs.
        self.assertIn("TARGET: ${{ github.event.inputs.target || 'release' }}", release)
        self.assertIn("EDITION: ${{ github.event.inputs.target == 'release' && 'app-store'", release)
        self.assertIn("SUBMIT: ${{ github.event_name == 'push' || github.event.inputs.submit == 'true' }}", release)
        self.assertIn("(github.event.inputs.target == 'release' && github.event.inputs.submit == 'true')", release)
        # The tag's checks run on a tag ref, whatever the event.
        self.assertIn("if: github.ref_type == 'tag'", release)
        testflight = [line.strip() for line in release.splitlines()
                      if "needs.deliver.result == 'success' && github.ref_type == 'tag'" in line]
        self.assertEqual(len(testflight), 1)
        self.assertIn("(github.event.inputs.target == 'release' && github.event.inputs.submit == 'true')", testflight[0])
        android = (WORKFLOWS / "release-android.yml").read_text(encoding="utf-8")
        self.assertIn("TRACK: ${{ github.event.inputs.track || 'alpha' }}", android)
        self.assertIn("RELEASE_STATUS: ${{ github.event.inputs.status || 'completed' }}", android)
        self.assertIn("github.event.inputs.listing || 'upload' }}", android)

    def test_ship_runs_in_a_queue_of_its_own_and_never_on_production(self):
        text = (WORKFLOWS / "ship.yml").read_text(encoding="utf-8")
        self.assertIn("group: ship\n", text)
        self.assertIn("cancel-in-progress: false", text)
        self.assertNotIn("group: release-apple", text)
        self.assertNotIn("group: release-android", text)
        self.assertIn("default: true", text)
        self.assertIn("run: python3 -I .github/scripts/ship.py", text)
        script = (SCRIPTS / "ship.py").read_text(encoding="utf-8")
        self.assertNotIn("production\"", script.replace("ci_scope.production", ""))
        self.assertNotIn("track=production", script)
        # Nothing here submits by itself: release.yml stays the only workflow with the release lanes.
        self.assertNotIn("fastlane", text)

    def test_only_the_literal_false_on_main_is_real(self):
        text = (WORKFLOWS / "ship.yml").read_text(encoding="utf-8")
        self.assertIn("DRY_RUN: ${{ (github.ref == 'refs/heads/main' && (github.event_name == 'schedule' || "
                      "(github.event_name == 'workflow_dispatch' && !inputs.dry_run))) && 'false' || 'true' }}", text)


class ClosedTrainTests(unittest.TestCase):
    """Apple refuses a build of a version it approved (Release run 52931731400, 90186): no delivery is started for it."""

    def test_only_an_approved_version_at_or_above_closes_it(self):
        for state, name, closed in (("READY_FOR_SALE", "2.3.1", True), ("PENDING_DEVELOPER_RELEASE", "2.3.1", True),
                                    ("REPLACED_WITH_NEW_VERSION", "2.4.0", True), ("READY_FOR_SALE", "2.3.0", False),
                                    ("WAITING_FOR_REVIEW", "2.3.1", False), ("REJECTED", "2.3.1", False),
                                    ("PREPARE_FOR_SUBMISSION", "2.3.1", False)):
            for platform in ("IOS", "MAC_OS"):
                with self.subTest(state=state, name=name, platform=platform):
                    found = ship.closed_trains([version(platform, name, state)], "2.3.1")
                    self.assertEqual(found, [f"{platform} {name}"] if closed else [])
        self.assertEqual(ship.closed_trains(None, "2.3.1"), [])  # unread: the delivery goes

    def test_the_message_and_the_exit_code(self):
        current = ship.APPLE_VERSION.search((ship.SCRIPTS.parents[1] / "project.yml").read_text(encoding="utf-8")).group(1)
        for versions, code in (([version("IOS", current, "READY_FOR_SALE")], 3), ([], 0), (None, 0)):
            output = io.StringIO()
            with mock.patch.object(ship, "read_apple", lambda: (versions, [])), \
                    mock.patch.object(ship.sys, "argv", ["ship.py", "train"]), contextlib.redirect_stdout(output):
                self.assertEqual(ship.main(), code)
            self.assertEqual("Bump the version" in output.getvalue(), code == 3)


@unittest.skipUnless(shutil.which("git"), "git is needed")
class EvaluateTests(unittest.TestCase):
    """The whole decision on a real repository: the night's commit, the last tag, what changed in between."""

    def setUp(self):
        self.root = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.root)
        self.environment = {**os.environ, **GIT_ENVIRONMENT}
        self.git("init", "-q", "-b", "main")
        self.write_version("2.0.0", "2.0.0")
        self.write_notes("first")
        self.write("App/OndoApp.swift", "first")
        self.write("android/app/src/main/Main.kt", "first")
        self.write("fastlane/metadata/review_information/notes.txt", "notes")
        self.released = self.commit("2.0.0")
        self.git("tag", "v2.0.0")
        self.write_version("2.0.1", "2.0.1")
        self.write_notes("second")
        self.write("App/OndoApp.swift", "second")
        self.tested = self.commit("work")
        self.apple = lambda: (SETTLED, [])
        self.runs = {"ci.yml": [night(self.tested)], "android.yml": [night(self.tested)]}
        self.production = {"ci": 0, "android": 0}
        self.queue = {}
        # Google Play: (tracks, version codes of the bundles); runs of the release workflows on a tag's commit.
        self.play = lambda: ([], [])
        # Every build of internal testing is an ordinary one here: GitHub is not asked.
        kind = mock.patch.object(ship.play_catchup.diagnostics_build, "kind", return_value="ordinary")
        kind.start()
        reached = mock.patch.object(ship.play_catchup.diagnostics_build, "reached_internal", return_value=False)
        reached.start()
        self.addCleanup(reached.stop)
        self.addCleanup(kind.stop)
        self.tag_runs = {"release.yml": [], "release-android.yml": []}

    def git(self, *args: str) -> str:
        return subprocess.run(["git", *args], cwd=self.root, env=self.environment, check=True, capture_output=True,
                              text=True).stdout

    def write(self, path: str, text: str):
        file = self.root / path
        file.parent.mkdir(parents=True, exist_ok=True)
        file.write_text(text + "\n", encoding="utf-8")

    def write_version(self, apple: str, android: str):
        self.write("project.yml", f'settings:\n  base:\n    MARKETING_VERSION: "{apple}"\n    SWIFT_VERSION: "6"')
        self.write("android/app/build.gradle.kts",
                   f'android {{\n    versionName = System.getenv("ANDROID_VERSION_NAME") ?: "{android}"\n}}')

    def write_notes(self, text: str, skip: str = None):
        for locale in APPLE_LOCALES:
            if locale != skip:
                self.write(ship.APPLE_NOTES.format(locale=locale), f"{text} {locale}")
        for locale in PLAY_LOCALES:
            if f"play-{locale}" != skip:
                self.write(ship.PLAY_NOTES.format(locale=locale), f"{text} {locale}")

    def commit(self, message: str) -> str:
        self.git("add", "-A")
        self.git("commit", "-q", "-m", message)
        return self.git("rev-parse", "HEAD").strip()

    def api(self, path: str) -> dict:
        for run_id, jobs in getattr(self, "jobs", {}).items():
            if path.endswith(f"/actions/runs/{run_id}/jobs?per_page=100"):
                return {"jobs": jobs}
            for item in jobs:
                if path.endswith(f"/check-runs/{item['id']}/annotations"):
                    return NOT_ACQUIRED if not item["steps"] else []
        for workflow, runs in self.tag_runs.items():
            if f"/workflows/{workflow}/runs?head_sha=" in path:
                return {"workflow_runs": runs, "total_count": len(runs)}
        for workflow, runs in self.runs.items():
            if f"/workflows/{workflow}/runs?event=schedule" in path:
                return {"workflow_runs": runs}
        for workflow in [name for names in ship.QUEUES.values() for name in names]:
            if f"/workflows/{workflow}/runs?" in path:
                if self.queue.get(workflow) == "unreadable":
                    raise RuntimeError("HTTP 502")
                return {"workflow_runs": [{"status": self.queue.get(workflow, "completed")}]}
        raise AssertionError(f"unexpected API call {path}")

    def evaluate(self) -> dict:
        return ship.evaluate("o/r", run_git=self.git, api=self.api, apple=lambda: self.apple(), play=lambda: self.play(),
                             production=lambda workflow, sha: self.production[workflow] if sha == self.tested else 1)

    def assert_no_ship(self, decision: dict, reason: str):
        self.assertEqual(decision["platforms"], [], decision["lines"])
        self.assertTrue(any(reason in line for line in decision["lines"]), decision["lines"])

    def test_ships_both_platforms(self):
        decision = self.evaluate()
        self.assertEqual((decision["sha"], decision["tag"], decision["platforms"]),
                         (self.tested, "v2.0.1", ["apple", "android"]), decision["lines"])

    def test_head_moved_after_the_night_ships_the_nights_commit(self):
        self.write("App/OndoApp.swift", "after the night")
        head = self.commit("later")
        decision = self.evaluate()
        self.assertEqual(decision["sha"], self.tested)
        self.assertNotEqual(decision["sha"], head)
        self.assertEqual(decision["platforms"], ["apple", "android"])
        commands = ship.plan(decision["mode"], decision["sha"], decision["tag"], decision["platforms"], "o/r", "false", "refs/heads/main")
        self.assertIn(f"sha={self.tested}", commands[0])

    def test_nights_on_different_commits_ship_nothing(self):
        self.runs["android.yml"] = [night(self.released)]
        self.assert_no_ship(self.evaluate(), "different commits")

    def test_a_commit_not_on_main_ships_nothing(self):
        self.git("checkout", "-q", "-b", "side", self.released)
        self.write("App/OndoApp.swift", "side")
        side = self.commit("side")
        self.git("checkout", "-q", "main")
        self.runs = {"ci.yml": [night(side)], "android.yml": [night(side)]}
        self.assert_no_ship(self.evaluate(), "not on main")

    def test_long_tests_not_passed_on_the_commit_ship_nothing(self):
        for workflow in ("ci", "android"):
            with self.subTest(workflow):
                self.production = {"ci": 0, "android": 0, workflow: 1}
                self.assert_no_ship(self.evaluate(), f"production {workflow} refused")

    def test_no_tag_ships_nothing(self):
        self.git("tag", "-d", "v2.0.0")
        self.assert_no_ship(self.evaluate(), "no vX.Y.Z tag yet")

    def test_mismatched_versions_ship_nothing(self):
        self.write_version("2.0.1", "2.0.2")
        self.tested = self.commit("mismatch")
        self.runs = {"ci.yml": [night(self.tested)], "android.yml": [night(self.tested)]}
        self.assert_no_ship(self.evaluate(), "differ")

    def test_a_version_not_above_the_last_tag_ships_nothing(self):
        self.git("tag", "v2.0.10", self.released)
        self.assert_no_ship(self.evaluate(), "not above v2.0.10")

    def test_an_existing_tag_ships_nothing(self):
        # A tag of this version is also the highest one: gate b refuses first, gate f stays as a second lock.
        self.git("tag", "v2.0.1", self.released)
        self.assert_no_ship(self.evaluate(), "v2.0.1")

    def test_an_existing_tag_of_this_version_ships_nothing_on_its_own(self):
        # Gate f alone: a tag list that hides the new tag from gate b (a tag not fetched) still finds it by name.
        def run_git(*args):
            if args[:3] == ("tag", "--list", "v*"):
                return "v2.0.0\n"
            if args[:3] == ("tag", "--list", "v2.0.1"):
                return "v2.0.1\n"
            return self.git(*args)
        decision = ship.evaluate("o/r", run_git=run_git, api=self.api, apple=self.apple, play=lambda: self.play(), production=lambda *_: 0)
        self.assert_no_ship(decision, "tag v2.0.1 already exists")

    def test_notes_missing_in_one_language_ship_nothing(self):
        for skip, path in (("fr-FR", ship.APPLE_NOTES.format(locale="fr-FR")),
                           ("play-en-US", ship.PLAY_NOTES.format(locale="en-US"))):
            with self.subTest(skip):
                self.git("reset", "-q", "--hard", self.released)
                self.write_version("2.0.1", "2.0.1")
                self.write_notes("third", skip=skip)
                self.write("App/OndoApp.swift", "third")
                self.tested = self.commit("work")
                self.runs = {"ci.yml": [night(self.tested)], "android.yml": [night(self.tested)]}
                decision = self.evaluate()
                self.assert_no_ship(decision, path)

    def test_nothing_shipped_changed_ships_nothing(self):
        # The version and the notes alone, or with tests and docs: no new app.
        self.git("reset", "-q", "--hard", self.released)
        self.write_version("2.0.1", "2.0.1")
        self.write_notes("third")
        self.write("Packages/IPTVCore/Tests/CoreTests.swift", "test")
        self.write("android/app/src/test/MainTest.kt", "test")
        self.write("docs/RELEASE.md", "doc")
        self.tested = self.commit("work")
        self.runs = {"ci.yml": [night(self.tested)], "android.yml": [night(self.tested)]}
        self.assert_no_ship(self.evaluate(), "nothing the apps ship changed")

    def test_a_busy_or_unreadable_release_queue_ships_nothing(self):
        for workflow, state in (("release.yml", "pending"), ("release-android.yml", "in_progress"),
                                ("play-catchup.yml", "unreadable")):
            with self.subTest(workflow):
                self.queue = {workflow: state}
                self.assert_no_ship(self.evaluate(), "release queue is busy")

    def test_apple_in_review_ships_android_only(self):
        self.apple = lambda: (SETTLED + [version("IOS", "2.0.0", "WAITING_FOR_REVIEW")], [])
        decision = self.evaluate()
        self.assertEqual(decision["platforms"], ["android"])
        self.assertTrue(any(line.startswith("Apple blocked") for line in decision["lines"]))

    def test_app_store_connect_unreadable_ships_android_only(self):
        self.apple = lambda: (None, None)
        self.assertEqual(self.evaluate()["platforms"], ["android"])

    def android_only_shipped(self):
        """v2.0.1 tagged on the tested commit (Google Play got it), then a newer night on the same version."""
        self.git("tag", "v2.0.1", self.tested)
        self.write("docs/RELEASE.md", "later")
        self.night = self.commit("later")
        self.runs = {"ci.yml": [night(self.night)], "android.yml": [night(self.night)]}
        self.production = {"ci": 0, "android": 0}
        # Release Android ran on the tag (run 7: version code 1007) and Google Play holds that bundle.
        self.tag_runs["release-android.yml"] = [tag_run("v2.0.1", 7)]
        self.play = lambda: ([], [1007])

    def evaluate_catchup(self) -> dict:
        tagged = self.tested
        return ship.evaluate("o/r", run_git=self.git, api=self.api, apple=lambda: self.apple(), play=lambda: self.play(),
                             production=lambda workflow, sha: 0 if sha in (tagged, self.night) else 1)

    def test_apple_catches_up_on_the_existing_tag(self):
        self.android_only_shipped()
        decision = self.evaluate_catchup()
        self.assertEqual((decision["mode"], decision["tag"], decision["sha"], decision["platforms"]),
                         ("catchup", "v2.0.1", self.tested, ["apple"]), decision["lines"])
        commands = ship.plan(decision["mode"], decision["sha"], decision["tag"], decision["platforms"], "o/r", "false",
                             "refs/heads/main")
        self.assertEqual([command[3] for command in commands], ["release.yml"])
        self.assertIn("v2.0.1", commands[0])

    def test_no_catchup_once_apple_has_that_version(self):
        self.android_only_shipped()
        for state in ("WAITING_FOR_REVIEW", "IN_REVIEW", "READY_FOR_SALE", "REJECTED", "DEVELOPER_REJECTED"):
            with self.subTest(state):
                self.apple = lambda: (SETTLED + [version("IOS", "2.0.1", state)], [])
                decision = self.evaluate_catchup()
                self.assertEqual(decision["platforms"], [], decision["lines"])
                self.assertTrue(any("Apple catch-up blocked" in line for line in decision["lines"]), decision["lines"])

    def test_a_version_rejected_after_a_release_that_passed_raises_the_alarm(self):
        # The Release run on the tag passed (it submitted the version), then Apple refused it: main still at that version.
        self.android_only_shipped()
        self.tag_runs["release.yml"] = [tag_run("v2.0.1", 5)]
        for state, human in (("REJECTED", True), ("METADATA_REJECTED", True), ("INVALID_BINARY", True),
                             ("WAITING_FOR_REVIEW", False), ("READY_FOR_SALE", False)):
            for platform in ("IOS", "MAC_OS"):
                with self.subTest(state=state, platform=platform):
                    self.apple = lambda: (SETTLED + [version(platform, "2.0.1", state)], [])
                    decision = self.evaluate_catchup()
                    self.assertEqual((decision["platforms"], decision["human"]), ([], human), decision["lines"])
                    self.assertEqual(any(f"Apple rejected {platform} 2.0.1" in line for line in decision["lines"]), human)
        self.apple = lambda: (None, None)
        decision = self.evaluate_catchup()
        self.assertFalse(decision["human"])
        self.assertTrue(any("App Store Connect could not be read" in line for line in decision["lines"]))

    def test_a_rejection_is_heard_whatever_stops_ship(self):
        # The last tag's version was rejected: heard even when an earlier gate stops the rest.
        self.apple = lambda: (SETTLED + [version("IOS", "2.0.0", "REJECTED")], [])
        runs, production = self.runs, self.production
        failed = {"ci.yml": [dict(night(self.tested), conclusion="failure")], "android.yml": [night(self.tested)]}
        for name, now, tests in (("night", failed, production), ("unread", {}, production),
                                 ("long tests", runs, {"ci": 1, "android": 1})):
            with self.subTest(name):
                self.runs, self.production = now, tests
                decision = self.evaluate()
                self.assertEqual((decision["platforms"], decision["human"]), ([], True), decision["lines"])
                self.assertTrue(any("Apple rejected IOS 2.0.0" in line for line in decision["lines"]), decision["lines"])

    def test_no_catchup_of_a_baseline_tag(self):
        # The only tag is the baseline: Ship never submits it.
        self.git("tag", "-d", "v2.0.0")
        self.android_only_shipped()
        self.assert_no_ship(self.evaluate_catchup(), "a baseline tag is never released")

    def test_no_catchup_without_the_long_tests_on_the_tag(self):
        self.android_only_shipped()
        decision = ship.evaluate("o/r", run_git=self.git, api=self.api, apple=self.apple, play=lambda: self.play(),
                                 production=lambda workflow, sha: 0 if sha == self.night else 1)
        self.assert_no_ship(decision, "the long tests did not pass")

    def test_a_review_waiting_on_google_play_holds_android_back_apple_goes(self):
        behind = [{"track": "internal", "releases": [{"status": "completed", "versionCodes": ["1010"]}]},
                  {"track": "alpha", "releases": [{"status": "completed", "versionCodes": ["1009"]}]}]
        for play, reason in (((behind, []), "closed testing is behind"), ((None, None), "could not be read")):
            with self.subTest(reason):
                self.play = lambda: play
                decision = self.evaluate()
                self.assertEqual(decision["platforms"], ["apple"], decision["lines"])
                self.assertTrue(any(line.startswith("Android blocked") and reason in line for line in decision["lines"]),
                                decision["lines"])

    def test_only_the_same_version_string_is_a_catchup(self):
        # 2.1.0 and v2.1 are the same number, not the same version for release.yml: no catch-up, no new ship.
        self.write_version("2.1.0", "2.1.0")
        self.write_notes("fourth")
        self.write("App/OndoApp.swift", "fourth")
        self.tested = self.commit("2.1.0")
        self.git("tag", "v2.1", self.tested)
        self.runs = {"ci.yml": [night(self.tested)], "android.yml": [night(self.tested)]}
        decision = self.evaluate()
        self.assertEqual(decision["mode"], "ship")
        self.assert_no_ship(decision, "not above v2.1")

    def test_apple_catchup_only_when_no_release_ran_on_the_tag(self):
        self.android_only_shipped()
        for run, human in ((tag_run("v2.0.1", 3, status="in_progress"), False), (tag_run("v2.0.1", 3, "failure"), True),
                           (tag_run("v2.0.1", 3), False)):
            with self.subTest(run=run):
                self.tag_runs["release.yml"] = [run, tag_run("main", 2, "failure")]
                decision = self.evaluate_catchup()
                self.assertEqual(decision["platforms"], [], decision["lines"])
                self.assertEqual(decision["human"], human)

    def test_android_catches_up_when_google_play_holds_no_bundle_of_the_tag(self):
        self.android_only_shipped()
        self.apple = lambda: (SETTLED + [version("IOS", "2.0.1", "WAITING_FOR_REVIEW"),
                                         version("MAC_OS", "2.0.1", "WAITING_FOR_REVIEW")], [])
        self.tag_runs["release.yml"] = [tag_run("v2.0.1", 5)]
        self.play = lambda: ([], [1006])
        decision = self.evaluate_catchup()
        self.assertEqual(decision["platforms"], ["android"], decision["lines"])
        commands = ship.plan(decision["mode"], decision["sha"], decision["tag"], decision["platforms"], "o/r", "false",
                             "refs/heads/main")
        self.assertEqual([" ".join(command) for command in commands], [
            "gh workflow run release-android.yml --repo o/r --ref v2.0.1 -f track=internal -f status=completed -f listing=upload"])

    def test_android_catchup_is_capped(self):
        self.android_only_shipped()
        self.tag_runs["release.yml"] = [tag_run("v2.0.1", 5)]
        behind = [{"track": "internal", "releases": [{"status": "completed", "versionCodes": ["1010"]}]},
                  {"track": "alpha", "releases": [{"status": "completed", "versionCodes": ["1009"]}]}]
        for runs, play, human in (([tag_run("v2.0.1", 7), tag_run("v2.0.1", 8)], ([], []), True),
                                  ([tag_run("v2.0.1", 7, "failure")], ([], []), True),
                                  ([tag_run("v2.0.1", 7, status="queued")], ([], []), False),
                                  ([tag_run("v2.0.1", 7)], (behind, []), False),
                                  ([tag_run("v2.0.1", 7)], (None, None), False)):
            with self.subTest(runs=runs, play=play):
                self.tag_runs["release-android.yml"] = runs
                self.play = lambda: play
                decision = self.evaluate_catchup()
                self.assertEqual(decision["platforms"], [], decision["lines"])
                self.assertEqual(decision["human"], human, decision["lines"])

    def evaluate_with_logs(self, logs=None) -> dict:
        tagged = self.tested
        return ship.evaluate("o/r", run_git=self.git, api=self.api, apple=lambda: self.apple(), play=lambda: self.play(),
                             production=lambda workflow, sha: 0 if sha in (tagged, self.night) else 1,
                             text_api=lambda path: (logs or {}).get(path, ""))

    def test_a_release_failed_in_the_infrastructure_only_is_started_again_once(self):
        # v2.3.1: Apple's release lost its macOS runners before any build; Ship starts it again, then leaves attempt 2.
        self.android_only_shipped()
        self.tag_runs["release.yml"] = [{**tag_run("v2.0.1", 4, "failure"), "id": 77, "run_attempt": 1}]
        self.jobs = {77: UNACQUIRED_RELEASE}
        decision = self.evaluate_with_logs()
        self.assertEqual((decision["platforms"], decision["human"], decision["reruns"]), (["apple"], False, {"apple": 77}),
                         decision["lines"])
        commands = ship.plan(decision["mode"], decision["sha"], decision["tag"], decision["platforms"], "o/r", "false",
                             "refs/heads/main", decision["reruns"])
        self.assertEqual(commands, [["gh", "api", "-X", "POST", "repos/o/r/actions/runs/77/rerun"]])
        # Its second attempt failed too: a human.
        self.tag_runs["release.yml"][0]["run_attempt"] = 2
        decision = self.evaluate_with_logs()
        self.assertEqual((decision["platforms"], decision["human"]), ([], True), decision["lines"])

    def test_a_release_android_lost_to_a_maven_429_is_started_again_a_test_failure_is_not(self):
        self.android_only_shipped()
        self.apple = lambda: (SETTLED + [version("IOS", "2.0.1", "WAITING_FOR_REVIEW"),
                                         version("MAC_OS", "2.0.1", "WAITING_FOR_REVIEW")], [])
        self.tag_runs["release.yml"] = [tag_run("v2.0.1", 5)]
        self.tag_runs["release-android.yml"] = [{**tag_run("v2.0.1", 7, "failure"), "id": 88, "run_attempt": 1}]
        self.jobs = {88: [job(8, "Google Play", "failure", steps=[("Tests and listing screenshots", "failure"),
                                                                 ("Upload to Google Play", "skipped")])]}
        self.play = lambda: ([], [])
        for log, platforms, human in ((MAVEN_429, ["android"], False),
                                      (step_log(REFUSED_429 + "10 tests completed, 1 failed\n"), [], True)):
            with self.subTest(log=log[-30:]):
                decision = self.evaluate_with_logs({"repos/o/r/actions/jobs/8/logs": log})
                self.assertEqual((decision["platforms"], decision["human"]), (platforms, human), decision["lines"])

    def test_a_tag_superseded_by_a_newer_version_on_main_is_not_caught_up_but_keeps_its_alarm(self):
        self.android_only_shipped()
        self.write_version("2.0.2", "2.0.2")
        self.commit("2.0.2")
        decision = self.evaluate_with_logs()
        self.assertEqual((decision["mode"], decision["platforms"], decision["human"]), ("catchup", [], False),
                         decision["lines"])
        self.assertTrue(any("v2.0.1 is superseded: main carries 2.0.2" in line for line in decision["lines"]),
                        decision["lines"])
        # A failed or rejected release on it is still heard: 2.0.2 may never ship.
        self.tag_runs["release.yml"] = [{**tag_run("v2.0.1", 4, "failure"), "id": 77, "run_attempt": 2}]
        decision = self.evaluate_with_logs()
        self.assertEqual((decision["platforms"], decision["human"]), ([], True), decision["lines"])
        self.assertTrue(any("a Release run on v2.0.1 failed: a human looks" in line for line in decision["lines"]))
        self.tag_runs["release.yml"] = [tag_run("v2.0.1", 4)]
        self.apple = lambda: (SETTLED + [version("IOS", "2.0.1", "REJECTED")], [])
        decision = self.evaluate_with_logs()
        self.assertEqual(decision["human"], True, decision["lines"])
        self.assertTrue(any("Apple rejected IOS 2.0.1" in line for line in decision["lines"]), decision["lines"])

    def test_a_failed_release_keeps_its_alarm_until_a_newer_tags_release_passes(self):
        # v2.0.0's Apple release failed. Shipping 2.0.1 does not silence it; v2.0.1's own Apple release passing does.
        self.tag_runs["release.yml"] = [tag_run("v2.0.0", 2, "failure")]
        self.tag_runs["release-android.yml"] = [tag_run("v2.0.0", 3)]
        decision = self.evaluate()
        self.assertEqual((decision["platforms"], decision["human"]), (["apple", "android"], True), decision["lines"])
        self.assertTrue(any("a Release run on v2.0.0 failed: a human looks" in line for line in decision["lines"]))
        # v2.0.1 tagged on the tested commit; its Apple release not passed yet: the alarm stays.
        self.git("tag", "v2.0.1", self.tested)
        self.night = self.tested
        self.tag_runs["release-android.yml"] = [tag_run("v2.0.0", 3), tag_run("v2.0.1", 7)]
        self.play = lambda: ([], [1007])

        released, tested = self.released, self.tested
        apple_runs = {released: [tag_run("v2.0.0", 2, "failure")], tested: [tag_run("v2.0.1", 5, status="in_progress")]}
        android_runs = {released: [tag_run("v2.0.0", 3)], tested: [tag_run("v2.0.1", 7)]}
        base_api = self.api

        def api(path):
            for workflow, by_sha in (("release.yml", apple_runs), ("release-android.yml", android_runs)):
                for sha, listed in by_sha.items():
                    if f"/workflows/{workflow}/runs?head_sha={sha}" in path:
                        return {"workflow_runs": listed, "total_count": len(listed)}
            return base_api(path)
        self.api = api
        decision = self.evaluate_catchup()
        self.assertEqual(decision["human"], True, decision["lines"])
        apple_runs[tested] = [tag_run("v2.0.1", 5)]
        decision = self.evaluate_catchup()
        self.assertEqual(decision["human"], False, decision["lines"])

    def test_a_rerun_blocked_by_that_version_already_submitted_is_a_human(self):
        self.android_only_shipped()
        self.tag_runs["release.yml"] = [{**tag_run("v2.0.1", 4, "failure"), "id": 77, "run_attempt": 1}]
        self.jobs = {77: UNACQUIRED_RELEASE}
        self.apple = lambda: (SETTLED + [version("IOS", "2.0.1", "REJECTED"), version("MAC_OS", "2.0.1", "PREPARE_FOR_SUBMISSION")], [])
        decision = self.evaluate_with_logs()
        self.assertEqual((decision["platforms"], decision["human"]), ([], True), decision["lines"])
        self.assertTrue(any("was submitted already" in line for line in decision["lines"]), decision["lines"])

    def test_shipped_changes_under_a_tagged_version_say_to_bump_it(self):
        # v2.3.0, then v2.3.1: main went on changing the apps under the tagged version, and Ship said nothing.
        self.android_only_shipped()
        self.assertEqual(self.evaluate_with_logs().get("warnings", []), [], "a change of the docs ships nothing")
        self.write("android/app/src/main/Main.kt", "newer")
        self.commit("newer")
        warnings = self.evaluate_with_logs()["warnings"]
        self.assertEqual(len(warnings), 1, warnings)
        self.assertIn("since v2.0.1 under the same version 2.0.1, such as android/app/src/main/Main.kt", warnings[0])
        self.assertIn("Bump the version and rewrite the release notes", warnings[0])
        # Once main carries the next version, nothing to say.
        self.write_version("2.0.2", "2.0.2")
        self.commit("2.0.2")
        self.assertEqual(self.evaluate_with_logs().get("warnings", []), [])

    def test_a_ship_of_the_nights_commit_warns_when_main_changed_the_apps_after_it_under_that_version(self):
        self.write("App/OndoApp.swift", "after the night")
        self.commit("after the night")
        decision = self.evaluate()
        self.assertEqual(decision["platforms"], ["apple", "android"], decision["lines"])
        self.assertIn("under the same version 2.0.1, such as App/OndoApp.swift", decision["warnings"][0])

    def test_a_baseline_on_main_with_its_version(self):
        decision = ship.evaluate_baseline("v2.0.1", self.tested, run_git=self.git)
        self.assertEqual((decision["platforms"], decision["sha"]), (["baseline"], self.tested), decision["lines"])
        for tag, sha, reason in (("v2.0.1", self.released, "not 2.0.1"), ("v2.0.0", self.released, "already exists"),
                                 ("v2.0.1", "0" * 40, "not a commit")):
            with self.subTest(tag=tag, reason=reason):
                decision = ship.evaluate_baseline(tag, sha, run_git=self.git)
                self.assertEqual(decision["platforms"], [])
                self.assertTrue(any(reason in line for line in decision["lines"]), decision["lines"])
        self.git("checkout", "-q", "-b", "side")
        self.write("App/OndoApp.swift", "side")
        side = self.commit("side")
        self.git("checkout", "-q", "main")
        decision = ship.evaluate_baseline("v2.0.1", side, run_git=self.git)
        self.assertTrue(any("not on main" in line for line in decision["lines"]), decision["lines"])

    def test_unreadable_night_runs_ship_nothing(self):
        def failing(path):
            raise RuntimeError("HTTP 502")
        decision = ship.evaluate("o/r", run_git=self.git, api=failing, apple=self.apple, play=lambda: self.play(), production=lambda *_: 0)
        self.assert_no_ship(decision, "could not be read")


class MainTests(unittest.TestCase):
    """The I/O: a failure after the tag says how to finish by hand; a dry run starts nothing."""

    def decision(self, platforms):
        return {"mode": "ship", "sha": "a" * 40, "version": "2.0.1", "tag": "v2.0.1", "platforms": platforms, "lines": []}

    def run_main(self, platforms, dry_run, failing_index=None):
        calls = []

        def fake_run(command, capture_output=True, text=True):
            calls.append(command)
            code = 1 if failing_index is not None and len(calls) - 1 == failing_index else 0
            return subprocess.CompletedProcess(command, code, "", "refused" if code else "")

        environment = {"GITHUB_REPOSITORY": "o/r", "DRY_RUN": dry_run, "GITHUB_REF": "refs/heads/main", "GITHUB_STEP_SUMMARY": ""}
        with mock.patch.dict(os.environ, environment), \
                mock.patch.object(ship, "evaluate", lambda repository: self.decision(platforms)), \
                mock.patch.object(ship.subprocess, "run", fake_run), \
                mock.patch("builtins.print") as printed:
            code = ship.main()
        return code, calls, "\n".join(" ".join(str(arg) for arg in call.args) for call in printed.call_args_list)

    def test_a_decision_that_fails_turns_the_run_red_and_starts_nothing(self):
        def failing(repository):
            raise RuntimeError("git missing")
        with mock.patch.dict(os.environ, {"GITHUB_REPOSITORY": "o/r", "DRY_RUN": "false", "GITHUB_REF": "refs/heads/main"}), \
                mock.patch.object(ship, "evaluate", failing), mock.patch.object(ship.subprocess, "run") as run, \
                mock.patch("builtins.print"):
            self.assertEqual(ship.main(), 1)
        run.assert_not_called()

    def test_a_baseline_only_by_hand_with_both_inputs(self):
        for event, tag, sha in (("schedule", "v2.0.0", "a" * 40), ("workflow_dispatch", "v2.0.0", ""),
                                ("workflow_dispatch", "", "a" * 40)):
            with self.subTest(event=event, tag=tag, sha=sha):
                environment = {"GITHUB_REPOSITORY": "o/r", "DRY_RUN": "false", "GITHUB_REF": "refs/heads/main",
                               "GITHUB_EVENT_NAME": event, "BASELINE_TAG": tag, "BASELINE_SHA": sha}
                with mock.patch.dict(os.environ, environment), mock.patch.object(ship.subprocess, "run") as run, \
                        mock.patch("builtins.print"):
                    self.assertEqual(ship.main(), 1)
                run.assert_not_called()

    def test_a_catchup_that_needs_a_human_turns_the_run_red(self):
        decision = {"mode": "catchup", "sha": "a" * 40, "version": "2.0.1", "tag": "v2.0.1", "platforms": [],
                    "lines": ["Apple catch-up: a Release run on v2.0.1 failed"], "human": True}
        environment = {"GITHUB_REPOSITORY": "o/r", "DRY_RUN": "false", "GITHUB_REF": "refs/heads/main", "GITHUB_STEP_SUMMARY": ""}
        with mock.patch.dict(os.environ, environment), mock.patch.object(ship, "evaluate", lambda repository: decision), \
                mock.patch.object(ship.subprocess, "run") as run, mock.patch("builtins.print"):
            self.assertEqual(ship.main(), 1)
        run.assert_not_called()

    def test_warnings_are_annotations_and_keep_the_run_green(self):
        decision = {"mode": "catchup", "sha": "a" * 40, "version": "2.0.1", "tag": "v2.0.1", "platforms": [],
                    "lines": [], "human": False, "warnings": ["main changes 3 shipped file(s). Bump the version"]}
        environment = {"GITHUB_REPOSITORY": "o/r", "DRY_RUN": "false", "GITHUB_REF": "refs/heads/main", "GITHUB_STEP_SUMMARY": ""}
        with mock.patch.dict(os.environ, environment), mock.patch.object(ship, "evaluate", lambda repository: decision), \
                mock.patch.object(ship.subprocess, "run") as run, mock.patch("builtins.print") as printed:
            self.assertEqual(ship.main(), 0)
        run.assert_not_called()
        self.assertIn("::warning::main changes 3 shipped file(s). Bump the version",
                      [call.args[0] for call in printed.call_args_list])

    def test_a_dry_run_starts_nothing(self):
        code, calls, output = self.run_main(["apple", "android"], "true")
        self.assertEqual((code, calls), (0, []))
        self.assertIn("dry run", output)

    def test_a_real_ship_creates_the_tag_then_starts_both(self):
        code, calls, _ = self.run_main(["apple", "android"], "false")
        self.assertEqual(code, 0)
        self.assertEqual([call[:4] for call in calls], [["gh", "api", "-X", "POST"], ["gh", "workflow", "run", "release.yml"],
                                                        ["gh", "workflow", "run", "release-android.yml"]])

    def test_a_tag_that_cannot_be_created_starts_nothing(self):
        code, calls, output = self.run_main(["apple", "android"], "false", failing_index=0)
        self.assertEqual((code, len(calls)), (1, 1))
        self.assertIn("nothing was started", output)

    def test_a_dispatch_that_fails_after_the_tag_says_how_to_finish(self):
        code, calls, output = self.run_main(["apple", "android"], "false", failing_index=1)
        self.assertEqual((code, len(calls)), (1, 2))
        self.assertIn("gh workflow run release-android.yml --repo o/r --ref v2.0.1 -f track=internal", output)

    def test_android_only_says_who_submits_apple(self):
        code, calls, output = self.run_main(["android"], "false")
        self.assertEqual((code, len(calls)), (0, 2))
        self.assertIn("gh workflow run release.yml --repo o/r --ref v2.0.1 -f target=release -f submit=true", output)


if __name__ == "__main__":
    unittest.main()
