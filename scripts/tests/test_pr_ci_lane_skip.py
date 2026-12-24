"""The macOS lanes are skipped when nothing they build or check changed.

The iOS build and lab CLI jobs skip when unaffected. The iOS aggregate still
runs and validates that the classifier explicitly allowed the skip.
These tests evaluate each lane's real job-level ``if:`` expression against the
real classifier output, rather than matching strings, so a condition that
quietly stops skipping (or stops failing closed) is caught.
"""

import json
import re
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

from scripts.ci_change_filter import classify

ROOT = Path(__file__).resolve().parents[2]
WORKFLOWS = ROOT / ".github/workflows"

IOS = WORKFLOWS / "pr-ci-ios-macos.yml"
LAB_CLI = WORKFLOWS / "pr-ci-lab-cli.yml"
PR_CI = WORKFLOWS / "pr-ci.yml"

DOCS_ONLY = ["docs/sensing-test-guide.md"]
ANDROID_ONLY = ["android/app/src/main/Foo.kt"]
IOS_ONLY = ["ios/Beid/App.swift"]
SHARED = ["shared/src/commonMain/kotlin/Policy.kt"]
LAB_CLI_ONLY = ["tools/beid-lab-cli/Sources/BeidLabCliCore/LabLine.swift"]
WORKFLOW_EDIT = [".github/workflows/pr-ci-ios-macos.yml"]
UNKNOWN = ["new-product-area/config.toml"]
# Everything the lab CLI lane builds or checks, besides its own package.
LAB_CLI_INPUTS = ["ios/project.yml", ".github/workflows/pr-ci-lab-cli.yml",
                  "scripts/ci_change_filter.py", "scripts/check_lab_cli_barnard_pin.py",
                  "scripts/check_observe_never_connects.py"]


def job_block(path: Path, job_id: str) -> str:
    text = path.read_text(encoding="utf-8")
    jobs = text.split("\njobs:\n", 1)[1]
    blocks = re.split(r"(?m)^  ([\w-]+):\n", jobs)
    return dict(zip(blocks[1::2], blocks[2::2]))[job_id]


def job_name(path: Path, job_id: str) -> str:
    return re.search(r"(?m)^    name: (.+)$", job_block(path, job_id)).group(1).strip()


def job_condition(path: Path, job_id: str) -> str:
    match = re.search(r"(?m)^    if: \$\{\{ (.+) \}\}$", job_block(path, job_id))
    assert match, f"{path.name}:{job_id} has no single-line job-level if"
    return match.group(1)


def evaluate(condition: str, *, event: str, changes_result: str, outputs: dict, cancelled=False) -> bool:
    """Evaluate the small subset of the expression language these ifs use."""
    values = {
        "github.event_name": event,
        "needs.changes.result": changes_result,
        "needs.plan.result": "success",
        "needs.plan.outputs.run": str(not (
            event == "pull_request" and changes_result == "success"
            and outputs.get("ios") == "false" and outputs.get("error") == "false"
        )).lower(),
    }
    values.update({f"needs.changes.outputs.{key}": value for key, value in outputs.items()})

    def lookup(match: re.Match) -> str:
        # An output that was never set is the empty string, as in Actions.
        return repr(values.get(match.group(0), ""))

    expression = condition.replace("!cancelled()", "(not CANCELLED)").replace("always()", "True")
    expression = re.sub(r"\b(?:github|needs)(?:\.[\w]+)+", lookup, expression)
    expression = expression.replace("&&", " and ").replace("||", " or ")
    expression = re.sub(r"!(?!=)", " not ", expression)
    # eval is acceptable here: the input is this repository's own workflow
    # text (never PR-supplied at test time), with builtins removed.
    return bool(eval(expression, {"__builtins__": {}}, {"CANCELLED": cancelled}))  # noqa: S307


def outputs_for(files: list[str]) -> dict:
    return {key: str(value).lower() for key, value in classify(files).items()}


LANES = {
    "ios": (IOS, "build", "Build iOS test bundles"),
    "lab-cli": (LAB_CLI, "lab-cli", "beid-lab-cli build and test"),
}


def lane_runs(lane: str, *, event="pull_request", changes_result="success", files=None, outputs=None) -> bool:
    path, job_id, _ = LANES[lane]
    if outputs is None:
        outputs = outputs_for(files) if files is not None else {}
    return evaluate(job_condition(path, job_id), event=event, changes_result=changes_result, outputs=outputs)


