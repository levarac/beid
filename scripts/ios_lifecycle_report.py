"""Report app lifecycle failures in saved full iOS UI shard evidence."""

from collections import Counter
from datetime import datetime
import hashlib
import json
import math
from pathlib import Path, PurePosixPath
import plistlib
import re
import tarfile
import zipfile
import zlib
from xml.parsers.expat import ExpatError

from scripts.ios_first_failure import classify as classify_failure
from scripts.ios_recovery import checked_summary
from scripts.ios_ui_smoke import result_case_nodes, ui_shard_lanes, unique_tests


TEST_STEP = "Execute full-mode test lane"
VERIFY_STEP = "Collect shard structured results"
ARCHIVE_STEPS = {"Archive failed UI test result", "Upload failed UI test result"}
FAILURE_REPORT_STEPS = {"Report original test failures", "Publish original failure evidence"}
RETRY_COORDINATION_STEPS = {"Validate merge group retry eligibility", "Reserve the merge group retry"}
RETRY_STEPS = {"Execute one isolated retry", "Delete retry simulator"}
REQUIRED_STEPS = {
    "Validate and restore test products", "Create shard-owned simulator", "Boot shard-owned simulator",
    "Upload shard test evidence", "Delete shard-owned simulator",
}
LIFECYCLE_SIGNATURES = {"terminate", "launch-timeout", "launch-no-pid"}


def require(condition, message):
    if not condition:
        raise ValueError(message)


def inspect_job(job, log, report):
    require(all(type(job[key]) is int and job[key] > 0 for key in ("id", "run_id", "run_attempt"))
            and re.fullmatch(r"[0-9a-f]{40}", job["head_sha"]), "missing job identity")
    shard = re.fullmatch(r"iOS full tests \((ui-[1-5])\)", job["name"])
    require(shard and job["status"] == "completed" and job["conclusion"] in {"success", "failure"},
            "not a completed full UI shard")
    require(job["runner_group_name"] == "GitHub Actions" and job["labels"] == ["xcode-27"]
            and job["runner_name"], "runner identity unavailable")

    failed = job["conclusion"] == "failure"
    steps = {step["name"]: step for step in job["steps"]}
    require(len(steps) == len(job["steps"]), "duplicate job step")
    failure_evidence_outcome = ("success",) if failed else ("skipped",)
    expected = dict.fromkeys(REQUIRED_STEPS, ("success",))
    expected.update(dict.fromkeys((TEST_STEP, VERIFY_STEP), (job["conclusion"],)))
    expected.update(dict.fromkeys(ARCHIVE_STEPS | (steps.keys() & FAILURE_REPORT_STEPS), failure_evidence_outcome))
    expected.update(dict.fromkeys(steps.keys() & RETRY_COORDINATION_STEPS, ("success", "skipped")))
    expected.update(dict.fromkeys(steps.keys() & RETRY_STEPS, ("skipped",)))
    require(expected.keys() <= steps.keys() and all(
        step["conclusion"] in expected.get(name, ("success",)) for name, step in steps.items()),
        "unexpected step outcomes")

    job_start, job_end = [datetime.fromisoformat(job[key]) for key in ("started_at", "completed_at")]
    start, end = [datetime.fromisoformat(steps[TEST_STEP][key]) for key in ("started_at", "completed_at")]
    require(job_start <= start < end <= job_end, "invalid job or test step times")
    errors = re.findall(r"^(\S+) ##\[error\]([^\n]*)$", log, re.M)
    # The jobs API rounds step times to seconds, while log timestamps retain fractions.
    test_errors = [message for stamp, message in errors
                   if start <= datetime.fromisoformat(stamp).replace(microsecond=0) <= end]
    require(test_errors == (["Process completed with exit code 65."] if failed else []),
            "unexpected or missing XCTest exit evidence")
    require(not re.search(r"##\[error\].*(?:operation was cancel+ed|exceeded the maximum execution time|step was cancel+ed)",
                          log, re.I), "job or step interrupted")
    image = re.findall(r"##\[group\]Runner Image\n\S+ Image: ([\w.-]+)\n\S+ Version: ([\w.-]+)\n", log)
    require(len(image) == 1 and image[0][0] == "xcode-27-arm64", "runner image unavailable or unsupported")
    report.update(run_id=job["run_id"], attempt=job["run_attempt"], job_id=job["id"], head=job["head_sha"],
                  shard=shard[1], runner=job["runner_name"], image=image[0][0], image_version=image[0][1],
                  step_seconds=(end - start).total_seconds(), job_seconds=(job_end - job_start).total_seconds())
    return start.timestamp(), end.timestamp() + 1


