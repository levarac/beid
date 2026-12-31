"""Count planned full iOS suite executions across all jobs in this checkout."""

import json
import math
import os
import re
import shlex
import subprocess
import tempfile
import unittest
from copy import deepcopy
from dataclasses import dataclass, replace
from pathlib import Path
from unittest.mock import Mock, patch

import yaml

from scripts.tests.shell_lines import shell_command_lines
from scripts.tests.test_merge_group_workflows import expression_value
from scripts.tests.test_pr_ci_lane_skip import ROOT, WORKFLOWS
from scripts.tests.workflow_yaml import workflow_data

IOS = "pr-ci-ios-macos.yml"
NIGHTLY = "main-ios-nightly.yml"
CORE = "shared/src/commonMain/kotlin/Policy.kt"
VIEW = "ios/Beid/Views/Home.swift"
DOC = "docs/guide.md"
ANDROID = "android/app/src/main/App.kt"
HELD_IMAGE = "20261216.0451.1"


@dataclass(frozen=True)
class Event:
    name: str
    files: tuple[str, ...] = ()
    branch: str = "main"
    action: str = ""
    added_label: str = ""
    labels: tuple[str, ...] = ()
    cron: str = ""
    receipt: bool = False  # The evidence verifier's output, tested independently.
    attempt: int = 1
    unsafe: bool = False
    dispatch: str = IOS
    ui_shards: str = ""
    image: str = "20261123.0387.2"
    # Without a base in the payload, a pull request is planned as if no exception
    # left its build to the merge queue. The other tests keep that normal routing.
    base_in_payload: bool = False

    @property
    def ref(self):
        return {"pull_request": "refs/pull/42/merge",
                "merge_group": f"refs/heads/gh-readonly-queue/{self.branch}/pr-42"}.get(
                    self.name, "refs/heads/" + self.branch)

    def payload(self):
        if self.name == "pull_request":
            data = {"action": self.action, "pull_request": {"labels": [{"name": name} for name in self.labels]}}
            if self.base_in_payload:
                data["pull_request"]["base"] = {"ref": self.branch}
            if self.added_label:
                data["label"] = {"name": self.added_label}
            return data
        return {"schedule": self.cron} if self.name == "schedule" else {}


def declared_crons(on):
    return {entry["cron"] for entry in on.get("schedule", [])} if isinstance(on, dict) else set()


def matches(value, patterns):
    """Ordered include/exclude globs used by the workflow trigger filters."""
    matched = False
    for pattern in patterns:
        glob = re.escape(pattern.removeprefix("!")).replace(r"\*\*/", "(?:.*/)?")
        glob = glob.replace(r"\*\*", ".*").replace(r"\*", "[^/]*")
        if re.fullmatch(glob, value):
            matched = not pattern.startswith("!")
    return matched


def triggered(name, on, event):
    if event.name not in ([on] if isinstance(on, str) else on):
        return False
    if event.name == "workflow_dispatch":
        return name == event.dispatch  # Dispatch addresses a single workflow.
    if event.name == "schedule":
        return event.cron in declared_crons(on)
    config = on.get(event.name) if isinstance(on, dict) else None
    config = config if isinstance(config, dict) else {}
    if event.name == "push" and config.keys() & {"tags", "tags-ignore"} and not config.keys() & {"branches", "branches-ignore"}:
        return False  # Every push fixture here is a branch push.
    types = config.get("types", ["opened", "reopened", "synchronize"] if event.name == "pull_request" else None)
    return ((not types or event.action in types)
            and ("branches" not in config or matches(event.branch, config["branches"]))
            and not matches(event.branch, config.get("branches-ignore", []))
            and ("paths" not in config or any(matches(path, config["paths"]) for path in event.files))
            and ("paths-ignore" not in config or any(not matches(path, config["paths-ignore"]) for path in event.files)))