class LaneNamesTest(unittest.TestCase):
    def test_required_check_names_are_unchanged(self):
        from scripts.tests.test_merge_group_workflows import render
        for path, job_id, name in ((IOS, "ios-simulator", "iOS simulator"), LANES["lab-cli"]):
            with self.subTest(job=job_id):
                context = dict(event="pull_request", action="synchronize", ref="refs/pull/7/merge")
                if job_id == "ios-simulator":
                    from scripts.tests.workflow_yaml import workflow_data
                    from scripts.tests.test_merge_group_workflows import selected_context
                    context["matrix_context"] = selected_context(workflow_data(path.read_text())["jobs"][job_id], **context)
                self.assertEqual(render(job_name(path, job_id), **context), name)

    def test_lanes_are_gated_by_a_job_not_a_workflow_path_filter(self):
        for lane, (path, job_id, _) in LANES.items():
            with self.subTest(lane=lane):
                block = job_block(path, job_id)
                self.assertIn("    needs: [changes, plan]\n" if lane == "ios" else "    needs: changes\n", block)
                self.assertIn("!cancelled()", job_condition(path, job_id))

    def test_classification_job_names_do_not_collide_with_required_contexts(self):
        names = []
        for path in sorted(WORKFLOWS.glob("*.yml")):
            names += re.findall(r"(?m)^    name: (.+)$", path.read_text(encoding="utf-8"))
        # Required contexts are keyed by job name, so a duplicate name would let
        # one workflow's result stand in for another's.
        self.assertEqual([n for n in names if names.count(n) > 1], [])
        for path, job_id in ((IOS, "changes"), (LAB_CLI, "changes")):
            with self.subTest(workflow=path.name):
                self.assertNotEqual(job_name(path, job_id), job_name(PR_CI, "changes"))

    def test_classification_jobs_run_for_their_events_with_the_shared_classifier(self):
        from scripts.tests.test_merge_group_workflows import render
        for path, events in ((IOS, ("pull_request",)), (LAB_CLI, ("pull_request", "merge_group"))):
            with self.subTest(workflow=path.name):
                block = job_block(path, "changes")
                condition = "${{ " + job_condition(path, "changes") + " }}"
                for event in ("pull_request", "push", "merge_group", "workflow_dispatch", "schedule"):
                    self.assertEqual(render(condition, event=event, ref="refs/heads/main"),
                                     str(event in events))
                self.assertIn("python3 scripts/ci_change_filter.py --input", block)
                # Pinned to the event's own SHAs; the PR's current file list is
                # deliberately not used (see test_pr_ci_changed_paths_collection).
                self.assertIn("github.rest.repos.compareCommitsWithBasehead", block)
                self.assertNotIn("pulls.listFiles", block)
                self.assertIn("previous_filename", block)
                self.assertIn("persist-credentials: false", block)
                trusted_ref = "base" if path == IOS else "head"
                self.assertIn("ref: ${{ github.event.pull_request." + trusted_ref + ".sha || github.sha }}", block)
                self.assertNotIn("secrets.", block)


class DocsOnlyPullRequestTest(unittest.TestCase):
    def test_docs_only_pr_skips_both_lanes(self):
        for files in (DOCS_ONLY, ["README.md", "android/README.md"], ["docs/a.md", "docs/img/x.png"]):
            for lane in LANES:
                with self.subTest(lane=lane, files=files):
                    self.assertFalse(lane_runs(lane, files=files))

    def test_classifier_output_for_a_docs_only_pr_reaches_the_condition(self):
        # Through the real script and a JSON file, as the workflow runs it.
        with tempfile.TemporaryDirectory() as folder:
            source = Path(folder) / "files.json"
            source.write_text(json.dumps({"files": DOCS_ONLY}), encoding="utf-8")
            result = subprocess.run(
                [sys.executable, "scripts/ci_change_filter.py", "--input", str(source)],
                cwd=ROOT, capture_output=True, text=True, check=True,
            )
        outputs = dict(line.split("=", 1) for line in result.stdout.splitlines())
        self.assertEqual(outputs["error"], "false")
        for lane in LANES:
            with self.subTest(lane=lane):
                self.assertFalse(lane_runs(lane, outputs=outputs))


