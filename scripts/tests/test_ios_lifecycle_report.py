from collections import Counter
from datetime import datetime
import hashlib
import io
import json
from pathlib import Path
import plistlib
import subprocess
import sys
import tarfile
import tempfile
import unittest
import zipfile


FIXTURES = Path(__file__).with_name("fixtures") / "ios_lifecycle"
LAUNCH_TIMEOUT = ("Failed to launch <XCUIApplicationImpl: 0xab12 org.levarac.beid at "
                  "/runner/Build/Beid.app> via Xcode: Timed out while launching application via Xcode.")
LAUNCH_NO_PID = "Application 'org.levarac.beid' does not have a process ID"
TERMINATE = "Failed to terminate org.levarac.beid:123: Failed to terminate org.levarac.beid:0"
SNAPSHOT = "Failed to get matching snapshots: Timed out while evaluating UI query."
RETRY_COORDINATION_STEPS = ("Validate merge group retry eligibility", "Reserve the merge group retry")
DEVICE = {
    "deviceId": "AE7CAAD1-07EC-4C5C-95E1-A6C41174DA12",
    "deviceName": "ci-beid-10-2-tests-ui-1-fixture",
    "modelName": "iPhone 18 Pro",
    "osVersion": "27.0",
    "platform": "iOS Simulator",
    "architecture": "arm64",
}


def read_json(path):
    return json.loads(path.read_text())


def xcresult_tar(*, root_hash="fixture"):
    data = io.BytesIO()
    with tarfile.open(fileobj=data, mode="w:gz") as archive:
        for name, contents in {
            "Info.plist": plistlib.dumps({"rootId": {"hash": root_hash}}),
            "Data/data.fixture": b"root",
            "Data/refs.fixture": b"refs",
        }.items():
            member = tarfile.TarInfo(f"Tests.xcresult/{name}")
            member.size = len(contents)
            archive.addfile(member, io.BytesIO(contents))
    return data.getvalue()


