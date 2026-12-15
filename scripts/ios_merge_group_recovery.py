"""Decide and verify the one allowed recovery for a release merge group."""

from __future__ import annotations

import argparse
from collections import Counter
from hashlib import sha256
import json
import os
from pathlib import Path
import sys
import uuid

from scripts.ios_first_failure import classify_boot, summarize
from scripts.ios_recovery import checked_pass, collect_retry, original_plan, read_json, test_command
from scripts.ios_ui_smoke import (full_lanes, latest_evidence, read_build_manifest, release_gate_recovery_allowed,
                                  unique_tests, validate_unit_skips)

INVALID_EVIDENCE = (OSError, ValueError, KeyError, TypeError, AttributeError)


def run_identity(run_id, sha, attempt):
    return {"run_id": run_id, "sha": sha, "run_attempt": attempt}


def device_id(value):
    if not isinstance(value, str):
        raise ValueError("missing simulator identifier")
    return uuid.UUID(value)


def evidence_digests(folder, files):
    return {name: sha256((folder / name).read_bytes()).hexdigest() for name in files}


def release_inventory(manifest, sha):
    if (not isinstance(manifest, dict) or manifest.get("sha") != sha
            or manifest.get("mode") != "full" or manifest.get("ui_scope") != "release-gate"):
        raise ValueError("missing exact-head release gate manifest")
    unit = unique_tests(manifest["unit"], "BeidTests")
    ui = unique_tests(manifest["ui"], "BeidUITests")
    ui_skips = manifest["iphone_skips"]
    if not isinstance(ui_skips, list) or (ui_skips and not set(unique_tests(ui_skips, "BeidUITests")) <= set(ui)):
        raise ValueError("invalid explicit iPhone skip list")
    _, lanes = full_lanes(manifest, "release-gate", ui)
    return lanes, validate_unit_skips(manifest["unit_skips"], unit) + ui_skips


def inspect_original(folder, lane, selection, skips, manifest, identity):
    record = read_json(folder / "test-original.json")
    if (record.get("schema") != 1 or any(record.get(k) != v for k, v in {**identity, "lane": lane}.items())
            or type(record.get("run_attempt")) is not int):
        raise ValueError("original is from another run, SHA, attempt or lane")
    device_id(record["original_device"])
    if record["cleanup"] != "success" or record["job_status"] != "success":
        raise ValueError("original simulator cleanup or an earlier job step did not succeed")
    if read_json(folder / "manifest.json") != manifest:
        raise ValueError("original manifest differs from the verified build manifest")
    if any(folder.glob("test-retry-*")) or (folder / "test-recovery.json").exists():
        raise ValueError("unexpected merge group in-job retry")
    log = (folder / "test-boot.log").read_text(errors="replace")
    boot_class, signature = classify_boot(log)
    observed = tuple(record[key] for key in (
        "boot", "boot_failed", "tests", "test_exit", "collection", "classification", "failure_upload"))
    passed = ("success", "", "success", "0", "success", "skipped", "skipped")
    failed_boot = ("success", "yes", "skipped", "", "skipped", "success", "success")
    failed_tests = ("success", "", "success", "65", "success", "success", "success")
    files = ["manifest.json", "test-original.json", "test-boot.log"]
    if observed == failed_boot:
        if any((folder / name).exists() for name in ("test-tree.json", "test-summary.json")):
            raise ValueError("boot failure contains contradictory XCTest results")
        origin = "boot"
        diagnostic = [{"class": boot_class, "signature": signature, "test": None}]
    elif observed in (passed, failed_tests):
        if boot_class == "A":
            raise ValueError("test execution contradicts the original boot log")
        files += ["test-tree.json", "test-summary.json"]
        summary = read_json(folder / "test-summary.json")
        if observed == passed:
            if (folder / "test-first-failures.json").exists():
                raise ValueError("passing original also contains failure classification")
            checked_pass(selection, skips, read_json(folder / "test-tree.json"), summary)
            return {"outcome": "passed", "original_device": record["original_device"],
                    "evidence_sha256": evidence_digests(folder, files)}
        origin = "tests"
        if summary.get("result") != "Failed":
            raise ValueError("failed test step has a non-failed XCTest summary")
        diagnostic = summarize(summary)
    else:
        raise ValueError("incomplete or contradictory original step outcomes")

    files.append("test-first-failures.json")
    if read_json(folder / files[-1]) != {"schema": 1, "first_failures": diagnostic}:
        raise ValueError("first failure classification differs from the original evidence")
    try:
        plan = original_plan(folder, selection, skips, origin)
    except ValueError:
        plan = None
    return {"outcome": "failed", "lane": lane, "original_device": record["original_device"],
            "origin": origin, "plan": plan,
            "evidence_sha256": evidence_digests(folder, files)}


