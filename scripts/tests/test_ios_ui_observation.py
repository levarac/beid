"""Exercise the actual hosted shell hook with an isolated fake simctl."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
HOOK = "scripts/ios_ui_observation.sh"


class UIObservationTests(unittest.TestCase):
    def run_hook(self, lane, status, *, fail=False):
        with tempfile.TemporaryDirectory() as temporary:
            folder = Path(temporary)
            tool = folder / "xcrun"
            tool.write_text("""#!/bin/bash
echo "$*" >> "$CI_OUTPUT_ROOT/calls"
if [[ "$FAIL" == 1 ]]; then exit 1; fi
if [[ "$4" == log ]]; then
  trap 'echo stopped > "$CI_OUTPUT_ROOT/stopped"; exit 0' TERM
  echo 'sample invalidation'
  for ((i=0; i<100; i++)); do sleep 0.02; done
fi
""")
            tool.chmod(0o755)
            result = subprocess.run(
                ["bash", "-c", f"""
set -euo pipefail
source {HOOK} owned "$1"
if [[ "$1" != unit && "$FAIL" == 0 ]]; then
  for ((i=0; i<100; i++)); do
    [[ -s "$CI_OUTPUT_ROOT/uikit-observation.log" ]] && break
    sleep 0.02
  done
fi
exit "$2"
""",
                 "test", lane, str(status)], cwd=ROOT, capture_output=True, text=True, timeout=10,
                env={**os.environ, "PATH": temporary + os.pathsep + os.environ["PATH"],
                     "CI_OUTPUT_ROOT": temporary, "FAIL": str(int(fail))})
            self.assertEqual(result.returncode, status, result.stderr)
            files = {p.name: p.read_text() for p in folder.iterdir() if p != tool}
            return files

    def test_ui_and_smoke_preserve_exit_and_filter_the_owned_simulator(self):
        for lane, code in (("ui-1", 65), ("smoke", 0)):
            with self.subTest(lane=lane):
                files = self.run_hook(lane, code)
                self.assertEqual(files.get("stopped"), "stopped\n")
                calls = files["calls"]
                self.assertIn("simctl spawn owned defaults write -g UIObservationTrackingLoggingEnabled -bool YES", calls)
                self.assertIn("simctl spawn owned log stream", calls)
                self.assertIn('subsystem == "com.apple.UIKit" AND category == "ObservationTracking"', calls)
                self.assertIn("sample invalidation", files["uikit-observation.log"])

    def test_unit_lane_skips_capture(self):
        self.assertEqual(self.run_hook("unit", 0), {})

    def test_diagnostic_setup_does_not_replace_the_test_exit(self):
        for code in (0, 65):
            self.assertIn("unavailable", self.run_hook("ui-2", code, fail=True)["uikit-observation.log"])

    def test_hosted_paths_keep_quiet_app_streams(self):
        workflow = (ROOT / ".github/workflows/pr-ci-ios-macos.yml").read_text()
        for lane in ('smoke', '"$TEST_LANE"'):
            self.assertIn(f'source {HOOK} "$SIMULATOR_UDID" {lane}', workflow)
        self.assertIn("uikit-observation.log", workflow)
        # Unredirected app stderr blocked the main thread on a saturated hosted runner.
        launch = (ROOT / "ios/BeidUITests/UITestWait.swift").read_text().split("func launchBeid() {", 1)[1].split("    launch()", 1)[0]
        self.assertIn("launchArguments.append(quietStreams)", launch)
        self.assertNotIn("UIObservationTrackingLoggingEnabled", launch)
        self.assertNotIn("AG_PRINT_CYCLES", launch)
