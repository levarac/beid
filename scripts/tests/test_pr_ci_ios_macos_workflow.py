import json
import os
import shlex
from pathlib import Path
import subprocess
import sys
import tarfile
import tempfile
import textwrap
import unittest

from scripts.tests.test_merge_group_workflows import render
from scripts.tests.workflow_yaml import named_step, workflow_data


WORKFLOW_PATH = Path(__file__).parents[2] / ".github/workflows/pr-ci-ios-macos.yml"
RELEASE_WORKFLOW_PATH = (
    Path(__file__).parents[2] / ".github/workflows/main-ios-release-build.yml"
)

# The exact invocation, kept as a literal so the move is checked byte-for-byte
# rather than by step name. A lookalike step with the same name and different
# flags is precisely what a name match hides.
RELEASE_BUILD_COMMAND = """          xcodebuild \\
            -project ios/Beid.xcodeproj \\
            -scheme Beid \\
            -configuration Release \\
            -destination "generic/platform=iOS" \\
            -sdk iphoneos \\
            build \\
            CODE_SIGNING_ALLOWED=NO
"""


def workflow_text() -> str:
    return WORKFLOW_PATH.read_text(encoding="utf-8")


def release_workflow_text() -> str:
    return RELEASE_WORKFLOW_PATH.read_text(encoding="utf-8")


def without_comments(text: str) -> str:
    """Drop comment-only lines.

    The absence assertions below must pin what the workflow DOES, not what it
    says about itself. Checked against the whole file they also forbid the
    words in prose, so the sentence explaining why the Release build moved out
    cannot be written in its natural phrasing. The predictable failure is not
    that someone is blocked — it is that they hit an unexpected red and WEAKEN
    THE ASSERTION to fit, which is how a pin degrades into decoration.
    """
    return "\n".join(
        line for line in text.splitlines() if not line.lstrip().startswith("#")
    )


def step_data(text: str, name: str, job: str = "build") -> dict:
    return named_step(workflow_data(text), job, name)


def run_commands(text: str) -> str:
    return "\n".join(without_comments(step.get("run", ""))
                     for job in workflow_data(text)["jobs"].values()
                     for step in job.get("steps", []))