def verify_artifact(archive, metadata, job, name, log):
    artifact_id = metadata["id"]
    require(metadata["name"] == name and metadata["workflow_run"]["id"] == job["run_id"]
            and metadata["workflow_run"]["head_sha"] == job["head_sha"]
            and type(artifact_id) is int and artifact_id > 0, "artifact identity mismatch")
    size = archive.seek(0, 2)
    require(size == metadata["size_in_bytes"] > 0, "artifact size mismatch")
    archive.seek(0)
    digest = "sha256:" + hashlib.file_digest(archive, "sha256").hexdigest()
    require(digest == metadata["digest"], "artifact digest mismatch")
    finalized = f"Artifact {name}.zip successfully finalized. Artifact ID {artifact_id}"
    uploaded = f"Artifact {name} has been successfully uploaded! Final size is {size} bytes. Artifact ID is {artifact_id}"
    uploads = re.findall(
        rf"^\S+ SHA256 digest of uploaded artifact zip is ([0-9a-f]{{64}})\n"
        rf"\S+ Finalizing artifact upload\n\S+ {re.escape(finalized)}\n\S+ {re.escape(uploaded)}$",
        log, re.M,
    )
    require(len(uploads) == 1, "artifact upload missing from job log")
    require(f"sha256:{uploads[0]}" == digest, "artifact digest disagrees with job log")
    return {"id": artifact_id, "name": name, "digest": digest}


def zip_member(archive, name, max_bytes):
    member = archive.getinfo(name)
    require(0 < member.file_size <= max_bytes and member.compress_type in {zipfile.ZIP_STORED, zipfile.ZIP_DEFLATED},
            "invalid ZIP member size or compression")
    return member


def verify_result_bundle(data):
    """Check the recorded xcresult root directly in the archive."""
    with zipfile.ZipFile(data) as archive:
        name = "Tests.xcresult.tar.gz"
        require(archive.namelist() == [name], "unexpected xcresult ZIP contents")
        with archive.open(zip_member(archive, name, 250 * 1024**2)) as compressed:
            with tarfile.open(fileobj=compressed, mode="r|gz") as tar:
                root_id = None
                files = set()
                total = 0
                for member in tar:
                    path = PurePosixPath(member.name)
                    total += member.size
                    require(path.parts[:1] == ("Tests.xcresult",) and ".." not in path.parts
                            and (member.isdir() or member.isfile()) and 0 <= total <= 1024**3,
                            "invalid xcresult archive")
                    if path.parts == ("Tests.xcresult", "Info.plist"):
                        require(member.isfile() and member.size <= 65536 and root_id is None,
                                "invalid xcresult metadata")
                        root_id = plistlib.loads(tar.extractfile(member).read())["rootId"]["hash"]
                    elif path.parts[:2] == ("Tests.xcresult", "Data") and len(path.parts) == 3 and member.size:
                        files.add(path.name)
                require(isinstance(root_id, str) and {f"data.{root_id}", f"refs.{root_id}"} <= files,
                        "xcresult root object missing")


