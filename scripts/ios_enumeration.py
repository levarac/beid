"""Bound XCTest enumeration and retain only job-scoped diagnostics."""

import argparse
import json
import os
from pathlib import Path
import re
import signal
import subprocess
import tempfile
import time


def read(*args, timeout=5):
    return subprocess.run(args, capture_output=True, text=True, errors="replace",
                          timeout=timeout, check=True).stdout


def image_version():
    # Use the image's public software report, then the same public group
    # shown by Actions in Set up job. Never dump the runner environment.
    report = Path.home() / "image-generation/output/software-report.md"
    if report.is_file():
        match = re.search(r"Image Version: (\d{8}\.\d+\.\d+)", report.read_text())
        if match:
            return match[1]
    pid = os.getppid()
    for _ in range(5):
        if pid <= 1:
            break
        parent, name = read("ps", "-o", "ppid=,comm=", "-p", str(pid)).strip().split(None, 1)
        path = Path(name)
        if path.is_absolute() and path.name == "Runner.Worker" and path.parent.name == "bin":
            groups = json.loads((path.parent.parent / ".setup_info").read_text())
            for item in groups:
                if item.get("group", item.get("Group")) == "Runner Image":
                    match = re.search(r"Version: (\d{8}\.\d+\.\d+)", item.get("detail", item.get("Detail", "")))
                    if match:
                        return match[1]
            break
        pid = int(parent)
    return "unknown"


def metadata():
    try:
        image = image_version()
    except (OSError, ValueError, subprocess.SubprocessError):
        image = "unknown"
    print(json.dumps({"image": image, "os": read("sw_vers", "-buildVersion").strip(),
                      "xcode": read("xcodebuild", "-version", timeout=30).splitlines(),
                      "load": os.getloadavg()}), flush=True)


def device_state(payload, udid):
    return [{"runtime": runtime, "state": device.get("state")}
            for runtime, devices in payload["devices"].items()
            for device in devices if device.get("udid") == udid]


def stack_frames(sample):
    # Exclude paths, addresses, command arguments and the binary image map.
    pattern = r"^([ +!|:]*)(\d+) +([\w.$:<>~+-]+) +\(in ([\w.-]+)\)"
    return [match.groups() for match in re.finditer(pattern, sample, re.M)][:500]


def snapshot(child, folder, device):
    def save(name, data):
        (folder / name).write_text(json.dumps(data) + "\n")

    save("load.json", os.getloadavg())
    if child.poll() is not None:
        return
    pid = str(child.pid)
    try:
        # Only our wrapper and the process it directly launched.
        rows = read("ps", "-o", "pid=,ppid=,etime=,pcpu=,state=,comm=", "-p", f"{os.getpid()},{pid}")
        save("processes.json", [cols[:5] + [Path(cols[5]).name] for line in rows.splitlines()
                                if len(cols := line.split(None, 5)) == 6])
    except (OSError, subprocess.SubprocessError):
        save("processes.json", None)
    try:
        with tempfile.TemporaryDirectory() as tmp:
            raw = Path(tmp) / "sample.txt"
            if child.poll() is None:
                read("sample", pid, "2", "10", "-file", str(raw), timeout=12)
                save("frames.json", stack_frames(raw.read_text(errors="replace")))
    except (OSError, subprocess.SubprocessError):
        save("frames.json", None)
    try:
        devices = json.loads(read("xcrun", "simctl", "list", "devices", "--json", timeout=10))
        save("device.json", device_state(devices, device))
    except (OSError, ValueError, subprocess.SubprocessError):
        save("device.json", None)


def observe(command, folder, device, *, sample_after=300, limit=420):
    folder.mkdir(parents=True, exist_ok=True)
    start = time.monotonic()

    def event(name):
        line = json.dumps({"event": name, "elapsed": time.monotonic() - start, "load": os.getloadavg()})
        with (folder / "events.jsonl").open("a") as output:
            print(line, file=output)
        print(line, flush=True)

    event("enumerate")
    with subprocess.Popen(command, start_new_session=True) as child:
        try:
            try:
                code = child.wait(timeout=sample_after)
            except subprocess.TimeoutExpired:
                event("sampling")
                try:
                    snapshot(child, folder, device)
                except (OSError, ValueError, subprocess.SubprocessError):
                    event("snapshot-error")
                code = child.wait(timeout=max(0, limit - (time.monotonic() - start)))
            event("success" if code == 0 else "failure")
            return code
        except subprocess.TimeoutExpired:
            event("timeout")
            return 124
        finally:
            if child.poll() is None:
                try:
                    os.killpg(child.pid, signal.SIGKILL)
                except ProcessLookupError:
                    pass


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--metadata", action="store_true")
    parser.add_argument("--output", type=Path)
    parser.add_argument("--device")
    parser.add_argument("command", nargs=argparse.REMAINDER)
    args = parser.parse_args()
    if args.metadata:
        metadata()
    elif args.output and args.device and args.command[:2] == ["--", "xcodebuild"]:
        raise SystemExit(observe(args.command[1:], args.output, args.device))
    else:
        parser.error("expected output, device and -- xcodebuild")
