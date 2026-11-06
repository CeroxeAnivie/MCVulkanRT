"""Correlate existing 7.1.3 evidence; never run or attach to a graphics client."""
import collections
import csv
import hashlib
import json
from datetime import datetime
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
RECORDING = ROOT / "run-client/clientGameTest/diagnostics/render-cost/20261104-145350"


def utc(text):
    return datetime.fromisoformat(text.replace("Z", "+00:00"))


def csv_rows(path):
    # Include rotated segments if this recording is rotated in future archival work.
    segments = sorted(path.parent.glob(path.name + ".*"), key=lambda p: int(p.suffix[1:]), reverse=True)
    for segment in [*segments, path]:
        with segment.open(encoding="utf-8-sig", newline="") as stream:
            yield from csv.DictReader(stream)


events = [json.loads(line) for line in (HERE / "gl-stall-events.jsonl").read_text(encoding="utf-8").splitlines()]
slow = max((e for e in events if e["type"] == "mcvulkanrt.SlowFrame"), key=lambda e: e["intervalMs"])
begin, end = utc(slow["begin_utc"]), utc(slow["end_utc"])
frames = [row for row in csv_rows(RECORDING / "frames.csv") if int(row["frame"]) >= 39540]
long_frame = max(frames, key=lambda row: int(row["wall_ns"]))
frame_id = int(long_frame["frame"])
assert abs(int(long_frame["wall_ns"]) / 1e6 - slow["intervalMs"]) < 0.1
samples = list(csv_rows(HERE / "gl-stall-samples.csv"))
inside = [s for s in samples if begin <= utc(s["utc"]) <= end]


def gui_draw(sample):
    return "GuiRenderer.executeDraw:" in sample["stack"] and "nglDrawElementsInstancedBaseVertex:" in sample["stack"]


last_other = max((utc(s["utc"]) for s in inside if not gui_draw(s)), default=begin)
plateau = [s for s in inside if utc(s["utc"]) > last_other]
assert plateau and all(gui_draw(s) for s in plateau)
first_gui, last_gui = utc(plateau[0]["utc"]), utc(plateau[-1]["utc"])
gaps = [(utc(b["utc"]) - utc(a["utc"])).total_seconds() * 1000 for a, b in zip(plateau, plateau[1:])]
gaps.sort()
gc = [e for e in events if e["type"] == "jdk.GCPhasePause" and begin <= utc(e["begin_utc"]) <= end]
timeout = next(e for e in events if e["type"] == "jdk.JavaExceptionThrow" and e.get("message") == "Real-time sample timed out")
gpu = [row for row in csv_rows(RECORDING / "gpu-stages.csv") if int(row["delivery_frame"]) >= frame_id - 3]
stages = [row for row in csv_rows(RECORDING / "cpu-stages.csv") if int(row["frame"]) == frame_id]
driver = json.loads((HERE / "system-gpu-events.json").read_text(encoding="utf-8-sig"))["events"]
cpu_load = [e for e in events if e["type"] == "jdk.ThreadCPULoad" and begin <= utc(e["begin_utc"]) <= end]
for row in cpu_load:
    row["system_share_of_thread_cpu"] = row["system"] / (row["user"] + row["system"])

