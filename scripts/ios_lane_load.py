"""Collect optional macOS UI shard observations in the lane's isolated output root."""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import time


INTERVAL = 5
MAX_BYTES = 256 * 1024
MAX_SAMPLES = 660  # 55-minute job at five seconds per sample
VM_FIELDS = {"Pageouts": "pageouts", "Swapouts": "swapouts", "Pages occupied by compressor": "compressor_pages"}
METRICS = {"utc_ms", "monotonic_s", "io_elapsed_s", "cpu_user_pct", "cpu_system_pct", "cpu_idle_pct",
           "pressure_level", "disk_free_bytes", "top_s", *VM_FIELDS.values()}
LOG_PREFIX = "BEID_UI_LOAD "
# Bytes one stored row may use on average so that MAX_SAMPLES rows also fit the public log.
ROW_BUDGET = (MAX_BYTES - 256) // MAX_SAMPLES - len(LOG_PREFIX) - 1
TOP_N = 5
MAX_INT = 2**31 - 1
# Process names reach the public job log, so only plain executable names pass.
SAFE_NAME = re.compile(r"[A-Za-z0-9][A-Za-z0-9._+() -]{0,31}")
NAME_PLACEHOLDER = "?"
PS_LINE = re.compile(r"\s*(\d+)\s+(\S+)\s+(\d+)\s+(\S.*)")


def probe(*args, timeout=2):
    try:
        return subprocess.check_output(args, text=True, stderr=subprocess.DEVNULL, timeout=timeout,
                                       env={"LC_ALL": "C"})
    except (OSError, subprocess.SubprocessError):
        return ""


def public_name(name):
    return name if isinstance(name, str) and SAFE_NAME.fullmatch(name) else NAME_PLACEHOLDER


def cpu_seconds(text):
    # ps time is [[days-]hours:]minutes:seconds.fraction; Darwin lets minutes exceed 59.
    days, _, clock = text.rpartition("-")
    parts = clock.split(":")
    if not 2 <= len(parts) <= 3 or not all(re.fullmatch(r"[0-9]+", p) for p in parts[:-1]):
        return None
    if not re.fullmatch(r"[0-9]+(\.[0-9]+)?", parts[-1]) or (days and not days.isdecimal()):
        return None
    seconds = float(parts[-1])
    for i, part in enumerate(reversed(parts[:-1]), start=1):
        seconds += int(part) * 60**i
    return seconds + int(days or 0) * 86400


def parse_ps(output):
    """Map pid to (cumulative CPU seconds, RSS KB, executable base name) from ps -Ao pid=,time=,rss=,comm=."""
    lines = output.split("\n")
    processes = {}
    for line in lines[:-1]:  # The last element is empty unless the output was cut mid-line.
        match = PS_LINE.fullmatch(line.rstrip())
        seconds = cpu_seconds(match.group(2)) if match else None
        if seconds is not None:
            name = public_name(match.group(4).rsplit("/", 1)[-1][:32])
            processes[int(match.group(1))] = (seconds, int(match.group(3)), name)
    return processes


class ProcessTracker:
    """Turn ps snapshots into the processes that used the most CPU since the last recorded list.

    The baseline moves only on commit(), so a list that could not be stored is folded into the next one
    instead of leaving a gap. A failed ps keeps the baseline too.
    """

    def __init__(self, cpus=None):
        self.previous = None
        self.pending = None
        self.cpus = cpus or os.cpu_count() or 1

    def commit(self):
        self.previous = self.pending or self.previous

    def update(self, output, now):
        """Return (window seconds, [[name, CPU % of one core, RSS MB], ...]) or None."""
        current = parse_ps(output)
        if not current:
            return None
        self.pending = (now, current)
        previous = self.previous
        if previous is None or now <= previous[0]:
            self.commit()
            return None
        elapsed = now - previous[0]
        used = []
        for pid, (seconds, rss_kb, name) in current.items():
            before = previous[1].get(pid)
            # A pid that is new, renamed or whose CPU time went back is a new process: all of its time is recent.
            if before is not None and before[2] == name and before[0] <= seconds:
                seconds -= before[0]
            pct = round(min(seconds, elapsed * self.cpus) / elapsed * 100)
            if pct > 0:
                used.append((-pct, pid, [name, min(pct, MAX_INT), min(round(rss_kb / 1024), MAX_INT)]))
        top = [entry for _, _, entry in sorted(used)[:TOP_N]]
        return (round(elapsed), top) if top else None


def public_top(value):
    if not isinstance(value, list) or not 0 < len(value) <= TOP_N:
        return None
    entries = []
    for entry in value:
        if not (isinstance(entry, list) and len(entry) == 3
                and all(type(n) is int and 0 <= n <= MAX_INT for n in entry[1:])):
            return None
        entries.append([public_name(entry[0]), entry[1], entry[2]])
    return entries


