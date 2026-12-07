#!/usr/bin/env python3
"""Select UI smoke tests and require their executed xcresult evidence."""

from __future__ import annotations

import argparse
import json
import math
import os
from pathlib import Path
import re
import sys
from collections import Counter

from scripts.run_local_tests import parse_xcresult_tests, validate_xcresult_summary


IDENTIFIER = re.compile(r"BeidUITests/[A-Za-z_]\w*/test\w+")
DEFAULT_LIST = Path("ios/ci/ui-smoke-tests.txt")
RELEASE_GATE = Path("ios/ci/release-ui-gate.json")
DEFAULT_DURATIONS = Path("scripts/ios-ui-durations.json")
IPHONE_SKIPS = Path("scripts/ios-ui-iphone-skips.txt")
UNIT_SKIPS = Path("scripts/ios-unit-debug-simulator-skips.txt")
UI_SHARD_COUNTS = (2, 3, 4, 5)
SMOKE_DEFERRED_UNIT_SUITES = (
    "ReportSubmissionOperatorIntegrationTests",
    "ProductionVenueBundleVerifierTests",
    "ReportProofLinkContainmentTests",
)


def unique_tests(tests, bundle):
    if not isinstance(tests, list) or not tests:
        raise ValueError(f"empty or malformed {bundle} enumeration")
    pattern = re.compile(rf"{bundle}/[A-Za-z_]\w*/test\w+")
    if any(not isinstance(test, str) or not pattern.fullmatch(test) for test in tests):
        raise ValueError(f"invalid {bundle} identifier")
    if len(set(tests)) != len(tests):
        raise ValueError(f"duplicate {bundle} identifier")
    return sorted(tests)


def parse_enumeration(payload):
    """Read xcodebuild -enumerate-tests' hierarchical JSON (not source counts)."""
    if not isinstance(payload, dict) or payload.get("errors") or not payload.get("values"):
        raise ValueError("invalid or failed Xcode test enumeration")
    tests = {"BeidTests": [], "BeidUITests": []}

    def walk(nodes, bundle=None, suite=None):
        if not isinstance(nodes, list):
            raise ValueError("malformed enumeration children")
        for node in nodes:
            if not isinstance(node, dict) or not isinstance(node.get("name"), str):
                raise ValueError("malformed enumeration node")
            name = node["name"]
            if name in tests:
                walk(node.get("children", []), name)
            elif bundle and suite is None:
                walk(node.get("children", []), bundle, name.removeprefix(bundle + "."))
            elif bundle:
                if node.get("children"):
                    raise ValueError("unexpected nested test enumeration")
                tests[bundle].append(f"{bundle}/{suite}/{name.removesuffix('()')}")
            else:
                walk(node.get("children", []))

    walk(payload["values"])
    return {bundle: unique_tests(items, bundle) for bundle, items in tests.items()}


def selected_full_ui(inventory, scope):
    if scope == "all":
        return inventory
    if scope != "release-gate":
        raise ValueError(f"unknown UI coverage: {scope}")
    gate = unique_tests(json.loads(RELEASE_GATE.read_text()), "BeidUITests")
    missing = set(gate) - set(inventory)
    if missing:
        raise ValueError(f"release UI gate absent from compiled suite: {sorted(missing)}")
    return gate


def shard_tests(tests, durations, count):
    """Longest-first scheduling, with identifier and shard index as tie breakers."""
    tests = unique_tests(tests, "BeidUITests")
    if isinstance(count, bool) or count not in UI_SHARD_COUNTS:
        raise ValueError("UI shard count must be 2 through 5")
    weights = {}
    for test in tests:
        # New methods always get a positive weight and exactly one assignment.
        value = durations.get(test, 20.0)
        if isinstance(value, bool) or not isinstance(value, (int, float)) or not math.isfinite(value) or value <= 0:
            raise ValueError(f"invalid test duration: {test}")
        weights[test] = value
    shards, loads = [[] for _ in range(count)], [0.0] * count
    for test in sorted(tests, key=lambda test: (-weights[test], test)):
        index = min(range(count), key=lambda index: (loads[index], index))
        shards[index].append(test)
        loads[index] += weights[test]
    if any(not shard for shard in shards):
        raise ValueError("empty UI shard")
    return [sorted(shard) for shard in shards]


