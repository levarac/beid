import unittest

from scripts.ios_first_failure import classify, summarize


class FirstFailureTests(unittest.TestCase):
    def test_xctest_infrastructure_only(self):
        self.assertEqual(classify("Failed to terminate org.levarac.beid:123"), ("A", "terminate"))
        self.assertEqual(classify("App event loop idle notification not received"), ("B", "event-loop-idle"))
        self.assertEqual(classify("Failed to determine hittability of Button: Activation point invalid and no suggested hit points"), ("B", "hittability"))

    def test_phase_and_evidence_are_required(self):
        message = "Unable to boot the Simulator."
        self.assertEqual(classify(message, "simulator-boot")[0], "A")
        self.assertEqual(classify(message)[0], "unknown")
        for phase in ("test", "before-test-body"):
            self.assertEqual(classify("Timed out", phase)[0], "unknown")

    def test_assertions_and_unrelated_hangs_remain_failures(self):
        for msg in ("XCTAssertTrue failed - App event loop idle notification not received",
                    "XCTAssertTrue failed - Element did not become hittable",
                    "Asynchronous wait failed: Exceeded timeout", "Timed out while evaluating UI query",
                    "Failed to terminate org.levarac.beid.other:123"):
            self.assertEqual(classify(msg)[0], "unknown", msg)

    def test_preserves_mixed_and_missing_results(self):
        for summary in ({}, {"testFailures": []}):
            self.assertEqual(summarize(summary)[0]["class"], "unknown")
        rows = summarize({"testFailures": [{"testName": "one", "failureText": "App event loop idle notification not received"}, {"testName": "two", "failureText": "XCTAssertTrue failed"}]})
        self.assertEqual([(r["test"], r["class"]) for r in rows], [("one", "B"), ("two", "unknown")])

    def test_lowercase_boot_failure(self):
        self.assertEqual(classify("failed to boot the device", "simulator-boot"), ("A", "simulator-boot"))
        self.assertEqual(classify("failed - Failed to boot the device", "simulator-boot")[0], "unknown")

    def test_device_pair_exception_requires_related_evidence(self):
        from scripts.ios_first_failure import classify_boot

        self.assertEqual(classify_boot("devicePair ready\nuncaught exception in another service")[0], "unknown")
        self.assertEqual(classify_boot("uncaught exception accessing devicePair")[0], "A")