class LifecycleReportTests(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.job = read_json(FIXTURES / "job.json")
        self.manifest = read_json(FIXTURES / "manifest.json")
        self.cases = self.manifest["shards"][0]

    def artifact(self, kind, name, artifact_id, files):
        path = self.root / f"{kind}.zip"
        with zipfile.ZipFile(path, "w") as archive:
            for filename, contents in files.items():
                archive.writestr(filename, contents)
        data = path.read_bytes()
        digest = hashlib.sha256(data).hexdigest()
        (self.root / f"{kind}.json").write_text(json.dumps({
            "id": artifact_id, "name": name, "size_in_bytes": len(data),
            "digest": "sha256:" + digest,
            "workflow_run": {"id": self.job["run_id"], "head_sha": self.job["head_sha"]},
        }))
        return (f"2026-11-29T09:00:10.0000000Z SHA256 digest of uploaded artifact zip is {digest}\n"
                "2026-11-29T09:00:10.0100000Z Finalizing artifact upload\n"
                f"2026-11-29T09:00:10.0500000Z Artifact {name}.zip successfully finalized. Artifact ID {artifact_id}\n"
                f"2026-11-29T09:00:10.1000000Z Artifact {name} has been successfully uploaded! "
                f"Final size is {len(data)} bytes. Artifact ID is {artifact_id}\n")

    def save(self, failures=(), *, summary_message=None, summary_updates=None, bundle_tar=None):
        clean = not failures
        verdict = "Passed" if clean else "Failed"
        log = (FIXTURES / "job.log").read_text()
        if clean:
            self.job["conclusion"] = "success"
            for step in self.job["steps"]:
                if step["conclusion"] == "failure":
                    step["conclusion"] = "success"
                if step["name"] in {"Report original test failures", "Publish original failure evidence",
                                    "Archive failed UI test result", "Upload failed UI test result"}:
                    step["conclusion"] = "skipped"
        else:
            log += "2026-11-29T09:00:08.2000000Z ##[error]Process completed with exit code 65.\n"
            log += self.artifact("bundle", "ios-xcresult-2-ui-1", 124,
                                 {"Tests.xcresult.tar.gz": xcresult_tar() if bundle_tar is None else bundle_tar})

        config = {"configurationId": "1", "configurationName": "Test Scheme Action"}
        nodes, rows = [], []
        for index, case in enumerate(self.cases):
            identifier = case.removeprefix("BeidUITests/") + "()"
            node = {"nodeType": "Test Case", "nodeIdentifier": identifier, "result": "Passed"}
            if case in self.manifest["iphone_skips"]:
                node.update(result="Skipped", children=[{"nodeType": "Skip Message", "name": "iPad only"}])
            elif index < len(failures):
                message = failures[index]
                node.update(result="Failed", children=[{"nodeType": "Failure Message", "name": message}])
                rows.append({"targetName": "BeidUITests", "testIdentifierString": identifier,
                             "testIdentifierURL": "test://com.apple.xcode/Beid/" + case,
                             "testName": identifier.split("/")[-1],
                             "failureText": summary_message if summary_message is not None else message})
            nodes.append(node)
        counts = Counter(node["result"] for node in nodes)
        totals = {key: counts[status] for key, status in
                  zip(("passedTests", "failedTests", "skippedTests"), ("Passed", "Failed", "Skipped"))}
        totals["expectedFailures"] = 0
        epoch = datetime.fromisoformat("2026-11-29T09:00:00Z").timestamp()
        summary = {**totals, "result": verdict, "totalTestCount": len(nodes), "testFailures": rows,
                   "startTime": epoch + 3, "finishTime": epoch + 7,
                   "devicesAndConfigurations": [{**totals, "device": DEVICE, "testPlanConfiguration": config}]}
        summary.update(summary_updates or {})
        suite = {"nodeType": "Test Suite", "name": "RecordsTests", "result": verdict, "children": nodes}
        bundle = {"nodeType": "UI test bundle", "name": "BeidUITests", "result": verdict, "children": [suite]}
        tree = {"devices": [DEVICE], "testPlanConfigurations": [config], "testNodes": [
            {"nodeType": "Test Plan", "result": verdict, "children": [bundle]}]}
        log += self.artifact("structured", "ios-evidence-2-ui-1", 123, {
            "manifest.json": json.dumps(self.manifest),
            "test-summary.json": json.dumps(summary),
            "test-tree.json": json.dumps(tree),
        })
        (self.root / "job.json").write_text(json.dumps(self.job))
        (self.root / "job.log").write_text(log)

    def report(self):
        result = subprocess.run([sys.executable, "-m", "scripts.ios_lifecycle_report", str(self.root)],
                                capture_output=True, text=True)
        self.assertEqual(result.returncode, 0, result.stderr)
        return json.loads(result.stdout)

    def assert_candidate(self, signature):
        report = self.report()
        self.assertEqual(report["disposition"], "comparison_candidate", report.get("reason"))
        self.assertEqual(report["signature"], signature)
        self.assertEqual(report["original_verdict"], "failure")
        self.assertEqual(report["failed_cases"], [self.cases[0]])
        self.assertEqual(report["xcresult_artifact"]["id"], 124)

    def assert_ordinary_failure(self, reason):
        report = self.report()
        self.assertEqual(report["disposition"], "ordinary_failure")
        self.assertEqual(report["original_verdict"], "failure")
        self.assertEqual(report["reason"], reason)
        self.assertNotIn("signature", report)

    def add_retry_coordination_steps(self, conclusion):
        steps = self.job["steps"]
        upload = next(i for i, step in enumerate(steps) if step["name"] == "Upload failed UI test result")
        steps[upload + 1:upload + 1] = [
            {"name": name, "conclusion": conclusion} for name in RETRY_COORDINATION_STEPS
        ]

    def test_launch_timeout(self):
        self.save([LAUNCH_TIMEOUT])
        self.assert_candidate("launch-timeout")

    def test_launch_without_process_id(self):
        self.save([LAUNCH_NO_PID])
        self.assert_candidate("launch-no-pid")

    def test_termination_failure(self):
        self.save([TERMINATE])
        self.assert_candidate("terminate")

    def test_digest_mismatch(self):
        self.save([TERMINATE])
        for kind in ("structured", "bundle"):
            with self.subTest(kind=kind):
                path = self.root / f"{kind}.json"
                receipt = read_json(path)
                path.write_text(json.dumps({**receipt, "digest": "sha256:" + "0" * 64}))
                report = self.report()
                self.assertEqual(report["disposition"], "ordinary_failure")
                self.assertEqual(report["reason"], "artifact digest mismatch")
                self.assertEqual(report["original_verdict"], "failure")
                path.write_text(json.dumps(receipt))

    def test_clean_shard(self):
        self.save()
        report = self.report()
        self.assertEqual(report["disposition"], "clean_shard")
        self.assertEqual(report["original_verdict"], "success")
        self.assertEqual(report["counts"], {"passed": 2, "failed": 0, "skipped": 1})
        self.assertNotIn("xcresult_artifact", report)

    def test_clean_shard_accepts_recorded_job_steps(self):
        # Only the step names and conclusions come from the saved job.
        test_step = next(step for step in self.job["steps"] if step["name"] == "Execute full-mode test lane")
        for include_retry_steps in (False, True):
            with self.subTest(include_retry_steps=include_retry_steps):
                self.job["steps"] = read_json(FIXTURES / "successful-job-steps.json")
                recorded_test_step = next(step for step in self.job["steps"] if step["name"] == test_step["name"])
                recorded_test_step.update({key: test_step[key] for key in ("started_at", "completed_at")})
                if include_retry_steps:
                    self.add_retry_coordination_steps("skipped")
                self.save()
                report = self.report()
                self.assertEqual(report["disposition"], "clean_shard", report.get("reason"))
                self.assertEqual(report["original_verdict"], "success")
                self.assertEqual(report["counts"], {"passed": 2, "failed": 0, "skipped": 1})

    def test_failed_shard_accepts_skipped_retry_coordination(self):
        self.add_retry_coordination_steps("skipped")
        self.save([TERMINATE])
        self.assert_candidate("terminate")

    def test_failed_shard_accepts_successful_retry_coordination(self):
        self.add_retry_coordination_steps("success")
        self.save([TERMINATE])
        self.assert_candidate("terminate")

    def add_skipped_release_group_original_steps(self):
        # Full UI runs outside a release merge group skip these steps.
        workflow = (Path(__file__).parents[2] / ".github/workflows/pr-ci-ios-macos.yml").read_text()
        names = ("Delete release group original simulator", "Record original lane execution")
        for name in names:
            self.assertIn(f"- name: {name}\n", workflow)
        self.job["steps"].extend({"name": name, "conclusion": "skipped"} for name in names)

    def test_clean_shard_accepts_skipped_release_group_original_steps(self):
        self.add_skipped_release_group_original_steps()
        self.save()
        report = self.report()
        self.assertEqual(report["disposition"], "clean_shard", report.get("reason"))

    def test_failed_shard_accepts_skipped_release_group_original_steps(self):
        self.add_skipped_release_group_original_steps()
        self.save([TERMINATE])
        self.assert_candidate("terminate")

    def test_retry_coordination_requires_success_if_it_runs(self):
        for name in RETRY_COORDINATION_STEPS:
            for conclusion in ("failure", "cancelled"):
                with self.subTest(name=name, conclusion=conclusion):
                    self.job["steps"].append({"name": name, "conclusion": conclusion})
                    self.save([TERMINATE])
                    report = self.report()
                    self.assertEqual(report["disposition"], "ordinary_failure")
                    self.assertEqual(report["original_verdict"], "failure")
                    self.assertEqual(report["reason"], "unexpected step outcomes")
                    self.job["steps"].pop()

    def test_unknown_skipped_step_and_executed_retry_are_rejected(self):
        for unexpected in ({"name": "Unexpected step", "conclusion": "skipped"},
                           {"name": "Execute one isolated retry", "conclusion": "success"}):
            with self.subTest(step=unexpected):
                self.job = read_json(FIXTURES / "job.json")
                self.job["steps"] = [step for step in self.job["steps"] if step["name"] != unexpected["name"]]
                self.job["steps"].append(unexpected)
                self.save([TERMINATE])
                report = self.report()
                self.assertEqual(report["disposition"], "ordinary_failure")
                self.assertEqual(report["reason"], "unexpected step outcomes")

    def test_job_log_digest_disagrees(self):
        self.save([TERMINATE])
        artifact = read_json(self.root / "structured.json")
        path = self.root / "job.log"
        path.write_text(path.read_text().replace(artifact["digest"].removeprefix("sha256:"), "0" * 64))
        report = self.report()
        self.assertEqual(report["disposition"], "ordinary_failure")
        self.assertEqual(report["reason"], "artifact digest disagrees with job log")

    def test_clean_job_without_verified_evidence(self):
        self.save()
        (self.root / "structured.zip").unlink()
        report = self.report()
        self.assertEqual(report["disposition"], "unverified")
        self.assertEqual(report["original_verdict"], "success")

    def test_wrong_attempt_or_unrelated_artifact(self):
        self.save([TERMINATE])
        path = self.root / "structured.json"
        receipt = read_json(path)
        for replacement in ({"name": "ios-evidence-1-ui-1"}, {"id": 999}):
            with self.subTest(replacement=replacement):
                path.write_text(json.dumps({**receipt, **replacement}))
                self.assertEqual(self.report()["disposition"], "ordinary_failure")

    def test_partial_ui_inventory_is_out_of_scope(self):
        self.manifest["ui_scope"] = "release-gate"
        self.save([TERMINATE])
        self.assertEqual(self.report()["disposition"], "ordinary_failure")

    def test_duplicate_shard_inventory_is_rejected(self):
        self.manifest["shards"][1].append(self.cases[0])
        self.save([TERMINATE])
        self.assert_ordinary_failure("manifest partition incomplete or duplicated")

    def test_invalid_xcresult_archive_is_rejected(self):
        self.save([TERMINATE], bundle_tar=b"invalid compressed archive")
        self.assert_ordinary_failure("not a gzip file")

    def test_missing_xcresult_root_is_rejected(self):
        self.save([TERMINATE], bundle_tar=xcresult_tar(root_hash="missing"))
        self.assert_ordinary_failure("xcresult root object missing")

    def test_summary_count_mismatch_is_rejected(self):
        self.save([TERMINATE], summary_updates={"totalTestCount": len(self.cases) + 1})
        self.assert_ordinary_failure("XCTest verdict or summary counts disagree with the result tree")

    def test_xcresult_time_outside_test_step_is_rejected(self):
        job_end = datetime.fromisoformat(self.job["completed_at"]).timestamp()
        self.save([TERMINATE], summary_updates={"finishTime": job_end + 1})
        self.assert_ordinary_failure("xcresult times outside the test step")

    def test_snapshot_assertion_and_mixed_failures(self):
        for failures in ([SNAPSHOT], [TERMINATE + "\nXCTFail"], [TERMINATE, LAUNCH_TIMEOUT],
                         [TERMINATE, SNAPSHOT]):
            with self.subTest(failures=failures):
                self.save(failures)
                self.assertEqual(self.report()["disposition"], "ordinary_failure")

    def test_summary_tree_disagreement(self):
        self.save([TERMINATE], summary_message=LAUNCH_NO_PID)
        self.assertEqual(self.report()["disposition"], "ordinary_failure")

    def test_cancelled_execution_keeps_ordinary_failure(self):
        self.save([TERMINATE])
        with (self.root / "job.log").open("a") as log:
            log.write("2026-11-29T09:00:09.0000000Z ##[error]The operation was canceled.\n")
        self.assertEqual(self.report()["disposition"], "ordinary_failure")