def ui_shard_lanes(shards):
    if not isinstance(shards, list) or len(shards) not in UI_SHARD_COUNTS or any(not shard for shard in shards):
        raise ValueError("missing UI shards")
    return {f"ui-{index + 1}": shard for index, shard in enumerate(shards)}


def result_case_nodes(payload):
    """Normalize case identifiers; retain duplicates so the ledger can reject them."""
    cases = []

    def walk(node, bundle=None, suite=None):
        if isinstance(node, list):
            for child in node:
                walk(child, bundle, suite)
            return
        if not isinstance(node, dict):
            return
        kind = str(node.get("nodeType", node.get("type", ""))).lower()
        if "bundle" in kind:
            bundle, suite = node.get("name"), None
        if kind == "test suite" and bundle:
            suite = str(node.get("name", "")).removeprefix(bundle + ".")
        if kind == "test case":
            if bundle not in ("BeidTests", "BeidUITests"):
                raise ValueError(f"unexpected test bundle: {bundle}")
            identifier = str(node.get("nodeIdentifier") or f"{suite}/{node.get('name', '')}").removesuffix("()")
            if not identifier.startswith(bundle + "/"):
                identifier = f"{bundle}/{identifier}"
            unique_tests([identifier], bundle)
            status = node.get("result", node.get("testStatus"))
            cases.append((identifier, status, node))
        for key in ("children", "testNodes", "subtests"):
            if key in node:
                walk(node[key], bundle, suite)

    walk(payload)
    return cases


def result_cases(payload):
    cases = []
    for identifier, status, node in result_case_nodes(payload):
        # A deliberately skipped case can omit its duration.
        missing_time = "durationInSeconds" not in node and "duration" not in node
        duration = 0.0 if status == "Skipped" and missing_time else case_duration(node)
        cases.append((identifier, status, duration))
    return cases


def validate_lane(expected, payload, allowed_skips=()):
    cases = result_cases(payload)
    identifiers = [case[0] for case in cases]
    if Counter(identifiers) != Counter(expected):
        raise ValueError(f"execution ledger mismatch: missing={sorted((Counter(expected) - Counter(identifiers)).elements())}, "
                         f"extra/duplicate={sorted((Counter(identifiers) - Counter(expected)).elements())}")
    for identifier, result, _ in cases:
        if identifier in allowed_skips:
            if result != "Skipped":
                raise ValueError(f"declared environment exclusion did not skip: {identifier}: {result}")
        elif result != "Passed":
            raise ValueError(f"test did not pass: {identifier}: {result}")
    return cases


def validate_unit_skips(skips, unit):
    if not isinstance(skips, list):
        raise ValueError("missing or malformed Debug Simulator unit skip list")
    if skips and not set(unique_tests(skips, "BeidTests")) <= set(unit):
        raise ValueError("stale Debug Simulator unit skip list")
    return skips


def smoke_unit_tests(unit):
    selected = [test for test in unit if test.split("/")[1] not in SMOKE_DEFERRED_UNIT_SUITES]
    if not selected:
        raise ValueError("smoke must select unit tests")
    return selected


def classifier_skip(event, needs):
    changes = needs.get("changes", {})
    outputs = changes.get("outputs", {})
    return (event == "pull_request" and changes.get("result") == "success"
            and outputs.get("ios") == "false" and outputs.get("error") == "false")


def latest_evidence(root, current_attempt):
    latest = {}
    for folder in root.iterdir():
        match = re.fullmatch(r"ios-evidence-([1-9][0-9]*)-(build|unit|ui-[1-9][0-9]*)", folder.name)
        if not folder.is_dir() or match is None:
            raise ValueError(f"unexpected evidence entry: {folder.name}")
        attempt, lane = int(match[1]), match[2]
        if attempt > current_attempt:
            raise ValueError(f"evidence is from a future attempt: {folder.name}")
        if lane not in latest or attempt > latest[lane][0]:
            latest[lane] = (attempt, folder)
    return latest


