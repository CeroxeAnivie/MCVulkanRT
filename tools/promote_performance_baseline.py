"""Promote the best valid combined-stress capture to the local baseline pointer."""

import argparse
import json
import math
from pathlib import Path

from script_support import REPO, configure_utf8, read_json, write_json


METRICS = (
    ("p50Ms", "p50Ms"),
    ("p95Ms", "p95Ms"),
    ("p99Ms", "p99Ms"),
    ("maxMs", "maxMs"),
    ("varianceMs2", "varianceMs2"),
    ("stddevMs", "stddevMs"),
)
METRIC_WEIGHTS = {"maxMs": 2.0}
DEFAULT_POINTER = REPO / "tools" / "performance-baseline.json"


def parse_args():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--acceptance-root", type=Path, default=REPO / "build" / "acceptance")
    parser.add_argument("--pointer", type=Path, default=DEFAULT_POINTER)
    parser.add_argument("--candidate", type=Path)
    return parser.parse_args()


def metrics(result):
    frame = result.get("frames", {})
    values = {key: frame.get(source) for key, source in METRICS}
    if any(not isinstance(value, (int, float)) or not math.isfinite(value) or value <= 0 for value in values.values()):
        return None
    return values


def valid_capture(run):
    report_path = run / "performance-capture" / "performance-summary.json"
    route_path = run / "benchmark" / "combined-stress-rt.json"
    if not report_path.is_file() or not route_path.is_file():
        return None
    try:
        report = read_json(report_path)
        route = read_json(route_path)
    except (OSError, ValueError):
        return None
    values = metrics(report)
    if (report.get("complete") is not True or report.get("steadyDeepComplete") is not True
            or report.get("route") != "new-world-combined-stress"
            or report.get("resolution") != "2560x1494"
            or report.get("vtune", {}).get("valid") is not True
            or report.get("vtune", {}).get("coverageStatus") != "covered"
            or report.get("memory", {}).get("exitCode") != 0
            or route.get("valid") is not True or route.get("route") != "new-world-combined-stress"
            or route.get("ticks") != 600 or route.get("blocksPerTick") != 2.0
            or values is None):
        return None
    return dict(run=run.name, values=values, frames=route.get("frames"), route=route)


def score(values, anchor):
    weighted = [(values[key] / anchor[key], METRIC_WEIGHTS.get(key, 1.0)) for key, _ in METRICS]
    return math.prod(ratio ** weight for ratio, weight in weighted) ** (1.0 / sum(weight for _, weight in weighted))


def load_pointer(pointer):
    if not pointer.is_file():
        return None
    try:
        data = read_json(pointer)
        if isinstance(data.get("anchor"), dict) and isinstance(data.get("best"), dict):
            return data
    except (OSError, ValueError):
        pass
    return None


def choose(runs, pointer):
    existing = load_pointer(pointer)
    if existing:
        anchor = existing["anchor"]
    else:
        anchor = None
        for run in runs:
            if run["run"] == "new-world-deep-formal-20261217":
                anchor = run["values"]
                break
        if anchor is None:
            anchor = min(runs, key=lambda item: sum(item["values"].values()))["values"]
    for run in runs:
        run["score"] = score(run["values"], anchor)
    best = min(runs, key=lambda item: (item["score"], item["run"]))
    if existing:
        previous = existing["best"]
        previous_values = previous.get("metrics")
        if isinstance(previous_values, dict) and all(key in previous_values for key, _ in METRICS):
            previous_score = score(previous_values, anchor)
            if previous_score <= best["score"]:
                best = dict(run=previous["run"], values=previous_values,
                            frames=previous.get("frames"), score=previous_score)
    return anchor, best, existing


def main():
    args = parse_args()
    root = args.acceptance_root.resolve()
    candidates = []
    for run in sorted(root.glob("new-world-*")):
        if run.is_dir():
            capture = valid_capture(run)
            if capture:
                candidates.append(capture)
    if args.candidate:
        candidate = valid_capture(args.candidate.resolve())
        if candidate is None:
            raise ValueError(f"Candidate is not a complete valid combined-stress capture: {args.candidate}")
        if all(item["run"] != candidate["run"] for item in candidates):
            candidates.append(candidate)
    if not candidates:
        raise ValueError(f"No complete valid combined-stress captures under {root}")
    anchor, best, existing = choose(candidates, args.pointer.resolve())
    payload = {
        "schema": 1,
        "policy": "weighted-geometric-mean-of-six-whole-frame-latencies; max-frame-weight=2; lower-is-better",
        "anchor": anchor,
        "best": {
            "run": best["run"], "score": best["score"], "frames": best["frames"], "metrics": best["values"]
        },
        "considered": ([{"run": existing["best"]["run"], "score": existing["best"].get("score"),
                          "frames": existing["best"].get("frames"), "metrics": existing["best"].get("metrics"),
                          "retainedFromPreviousPointer": True}] if existing else []) + [
            {"run": item["run"], "score": item["score"], "frames": item["frames"], "metrics": item["values"]}
            for item in sorted(candidates, key=lambda item: (item["score"], item["run"]))
        ],
    }
    args.pointer.resolve().parent.mkdir(parents=True, exist_ok=True)
    write_json(args.pointer.resolve(), payload)
    print(f"PERFORMANCE_BASELINE: promoted={best['run']} score={best['score']:.6f} candidates={len(candidates)}", flush=True)
    print(json.dumps(payload, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    configure_utf8()
    main()
