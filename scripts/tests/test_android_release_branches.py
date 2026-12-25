"""Exercise the release checks without signing or contacting a store."""

import subprocess
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory

from scripts.tests.test_merge_group_workflows import expression_value
from scripts.tests.workflow_yaml import workflow_data

WORKFLOWS = Path(__file__).resolve().parents[2] / ".github/workflows"
PLAY = workflow_data((WORKFLOWS / "internal-google-play.yml").read_text())
CHECK = workflow_data((WORKFLOWS / "release-version-consistency.yml").read_text())
DELIVER = PLAY["jobs"]["deliver"]
RELEASE_REF = "startsWith(github.ref, 'refs/heads/release/')"


def eligible(ref, switch, event="push"):
    # Supply the two operations outside the shared expression reader's subset.
    condition = DELIVER["if"][3:-2].replace(RELEASE_REF, str(ref.startswith("refs/heads/release/")))
    condition = condition.replace("vars.GHA_ANDROID_DELIVERY", "env.delivery")
    return expression_value(condition, event=event, ref=ref, bindings={"env.delivery": switch})


def guard(delivery):
    if not delivery:
        return CHECK["jobs"]["verify"]["steps"][-1]
    return next((s for s in DELIVER["steps"] if s.get("name") == "Check Android release version"), None)