def execution_steps(job):
    if job.get("uses", "").startswith("./.github/workflows/"):
        yield {"uses": job["uses"]}
    for step in job.get("steps", []):
        block = step.get("run", "")
        for line in shell_command_lines(block):
            if not re.match(r"^\s*(?:env\s+(?:(?:-i|-u\s+\w+|\w+=\S+)\s+)*)?(?:xcrun\s+)?xcodebuild\s", line):
                continue
            args = shlex.split(line)
            if "-enumerate-tests" in args or not {"test", "test-without-building"}.intersection(args):
                continue
            selected = {arg.split(":", 1)[1] for arg in args if arg.startswith("-only-testing:")}
            if (selected and not {"BeidTests", "BeidUITests"} <= selected
                    or any(arg.startswith("-skip-testing:") for arg in args)):
                continue
            yield step


def census(directory):
    owners = {}
    for path in sorted([*directory.glob("*.yml"), *directory.glob("*.yaml")]):
        data = workflow_data(path.read_text())
        jobs = data["jobs"]
        steps = [(job, step) for job in jobs for step in execution_steps(jobs[job])]
        owners[path.name] = (data, steps)
    return owners


def value(expression, event, bindings):
    expression = expression.removeprefix("${{").removesuffix("}}").strip()
    expression = expression.replace("!cancelled()", "True").replace("always()", "True")
    if expression in ("true", "false"):
        return expression == "true"
    payload = event.payload()
    return expression_value("(" + expression + ")", event=event.name, ref=event.ref, attempt=event.attempt,
                            action=event.action, label=payload.get("label", {}).get("name", ""),
                            labels=payload.get("pull_request", {}).get("labels"),
                            bindings={**bindings, "github.event.schedule": payload.get("schedule", "")})


def outputs(step, directory, **env):
    path = directory / "output"
    path.write_text("")
    subprocess.run(["bash", "-e", "-o", "pipefail", "-c", step["run"]], check=True, cwd=ROOT,
                   capture_output=True, text=True, env={"PATH": os.environ["PATH"], "RUNNER_TEMP": str(directory),
                   "GITHUB_EVENT_PATH": str(directory / "event.json"), "GITHUB_OUTPUT": str(path), **env})
    return dict(line.split("=", 1) for line in path.read_text().splitlines())


def hold_outputs(job, event, directory):
    """Run the job's own hold step on the event's hosted image."""
    report = directory / "image-generation/output/software-report.md"
    report.parent.mkdir(parents=True)
    report.write_text(f"- Image Version: {event.image}\n")
    step = next(s for s in job["steps"] if s.get("id") == "hold")
    return outputs(step, directory, HOME=str(directory), GITHUB_EVENT_NAME=event.name, GITHUB_REF=event.ref,
                   GITHUB_BASE_REF=event.branch if event.name == "pull_request" else "")


