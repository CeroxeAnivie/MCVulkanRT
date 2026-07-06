#!/usr/bin/env python3
"""Watch a running Minecraft/MCVulkanRT session without touching its window.

The monitor is intentionally read-only: it samples the Java process and tails the
Minecraft log so visual testing can happen without stealing focus or injecting
input. It exists to make chunk-load stalls diagnosable from timing counters
instead of subjective "it feels slow" reports.
"""

from __future__ import annotations

import argparse
import csv
import subprocess
import sys
import time
from dataclasses import dataclass
from pathlib import Path


INTERESTING_LOG_NEEDLES = (
    "frame lifecycle",
    "renderer update batch drained",
    "rtcore frame update accepted",
    "sectionBlasCache{",
    "worldTlasCache{",
    "rayTracingPipeline{",
    "nativeBackendFailure=",
    "observation hook failed",
    "Mixin apply failed",
)


def main() -> int:
    force_utf8_stdio()
    args = parse_args()
    log_path = args.version_dir.resolve() / "logs" / "latest.log"
    samples: list[ProcessSample] = []
    last_log_size = initial_log_offset(log_path, args.from_start)
    start = time.time()
    deadline = start + args.seconds

    print("timestamp,pid,cpu_percent,working_set_mb,interesting_log")
    while time.time() < deadline:
        sample = sample_java_process(args.pid)
        if sample is not None:
            samples.append(sample)

        log_lines, last_log_size = read_new_log_lines(log_path, last_log_size)
        interesting = [line for line in log_lines if any(needle in line for needle in INTERESTING_LOG_NEEDLES)]
        if sample is None and not interesting:
            time.sleep(args.interval)
            continue

        timestamp = time.strftime("%H:%M:%S")
        if interesting:
            for line in interesting[-args.max_log_lines_per_tick:]:
                emit_csv_row(timestamp, sample, line)
        else:
            emit_csv_row(timestamp, sample, "")
        time.sleep(args.interval)

    print_summary(samples)
    return 0


def force_utf8_stdio() -> None:
    for stream in (sys.stdout, sys.stderr):
        reconfigure = getattr(stream, "reconfigure", None)
        if reconfigure is not None:
            reconfigure(encoding="utf-8", errors="replace")


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Read-only Minecraft runtime monitor.")
    parser.add_argument("--version-dir", type=Path, required=True)
    parser.add_argument("--pid", type=int, default=None, help="Specific java.exe PID to sample.")
    parser.add_argument("--seconds", type=float, default=180.0)
    parser.add_argument("--interval", type=float, default=2.0)
    parser.add_argument("--max-log-lines-per-tick", type=int, default=4)
    parser.add_argument(
        "--from-start",
        action="store_true",
        help="Read existing latest.log content instead of only newly appended lines.",
    )
    return parser.parse_args()


def sample_java_process(pid: int | None) -> "ProcessSample | None":
    command = process_query(pid)
    completed = subprocess.run(command, capture_output=True, text=True, encoding="utf-8", errors="replace")
    if completed.returncode != 0 or not completed.stdout.strip():
        return None

    lines = [line.strip() for line in completed.stdout.splitlines() if line.strip()]
    reader = csv.DictReader(lines)
    rows = [row for row in reader if row.get("IDProcess") and java_process_name(row.get("Name"))]
    if not rows:
        return None

    # Pick the largest Java process when a PID is not supplied; that is normally
    # Minecraft once it has reached the client.
    row = max(rows, key=lambda item: int_or_zero(item.get("WorkingSet")))
    return ProcessSample(
        pid=int_or_zero(row.get("IDProcess")),
        cpu_percent=float_or_zero(row.get("PercentProcessorTime")),
        working_set_bytes=int_or_zero(row.get("WorkingSet")),
    )


def process_query(pid: int | None) -> list[str]:
    base = ["wmic", "path", "Win32_PerfFormattedData_PerfProc_Process"]
    if pid is not None:
        base.extend(["where", f"IDProcess={pid}"])
    base.extend(["get", "IDProcess,Name,PercentProcessorTime,WorkingSet", "/format:csv"])
    return base


def initial_log_offset(log_path: Path, from_start: bool) -> int:
    if from_start or not log_path.is_file():
        return 0
    return log_path.stat().st_size


def read_new_log_lines(log_path: Path, previous_size: int) -> tuple[list[str], int]:
    if not log_path.is_file():
        return [], previous_size
    size = log_path.stat().st_size
    if size < previous_size:
        previous_size = 0
    if size == previous_size:
        return [], previous_size
    with log_path.open("rb") as handle:
        handle.seek(previous_size)
        data = handle.read()
    return data.decode("utf-8", errors="replace").splitlines(), size


def emit_csv_row(timestamp: str, sample: "ProcessSample | None", log_line: str) -> None:
    if sample is None:
        print_csv([timestamp, "", "", "", log_line])
        return
    print_csv([
        timestamp,
        str(sample.pid),
        f"{sample.cpu_percent:.1f}",
        f"{sample.working_set_bytes / (1024 * 1024):.1f}",
        log_line,
    ])


def java_process_name(name: str | None) -> bool:
    return (name or "").lower().startswith("java")


def print_summary(samples: list["ProcessSample"]) -> None:
    if not samples:
        print("summary=no_java_samples")
        return
    max_working_set = max(sample.working_set_bytes for sample in samples)
    print(f"summary=samples={len(samples)}, maxWorkingSetMb={max_working_set / (1024 * 1024):.1f}")


def print_csv(values: list[str]) -> None:
    escaped = []
    for value in values:
        if any(char in value for char in ",\"\r\n"):
            escaped.append('"' + value.replace('"', '""') + '"')
        else:
            escaped.append(value)
    print(",".join(escaped))


def int_or_zero(value: str | None) -> int:
    try:
        return int(float(value or "0"))
    except ValueError:
        return 0


def float_or_zero(value: str | None) -> float:
    try:
        return float(value or "0")
    except ValueError:
        return 0.0


@dataclass(frozen=True)
class ProcessSample:
    pid: int
    cpu_percent: float
    working_set_bytes: int


if __name__ == "__main__":
    raise SystemExit(main())
