#!/usr/bin/env python3
"""Retain Xcode output and UTC phase observations without hiding child failures."""

import argparse
from collections import deque
from contextlib import contextmanager
from datetime import datetime, timezone
import json
import os
from pathlib import Path
import signal
import subprocess
import time


class PhaseTimeout(Exception):
    """The local phase deadline expired."""


@contextmanager
def timed_child(command, seconds):
    """Bound silent children and descendants that keep the output pipe open."""
    def expired(signum, frame):
        raise PhaseTimeout

    def terminated(signum, frame):
        raise SystemExit(128 + signum)

    with subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                          text=True, encoding="utf-8", errors="replace",
                          start_new_session=True) as child:
        previous = signal.signal(signal.SIGALRM, expired)
        # A cancelled step ends the wrapper, not the child's own session.
        previous_term = signal.signal(signal.SIGTERM, terminated)
        try:
            signal.alarm(seconds)
            yield child
        except BaseException:
            # Only this invocation owns the new process group.
            try:
                os.killpg(child.pid, signal.SIGKILL)
            except ProcessLookupError:
                pass
            raise
        finally:
            signal.alarm(0)
            signal.signal(signal.SIGALRM, previous)
            signal.signal(signal.SIGTERM, previous_term)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--phase", choices=("spm", "build"), required=True)
    parser.add_argument("--log", type=Path, required=True)
    parser.add_argument("--timings", type=Path, required=True)
    parser.add_argument("--timeout-seconds", type=int, default=0, help="Phase budget (0 disables it)")
    parser.add_argument("command", nargs=argparse.REMAINDER)
    args = parser.parse_args()
    command = args.command[1:] if args.command[:1] == ["--"] else args.command
    if args.timeout_seconds < 0:
        parser.error("timeout must be nonnegative")
    if not command:
        parser.error("a child command is required")
    args.log.parent.mkdir(parents=True, exist_ok=True)
    args.timings.parent.mkdir(parents=True, exist_ok=True)
    active = {}
    with args.log.open("w", encoding="utf-8") as log, args.timings.open("a", encoding="utf-8") as timings:
        def record(phase, event, **extra):
            now = time.monotonic()
            data = {"phase": phase, "event": event,
                    "utc": datetime.now(timezone.utc).isoformat(), **extra}
            if event == "start":
                active[phase] = now
            elif phase in active:
                data["elapsed_seconds"] = now - active.pop(phase)
            timings.write(json.dumps(data) + "\n")
            timings.flush()
            print(json.dumps(data), flush=True)

        record(args.phase, "start")
        tail = deque(maxlen=60)
        try:
            with timed_child(command, args.timeout_seconds) as child:
                for line in child.stdout:
                    log.write(line)
                    log.flush()
                    tail.append(line)
                    if args.phase == "spm":
                        continue
                    if line.startswith("PhaseScriptExecution ") and "BeidSharedKit" in line:
                        record("kmp", "start")
                    if "kmp" in active:
                        if line.rstrip("\r\n") == "Restored Kotlin Swift Export":
                            record("kmp", "end", restored=True)
                        elif line.startswith(("BUILD SUCCESSFUL", "BUILD FAILED")):
                            record("kmp", "end" if line.startswith("BUILD SUCCESSFUL") else "incomplete")
                    if line.startswith(("SwiftCompile ", "SwiftEmitModule ", "SwiftDriver ")):
                        if "swift-compile-window" not in active:
                            record("swift-compile-window", "start")
                code = child.wait()
        except PhaseTimeout:
            for phase in list(active):
                if phase != args.phase:
                    record(phase, "incomplete")
            record(args.phase, "timeout", exit_code=124, limit_seconds=args.timeout_seconds)
            return 124
        # This window includes overlapping compilation/linking. Xcode's
        # -showBuildTimingSummary in the raw log gives actual task durations.
        for phase in list(active):
            if phase != args.phase:
                record(phase, "end" if code == 0 and phase != "kmp" else "incomplete")
        record(args.phase, "end", exit_code=code)
        if code:
            print("".join(tail), end="")
        print(f"Raw build log: {args.log}")
        return code


if __name__ == "__main__":
    raise SystemExit(main())