class PrCiIosMacosWorkflowTest(unittest.TestCase):
    def test_inherited_pr_evidence_uses_the_older_base_aggregate_cli(self):
        workflow = workflow_data(workflow_text())
        context = {
            "event": "pull_request", "ref": "refs/pull/42/merge", "pr": 42,
            "previous": '{"sha": "' + "b" * 40 + '"}',
        }
        checkout = next(step for step in workflow["jobs"]["ios-simulator"]["steps"] if step.get("id") == "checkout")
        self.assertEqual(render(checkout["with"]["ref"], **context), "c" * 40)

        ledger = named_step(workflow, "ios-simulator", "Verify all job results and execution ledger")
        with tempfile.TemporaryDirectory() as directory:
            base = Path(directory)
            package = base / "scripts"
            package.mkdir()
            # Model the aggregate CLI before release merge-group recovery.
            (package / "ios_ui_smoke.py").write_text(textwrap.dedent("""\
                import argparse
                import json
                from pathlib import Path

                parser = argparse.ArgumentParser()
                aggregate = parser.add_subparsers(dest="command", required=True).add_parser("aggregate")
                for key in ("event-name", "full-ui-set", "needs-json", "evidence-root", "attempt", "sha", "summary"):
                    aggregate.add_argument("--" + key, required=True)
                args = parser.parse_args()
                needs = json.loads(Path(args.needs_json).read_text())
                assert args.event_name == "pull_request"
                assert needs["plan"]["outputs"]["previous"]
                Path(args.summary).write_text(args.sha)
                """), encoding="utf-8")
            needs = {"plan": {"outputs": {"previous": context["previous"]}}}
            summary = base / "summary.md"
            result = subprocess.run(
                ["bash", "-c", ledger["run"]], cwd=base, capture_output=True, text=True,
                env={"PATH": os.environ["PATH"], "NEEDS_JSON": json.dumps(needs), "EVENT_NAME": "pull_request",
                     "MERGE_GROUP_BASE_REF": "", "EXPECTED_SHA": "b" * 40, "RELEASE_GROUP_FIRST_ATTEMPT": "false",
                     "RUNNER_TEMP": directory, "FULL_UI_SET": "all", "GITHUB_RUN_ATTEMPT": "1",
                     "GITHUB_STEP_SUMMARY": str(summary)},
            )
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertEqual(summary.read_text(), "b" * 40)

    def test_macos_jobs_turn_off_spotlight_before_any_heavy_step(self):
        jobs = workflow_data(workflow_text())["jobs"]
        macos = {name: job for name, job in jobs.items()
                 if str(job.get("runs-on", "")).startswith("xcode")}
        self.assertEqual(set(macos), {"build", "tests", "group-recovery"})
        heavy = ("actions/checkout", "actions/setup-java", "xcodebuild", "simctl",
                 "gradlew", "xcodegen")
        for name, job in macos.items():
            steps = job["steps"]
            first = steps[0]
            self.assertEqual(first.get("name"), "Turn off Spotlight indexing", name)
            self.assertIn("mdutil -a -i off", first["run"], name)
            self.assertIn("mdutil -a -s", first["run"], name)
            self.assertIn("::warning", first["run"], name)
            self.assertNotIn("continue-on-error", first, name)
            self.assertTrue(first["run"].rstrip().endswith("exit 0"), name)
            self.assertLessEqual(int(first["timeout-minutes"]), 2, name)
            self.assertNotIn("${{", first["run"], name)
            self.assertNotIn("./", first["run"], name)
            self.assertNotIn("env", first, name)
            self.assertFalse(any(word in first.get("uses", "") + first["run"]
                                 for word in heavy), name)

    def test_xcodegen_drift_checks_the_lab_plist_and_generated_project(self):
        script = step_data(workflow_text(), "Verify XcodeGen pin and generated project")["run"]
        target = "git status --porcelain -- Beid.xcodeproj Lab/Info.plist"
        self.assertIn(f'if [[ -n "$({target})" ]]; then', script)
        self.assertIn(f"{target} >&2", script)

    def test_distribution_is_available_before_the_xcode_build(self):
        steps = workflow_data(workflow_text())["jobs"]["build"]["steps"]
        names = [step.get("name") for step in steps]
        restore = step_data(workflow_text(), "Restore Gradle distribution")
        save = step_data(workflow_text(), "Save Gradle distribution")
        self.assertEqual(restore["with"]["path"], "~/.gradle/wrapper/dists")
        self.assertEqual(save["with"]["path"], restore["with"]["path"])
        self.assertEqual(save["with"]["key"], "${{ steps.distribution.outputs.cache-primary-key }}")
        self.assertIn("steps.distribution.outputs.cache-hit != 'true'", save["if"])
        self.assertIn("android/gradle/wrapper/gradle-wrapper.properties", restore["with"]["key"])
        self.assertNotIn("toolchain", restore["with"]["key"])
        self.assertNotIn("~/.gradle/wrapper", step_data(workflow_text(), "Cache KMP dependencies")["with"]["path"])
        self.assertIn("./gradlew --version", step_data(workflow_text(), "Prepare Gradle distribution")["run"])
        self.assertLess(names.index("Restore Gradle distribution"), names.index("Prepare Gradle distribution"))
        self.assertLess(names.index("Prepare Gradle distribution"), names.index("Save Gradle distribution"))
        self.assertLess(names.index("Save Gradle distribution"), names.index("Build for testing"))

    def test_failed_ui_shard_preserves_only_a_complete_bounded_archive(self):
        pack = step_data(workflow_text(), "Archive failed UI test result", "tests")
        upload = step_data(workflow_text(), "Upload failed UI test result", "tests")
        self.assertIn("always()", pack["if"])
        self.assertIn("startsWith(matrix.lane, 'ui-')", pack["if"])
        self.assertIn("steps.run_tests.outcome", pack["if"])
        self.assertIn("steps.structured.outcome", pack["if"])
        self.assertEqual(step_data(workflow_text(), "Execute full-mode test lane", "tests")["id"], "run_tests")
        self.assertEqual(step_data(workflow_text(), "Collect shard structured results", "tests")["id"], "structured")
        self.assertEqual(pack["env"]["MAX_ARCHIVE_BYTES"], str(250 * 1024 * 1024))
        self.assertEqual(upload["with"]["path"], "${{ env.CI_OUTPUT_ROOT }}/Tests.xcresult.tar.gz")
        self.assertEqual(upload["with"]["retention-days"], "7")
        self.assertEqual(upload["with"]["name"], "ios-xcresult-${{ github.run_attempt }}-${{ matrix.lane }}")
        self.assertEqual(upload["if"], "${{ always() && steps.archive.outputs.ready == 'true' }}")
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            output = root / "output"
            bundle = root / "Tests.xcresult"
            for case in ("absent", "oversized", "valid"):
                if case != "absent":
                    bundle.mkdir(exist_ok=True)
                    (bundle / "result").write_bytes(os.urandom(4096 if case == "oversized" else 16))
                output.write_text("")
                subprocess.run(["bash", "-c", pack["run"]], check=True, capture_output=True,
                               env={**os.environ, "CI_OUTPUT_ROOT": temp, "GITHUB_OUTPUT": str(output),
                                    "MAX_ARCHIVE_BYTES": "2048"})
                self.assertEqual("ready=true" in output.read_text(), case == "valid")
            with tarfile.open(root / "Tests.xcresult.tar.gz") as archive:
                self.assertEqual(archive.extractfile("Tests.xcresult/result").read(),
                                 (bundle / "result").read_bytes())

    def test_lane_creates_its_device_instead_of_selecting_or_erasing_one(self) -> None:
        text = run_commands(workflow_text())
        self.assertIn("python3 scripts/ci_simulator.py", text)
        self.assertNotIn("simctl list devices", text)
        self.assertNotIn("simctl erase", text)

    def test_simulator_helper_changes_trigger_the_lane(self) -> None:
        self.assertEqual(workflow_data(workflow_text())["on"]["push"]["paths"].count(
            "scripts/ci_simulator.py"), 1)

    def test_every_device_operation_uses_only_the_create_steps_output(self) -> None:
        text = workflow_text()
        creation = step_data(text, "Create owned simulator")
        self.assertEqual(creation["id"], "simulator")
        self.assertIn('--name "ci-beid-$GITHUB_RUN_ID-$GITHUB_RUN_ATTEMPT-$GITHUB_JOB"', creation["run"])
        self.assertIn('printf \'udid=%s\\n\' "$simulator_udid" >> "$GITHUB_OUTPUT"', creation["run"])
        for name in ("Boot owned simulator", "Build for testing",
                     "Test without rebuilding", "Delete owned simulator"):
            with self.subTest(step=name):
                self.assertEqual(step_data(text, name)["env"]["SIMULATOR_UDID"],
                                 "${{ steps.simulator.outputs.udid }}")
        cleanup = step_data(text, "Delete owned simulator")
        self.assertEqual(cleanup["if"], "${{ always() && steps.simulator.outputs.udid != '' }}")

    def test_cleanup_deletes_only_owned_udid_even_when_shutdown_fails(self) -> None:
        block = step_data(workflow_text(), "Delete owned simulator")
        command = block["run"]
        owned = "AAAAAAAA-BBBB-CCCC-DDDD-EEEEEEEEEEEE"
        with tempfile.TemporaryDirectory() as temporary:
            folder = Path(temporary)
            calls = folder / "calls.jsonl"
            fake = folder / "xcrun"
            fake.write_text(
                f"#!{sys.executable}\n"
                "import json, os, sys\n"
                "with open(os.environ['CALLS'], 'a') as calls:\n"
                "    calls.write(json.dumps(sys.argv[1:]) + '\\n')\n"
                "sys.exit(1 if sys.argv[2] == 'shutdown' else int(os.environ['DELETE_EXIT']))\n"
            )
            fake.chmod(0o755)
            for delete_exit in (0, 1):
                with self.subTest(delete_exit=delete_exit):
                    calls.write_text("")
                    result = subprocess.run(
                        ["bash", "-c", command], capture_output=True, text=True,
                        env={**os.environ, "PATH": str(folder) + os.pathsep + os.environ["PATH"],
                             "SIMULATOR_UDID": owned, "CALLS": str(calls),
                             "DELETE_EXIT": str(delete_exit)},
                    )
                    self.assertEqual(result.returncode, delete_exit, result.stderr)
                    self.assertEqual([json.loads(line) for line in calls.read_text().splitlines()], [
                        ["simctl", "shutdown", owned], ["simctl", "delete", owned],
                    ])

    def test_debug_build_and_test_use_measured_optimization(self) -> None:
        text = workflow_text()

        for name in ("Build for testing", "Test without rebuilding"):
            with self.subTest(step=name):
                block = step_data(text, name)["run"]
                # Shell tokenization respects quotes, array parentheses and comments;
                # prefix matches would accept -Onone, -Osize and other wrong values.
                lexer = shlex.shlex(block, posix=True, punctuation_chars="();|&")
                lexer.whitespace_split = True
                values = [token.split("=", 1)[1] for token in lexer
                          if token.startswith("SWIFT_OPTIMIZATION_LEVEL=")]
                self.assertEqual(values, ["-O"])

    def test_simulator_lane_no_longer_builds_release_for_device(self) -> None:
        """The Release-for-device build moved out (gh#479).

        It was about 11 of this lane's 33 minutes, inside a lane whose
        purpose is simulator tests, on the repository's only self-hosted
        runner — which TestFlight delivery also needs. This pins the removal so it cannot
        drift back in unnoticed; re-adding it here is a decision, not an edit.
        """
        directives = run_commands(workflow_text())

        self.assertNotIn("-configuration Release", directives)
        self.assertNotIn("Build Release for device", [
            step.get("name") for job in workflow_data(workflow_text())["jobs"].values()
            for step in job.get("steps", [])
        ])
        self.assertNotIn("generic/platform=iOS", directives)

    def test_mode_is_selected_once_and_cannot_skip_testing(self):
        text = workflow_text()
        data = workflow_data(text)
        mode = step_data(text, "Determine test mode", "plan")
        self.assertEqual(mode["id"], "test-mode")
        self.assertIn('python3 -m scripts.ios_ui_smoke mode', mode["run"])
        self.assertIn('"$GITHUB_EVENT_PATH"', mode["run"])
        for key in ("ios", "ios_full"):
            setting = data["jobs"]["changes"]["outputs"][key]
            self.assertIn("github.event.pull_request.base.ref == 'release/1.1.0'", setting)
            self.assertIn("'ci:gate-ui'", setting)
            self.assertIn("'ci:full-ui'", setting)
            self.assertIn(f"&& 'true' || steps.classify.outputs.{key}", setting)
        for requirement in ("needs.changes.result == 'success'",
                            "needs.changes.outputs.error == 'false'",
                            "needs.changes.outputs.ios_full == 'false'"):
            self.assertIn(requirement, mode["env"]["ALLOW_SMOKE"])
        self.assertIn("mode=full", mode["run"])
        self.assertNotIn("if", mode)
        self.assertEqual(run_commands(text).count("scripts.ios_ui_smoke mode"), 1)
        run = step_data(text, "Test without rebuilding")
        self.assertEqual(run["if"], "${{ needs.plan.outputs.mode == 'smoke' }}")
        self.assertEqual(run["env"]["TEST_MODE"], "${{ needs.plan.outputs.mode }}")
        self.assertIn('scripts.ios_ui_smoke arguments', run["run"])
        self.assertIn('"${test_args[@]}"', run["run"])
        check = step_data(text, "Verify UI execution and bundle durations")
        self.assertEqual(check["if"], "${{ always() && needs.plan.outputs.mode == 'smoke' }}")
        self.assertEqual(check["env"]["TEST_MODE"], "${{ needs.plan.outputs.mode }}")
        self.assertIn('xcresulttool get test-results tests', check["run"])
        self.assertIn('scripts.ios_ui_smoke verify-lane --lane build', check["run"])
        for job in data["jobs"].values():
            self.assertNotIn("continue-on-error", job)
            for step in job.get("steps", []):
                self.assertNotIn("continue-on-error", step)

    def test_plan_runs_full_when_changed_path_output_affects_deferred_coverage(self):
        block = step_data(workflow_text(), "Determine test mode", "plan")
        command = block["run"]
        root = WORKFLOW_PATH.parents[2]
        with tempfile.TemporaryDirectory() as temporary:
            folder = Path(temporary)
            event = folder / "event.json"
            output = folder / "output.txt"
            for allow_smoke, labels, expected in (
                ("true", [], "smoke"),
                ("false", [], "full"),
                ("", [], "full"),
                ("true", [{"name": "ci:full-ui"}], "full"),
            ):
                with self.subTest(allow_smoke=allow_smoke, labels=labels):
                    event.write_text(json.dumps({"pull_request": {"labels": labels}}))
                    output.write_text("")
                    subprocess.run(["bash", "-c", command], cwd=root, check=True,
                        env={**os.environ, "ALLOW_SMOKE": allow_smoke, "EVENT_NAME": "pull_request",
                             "GITHUB_EVENT_PATH": str(event), "GITHUB_OUTPUT": str(output)},
                        capture_output=True, text=True)
                    self.assertEqual(output.read_text(), f"mode={expected}\n")

    def test_selection_shell_passes_exact_arguments_in_both_modes(self):
        block = step_data(workflow_text(), "Test without rebuilding")
        self.assertIn("scripts.ios_ui_smoke arguments", block["run"])
        command = block["run"]
        root = WORKFLOW_PATH.parents[2]
        (root / "build").mkdir(exist_ok=True)
        with tempfile.TemporaryDirectory(dir=root / "build") as temporary:
            folder = Path(temporary)
            fake = folder / "xcodebuild"
            fake.write_text(f"#!{sys.executable}\nimport json, os, sys\n"
                            "print(json.dumps(sys.argv[1:]))\n"
                            "sys.exit(int(os.environ.get('XCODE_EXIT', '0')))\n")
            fake.chmod(0o755)
            for mode, child_exit in (("smoke", 0), ("full", 0), ("smoke", 65)):
                result = subprocess.run(["bash", "-c", command], cwd=root, text=True,
                    capture_output=True, env={**os.environ,
                        "PATH": str(folder) + os.pathsep + os.environ["PATH"],
                        "CI_OUTPUT_ROOT": str(folder), "SIMULATOR_UDID": "owned",
                        "XCTESTRUN": str(folder / "Beid.xctestrun"),
                        "TEST_MODE": mode, "XCODE_EXIT": str(child_exit)})
                self.assertEqual(result.returncode, child_exit, result.stderr)
                argv = json.loads(result.stdout)
                self.assertEqual([arg for arg in argv if arg.startswith("SWIFT_OPTIMIZATION_LEVEL=")],
                                 ["SWIFT_OPTIMIZATION_LEVEL=-O"])
                selections = [item for item in argv if item.startswith("-only-testing:")]
                from scripts.ios_ui_smoke import parse_smoke_list
                listed = parse_smoke_list((root / "ios/ci/ui-smoke-tests.txt").read_text())
                self.assertEqual(selections, (["-only-testing:BeidTests"] +
                    [f"-only-testing:{test}" for test in listed]) if mode == "smoke" else [])
                exclusions = [item for item in argv if item.startswith("-skip-testing:")]
                self.assertEqual(exclusions, [
                    "-skip-testing:BeidTests/ReportSubmissionOperatorIntegrationTests",
                    "-skip-testing:BeidTests/ProductionVenueBundleVerifierTests",
                    "-skip-testing:BeidTests/ReportProofLinkContainmentTests",
                ] if mode == "smoke" else [])