def decide(originals, artifact_names, manifest, needs, *, run_id, sha, attempt):
    identity = run_identity(run_id, sha, attempt)
    record = {"schema": 1, **identity, "originals": {}, "grant": None, "disposition": "invalid-originals"}
    plan = needs.get("plan", {})
    build = needs.get("build", {})
    problems = []
    if (attempt != 1 or not run_id or plan.get("result") != "success"
            or any(plan.get("outputs", {}).get(key) != value for key, value in
                   {"run": "true", "mode": "full", "full_ui_set": "release-gate"}.items())
            or plan["outputs"].get("previous")
            or build.get("result") != "success" or build.get("outputs", {}).get("tested_sha") != sha
            or build["outputs"].get("evidence_attempt") != str(attempt)):
        problems.append("missing successful exact-head build or first-attempt release plan")
    if needs.get("tests", {}).get("result") != "success":
        # Only the explicitly recorded boot/65 outcomes can be adjudicated.
        # Any failed matrix job still has an unexcused execution or job failure.
        problems.append("original matrix did not succeed")
    try:
        lanes, skips = release_inventory(manifest, sha)
    except INVALID_EVIDENCE as error:
        return {**record, "problems": [*problems, str(error)]}

    prefix = f"ios-evidence-{attempt}-"
    expected_names = Counter(prefix + lane for lane in ("build", *lanes))
    actual_names = Counter(name for name in artifact_names if name.startswith(prefix))
    if expected_names != actual_names or originals.keys() != lanes.keys():
        problems.append("missing, duplicate or unexpected original artifacts")
    failure_names = Counter(name for name in artifact_names if name.startswith(f"ios-original-{attempt}-"))
    for lane, selection in lanes.items():
        try:
            original = inspect_original(originals[lane], lane, selection, skips, manifest, identity)
        except INVALID_EVIDENCE as error:
            record["originals"][lane] = {"outcome": "invalid", "reason": str(error)}
            problems.append(f"{lane}: {error}")
        else:
            record["originals"][lane] = original
            name = f"ios-original-{attempt}-{lane}"
            if original["outcome"] == "failed" and failure_names[name] != 1:
                problems.append(f"{lane}: expected exactly one {name} artifact")
    if problems:
        return {**record, "problems": problems}
    failed = [item for item in record["originals"].values() if item["outcome"] == "failed"]
    if not failed:
        return {**record, "disposition": "all-passed"}
    if len(failed) > 1:
        return {**record, "disposition": "multiple-failed"}
    original, = failed
    if original["plan"] is None:
        return {**record, "disposition": "nonrecoverable"}
    return {**record, "disposition": "one-grant", "grant": {**identity, **original}}


def verified_receipt(folder, grant, skips):
    receipt = read_json(folder / "test-recovery.json")
    if receipt.get("grant") != grant:
        raise ValueError("recovery receipt differs from the validated grant")
    if (type(receipt.get("test_exit")) is not int or receipt["test_exit"] != 0
            or device_id(receipt["retry_device"]) == device_id(grant["original_device"])):
        raise ValueError("recovery receipt requires successful execution on a fresh simulator")
    if read_json(folder / "test-recovery-device.json") != {"grant": grant, "retry_device": receipt["retry_device"]}:
        raise ValueError("recovery receipt disagrees with the simulator creation evidence")
    payload = read_json(folder / "test-retry-tree.json")
    checked_pass(grant["plan"]["selection"], skips, payload, read_json(folder / "test-retry-summary.json"))
    return payload


