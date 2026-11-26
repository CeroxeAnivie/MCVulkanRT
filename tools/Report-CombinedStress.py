"""Compare explicitly selected complete runs against the locked vanilla stress contract."""
import argparse
import csv
import hashlib
import json
from pathlib import Path
from statistics import pvariance


def read(path):
    return json.loads(path.read_text(encoding="utf-8-sig"))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("root", type=Path)
    parser.add_argument("runs", nargs="+", help="First RT run is the before-optimization reference")
    args = parser.parse_args()
    lock = read(args.root / "vanilla-baseline-locked.json")
    contract = read(args.root / "test-contract.json")
    baseline = args.root / lock["run"] / "benchmark" / "combined-stress-rt.json"
    if hashlib.sha256(baseline.read_bytes()).hexdigest() != lock["resultSha256"]:
        raise ValueError("Locked baseline has changed")
    print("| 候选 | FPS | 较修前 | 落后原版 | P95 ms | P99 ms | P999 ms | 最大 ms | >16 / 33 / 50 / 100 ms 帧数 | 最长连续慢帧 | 方差 ms² | 区块 |")
    print("|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|")
    before = None
    for name in [lock["run"], *args.runs]:
        directory = args.root / name / "benchmark"
        score = read(directory / "combined-stress-rt.json")
        for key in ("route", "ticks", "seed", "width", "height", "renderDistance", "hardTurns"):
            if score[key] != contract[key]:
                raise ValueError(f"{name}: contract mismatch: {key}")
        if not score["valid"] or score["fallback"] or score["unexpected"] or score["rayTracing"] != (name != lock["run"]):
            raise ValueError(f"{name}: incomplete or unexpected render path")
        with (directory / "combined-stress-rt.csv").open(encoding="utf-8-sig", newline="") as f:
            times = [float(row["interval_ms"]) for row in csv.DictReader(f)]
        if len(times) != score["frames"]:
            raise ValueError(f"{name}: incomplete frame series")
        fps = score["fps"]
        if before is None and name != lock["run"]:
            before = fps
        gain = "—" if before is None else f"{100*(fps/before-1):+.2f}%"
        cells = [name, f"{fps:.2f}", gain, f"{100*(1-fps/lock['fps']):.2f}%"]
        cells += [f"{score[key]:.2f}" for key in ("p95Ms", "p99Ms", "p999Ms", "maxMs")]
        cells += [" / ".join(str(score[f"over{t}ms"]) for t in (16, 33, 50, 100)),
                  str(score["longestSlowRun"]), f"{pvariance(times):.2f}", str(score["visitedChunks"])]
        print("| " + " | ".join(cells) + " |")


if __name__ == "__main__":
    main()
