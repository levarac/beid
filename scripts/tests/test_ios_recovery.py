"""One Class A retry on a release gate pull request's first attempt; nothing else recovers."""

import copy
import json
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest import mock

from scripts import ios_first_failure as first_failure
from scripts import ios_recovery as recovery
from scripts import ios_ui_smoke as smoke
from scripts.tests.test_ios_ui_smoke import tree, ONE, TWO
from scripts.tests.test_merge_group_workflows import render
from scripts.tests.test_pr_ci_lane_skip import IOS
from scripts.tests.workflow_yaml import named_step, workflow_data

UNIT = "BeidTests/FlowTests/testUnit"
SHA = "a" * 40
TERMINATE = "Failed to terminate org.levarac.beid:42"
HITTABILITY = "Failed to determine hittability of Button: Activation point invalid and no suggested hit points"


def case(test, status):
    return {"nodeType": "Test Case", "nodeIdentifier": test.split("/", 1)[1] + "()", "result": status,
            "durationInSeconds": 1.25}


def lane_tree(*cases):
    return tree([case(test, status) for test, status in cases], unit=False)


def summary(result, failures=()):
    failed = len(failures)
    return {"result": result, "totalTestCount": 1, "passedTests": 1 - failed, "failedTests": failed,
            "skippedTests": 0, "expectedFailures": 0, "testFailures": [
                {"testIdentifierString": test.split("/", 1)[1] + "()", "failureText": text}
                for test, text in failures]}


def two_case_summary(diagnostic):
    return {"result": "Failed", "totalTestCount": 2, "passedTests": 1, "failedTests": 1,
            "skippedTests": 0, "expectedFailures": 0, "testFailures": [
                {"testIdentifierString": "FlowTests/testOne()", "failureText": diagnostic}]}


class ClassificationTests(unittest.TestCase):
    def test_test_authored_failures_are_never_class_a(self):
        # Review N1: XCTUnwrap and XCTFail messages can quote a runner diagnostic.
        for message in (f"XCTUnwrap failed: expected non-nil value of type \"Int\" - {TERMINATE}",
                        f"failed - {TERMINATE}", f"XCTFail: {TERMINATE}",
                        # The runner text first, the test-authored origin later.
                        f"{TERMINATE}\nXCTUnwrap failed: expected non-nil value",
                        f"{TERMINATE} (XCTFail)",
                        f"XCTAssertTrue failed - {TERMINATE}", "Asynchronous wait failed: Exceeded timeout"):
            with self.subTest(message=message):
                self.assertEqual(first_failure.classify(message), ("unknown", "unclassified"))
                tree_ = lane_tree((ONE, "Failed"))
                with self.assertRaises(ValueError):
                    recovery.retry_plan([ONE], [], tree_, summary("Failed", [(ONE, message)]))
        self.assertEqual(first_failure.classify(TERMINATE), ("A", "terminate"))
        self.assertEqual(recovery.retry_plan([ONE], [], lane_tree((ONE, "Failed")),
                                             summary("Failed", [(ONE, TERMINATE)]))["category"], "A")

    def test_boot_and_host_stall_require_an_explicit_failure_before_test_execution(self):
        self.assertEqual(recovery.boot_plan("Failed to boot the device", [ONE])["category"], "A")
        with self.assertRaises(ValueError):
            recovery.boot_plan("Timed out waiting for work", [ONE])
        no_cases = tree(ui=[], unit=False)
        empty = {"result": "Failed", "totalTestCount": 0, "failedTests": 0, "passedTests": 0,
                 "skippedTests": 0, "testFailures": [{"failureText": "Test host is not responding"}]}
        self.assertEqual(recovery.retry_plan([ONE], [], no_cases, empty)["signatures"], ["pre-test-host-stall"])
        empty["testFailures"][0]["failureText"] = "Timed out"
        with self.assertRaises(ValueError):
            recovery.retry_plan([ONE], [], no_cases, empty)