def sharded_plan(workflow, event, directory):
    # Run the classifier and both planning shell steps exactly as the workflow supplies them.
    jobs = workflow["jobs"]
    ctx = {"github.repository": "levarac/beid", "github.event.pull_request.head.repo.full_name": "levarac/beid",
           "inputs.ui_shards": event.ui_shards,
           "github.event.pull_request.base.ref": event.branch if event.name == "pull_request" else "",
           "github.event.merge_group.base_ref": "refs/heads/" + event.branch if event.name == "merge_group" else ""}
    ctx["env.FULL_UI_SET"] = value(workflow["env"]["FULL_UI_SET"], event, ctx)
    changes = jobs["changes"]
    active = value(changes["if"], event, ctx)
    (directory / "beid-changed-files.json").write_text(json.dumps({"files": event.files, "ios_force_run": event.unsafe}))
    classify = next(s for s in changes["steps"] if s.get("id") == "classify")
    fields = outputs(classify, directory) if active else {}
    ctx["needs.changes.result"] = "success" if active else "skipped"
    for key in ("ios", "ios_full", "error"):
        ctx[f"steps.classify.outputs.{key}"] = fields.get(key, "")
        ctx[f"needs.changes.outputs.{key}"] = value(changes["outputs"][key], event, ctx)
    plan = jobs["plan"]
    active = value(plan["if"], event, ctx)
    ctx["needs.plan.result"] = "success" if active else "skipped"
    ctx.update({"needs.plan.outputs.mode": "", "needs.plan.outputs.run": ""})
    if active:
        steps = {s["id"]: s for s in plan["steps"] if "id" in s}
        mode = steps["test-mode"]
        allow = value(mode["env"]["ALLOW_SMOKE"], event, ctx)
        (directory / "event.json").write_text(json.dumps(event.payload()))
        ctx["steps.test-mode.outputs.mode"] = outputs(mode, directory, ALLOW_SMOKE=str(allow).lower(),
                                                     EVENT_NAME=value(mode["env"]["EVENT_NAME"], event, ctx))["mode"]
        eligible = value(steps["previous"]["if"], event, ctx)
        ctx["steps.previous.outputs.previous"] = "verified" if eligible and event.receipt else ""
        matrix = steps["plan"]
        if matrix["env"]["CHANGES_JSON"] != "${{ toJSON(needs.changes) }}":
            raise AssertionError("Matrix must receive the classifier result and outputs")
        planned = outputs(matrix, directory, TEST_MODE=ctx["steps.test-mode.outputs.mode"], FULL_UI_SET=ctx["env.FULL_UI_SET"], IOS_UI_SHARDS=str(value(workflow["env"]["IOS_UI_SHARDS"], event, ctx)),
                         EVENT_NAME=value(matrix["env"]["EVENT_NAME"], event, ctx), GITHUB_RUN_ATTEMPT=str(event.attempt),
                         PREVIOUS=value(matrix["env"]["PREVIOUS"], event, ctx),
                         CHANGES_JSON=json.dumps({"result": ctx["needs.changes.result"], "outputs": {key: ctx[f"needs.changes.outputs.{key}"] for key in ("error", "ios", "ios_full")}}))
        ctx.update({f"steps.plan.outputs.{key}": val for key, val in planned.items()})
        for key in ("mode", "run", "queue_only", "matrix", "full_ui_set"):
            ctx[f"needs.plan.outputs.{key}"] = value(plan["outputs"][key], event, ctx)
        for step in plan["steps"][plan["steps"].index(matrix) + 1:]:
            if step.get("run") != "exit 1" or step.get("continue-on-error"):
                raise AssertionError("Unexpected step after matrix planning")
            if value(step["if"], event, ctx):
                ctx["needs.plan.result"] = "failure"
    # The routing census follows the normal first execution with a booted simulator.
    ctx["steps.boot.outputs.failed"] = ""
    build = jobs["build"]
    ctx["needs.build.result"] = "success" if value(build["if"], event, ctx) else "skipped"
    hold = {}
    if ctx["needs.build.result"] == "success":
        hold = hold_outputs(build, event, directory)
    ctx["steps.hold.outputs.simulator_tests"] = hold.get("simulator_tests", "")
    ctx["needs.build.outputs.simulator_tests"] = value(build["outputs"]["simulator_tests"], event, ctx)
    return ctx


def whole_suite_copies(job):
    """An unsharded job or reusable call runs the whole suite in each matrix copy."""
    matrix = job.get("strategy", {}).get("matrix", {})
    if isinstance(matrix, dict) and set(matrix) == {"include"} and isinstance(matrix["include"], list):
        return len(matrix["include"])
    if (not isinstance(matrix, dict) or {"include", "exclude"}.intersection(matrix)
            or not all(isinstance(axis, list) for axis in matrix.values())):
        raise AssertionError(f"Cannot count full suite executions in this matrix: {matrix}")
    return math.prod(len(axis) for axis in matrix.values())