class MainIosReleaseBuildWorkflowTest(unittest.TestCase):
    def test_release_build_command_moved_unchanged(self) -> None:
        data = workflow_data(release_workflow_text())
        step = named_step(data, "ios-release-build", "Build Release for device")
        self.assertIn(textwrap.dedent(RELEASE_BUILD_COMMAND), step["run"])
        # The informational lane must not produce artifacts or gain dependencies.
        for job in data["jobs"].values():
            self.assertNotIn("needs", job)
            for step in job.get("steps", []):
                self.assertFalse(step.get("uses", "").startswith("actions/upload-artifact@"))

    def test_release_workflow_runs_only_on_main_and_on_demand(self) -> None:
        """Push-to-main is the only trigger it gains.

        A `pull_request` trigger here would re-create the cost the move
        removed, on the same single runner, while looking like a separate
        lane.
        """
        events = workflow_data(release_workflow_text())["on"]
        self.assertEqual(set(events), {"push", "workflow_dispatch"})
        self.assertEqual(events["push"]["branches"], ["main"])
        self.assertNotIn("tags", events["push"])
        self.assertNotIn("branches-ignore", events["push"])

    def test_release_workflow_uses_a_hosted_runner(self) -> None:
        self.assertEqual(workflow_data(release_workflow_text())["jobs"]["ios-release-build"]["runs-on"],
                         "macos-26")


if __name__ == "__main__":
    unittest.main()
