"""The release queue grants at most one recovery after checking all originals."""

import importlib.util
import json
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest import mock

from scripts import ios_ui_smoke as smoke
from scripts.tests.test_ios_recovery import ONE, SHA, TWO, UNIT, lane_tree, summary, write_json
from scripts.tests.test_ios_ui_smoke import tree
from scripts.tests.test_merge_group_workflows import render
from scripts.tests.test_pr_ci_lane_skip import IOS
from scripts.tests.workflow_yaml import named_step, workflow_data

RELEASE_REF = "refs/heads/release/1.1.0"
RUN = "6"
BUILD = "ios-evidence-1-build"
DECISION = f"ios-group-decision-{RUN}-1-{SHA}"
RETRY = f"ios-group-recovery-{RUN}-1-{SHA}"
LANES = {"unit": UNIT, "ui-1": ONE, "ui-2": TWO}
DEVICE = "00000000-0000-4100-b000-0000000000"
MANIFEST = {"sha": SHA, "mode": "full", "ui_scope": "release-gate", "unit": [UNIT], "ui": [ONE, TWO],
            "shards": [[ONE], [TWO]], "iphone_skips": [], "unit_skips": []}
ENUMERATION = {"values": [{"name": "Beid", "children": [
    {"name": "BeidTests", "children": [{"name": "FlowTests", "children": [{"name": "testUnit()"}]}]},
    {"name": "BeidUITests", "children": [{"name": "FlowTests", "children": [
        {"name": "testOne()"}, {"name": "testTwo()"}]}]}]}]}


def passed_tree(lane):
    if lane != "unit":
        return lane_tree((LANES[lane], "Passed"))
    payload = tree([])
    payload["testNodes"][0]["children"].pop()
    return payload


def failure_artifact(lane):
    return f"ios-original-1-{lane}"


