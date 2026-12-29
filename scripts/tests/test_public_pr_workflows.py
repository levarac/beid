"""Public PRs must never route repository code to persistent runners."""

import re
import unittest
from pathlib import Path

from scripts.tests.workflow_yaml import workflow_data

ROOT = Path(__file__).resolve().parents[2]
WORKFLOWS = ROOT / ".github/workflows"

BASE_HOSTED_RUNNERS = {"ubuntu-24.04", "ubuntu-24.04-arm", "macos-26"}


def allowed_hosted_runners(path: Path) -> set[str]:
    if path.name in {"pr-ci-ios-macos.yml", "ios-release-cache-seed.yml", "main-ios-release-build.yml",
                     "main-ios-nightly.yml"}:
        return BASE_HOSTED_RUNNERS | {"xcode-27"}
    return BASE_HOSTED_RUNNERS


class PublicPrWorkflowTests(unittest.TestCase):
    def test_every_pr_job_uses_a_literal_hosted_runner(self):
        checked = 0
        for path in WORKFLOWS.glob("*.yml"):
            text = path.read_text()
            if not re.search(r"^  pull_request(?:_target)?:", text, re.M):
                continue
            runners = re.findall(r"^    runs-on: (.+)$", text, re.M)
            self.assertTrue(runners, path.name)
            for runner in runners:
                with self.subTest(workflow=path.name, runner=runner):
                    self.assertIn(
                        runner,
                        allowed_hosted_runners(path),
                    )
                checked += 1
        self.assertGreaterEqual(checked, 7)

    def test_pr_build_lanes_report_every_head_without_workflow_path_filters(self):
        for name in ("pr-ci-ios-macos.yml", "pr-ci-lab-cli.yml"):
            text = (WORKFLOWS / name).read_text()
            pr = text.split("  pull_request:\n", 1)[1].split("  push:\n", 1)[0]
            expected = ("types: [opened, synchronize, reopened, ready_for_review, labeled, closed]"
                        if name == "pr-ci-ios-macos.yml" else
                        "types: [opened, synchronize, reopened, ready_for_review]")
            self.assertIn(expected, pr)
            self.assertNotIn("paths:", pr)
            self.assertNotIn("informational", text)
        for name in ("pr-ci.yml", "pr-ci-ios-macos.yml", "pr-ci-lab-cli.yml"):
            text = (WORKFLOWS / name).read_text()
            for job_id, job in workflow_data(text)["jobs"].items():
                for step in (s for s in job["steps"] if s.get("uses", "").startswith("actions/checkout@")):
                    source = step["with"]["ref"]
                    if name == "pr-ci-ios-macos.yml" and job_id in ("changes", "plan"):
                        self.assertEqual(source, "${{ github.event.pull_request.base.sha || github.sha }}")
                    elif job_id == "ios-simulator":
                        self.assertEqual(source, "${{ (needs.plan.outputs.previous || needs.plan.outputs.queue_only == 'true') && github.event.pull_request.base.sha || github.event.pull_request.head.sha || github.sha }}")
                    else:
                        self.assertEqual(source, "${{ github.event.pull_request.head.sha || github.sha }}")
                    self.assertIn(step["with"]["persist-credentials"], (False, "false"))

    def test_macos_builds_pin_the_available_xcode(self):
        for name, version in (
            ("pr-ci-ios-macos.yml", "27.2"),
            ("ios-release-cache-seed.yml", "27.2"),
            ("main-ios-release-build.yml", "27.2"),
            ("pr-ci-lab-cli.yml", "26.5"),
        ):
            text = (WORKFLOWS / name).read_text()
            self.assertIn(f"DEVELOPER_DIR: /Applications/Xcode_{version}.app/Contents/Developer", text)
            self.assertNotIn("for app in /Applications/Xcode*.app", text)

    def test_every_simulator_runtime_check_names_the_ci_runtime(self):
        checked = {}
        for path in WORKFLOWS.glob("*.yml"):
            names = set(re.findall(r'item\.get\("name"\) == "([^"]+)"', path.read_text()))
            if names:
                checked[path.name] = names
        # The unsigned Release build has no check: it compiles for devices only.
        self.assertEqual(checked, {"pr-ci-ios-macos.yml": {"iOS 27.2"}, "ios-release-cache-seed.yml": {"iOS 27.2"}})

    def test_public_pr_workflows_have_no_secrets(self):
        for path in WORKFLOWS.glob("*.yml"):
            text = path.read_text()
            if re.search(r"^  pull_request(?:_target)?:", text, re.M):
                self.assertNotRegex(text, r"\$\{\{[^}]*secrets[.\[]", path.name)
        text = (WORKFLOWS / "pr-ci.yml").read_text()
        self.assertIn("SKIPPED", text)
        self.assertIn("not a passing comparison", text)

    def test_all_actions_are_pinned_and_annotated(self):
        composite = ROOT / ".github/actions/ios-release-cache/action.yml"
        for path in [*WORKFLOWS.glob("*.yml"), composite]:
            for action in re.findall(r"(?m)^\s+(?:- )?uses: (.+)$", path.read_text()):
                if action == "./.github/actions/ios-release-cache":
                    self.assertIn(path.name, {"pr-ci-ios-macos.yml", "ios-release-cache-seed.yml"})
                    self.assertLess(path.read_text().index("uses: actions/checkout@"), path.read_text().index(action))
                    continue
                self.assertRegex(action, r"^[\w/-]+@[0-9a-f]{40} # v[\w.]+$", path.name)

    def test_every_runner_is_hosted(self):
        for path in WORKFLOWS.glob("*.yml"):
            for runner in re.findall(r"(?m)^    runs-on: (.+)$", path.read_text()):
                self.assertIn(runner, allowed_hosted_runners(path))

    def test_secret_lanes_are_branch_and_environment_protected(self):
        for name, environment in (("internal-google-play.yml", "google-play-internal"),
                                  ("trusted-parallax-comparison.yml", "parallax-comparison")):
            text = (WORKFLOWS / name).read_text()
            self.assertNotRegex(text, r"(?m)^  (pull_request|pull_request_target|workflow_run):")
            self.assertIn("github.ref == 'refs/heads/main'", text)
            if name == "trusted-parallax-comparison.yml":
                self.assertNotIn("refs/heads/release/", text)
                self.assertEqual(workflow_data(text)["on"]["push"]["branches"], ["main"])
            self.assertIn("    environment: " + environment, text)
            self.assertIn("  workflow_dispatch:", text)

    def test_latest_main_comparison_supersedes_stale_approval_waiters(self):
        text = (WORKFLOWS / "trusted-parallax-comparison.yml").read_text()
        concurrency = text.split("\nconcurrency:\n", 1)[1].split("\njobs:\n", 1)[0]
        self.assertRegex(concurrency, r"(?m)^  group: trusted-parallax-comparison-\$\{\{ github\.ref \}\}$")
        self.assertRegex(concurrency, r"(?m)^  cancel-in-progress: true$")

    def test_every_secret_reference_belongs_to_an_approved_protected_job(self):
        approved = {
            ("internal-google-play.yml", "deliver"): "google-play-internal",
            ("trusted-parallax-comparison.yml", "compare"): "parallax-comparison",
        }
        found = set()
        secret = re.compile(r"\$\{\{[^}]*secrets[.\[]")
        for path in WORKFLOWS.glob("*.yml"):
            text = path.read_text()
            preamble, jobs = text.split("\njobs:\n", 1)
            self.assertNotRegex(preamble, secret, path.name)
            blocks = re.split(r"(?m)^  ([\w-]+):\n", jobs)
            for job, block in zip(blocks[1::2], blocks[2::2]):
                if not secret.search(block):
                    continue
                key = (path.name, job)
                with self.subTest(workflow=path.name, job=job):
                    self.assertIn(key, approved)
                    self.assertIn("    environment: " + approved[key] + "\n", block)
                    self.assertIn("github.ref == 'refs/heads/main'", block)
                    self.assertNotRegex(preamble, r"(?m)^  (pull_request|pull_request_target|workflow_run):")
                found.add(key)
        self.assertEqual(found, set(approved))

    def test_ios_delivery_is_not_reachable_from_actions(self):
        for name in ("internal-testflight.yml", "release-testflight.yml"):
            self.assertFalse((WORKFLOWS / name).exists())
        for path in WORKFLOWS.glob("*.yml"):
            self.assertNotIn("build-and-upload-ios.sh", path.read_text())

    def test_default_permissions_are_read_only(self):
        for path in WORKFLOWS.glob("*.yml"):
            text = path.read_text()
            baseline = text.split("permissions:\n", 1)[1].split("\n\n", 1)[0]
            self.assertEqual(baseline.strip(), "contents: read", path.name)
            writes = re.findall(r"(?m)^\s+([\w-]+): write$", text)
            expected = ["pull-requests"] if path.name == "release-notes-warning.yml" else []
            self.assertEqual(writes, expected, path.name)

    def test_privileged_pr_metadata_workflow_never_checks_out_code(self):
        for path in WORKFLOWS.glob("*.yml"):
            text = path.read_text()
            if re.search(r"^  pull_request_target:", text, re.M):
                self.assertNotIn("actions/checkout", text, path.name)
                self.assertNotIn("pull_request.head.sha", text, path.name)


if __name__ == "__main__":
    unittest.main()