class RetryPlanTests(unittest.TestCase):
    def setUp(self):
        self.tree = tree(unit=False)
        self.tree["testNodes"][0]["children"][0]["children"][0]["children"][0]["result"] = "Failed"
        self.retry_tree = tree(unit=False)
        self.retry_summary = {"result": "Passed", "totalTestCount": 2, "passedTests": 2, "failedTests": 0,
                              "skippedTests": 0, "expectedFailures": 0, "testFailures": []}

    def test_class_a_replays_the_whole_original_lane_without_changing_the_original_tree(self):
        original = json.dumps(self.tree)
        failure = two_case_summary(TERMINATE)
        plan = recovery.retry_plan([ONE, TWO], [], self.tree, failure)
        self.assertEqual(plan, {"category": "A", "selection": [ONE, TWO], "signatures": ["terminate"]})
        effective = recovery.verify_retry([ONE, TWO], [], self.tree, failure,
                                          self.retry_tree, self.retry_summary, plan)
        self.assertEqual(sorted((test, result) for test, result, _ in effective), [(ONE, "Passed"), (TWO, "Passed")])
        self.assertEqual(json.dumps(self.tree), original)

    def test_class_b_unknown_assertions_and_incomplete_evidence_never_retry(self):
        for diagnostic in (HITTABILITY, "App event loop idle notification not received",
                           "XCTAssertTrue failed - Element remained present", "timeout", ""):
            with self.subTest(diagnostic=diagnostic), self.assertRaises(ValueError):
                recovery.retry_plan([ONE, TWO], [], self.tree, two_case_summary(diagnostic))
        failure = two_case_summary(TERMINATE)
        for expected in ([ONE, TWO, "BeidUITests/FlowTests/testOther"], [TWO]):
            with self.assertRaises(ValueError):
                recovery.retry_plan(expected, [], self.tree, failure)
        with self.assertRaises(ValueError):
            recovery.retry_plan([ONE, TWO], [], self.tree, {**failure, "failedTests": 2})

    def test_a_failing_or_partial_retry_keeps_the_verdict_red(self):
        failure = two_case_summary(TERMINATE)
        plan = recovery.retry_plan([ONE, TWO], [], self.tree, failure)
        with self.assertRaises(ValueError):
            recovery.verify_retry([ONE, TWO], [], self.tree, failure, self.tree, self.retry_summary, plan)
        partial = copy.deepcopy(self.retry_tree)
        del partial["testNodes"][0]["children"][0]["children"][0]["children"][1]
        with self.assertRaises(ValueError):
            recovery.verify_retry([ONE, TWO], [], self.tree, failure, partial,
                                  {**self.retry_summary, "totalTestCount": 1, "passedTests": 1}, plan)
        with self.assertRaises(ValueError):
            recovery.verify_retry([ONE, TWO], [], self.tree, failure, self.retry_tree,
                                  {**self.retry_summary, "testFailures": [{"failureText": TERMINATE}]}, plan)


def write_json(folder, name, data):
    (folder / name).write_text(json.dumps(data))


def recovered_lane(folder, *, run_id="6", sha=SHA, retry_device="00000000-0000-4100-b000-000000000002"):
    folder.mkdir(parents=True, exist_ok=True)
    plan = {"category": "A", "selection": [ONE], "signatures": ["terminate"]}
    write_json(folder, "test-tree.json", lane_tree((ONE, "Failed")))
    write_json(folder, "test-summary.json", summary("Failed", [(ONE, TERMINATE)]))
    write_json(folder, "test-first-failures.json",
               {"schema": 1, "first_failures": [{"class": "A", "signature": "terminate", "test": "FlowTests/testOne()"}]})
    write_json(folder, "test-retry-tree.json", lane_tree((ONE, "Passed")))
    write_json(folder, "test-retry-summary.json", summary("Passed"))
    write_json(folder, "test-recovery.json", {
        "plan": plan, "origin": "tests", "run_attempt": 1, "run_id": run_id, "sha": sha,
        "original_device": "00000000-0000-4100-b000-000000000001", "retry_device": retry_device})