def release_gate_recovery_allowed(event, merge_group_base_ref, attempt):
    return attempt == 1 and (event == "pull_request" or
                             event == "merge_group" and merge_group_base_ref == "refs/heads/ci/release-merge-queue-scratch")


def full_lanes(manifest, scope, ui):
    selected = selected_full_ui(ui, scope)
    shards = ui_shard_lanes(manifest.get("shards"))
    if scope == "release-gate" and len(shards) != 2:
        raise ValueError("release UI gate requires exactly two shards")
    if Counter(test for shard in shards.values() for test in shard) != Counter(selected):
        raise ValueError("UI shard union has a gap or duplicate")
    return selected, {"unit": manifest["unit"], **shards}


def read_build_manifest(folder, *, verify_compiled):
    manifest = json.loads((folder / "manifest.json").read_text())
    if verify_compiled or "ui_scope" in manifest:
        compiled = parse_enumeration(json.loads((folder / "enumerated-tests.json").read_text()))
        if (compiled["BeidTests"] != unique_tests(manifest["unit"], "BeidTests")
                or compiled["BeidUITests"] != unique_tests(manifest["ui"], "BeidUITests")):
            raise ValueError("manifest differs from the compiled test inventory")
    return manifest


def validate_aggregate(event, needs, manifest, evidence, sha, *, ref=None, full_ui_set="all", recoveries=None,
                       attempt=None, run_id=None, merge_group_base_ref=None, group_recovered_lane=None):
    if needs.get("plan", {}).get("result") != "success":
        raise ValueError("test plan did not succeed")
    plan = needs["plan"].get("outputs", {})
    if classifier_skip(event, needs):
        if plan.get("run") != "false" or any(needs.get(job, {}).get("result") != "skipped"
                                               for job in ("build", "tests")):
            raise ValueError("classifier skip has inconsistent job results")
        return "Classifier skip: no iOS-affecting changes."
    mode = plan.get("mode")
    scope = full_ui_set if mode == "full" else "all"
    if plan.get("previous"):
        if scope == "release-gate":
            raise ValueError("release gate requires directly executed evidence")
        previous = json.loads(plan["previous"])
        changes = needs.get("changes", {})
        if not isinstance(previous, dict):
            raise ValueError("invalid prior iOS evidence")
        source = previous.get("source_event", "pull_request")
        pr_reuse = (event == source == "pull_request" and changes.get("result") == "success"
                    and changes.get("outputs", {}).get("error") == "false"
                    and changes.get("outputs", {}).get("ios") == "true")
        queue_reuse = (event == "push" and ref == "refs/heads/main" and source == "merge_group"
                       and mode == "full" and previous.get("sha") == sha and changes.get("result") == "skipped")
        if (not (pr_reuse or queue_reuse) or mode not in ("smoke", "full")
                or previous.get("mode") != mode or plan.get("run") != "false"
                or any(needs.get(job, {}).get("result") != "skipped" for job in ("build", "tests"))
                or manifest is not None or evidence or not re.fullmatch("[a-f0-9]{40}", previous["sha"])
                or type(previous["run_id"]) is not int or previous["run_id"] <= 0
                or type(previous["attempt"]) is not int or previous["attempt"] < 1
                or previous["attempt"] != 1 and previous["sha"] != sha):
            raise ValueError("inconsistent prior iOS execution evidence")
        origin = "merge_group " if queue_reuse else ""
        message = (f"{mode} check for {sha} uses execution at {previous['sha']} "
                   f"({origin}run {previous['run_id']}, attempt {previous['attempt']}).")
        if previous.get("conclusion") != "success":
            raise ValueError(f"Prior iOS check did not pass. {message} "
                             "Select Re-run all jobs for a fresh plan and test execution.")
        return message
    if plan.get("run") != "true" or mode not in ("full", "smoke"):
        raise ValueError("missing or invalid test plan")
    for job in ("build", "tests") if mode == "full" else ("build",):
        if needs.get(job, {}).get("result") != "success":
            raise ValueError(f"needed job did not succeed: {job}")
    if mode == "smoke" and needs.get("tests", {}).get("result") != "skipped":
        raise ValueError("smoke must execute in one macOS job")
    if not isinstance(manifest, dict) or manifest.get("sha") != sha or manifest.get("mode") != mode:
        raise ValueError("manifest head or mode mismatch")
    if manifest.get("ui_scope", "all") != scope:
        raise ValueError("unexpected UI coverage for this event")
    unit = unique_tests(manifest.get("unit"), "BeidTests")
    ui = unique_tests(manifest.get("ui"), "BeidUITests")
    unit_skips = validate_unit_skips(manifest.get("unit_skips"), unit)
    skips = manifest.get("iphone_skips", [])
    if not isinstance(skips, list) or len(set(skips)) != len(skips) or not set(skips) <= set(ui):
        raise ValueError("invalid explicit iPhone skip list")
    if mode == "smoke":
        unit = smoke_unit_tests(unit)
        unit_skips = [test for test in unit_skips if test in unit]
        lanes = {"build": unit + manifest["smoke"]}
    else:
        ui, lanes = full_lanes(manifest, scope, ui)
    if evidence.keys() != lanes.keys():
        raise ValueError(f"missing or extra lane artifacts: expected={sorted(lanes)}, actual={sorted(evidence)}")
    all_cases = []
    recoveries = recoveries or {}
    if recoveries and (scope != "release-gate" or not recoveries.keys() <= lanes.keys()
                       or not release_gate_recovery_allowed(event, merge_group_base_ref, attempt)):
        raise ValueError("unexpected retry outside the first attempt for the release UI selection")
    if event == "merge_group" and len(recoveries) > 1:
        raise ValueError("merge group has evidence of more than one retry")
    if event == "merge_group" and recoveries:
        raise ValueError("unexpected merge group in-job retry")
    for lane, expected in lanes.items():
        if lane in recoveries:
            from scripts.ios_recovery import verified_folder
            all_cases.extend(verified_folder(recoveries[lane], expected, skips + unit_skips,
                                             run_id=run_id, sha=sha))
        else:
            all_cases.extend(validate_lane(expected, evidence[lane], skips + unit_skips))
    executed = [identifier for identifier, result, _ in all_cases if result == "Passed"]
    if mode == "full" and set(executed) - set(unit) != set(ui) - set(skips):
        raise ValueError("executed iPhone UI union mismatch")
    coverage = f" (release gate, {len(ui)} UI tests)" if scope == "release-gate" else ""
    recovered_lanes = [group_recovered_lane] if group_recovered_lane else sorted(recoveries)
    if recovered_lanes:
        coverage += f" (first failures retained, recovered lanes: {', '.join(recovered_lanes)})"
    return (f"{mode}{coverage}: all {len(all_cases)} cases accounted for; "
            f"BeidTests: {len(unit) - len(unit_skips)} passed, {len(unit_skips)} skipped.")


