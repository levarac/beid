"""Exercise the release policy with the receipts its reusable workflows return."""

import copy
import json
import unittest

from scripts.ci_release_merge_policy import validate_policy
from scripts.tests.test_pr_ci_lane_skip import WORKFLOWS
from scripts.tests.workflow_yaml import workflow_data


RELEASE = "release/1.1.0"
BASE = "1" * 40
PR_HEAD = "2" * 40
EVENT_SHA = "3" * 40


def job(sha, **outputs):
    return {"result": "success", "outputs": {"tested_sha": sha, **outputs}}


def called(jobs):
    return {"result": "success", "outputs": {"evidence": json.dumps(jobs)}}


class ReleaseMergePolicyTest(unittest.TestCase):
    def event(self, name):
        if name == "pull_request":
            return {"action": "synchronize", "pull_request": {
                "base": {"ref": RELEASE, "sha": BASE}, "head": {"sha": PR_HEAD},
            }}
        return {"action": "checks_requested", "merge_group": {
            "base_ref": f"refs/heads/{RELEASE}", "base_sha": BASE, "head_sha": EVENT_SHA,
        }}

    def receipts(self, name):
        sha = PR_HEAD if name == "pull_request" else EVENT_SHA
        return {
            "checks": called({
                "changes": job(sha, error="false", android="true", lint="true", sanity="true"),
                "android": job(sha), "lint": job(sha), "sanity": job(sha),
            }),
            "lab": called({
                "changes": (job(sha, error="false", labcli="true", lint="true") if name == "pull_request"
                            else {"result": "skipped", "outputs": {}}),
                "lab-cli": job(sha),
            }),
            "ios": (called(job(sha, checkout_sha=sha, mode="full", full_ui_set="release-gate", direct="true"))
                    if name == "merge_group" else {"result": "skipped", "outputs": {}}),
        }

    def verify(self, name, receipts, event=None, checkout_sha=None):
        checkout_sha = checkout_sha or (PR_HEAD if name == "pull_request" else EVENT_SHA)
        return validate_policy(name, event or self.event(name), EVENT_SHA, checkout_sha, receipts)

    def change_evidence(self, receipts, call, update):
        data = json.loads(receipts[call]["outputs"]["evidence"])
        update(data)
        receipts[call]["outputs"]["evidence"] = json.dumps(data)

    def test_release_pull_request_passes_with_fast_checks_only(self):
        receipts = self.receipts("pull_request")
        receipts.pop("ios")
        summary = self.verify("pull_request", receipts)
        for value in (BASE, PR_HEAD, EVENT_SHA):
            self.assertIn(value, summary)
        receipts["checks"]["result"] = "failure"
        with self.assertRaises(ValueError):
            self.verify("pull_request", receipts)

    def test_release_group_passes_with_full_ios_results_on_the_group_sha(self):
        summary = self.verify("merge_group", self.receipts("merge_group"))
        for value in (BASE, EVENT_SHA, "release-gate"):
            self.assertIn(value, summary)

    def test_missing_failed_cancelled_and_skipped_group_calls_fail(self):
        for call in ("checks", "lab", "ios"):
            for result in (None, "", "failure", "cancelled", "skipped"):
                with self.subTest(call=call, result=result), self.assertRaises(ValueError):
                    receipts = self.receipts("merge_group")
                    if result is None:
                        receipts.pop(call)
                    else:
                        receipts[call]["result"] = result
                    self.verify("merge_group", receipts)

    def test_group_cannot_use_empty_non_full_or_old_ios_results(self):
        for field, value in (("tested_sha", PR_HEAD), ("checkout_sha", PR_HEAD), ("mode", "smoke"),
                             ("full_ui_set", "all"), ("direct", "false"), ("mode", "")):
            with self.subTest(field=field), self.assertRaises(ValueError):
                receipts = self.receipts("merge_group")
                self.change_evidence(receipts, "ios", lambda ios: ios["outputs"].update({field: value}))
                self.verify("merge_group", receipts)
        for evidence in ("", "{}", "null", "{malformed"):
            with self.subTest(evidence=evidence), self.assertRaises(ValueError):
                receipts = self.receipts("merge_group")
                receipts["ios"]["outputs"]["evidence"] = evidence
                self.verify("merge_group", receipts)

    def test_group_event_and_actual_fast_checkout_shas_must_match(self):
        receipts = self.receipts("merge_group")
        event = self.event("merge_group")
        event["merge_group"]["head_sha"] = PR_HEAD
        with self.assertRaises(ValueError):
            self.verify("merge_group", receipts, event=event)
        with self.assertRaises(ValueError):
            self.verify("merge_group", receipts, checkout_sha=PR_HEAD)
        self.change_evidence(receipts, "checks", lambda jobs: jobs["sanity"]["outputs"].update(tested_sha=PR_HEAD))
        with self.assertRaises(ValueError):
            self.verify("merge_group", receipts)

    def test_only_successful_explicit_classification_allows_fast_skips(self):
        skipped = {"result": "skipped", "outputs": {}}
        receipts = self.receipts("pull_request")

        def docs_only(jobs):
            jobs["changes"]["outputs"].update(android="false", lint="false")
            jobs.update(android=skipped, lint=skipped)

        self.change_evidence(receipts, "checks", docs_only)
        self.verify("pull_request", receipts)
        for changes in ({"error": "true"}, {"error": ""}, {"android": ""}):
            with self.subTest(changes=changes), self.assertRaises(ValueError):
                bad = copy.deepcopy(receipts)
                self.change_evidence(bad, "checks", lambda jobs: jobs["changes"]["outputs"].update(changes))
                self.verify("pull_request", bad)

        self.change_evidence(receipts, "lab", lambda jobs: jobs["changes"]["outputs"].update(labcli="false", lint="false"))
        self.change_evidence(receipts, "lab", lambda jobs: jobs.update({"lab-cli": skipped}))
        self.verify("pull_request", receipts)
        self.change_evidence(receipts, "lab", lambda jobs: jobs["changes"]["outputs"].update(error="true"))
        with self.assertRaises(ValueError):
            self.verify("pull_request", receipts)

    def test_group_requires_lab_even_on_docs_and_classifier_errors_run_checks(self):
        receipts = self.receipts("merge_group")
        self.change_evidence(receipts, "checks", lambda jobs: jobs["changes"]["outputs"].update(error="true"))
        self.verify("merge_group", receipts)
        self.change_evidence(receipts, "lab", lambda jobs: jobs["lab-cli"].update(result="skipped"))
        with self.assertRaises(ValueError):
            self.verify("merge_group", receipts)

    def test_unknown_event_action_and_main_fail(self):
        receipts = self.receipts("merge_group")
        with self.assertRaises(ValueError):
            self.verify("workflow_dispatch", receipts)
        for change in ({"action": "unknown"}, {"merge_group": {"base_ref": "refs/heads/main"}}):
            with self.subTest(change=change), self.assertRaises(ValueError):
                self.verify("merge_group", receipts, event={**self.event("merge_group"), **change})

    def test_one_direct_job_publishes_the_release_context(self):
        workflows = {path.name: workflow_data(path.read_text())
                     for path in (*WORKFLOWS.glob("*.yml"), *WORKFLOWS.glob("*.yaml"))}
        contexts = [(path, key) for path, workflow in workflows.items()
                    for key, value in workflow["jobs"].items()
                    if "merge-policy" in value.get("name", key) or "merge-policy" in str(value.get("strategy", {}))]
        self.assertEqual(contexts, [("release-merge-policy.yml", "merge-policy")])
        caller = workflows["release-merge-policy.yml"]
        self.assertEqual(caller["on"], {
            "pull_request": {"types": ["opened", "synchronize", "reopened", "ready_for_review"],
                             "branches": [RELEASE]},
            "merge_group": {"types": ["checks_requested"], "branches": [RELEASE]},
        })
        verdict = caller["jobs"]["merge-policy"]
        self.assertEqual(verdict["name"], "merge-policy")
        self.assertEqual(verdict["needs"], ["checks", "lab", "ios"])
        self.assertEqual(verdict["if"], "${{ always() }}")
        self.assertEqual(caller["jobs"]["ios"]["if"], "${{ github.event_name == 'merge_group' }}")
        for call, target in (("checks", "pr-ci.yml"), ("lab", "pr-ci-lab-cli.yml"), ("ios", "pr-ci-ios-macos.yml")):
            self.assertEqual(caller["jobs"][call]["uses"], f"./.github/workflows/{target}")
            self.assertIn("evidence", workflows[target]["on"]["workflow_call"]["outputs"])