class AndroidReleaseBranchesTest(unittest.TestCase):
    def test_notes_push_and_dispatch_still_require_the_switch_and_a_branch(self):
        self.assertEqual(PLAY["on"]["push"]["branches"], ["main", "release/*"])
        self.assertEqual(PLAY["on"]["push"]["paths"], ["what_to_test.json", "what_to_test.android.json"])
        self.assertEqual(CHECK["on"]["push"]["branches"], ["release/**"])
        for branch in ("main", "release/1.2.0", "release/android-1.0.0"):
            ref = "refs/heads/" + branch
            for event in ("push", "workflow_dispatch"):
                with self.subTest(branch=branch, event=event):
                    self.assertFalse(eligible(ref, "off", event))
                    self.assertFalse(eligible(ref, "", event))
                    self.assertTrue(eligible(ref, "on", event))
            self.assertFalse(eligible(ref, "on", "pull_request"))
        for ref in ("refs/tags/release/1.2.0", "refs/heads/feature", "refs/heads/release-test"):
            self.assertFalse(eligible(ref, "on", "workflow_dispatch"))

    def test_release_check_runs_after_checkout_before_any_signing_credentials(self):
        steps = DELIVER["steps"]
        check = guard(True)
        self.assertIsNotNone(check)
        self.assertEqual(check["if"], RELEASE_REF)
        index = steps.index(check)
        self.assertTrue(any(s.get("uses", "").startswith("actions/checkout@") for s in steps[:index]))
        self.assertFalse(any("secrets." in str(s) or "build-and-sign-android" in str(s) for s in steps[:index + 1]))
        self.assertEqual(DELIVER["environment"], "google-play-internal")

    def run_check(self, branch, android, ios, *, delivery=False, succeeds=True):
        step = guard(delivery)
        self.assertIsNotNone(step)
        self.assertEqual(step["env"]["RELEASE_BRANCH"], "${{ github.ref_name }}")
        with TemporaryDirectory() as tmp:
            root = Path(tmp)
            if android is not None:
                (root / "android").mkdir()
                data = android if isinstance(android, bytes) else f"versionName={android}\nversionCode=1\n".encode()
                (root / "android/version.properties").write_bytes(data)
            if ios is not None:
                (root / "ios").mkdir()
                (root / "ios/Version.xcconfig").write_text(f"MARKETING_VERSION = {ios}\n")
            result = subprocess.run(["bash", "-eo", "pipefail", "-c", step["run"]], cwd=root,
                                    env={"PATH": "/usr/bin:/bin", "RELEASE_BRANCH": branch},
                                    capture_output=True, text=True)
        output = result.stdout + result.stderr
        self.assertEqual(result.returncode == 0, succeeds, output)
        if not succeeds:
            self.assertIn("::error::", output)
        return output

    def test_android_branch_ignores_ios_and_requires_one_matching_android_version(self):
        for delivery in (False, True):
            self.run_check("release/android-1.0.0", "1.0.0", None, delivery=delivery)
            for value in ("0.1.0", None, "1.0.0\nversionName=1.0.0", "1.0.0\nversionName:0.1.0"):
                self.run_check("release/android-1.0.0", value, "1.0.0", delivery=delivery, succeeds=False)

    def test_carriage_return_cannot_hide_an_android_version_override(self):
        # java.util.Properties reads a bare CR as a line terminator too.
        value = "1.0.0\nversionCode=1\rversionName=9.9.9"
        for delivery in (False, True):
            with self.subTest(delivery=delivery):
                self.run_check("release/android-1.0.0", value, None, delivery=delivery, succeeds=False)
                self.run_check("release/android-1.0.0", "1.0.0 \r", None, delivery=delivery)

    def test_trimmed_values_and_non_utf8_comments(self):
        for delivery in (False, True):
            with self.subTest(delivery=delivery):
                self.run_check("release/android-1.0.0", " 1.0.0 ", None, delivery=delivery)
        notice = self.run_check("release/1.2.0", b"# \xff\nversionName=0.1.0\n", "1.2.0")
        self.assertIn("::notice::", notice)

    def test_version_name_is_independent_of_the_version_code_separator(self):
        for delivery in (False, True):
            with self.subTest(delivery=delivery):
                data = b"versionName=1.0.0\nversionCode = 1\n"
                self.run_check("release/android-1.0.0", data, None, delivery=delivery)
                for duplicate in (b"versionName 2.0.0", b"version\\u004eame=2.0.0", b"version\\\nName=2.0.0"):
                    self.run_check("release/android-1.0.0", data + duplicate, None, delivery=delivery, succeeds=False)

    def test_unsupported_properties_explain_how_to_restore_the_plain_format(self):
        data = b"versionName=1.0.0\nbuild\\ label=internal\n"
        for delivery in (False, True):
            with self.subTest(delivery=delivery):
                error = self.run_check("release/android-1.0.0", data, None, delivery=delivery, succeeds=False)
                self.assertIn("android/version.properties", error)
                self.assertIn("versionName=1.0.0", error)
                self.assertIn("unescaped keys", error)
                self.assertIn("one line per property", error)
        notice = self.run_check("release/1.0.0", data, "1.0.0")
        self.assertIn("::notice::Android", notice)
        self.assertIn("unescaped keys", notice)

    def test_shared_branch_reports_android_eligibility_but_requires_ios(self):
        both = self.run_check("release/1.2.0", "1.2.0", "1.2.0")
        self.assertIn("versionName", both)
        self.assertNotIn("::notice::", both)
        for ios in ("1.1.1", None, "1.2.0\nMARKETING_VERSION = 1.2.0"):
            self.run_check("release/1.2.0", "1.2.0", ios, succeeds=False)
        for value in ("0.1.0", None):
            notice = self.run_check("release/1.2.0", value, "1.2.0")
            self.assertIn("::notice::", notice)
            self.assertIn("Android", notice)
            self.run_check("release/1.2.0", value, "1.2.0", delivery=True, succeeds=False)
        self.run_check("release/1.2.0", "1.2.0", None, delivery=True)

    def test_invalid_release_names_are_explained_and_cannot_deliver(self):
        for branch in ("release/android-abc", "release/1.0", "release/1.0.0/extra", "release/ios-1.0.0"):
            for delivery in (False, True):
                with self.subTest(branch=branch, delivery=delivery):
                    message = self.run_check(branch, "1.0.0", "1.0.0", delivery=delivery, succeeds=False)
                    self.assertIn("release/android-X.Y.Z", message)
                    self.assertIn("release/X.Y.Z", message)