def compute_mode(event_name: str, payload: object) -> str:
    """Only a well-formed, unlabeled PR payload can reduce UI coverage."""
    if event_name != "pull_request" or not isinstance(payload, dict):
        return "full"
    pr = payload.get("pull_request")
    labels = pr.get("labels") if isinstance(pr, dict) else None
    if not isinstance(labels, list) or any(
        not isinstance(label, dict) or not isinstance(label.get("name"), str)
        for label in labels
    ):
        return "full"
    return "full" if any(label["name"] == "ci:full-ui" for label in labels) else "smoke"


def parse_smoke_list(text: str) -> list[str]:
    tests = []
    for number, line in enumerate(text.splitlines(), 1):
        identifier = line.partition("#")[0].strip()
        if not identifier:
            continue
        if not IDENTIFIER.fullmatch(identifier):
            raise ValueError(f"invalid smoke identifier on line {number}: {identifier!r}")
        if identifier in tests:
            raise ValueError(f"duplicate smoke identifier on line {number}: {identifier}")
        tests.append(identifier)
    if not tests:
        raise ValueError("smoke list is empty")
    return tests


def selection_arguments(mode: str, tests: list[str]) -> list[str]:
    if mode not in {"smoke", "full"}:
        raise ValueError(f"invalid test mode: {mode!r}")
    parse_smoke_list("\n".join(tests))
    if mode == "full":
        return []
    return [
        "-only-testing:BeidTests",
        *(f"-skip-testing:BeidTests/{suite}" for suite in SMOKE_DEFERRED_UNIT_SUITES),
        *(f"-only-testing:{test}" for test in tests),
    ]


