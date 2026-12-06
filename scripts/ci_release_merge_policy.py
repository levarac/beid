"""Verify the receipts for the release branch's required status check."""

import json
import os
from pathlib import Path
import re


RELEASE_BRANCH = "ci/release-merge-queue-scratch"
PR_ACTIONS = ("opened", "synchronize", "reopened", "ready_for_review")


def object_at(data, key):
    value = data.get(key) if isinstance(data, dict) else None
    if not isinstance(value, dict):
        raise ValueError(f"missing or invalid {key}")
    return value


def call_evidence(needs, name):
    call = object_at(needs, name)
    if call.get("result") != "success":
        raise ValueError(f"{name} workflow result: {call.get('result')!r}")
    raw = object_at(call, "outputs").get("evidence")
    evidence = json.loads(raw) if isinstance(raw, str) else None
    if not isinstance(evidence, dict) or not evidence:
        raise ValueError(f"missing {name} workflow evidence")
    return evidence


def verified_job(job, name, sha, *, allow_skip=False):
    if allow_skip and job.get("result") == "skipped":
        return {}
    if job.get("result") != "success":
        raise ValueError(f"{name} result: {job.get('result')!r}")
    outputs = object_at(job, "outputs")
    if outputs.get("tested_sha") != sha:
        raise ValueError(f"{name} checkout SHA differs from the expected SHA")
    return outputs


def classified_skip(outputs, *switches):
    keys = ("error", *switches)
    if any(outputs.get(key) not in ("true", "false") for key in keys):
        raise ValueError(f"missing or invalid classifier output: {', '.join(keys)}")
    return all(outputs[key] == "false" for key in keys)


def event_revision(name, event, event_sha):
    if not isinstance(event, dict):
        raise ValueError("invalid event payload")
    action = event.get("action")
    if name == "pull_request" and action in PR_ACTIONS:
        pr = object_at(event, "pull_request")
        base = object_at(pr, "base")
        base_ref = f"refs/heads/{base.get('ref')}"
        base_sha = base.get("sha")
        tested_sha = object_at(pr, "head").get("sha")
    elif name == "merge_group" and action == "checks_requested":
        group = object_at(event, "merge_group")
        base_ref, base_sha, tested_sha = (group.get(key) for key in ("base_ref", "base_sha", "head_sha"))
        if tested_sha != event_sha:
            raise ValueError("merge group head differs from the workflow SHA")
    else:
        raise ValueError("unsupported release policy event or action")
    if base_ref != f"refs/heads/{RELEASE_BRANCH}":
        raise ValueError("event targets a different base branch")
    if any(not isinstance(sha, str) or re.fullmatch(r"[0-9a-f]{40}", sha) is None
           for sha in (base_sha, tested_sha, event_sha)):
        raise ValueError("missing or invalid event SHA")
    return base_ref, base_sha, tested_sha


def validate_policy(name, event, event_sha, checkout_sha, needs):
    base_ref, base_sha, tested_sha = event_revision(name, event, event_sha)
    if checkout_sha != tested_sha:
        raise ValueError("policy checkout differs from the expected SHA")

    checks = call_evidence(needs, "checks")
    classification = verified_job(object_at(checks, "changes"), "changed paths", tested_sha)
    if classification.get("sanity") != "true":
        raise ValueError("repository sanity must run")
    for key in ("android", "lint"):
        verified_job(object_at(checks, key), key, tested_sha, allow_skip=classified_skip(classification, key))
    verified_job(object_at(checks, "sanity"), "repository sanity", tested_sha)

    lab = call_evidence(needs, "lab")
    lab_skip = False
    if name == "pull_request":
        lab_classification = verified_job(object_at(lab, "changes"), "lab CLI changed paths", tested_sha)
        lab_skip = classified_skip(lab_classification, "labcli", "lint")
    verified_job(object_at(lab, "lab-cli"), "lab CLI", tested_sha, allow_skip=lab_skip)

    mode = "fast checks"
    if name == "merge_group":
        ios = verified_job(call_evidence(needs, "ios"), "iOS simulator", tested_sha)
        if (ios.get("mode"), ios.get("full_ui_set"), ios.get("direct"), ios.get("checkout_sha")) != (
            "full", "release-gate", "true", tested_sha,
        ):
            raise ValueError("missing direct full iOS results for the release selection on the group SHA")
        mode += " and full iOS (release-gate)"
    return (f"{name}: {mode} passed. Base `{base_ref}` at `{base_sha}`. "
            f"Workflow SHA `{event_sha}`. Tested SHA `{tested_sha}`.")


def main():
    try:
        job_status = os.environ["POLICY_JOB_STATUS"]
        if job_status != "success":
            raise ValueError(f"policy job status: {job_status!r}")
        event = json.loads(Path(os.environ["GITHUB_EVENT_PATH"]).read_text())
        summary = validate_policy(os.environ["GITHUB_EVENT_NAME"], event, os.environ["GITHUB_SHA"],
                                  os.environ["POLICY_CHECKOUT_SHA"], json.loads(os.environ["NEEDS_JSON"]))
    except (OSError, ValueError, KeyError) as error:
        raise SystemExit(f"Release merge policy failed: {error}") from error
    print(summary)
    with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as output:
        print(summary, file=output)


if __name__ == "__main__":
    main()
