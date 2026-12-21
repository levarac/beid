"""Exercise the enumeration watchdog with local child processes only."""

import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

from scripts import ios_enumeration as probe


class EnumerationTest(unittest.TestCase):
    def run_probe(self, code, capture):
        with tempfile.TemporaryDirectory() as directory, patch.object(probe, "snapshot", capture):
            folder = Path(directory)
            result = probe.observe([sys.executable, "-c", code], folder, "device",
                                   sample_after=0.3, limit=1.2)
            trace = [json.loads(line) for line in (folder / "events.jsonl").read_text().splitlines()]
            return result, trace

    def test_public_runner_image_version_excludes_agent_and_private_groups(self):
        groups = [{"Group": "_internal_agent", "Detail": "Version: 20261207.648.1"},
                  {"Group": "Runner Image", "Detail": "Image: xcode-27-arm64\nVersion: 20261216.0451.1"}]
        with tempfile.TemporaryDirectory() as directory, patch.object(Path, "home", return_value=Path(directory)):
            root = Path(directory)
            (root / ".setup_info").write_text(json.dumps(groups))
            with patch.object(probe, "read", return_value=f"1 {root}/bin/Runner.Worker"):
                self.assertEqual(probe.image_version(), "20261216.0451.1")

    def test_stalled_child_is_sampled_alive_then_fails(self):
        seen = []

        def capture(child, folder, device):
            seen.append((child.poll(), device))

        result, trace = self.run_probe("import time; time.sleep(8)", capture)
        self.assertEqual(seen, [(None, "device")])
        self.assertEqual(result, 124)
        self.assertEqual(trace[-1]["event"], "timeout")
        self.assertLess(trace[-1]["elapsed"], 4)

    def test_sampling_error_does_not_mask_child_failure(self):
        def capture(*args):
            raise OSError("sample unavailable")

        result, trace = self.run_probe("import time; time.sleep(.6); raise SystemExit(65)", capture)
        self.assertEqual(result, 65)
        self.assertIn("snapshot-error", [row["event"] for row in trace])

    def test_only_owned_device_and_stack_symbols_are_retained(self):
        payload = {"devices": {"runtime": [
            {"udid": "mine", "state": "Booted", "dataPath": "private"},
            {"udid": "other", "state": "Shutdown"}]}}
        self.assertEqual(probe.device_state(payload, "mine"), [{"state": "Booted", "runtime": "runtime"}])
        sample = "Process: private\n    + 34 mach_msg2_trap  (in libsystem_kernel.dylib) + 8  [0x123]\nBinary Images:\n/private/path"
        frames = probe.stack_frames(sample)
        self.assertIn("mach_msg2_trap", str(frames))
        self.assertNotIn("private", str(frames))
        self.assertNotIn("0x123", str(frames))