def source_tests(source_root: Path, bundle="BeidUITests") -> list[str]:
    """Bind each method to its Swift class, ignoring comments and string literals."""
    available = set()
    tokens = re.compile(r'//[^\n]*|/\*.*?\*/|""".*?"""|"(?:\\.|[^"\\])*"', re.S)
    for path in ([source_root] if source_root.is_file() else source_root.rglob("*.swift")):
        text = tokens.sub("", path.read_text(encoding="utf-8"))
        for match in re.finditer(r"\b(?:class|extension)\s+(\w+)[^{]*\{", text):
            start = match.end()
            depth, end = 1, start
            while depth and end < len(text):
                depth += (text[end] == "{") - (text[end] == "}")
                end += 1
            for method in re.findall(r"\bfunc\s+(test\w+)\s*\(", text[start:end - 1]):
                available.add(f"{bundle}/{match[1]}/{method}")
    return sorted(available)


def validate_sources(tests: list[str], source_root: Path) -> None:
    available = set(source_tests(source_root))
    missing = set(tests) - available
    if missing:
        raise ValueError(f"smoke methods missing from UI sources: {sorted(missing)}")


def case_duration(node: dict) -> float:
    if "durationInSeconds" in node:
        value = node["durationInSeconds"]
        if isinstance(value, bool) or not isinstance(value, (int, float)):
            raise ValueError("xcresult case durationInSeconds must be numeric")
        if not math.isfinite(value) or value < 0:
            raise ValueError("xcresult case duration must be finite and nonnegative")
        return float(value)
    # Xcode's human-readable field also occurs on older result bundles.
    value = node.get("duration", "")
    if not isinstance(value, str) or not re.fullmatch(
        r"\s*(?:\d+(?:\.\d+)?\s*[dhms]\s*)+", value
    ):
        raise ValueError("xcresult case duration is missing or unrecognized")
    scale = {"d": 86400, "h": 3600, "m": 60, "s": 1}
    seconds = sum(float(amount) * scale[unit]
                  for amount, unit in re.findall(r"(\d+(?:\.\d+)?)\s*([dhms])", value))
    if not math.isfinite(seconds):
        raise ValueError("xcresult case duration must be finite")
    return seconds