class NonDocumentationPullRequestTest(unittest.TestCase):
    def test_ios_lane_runs_for_ios_shared_workflow_and_unknown_changes(self):
        for files in (IOS_ONLY, SHARED, WORKFLOW_EDIT, UNKNOWN):
            with self.subTest(files=files):
                self.assertTrue(lane_runs("ios", files=files))

    def test_android_app_only_skips_ios(self):
        for files in (ANDROID_ONLY, DOCS_ONLY + ANDROID_ONLY,
                      ["android/app/src/main/$(touch injected).kt"]):
            with self.subTest(files=files):
                self.assertFalse(lane_runs("ios", files=files))

    def test_shared_build_inputs_and_unknown_android_modules_run_ios(self):
        for path in ("android/app/build.gradle.kts", "android/app/proguard-rules.pro",
                     "android/build.gradle.kts", "android/settings.gradle.kts",
                     "android/gradle.properties", "android/gradlew",
                     "android/gradle/wrapper/gradle-wrapper.jar",
                     "android/gradle/libs.versions.toml", "android/new-module/Foo.kt",
                     "scripts/xcodegen_generate_checked.sh", "scripts/ci_simulator.py",
                     "scripts/download_xcodegen.sh", "scripts/resolve_kmp_java_home.sh"):
            with self.subTest(path=path):
                self.assertTrue(lane_runs("ios", files=[path]))

    def test_lab_cli_lane_runs_for_what_it_builds_or_checks(self):
        for event in ("pull_request", "merge_group"):
            for files in (LAB_CLI_ONLY, *([path] for path in LAB_CLI_INPUTS), WORKFLOW_EDIT, UNKNOWN,
                          ["tools/beid-lab-cli/Sources/BeidLabCliCore/ja.lproj/Help.md"],
                          ["tools/beid-lab-cli/sources/BeidLabCliCore/ja.lproj/Help.md"],
                          ["tool\u017f/beid-lab-cli/Sources/BeidLabCliCore/ja.lproj/Help.md"],
                          ["shared/build.gradle.kts"],
                          DOCS_ONLY + LAB_CLI_ONLY, IOS_ONLY + LAB_CLI_ONLY):
                with self.subTest(event=event, files=files):
                    self.assertTrue(lane_runs("lab-cli", event=event, files=files))

    def test_lab_cli_lane_asks_for_no_mac_for_app_shared_and_documentation_changes(self):
        for event in ("pull_request", "merge_group"):
            for files in (IOS_ONLY, SHARED, ANDROID_ONLY, DOCS_ONLY, ["tools/beid-lab-cli/README.md"], IOS_ONLY + SHARED + ANDROID_ONLY + DOCS_ONLY):
                with self.subTest(event=event, files=files):
                    self.assertFalse(lane_runs("lab-cli", event=event, files=files))

    def test_lab_cli_lane_leaves_a_pull_request_to_the_queue_only_when_told_so(self):
        outputs = outputs_for(LAB_CLI_ONLY)
        self.assertFalse(lane_runs("lab-cli", outputs={**outputs, "queue_only": "true"}))
        for value in ("false", ""):
            self.assertTrue(lane_runs("lab-cli", outputs={**outputs, "queue_only": value}))
        self.assertTrue(lane_runs("lab-cli", outputs={**outputs, "queue_only": "true", "error": "true"}))
        for result in ("failure", "cancelled", "skipped"):
            self.assertTrue(lane_runs("lab-cli", changes_result=result, outputs={**outputs, "queue_only": "true"}))
        step = job_block(LAB_CLI, "changes").split("        id: queue\n", 1)[1]
        # A missing classifier output or an older head without the command must build.
        self.assertIn("if: ${{ steps.classify.outputs.labcli == 'true' }}\n        continue-on-error: true\n", step)
        self.assertIn('python3 -m scripts.ios_simulator_hold queue-only >> "$GITHUB_OUTPUT"', step)

    def test_a_lane_whose_inputs_did_not_change_is_skipped(self):
        self.assertFalse(lane_runs("ios", files=LAB_CLI_ONLY))

    def test_this_workflow_edit_runs_both_lanes(self):
        for lane in LANES:
            with self.subTest(lane=lane):
                self.assertTrue(lane_runs(lane, files=WORKFLOW_EDIT))