def interval_io(output):
    # Darwin iostat -dC prints devices, units, a since-boot row and the interval row.
    lines = [line.split() for line in output.splitlines() if line.strip()]
    if len(lines) != 4:
        return {}
    devices, units, _, values = lines
    disks = devices[:-1]
    if (devices[-1:] != ["cpu"] or units != ["KB/t", "tps", "MB/s"] * len(disks) + ["us", "sy", "id"]
            or len(values) != len(units)):
        return {}
    try:
        row = dict(zip(("cpu_user_pct", "cpu_system_pct", "cpu_idle_pct"), map(int, values[-3:])))
        for i, disk in enumerate(disks):
            if re.fullmatch(r"disk[0-9]{1,3}", disk):
                row[disk + "_tps"] = int(values[i * 3 + 1])
                row[disk + "_MB_s"] = float(values[i * 3 + 2])
        return row
    except ValueError:
        return {}


def sample(root, tracker=None):
    before = time.monotonic()
    row = interval_io(probe("/usr/sbin/iostat", "-dC", "-n", "4", "-c", "2", "-w", str(INTERVAL),
                            timeout=INTERVAL + 2))
    now = time.monotonic()
    row.update(utc_ms=time.time_ns() // 1_000_000,
               monotonic_s=round(now, 3), io_elapsed_s=round(now - before, 3))
    pressure = probe("/usr/sbin/sysctl", "-n", "kern.memorystatus_vm_pressure_level").strip()
    if pressure.isdecimal():
        row["pressure_level"] = int(pressure)
    # Keep cumulative page counts so missing samples still allow deltas between valid readings.
    for label, number in re.findall(r"^([^:\n]+):\s*(\d+)\.$", probe("/usr/bin/vm_stat"), re.MULTILINE):
        if label in VM_FIELDS:
            row[VM_FIELDS[label]] = int(number)
    try:
        row["disk_free_bytes"] = shutil.disk_usage(root).free
    except OSError:
        pass
    if tracker is not None:
        result = tracker.update(probe("/bin/ps", "-Ao", "pid=,time=,rss=,comm="), time.monotonic())
        if result:
            row["top_s"], row["top"] = result
    return row


def encode(row):
    return (json.dumps(row, separators=(",", ":")) + "\n").encode()


def collect(root):
    stop = root / "ui-load.stop"
    tracker = ProcessTracker()
    with (root / "ui-load.live").open("xb") as output:
        for count in range(1, MAX_SAMPLES + 1):
            if stop.exists():
                break
            started = time.monotonic()
            row = sample(root, tracker)
            line = encode(row)
            # Processes ride on bytes the base rows left unused, so they never displace a later sample.
            if "top" in row and output.tell() + len(line) > count * ROW_BUDGET:
                del row["top"], row["top_s"]
                line = encode(row)
            if stop.exists() or output.tell() + len(line) > MAX_BYTES:
                break
            output.write(line)
            output.flush()
            if "top" in row:
                tracker.commit()
            # A missing iostat must not turn the collector into a busy loop.
            time.sleep(max(0, INTERVAL - (time.monotonic() - started)))


def finish(root):
    try:
        (root / "ui-load.stop").touch()
    except OSError:
        pass  # A full disk can still have readable samples.
    live = root / "ui-load.live"
    data = b""
    if not live.is_symlink() and live.is_file():
        with live.open("rb") as source:
            data = source.read(MAX_BYTES)
    header = {"schema": 1, "page_bytes": os.sysconf("SC_PAGE_SIZE"),
              "logical_cpus": os.sysconf("SC_NPROCESSORS_ONLN")}
    print(LOG_PREFIX + json.dumps(header, separators=(",", ":")))
    remaining = MAX_BYTES - 256  # Reserve space for the header and footer.
    rows = 0
    # A concurrent final write may be incomplete. Never echo unvalidated text into the public job log.
    for line in data[:data.rfind(b"\n") + 1].splitlines():
        try:
            record = json.loads(line)
        except ValueError:
            continue
        if not isinstance(record, dict):
            continue
        public = {k: v for k, v in record.items()
                  if (k in METRICS or re.fullmatch(r"disk[0-9]{1,3}_(tps|MB_s)", k))
                  and type(v) in (int, float) and 0 <= v <= 2**63 - 1}
        if "utc_ms" not in public:
            continue
        top = public_top(record.get("top"))
        if top and "top_s" in public:
            public["top"] = top
        else:
            public.pop("top_s", None)
        text = LOG_PREFIX + json.dumps(public, separators=(",", ":"))
        if rows == MAX_SAMPLES or len(text) + 1 > remaining:
            break
        print(text)
        remaining -= len(text) + 1
        rows += 1
    print(LOG_PREFIX + json.dumps({"samples": rows}, separators=(",", ":")))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=("collect", "finish"))
    parser.add_argument("root", type=Path)
    args = parser.parse_args()
    if args.command == "collect":
        collect(args.root)
    else:
        finish(args.root)