def validate_results(mode: str, tests: list[str], payload: object):
    selection_arguments(mode, tests)
    counts = parse_xcresult_tests(payload)
    for bundle in ("BeidTests", "BeidUITests"):
        if bundle not in counts.bundles or counts.bundles[bundle].total <= 0:
            raise ValueError(f"xcresult contains no {bundle} cases")
    durations = {"BeidTests": 0.0, "BeidUITests": 0.0}
    ui = {}

    def walk(node, bundle=None, suite=None):
        if isinstance(node, list):
            for child in node:
                walk(child, bundle, suite)
            return
        if not isinstance(node, dict):
            return
        kind = str(node.get("nodeType", node.get("type", ""))).lower()
        if "bundle" in kind:
            bundle, suite = node.get("name"), None
        if kind == "test suite":
            suite = str(node.get("name", "")).removeprefix("BeidUITests.")
        if kind == "test case" and bundle in durations:
            durations[bundle] += case_duration(node)
            if bundle == "BeidUITests":
                identifier = node.get("nodeIdentifier") or f"{suite}/{node.get('name', '')}"
                identifier = str(identifier).removesuffix("()")
                if not identifier.startswith("BeidUITests/"):
                    identifier = f"BeidUITests/{identifier}"
                if not IDENTIFIER.fullmatch(identifier):
                    raise ValueError(f"unrecognized UI case identifier: {identifier!r}")
                if identifier in ui:
                    raise ValueError(f"duplicate xcresult UI case: {identifier}")
                ui[identifier] = node.get("result", node.get("testStatus"))
        for key in ("children", "testNodes", "subtests"):
            if key in node:
                walk(node[key], bundle, suite)

    walk(payload)
    missing = set(tests) - ui.keys()
    extra = ui.keys() - set(tests) if mode == "smoke" else set()
    if missing or extra:
        raise ValueError(f"UI execution mismatch: missing={sorted(missing)}, extra={sorted(extra)}")
    nonpassing = {test: ui[test] for test in tests if ui[test] != "Passed"}
    if nonpassing:
        raise ValueError(f"listed UI tests did not pass (skips fail): {nonpassing}")
    return counts, durations


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)
    mode = sub.add_parser("mode")
    mode.add_argument("--event-name", required=True)
    mode.add_argument("--event-path", type=Path, required=True)
    shards = sub.add_parser("shards", help="enumerate and balance the complete UI suite")
    shards.add_argument("--enumeration", type=Path, required=True)
    shards.add_argument("--output", type=Path, required=True)
    shards.add_argument("--count", type=int, required=True)
    shards.add_argument("--mode", choices=("full", "smoke"), required=True)
    shards.add_argument("--sha", required=True)
    shards.add_argument("--durations", type=Path, default=DEFAULT_DURATIONS)
    for command in ("lane-arguments", "verify-lane"):
        child = sub.add_parser(command)
        child.add_argument("--manifest", type=Path, required=True)
        child.add_argument("--lane", required=True)
        if command == "verify-lane":
            child.add_argument("--tests-json", type=Path, required=True)
            child.add_argument("--summary-json", type=Path, required=True)
            child.add_argument("--summary", type=Path, required=True)
    aggregate = sub.add_parser("aggregate")
    aggregate.add_argument("--event-name", required=True)
    aggregate.add_argument("--needs-json", type=Path, required=True)
    aggregate.add_argument("--evidence-root", type=Path, required=True)
    aggregate.add_argument("--attempt", type=int, required=True)
    aggregate.add_argument("--merge-group-base-ref")
    aggregate.add_argument("--group-evidence-root", type=Path)
    aggregate.add_argument("--sha", required=True)
    aggregate.add_argument("--summary", type=Path, required=True)
    for child in (shards, aggregate):
        child.add_argument("--full-ui-set", choices=("all", "release-gate"))
    for command in ("arguments", "verify"):
        child = sub.add_parser(command)
        child.add_argument("--mode", required=True)
        child.add_argument("--list", type=Path, default=DEFAULT_LIST)
        if command == "verify":
            child.add_argument("--tests-json", type=Path, required=True)
            child.add_argument("--summary", type=Path, required=True)
    args = parser.parse_args()
    try:
        if args.command == "mode":
            # A corrupt/missing event is never evidence for reducing coverage.
            try:
                payload = json.loads(args.event_path.read_text(encoding="utf-8"))
            except (OSError, ValueError):
                payload = None
            print(f"mode={compute_mode(args.event_name, payload)}")
            return 0
        if args.command == "shards":
            enumerated = parse_enumeration(json.loads(args.enumeration.read_text()))
            if set(enumerated["BeidUITests"]) != set(source_tests(Path("ios/BeidUITests"))):
                raise ValueError("runtime UI enumeration differs from Swift source inventory")
            skips = parse_smoke_list(IPHONE_SKIPS.read_text())
            if not set(skips) <= set(enumerated["BeidUITests"]):
                raise ValueError("stale iPhone skip list")
            unit_skips = unique_tests([
                identifier for line in UNIT_SKIPS.read_text().splitlines()
                if (identifier := line.partition("#")[0].strip())
            ], "BeidTests")
            validate_unit_skips(unit_skips, enumerated["BeidTests"])
            if args.mode == "smoke":
                unit_suites = {test.split("/")[1] for test in enumerated["BeidTests"]}
                missing = set(SMOKE_DEFERRED_UNIT_SUITES) - unit_suites
                if missing:
                    raise ValueError(f"stale smoke unit suite exclusions: {sorted(missing)}")
            smoke = parse_smoke_list(DEFAULT_LIST.read_text())
            validate_sources(smoke, Path("ios/BeidUITests"))
            duration_data = json.loads(args.durations.read_text())
            scope = (args.full_ui_set or "all") if args.mode == "full" else "all"
            selected = selected_full_ui(enumerated["BeidUITests"], scope)
            manifest = {"sha": args.sha, "mode": args.mode, "ui_scope": scope,
                        "unit": enumerated["BeidTests"], "ui": enumerated["BeidUITests"],
                        "iphone_skips": skips, "unit_skips": unit_skips, "smoke": smoke,
                        "shards": shard_tests(selected, duration_data["seconds"], args.count)}
            args.output.write_text(json.dumps(manifest, indent=2) + "\n")
            return 0
        if args.command in ("lane-arguments", "verify-lane"):
            manifest = json.loads(args.manifest.read_text())
            if args.lane == "build" and manifest["mode"] == "smoke":
                selected = smoke_unit_tests(manifest["unit"]) + manifest["smoke"]
                arguments = selection_arguments("smoke", manifest["smoke"])
            elif args.lane == "unit" and manifest["mode"] == "full":
                selected, arguments = manifest["unit"], ["-only-testing:BeidTests"]
            elif manifest["mode"] == "full":
                ui_lanes = ui_shard_lanes(manifest.get("shards"))
                if args.lane not in ui_lanes:
                    raise ValueError(f"invalid lane: {args.lane}")
                selected = ui_lanes[args.lane]
                arguments = [f"-only-testing:{test}" for test in selected]
            else:
                raise ValueError(f"invalid lane: {args.lane}")
            if args.command == "lane-arguments":
                print("\n".join(arguments))
                return 0
            payload = json.loads(args.tests_json.read_text())
            unit_skips = validate_unit_skips(manifest.get("unit_skips"), manifest["unit"])
            cases = validate_lane(selected, payload, manifest["iphone_skips"] + unit_skips)
            summary = json.loads(args.summary_json.read_text())
            warnings = validate_xcresult_summary(summary, parse_xcresult_tests(payload))
            if warnings or summary.get("result") != "Passed":
                raise ValueError(f"invalid or failing result summary: {warnings}")
            with args.summary.open("a", encoding="utf-8") as output:
                output.write(f"\n### {args.lane} execution evidence\n\n")
                output.write("Durations sum Test Case nodes, excluding suite totals; not wall time.\n\n")
                for bundle in ("BeidTests", "BeidUITests"):
                    items = [item for item in cases if item[0].startswith(bundle + "/")]
                    if items:
                        output.write(f"{bundle}: {len(items)} cases; {sum(item[2] for item in items):.3f} s.\n\n")
            return 0
        if args.command == "aggregate":
            needs = json.loads(args.needs_json.read_text())
            latest = latest_evidence(args.evidence_root, args.attempt)
            build = needs.get("build", {})
            build_attempt = 0
            if build.get("result") == "success":
                build_attempt = int(build.get("outputs", {}).get("evidence_attempt", "0"))
                if not 1 <= build_attempt <= args.attempt:
                    raise ValueError("missing or invalid build attempt")
                if "build" not in latest or latest["build"][0] != build_attempt:
                    raise ValueError(f"missing evidence for build attempt {build_attempt}")
                if build_attempt != args.attempt:
                    raise ValueError(f"build evidence is from attempt {build_attempt}, not attempt {args.attempt}; "
                                     "select Re-run all jobs")

            # Select folders before reading results so missing or failed evidence
            # from the latest attempt cannot be replaced by an older success.
            # One verdict uses one attempt: lanes retained from an earlier
            # attempt are never combined with lanes executed in this one.
            evidence, manifest, recoveries = {}, None, {}
            group_gate = (args.event_name == "merge_group" and args.full_ui_set == "release-gate"
                          and release_gate_recovery_allowed(args.event_name, args.merge_group_base_ref, args.attempt))
            for lane, (attempt, folder) in latest.items():
                if attempt != args.attempt:
                    raise ValueError(f"evidence for {lane} is from attempt {attempt}, not attempt {args.attempt}; "
                                     "select Re-run all jobs")
                if lane == "build":
                    manifest = read_build_manifest(folder, verify_compiled=args.full_ui_set is not None)
                if group_gate:
                    continue
                if (folder / "test-recovery.json").exists():
                    # Recovery exists only within the first attempt of a run.
                    if args.attempt != 1 or not (folder / "test-first-failures.json").is_file():
                        raise ValueError("missing first failure or recovery on a later attempt")
                    recoveries[lane] = folder
                    evidence[lane] = None
                elif (folder / "test-first-failures.json").exists():
                    raise ValueError("first failure has no validated recovery")
                if (folder / "test-tree.json").exists():
                    evidence[lane] = json.loads((folder / "test-tree.json").read_text())
            group_recovered_lane = None
            if group_gate:
                from scripts.ios_merge_group_recovery import verify_group
                evidence, group_recovered_lane = verify_group(
                    {lane: folder for lane, (_, folder) in latest.items() if lane != "build"},
                    args.group_evidence_root, manifest, needs, run_id=os.environ.get("GITHUB_RUN_ID"),
                    sha=args.sha, attempt=args.attempt)
            elif args.group_evidence_root is not None:
                raise ValueError("unexpected dedicated recovery evidence outside the first release merge-group attempt")
            message = validate_aggregate(args.event_name, needs, manifest, evidence, args.sha,
                                         ref=os.environ.get("GITHUB_REF"), full_ui_set=args.full_ui_set or "all",
                                         recoveries=recoveries, attempt=args.attempt,
                                         run_id=os.environ.get("GITHUB_RUN_ID"),
                                         merge_group_base_ref=args.merge_group_base_ref,
                                         group_recovered_lane=group_recovered_lane)
            print(message)
            with args.summary.open("a", encoding="utf-8") as output:
                output.write(f"\n### iOS simulator aggregate\n\n{message}\n")
                previous = needs["plan"]["outputs"].get("previous")
                if args.event_name == "push" and previous:
                    source = json.loads(previous)
                    run_url = (f"{os.environ['GITHUB_SERVER_URL']}/{os.environ['GITHUB_REPOSITORY']}"
                               f"/actions/runs/{source['run_id']}/attempts/{source['attempt']}")
                    output.write(f"\n[Full merge-queue execution]({run_url})\n")
            return 0
        tests = parse_smoke_list(args.list.read_text(encoding="utf-8"))
        if args.command == "arguments":
            for argument in selection_arguments(args.mode, tests):
                print(argument)
            return 0
        with args.summary.open("a", encoding="utf-8") as output:
            output.write(f"\n### UI execution evidence\n\nMode: **{args.mode}**; listed UI cases: {len(tests)}.\n\n")
            try:
                counts, durations = validate_results(args.mode, tests, json.loads(
                    args.tests_json.read_text(encoding="utf-8")))
            except (OSError, ValueError) as error:
                output.write("UI execution or duration verification failed; this is not passing evidence.\n")
                raise ValueError(str(error)) from error
            output.write("Durations: sum of xcresult Test Case nodes, excluding suite totals; not wall time.\n\n")
            output.write("| Bundle | Cases | Passed | Failed | Skipped | Duration (s) |\n")
            output.write("| --- | ---: | ---: | ---: | ---: | ---: |\n")
            for bundle, seconds in durations.items():
                count = counts.bundles[bundle]
                line = f"| {bundle} | {count.total} | {count.passed} | {count.failed} | {count.skipped} | {seconds:.3f} |\n"
                output.write(line)
                print(line.strip())
        return 0
    except (OSError, ValueError, KeyError, IndexError, TypeError) as error:
        if args.command == "aggregate" and str(error).startswith("Prior iOS check did not pass."):
            with args.summary.open("a", encoding="utf-8") as output:
                output.write(f"\n{error}\n")
        print(f"iOS UI evidence failed: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
