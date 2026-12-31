"""Tests for scripts/check_observe_never_connects.py.

The checker's own failure mode is passing when it should not -- a guard that
quietly checks nothing looks exactly like a guard that passes. So these cover
both directions: the real source is clean today, and a planted call is caught.
"""
import contextlib
import io
import importlib.util
import sys
import tempfile
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent.parent
CHECKER = REPO_ROOT / "scripts" / "check_observe_never_connects.py"

spec = importlib.util.spec_from_file_location("check_observe_never_connects", CHECKER)
checker = importlib.util.module_from_spec(spec)
sys.modules[spec.name] = checker
spec.loader.exec_module(checker)


class OffendingLinesTest(unittest.TestCase):
    def test_a_planted_connect_is_found(self):
        found = checker.offending_lines("    central.connect(peripheral, options: nil)\n")
        self.assertEqual([(1, "connect(", "connects to a peripheral")], found)

    def test_the_engine_is_forbidden_too(self):
        # The engine is the subtle one: it looks passive from the call site
        # and enqueues a connect on every discovery that clears its guard.
        found = checker.offending_lines("  private let engine = BarnardEngine()\n")
        self.assertEqual(1, len(found))
        self.assertEqual("BarnardEngine(", found[0][1])

    def test_comments_describing_the_rule_do_not_trip_it(self):
        # The source explains itself by naming these calls. A checker that
        # could not tell prose from code would make the explanation
        # unwritable.
        found = checker.offending_lines("  // No connect(, no discoverServices(, ever.\n")
        self.assertEqual([], found)

    def test_a_call_after_a_comment_on_the_same_line_is_still_found(self):
        found = checker.offending_lines("  central.connect(p) // safe, honest\n")
        self.assertEqual(1, len(found))

    def test_every_line_of_a_multiline_offence_is_reported(self):
        found = checker.offending_lines(
            "central.connect(p)\nlet x = 1\nperipheral.discoverServices(nil)\n"
        )
        self.assertEqual([1, 3], [number for number, _, _ in found])


class ScanFilterTest(unittest.TestCase):
    """chk-beid-590 mutated `withServices: [B001]` to `nil` and everything
    stayed green. These are the cover for that."""

    def test_the_real_scan_is_correctly_aimed(self):
        self.assertEqual([], checker.scan_failures(REPO_ROOT))

    def test_empty_filter_with_uuid_elsewhere_is_caught(self):
        with self._mutated("withServices: [Self.discoveryServiceUUID]", "withServices: []") as root:
            self.assertTrue(any("withServices" in failure for failure in checker.scan_failures(root)))

    def test_a_nil_service_filter_is_caught(self):
        with self._mutated("withServices: [Self.discoveryServiceUUID]", "withServices: nil") as root:
            failures = checker.scan_failures(root)
            self.assertTrue(failures)
            self.assertTrue(any("overflow area" in failure for failure in failures))

    def test_hardcoding_the_uuid_away_from_the_policy_is_caught(self):
        # The constant and its use must not drift: a test pins the policy
        # value, so a scan that stops reading it is unpinned again.
        with self._mutated(
            "CBUUID(string: LabScanPolicy.discoveryServiceUUIDString)",
            'CBUUID(string: "0000FFFF-0000-1000-8000-00805F9B34FB")',
        ) as root:
            failures = checker.scan_failures(root)
            self.assertTrue(any("LabScanPolicy" in failure for failure in failures))

    def test_removing_the_scan_entirely_is_caught(self):
        with self._mutated("central.scanForPeripherals(", "central.doNothing(") as root:
            failures = checker.scan_failures(root)
            self.assertTrue(any("does observe still scan" in failure for failure in failures))

    def test_a_missing_policy_file_fails_rather_than_passing(self):
        with tempfile.TemporaryDirectory() as sandbox:
            self.assertTrue(checker.scan_failures(Path(sandbox)))

    def test_a_commented_out_nil_does_not_trip_it(self):
        # The source explains the rule by naming the mistake.
        with self._mutated(
            "    central.scanForPeripherals(",
            "    // withServices: nil would be wrong\n    central.scanForPeripherals(",
        ) as root:
            self.assertEqual([], checker.scan_failures(root))

    @contextlib.contextmanager
    def _mutated(self, old, new):
        """A copy of the tree with one substitution applied to the scan source."""
        with tempfile.TemporaryDirectory() as sandbox:
            root = Path(sandbox)
            for relative in set(checker.OBSERVE_SOURCES) | {
                checker.SCAN_SOURCE,
                checker.SCAN_POLICY_SOURCE,
            }:
                source = REPO_ROOT / relative
                target = root / relative
                target.parent.mkdir(parents=True, exist_ok=True)
                text = source.read_text(encoding="utf-8")
                if relative == checker.SCAN_SOURCE:
                    self.assertIn(old, text, f"mutation target missing from {relative}")
                    text = text.replace(old, new)
                target.write_text(text, encoding="utf-8")
            yield root


class MainTest(unittest.TestCase):
    def test_the_real_observe_source_is_clean(self):
        self.assertEqual(0, self._run(REPO_ROOT))

    def test_a_missing_source_fails_rather_than_passing_vacuously(self):
        with tempfile.TemporaryDirectory() as empty:
            self.assertEqual(1, self._run(Path(empty)))

    def test_a_planted_call_in_a_copy_of_the_tree_fails(self):
        with tempfile.TemporaryDirectory() as sandbox:
            root = Path(sandbox)
            for relative in (*checker.OBSERVE_SOURCES, checker.SCAN_POLICY_SOURCE):
                target = root / relative
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_bytes((REPO_ROOT / relative).read_bytes())
            self.assertEqual(0, self._run(root))
            for relative in checker.OBSERVE_SOURCES:
                target = root / relative
                original = target.read_text()
                target.write_text(original + "\n// planted\nx.connect(p)\n")
                with contextlib.redirect_stderr(io.StringIO()) as errors:
                    self.assertEqual(1, self._run(root))
                self.assertIn(f"{relative}:", errors.getvalue())
                self.assertIn("connect(", errors.getvalue())
                target.write_text(original)

    def _run(self, root):
        argv = sys.argv
        sys.argv = ["check_observe_never_connects.py", "--root", str(root)]
        try:
            return checker.main()
        finally:
            sys.argv = argv


if __name__ == "__main__":
    unittest.main()
