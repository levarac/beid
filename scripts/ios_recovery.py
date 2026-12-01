"""Validate one isolated Class A retry while preserving the first XCTest result.

Class A covers runner and simulator failures that happen outside the test's
own logic: app launch or termination failures, simulator boot failures and a
host stall reported before any test body starts. The original lane repeats once
on a new simulator. Every other failure, including assertions, test timeouts,
unknown diagnostics and Class B XCTest diagnostics, keeps the lane red.
"""

from __future__ import annotations

from collections import Counter
import json
from pathlib import Path
import uuid

from scripts.ios_first_failure import classify, classify_boot, summarize
from scripts.ios_ui_smoke import release_gate_recovery_allowed, result_cases, ui_shard_lanes, validate_lane
from scripts.run_local_tests import parse_xcresult_tests, validate_xcresult_summary

BOOT_SECONDS = 600
COLLECT_SECONDS = 300


def checked_summary(tree, summary, verdict):
    if (not isinstance(summary, dict) or summary.get("result") != verdict
            or summary.get("expectedFailures", 0) != 0
            or validate_xcresult_summary(summary, parse_xcresult_tests(tree))):
        raise ValueError("XCTest verdict or summary counts disagree with the result tree")


def retry_plan(expected, skips, tree, summary):
    if (summary.get("result") == "Failed" and summary.get("totalTestCount") == 0
            and all(summary.get(key) == 0 for key in ("failedTests", "passedTests", "skippedTests"))
            and isinstance(tree.get("testNodes"), list) and not result_cases(tree)):
        records = summary.get("testFailures") or []
        if records and all(not r.get("testIdentifierString") and not r.get("testName") and
                           classify(r.get("failureText", ""), "before-test-body") == ("A", "pre-test-host-stall")
                           for r in records):
            return {"category": "A", "selection": sorted(expected), "signatures": ["pre-test-host-stall"]}
    checked_summary(tree, summary, "Failed")
    cases = result_cases(tree)
    if Counter(test for test, _, _ in cases) != Counter(expected):
        raise ValueError("incomplete or duplicated initial inventory")
    failures = set()
    for test, status, _ in cases:
        if test in skips:
            if status != "Skipped":
                raise ValueError("environment exclusion changed outcome")
        elif status == "Failed":
            failures.add(test)
        elif status != "Passed":
            raise ValueError("unknown or unfinished initial test")

    signed = set()
    for record in summarize(summary):
        identifier = record["test"]
        if not isinstance(identifier, str):
            raise ValueError("missing failure identifier")
        name = identifier.removesuffix("()")
        matches = [test for test in failures if test == name or test.split("/", 1)[1] == name]
        if len(matches) != 1:
            raise ValueError("ambiguous first failure")
        if record["class"] != "A":
            raise ValueError("only Class A runner or simulator failures can retry")
        signed.add((matches[0], record["signature"]))
    if not failures or {test for test, _ in signed} != failures:
        raise ValueError("failure records differ from the original failed tests")
    return {"category": "A", "selection": sorted(expected),
            "signatures": sorted({signature for _, signature in signed})}


def verify_retry(expected, skips, tree, summary, second_tree, second_summary, plan):
    if retry_plan(expected, skips, tree, summary) != plan:
        raise ValueError("recovery request differs from the initial XCTest evidence")
    return checked_retry(plan, skips, second_tree, second_summary)


def checked_retry(plan, skips, second_tree, second_summary):
    checked_summary(second_tree, second_summary, "Passed")
    if second_summary.get("testFailures"):
        raise ValueError("retry contains failure diagnostics")
    return validate_lane(plan["selection"], second_tree, skips)


def read_json(path):
    return json.loads(path.read_text())


def boot_plan(log, expected):
    if classify_boot(log)[0] != "A":
        raise ValueError("missing explicit simulator boot failure")
    return {"category": "A", "selection": sorted(expected), "signatures": ["simulator-boot"]}


def lane_inventory(manifest, lane):
    if manifest["mode"] != "full" or manifest["ui_scope"] != "release-gate":
        raise ValueError("recovery requires the release gate")
    expected = manifest["unit"] if lane == "unit" else ui_shard_lanes(manifest["shards"])[lane]
    return expected, manifest["unit_skips"] + manifest["iphone_skips"]


def original_plan(folder, expected, skips, origin):
    if origin == "boot":
        return boot_plan((folder / "test-boot.log").read_text(), expected)
    if origin != "tests":
        raise ValueError("unrecognized failure stage")
    return retry_plan(expected, skips, read_json(folder / "test-tree.json"),
                      read_json(folder / "test-summary.json"))


