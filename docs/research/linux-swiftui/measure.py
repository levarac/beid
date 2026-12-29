#!/usr/bin/env python3
"""Apply each mutation to the production source, run one test command, restore.

The same mutations and the same rules serve both sides, so a Linux result and
an iOS result can be compared line by line. The command is everything after
"--". It runs from the repository root, and exit 0 means that all tests passed.

usage:
  measure.py --check
  measure.py --out FILE [--only M01,M02] [--pass-text TEXT] -- COMMAND...

--check applies nothing. It verifies that every mutation still fits the source.
--pass-text demands this text in the output of the unmutated run, for example
the number of tests. Without it, a command that runs no test counts as a pass.

The unmutated source must pass first and last. A mutation is "detected" when
the command fails, so read the kept logs: a build error or a broken simulator
also fails, and that is not a detection.
"""

import argparse
import json
import pathlib
import signal
import subprocess
import sys
import time

HERE = pathlib.Path(__file__).resolve().parent
ROOT = HERE.parents[2]


def fitted(source, mutation):
    count = source.count(mutation["old"])
    if count != 1:
        sys.exit(f"{mutation['id']}: the text to replace occurs {count} times, not once")
    return source.replace(mutation["old"], mutation["new"])


def run(command, log):
    started = time.monotonic()
    with log.open("w") as output:
        code = subprocess.run(command, cwd=ROOT, stdout=output, stderr=subprocess.STDOUT).returncode
    return code, round(time.monotonic() - started, 1)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--check", action="store_true")
    parser.add_argument("--out", type=pathlib.Path)
    parser.add_argument("--only", default="")
    parser.add_argument("--pass-text", default="")
    parser.add_argument("command", nargs=argparse.REMAINDER)
    options = parser.parse_args()

    plan = json.loads((HERE / "mutations.json").read_text(encoding="utf-8"))
    target = ROOT / plan["file"]
    original = target.read_bytes()
    source = original.decode("utf-8")
    wanted = set(filter(None, options.only.split(",")))
    unknown = wanted - {m["id"] for m in plan["mutations"]}
    if unknown:
        sys.exit(f"no such mutation: {', '.join(sorted(unknown))}")
    mutants = [(m, fitted(source, m)) for m in plan["mutations"] if not wanted or m["id"] in wanted]
    if options.check:
        print(f"{len(mutants)} mutations fit {plan['file']}")
        return

    command = options.command[1:] if options.command[:1] == ["--"] else options.command
    if not command or not options.out:
        parser.error("--out and a command are required")
    dirty = subprocess.run(["git", "diff", "--quiet", "HEAD", "--", plan["file"]], cwd=ROOT).returncode
    if dirty:
        sys.exit(f"{plan['file']} has changes that are not committed")

    # A terminated run must still put the source back.
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(143))
    logs = options.out.resolve().parent / (options.out.stem + "-logs")
    logs.mkdir(parents=True, exist_ok=True)
    commit = subprocess.run(["git", "rev-parse", "HEAD"], cwd=ROOT, capture_output=True, text=True, check=True)
    report = {"commit": commit.stdout.strip(), "command": command, "runs": []}

    def record(name, expected_pass):
        log = logs / f"{name}.log"
        code, seconds = run(command, log)
        report["runs"].append({"id": name, "exit": code, "seconds": seconds})
        options.out.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
        print(f"{name}: exit {code}, {seconds} s", flush=True)
        if expected_pass:
            if code != 0:
                sys.exit(f"{name} must pass. See {log}")
            if options.pass_text and options.pass_text not in log.read_text(errors="replace"):
                sys.exit(f"{name} passed without \"{options.pass_text}\" in its output. See {log}")

    try:
        record("unmutated-first", True)
        for mutation, text in mutants:
            target.write_text(text, encoding="utf-8")
            record(mutation["id"], False)
        target.write_bytes(original)
        record("unmutated-last", True)
    finally:
        target.write_bytes(original)


if __name__ == "__main__":
    main()
