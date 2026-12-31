"""Classify original XCTest failures without changing a test or job verdict."""

from __future__ import annotations

import argparse
import json
from pathlib import Path
import re

# Match diagnostics emitted by the runner or XCTest. Assertions can quote
# these strings as their messages and must never become retry candidates.
APP_ID = r"org\.levarac\.beid"
DIAGNOSTICS = (
    ("A", "terminate", rf"Failed to terminate {APP_ID}(?=[:\s]|$)"),
    ("A", "launch-no-pid", rf"Application '{APP_ID}' does not have a process ID"),
    ("A", "launch-timeout", rf"Failed to launch <[^\n]*{APP_ID}\b[^\n]*> via Xcode: Timed out while launching application via Xcode\."),
    ("B", "event-loop-idle", r"(?:App|Application) event loop idle notification not received\b"),
    ("B", "hittability", r"Failed to determine hittability of [^\n]+: Activation point invalid and no suggested hit points"),
)


# Test-authored failures: assertions, XCTUnwrap, XCTFail (reported as
# "failed - <message>"), expectation waits and execution-time limits.
ASSERTION = re.compile(r"\b(?:XCTAssert\w*|XCTUnwrap|XCTFail|Asynchronous wait failed"
                       r"|Test Case .* exceeded execution time allowance)\b|\A\s*failed\b(?! to boot\b)")


def classify(message, phase="test"):
    if ASSERTION.search(message):
        return "unknown", "unclassified"
    first = message.strip().splitlines()[0] if message.strip() else ""
    if phase == "simulator-boot" and re.match(r"(?:Unable to boot (?:the )?(?:Simulator|device)|Failed to boot (?:the )?(?:Simulator|device))\b", first, re.I):
        return "A", "simulator-boot"
    # A stall is attributable only when the runner explicitly reports a host
    # responsiveness failure during startup. Missing case output alone is insufficient.
    if phase == "before-test-body" and re.match(r"(?:The )?[Tt]est (?:runner|host) (?:is |was )?(?:unresponsive|not responding)\b", first):
        return "A", "pre-test-host-stall"
    if phase == "test":
        for category, signature, pattern in DIAGNOSTICS:
            if re.match(pattern, first):
                return category, signature
    return "unknown", "unclassified"


def classify_boot(log):
    for line in log.splitlines():
        if classify(line, "simulator-boot")[0] == "A" or (
            re.search(r"uncaught exception|terminating process due to|CoreSimulator.*exception", line, re.I)
            and re.search(r"devicePair", line, re.I)
        ):
            return "A", "simulator-boot"
    return "unknown", "unclassified"


def summarize(summary):
    failures = summary.get("testFailures")
    if not failures or not isinstance(failures, list):
        return [{"class": "unknown", "signature": "missing-test-failure", "test": None}]
    records = []
    for failure in failures:
        if not isinstance(failure, dict):
            failure = {}
        msg = failure.get("failureText")
        before_body = (summary.get("totalTestCount") == 0 and not failure.get("testIdentifierString")
                       and not failure.get("testName"))
        category, signature = classify(msg if isinstance(msg, str) else "",
                                       "before-test-body" if before_body else "test")
        records.append({"class": category, "signature": signature,
                        "test": failure.get("testIdentifierString") or failure.get("testName")})
    return records


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--summary", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--job-summary", type=Path)
    parser.add_argument("--boot-outcome", default="")
    parser.add_argument("--boot-log", type=Path)
    parser.add_argument("--execution-outcome", default="")
    args = parser.parse_args()
    try:
        summary = json.loads(args.summary.read_text())
        if not isinstance(summary, dict):
            raise ValueError("invalid XCTest summary")
    except (OSError, ValueError):
        summary = {}
    if args.boot_outcome == "failure" and args.execution_outcome == "skipped":
        log = args.boot_log.read_text(errors="replace") if args.boot_log and args.boot_log.is_file() else ""
        category, signature = classify_boot(log)
        failures = [{"class": category, "signature": signature, "test": None}]
    else:
        failures = summarize(summary)
    args.output.write_text(json.dumps({"schema": 1, "first_failures": failures}, indent=2) + "\n")
    if args.job_summary:
        with args.job_summary.open("a") as output:
            print("\n### Original test failures\n", file=output)
            for record in failures:
                # Retain the full case identifier in JSON, never render a test-supplied message.
                case = re.sub(r"[^A-Za-z0-9_/().-]", "?", str(record["test"] or "unavailable"))
                print(f'::warning title=Original XCTest failure::{record["class"]} / {record["signature"]} / {case}')
                print(f'- {record["class"]} / {record["signature"]} / `{case}`', file=output)


if __name__ == "__main__":
    main()