report = {
    "scope": "Existing 7.1.3 recording, offline only. Driver update was reported by the user; no post-update graphics run in this analysis.",
    "frame_alignment": {
        "host_frame": frame_id, "benchmark_local_frame": slow["frame"],
        "begin_utc": slow["begin_utc"], "end_utc": slow["end_utc"],
        "jfr_interval_ms": slow["intervalMs"],
        "host_wall_ms": int(long_frame["wall_ns"]) / 1e6,
        "host_thread_cpu_ms": int(long_frame["thread_cpu_ns"]) / 1e6,
        "thread_cpu_fraction": int(long_frame["thread_cpu_ns"]) / int(long_frame["wall_ns"]),
        "note": "Benchmark interval brackets completed runTicks; host scope starts slightly later in the next runTick.",
    },
    "render_samples_in_interval": {
        "total": len(inside), "gui_indexed_draw": sum(gui_draw(s) for s in inside),
        "other_stacks": dict(collections.Counter(s["stack"].split(" <- ")[0] for s in inside if not gui_draw(s))),
        "consecutive_gui_sample_suffix": {
            "count": len(plateau), "first_utc": plateau[0]["utc"], "last_utc": plateau[-1]["utc"],
            "observed_span_ms": (last_gui - first_gui).total_seconds() * 1000,
            "maximum_sample_gap_ms": max(gaps), "median_sample_gap_ms": gaps[len(gaps) // 2],
            "os_threads": sorted({s["os_thread"] for s in plateau}),
            "states": dict(collections.Counter(s["state"] for s in plateau)),
            "full_java_stack": plateau[0]["stack"],
            "limit": "Same sampled stack supports prolonged occupancy but cannot identify one draw invocation or its actual arguments.",
        },
    },
    "timeline": {
        "driver_events": [{"record_id": e["recordId"], "utc": e["timeUtc"],
                           "ms_after_frame_start": (utc(e["timeUtc"]) - begin).total_seconds() * 1000,
                           "ms_after_first_suffix_sample": (utc(e["timeUtc"]) - first_gui).total_seconds() * 1000} for e in driver],
        "timeout_exception_utc": timeout["begin_utc"],
        "timeout_ms_after_frame_start": (utc(timeout["begin_utc"]) - begin).total_seconds() * 1000,
        "frame_return_ms_after_timeout": (end - utc(timeout["begin_utc"])).total_seconds() * 1000,
        "subsequent_close_samples": [{"first_utc": group[0]["utc"], "last_utc": group[-1]["utc"], "count": len(group)}
                                     for group in [[s for s in samples if utc(s["utc"]) > end and "RtxptNative.close:" in s["stack"]]] if group],
    },
    "gc_pauses": {"count": len(gc), "total_ms": sum(e["duration_ns"] for e in gc) / 1e6},
    "render_thread_cpu_load_events": cpu_load,
    "post_suffix_begin_host_activity": dict(collections.Counter(e["type"] for e in events
        if first_gui <= utc(e["begin_utc"]) <= last_gui and e["type"].startswith("mcvulkanrt."))),
    "render_thread_java_waits_during_interval": [e for e in events
        if e["type"] in ("jdk.ThreadPark", "jdk.JavaMonitorEnter", "jdk.JavaMonitorWait")
        and begin <= utc(e["begin_utc"]) <= end],
    "host_frames": frames,
    "host_stages": [{"stage": s["stage"], "inclusive_ms": int(s["inclusive_ns"]) / 1e6,
                     "self_ms": int(s["self_ns"]) / 1e6, "calls": int(s["calls"])} for s in stages],
    "gl_and_provider_timestamps": gpu,
    "gpu_frame_semantics": "GL delivery_frame column stores GlCosts.Span.frame (source host frame). RTXPT-command-range uses result delivery frame and a weighted mean. GPU query elapsed includes idle/stalls and is not shader busy or draw execution time.",
    "inputs_sha256": {},
    "current_driver": json.loads((HERE / "gl-stall-current-driver.json").read_text(encoding="utf-8-sig")),
}
for path in [RECORDING / "render-cost.jfr", RECORDING / "frames.csv", RECORDING / "cpu-stages.csv",
             RECORDING / "gpu-stages.csv", HERE / "system-gpu-events.json", HERE / "gl-stall-samples.csv",
             HERE / "gl-stall-events.jsonl", HERE / "gl-stall-current-driver.json"]:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    report["inputs_sha256"][str(path.relative_to(ROOT))] = digest.hexdigest()

prior = json.loads((HERE / "followup-analysis.json").read_text(encoding="utf-8-sig"))["inputs_sha256"]
report["original_recording_hashes_match_prior_analysis"] = {}
for name in ("frames.csv", "cpu-stages.csv", "gpu-stages.csv"):
    observed = report["inputs_sha256"][str((RECORDING / name).relative_to(ROOT))]
    assert observed == prior[name], f"Original recording changed: {name}"
    report["original_recording_hashes_match_prior_analysis"][name] = True

destination = HERE / "gl-stall-analysis.json"
destination.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
print(json.dumps({key: report[key] for key in ("frame_alignment", "render_samples_in_interval", "timeline", "gc_pauses", "post_suffix_begin_host_activity")}, ensure_ascii=False, indent=2))
print(destination)
