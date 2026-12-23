from contextlib import redirect_stdout
import io
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock, patch

from scripts import main_nightly as nightly
from scripts.tests.workflow_yaml import workflow_data

A, B = "a" * 40, "b" * 40
ROOT = Path(__file__).resolve().parents[2]
WORKFLOW = ROOT / ".github/workflows/main-ios-nightly.yml"
IMAGE = "20261216.0451.1"


class NightlyPlanTests(unittest.TestCase):
    def test_resolve_once_and_keep_that_commit_after_branch_moves(self):
        api = Mock()
        api.read.side_effect = [
            json.dumps(
                {"ref": "refs/heads/main", "object": {"type": "commit", "sha": sha}}
            )
            for sha in (A, B)
        ]
        head = nightly.pin(api, 100, 1)
        with (
            patch.object(nightly, "previous", return_value=B),
            patch.object(nightly, "exact_pass", return_value=None) as lookup,
        ):
            self.assertTrue(nightly.decide(api, head, 100, None)[0])
            lookup.assert_called_once_with(api, A, None)
        api.read.assert_called_once_with("git/ref/heads/main")

    def test_unchanged_observation_skips_even_after_a_failed_night(self):
        api = Mock()
        api.runs.return_value = [
            {"id": 11, "run_number": 11},
            {"id": 9, "run_number": 10, "run_attempt": 1, "conclusion": "failure"},
        ]
        api.artifacts.return_value = {"main-observation-1": {"id": 10}}
        api.files.return_value = {
            "observation.json": {"branch": "main", "sha": A, "run_id": 9, "attempt": 1}
        }
        with patch.object(nightly, "exact_pass") as lookup:
            self.assertFalse(nightly.decide(api, A, 11, None)[0])
            lookup.assert_not_called()
        api.runs.assert_called_once_with("main-ios-nightly.yml", "event=schedule")

    def test_first_scheduled_run_executes_unless_exact_full_already_passed(self):
        for proof, expected in [(None, True), (41, False)]:
            api = Mock()
            with self.subTest(proof=proof), patch.object(nightly, "exact_pass", return_value=proof):
                run, reason = nightly.decide(api, A, 1, None)
                self.assertEqual(run, expected)
                self.assertIn("first" if expected else "verified full", reason)
                api.runs.assert_not_called()

    def test_unreadable_observation_uses_exact_full_pass_before_macOS(self):
        api = Mock()
        api.runs.return_value = [{"id": 7, "run_number": 4, "run_attempt": 1}]
        api.artifacts.return_value = {}
        for receipt in (None, OSError()):
            for proof, expected in ((None, True), (41, False)):
                with (
                    self.subTest(receipt=receipt, proof=proof),
                    patch.object(nightly, "observation", return_value=None, side_effect=receipt),
                    patch.object(nightly, "exact_pass", return_value=proof) as lookup,
                ):
                    run, reason = nightly.decide(api, A, 5, None)
                    self.assertEqual(run, expected)
                    self.assertIn(
                        "previous observation unreadable, checking exact full pass", reason
                    )
                    lookup.assert_called_once_with(api, A, None)

    def test_unreadable_night_tests_head_before_the_next_unchanged_night(self):
        api = Mock()
        with (
            patch.object(nightly, "previous", side_effect=[OSError(), A]),
            patch.object(nightly, "exact_pass", return_value=None) as lookup,
        ):
            self.assertTrue(nightly.decide(api, A, 5, None)[0])
            self.assertEqual(
                nightly.decide(api, A, 6, None), (False, "unchanged since previous observation")
            )
            lookup.assert_called_once_with(api, A, None)

    def test_unchanged_main_after_a_held_night_runs_until_a_full_pass_exists(self):
        api = Mock()
        api.runs.return_value = [
            {"id": 9, "run_number": 10, "run_attempt": 1, "conclusion": "success"}
        ]
        api.artifacts.return_value = {"main-observation-1": {"id": 10}, "main-held-1": {"id": 11}}
        api.files.return_value = {
            "observation.json": {"branch": "main", "sha": A, "run_id": 9, "attempt": 1}
        }
        for proof, expected in ((None, True), (41, False)):
            with (
                self.subTest(proof=proof),
                patch.object(nightly, "exact_pass", return_value=proof) as lookup,
            ):
                run, reason = nightly.decide(api, A, 11, None)
                self.assertEqual(run, expected)
                self.assertIn("previous night was held and tested nothing", reason)
                lookup.assert_called_once_with(api, A, None)

    def test_only_the_latest_attempt_decides_whether_the_previous_night_was_held(self):
        observed = {"main-observation-1": {"id": 10}}
        for marker, expected in (("main-held-1", False), ("main-held-2", True)):
            api = Mock()
            # Without a marker of its own, attempt 2 failed after the hold ended.
            api.runs.return_value = [{"id": 9, "run_number": 10, "run_attempt": 2}]
            api.artifacts.return_value = observed | {marker: {"id": 11}}
            api.files.return_value = {
                "observation.json": {"branch": "main", "sha": A, "run_id": 9, "attempt": 1}
            }
            with self.subTest(marker=marker), patch.object(nightly, "exact_pass", return_value=None):
                self.assertEqual(nightly.decide(api, A, 11, None)[0], expected)

    def test_deleted_preceding_run_never_uses_an_older_observation_or_same_run_retry(self):
        api = Mock()
        api.runs.return_value = [{"id": 99, "run_number": 5}, {"id": 90, "run_number": 3}]
        with patch.object(nightly, "exact_pass", return_value=None):
            run, reason = nightly.decide(api, A, 5, None)
        self.assertTrue(run)
        self.assertIn("previous observation unreadable", reason)
        api.artifacts.assert_not_called()

    def test_changed_main_runs_when_full_evidence_is_unreadable(self):
        with (
            patch.object(nightly, "previous", return_value=B),
            patch.object(nightly, "exact_pass", side_effect=OSError()),
        ):
            run, reason = nightly.decide(Mock(), A, 5, None)
            self.assertTrue(run)
            self.assertIn("full-pass evidence unavailable", reason)

    def test_changed_head_skips_only_on_verified_full_proof(self):
        with (
            patch.object(nightly, "previous", return_value=B),
            patch.object(nightly, "exact_pass", return_value=41),
        ):
            self.assertEqual(
                nightly.decide(Mock(), A, 100, None),
                (False, f"head changed from {B}, verified full pass in run 41"),
            )

    def test_retry_reuses_its_record_or_fails_before_resolving(self):
        api = Mock()
        with patch.object(nightly, "observation", return_value=B):
            self.assertEqual(nightly.pin(api, 99, 2), B)
        with patch.object(nightly, "observation", return_value=None), self.assertRaises(ValueError):
            nightly.pin(api, 99, 2)
        api.read.assert_not_called()