class GroupEvidenceTests(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.originals = self.root / "originals"
        (self.originals / BUILD).mkdir(parents=True)
        write_json(self.originals / BUILD, "manifest.json", MANIFEST)
        write_json(self.originals / BUILD, "enumerated-tests.json", ENUMERATION)
        self.group = self.root / "group"
        self.group.mkdir()
        self.names = [BUILD, *(f"ios-evidence-1-{lane}" for lane in LANES)]
        self.needs = {
            "plan": {"result": "success", "outputs": {"run": "true", "mode": "full", "full_ui_set": "release-gate"}},
            "build": {"result": "success", "outputs": {"evidence_attempt": "1", "tested_sha": SHA}},
            "tests": {"result": "success"},
        }
        for lane in LANES:
            self.original(lane)
        gate = self.root / "gate.json"
        gate.write_text(json.dumps([ONE, TWO]))
        patch = mock.patch.object(smoke, "RELEASE_GATE", gate)
        patch.start()
        self.addCleanup(patch.stop)

    def original(self, lane, kind="passed", /, **overrides):
        folder = self.originals / f"ios-evidence-1-{lane}"
        folder.mkdir(exist_ok=True)
        name = failure_artifact(lane)
        self.names = [artifact for artifact in self.names if artifact != name]
        if kind != "passed":
            self.names.append(name)
        for name in ("test-tree.json", "test-summary.json", "test-first-failures.json"):
            (folder / name).unlink(missing_ok=True)
        record = {"schema": 1, "run_id": RUN, "run_attempt": 1, "sha": SHA, "lane": lane,
                  "original_device": DEVICE + str(list(LANES).index(lane) + 1).zfill(2),
                  "boot": "success", "boot_failed": "", "tests": "success", "test_exit": "0",
                  "collection": "success", "classification": "skipped", "failure_upload": "skipped",
                  "cleanup": "success", "job_status": "success"}
        if kind in ("boot", "unclassified"):
            record.update(boot_failed="yes", tests="skipped", test_exit="", collection="skipped",
                          classification="success", failure_upload="success")
            category, signature = ("A", "simulator-boot") if kind == "boot" else ("unknown", "unclassified")
            log = "Failed to boot the device" if kind == "boot" else "Timed out while booting"
            write_json(folder, "test-first-failures.json", {"schema": 1, "first_failures": [
                {"class": category, "signature": signature, "test": None}]})
        else:
            log = "Simulator boot completed."
            write_json(folder, "test-tree.json", passed_tree(lane))
            write_json(folder, "test-summary.json", summary("Passed"))
        (folder / "test-boot.log").write_text(log)
        write_json(folder, "test-original.json", {**record, **overrides})
        write_json(folder, "manifest.json", MANIFEST)
        return folder

    def failed_tests(self, lane):
        folder = self.original(lane, test_exit="65", classification="success", failure_upload="success")
        self.names.append(failure_artifact(lane))
        diagnostic = "Failed to terminate org.levarac.beid:42"
        write_json(folder, "test-tree.json", lane_tree((LANES[lane], "Failed")))
        write_json(folder, "test-summary.json", summary("Failed", [(LANES[lane], diagnostic)]))
        write_json(folder, "test-first-failures.json", {"schema": 1, "first_failures": [
            {"class": "A", "signature": "terminate", "test": LANES[lane].split("/", 1)[1] + "()"}]})

    def decide(self, attempt=1):
        self.assertIsNotNone(importlib.util.find_spec("scripts.ios_merge_group_recovery"),
                             "release merge-group decision is missing")
        from scripts.ios_merge_group_recovery import decide
        folders = {lane: self.originals / f"ios-evidence-1-{lane}" for lane in LANES
                   if (self.originals / f"ios-evidence-1-{lane}").is_dir()}
        return decide(folders, self.names, MANIFEST, self.needs, run_id=RUN, sha=SHA, attempt=attempt)

    def publish(self, decision, *, receipt=True):
        folder = self.group / DECISION
        folder.mkdir(exist_ok=True)
        write_json(folder, "decision.json", decision)
        if DECISION not in self.names:
            self.names.append(DECISION)
        grant = decision["grant"]
        lane = grant["lane"] if grant else ""
        self.needs["group-decision"] = {"result": "success", "outputs": {
            "disposition": decision["disposition"], "lane": lane}}
        self.needs["group-recovery"] = {"result": "success" if lane else "skipped"}
        if receipt and lane:
            retry = self.group / f"{RETRY}-{lane}"
            retry.mkdir(exist_ok=True)
            retry_name = retry.name
            if retry_name not in self.names:
                self.names.append(retry_name)
            write_json(retry, "test-recovery.json", {"grant": grant, "retry_device": DEVICE + "99",
                                                    "test_exit": 0})
            write_json(retry, "test-recovery-device.json", {"grant": grant, "retry_device": DEVICE + "99"})
            write_json(retry, "test-retry-tree.json", passed_tree(lane))
            write_json(retry, "test-retry-summary.json", summary("Passed"))
            return retry

    def aggregate(self, *, group=True, attempt=1, base_ref=RELEASE_REF):
        write_json(self.root, "needs.json", self.needs)
        output = self.root / "result.md"
        output.unlink(missing_ok=True)
        argv = ["ios_ui_smoke", "aggregate", "--event-name", "merge_group", "--full-ui-set", "release-gate",
                "--needs-json", str(self.root / "needs.json"), "--evidence-root", str(self.originals),
                "--attempt", str(attempt), "--sha", SHA, "--summary", str(output),
                "--merge-group-base-ref", base_ref]
        if group:
            self.assertIsNotNone(importlib.util.find_spec("scripts.ios_merge_group_recovery"))
            (self.group / "artifact-names.txt").write_text("\n".join(self.names) + "\n")
            argv += ["--group-evidence-root", str(self.group)]
        with mock.patch.object(sys, "argv", argv), mock.patch.dict(os.environ, {"GITHUB_RUN_ID": RUN}), \
                mock.patch("sys.stdout"), mock.patch("sys.stderr") as stderr:
            code = smoke.main()
        errors = "".join(str(call.args[0]) for call in stderr.write.call_args_list if call.args)
        return code, output.read_text() if output.exists() else "", errors

    def assert_red(self, pattern):
        code, _, errors = self.aggregate()
        self.assertEqual(code, 1, errors)
        self.assertRegex(errors, pattern)

    def test_healthy_originals_schedule_zero_and_prove_exact_coverage(self):
        decision = self.decide()
        self.assertEqual(decision["disposition"], "all-passed")
        self.assertIsNone(decision["grant"])
        self.publish(decision)
        code, output, errors = self.aggregate()
        self.assertEqual(code, 0, errors)
        self.assertIn("all 3 cases accounted for", output)

    def test_each_single_boot_failure_grants_exactly_its_lane(self):
        for lane, selection in LANES.items():
            with self.subTest(lane=lane):
                self.original(lane, "boot")
                decision = self.decide()
                self.assertEqual(decision["disposition"], "one-grant")
                self.assertEqual(decision["grant"]["lane"], lane)
                self.assertEqual(decision["grant"]["plan"]["selection"], [selection])
                self.assertEqual(decision["grant"]["origin"], "boot")
                self.original(lane)

    def test_single_xctest_failure_recovers_and_original_remains_immutable(self):
        self.failed_tests("ui-1")
        decision = self.decide()
        self.assertEqual(decision["grant"]["origin"], "tests")
        self.publish(decision)
        code, output, errors = self.aggregate()
        self.assertEqual(code, 0, errors)
        self.assertIn("recovered lanes: ui-1", output)
        self.assertIn("all 3 cases accounted for", output)
        self.assertEqual(smoke.result_cases(json.loads(
            (self.originals / "ios-evidence-1-ui-1" / "test-tree.json").read_text()))[0][1], "Failed")

    def test_decision_requires_one_failed_lane_diagnostic_artifact(self):
        self.original("ui-1", "boot")
        name = failure_artifact("ui-1")
        other_names = [artifact for artifact in self.names if artifact != name] + [failure_artifact("ui-2")]
        for count in (0, 2):
            with self.subTest(count=count):
                self.names = other_names + [name] * count
                decision = self.decide()
                self.assertEqual(decision["disposition"], "invalid-originals")
                self.assertIsNone(decision["grant"])

    def test_aggregate_rechecks_failed_lane_diagnostic_artifact(self):
        self.failed_tests("ui-1")
        self.publish(self.decide())
        name = failure_artifact("ui-1")
        other_names = [artifact for artifact in self.names if artifact != name]
        for count in (0, 2):
            with self.subTest(count=count):
                self.names = other_names + [name] * count
                self.assert_red(r"invalid-originals.*ui-1")

    def test_two_eligible_failures_grant_nothing_in_either_arrival_order(self):
        self.original("ui-1", "boot")
        self.original("ui-2", "boot")
        first = self.decide()
        self.names.reverse()
        self.assertEqual(self.decide(), first)
        self.assertEqual(first["disposition"], "multiple-failed")
        self.assertIsNone(first["grant"])
        self.publish(first)
        self.assert_red(r"multiple-failed.*ui-1.*ui-2")

    def test_eligible_plus_unclassified_and_unclassified_alone_grant_nothing(self):
        self.original("ui-1", "boot")
        self.original("ui-2", "unclassified")
        self.assertIsNone(self.decide()["grant"])
        self.original("ui-1")
        self.assertEqual(self.decide()["disposition"], "nonrecoverable")
        self.publish(self.decide())
        self.assert_red(r"nonrecoverable.*ui-2")

    def test_missing_duplicate_malformed_contradictory_and_cancelled_originals(self):
        folder = self.original("ui-1", "boot")
        for overrides in ({"run_id": "7"}, {"sha": "b" * 40}, {"run_attempt": 2}, {"lane": "unit"},
                          {"original_device": "invalid"}, {"boot": "cancelled"}, {"failure_upload": "failure"},
                          {"tests": "success"}, {"collection": "failure"}, {"cleanup": "failure"},
                          {"job_status": "failure"}):
            with self.subTest(overrides=overrides):
                self.original("ui-1", "boot", **overrides)
                decision = self.decide()
                self.assertEqual(decision["disposition"], "invalid-originals")
                self.assertIsNone(decision["grant"])
        self.original("ui-1", "boot")
        write_json(folder, "test-tree.json", passed_tree("ui-1"))
        self.assertIsNone(self.decide()["grant"])
        (folder / "test-tree.json").unlink()
        name = "ios-evidence-1-ui-1"
        self.names.append(name)
        self.assertEqual(self.decide()["disposition"], "invalid-originals")
        self.names.remove(name)
        folder.rename(self.root / "moved")
        self.assertEqual(self.decide()["disposition"], "invalid-originals")

    def test_failed_original_and_failed_skipped_cancelled_or_absent_decision_stays_red(self):
        self.original("ui-1", "boot")
        decision = self.decide()
        self.publish(decision)
        for status in ("failure", "skipped", "cancelled", None):
            with self.subTest(status=status):
                self.needs["group-decision"] = {"result": status}
                self.assert_red(r"decision.*ui-1")

    def test_no_grant_cannot_override_failed_original_or_authorize_a_receipt(self):
        self.original("ui-1", "boot")
        decision = self.decide()
        self.publish(decision)
        altered = {**decision, "grant": None, "disposition": "all-passed"}
        self.publish(altered)
        self.assert_red(r"decision.*ui-1")
        self.original("ui-1")
        self.publish(self.decide())
        self.assert_red(r"unexpected.*(receipt|recovery)")

    def test_grant_requires_successful_recovery_and_a_single_current_receipt(self):
        self.original("ui-1", "boot")
        decision = self.decide()
        retry = self.publish(decision)
        for status in ("skipped", "failure", "cancelled", None):
            with self.subTest(status=status):
                self.needs["group-recovery"]["result"] = status
                self.assert_red(r"recovery.*did not succeed")
        self.needs["group-recovery"]["result"] = "success"
        second = self.group / f"{RETRY}-ui-2"
        second.mkdir()
        self.names.append(second.name)
        self.assert_red(r"more than one.*recovery")
        second.rmdir()
        self.names.pop()
        self.names.append(retry.name)
        self.assert_red(r"more than one.*recovery")
        self.names.pop()
        (retry / "test-retry-tree.json").unlink()
        self.assert_red(r"test-retry-tree")
        self.publish(decision)
        self.names.remove(retry.name)
        retry.rename(self.root / "moved")
        self.assert_red(r"missing.*recovery")

    def test_receipt_cannot_change_identity_phase_or_selection(self):
        self.original("ui-1", "boot")
        decision = self.decide()
        retry = self.publish(decision)
        for overrides in ({"lane": "ui-2"}, {"run_id": "7"}, {"sha": "b" * 40}, {"run_attempt": 2},
                          {"origin": "tests"}, {"original_device": DEVICE + "07"},
                          {"plan": {"category": "A", "selection": [TWO], "signatures": ["simulator-boot"]}}):
            with self.subTest(overrides=overrides):
                write_json(retry, "test-recovery.json", {"grant": {**decision["grant"], **overrides},
                                                        "retry_device": DEVICE + "99", "test_exit": 0})
                self.assert_red(r"receipt.*grant")
        self.publish(decision)
        write_json(retry, "test-retry-tree.json", lane_tree((TWO, "Passed")))
        self.assert_red(r"ledger mismatch")

    def test_other_job_failure_cannot_be_excused_by_an_eligible_original(self):
        self.original("ui-1", "boot")
        self.needs["tests"]["result"] = "failure"
        decision = self.decide()
        self.assertEqual(decision["disposition"], "invalid-originals")
        self.assertIsNone(decision["grant"])
        self.publish(decision)
        self.assert_red(r"invalid-originals")

    def test_attempt_two_uses_only_fresh_originals_without_a_group_decision(self):
        self.original("ui-1", "boot")
        self.assertIsNone(self.decide(attempt=2)["grant"])
        self.publish(self.decide())
        self.original("ui-1")
        self.needs["build"]["outputs"]["evidence_attempt"] = "2"
        self.needs["group-decision"] = self.needs["group-recovery"] = {"result": "skipped"}
        for folder in self.originals.iterdir():
            folder.rename(folder.with_name(folder.name.replace("-1-", "-2-", 1)))
        code, output, errors = self.aggregate(group=False, attempt=2)
        self.assertEqual(code, 0, errors)
        self.assertIn("all 3 cases accounted for", output)
        code, _, errors = self.aggregate(attempt=2)
        self.assertEqual(code, 1, errors)
        self.assertIn("outside the first release merge-group attempt", errors)

    def test_recovery_rechecks_original_bytes_before_using_the_exact_selection(self):
        self.original("ui-1", "boot")
        decision = self.decide()
        self.publish(decision, receipt=False)
        from scripts import ios_merge_group_recovery as recovery

        original = self.originals / "ios-evidence-1-ui-1"
        output = self.root / "recovery-work"
        (output / "DerivedData").mkdir(parents=True)
        write_json(output / "DerivedData", "manifest.json", MANIFEST)
        env = {"GITHUB_RUN_ID": RUN, "GITHUB_RUN_ATTEMPT": "1", "EXPECTED_SHA": SHA,
               "GITHUB_EVENT_NAME": "merge_group", "MERGE_GROUP_BASE_REF": RELEASE_REF,
               "TEST_LANE": "ui-1", "CI_OUTPUT_ROOT": str(output), "ORIGINAL_ROOT": str(original),
               "DECISION_ROOT": str(self.group / DECISION), "SIMULATOR_UDID": DEVICE + "99",
               "XCTESTRUN": "restored.xctestrun"}
        recovery.run_step("prepare", env)
        with mock.patch.object(recovery.os, "execvp", side_effect=SystemExit(0)) as execute:
            with self.assertRaises(SystemExit):
                recovery.run_step("test", env)
        executable, arguments = execute.call_args.args
        self.assertEqual(executable, "xcodebuild")
        self.assertEqual([item for item in arguments if item.startswith("-only-testing:")], [f"-only-testing:{ONE}"])
        self.assertIn(f"platform=iOS Simulator,id={DEVICE}99", arguments)
        self.assertIn("restored.xctestrun", arguments)

        (original / "test-boot.log").write_text("Failed to boot the device\nModified after decision")
        with self.assertRaisesRegex(ValueError, "grant differs"):
            recovery.run_step("prepare", env)

    def test_duplicate_or_wrong_attempt_decision_or_recovery_artifact_stays_red(self):
        self.original("ui-1", "boot")
        retry = self.publish(self.decide())
        self.names.append(DECISION)
        self.assert_red(r"inconsistent recovery decision")
        self.names.pop()
        stale_name = retry.name.replace(f"-{RUN}-1-", f"-{RUN}-2-")
        self.names.append(stale_name)
        self.assert_red(r"more than one.*recovery")
        self.names.remove(retry.name)
        retry.rename(retry.with_name(stale_name))
        self.assert_red(r"unexpected recovery receipt")


class GroupWorkflowTests(unittest.TestCase):
    def setUp(self):
        self.text = IOS.read_text()
        self.workflow = workflow_data(self.text)
        self.jobs = self.workflow["jobs"]

    def test_only_one_non_matrix_job_can_execute_group_recovery(self):
        matrix = self.jobs["tests"]
        self.assertEqual(matrix["strategy"]["fail-fast"], "false")
        self.assertNotIn("ios-merge-group-retry", self.text)
        self.assertIn("github.event_name == 'pull_request'",
                      named_step(self.workflow, "tests", "Execute one isolated retry")["if"])
        self.assertNotIn("merge_group", matrix["timeout-minutes"])
        self.assertNotIn("write", str(self.jobs["group-recovery"].get("permissions")))
        self.assertNotIn("strategy", self.jobs["group-recovery"])
        self.assertEqual(self.jobs["group-recovery"]["runs-on"], "xcode-27")

    def test_decision_and_recovery_status_guards_and_dependencies(self):
        decision = self.jobs.get("group-decision")
        self.assertIsNotNone(decision, "missing standalone decision job")
        self.assertNotIn("strategy", decision)
        self.assertEqual(decision["runs-on"], "ubuntu-24.04-arm")
        self.assertEqual(decision["needs"], ["plan", "build", "tests"])
        self.assertIn("!cancelled()", decision["if"])
        self.assertNotIn("needs.tests.result == 'success'", decision["if"])
        for value in ("github.event_name == 'merge_group'", "github.run_attempt == 1", RELEASE_REF):
            self.assertIn(value, decision["if"])
        recovery = self.jobs["group-recovery"]
        self.assertEqual(recovery["needs"], ["build", "group-decision"])
        self.assertIn("needs.group-decision.result == 'success'", recovery["if"])
        self.assertIn("needs.group-decision.outputs.disposition == 'one-grant'", recovery["if"])
        self.assertIn("needs.group-decision.outputs.lane != ''", recovery["if"])
        self.assertEqual(self.jobs["ios-simulator"]["needs"],
                         ["changes", "plan", "build", "tests", "group-decision", "group-recovery"])
        self.assertEqual(self.jobs["ios-simulator"]["if"], "${{ always() }}")

    def test_group_scheduling_requires_first_release_attempt_and_the_successful_grant(self):
        guard = self.jobs["group-recovery"]["if"]
        inputs = {"github.event.merge_group.base_ref": RELEASE_REF, "needs.build.result": "success",
                  "needs.group-decision.result": "success",
                  "needs.group-decision.outputs.disposition": "one-grant", "needs.group-decision.outputs.lane": "ui-1"}

        def route(job_if, event="merge_group", attempt=1, *, cancelled=False, **values):
            return render(job_if.replace("cancelled()", str(cancelled)), event=event, ref=RELEASE_REF,
                          attempt=attempt, bindings={**inputs, **values})

        for event, attempt, base_ref, allowed in (
            ("merge_group", 1, RELEASE_REF, True), ("merge_group", 2, RELEASE_REF, False),
            ("merge_group", 1, "refs/heads/main", False), ("pull_request", 1, RELEASE_REF, False),
            ("workflow_dispatch", 1, RELEASE_REF, False), ("schedule", 1, RELEASE_REF, False),
            ("push", 1, RELEASE_REF, False),
        ):
            with self.subTest(event=event, attempt=attempt, base_ref=base_ref):
                for job_if in (guard, self.jobs["group-decision"]["if"]):
                    self.assertEqual(route(job_if, event, attempt, **{"github.event.merge_group.base_ref": base_ref}),
                                     str(allowed))
        for values in ({"needs.group-decision.outputs.disposition": "all-passed"},
                       {"needs.group-decision.outputs.disposition": "multiple-failed"},
                       {"needs.group-decision.outputs.lane": ""},
                       *({"needs.group-decision.result": status} for status in ("failure", "skipped", "cancelled")),
                       {"needs.build.result": "failure"}):
            with self.subTest(values=values):
                self.assertEqual(route(guard, **values), "False")
        self.assertEqual(route(guard, cancelled=True), "False")

    def test_recovery_has_bounded_separate_boot_test_collection_and_cleanup_steps(self):
        recovery = self.jobs.get("group-recovery")
        self.assertIsNotNone(recovery, "missing standalone recovery job")
        self.assertEqual(recovery["timeout-minutes"], "44")
        phase_names = ["Boot recovery simulator", "Execute recovery test lane", "Collect recovery structured results",
                       "Delete recovery simulator", "Upload recovery evidence"]
        steps = [named_step(self.workflow, "group-recovery", name) for name in phase_names]
        # Healthy hosted fresh boots took 188-341 s and a successful
        # deletion 137 s, so these caps must not abort a healthy retry.
        self.assertEqual(steps[0]["timeout-minutes"], "10")
        self.assertEqual(steps[1]["timeout-minutes"], "34")
        self.assertEqual(steps[3]["timeout-minutes"], "3")
        self.assertTrue(all(int(step["timeout-minutes"]) > 0 for step in steps))
        self.assertIn("always()", steps[3]["if"])
        self.assertIn("always()", steps[4]["if"])

    def test_group_records_cleanup_before_upload_and_other_lanes_keep_original_order(self):
        names = [step.get("name") for step in self.jobs["tests"]["steps"]]
        group_cleanup = named_step(self.workflow, "tests", "Delete release group original simulator")
        regular_cleanup = named_step(self.workflow, "tests", "Delete shard-owned simulator")
        self.assertIn("env.GROUP_ORIGINALS == 'true'", group_cleanup["if"])
        # Its outcome decides whether a passing original is valid, and a
        # successful hosted deletion took 137 s.
        self.assertEqual(group_cleanup["timeout-minutes"], "3")
        self.assertIn("env.GROUP_ORIGINALS != 'true'", regular_cleanup["if"])
        ordered = ("Delete release group original simulator", "Record original lane execution",
                   "Upload shard test evidence", "Delete shard-owned simulator")
        indexes = [names.index(name) for name in ordered]
        self.assertEqual(indexes, sorted(indexes))