def read_structured(data, report):
    with zipfile.ZipFile(data) as archive:
        names = archive.namelist()
        require(len(set(names)) == len(names), "duplicate evidence files")
        manifest, summary, tree = [
            archive.read(zip_member(archive, name, 16 * 1024**2))
            for name in ("manifest.json", "test-summary.json", "test-tree.json")
        ]
    report["manifest_sha256"] = hashlib.sha256(manifest).hexdigest()
    return json.loads(manifest), json.loads(summary), json.loads(tree)


def inspect_results(manifest, summary, tree, report, times, log, ios_version):
    require(manifest["sha"] == report["head"] and manifest["mode"] == "full"
            and manifest.get("ui_scope", "all") == "all", "manifest does not match the head and full UI inventory")
    ui = unique_tests(manifest["ui"], "BeidUITests")
    shards = ui_shard_lanes(manifest["shards"])
    inventory = [case for part in shards.values() for case in unique_tests(part, "BeidUITests")]
    require(sorted(inventory) == ui, "manifest partition incomplete or duplicated")
    selected = shards[report["shard"]]
    skips = manifest["iphone_skips"]
    require(isinstance(skips, list) and len(set(skips)) == len(skips) and set(skips) <= set(ui),
            "invalid skip list")

    config, = summary["devicesAndConfigurations"]
    device = config["device"]
    prefix = f'ci-beid-{report["run_id"]}-{report["attempt"]}-tests-{report["shard"]}-'
    require(device["deviceName"].startswith(prefix) and device["deviceId"] and device["modelName"] == "iPhone 18 Pro"
            and device["osVersion"] == ios_version and device["platform"] == "iOS Simulator"
            and device["architecture"] == manifest["arch"] and tree["devices"] == [device]
            and tree["testPlanConfigurations"] == [config["testPlanConfiguration"]], "simulator identity mismatch")
    require(all(value in log for value in (report["head"], device["deviceId"], device["deviceName"])),
            "job log identity mismatch")
    start, end = summary["startTime"], summary["finishTime"]
    require(all(type(n) in (float, int) and math.isfinite(n) for n in (start, end))
            and times[0] <= start < end <= times[1], "xcresult times outside the test step")
    require(manifest["xcode"] and manifest["sdk"], "missing toolchain")
    report.update(simulator=device, xcode=manifest["xcode"], sdk=manifest["sdk"],
                  xcresult_seconds=round(end - start, 3))

    failed = report["original_verdict"] == "failure"
    verdict = "Failed" if failed else "Passed"
    checked_summary(tree, summary, verdict)
    plan, = tree["testNodes"]
    bundle, = plan["children"]
    require(plan["nodeType"] == "Test Plan" and bundle["nodeType"] == "UI test bundle"
            and bundle["name"] == "BeidUITests" and plan["result"] == bundle["result"] == verdict,
            "unexpected result hierarchy")
    for suite in bundle["children"]:
        require(suite["nodeType"] == "Test Suite" and suite["children"] and all(
            child["nodeType"] == "Test Case" for child in suite["children"]), "unattributed result in test tree")
        require(suite["result"] in {"Passed", "Skipped", "Failed"}
                and (suite["result"] == "Failed") == any(child["result"] == "Failed" for child in suite["children"]),
                "inconsistent suite verdict")
    cases = result_case_nodes(tree)
    require(Counter(case for case, _, _ in cases) == Counter(selected), "missing, extra or duplicate case")
    counts = Counter(status for _, status, _ in cases)
    require(set(counts) <= {"Passed", "Failed", "Skipped"} and (counts["Failed"] > 0) == failed,
            "unexpected case status")
    require({case for case, status, _ in cases if status == "Skipped"} == set(selected).intersection(skips),
            "expected skip mismatch")
    report["counts"] = {status.lower(): counts[status] for status in ("Passed", "Failed", "Skipped")}
    for key, count in (("passedTests", counts["Passed"]), ("failedTests", counts["Failed"]),
                       ("skippedTests", counts["Skipped"]), ("expectedFailures", 0)):
        require(all(type(src[key]) is int and src[key] == count for src in (summary, config)), "result counts disagree")
    require(type(summary["totalTestCount"]) is int and summary["totalTestCount"] == len(cases),
            "total test count mismatch")

    messages = failure_messages(cases, summary["testFailures"])
    report["failed_cases"] = sorted(messages)
    if not failed:
        return
    classifications = {classify_failure(message) for message in messages.values()}
    require(len(classifications) == 1, "mixed XCTest failures")
    category, signature = classifications.pop()
    require(category == "A" and signature in LIFECYCLE_SIGNATURES, "unrecognized XCTest lifecycle failure")
    report["signature"] = signature