def full_executions(workflows, event, *, nightly_run=None):
    """List each full test invocation with its workflow and job, including reusable calls."""
    def walk(name, callers=()):
        if name in callers[::2]:
            raise AssertionError(f"Recursive workflow call: {callers} -> {name}")
        workflow, commands = workflows[name]
        jobs = workflow["jobs"]
        ctx = {"needs.changes.result": "skipped", "needs.changes.outputs.ios": "", "needs.changes.outputs.error": ""}
        if any(step.get("id") == "test-mode" for step in jobs.get("plan", {}).get("steps", [])):
            with tempfile.TemporaryDirectory() as directory:
                ctx = sharded_plan(workflow, event, Path(directory))
        elif any("main_nightly.py decide" in s.get("run", "") for s in jobs.get("plan", {}).get("steps", [])):
            # The nightly's plan is a real decision over fixture observations.
            ctx["needs.plan.outputs.run"] = str(nightly_run).lower()
            with tempfile.TemporaryDirectory() as directory:
                hold = hold_outputs(jobs["full"], event, Path(directory))
            ctx["steps.hold.outputs.simulator_tests"] = hold["simulator_tests"]
        for job_id, step in commands:
            job = jobs[job_id]
            if not value(job.get("if", "true"), event, ctx) or not value(step.get("if", "true"), event, ctx):
                continue
            path = (*callers, name, job_id)
            if "uses" in step:
                target = Path(step["uses"]).name
                if target in workflows and "workflow_call" in workflows[target][0]["on"]:
                    for _ in range(whole_suite_copies(job)):
                        yield from walk(target, path)
                continue
            if "scripts.ios_ui_smoke arguments" in step["run"] and ctx.get("needs.plan.outputs.mode") == "smoke":
                continue
            if "scripts.ios_ui_smoke lane-arguments" in step["run"]:
                if job["strategy"]["matrix"] != "${{ fromJSON(needs.plan.outputs.matrix) }}":
                    raise AssertionError("Full test execution must use the planner's matrix")
                release_gate = (event.name in ("pull_request", "merge_group") and event.branch == "release/1.1.0"
                                and "ci:full-ui" not in event.labels)
                count = 2 if release_gate else int(event.ui_shards or "5")
                expected = ["unit", *(f"ui-{i}" for i in range(1, count + 1))]
                if json.loads(ctx["needs.plan.outputs.matrix"]) != {"lane": expected}:
                    raise AssertionError(f"The full matrix must execute each lane once: {expected}")
                yield path  # The build and all of this matrix's lanes make one full execution.
            else:
                for _ in range(whole_suite_copies(job)):
                    yield path

    return [path for name, (data, steps) in workflows.items() if steps and triggered(name, data["on"], event)
            for path in walk(name)]


class FullSuiteRoutingTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.workflows = census(WORKFLOWS)

    def test_duplicate_full_matrix_in_one_workflow(self):
        workflow = workflow_data((WORKFLOWS / IOS).read_text())
        workflow["jobs"]["second-full-matrix"] = deepcopy(workflow["jobs"]["tests"])
        with tempfile.TemporaryDirectory() as folder:
            (Path(folder) / IOS).write_text(yaml.safe_dump(workflow))
            observed = full_executions(census(Path(folder)), Event("workflow_dispatch"))
        self.assertCountEqual(observed, [(IOS, "tests"), (IOS, "second-full-matrix")])

    def test_full_ui_set_is_bound_to_the_event_base(self):
        workflow = self.workflows[IOS][0]
        for event, expected in (
            (Event("pull_request", branch="release/1.1.0"), "release-gate"),
            (Event("merge_group", branch="release/1.1.0"), "release-gate"),
            (Event("pull_request", branch="release/1.1.0", labels=("ci:full-ui",)), "all"),
            (Event("merge_group", branch="main"), "all"),
            (Event("schedule", branch="release/1.1.0"), "all"),
            (Event("workflow_dispatch", branch="release/1.1.0"), "all"),
        ):
            with self.subTest(event=event), tempfile.TemporaryDirectory() as folder:
                context = sharded_plan(workflow, event, Path(folder))
                self.assertEqual(context["env.FULL_UI_SET"], expected)

    def test_release_ui_label_selects_gate_even_on_independent_paths(self):
        workflow = self.workflows[IOS][0]
        for paths, labels, expected in (
            ((VIEW,), ("ci:gate-ui",), 2), ((DOC,), ("ci:gate-ui",), 2),
            ((VIEW,), ("ci:gate-ui", "ci:full-ui"), 5), ((CORE,), (), 2),
        ):
            action = "labeled" if labels else "synchronize"
            event = Event("pull_request", paths, branch="release/1.1.0", action=action,
                          added_label=labels[0] if labels else "", labels=labels)
            with self.subTest(event=event), tempfile.TemporaryDirectory() as folder:
                ctx = sharded_plan(workflow, event, Path(folder))
                self.assertEqual(ctx["needs.plan.outputs.mode"], "full")
                self.assertEqual(ctx["needs.plan.outputs.run"], "true")
                self.assertEqual(json.loads(ctx["needs.plan.outputs.matrix"])["lane"],
                                 ["unit"] + [f"ui-{i + 1}" for i in range(expected)])
                self.assertEqual(ctx["steps.plan.outputs.ui_shards"], str(expected))

    def test_release_pause_blocks_fresh_builds_but_not_verified_skips(self):
        workflow = self.workflows[IOS][0]
        for path, labels, receipt, plan, build in (
            (VIEW, (), False, "failure", "skipped"),
            (CORE, (), False, "failure", "skipped"),
            (DOC, ("ci:gate-ui",), False, "failure", "skipped"),
            (VIEW, ("ci:full-ui",), False, "failure", "skipped"),
            (DOC, (), False, "success", "skipped"),
            (VIEW, (), True, "success", "skipped"),
        ):
            event = Event("pull_request", (path,), branch="release/1.1.0",
                          action="ready_for_review" if receipt else "synchronize",
                          labels=labels, receipt=receipt)
            with self.subTest(event=event), tempfile.TemporaryDirectory() as folder:
                ctx = sharded_plan(workflow, event, Path(folder))
                self.assertEqual((ctx["needs.plan.result"], ctx["needs.build.result"]), (plan, build))
                self.assertFalse(value(workflow["jobs"]["tests"]["if"], event, ctx))
                self.assertTrue(value(workflow["jobs"]["ios-simulator"]["if"], event, ctx))

    def test_simulator_hold_covers_only_main_merges_on_the_named_image(self):
        workflow = self.workflows[IOS][0]
        for event, runs in (
            (Event("pull_request", (CORE,), action="synchronize", image=HELD_IMAGE), 0),
            (Event("pull_request", (CORE,), action="synchronize", labels=("ci:full-ui",), image=HELD_IMAGE), 0),
            (Event("merge_group", (DOC,), action="checks_requested", image=HELD_IMAGE), 0),
            (Event("pull_request", (CORE,), action="synchronize", image="20261216.0451.2"), 1),
            (Event("merge_group", (DOC,), action="checks_requested", image="20270104.0460.1"), 1),
            (Event("pull_request", (CORE,), action="synchronize", branch="feature/base", image=HELD_IMAGE), 1),
            (Event("push", (CORE,), image=HELD_IMAGE), 0),
            (Event("push", (CORE,), image="20270104.0460.1"), 1),
            (Event("workflow_dispatch", image=HELD_IMAGE), 1),
        ):
            with self.subTest(event=event), tempfile.TemporaryDirectory() as folder:
                self.assertEqual(full_executions(self.workflows, event), [(IOS, "tests")] * runs)
                ctx = sharded_plan(workflow, event, Path(folder))
                self.assertEqual(ctx["needs.build.result"], "success")
                self.assertEqual(value(workflow["jobs"]["selection-shadow"]["if"], event, ctx), bool(runs))

    def test_pull_requests_into_main_build_only_in_the_queue(self):
        workflow = self.workflows[IOS][0]

        def pr(*paths, action="synchronize", **kwargs):
            return Event("pull_request", paths, action=action, base_in_payload=True, **kwargs)

        for event, queue_only, build in (
            (pr(CORE), "true", "skipped"), (pr(VIEW), "true", "skipped"),
            (pr(CORE, action="opened"), "true", "skipped"), (pr(CORE, labels=("triage",)), "true", "skipped"),
            (pr(CORE, action="ready_for_review"), "true", "skipped"),
            (pr(CORE, action="labeled", added_label="ci:full-ui", labels=("ci:full-ui",)), "false", "success"),
            (pr(CORE, labels=("ci:full-ui",)), "false", "success"),
            # An earlier attempt may have built and failed, so a re-run builds.
            (pr(CORE, attempt=2), "false", "success"),
            # A deletion or rename counts as an iOS change, and the queue builds it.
            (pr(DOC, unsafe=True), "true", "skipped"),
            # A classifier skip and a verified earlier run keep their own reason.
            (pr(DOC), "false", "skipped"), (pr(CORE, receipt=True), "false", "skipped"),
            (pr(), "false", "success"),  # An empty file list is a classifier error.
            (pr(CORE, branch="feature/base"), "false", "success"),
            (Event("pull_request", (CORE,), action="synchronize"), "false", "success"),
            (Event("merge_group", (CORE,), action="checks_requested"), "false", "success"),
            (Event("push", (CORE,)), "false", "success"), (Event("workflow_dispatch"), "false", "success"),
        ):
            with self.subTest(event=event), tempfile.TemporaryDirectory() as folder:
                ctx = sharded_plan(workflow, event, Path(folder))
                self.assertEqual((ctx["needs.plan.outputs.queue_only"], ctx["needs.build.result"]), (queue_only, build))
                self.assertEqual(ctx["needs.plan.outputs.run"], str(build == "success").lower())

    def test_simulator_hold_skips_every_simulator_step_and_nothing_else(self):
        build = self.workflows[IOS][0]["jobs"]["build"]
        common = {"Boot owned simulator", "Enumerate built tests and compute shards"}
        by_mode = {"full": {"Package full-mode test products", "Upload full-mode test products"},
                   "smoke": {"Test without rebuilding", "Summarize structured test results",
                             "Verify UI execution and bundle durations"}}
        for path, mode in ((CORE, "full"), (VIEW, "smoke")):
            active = {}
            for image in (HELD_IMAGE, "20270104.0460.1"):
                event = Event("pull_request", (path,), action="synchronize", image=image)
                with tempfile.TemporaryDirectory() as folder:
                    ctx = sharded_plan(self.workflows[IOS][0], event, Path(folder))
                self.assertEqual(ctx["needs.plan.outputs.mode"], mode)
                active[image] = {step["name"] for step in build["steps"] if "steps.hold." in step.get("if", "")
                                 and value(step["if"], event, ctx)}
            with self.subTest(mode=mode):
                self.assertEqual(active, {HELD_IMAGE: set(), "20270104.0460.1": common | by_mode[mode]})

    def test_manual_dispatch_with_each_shard_count(self):
        workflow = self.workflows[IOS][0]
        choices = workflow["on"]["workflow_dispatch"]["inputs"]["ui_shards"]["options"]
        self.assertCountEqual(choices, ["4", "5"])
        for choice in choices:
            event = Event("workflow_dispatch", ui_shards=choice)
            with self.subTest(ui_shards=choice):
                self.assertEqual(full_executions(self.workflows, event), [(IOS, "tests")])

    def test_event_and_change_matrix(self):
        def pr(*paths, action="synchronize", branch="release/1.1.0", **kwargs):
            return Event("pull_request", paths, action=action, branch=branch, **kwargs)

        cases = [
            ("opened core PR", pr(CORE, action="opened"), 1), ("core update", pr(CORE), 1),
            ("reopened core PR", pr(CORE, action="reopened"), 1),
            ("main core PR", pr(CORE, branch="main"), 1), ("main UI PR", pr(VIEW, branch="main"), 0),
            ("UI PR", pr(VIEW), 0), ("mixed core and UI", pr(VIEW, CORE), 1),
            ("documentation PR", pr(DOC), 0), ("Android app PR", pr(ANDROID), 0),
            ("lab CLI PR", pr("tools/beid-lab-cli/Sources/Lab.swift"), 0),
            ("build configuration PR", pr("android/build.gradle.kts"), 1),
            ("unknown path", pr("unknown/input"), 1), ("failed classification", pr(), 1),
            ("renamed or deleted documentation", pr(DOC, unsafe=True), 1),
            ("full-labelled UI", pr(VIEW, action="labeled", added_label="ci:full-ui", labels=("ci:full-ui",)), 1),
            ("UI update with existing full label and prior receipt", pr(VIEW, labels=("ci:full-ui",), receipt=True), 1),
            ("unrelated label", pr(CORE, action="labeled", added_label="triage", labels=("triage",)), 0),
            ("closed PR", pr(CORE, action="closed"), 0),
            ("release gate requires fresh evidence on ready", pr(CORE, action="ready_for_review", receipt=True), 1),
            ("ready without receipt", pr(CORE, action="ready_for_review"), 1),
            ("release gate requires fresh evidence on synchronize", pr(CORE, DOC, receipt=True), 1),
            ("main full receipt remains eligible", pr(CORE, DOC, branch="main", receipt=True), 0),
            ("queue on docs", Event("merge_group", (DOC,), action="checks_requested"), 1),
            ("main fresh push", Event("push", (CORE,)), 1), ("main push with queue receipt", Event("push", (CORE,), receipt=True), 0),
            ("main push rerun", Event("push", (CORE,), receipt=True, attempt=2), 1),
            ("main docs push", Event("push", (DOC,)), 0), ("release cache seed", Event("push", (CORE,), branch="release/1.1.0"), 0),
            ("full dispatch", Event("workflow_dispatch"), 1),
            ("full release dispatch", Event("workflow_dispatch", branch="release/1.1.0"), 1),
            ("unsigned build dispatch", Event("workflow_dispatch", dispatch="main-ios-release-build.yml"), 0),
        ]
        # Preserve the normal routing contract as well as the temporary stop.
        restored = deepcopy(self.workflows)
        steps = restored[IOS][0]["jobs"]["plan"]["steps"]
        if steps[-1].get("run") == "exit 1":
            steps.pop()
        for description, event, count in cases:
            with self.subTest(case=description):
                expected = [(IOS, "tests")] if count else []
                if event.name == "pull_request" and event.branch == "release/1.1.0":
                    self.assertEqual(full_executions(restored, event), expected)
                    expected = []
                self.assertEqual(full_executions(self.workflows, event), expected)

    def test_schedule_matches_the_cron_in_the_event(self):
        early, late, shared = "23 3 * * *", "23 17 * * *", "0 0 * * *"
        with tempfile.TemporaryDirectory() as folder:
            for name, cron in [("early.yml", early), ("late.yml", late)]:
                workflow = {"on": {"schedule": [{"cron": cron}, {"cron": shared}]},
                            "jobs": {"tests": {"steps": [{"run": "xcodebuild -scheme Beid test"}]}}}
                (Path(folder) / name).write_text(yaml.safe_dump(workflow))
            workflows = census(Path(folder))
        for cron, expected in [(early, ["early.yml"]), (late, ["late.yml"]),
                               (shared, ["early.yml", "late.yml"]), ("0 1 * * *", [])]:
            with self.subTest(cron=cron):
                runs = full_executions(workflows, Event("schedule", cron=cron))
                self.assertEqual(runs, [(name, "tests") for name in expected])

    def test_scheduled_full_count(self):
        # GitHub fires schedules only from the default branch. On release this
        # checks the schedules its workflow definitions would bring to main.
        crons = {name: declared_crons(data["on"]) for name, (data, _) in self.workflows.items()}
        self.assertTrue(crons[NIGHTLY] if NIGHTLY in crons else crons[IOS], "Missing scheduled iOS suite")
        for cron in sorted(set().union(*crons.values())):
            with self.subTest(cron=cron):
                event = Event("schedule", cron=cron)
                if cron in crons.get(NIGHTLY, set()):
                    self.check_main_nightly(event)
                else:
                    runs = full_executions(self.workflows, event)
                    self.assertEqual([path[0] for path in runs], [IOS] if cron in crons[IOS] else [], runs)

    def check_main_nightly(self, event):
        from scripts import main_nightly as nightly

        data = self.workflows[NIGHTLY][0]
        plan = data["jobs"]["plan"]
        decide = next(s for s in plan["steps"] if s.get("id") == "decide")
        self.assertIn("main_nightly.py decide", decide["run"])
        self.assertEqual(plan["outputs"]["run"], "${{ steps.decide.outputs.run }}")
        for prior, proof, expected in [("a", None, []), ("b", None, [(NIGHTLY, "full")]), ("b", 41, [])]:
            with self.subTest(previous=prior, proof=proof), patch.object(nightly, "previous", return_value=prior * 40), \
                    patch.object(nightly, "exact_pass", return_value=proof):
                run, _ = nightly.decide(Mock(), "a" * 40, 2, None)
                self.assertEqual(full_executions(self.workflows, event, nightly_run=run), expected)
                held = replace(event, image=HELD_IMAGE)
                self.assertEqual(full_executions(self.workflows, held, nightly_run=run), [])

    def test_env_wrapped_execution(self):
        for prefix in ("env", "env A=1 xcrun", "env -u SDKROOT"):
            step = {"run": f"{prefix} xcodebuild test -scheme Beid"}
            self.assertEqual(list(execution_steps({"steps": [step]})), [step])
        self.assertEqual(list(execution_steps({"steps": [{"run": "env echo xcodebuild test"}]})), [])