class VerifiedFolderTests(unittest.TestCase):
    def test_receipt_binds_the_run_head_and_a_new_simulator(self):
        with tempfile.TemporaryDirectory() as path:
            folder = Path(path) / "ui-1"
            recovered_lane(folder)
            self.assertEqual(len(recovery.verified_folder(folder, [ONE], [], run_id=6, sha=SHA)), 1)
            for run_id, sha in ((7, SHA), (6, "b" * 40), (None, SHA)):
                with self.subTest(run_id=run_id, sha=sha), self.assertRaises(ValueError):
                    recovery.verified_folder(folder, [ONE], [], run_id=run_id, sha=sha)
            recovered_lane(folder, retry_device="00000000-0000-4100-b000-000000000001")
            with self.assertRaises(ValueError):
                recovery.verified_folder(folder, [ONE], [], run_id=6, sha=SHA)

    def test_a_receipt_claiming_class_b_or_a_b_original_is_rejected(self):
        with tempfile.TemporaryDirectory() as path:
            folder = Path(path) / "ui-1"
            recovered_lane(folder)
            receipt = json.loads((folder / "test-recovery.json").read_text())
            write_json(folder, "test-recovery.json", {**receipt, "plan": {**receipt["plan"], "category": "B"}})
            with self.assertRaises(ValueError):
                recovery.verified_folder(folder, [ONE], [], run_id=6, sha=SHA)
            recovered_lane(folder)
            write_json(folder, "test-summary.json", summary("Failed", [(ONE, HITTABILITY)]))
            with self.assertRaises(ValueError):
                recovery.verified_folder(folder, [ONE], [], run_id=6, sha=SHA)