def verified_folder(folder, expected, skips, *, run_id, sha):
    """Return the lane's effective cases after rechecking the original and the retry."""
    receipt = read_json(folder / "test-recovery.json")
    first, second = (uuid.UUID(receipt[key]) for key in ("original_device", "retry_device"))
    if first == second or receipt["run_attempt"] != 1:
        raise ValueError("the retry requires a new simulator within the first attempt")
    if run_id is None or receipt.get("run_id") != str(run_id) or receipt.get("sha") != sha:
        raise ValueError("recovery evidence is from another run or head")
    plan = receipt["plan"]
    if plan.get("category") != "A" or original_plan(folder, expected, skips, receipt["origin"]) != plan:
        raise ValueError("recovery selection or phase differs from original evidence")
    return checked_retry(plan, skips, read_json(folder / "test-retry-tree.json"),
                         read_json(folder / "test-retry-summary.json"))


def main():
    import argparse
    import os
    import subprocess
    import sys
    from scripts.ci_simulator import create_simulator

    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("plan", "retry"))
    args = parser.parse_args()
    folder = Path(os.environ["CI_OUTPUT_ROOT"])
    lane = os.environ["TEST_LANE"]
    run_id = os.environ["GITHUB_RUN_ID"]
    sha = os.environ["EXPECTED_SHA"]
    manifest = read_json(folder / "manifest.json")
    expected, skips = lane_inventory(manifest, lane)
    event = os.environ["GITHUB_EVENT_NAME"]
    attempt = int(os.environ["GITHUB_RUN_ATTEMPT"])
    if not release_gate_recovery_allowed(event, os.environ.get("MERGE_GROUP_BASE_REF"), attempt) or manifest["sha"] != sha:
        raise ValueError("recovery requires the exact release UI gate head and original workflow attempt")
    origin = os.environ["ORIGIN"]
    plan = original_plan(folder, expected, skips, origin)
    if args.action == "plan":
        candidate = {"shard": lane, "run_id": run_id, "sha": sha, "plan": plan}
        (folder / "test-retry-candidate.json").write_text(json.dumps(candidate) + "\n")
        return

    # Fresh result path and simulator; never offer more than one invocation.
    bundle = folder / "Retry.xcresult"
    with (folder / "test-retry-reserved.json").open("x") as output:
        json.dump(plan, output)
    first = os.environ["SIMULATOR_UDID"]
    second = create_simulator(f"ci-beid-{run_id}-{lane}-retry", "iOS 27.0")
    if uuid.UUID(first) == uuid.UUID(second):
        raise ValueError("fresh simulator has the original identifier")
    with open(os.environ["GITHUB_OUTPUT"], "a") as output:
        print(f"udid={second}", file=output)
    subprocess.run(["xcrun", "simctl", "boot", second], check=True, timeout=BOOT_SECONDS)
    subprocess.run(["xcrun", "simctl", "bootstatus", second, "-b"], check=True, timeout=BOOT_SECONDS)
    arguments = [f"-only-testing:{test}" for test in plan["selection"]]
    result = subprocess.run(["xcodebuild", "-quiet", "test-without-building", "-xctestrun", os.environ["XCTESTRUN"],
                             "-destination", f"platform=iOS Simulator,id={second}",
                             "-derivedDataPath", str(folder / "DerivedData"),
                             "-resultBundlePath", str(bundle), "-parallel-testing-enabled", "NO",
                             "-maximum-concurrent-test-simulator-destinations", "1", *arguments])
    for kind, name in (("summary", "summary"), ("tests", "tree")):
        with (folder / f"test-retry-{name}.json").open("wb") as output:
            subprocess.run(["xcrun", "xcresulttool", "get", "test-results", kind, "--path", str(bundle), "--compact"],
                           check=True, stdout=output, timeout=COLLECT_SECONDS)
    if result.returncode:
        sys.exit("isolated retry failed")
    receipt = {"plan": plan, "origin": origin, "original_device": first, "retry_device": second,
               "run_attempt": 1, "run_id": run_id, "sha": sha}
    (folder / "test-recovery.json").write_text(json.dumps(receipt, indent=2) + "\n")
    verified_folder(folder, expected, skips, run_id=run_id, sha=sha)
    with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as output:
        print(f"\nRecovered after one Class A retry ({len(plan['selection'])} selected tests). "
              "The original failure is counted and retained.", file=output)


if __name__ == "__main__":
    main()
