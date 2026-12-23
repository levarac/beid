"""Exercise timing with child processes, without Xcode or a simulator."""

import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import time
import unittest

ROOT = Path(__file__).resolve().parents[2]


class TimingTest(unittest.TestCase):
    def run_child(self, folder, code, phase="build", *options):
        return subprocess.run([
            sys.executable, "-m", "scripts.ios_ci_timing", "--phase", phase,
            "--log", str(folder / "build.log"), "--timings", str(folder / "timings.jsonl"),
            *options, "--", sys.executable, "-c", code,
        ], cwd=ROOT, capture_output=True, text=True, timeout=12)

    def test_phase_timestamps_and_raw_compile_timings_are_retained(self):
        with tempfile.TemporaryDirectory() as temporary:
            folder = Path(temporary)
            result = self.run_child(folder,
                "print('PhaseScriptExecution Build\\\\ BeidSharedKit /tmp/script.sh');"
                "print('BUILD SUCCESSFUL in 3s');"
                "print('SwiftCompile normal arm64 Beid.swift');"
                "print('CompileSwiftSources (2.0 seconds)')")
            self.assertEqual(result.returncode, 0, result.stderr)
            events = [json.loads(line) for line in (folder / "timings.jsonl").read_text().splitlines()]
            self.assertEqual([(e["phase"], e["event"]) for e in events], [
                ("build", "start"), ("kmp", "start"), ("kmp", "end"),
                ("swift-compile-window", "start"), ("swift-compile-window", "end"),
                ("build", "end"),
            ])
            self.assertTrue(all(e["utc"].endswith("+00:00") for e in events))
            self.assertIn("CompileSwiftSources (2.0 seconds)", (folder / "build.log").read_text())

    def test_restored_export_finishes_kmp_before_swift_compilation(self):
        with tempfile.TemporaryDirectory() as temporary:
            folder = Path(temporary)
            output = "\n".join([
                "Restored Kotlin Swift Export",
                "PhaseScriptExecution Build BeidSharedKit /tmp/script.sh",
                "Restored Kotlin Swift Export",
                "SwiftCompile normal arm64 Beid.swift",
            ])
            result = self.run_child(folder, f"print({output!r})")
            self.assertEqual(result.returncode, 0, result.stderr)
            events = [json.loads(line) for line in (folder / "timings.jsonl").read_text().splitlines()]
            kmp = [event for event in events if event["phase"] == "kmp"]
            self.assertEqual([event["event"] for event in kmp], ["start", "end"])
            self.assertTrue(kmp[1]["restored"])
            self.assertGreaterEqual(kmp[1]["elapsed_seconds"], 0)
            swift_start = next(event for event in events if event["phase"] == "swift-compile-window")
            self.assertLess(events.index(kmp[1]), events.index(swift_start))

    def test_failure_preserves_exit_log_and_incomplete_phase(self):
        with tempfile.TemporaryDirectory() as temporary:
            folder = Path(temporary)
            result = self.run_child(folder,
                "print('PhaseScriptExecution Build\\\\ BeidSharedKit /tmp/script.sh');"
                "print('error: compile failed');raise SystemExit(65)")
            self.assertEqual(result.returncode, 65)
            self.assertIn("error: compile failed", result.stdout)
            events = [json.loads(line) for line in (folder / "timings.jsonl").read_text().splitlines()]
            self.assertEqual(events[-1]["exit_code"], 65)
            self.assertIn({"phase": "kmp", "event": "incomplete"},
                          [{"phase": e["phase"], "event": e["event"]} for e in events])

    def test_spm_progress_reaches_the_log_while_the_child_is_running(self):
        with tempfile.TemporaryDirectory() as temporary:
            folder = Path(temporary)
            # A timeout can kill the wrapper before it closes the log. Have the
            # child verify its own short line is visible before it exits.
            code = f"""
from pathlib import Path
import time
log = Path({str(folder / "build.log")!r})
print("resolving", flush=True)
deadline = time.monotonic() + 3
while not log.read_text():
    if time.monotonic() >= deadline:
        raise SystemExit(65)
    time.sleep(0.02)
"""
            result = self.run_child(folder, code, "spm")
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertEqual((folder / "build.log").read_text(), "resolving\n")
            self.assertNotIn("resolving", result.stdout)

    def test_spm_is_timed_separately(self):
        with tempfile.TemporaryDirectory() as temporary:
            folder = Path(temporary)
            self.assertEqual(self.run_child(folder, "print('resolved')", "spm").returncode, 0)
            events = [json.loads(line) for line in (folder / "timings.jsonl").read_text().splitlines()]
            self.assertEqual([(e["phase"], e["event"]) for e in events],
                             [("spm", "start"), ("spm", "end")])

    def test_termination_also_stops_the_child(self):
        with tempfile.TemporaryDirectory() as temporary:
            folder = Path(temporary)
            code = "import os, time; print(os.getpid(), flush=True); time.sleep(30)"
            wrapper = subprocess.Popen(
                [sys.executable, "-m", "scripts.ios_ci_timing", "--phase", "build",
                 "--log", str(folder / "build.log"), "--timings", str(folder / "timings.jsonl"),
                 "--", sys.executable, "-c", code], cwd=ROOT)
            log = folder / "build.log"
            deadline = time.monotonic() + 10
            while not (log.exists() and log.read_text().endswith("\n")):
                self.assertLess(time.monotonic(), deadline, "the child did not start")
                time.sleep(0.02)
            wrapper.terminate()
            self.assertEqual(wrapper.wait(timeout=10), 143)
            with self.assertRaises(ProcessLookupError):
                os.kill(int(log.read_text()), 0)

    def test_timeout_keeps_progress_and_identifies_the_stalled_phase(self):
        for phase in ("spm", "build"):
            with self.subTest(phase=phase), tempfile.TemporaryDirectory() as temporary:
                folder = Path(temporary)
                result = self.run_child(folder,
                    "import time; print('progress', flush=True); time.sleep(6)",
                    phase, "--timeout-seconds", "1")
                self.assertEqual(result.returncode, 124, result.stderr)
                self.assertEqual((folder / "build.log").read_text().strip(), "progress")
                events = [json.loads(line) for line in (folder / "timings.jsonl").read_text().splitlines()]
                self.assertEqual((events[-1]["phase"], events[-1]["event"]), (phase, "timeout"))
                self.assertEqual(events[-1]["exit_code"], 124)
                self.assertNotIn("progress", result.stdout)
