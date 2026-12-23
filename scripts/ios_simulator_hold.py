"""Skip simulator tests on the one hosted image that cannot run them.

Temporary, see "Temporary simulator test hold on main" in docs/delivery-ci.md.
"""

import json
import os
from pathlib import Path
import re
import subprocess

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


def main():
    try:
        image = image_version()
    except (AttributeError, OSError, TypeError, ValueError, subprocess.SubprocessError):
        image = "unknown"  # Without a version, the tests run.
    skip = held(os.environ["GITHUB_EVENT_NAME"], os.environ.get("GITHUB_BASE_REF"), os.environ["GITHUB_REF"], image)
    print(f"image={image}\nsimulator_tests={str(not skip).lower()}")


if __name__ == "__main__":
    main()