def verify_group(originals, group_root, manifest, needs, *, run_id, sha, attempt):
    inline = sum((folder / "test-recovery.json").exists() for folder in originals.values())
    if inline:
        raise ValueError("merge group has evidence of more than one retry" if inline > 1
                         else "unexpected merge group in-job retry")
    if group_root is None:
        raise ValueError("missing first-attempt release group evidence root")
    names = (group_root / "artifact-names.txt").read_text().splitlines()
    expected = decide(originals, names, manifest, needs, run_id=run_id, sha=sha, attempt=attempt)
    disposition = expected["disposition"]
    failed = [lane for lane, item in expected["originals"].items() if item["outcome"] != "passed"]
    if disposition not in ("all-passed", "one-grant"):
        context = ", ".join(failed) or "group prerequisites"
        raise ValueError(f"{disposition}: unexcused original evidence for {context}")

    failed_context = f"; unexcused original: {', '.join(failed)}" if failed else ""
    grant = expected["grant"]
    lane = grant["lane"] if grant else ""
    decision_job = needs.get("group-decision", {})
    outputs = decision_job.get("outputs", {})
    decision_prefix = "ios-group-decision-"
    decision_name = f"{decision_prefix}{run_id}-{attempt}-{sha}"
    decision_path = group_root / decision_name / "decision.json"
    decisions = [name for name in names if name.startswith(decision_prefix)]
    if (decision_job.get("result") != "success" or outputs.get("disposition") != disposition
            or outputs.get("lane", "") != lane or decisions != [decision_name]
            or not decision_path.is_file() or read_json(decision_path) != expected):
        raise ValueError(f"missing, failed or inconsistent recovery decision{failed_context}")

    prefix = "ios-group-recovery-"
    receipts = [name for name in names if name.startswith(prefix)]
    folders = {path.name for path in group_root.iterdir() if path.is_dir() and path.name.startswith(prefix)}
    recovery_result = needs.get("group-recovery", {}).get("result")
    if len(receipts) > 1 or len(folders) > 1:
        raise ValueError("merge group has more than one recovery receipt")
    if grant:
        if recovery_result != "success":
            raise ValueError("granted recovery job did not succeed")
        retry_name = f"{prefix}{run_id}-{attempt}-{sha}-{lane}"
        if receipts != [retry_name] or folders != {retry_name}:
            raise ValueError("missing or unexpected recovery receipt for the granted lane")
        _, skips = release_inventory(manifest, sha)
        recovered = verified_receipt(group_root / retry_name, grant, skips)
    elif receipts or folders or recovery_result != "skipped":
        raise ValueError("unexpected recovery or receipt without a grant")
    evidence = {key: read_json(folder / "test-tree.json") for key, folder in originals.items() if key != lane}
    if grant:
        evidence[lane] = recovered
    return evidence, lane


def write_json(path, payload):
    path.write_text(json.dumps(payload, indent=2, sort_keys=True) + "\n")