class AggregateRecoveryTests(unittest.TestCase):
    """The aggregate CLI with one recovered lane in a two-shard release gate."""

    def run_aggregate(self, attempts, *, event="pull_request", base_ref="", current_attempt=1,
                      build_attempt=1, run_id="6"):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            gate = root / "gate.json"
            gate.write_text(json.dumps([ONE, TWO]))
            needs = {"changes": {"result": "success", "outputs": {"ios": "true", "error": "false"}},
                     "plan": {"result": "success", "outputs": {"run": "true", "mode": "full"}},
                     "build": {"result": "success", "outputs": {"evidence_attempt": str(build_attempt)}},
                     "tests": {"result": "success"}}
            write_json(root, "needs.json", needs)
            manifest = {"sha": SHA, "mode": "full", "ui_scope": "release-gate", "unit": [UNIT], "ui": [ONE, TWO],
                        "shards": [[ONE], [TWO]], "iphone_skips": [], "unit_skips": []}
            enumeration = {"values": [{"name": "Beid", "children": [
                {"name": "BeidTests", "children": [{"name": "FlowTests", "children": [{"name": "testUnit()"}]}]},
                {"name": "BeidUITests", "children": [{"name": "FlowTests", "children": [
                    {"name": "testOne()"}, {"name": "testTwo()"}]}]}]}]}
            unit = tree([])
            unit["testNodes"][0]["children"].pop()
            evidence = root / "evidence"
            for attempt, lanes in attempts.items():
                for lane, kind in lanes.items():
                    folder = evidence / f"ios-evidence-{attempt}-{lane}"
                    folder.mkdir(parents=True)
                    if lane == "build":
                        write_json(folder, "manifest.json", manifest)
                        write_json(folder, "enumerated-tests.json", enumeration)
                    elif lane == "unit":
                        write_json(folder, "test-tree.json", unit)
                    elif kind == "recovered":
                        recovered_lane(folder)
                    else:
                        test = ONE if lane == "ui-1" else TWO
                        write_json(folder, "test-tree.json", lane_tree((test, kind)))
            output = root / "summary.md"
            argv = ["ios_ui_smoke", "aggregate", "--event-name", event, "--full-ui-set", "release-gate",
                    "--needs-json", str(root / "needs.json"), "--evidence-root", str(evidence),
                    "--attempt", str(current_attempt), "--sha", SHA, "--summary", str(output),
                    "--merge-group-base-ref", base_ref]
            with mock.patch.object(smoke, "RELEASE_GATE", gate), mock.patch.object(sys, "argv", argv), \
                    mock.patch.dict(os.environ, {"GITHUB_RUN_ID": run_id}), \
                    mock.patch("sys.stdout"), mock.patch("sys.stderr") as stderr:
                code = smoke.main()
            errors = "".join(str(call.args[0]) for call in stderr.write.call_args_list if call.args)
            return code, output.read_text() if output.exists() else "", errors

    FIRST = {"build": None, "unit": None, "ui-1": "recovered", "ui-2": "Passed"}

    def test_first_attempt_of_a_release_gate_pull_request_accepts_one_recovered_lane(self):
        code, output, errors = self.run_aggregate({1: self.FIRST})
        self.assertEqual(code, 0, errors)
        self.assertIn("first failures retained, recovered lanes: ui-1", output)
        self.assertIn("all 3 cases accounted for", output)

    def test_recovered_attempt_one_lane_never_combines_with_a_lane_from_attempt_two(self):
        # Review B1: ui-1 recovered in attempt 1, ui-2 failed and was re-run alone.
        first = {**self.FIRST, "ui-2": "Failed"}
        for build_attempt, rebuilt in ((1, {"ui-2": "Passed"}), (2, {"build": None, "ui-2": "Passed"})):
            with self.subTest(build_attempt=build_attempt):
                code, _, errors = self.run_aggregate({1: first, 2: rebuilt}, current_attempt=2,
                                                     build_attempt=build_attempt)
                self.assertEqual(code, 1)
                self.assertIn("not attempt 2", errors)
        # A recovery folder is never accepted in a later attempt, even when complete.
        code, _, errors = self.run_aggregate({2: self.FIRST}, current_attempt=2, build_attempt=2)
        self.assertEqual(code, 1)
        self.assertIn("recovery on a later attempt", errors)

    def test_first_attempt_of_the_release_merge_group_accepts_one_recovered_shard(self):
        code, output, errors = self.run_aggregate({1: self.FIRST}, event="merge_group",
                                                  base_ref="refs/heads/ci/release-merge-queue-scratch")
        self.assertEqual(code, 0, errors)
        self.assertIn("first failures retained, recovered lanes: ui-1", output)

    def test_release_merge_group_rejects_more_than_one_recovery(self):
        two_recoveries = {**self.FIRST, "ui-2": "recovered"}
        code, _, errors = self.run_aggregate({1: two_recoveries}, event="merge_group",
                                             base_ref="refs/heads/ci/release-merge-queue-scratch")
        self.assertEqual(code, 1)
        self.assertIn("more than one retry", errors)

    def test_main_merge_group_and_other_events_never_recover(self):
        for event in ("merge_group", "push", "schedule", "workflow_dispatch"):
            with self.subTest(event=event):
                code, _, errors = self.run_aggregate({1: self.FIRST}, event=event, base_ref="refs/heads/main")
                self.assertEqual(code, 1)
                self.assertIn("unexpected retry", errors)

    def test_recovery_from_another_run_or_without_a_receipt_fails(self):
        code, _, errors = self.run_aggregate({1: self.FIRST}, run_id="7")
        self.assertEqual(code, 1)
        self.assertIn("another run or head", errors)