class FailClosedTest(unittest.TestCase):
    def test_failed_or_skipped_classification_runs_both_lanes_on_a_pull_request(self):
        for result in ("failure", "skipped"):
            for lane in LANES:
                with self.subTest(lane=lane, result=result):
                    # No outputs at all: the classification job produced nothing.
                    self.assertTrue(lane_runs(lane, changes_result=result, outputs={}))
                    # Even outputs that would skip must not be trusted from a failed job.
                    self.assertTrue(lane_runs(lane, changes_result=result, files=DOCS_ONLY))

    def test_classifier_input_failure_reports_error_and_runs_both_lanes(self):
        with tempfile.TemporaryDirectory() as folder:
            source = Path(folder) / "files.json"
            # The collection step writes this when the API call fails.
            source.write_text(json.dumps({"error": "API rate limit"}), encoding="utf-8")
            result = subprocess.run(
                [sys.executable, "scripts/ci_change_filter.py", "--input", str(source)],
                cwd=ROOT, capture_output=True, text=True, check=True,
            )
        outputs = dict(line.split("=", 1) for line in result.stdout.splitlines())
        self.assertEqual(outputs["error"], "true")
        for lane in LANES:
            with self.subTest(lane=lane):
                self.assertTrue(lane_runs(lane, outputs=outputs))

    def test_unsafe_metadata_overrides_an_android_app_skip_through_the_cli(self):
        for marker in (True, None, "false"):
            with self.subTest(marker=marker), tempfile.TemporaryDirectory() as folder:
                source = Path(folder) / "files.json"
                source.write_text(json.dumps({"files": ANDROID_ONLY, "ios_force_run": marker}))
                result = subprocess.run(
                    [sys.executable, "scripts/ci_change_filter.py", "--input", str(source)],
                    cwd=ROOT, capture_output=True, text=True, check=True,
                )
                outputs = dict(line.split("=", 1) for line in result.stdout.splitlines())
                self.assertTrue(lane_runs("ios", outputs=outputs))

    def test_lab_cli_lane_fails_closed_in_a_merge_group(self):
        for result in ("failure", "skipped", "cancelled"):
            for outputs in ({}, outputs_for(DOCS_ONLY)):
                with self.subTest(result=result, outputs=outputs):
                    self.assertTrue(lane_runs(
                        "lab-cli", event="merge_group", changes_result=result, outputs=outputs))
        self.assertTrue(lane_runs("lab-cli", event="merge_group", files=[]))

    def test_a_missing_lab_cli_output_runs_the_lab_cli_lane(self):
        for event in ("pull_request", "merge_group"):
            for outputs in ({}, {"labcli": "false"}, {"error": "false"}):
                with self.subTest(event=event, outputs=outputs):
                    self.assertTrue(lane_runs("lab-cli", event=event, outputs=outputs))

    def test_malformed_paths_and_missing_ios_output_run_ios(self):
        for path in ("", "/android/app/Foo.kt", "android/app/../settings.gradle.kts",
                     "android/app//Foo.kt", "android/app/Foo\n.kt"):
            with self.subTest(path=path):
                self.assertTrue(lane_runs("ios", files=[path]))
        self.assertTrue(lane_runs("ios", outputs={"error": "false"}))

    def test_empty_file_list_runs_both_lanes(self):
        for lane in LANES:
            with self.subTest(lane=lane):
                self.assertTrue(lane_runs(lane, files=[]))

    def test_a_cancelled_run_does_not_start_either_lane(self):
        for lane, (path, job_id, _) in LANES.items():
            with self.subTest(lane=lane):
                self.assertFalse(evaluate(
                    job_condition(path, job_id), event="pull_request",
                    changes_result="cancelled", outputs={}, cancelled=True,
                ))


class NonPullRequestEventTest(unittest.TestCase):
    def test_push_and_manual_runs_always_run_both_lanes(self):
        for event in ("push", "workflow_dispatch"):
            for lane in LANES:
                # The classification jobs are skipped for these events.
                for outputs in ({}, outputs_for(DOCS_ONLY)):
                    with self.subTest(event=event, lane=lane, outputs=outputs):
                        self.assertTrue(lane_runs(
                            lane, event=event, changes_result="skipped", outputs=outputs,
                        ))


class MergeGroupLaneTest(unittest.TestCase):
    def test_merge_group_runs_ios_regardless_of_classifier_result(self):
        for result in ("success", "failure", "skipped", "cancelled"):
            for outputs in ({}, outputs_for(DOCS_ONLY)):
                with self.subTest(result=result, outputs=outputs):
                    self.assertTrue(lane_runs(
                        "ios", event="merge_group", changes_result=result, outputs=outputs,
                    ))


if __name__ == "__main__":
    unittest.main()