def failure_messages(cases, rows):
    messages = {}
    for case, status, node in cases:
        children = node.get("children", [])
        allowed = {"Passed": {"Runtime Warning"}, "Skipped": {"Skip Message", "Runtime Warning"},
                   "Failed": {"Failure Message", "Runtime Warning"}}[status]
        require(isinstance(children, list)
                and all(child["nodeType"] in allowed and not child.get("children") for child in children),
                "unattributed case evidence")
        if status == "Failed":
            message, = [child["name"] for child in children if child["nodeType"] == "Failure Message"]
            require(isinstance(message, str), "invalid failure message")
            messages[case] = message
    require(isinstance(rows, list) and len(rows) == len(messages), "failure count mismatch")
    observed = {}
    for row in rows:
        test = row["testIdentifierString"]
        identifier = row["targetName"] + "/" + test.removesuffix("()")
        require(row["testIdentifierURL"] == "test://com.apple.xcode/Beid/" + identifier
                and row["testName"] == test.split("/")[-1], "failure identifier mismatch")
        require(identifier not in observed, "duplicate failure summary")
        observed[identifier] = row["failureText"]
    require(observed == messages, "summary and tree disagree on failures")
    return messages


def classify(root, ios_version):
    report = {"disposition": "ordinary_failure", "original_verdict": "unknown", "report_only": True}
    try:
        job = json.loads((root / "job.json").read_bytes())
        report["original_verdict"] = job["conclusion"]
        clean = job["conclusion"] == "success"
        if clean:
            report["disposition"] = "unverified"
        log = (root / "job.log").read_text(encoding="utf-8-sig")
        times = inspect_job(job, log, report)
        suffix = f'{report["attempt"]}-{report["shard"]}'
        with (root / "structured.zip").open("rb") as data:
            metadata = json.loads((root / "structured.json").read_bytes())
            report["structured_artifact"] = verify_artifact(data, metadata, job, f"ios-evidence-{suffix}", log)
            manifest, summary, tree = read_structured(data, report)
        if not clean:
            with (root / "bundle.zip").open("rb") as data:
                metadata = json.loads((root / "bundle.json").read_bytes())
                report["xcresult_artifact"] = verify_artifact(data, metadata, job, f"ios-xcresult-{suffix}", log)
                verify_result_bundle(data)
        inspect_results(manifest, summary, tree, report, times, log, ios_version)
        report["disposition"] = "clean_shard" if clean else "comparison_candidate"
    except (OSError, ValueError, ExpatError, KeyError, IndexError, TypeError, AttributeError, EOFError,
            OverflowError, RuntimeError, zlib.error, tarfile.TarError, zipfile.BadZipFile) as exc:
        report["reason"] = str(exc)
    return report


if __name__ == "__main__":
    import argparse

    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("evidence", type=Path)
    parser.add_argument("--ios-version", choices=("27.2", "27.0"), default="27.2",
                        help="simulator version of the saved run; 27.0 only for evidence from before the change to 27.2")
    args = parser.parse_args()
    print(json.dumps(classify(args.evidence, args.ios_version), ensure_ascii=True, indent=2))
