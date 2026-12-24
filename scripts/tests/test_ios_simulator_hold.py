"""The simulator test hold must stay on one image, on main, and never hide a failure."""

import copy
import io
import json
import os
from contextlib import redirect_stdout
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest import mock

from scripts import ios_simulator_hold as hold
from scripts.tests.workflow_yaml import named_step, workflow_data

ROOT = Path(__file__).resolve().parents[2]
WORKFLOW = ROOT / ".github/workflows/pr-ci-ios-macos.yml"
IMAGE = "20261216.0451.1"
QUEUE = "refs/heads/gh-readonly-queue/main/pr-42-" + "a" * 40


class SimulatorHoldTest(unittest.TestCase):
    def setUp(self):
        self.needs = {
            "changes": {"result": "skipped", "outputs": {}},
            "plan": {"result": "success", "outputs": {"run": "true", "mode": "full", "previous": ""}},
            "build": {"result": "success", "outputs": {
                "evidence_attempt": "1", "image": IMAGE, "simulator_tests": "false"}},
            "tests": {"result": "skipped", "outputs": {}},
        }
        self.queue_only_needs = {
            "changes": {"result": "success", "outputs": {"ios": "true", "error": "false"}},
            "plan": {"result": "success", "outputs": {
                "run": "false", "queue_only": "true", "mode": "full", "previous": ""}},
            "build": {"result": "skipped", "outputs": {}},
            "tests": {"result": "skipped", "outputs": {}},
        }

    @staticmethod
    def pull_request(*labels, base="main"):
        return {"pull_request": {"base": {"ref": base}, "labels": [{"name": name} for name in labels]}}

    def test_only_clear_unlabelled_pull_requests_into_main_leave_the_build_to_the_queue(self):
        malformed = [None, [], {}, {"pull_request": None}, {"pull_request": {"base": {"ref": "main"}}}]
        for labels in (None, {}, "", ["ci:full-ui"], [{}], [{"name": None}]):
            malformed.append({"pull_request": {"base": {"ref": "main"}, "labels": labels}})
        for event, payload, expected in (
            ("pull_request", self.pull_request(), True),
            ("pull_request", self.pull_request("triage"), True),
            ("pull_request", self.pull_request("triage", "ci:full-ui"), False),
            ("pull_request", self.pull_request(base="release/1.1.0"), False),
            ("pull_request", self.pull_request(base="feature/main"), False),
            *((event, self.pull_request(), False)
              for event in ("merge_group", "push", "schedule", "workflow_dispatch", "pull_request_target", "")),
            *(("pull_request", payload, False) for payload in malformed),
        ):
            with self.subTest(event=event, payload=payload):
                self.assertIs(hold.queue_only(event, payload), expected)

    def test_uncertain_classification_builds_on_the_pull_request(self):
        payload = self.pull_request()
        self.assertTrue(hold.ios_queue_only("pull_request", payload, self.queue_only_needs))
        for changes in ({}, {"result": "success"}, {"result": "success", "outputs": {"ios": "true"}},
                        {"result": "success", "outputs": {"error": "false"}},
                        {"result": "success", "outputs": {"ios": "true", "error": "true"}},
                        *({"result": result, "outputs": {"ios": "true", "error": "false"}}
                          for result in ("failure", "cancelled", "skipped"))):
            with self.subTest(changes=changes):
                self.assertFalse(hold.ios_queue_only("pull_request", payload, {"changes": changes}))

    def test_one_switch_ends_the_hold_and_the_queue_only_builds(self):
        with mock.patch.object(hold, "HELD_IMAGE", ""):
            self.assertFalse(hold.queue_only("pull_request", self.pull_request()))
            self.assertFalse(hold.held("pull_request", "main", "refs/pull/42/merge", IMAGE))
            self.assertFalse(hold.held("pull_request", "main", "refs/pull/42/merge", "unknown"))

    def test_queue_only_command_reads_the_event(self):
        for labels, attempt, expected in (((), "1", "true"), ((), "2", "false"), (("ci:full-ui",), "1", "false"),
                                          (None, "1", "false")):
            with self.subTest(labels=labels, attempt=attempt), tempfile.TemporaryDirectory() as temporary:
                path = Path(temporary) / "event.json"
                if labels is not None:  # Otherwise the payload is missing.
                    path.write_text(json.dumps(self.pull_request(*labels)))
                output = io.StringIO()
                with mock.patch.dict(os.environ, {"GITHUB_EVENT_NAME": "pull_request", "GITHUB_EVENT_PATH": str(path),
                                                  "GITHUB_RUN_ATTEMPT": attempt}), \
                        mock.patch("sys.argv", ["hold", "queue-only"]), redirect_stdout(output):
                    hold.main()
                self.assertEqual(output.getvalue(), f"queue_only={expected}\n")

    def test_aggregate_accepts_a_missing_build_only_when_the_queue_builds(self):
        def run(needs, payload, event="pull_request"):
            return self.aggregate(needs, event=event, base="main", ref="refs/pull/42/merge", payload=payload)

        result, summary = run(self.queue_only_needs, self.pull_request())
        self.assertEqual(result.returncode, 0, result.stderr)
        for text in ("not a build or test result", "in the merge queue", "hosted Macs are scarce", "ci:full-ui"):
            self.assertIn(text, summary)

        cases = [("label", self.queue_only_needs, self.pull_request("ci:full-ui"), "pull_request"),
                 ("release base", self.queue_only_needs, self.pull_request(base="release/1.1.0"), "pull_request"),
                 ("no payload", self.queue_only_needs, None, "pull_request"),
                 ("merge group", self.queue_only_needs, self.pull_request(), "merge_group"),
                 ("main push", self.queue_only_needs, self.pull_request(), "push")]
        for job, value in (("plan", "failure"), ("plan", "cancelled"), ("changes", "failure"),
                           *((job, value) for job in ("build", "tests") for value in ("failure", "cancelled", "success"))):
            needs = copy.deepcopy(self.queue_only_needs)
            needs[job]["result"] = value
            if (job, value) == ("build", "success"):
                needs[job]["outputs"]["evidence_attempt"] = "1"
            cases.append((f"{job} {value}", needs, self.pull_request(), "pull_request"))
        for job, key, value in (("plan", "queue_only", ""), ("plan", "queue_only", "false"), ("plan", "run", "true"),
                                ("plan", "previous", "{}"), ("changes", "error", "true"), ("changes", "ios", "")):
            needs = copy.deepcopy(self.queue_only_needs)
            needs[job]["outputs"][key] = value
            cases.append((f"{job} {key}={value}", needs, self.pull_request(), "pull_request"))
        for name, needs, payload, event in cases:
            with self.subTest(case=name):
                result, summary = run(needs, payload, event)
                self.assertEqual(result.returncode, 1, result.stdout)
                self.assertNotIn("green check", summary)

    def test_only_merges_into_main_and_its_nightly_are_held_on_the_exact_image(self):
        for event, base, ref, image, expected in (
            ("pull_request", "main", "refs/pull/42/merge", IMAGE, True),
            ("merge_group", "", QUEUE, IMAGE, True),
            ("pull_request", "main", "refs/pull/42/merge", "20261216.0451.2", False),
            ("pull_request", "main", "refs/pull/42/merge", "20270104.0460.1", False),
            ("merge_group", "", QUEUE, "20261123.0387.2", False),
            ("merge_group", "", QUEUE, "unknown", False),
            ("pull_request", "release/1.1.0", "refs/pull/42/merge", IMAGE, False),
            ("pull_request", "feature/main", "refs/pull/42/merge", IMAGE, False),
            ("merge_group", "", QUEUE.replace("/main/", "/release/1.1.0/"), IMAGE, False),
            ("push", "", "refs/heads/main", IMAGE, True),
            ("push", "", "refs/heads/main", "20270104.0460.1", False),
            ("push", "", "refs/heads/release/1.1.0", IMAGE, False),
            ("merge_group", "", QUEUE, IMAGE + ".2", False),
            ("merge_group", "", QUEUE, IMAGE + "-preview", False),
            ("workflow_dispatch", "", "refs/heads/main", IMAGE, False),
            ("schedule", "", "refs/heads/main", IMAGE, True),
            ("schedule", "", "refs/heads/main", "20270104.0460.1", False),
            ("schedule", "", "refs/heads/main", "unknown", False),
            ("schedule", "", "refs/heads/release/1.1.0", IMAGE, False),
        ):
            with self.subTest(event=event, base=base, ref=ref, image=image):
                self.assertIs(hold.held(event, base, ref, image), expected)

    def decide(self, **patches):
        env = {"GITHUB_EVENT_NAME": "merge_group", "GITHUB_BASE_REF": "", "GITHUB_REF": QUEUE}
        output = io.StringIO()
        with mock.patch.dict(os.environ, env), mock.patch.object(hold, "image_version", **patches), \
                redirect_stdout(output):
            hold.main()
        return output.getvalue()

    def test_unreadable_version_runs_the_tests(self):
        self.assertEqual(self.decide(return_value=IMAGE), f"image={IMAGE}\nsimulator_tests=false\n")
        for problem in (OSError("no report"), ValueError("bad data"), subprocess.TimeoutExpired("ps", 5)):
            with self.subTest(problem=problem):
                self.assertEqual(self.decide(side_effect=problem), "image=unknown\nsimulator_tests=true\n")

    def test_version_comes_from_the_report_or_the_runner_group(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            worker = root / "runner/bin/Runner.Worker"
            worker.parent.mkdir(parents=True)
            (root / "runner/.setup_info").write_text(json.dumps([
                {"group": "Operating System", "detail": "macOS\nVersion: 20260101.0001.1"},
                {"group": "Runner Image", "detail": f"Image: xcode-27-arm64\nVersion: {IMAGE}\nIncluded Software"},
            ]))
            with mock.patch.object(hold.Path, "home", return_value=root):
                with mock.patch.object(hold.subprocess, "run",
                                       return_value=mock.Mock(stdout=f"  77 {worker}\n")):
                    self.assertEqual(hold.image_version(), IMAGE)
                with mock.patch.object(hold.subprocess, "run", return_value=mock.Mock(stdout="  1 /sbin/launchd\n")):
                    self.assertEqual(hold.image_version(), "unknown")
                report = root / "image-generation/output/software-report.md"
                report.parent.mkdir(parents=True)
                report.write_text("- Image Version: 20270104.0460.1\n")
                self.assertEqual(hold.image_version(), "20270104.0460.1")
                for suffix in (".2", "-preview"):
                    report.write_text(f"- Image Version: {IMAGE}{suffix}\n")
                    self.assertEqual(hold.image_version(), IMAGE + suffix)

    def aggregate(self, needs, *, event="merge_group", base="", ref=QUEUE, attempt=1, payload=None):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / "needs.json").write_text(json.dumps(needs))
            build = root / "evidence" / f"ios-evidence-{attempt}-build"
            build.mkdir(parents=True)
            (build / "build-timings.jsonl").write_text("{}")
            (root / "event.json").write_text(json.dumps(payload))
            summary = root / "summary.md"
            result = subprocess.run(
                [sys.executable, "-m", "scripts.ios_ui_smoke", "aggregate", "--event-name", event,
                 "--full-ui-set", "all", "--needs-json", str(root / "needs.json"),
                 "--evidence-root", str(root / "evidence"), "--attempt", str(attempt),
                 "--sha", "b" * 40, "--summary", str(summary)],
                cwd=ROOT, capture_output=True, text=True,
                env={**os.environ, "GITHUB_BASE_REF": base, "GITHUB_REF": ref,
                     "GITHUB_EVENT_PATH": str(root / "event.json")})
            return result, summary.read_text() if summary.exists() else ""

    def test_aggregate_passes_on_the_build_and_says_that_no_test_ran(self):
        for event, base, ref, mode in (("merge_group", "", QUEUE, "full"),
                                       ("push", "", "refs/heads/main", "full"),
                                       ("pull_request", "main", "refs/pull/42/merge", "full"),
                                       ("pull_request", "main", "refs/pull/42/merge", "smoke")):
            with self.subTest(event=event, mode=mode):
                self.needs["plan"]["outputs"]["mode"] = mode
                result, summary = self.aggregate(self.needs, event=event, base=base, ref=ref)
                self.assertEqual(result.returncode, 0, result.stderr)
                for text in (result.stdout, summary):
                    self.assertIn("This green check is not a test result.", text)
                    self.assertIn("no simulator test ran", text)
                    self.assertIn(IMAGE, text)
                    self.assertIn("local test record on the pull request is required", text)

    def test_aggregate_never_accepts_a_failure_or_an_invalid_hold(self):
        def changed(job, **outputs):
            needs = copy.deepcopy(self.needs)
            needs[job]["outputs"].update(outputs)
            return needs

        def result_of(job, value):
            needs = copy.deepcopy(self.needs)
            needs[job]["result"] = value
            return needs

        cases = [
            ("failed build", result_of("build", "failure"), {}),
            ("cancelled build", result_of("build", "cancelled"), {}),
            ("failed plan", result_of("plan", "failure"), {}),
            ("failed tests", result_of("tests", "failure"), {}),
            ("cancelled tests", result_of("tests", "cancelled"), {}),
            ("newer image", changed("build", image="20270104.0460.1"), {}),
            ("unknown image", changed("build", image="unknown"), {}),
            ("tests not held", changed("build", simulator_tests="true"), {}),
            ("missing hold output", changed("build", simulator_tests=""), {}),
            ("reused run", changed("plan", previous="{}"), {}),
            ("missing mode", changed("plan", mode=""), {}),
            ("manual run", self.needs, {"event": "workflow_dispatch", "ref": "refs/heads/main"}),
            ("release pull request", self.needs, {"event": "pull_request", "base": "release/1.1.0",
                                                  "ref": "refs/pull/42/merge"}),
            # The earlier attempt may have failed tests without leaving evidence.
            ("re-run", changed("build", evidence_attempt="2"), {"attempt": 2}),
        ]
        for name, needs, options in cases:
            with self.subTest(case=name):
                result, summary = self.aggregate(needs, **options)
                self.assertEqual(result.returncode, 1, result.stdout)
                self.assertNotIn("green check", summary)

    def test_build_always_runs_and_reports_the_image(self):
        workflow = workflow_data(WORKFLOW.read_text())
        build = workflow["jobs"]["build"]
        names = [step.get("name") for step in build["steps"]]
        check = named_step(workflow, "build", "Check the runner image for the simulator test hold")
        self.assertEqual(check["id"], "hold")
        self.assertNotIn("if", check)
        self.assertLess(names.index(check["name"]), names.index("Build for testing"))
        self.assertNotIn("if", named_step(workflow, "build", "Build for testing"))
        self.assertEqual(named_step(workflow, "build", "Upload structured test evidence")["if"], "always()")
        for key in ("image", "simulator_tests"):
            self.assertEqual(build["outputs"][key], "${{ steps.hold.outputs.%s }}" % key)


if __name__ == "__main__":
    unittest.main()
