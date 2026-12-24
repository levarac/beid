"""Skip simulator tests on the one hosted image that cannot run them, and
meanwhile leave the Mac builds of pull requests into main to the merge queue.

Temporary, see "Temporary simulator test hold on main" in docs/delivery-ci.md.
"""

import json
import os
from pathlib import Path
import re
import subprocess
import sys

# An empty value ends both the hold and the queue-only builds.
HELD_IMAGE = "20261216.0451.1"
QUEUE = "refs/heads/gh-readonly-queue/main/"


def image_version():
    # Use the image's public software report, then the same public group
    # shown by Actions in Set up job. Never dump the runner environment.
    report = Path.home() / "image-generation/output/software-report.md"
    if report.is_file():
        match = re.search(r"Image Version: (\S+)", report.read_text())
        if match:
            return match[1]
    pid = os.getppid()
    for _ in range(5):
        if pid <= 1:
            break
        row = subprocess.run(["ps", "-o", "ppid=,comm=", "-p", str(pid)], capture_output=True,
                             text=True, timeout=5, check=True).stdout
        parent, name = row.strip().split(None, 1)
        path = Path(name)
        if path.is_absolute() and path.name == "Runner.Worker" and path.parent.name == "bin":
            for item in json.loads((path.parent.parent / ".setup_info").read_text()):
                if item.get("group", item.get("Group")) == "Runner Image":
                    match = re.search(r"Version: (\S+)", item.get("detail", item.get("Detail", "")))
                    if match:
                        return match[1]
            break
        pid = int(parent)
    return "unknown"


def held(event, base_ref, ref, image):
    """Only pull requests into main, the main merge queue, pushes to main and its nightly, on this exact image."""
    on_main = (event == "pull_request" and base_ref == "main"
               or event == "merge_group" and ref.startswith(QUEUE)
               or event in ("push", "schedule") and ref == "refs/heads/main")
    return on_main and image == HELD_IMAGE


def held_verdict(event, base_ref, ref, needs, attempt):
    """Accept a build without simulator tests, or raise ValueError."""
    plan, build = needs.get("plan", {}), needs.get("build", {})
    outputs = plan.get("outputs", {})
    if not held(event, base_ref, ref, build.get("outputs", {}).get("image")):
        raise ValueError("simulator tests were skipped without a valid hold")
    if (plan.get("result") != "success" or outputs.get("run") != "true" or outputs.get("previous")
            or outputs.get("mode") not in ("full", "smoke")):
        raise ValueError("missing or invalid test plan")
    if build.get("result") != "success":
        raise ValueError("needed job did not succeed: build")
    if needs.get("tests", {}).get("result") != "skipped":
        raise ValueError("held run has inconsistent job results")
    # An earlier attempt on another image may have failed tests, with or without
    # leaving evidence. A re-run therefore cannot pass on the build alone.
    if attempt != 1:
        raise ValueError("a re-run cannot pass without simulator tests; start a new run instead")
    return ("This green check is not a test result. It means that the iOS test bundles were built; "
            f"no simulator test ran, because hosted image {HELD_IMAGE} cannot run them. "
            "A local test record on the pull request is required. See docs/delivery-ci.md.")


def event_payload():
    try:
        return json.loads(Path(os.environ["GITHUB_EVENT_PATH"]).read_text(encoding="utf-8"))
    except (KeyError, OSError, ValueError):
        return None  # Without a payload, the build runs.


def queue_only(event, payload):
    """Only pull requests into main without ci:full-ui. Anything unclear builds."""
    try:
        pr = payload["pull_request"]
        labels = pr["labels"]
        return (HELD_IMAGE != "" and event == "pull_request" and pr["base"]["ref"] == "main"
                and isinstance(labels, list)
                and all(isinstance(label["name"], str) and label["name"] != "ci:full-ui" for label in labels))
    except (KeyError, TypeError):
        return False


def first_attempt():
    """A re-run builds: an earlier attempt may have built and failed."""
    return os.environ.get("GITHUB_RUN_ATTEMPT") == "1"


def ios_queue_only(event, payload, needs):
    """The iOS build also needs a clean classification that found iOS changes."""
    changes = needs.get("changes", {})
    outputs = changes.get("outputs", {})
    return (queue_only(event, payload) and changes.get("result") == "success"
            and outputs.get("ios") == "true" and outputs.get("error") == "false")


def queue_only_verdict(event, payload, needs):
    """Accept a pull request whose iOS build is left to the merge queue, or raise ValueError."""
    plan = needs.get("plan", {})
    outputs = plan.get("outputs", {})
    if not ios_queue_only(event, payload, needs):
        raise ValueError("the iOS build was left to the merge queue without a valid reason")
    if (plan.get("result") != "success" or outputs.get("run") != "false" or outputs.get("previous")
            or any(needs.get(job, {}).get("result") != "skipped" for job in ("build", "tests"))):
        raise ValueError("queue-only run has inconsistent job results")
    return ("This green check is not a build or test result. Nothing was built for this pull request: "
            "hosted Macs are scarce and cannot run simulator tests at the moment, so the iOS build runs "
            "in the merge queue, on the merged result. Add the label ci:full-ui to build here. "
            "A local test record on the pull request is required. See docs/delivery-ci.md.")


def main():
    if sys.argv[1:] == ["queue-only"]:
        left_to_queue = first_attempt() and queue_only(os.environ["GITHUB_EVENT_NAME"], event_payload())
        print(f"queue_only={str(left_to_queue).lower()}")
        return
    try:
        image = image_version()
    except (AttributeError, OSError, TypeError, ValueError, subprocess.SubprocessError):
        image = "unknown"  # Without a version, the tests run.
    skip = held(os.environ["GITHUB_EVENT_NAME"], os.environ.get("GITHUB_BASE_REF"), os.environ["GITHUB_REF"], image)
    print(f"image={image}\nsimulator_tests={str(not skip).lower()}")


if __name__ == "__main__":
    main()