class WorkflowLimitTests(unittest.TestCase):
    def setUp(self):
        self.workflow = workflow_data(IOS.read_text())
        self.tests = self.workflow["jobs"]["tests"]

    def evaluate(self, template, event, attempt=1, scope="release-gate", base_ref=""):
        return render(template, event=event, ref="refs/pull/42/merge", attempt=attempt,
                      bindings={"needs.plan.outputs.full_ui_set": scope, "matrix.lane": "ui-1",
                                "github.event.merge_group.base_ref": base_ref})

    def test_retry_and_longer_job_limit_only_on_the_first_attempt_for_the_release_ui_selection(self):
        recoverable = self.tests["env"]["RECOVERABLE"]
        limit = self.tests["timeout-minutes"]
        release = "refs/heads/ci/release-merge-queue-scratch"
        for event, attempt, scope, base_ref, allowed in (
            ("pull_request", 1, "release-gate", "", True),
            ("pull_request", 2, "release-gate", "", False),
            ("pull_request", 1, "all", "", False),
            ("merge_group", 1, "release-gate", release, True),
            ("merge_group", 2, "release-gate", release, False),
            ("merge_group", 1, "all", release, False),
            ("merge_group", 1, "release-gate", "refs/heads/main", False),
            ("schedule", 1, "all", "", False),
        ):
            with self.subTest(event=event, attempt=attempt, scope=scope, base_ref=base_ref):
                self.assertEqual(self.evaluate(recoverable, event, attempt, scope, base_ref), str(allowed))
                self.assertEqual(int(self.evaluate(limit, event, attempt, scope, base_ref)), 115 if allowed else 55)
        retry = named_step(self.workflow, "tests", "Execute one isolated retry")
        self.assertIn("env.RECOVERABLE == 'true'", retry["if"])
        self.assertEqual(retry["timeout-minutes"],
                         named_step(self.workflow, "tests", "Execute full-mode test lane")["timeout-minutes"])
        text = IOS.read_text()
        self.assertEqual(text.count('[[ "$RECOVERABLE" == true ]]'), 1)
        self.assertEqual(text.count('[[ "$code" == 65 && "$RECOVERABLE" == true ]]'), 1)

    def test_group_retry_requires_the_run_wide_artifact_reservation(self):
        steps = self.tests["steps"]
        names = [step.get("name") for step in steps]
        plan = named_step(self.workflow, "tests", "Validate merge group retry eligibility")
        claim = named_step(self.workflow, "tests", "Reserve the merge group retry")
        retry = named_step(self.workflow, "tests", "Execute one isolated retry")
        self.assertEqual(sorted(names.index(name) for name in ("Publish original failure evidence",
                         plan["name"], claim["name"], retry["name"])),
                         [names.index(name) for name in ("Publish original failure evidence",
                          plan["name"], claim["name"], retry["name"])])
        self.assertIn("scripts.ios_recovery plan", plan["run"])
        self.assertIn(f"steps.{plan['id']}.outcome == 'success'", claim["if"])
        self.assertEqual(claim["with"]["name"], "ios-merge-group-retry")
        self.assertEqual(claim["with"]["overwrite"], "false")
        self.assertEqual(claim["with"]["if-no-files-found"], "error")
        self.assertIn(f"steps.{claim['id']}.outputs.artifact-id != ''", retry["if"])

    def test_steps_that_can_hang_have_their_own_limits(self):
        # Review S4: a stalled boot or collection must not hold a macOS slot for the job limit.
        limits = {name: int(named_step(self.workflow, "tests", name)["timeout-minutes"]) for name in (
            "Boot shard-owned simulator", "Collect shard structured results", "Report original test failures",
            "Publish original failure evidence", "Delete retry simulator", "Upload shard test evidence")}
        self.assertEqual(limits["Boot shard-owned simulator"], 10)
        self.assertEqual(limits["Collect shard structured results"], 5)
        self.assertTrue(all(0 < value <= 10 for value in limits.values()), limits)
        self.assertTrue(recovery.BOOT_SECONDS <= 600 and recovery.COLLECT_SECONDS <= 300)

    def test_original_evidence_is_published_before_the_retry_and_kept_from_the_aggregate(self):
        names = [step.get("name") for step in self.tests["steps"]]
        self.assertLess(names.index("Publish original failure evidence"), names.index("Execute one isolated retry"))
        original = named_step(self.workflow, "tests", "Publish original failure evidence")
        self.assertTrue(original["with"]["name"].startswith("ios-original-"))
        text = IOS.read_text()
        for removed in ("ios_flake_history", "ios_quarantine", "ios-b-filing", "issues: read"):
            self.assertNotIn(removed, text)


if __name__ == "__main__":
    unittest.main()