def run_step(action, env):
    run_id, sha, attempt = env["GITHUB_RUN_ID"], env["EXPECTED_SHA"], int(env["GITHUB_RUN_ATTEMPT"])
    if (env["GITHUB_EVENT_NAME"] != "merge_group"
            or not release_gate_recovery_allowed("merge_group", env["MERGE_GROUP_BASE_REF"], attempt)):
        raise ValueError("recovery stages require the first release merge-group attempt")
    identity = run_identity(run_id, sha, attempt)
    if action == "decide":
        root = Path(env["GROUP_EVIDENCE_ROOT"])
        needs = json.loads(env["NEEDS_JSON"])
        try:
            latest = latest_evidence(Path(env["ORIGINALS_ROOT"]), attempt)
            if any(number != attempt for number, _ in latest.values()):
                raise ValueError("original evidence is from another attempt")
            manifest = read_build_manifest(latest["build"][1], verify_compiled=True)
            originals = {lane: folder for lane, (_, folder) in latest.items() if lane != "build"}
            names = (root / "artifact-names.txt").read_text().splitlines()
            decision = decide(originals, names, manifest, needs, run_id=run_id, sha=sha, attempt=attempt)
        except INVALID_EVIDENCE as error:
            decision = {"schema": 1, **identity, "grant": None, "disposition": "invalid-originals",
                        "originals": {}, "problems": [str(error)]}
        write_json(root / "decision.json", decision)
        with open(env["GITHUB_OUTPUT"], "a") as output:
            print(f"disposition={decision['disposition']}", file=output)
            print(f"lane={decision['grant']['lane'] if decision['grant'] else ''}", file=output)
        with open(env["GITHUB_STEP_SUMMARY"], "a") as output:
            print(f"### Release merge-group recovery decision\n\n{decision['disposition']}", file=output)
            for lane, original in decision["originals"].items():
                eligibility = " (Class A eligible)" if original.get("plan") else ""
                print(f"- {lane}: {original['outcome']}{eligibility}", file=output)
            if decision["grant"]:
                print(f"\nGranted lane: {decision['grant']['lane']}", file=output)
        return

    output = Path(env["CI_OUTPUT_ROOT"])
    lane = env["TEST_LANE"]
    if action == "record-original":
        stages = ("boot", "boot_failed", "tests", "test_exit", "collection", "classification", "failure_upload",
                  "cleanup", "job_status")
        write_json(output / "test-original.json", {"schema": 1, **identity, "lane": lane,
                   "original_device": env["SIMULATOR_UDID"], **{key: env[key.upper()] for key in stages}})
        return
    if action == "prepare":
        original = Path(env["ORIGINAL_ROOT"])
        manifest = read_json(output / "DerivedData" / "manifest.json")
        lanes, skips = release_inventory(manifest, sha)
        observed = inspect_original(original, lane, lanes[lane], skips, manifest, identity)
        decision = read_json(Path(env["DECISION_ROOT"]) / "decision.json")
        grant = {**identity, **observed}
        if (decision.get("schema") != 1 or decision["disposition"] != "one-grant"
                or any(decision.get(key) != value for key, value in identity.items())
                or decision["grant"] != grant or not observed.get("plan") or decision["originals"][lane] != observed):
            raise ValueError("grant differs from the verified original evidence")
        write_json(output / "grant.json", grant)
        return

    grant = read_json(output / "grant.json")
    if action == "create-device":
        from scripts.ci_simulator import create_simulator

        second = create_simulator(f"ci-beid-{run_id}-{attempt}-{lane}-recovery", "iOS 27.0")
        if device_id(second) == device_id(grant["original_device"]):
            raise ValueError("fresh simulator has the original identifier")
        with open(env["GITHUB_OUTPUT"], "a") as handle:
            print(f"udid={second}", file=handle)
        write_json(output / "test-recovery-device.json", {"grant": grant, "retry_device": second})
        return

    device = env["SIMULATOR_UDID"]
    bundle = output / "Retry.xcresult"
    if action == "test":
        command = test_command(output, bundle, grant["plan"]["selection"], env["XCTESTRUN"], device)
        os.execvp(command[0], command)

    collect_retry(output, bundle)
    if env["TEST_OUTCOME"] != "success":
        raise ValueError("recovery test step did not succeed")
    manifest = read_json(output / "DerivedData" / "manifest.json")
    _, skips = release_inventory(manifest, sha)
    checked_pass(grant["plan"]["selection"], skips, read_json(output / "test-retry-tree.json"),
                 read_json(output / "test-retry-summary.json"))
    write_json(output / "test-recovery.json", {"grant": grant, "retry_device": device, "test_exit": 0})


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("record-original", "decide", "prepare", "create-device", "test", "collect"))
    try:
        run_step(parser.parse_args().action, os.environ)
    except INVALID_EVIDENCE as error:
        print(f"Release merge-group recovery evidence failed: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