class ExistingEvidenceTests(unittest.TestCase):
    def setUp(self):
        self.sha = A
        self.suite = Mock()
        self.u, self.a, self.b = "BeidTests/T/testU", "BeidUITests/T/testA", "BeidUITests/T/testB"
        self.manifest = dict(
            sha=A,
            mode="full",
            unit=[self.u],
            ui=[self.a, self.b],
            unit_skips=[],
            iphone_skips=[],
            shards=[[self.a], [self.b]],
        )
        self.enumeration = {"BeidTests": [self.u], "BeidUITests": [self.a, self.b]}
        self.suite.parse_enumeration.side_effect = lambda x: x
        self.suite.unique_tests.side_effect = lambda values, bundle: sorted(values)
        self.suite.parse_smoke_list.return_value = []
        self.suite.UNIT_SKIPS.read_text.return_value = ""
        self.suite.ui_shard_lanes.return_value = {"ui-1": [self.a], "ui-2": [self.b]}
        self.suite.validate_lane.side_effect = self.validate
        self.run = dict(id=14, run_attempt=1, status="completed", conclusion="success", head_sha=A)
        prefix = "ios-evidence-1-"
        self.artifacts = {
            prefix + "build": {
                "manifest.json": self.manifest,
                "enumerated-tests.json": self.enumeration,
            }
        }
        for lane, case in (("unit", self.u), ("ui-1", self.a), ("ui-2", self.b)):
            self.artifacts[prefix + lane] = {
                "manifest.json": self.manifest,
                "test-tree.json": [case],
            }
        self.api = Mock()
        self.api.artifacts.return_value = self.artifacts
        self.api.files.side_effect = lambda data, *names: {k: data[k] for k in names}
        self.api.objects.return_value = [
            {"name": name, "conclusion": "success"}
            for name in (
                "Build iOS test bundles",
                "iOS simulator",
                "iOS full tests (unit)",
                "iOS full tests (ui-1)",
                "iOS full tests (ui-2)",
            )
        ]

    @staticmethod
    def validate(expected, tree, skips):
        if sorted(expected) != sorted(tree):
            raise ValueError("case mismatch")
        return [(case, "Passed", 1.0) for case in tree]

    def test_exact_full_requires_all_lanes_enumeration_and_trees(self):
        self.assertTrue(nightly.passed_pr(self.api, self.run, A, self.suite))
        self.artifacts["ios-evidence-1-ui-1"]["test-tree.json"] = []
        with self.assertRaises(ValueError):
            nightly.passed_pr(self.api, self.run, A, self.suite)

    def test_smoke_noop_failed_cancelled_and_other_sha_are_ineligible(self):
        for patch_data in [
            dict(conclusion="failure"),
            dict(conclusion="cancelled"),
            dict(head_sha=B),
            dict(status="in_progress"),
        ]:
            self.assertFalse(nightly.passed_pr(self.api, self.run | patch_data, A, self.suite))
        self.manifest["mode"] = "smoke"
        with self.assertRaises(ValueError):
            nightly.passed_pr(self.api, self.run, A, self.suite)
        self.manifest["mode"] = "full"
        self.api.objects.return_value = [{"name": "iOS simulator", "conclusion": "success"}]
        self.assertFalse(nightly.passed_pr(self.api, self.run, A, self.suite))

    def test_serial_execution_cannot_verify_missing_or_duplicate_cases(self):
        for tree in ([self.u, self.a], [self.u, self.a, self.a, self.b]):
            with self.assertRaises(ValueError):
                nightly.verify_single(self.manifest, self.enumeration, tree, A, self.suite)
        self.assertEqual(
            nightly.verify_single(
                self.manifest, self.enumeration, [self.u, self.a, self.b], A, self.suite
            )["passed"],
            3,
        )

    def test_wrong_tested_sha_or_omitted_compiled_test_cannot_verify(self):
        with self.assertRaises(ValueError):
            nightly.verify_single(
                self.manifest, self.enumeration, [self.u, self.a, self.b], B, self.suite
            )
        with self.assertRaises(ValueError):
            nightly.verify_single(
                self.manifest,
                {"BeidTests": [], "BeidUITests": [self.a, self.b]},
                [self.u, self.a, self.b],
                A,
                self.suite,
            )

    def test_a_held_queue_run_is_never_a_full_pass(self):
        # It is green: its build passed and its test jobs were skipped.
        del self.artifacts["ios-evidence-1-build"]["manifest.json"]
        jobs = [{"name": n, "conclusion": "success"} for n in ("Build iOS test bundles", "iOS simulator")]
        self.api.runs.return_value = [self.run]
        self.api.objects.side_effect = lambda path, key: jobs if key == "jobs" else []
        self.assertIsNone(nightly.exact_pass(self.api, A, self.suite))

    def test_nightly_evidence_counts_only_for_the_attempt_that_passed(self):
        evidence = {
            "expired": False,
            "workflow_run": {"id": 9},
            "manifest.json": self.manifest,
            "enumerated-tests.json": self.enumeration,
            "test-tree.json": [self.u, self.a, self.b],
        }
        self.api.runs.return_value = []
        self.api.objects.return_value = [evidence]
        night = dict(id=9, run_attempt=2, event="schedule", path=".github/workflows/main-ios-nightly.yml",
                     status="completed", conclusion="success")
        self.api.read.return_value = json.dumps(night)
        for produced_by, markers, expected in (
            (2, [], 9),
            (2, ["main-held-1"], 9),
            # Attempt 1 was cancelled after its upload, then attempt 2 was held.
            (1, ["main-held-2"], None),
            (1, [], None),
            (2, ["main-held-2"], None),
            (None, [], None),
        ):
            with self.subTest(produced_by=produced_by, markers=markers):
                evidence["execution.json"] = {"attempt": produced_by}
                self.api.artifacts.return_value = {name: {} for name in markers}
                self.assertEqual(nightly.exact_pass(self.api, A, self.suite), expected)
        self.api.objects.assert_called_with(f"actions/artifacts?name=main-full-{A}", "artifacts")
        # The same matching evidence of a night that did not finish successfully.
        evidence["execution.json"] = {"attempt": 2}
        self.api.artifacts.return_value = {}
        for state in (
            dict(conclusion="failure"),
            dict(conclusion="cancelled"),
            dict(status="in_progress", conclusion=None),
        ):
            with self.subTest(state=state):
                self.api.read.return_value = json.dumps(night | state)
                self.assertIsNone(nightly.exact_pass(self.api, A, self.suite))
        self.api.read.return_value = json.dumps(night)
        for content in (
            {"test-tree.json": [self.u, self.a]},
            {"manifest.json": self.manifest | {"sha": B}},
        ):
            with self.subTest(content=content):
                self.api.objects.return_value = [evidence | content]
                self.assertIsNone(nightly.exact_pass(self.api, A, self.suite))

    def test_verified_evidence_records_its_attempt(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            for name in ("manifest.json", "enumerated-tests.json", "test-tree.json"):
                (root / name).write_text("{}")
            env = {"MAIN_SHA": A, "GITHUB_RUN_ATTEMPT": "2", "GITHUB_OUTPUT": str(root / "output"),
                   "GITHUB_STEP_SUMMARY": str(root / "summary")}
            verified = dict(unit=1, ui=2, passed=3, skipped=0)
            with (
                patch.dict(os.environ, env),
                patch("sys.argv", ["main_nightly.py", "verify", "--evidence", folder]),
                patch.object(nightly.subprocess, "check_output", return_value=A + "\n"),
                patch.object(nightly, "verify_single", return_value=verified),
                redirect_stdout(io.StringIO()),
            ):
                nightly.main()
            self.assertEqual(json.loads((root / "execution.json").read_text()), {"attempt": 2})
            self.assertEqual((root / "output").read_text(), "verified=true\n")

    def test_held_night_says_so_and_writes_only_its_marker(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            env = {"MAIN_SHA": A, "IMAGE": IMAGE, "GITHUB_OUTPUT": str(root / "output"),
                   "GITHUB_STEP_SUMMARY": str(root / "summary")}
            printed = io.StringIO()
            with (
                patch.dict(os.environ, env),
                patch("sys.argv", ["main_nightly.py", "held", "--evidence", str(root / "held")]),
                redirect_stdout(printed),
            ):
                nightly.main()
            self.assertEqual([p.name for p in (root / "held").iterdir()], ["held.json"])
            self.assertEqual(json.loads((root / "held/held.json").read_text()), {"sha": A, "image": IMAGE})
            self.assertEqual((root / "output").read_text(), "held=true\n")
            self.assertIn("::warning title=HELD::", printed.getvalue())
            for text in ("HELD: no test ran", A, IMAGE, "not full evidence"):
                self.assertIn(text, (root / "summary").read_text())

    def test_held_image_skips_every_step_of_a_test_night(self):
        steps = workflow_data(WORKFLOW.read_text())["jobs"]["full"]["steps"]
        position = next(i for i, step in enumerate(steps) if step.get("id") == "hold")
        self.assertTrue(all(s["uses"].startswith("actions/checkout@") for s in steps[:position]))
        self.assertNotIn("if", steps[position])
        # Only the control checkout exists at this point.
        self.assertEqual(steps[position]["working-directory"], "control")
        self.assertIn("python3 -m scripts.ios_simulator_hold", steps[position]["run"])
        held, tested, dependent = [], [], {}
        for step in steps[position + 1:]:
            if step["if"] == "steps.hold.outputs.simulator_tests == 'false'":
                held.append(step)
            elif step["if"] == "steps.hold.outputs.simulator_tests != 'false'":
                tested.append(step)
            else:
                dependent[step["name"]] = step["if"]
        self.assertEqual([s["name"] for s in held], ["Report a held night", "Preserve the held marker"])
        self.assertEqual(held[0]["working-directory"], "control")
        self.assertEqual(held[1]["with"]["name"], "main-held-${{ github.run_attempt }}")
        self.assertLessEqual({"simulator", "verify"}, {s.get("id") for s in tested})
        # Both need an output of a step that a held night skips.
        self.assertEqual(dependent, {
            "Delete the owned simulator": "always() && steps.simulator.outputs.udid != ''",
            "Preserve exact full-pass evidence": "success() && steps.verify.outputs.verified == 'true'",
        })

    def test_each_script_call_gets_its_folder_commit_and_files(self):
        jobs = workflow_data(WORKFLOW.read_text())["jobs"]
        self.assertEqual(jobs["full"]["defaults"], {"run": {"working-directory": "main"}})
        self.assertEqual(jobs["full"]["env"]["MAIN_SHA"], "${{ needs.plan.outputs.sha }}")
        self.assertEqual(jobs["plan"]["outputs"]["sha"], "${{ steps.observe.outputs.sha }}")
        for job, commit in (("plan", "steps.observe"), ("full", "needs.plan")):
            self.assertEqual(
                [(s["with"]["path"], s["with"]["ref"]) for s in jobs[job]["steps"]
                 if s.get("uses", "").startswith("actions/checkout@")],
                [("control", "${{ github.sha }}"), ("main", f"${{{{ {commit}.outputs.sha }}}}")],
            )
        token = {"GH_TOKEN": "${{ github.token }}"}
        calls = [
            ("plan", "Pin main commit", None, token,
             'python3 control/scripts/main_nightly.py pin --evidence "$RUNNER_TEMP/observation"'),
            ("plan", "Decide using the pinned commit and retained evidence", "main",
             token | {"MAIN_SHA": "${{ steps.observe.outputs.sha }}"},
             'python3 ../control/scripts/main_nightly.py decide --evidence "$RUNNER_TEMP/observation"'),
            ("full", "Report a held night", "control", {"IMAGE": "${{ steps.hold.outputs.image }}"},
             'python3 scripts/main_nightly.py held --evidence "$RUNNER_TEMP/held"'),
            ("full", "Verify every runtime case and the permitted skips", None, None,
             'python3 ../control/scripts/main_nightly.py verify --evidence "$EVIDENCE"'),
        ]
        for job, name, folder, env, command in calls:
            with self.subTest(step=name):
                step = next(s for s in jobs[job]["steps"] if s.get("name") == name)
                self.assertEqual((step.get("working-directory"), step.get("env")), (folder, env))
                self.assertEqual(step["run"].splitlines()[-1], command)
        uploads = {
            s["name"]: s["with"]["path"] for job in jobs.values() for s in job["steps"]
            if s.get("uses", "").startswith("actions/upload-artifact@")
        }
        self.assertEqual(uploads, {
            "Preserve observation before testing or skipping": "${{ runner.temp }}/observation/observation.json",
            "Preserve the held marker": "${{ runner.temp }}/held/held.json",
            "Preserve exact full-pass evidence": "${{ env.EVIDENCE }}/*.json",
        })

    def test_schedule_pins_source_and_publishes_only_after_verified_success(self):
        text = WORKFLOW.read_text()
        self.assertIn("cron: '23 17 * * *'", text)
        self.assertIn("group: main-ios-nightly", text)
        self.assertIn("ref: ${{ steps.observe.outputs.sha }}", text)
        self.assertIn("ref: ${{ needs.plan.outputs.sha }}", text)
        self.assertIn("MAIN_SHA: ${{ needs.plan.outputs.sha }}", text)
        self.assertIn('test "$(git rev-parse HEAD)" = "$MAIN_SHA"', text)
        self.assertIn("EVIDENCE=$RUNNER_TEMP/evidence-$MAIN_SHA", text)
        self.assertIn("DDB=$RUNNER_TEMP/derived-$MAIN_SHA", text)
        self.assertIn('shards --mode full --sha "$MAIN_SHA"', text)
        self.assertNotIn("RELEASE_SHA", text)
        self.assertIn("name: main-observation-${{ github.run_attempt }}", text)
        self.assertIn("name: main-full-${{ needs.plan.outputs.sha }}", text)
        self.assertIn("path: ${{ env.EVIDENCE }}/*.json", text)
        self.assertIn("if: success() && steps.verify.outputs.verified == 'true'", text)
        self.assertIn("if: needs.plan.outputs.run == 'true'", text)
        self.assertNotIn(": write", text)
        self.assertEqual(
            text.count("persist-credentials: false"), text.count("uses: actions/checkout@")
        )
