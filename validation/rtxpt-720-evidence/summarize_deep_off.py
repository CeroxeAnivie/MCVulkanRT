"""Summarize an existing DEEP/OFF pair without launching or changing a run."""
import argparse
import collections
import csv
import hashlib
import json
import math
from pathlib import Path


ROOT = Path(__file__).resolve().parents[2]


def stats(values):
    values = sorted(values)
    if not values:
        return {"samples": 0}
    return {
        "samples": len(values), "mean": sum(values) / len(values),
        **{f"p{p}": values[math.ceil(len(values) * p / 100) - 1] for p in (50, 95, 99)},
        "maximum": values[-1],
        "over_16_6667ms": sum(v > 16.666667 for v in values),
        "over_33_3333ms": sum(v > 33.333333 for v in values),
        "over_50ms": sum(v > 50 for v in values),
    }


def csv_rows(directory, name):
    rotated = sorted(
        (p for p in directory.glob(name + ".*") if p.suffix[1:].isdigit()),
        key=lambda p: int(p.suffix[1:]), reverse=True)
    for path in rotated + [directory / name]:
        if path.exists():
            with path.open(encoding="utf-8-sig", newline="") as stream:
                for row in csv.DictReader(stream):
                    if None in row or any(v is None for v in row.values()):
                        raise ValueError(f"Incomplete CSV: {path}")
                    yield row


def summarize(version, tag):
    run = ROOT / "build/renderer-audit" / version / tag
    context = json.loads((run / "run.json").read_text(encoding="utf-8-sig"))
    baseline = json.loads(next(run.glob("gpu-baseline-*.json")).read_text(encoding="utf-8-sig"))
    benchmark = ROOT / "run-client/clientGameTest" / context["benchmark"]
    diagnostics = run / "diagnostics"
    result = {"run": str(run), "context": context, "gpu_baseline": baseline,
              "benchmark_windows": {}, "sampled_sessions": {}}
    for path in sorted(benchmark.glob("*.csv")):
        with path.open(encoding="utf-8-sig", newline="") as stream:
            intervals = [float(row["interval_ms"]) for row in csv.DictReader(stream)]
        result["benchmark_windows"][path.stem] = {
            "fps": len(intervals) * 1000 / sum(intervals),
            "frame_ms": stats(intervals),
            "details": path.with_suffix(".txt").read_text(encoding="utf-8-sig"),
        }
    for name in ("rtxpt-lighting.csv", "rtxpt-spatial.csv"):
        sessions = collections.defaultdict(list)
        for row in csv_rows(diagnostics, name):
            if row.get("work_available") == "true":
                sessions[row["session"]].append(row)
        for session, rows in sessions.items():
            # API counters are polled samples, not weighted benchmark frame means.
            numbers = {}
            for key in rows[0]:
                try:
                    numbers[key] = stats([float(row[key]) for row in rows])
                except ValueError:
                    pass
            result["sampled_sessions"].setdefault(session, {})[name] = {
                "samples": len(rows), "numeric_sample_statistics": numbers,
                "first": rows[0], "last": rows[-1]}
    gpu = collections.defaultdict(lambda: collections.defaultdict(list))
    seen = set()
    for row in csv_rows(diagnostics, "rtxpt-native-gpu.csv"):
        identity = tuple(row[k] for k in ("session", "queue", "event", "sequence", "begin_tick"))
        if int(row["sequence"]) > 6 and identity not in seen:
            seen.add(identity)
            gpu[row["session"]][row["name"]].append(float(row["inclusive_ms"]))
    result["gpu_sampled_scopes_ms"] = {
        session: {name: stats(values) for name, values in scopes.items()}
        for session, scopes in gpu.items()}
    log = (run / "run.log").read_text(encoding="utf-8-sig", errors="replace")
    result["benchmark_complete_marker"] = "MCVULKANRT_COMPLEX_BENCHMARK_OK" in log
    result["build_success_marker"] = "BUILD SUCCESSFUL" in log
    result["benchmark_input_sha256"] = {
        path.name: hashlib.sha256(path.read_bytes()).hexdigest()
        for path in sorted(benchmark.iterdir()) if path.is_file()}
    result["diagnostic_files"] = {
        path.name: path.stat().st_size for path in diagnostics.glob("*") if path.is_file()}
    return result


parser = argparse.ArgumentParser()
parser.add_argument("version")
parser.add_argument("deep_tag")
parser.add_argument("off_tag")
parser.add_argument("output_prefix")
parser.add_argument("--previous-version")
parser.add_argument("--previous-deep-tag")
parser.add_argument("--previous-off-tag")
args = parser.parse_args()
destination = Path(__file__).with_name(args.output_prefix + "-pair.json")
if destination.exists():
    raise FileExistsError(destination)
report = {"baseline_deep": summarize("7.1.7", "clean-deep-matched-a2"),
          "candidate_deep": summarize(args.version, args.deep_tag),
          "candidate_off": summarize(args.version, args.off_tag),
          "limits": ["Historical sequential baseline; no concurrent ABBA replay.",
                     "DEEP/OFF difference includes diagnostic overhead and run variation.",
                     "API work counters are sample means across each session, not benchmark-window frame means.",
                     "Nested GPU scopes overlap and must not be added together."]}
if args.previous_version:
    if not args.previous_deep_tag or not args.previous_off_tag:
        parser.error("Previous comparison requires both previous run tags")
    report["previous_deep"] = summarize(args.previous_version, args.previous_deep_tag)
    report["previous_off"] = summarize(args.previous_version, args.previous_off_tag)
destination.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
print("| 场景 | 7.1.7 DEEP FPS | 新版 DEEP FPS | 同模式变化 | 新版 OFF FPS | OFF 相对新版 DEEP |")
print("|---|---:|---:|---:|---:|---:|")
for label, name in (("谷地", "valley-2560x1600-rt"), ("移动", "dynamic-motion-rt"), ("山脊", "ridge-2560x1600-rt")):
    old, deep, off = [report[key]["benchmark_windows"][name]["fps"]
                      for key in ("baseline_deep", "candidate_deep", "candidate_off")]
    print(f"| {label} | {old:.2f} | {deep:.2f} | {(deep / old - 1) * 100:+.2f}% | {off:.2f} | {(off / deep - 1) * 100:+.2f}% |")
if "previous_deep" in report:
    print("\n| 场景 | 修前 DEEP FPS | 修后 DEEP FPS | 变化 | 修前 OFF FPS | 修后 OFF FPS | 变化 |")
    print("|---|---:|---:|---:|---:|---:|---:|")
    for label, name in (("谷地", "valley-2560x1600-rt"), ("移动", "dynamic-motion-rt"), ("山脊", "ridge-2560x1600-rt")):
        a, b, c, d = [report[key]["benchmark_windows"][name]["fps"]
                      for key in ("previous_deep", "candidate_deep", "previous_off", "candidate_off")]
        print(f"| {label} | {a:.2f} | {b:.2f} | {(b/a-1)*100:+.2f}% | {c:.2f} | {d:.2f} | {(d/c-1)*100:+.2f}% |")
print(destination)
