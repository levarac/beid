from contextlib import redirect_stdout
import io
import json
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

from scripts import ios_lane_load
from scripts.tests.workflow_yaml import workflow_data


def recorded(root):
    output = io.StringIO()
    with redirect_stdout(output):
        ios_lane_load.finish(root)
    return output.getvalue()


class IOSLaneLoadTests(unittest.TestCase):
    def test_only_the_interval_row_has_lane_cpu_and_disk_load(self):
        output = ("disk0 disk12 cpu\nKB/t tps MB/s KB/t tps MB/s us sy id\n"
                  "12.8 50 3.1 0.0 0 0.0 21 9 70\n"
                  "10.2 16 1.4 6.1 4 0.3 7 3 90\n")
        self.assertEqual(ios_lane_load.interval_io(output), {
            "cpu_user_pct": 7, "cpu_system_pct": 3, "cpu_idle_pct": 90,
            "disk0_tps": 16, "disk0_MB_s": 1.4, "disk12_tps": 4, "disk12_MB_s": 0.3,
        })
        self.assertEqual(ios_lane_load.interval_io(output.rsplit("\n", 2)[0]), {})

    def test_unavailable_probes_do_not_fabricate_zero_load(self):
        with tempfile.TemporaryDirectory() as root, patch.object(ios_lane_load, "probe", return_value=""):
            sample = ios_lane_load.sample(Path(root))
        self.assertGreater(sample["disk_free_bytes"], 0)
        self.assertIn("utc_ms", sample)
        self.assertIn("monotonic_s", sample)
        self.assertNotIn("cpu_idle_pct", sample)
        self.assertNotIn("pressure_level", sample)
        self.assertNotIn("pageouts", sample)

    def test_public_log_contains_only_numeric_metrics_from_complete_rows(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            row = {"utc_ms": 42, "disk0_MB_s": 1.2, "pressure_level": "private-value", "/private/path": 3}
            (root / "ui-load.live").write_text('invalid\n[]\n' + json.dumps(row) + '\n{"utc_ms":')
            lines = recorded(root).splitlines()
            self.assertTrue((root / "ui-load.stop").exists())
            self.assertEqual(len(lines), 3)
            self.assertEqual(lines[1], 'BEID_UI_LOAD {"utc_ms":42,"disk0_MB_s":1.2}')
            self.assertEqual(lines[2], 'BEID_UI_LOAD {"samples":1}')

    def test_log_budget_includes_prefixes_and_newlines(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "ui-load.live").write_bytes(b'{"utc_ms":1}\n' * 1000)
            with patch.object(ios_lane_load, "MAX_BYTES", 1024):
                output = recorded(root)
            self.assertLessEqual(len(output.encode()), 1024)
            self.assertGreater(len(output.splitlines()), 2)

    def test_observer_failure_is_isolated_from_the_workflow(self):
        path = Path(__file__).resolve().parents[2] / ".github/workflows/pr-ci-ios-macos.yml"
        steps = workflow_data(path.read_text())["jobs"]["tests"]["steps"]
        names = [step.get("name") for step in steps]
        start = names.index("Start UI lane load sampling")
        finish = names.index("Record UI lane load samples")
        self.assertLess(start, names.index("Create shard-owned simulator"))
        self.assertGreater(finish, names.index("Delete shard-owned simulator"))
        self.assertIn("!cancelled()", steps[finish]["if"])
        # Missing collector and an invalid destination: both steps still exit zero.
        with tempfile.TemporaryDirectory() as temp:
            for i in (start, finish):
                self.assertIn("startsWith(matrix.lane, 'ui-')", steps[i]["if"])
                result = subprocess.run(["/bin/bash", "-eo", "pipefail", "-c", steps[i]["run"]],
                                        cwd=temp, env={"PATH": temp, "CI_OUTPUT_ROOT": temp + "/absent"},
                                        capture_output=True, text=True)
                self.assertEqual(result.returncode, 0)
                self.assertEqual(result.stderr, "")
            self.assertEqual(result.stdout.strip(), 'BEID_UI_LOAD {"sampling_error":1}')


def ps_output(*rows, cut=False):
    text = "".join(f"{pid:>6} {cpu:>10} {rss:>8} {comm}\n" for pid, cpu, rss, comm in rows)
    return text[:-5] if cut else text


def window(fields):
    return fields["top_s"], fields["top"]


class IOSLaneProcessTests(unittest.TestCase):
    def test_parsing_keeps_base_names_with_spaces_and_drops_a_cut_last_line(self):
        output = ps_output((1, "0:01.50", 2048, "/sbin/launchd"),
                           (42, "1:02:03.25", 4096, "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"),
                           (77, "123:04.00", 100, "/usr/bin/simctl"), cut=True)
        self.assertEqual(ios_lane_load.parse_ps(output), {
            1: (1.5, 2048, "launchd"),
            42: (3723.25, 4096, "Google Chrome"),
        })
        self.assertEqual(ios_lane_load.cpu_seconds("2-01:00:00.5"), 2 * 86400 + 3600.5)
        for bad in ("", "1.5", "a:01.00", "1:2:3:4.0", "x-1:00.0"):
            self.assertIsNone(ios_lane_load.cpu_seconds(bad))

    def test_top_uses_cpu_time_between_samples(self):
        tracker = ios_lane_load.ProcessTracker(cpus=3)
        first = ps_output((10, "0:10.00", 1024, "/a/XCTRunner"), (11, "0:20.00", 2048, "/b/Simulator"),
                          (12, "0:05.00", 512, "/c/gone"), (13, "0:30.00", 512, "/d/old"))
        self.assertIsNone(tracker.update(first, 100.0))
        # pid 12 disappears, pid 13 is reused by another program, pid 14 is new.
        second = ps_output((10, "0:14.00", 1024, "/a/XCTRunner"), (11, "0:20.50", 3072, "/b/Simulator"),
                           (13, "0:01.00", 256, "/d/new"), (14, "0:02.00", 10240, "/e/xcodebuild"))
        self.assertEqual(tracker.update(second, 105.0), {
            "top_s": 5, "top": [["XCTRunner", 80, 1], ["xcodebuild", 40, 10], ["new", 20, 0], ["Simulator", 10, 3]],
            "other_pct": 0, "gone": 2, "gone_top": [["gone", 1], ["old", 1]]})

    def test_an_unrecorded_list_is_folded_into_the_next_window(self):
        tracker = ios_lane_load.ProcessTracker(cpus=1)
        tracker.update(ps_output((5, "0:00.00", 0, "a")), 0.0)
        self.assertEqual(window(tracker.update(ps_output((5, "0:01.00", 0, "a")), 5.0)), (5, [["a", 20, 0]]))
        # Not committed: the next window still starts at 0 s.
        self.assertEqual(window(tracker.update(ps_output((5, "0:04.00", 0, "a")), 10.0)), (10, [["a", 40, 0]]))
        tracker.commit()
        self.assertEqual(window(tracker.update(ps_output((5, "0:09.00", 0, "a")), 15.0)), (5, [["a", 100, 0]]))

    def test_top_keeps_five_and_caps_at_all_cpus(self):
        tracker = ios_lane_load.ProcessTracker(cpus=2)
        rows = [(pid, "0:00.00", 0, f"p{pid}") for pid in range(1, 9)]
        tracker.update(ps_output(*rows), 0.0)
        later = [(pid, f"0:{pid:02d}.00", 0, f"p{pid}") for pid in range(1, 8)] + [(8, "9:00.00", 0, "p8")]
        fields = tracker.update(ps_output(*later), 10.0)
        self.assertEqual([entry[:2] for entry in fields["top"]],
                         [["p8", 200], ["p7", 70], ["p6", 60], ["p5", 50], ["p4", 40]])
        # p1..p3 used 6 s; the window can hold 20 s, of which p8 alone was capped at 20 s.
        self.assertEqual(fields["other_pct"], 0)

    def test_failing_probe_leaves_the_field_absent_and_keeps_the_last_snapshot(self):
        tracker = ios_lane_load.ProcessTracker(cpus=1)
        tracker.update(ps_output((5, "0:00.00", 0, "a")), 0.0)
        self.assertIsNone(tracker.update("", 5.0))
        self.assertIsNone(tracker.update("garbage\n", 5.0))
        self.assertEqual(tracker.update(ps_output((5, "0:05.00", 0, "a")), 10.0),
                         {"top_s": 10, "top": [["a", 50, 0]], "other_pct": 0, "gone": 0})
        with tempfile.TemporaryDirectory() as root, patch.object(ios_lane_load, "probe", return_value=""):
            sample = ios_lane_load.sample(Path(root), tracker)
        for key in ios_lane_load.PROCESS_FIELDS:
            self.assertNotIn(key, sample)

    def test_top_plus_other_is_all_visible_cpu(self):
        tracker = ios_lane_load.ProcessTracker(cpus=8)
        rows = [(pid, "0:00.00", 0, f"p{pid}") for pid in range(1, 10)]
        tracker.update(ps_output(*rows), 0.0)
        # Nine survivors use 1..9 s and a process born inside the window used 0.5 s.
        later = [(pid, f"0:{pid:02d}.00", 0, f"p{pid}") for pid in range(1, 10)] + [(99, "0:00.50", 0, "born")]
        fields = tracker.update(ps_output(*later), 10.0)
        self.assertEqual([entry[:2] for entry in fields["top"]], [["p9", 90], ["p8", 80], ["p7", 70], ["p6", 60], ["p5", 50]])
        self.assertEqual(fields["other_pct"], 105)  # 1 + 2 + 3 + 4 + 0.5 s over 10 s
        self.assertEqual(sum(entry[1] for entry in fields["top"]) + fields["other_pct"], 455)
        self.assertEqual(fields["gone"], 0)
        self.assertNotIn("gone_top", fields)

    def test_exited_app_and_reused_pids_are_counted_as_gone(self):
        tracker = ios_lane_load.ProcessTracker(cpus=3)
        first = ps_output((10, "0:10.00", 0, "/a/Beid"), (11, "0:01.00", 0, "/b/Beid"), (12, "0:01.00", 0, "/c/Beid"),
                          (20, "0:02.00", 0, "/d/xctest"), (21, "0:03.00", 0, "/e/old tool"),
                          (22, "0:00.10", 0, "/f/ps"), (23, "0:00.10", 0, "/g/caf\u00e9"), (30, "0:50.00", 0, "/h/diagnosticd"))
        tracker.update(first, 0.0)
        # All three Beid instances and xctest exit; pid 21 is reused by another program; pid 23's name is private.
        second = ps_output((21, "0:00.20", 0, "/x/new tool"), (30, "0:55.00", 0, "/h/diagnosticd"),
                           (40, "0:00.30", 0, "/a/Beid"))
        fields = tracker.update(second, 5.0)
        self.assertEqual(fields["gone"], 7)
        self.assertEqual(fields["gone_top"], [["Beid", 3], ["?", 1], ["old tool", 1]])
        self.assertEqual(fields["top"], [["diagnosticd", 100, 0], ["Beid", 6, 0], ["new tool", 4, 0]])
        self.assertEqual(fields["other_pct"], 0)
        # Nothing left to say about an idle window: it folds into the next one.
        tracker.commit()
        self.assertIsNone(tracker.update(second, 10.0))

    def test_names_that_could_forge_log_lines_become_the_placeholder(self):
        for name in ("Simulator", "Google Chrome Helper (GPU)", "com.apple.CoreSimulator.CoreSimulatorService"[:32]):
            self.assertEqual(ios_lane_load.public_name(name), name)
        for name in ("evil\n::error::x", "a::b", "café", "日本語", "-zsh", "tab\tname", "x" * 33, "", None, 7):
            self.assertEqual(ios_lane_load.public_name(name), "?")
        self.assertEqual(ios_lane_load.parse_ps(ps_output((3, "0:01.00", 0, "/x/café")))[3][2], "?")

    def test_public_log_revalidates_stored_processes(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            rows = [{"utc_ms": 1, "top_s": 5, "top": [["ok", 5, 2], ["bad\n::warning::", 3, 1]]},
                    {"utc_ms": 2, "top_s": 5, "top": [["ok", "5", 2]]},
                    {"utc_ms": 3, "top_s": 5, "top": [["ok", 1, 1]] * 6},
                    {"utc_ms": 4, "top": "launchd"}, {"utc_ms": 5, "top": [["ok", 1, 1]]}]
            (root / "ui-load.live").write_text("".join(json.dumps(row) + "\n" for row in rows))
            lines = recorded(root).splitlines()
        self.assertEqual(lines[1:6], ['BEID_UI_LOAD {"utc_ms":1,"top_s":5,"top":[["ok",5,2],["?",3,1]]}',
                                      'BEID_UI_LOAD {"utc_ms":2}', 'BEID_UI_LOAD {"utc_ms":3}',
                                      'BEID_UI_LOAD {"utc_ms":4}', 'BEID_UI_LOAD {"utc_ms":5}'])
        self.assertTrue(all(line.startswith("BEID_UI_LOAD {") for line in lines))

    def test_public_log_revalidates_other_and_gone(self):
        top = {"top_s": 5, "top": [["ok", 5, 2]]}
        rows = [dict(top, utc_ms=1, other_pct=210, gone=4, gone_top=[["Beid", 3], ["bad\n::error::", 1]]),
                dict(top, utc_ms=2, other_pct=-1, gone=2**31, gone_top=[["a", 1]] * 4),
                dict(top, utc_ms=3, other_pct=1.5, gone="3", gone_top=[["a", "1"]]),
                dict(top, utc_ms=4, top_s=5.0, other_pct=7, gone=1, gone_top=[["a", 1]]),
                {"utc_ms": 5, "other_pct": 7, "gone": 1, "gone_top": [["a", 1]]},
                dict(utc_ms=6, top_s=5, top=[], other_pct=40, gone=0)]
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "ui-load.live").write_text("".join(json.dumps(row) + "\n" for row in rows))
            lines = recorded(root).splitlines()
        self.assertEqual(lines[1:7], [
            'BEID_UI_LOAD {"utc_ms":1,"top_s":5,"top":[["ok",5,2]],"other_pct":210,"gone":4,'
            '"gone_top":[["Beid",3],["?",1]]}',
            'BEID_UI_LOAD {"utc_ms":2,"top_s":5,"top":[["ok",5,2]]}',
            'BEID_UI_LOAD {"utc_ms":3,"top_s":5,"top":[["ok",5,2]]}',
            'BEID_UI_LOAD {"utc_ms":4}', 'BEID_UI_LOAD {"utc_ms":5}',
            'BEID_UI_LOAD {"utc_ms":6,"top_s":5,"top":[],"other_pct":40,"gone":0}'])

    def test_all_samples_fit_with_worst_case_processes(self):
        top = [["x" * 32, ios_lane_load.MAX_INT, ios_lane_load.MAX_INT]] * ios_lane_load.TOP_N
        processes = {"top_s": ios_lane_load.MAX_INT, "top": top, "other_pct": ios_lane_load.MAX_INT,
                     "gone": ios_lane_load.MAX_INT,
                     "gone_top": [["x" * 32, ios_lane_load.MAX_INT]] * ios_lane_load.GONE_N}
        for disks in (1, 2, 4):
            base = {"utc_ms": 1764400000000, "monotonic_s": 1234567.123, "io_elapsed_s": 7.002,
                    "cpu_user_pct": 100, "cpu_system_pct": 100, "cpu_idle_pct": 100, "pressure_level": 4,
                    "pageouts": 4294967295, "swapouts": 4294967295, "compressor_pages": 4294967295,
                    "disk_free_bytes": 999999999999999}
            for d in range(disks):
                base.update({f"disk{10 + d}_tps": 99999, f"disk{10 + d}_MB_s": 9999.99})
            with self.subTest(disks=disks):
                plain, plain_rows = self.collected(base)
                stored, with_top = self.collected(dict(base, **processes))
                self.assertLessEqual(len(stored.encode()), ios_lane_load.MAX_BYTES)
                # Processes never cost a base sample, whatever the number of disks.
                self.assertEqual(with_top.splitlines()[-1], plain_rows.splitlines()[-1])
                self.assertEqual([json.loads(line)["utc_ms"] for line in stored.splitlines()],
                                 [json.loads(line)["utc_ms"] for line in plain.splitlines()])
                if disks <= 2:
                    self.assertEqual(with_top.splitlines()[-1],
                                     'BEID_UI_LOAD {"samples":%d}' % ios_lane_load.MAX_SAMPLES)
                    self.assertGreater(stored.count('"gone_top"'), 0)
                    # Each public row with processes carries all of them, validated.
                    public = [json.loads(line[len(ios_lane_load.LOG_PREFIX):]) for line in with_top.splitlines()]
                    self.assertTrue(all(row.keys() >= set(processes) for row in public if "top" in row))
                else:  # Four disks at their widest already exceed the row budget without processes.
                    self.assertGreater(len(json.dumps(base, separators=(",", ":"))), ios_lane_load.ROW_BUDGET)
                    self.assertEqual(stored.count('"top"'), 0)

    def collected(self, row):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            with patch.object(ios_lane_load, "sample", lambda *_: dict(row)), \
                    patch.object(ios_lane_load.time, "sleep"):
                ios_lane_load.collect(root)
            stored = (root / "ui-load.live").read_text()
            output = recorded(root)
        self.assertLessEqual(len(output.encode()), ios_lane_load.MAX_BYTES)
        return stored, output
