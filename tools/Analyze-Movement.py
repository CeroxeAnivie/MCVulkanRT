"""Stream diagnostics for the exact JFR movement window without retaining native trees."""
import argparse
from array import array
from collections import Counter, defaultdict
import csv
import hashlib
import json
import math
import re
from pathlib import Path
from renderer_measurement_context import memory_snapshot_interference


def stats(values):
    ordered = sorted(values)
    if not ordered:
        return {"samples": 0}
    return dict(samples=len(ordered), mean=sum(ordered) / len(ordered),
                p50=ordered[math.ceil(len(ordered) * .50) - 1],
                p95=ordered[math.ceil(len(ordered) * .95) - 1],
                p99=ordered[math.ceil(len(ordered) * .99) - 1], maximum=ordered[-1])


def memory_summary(events):
    """JVM-owned NMT categories exclude external allocators and GPU device-local memory."""
    categories = defaultdict(list)
    totals, direct = [], []
    for row in events:
        kind, details = row["type"], row["details"]
        if kind in ("jdk.NativeMemoryUsage", "jdk.NativeMemoryUsageTotal"):
            sample = dict(epoch_ns=int(row["epoch_ns"]), reserved_bytes=int(details["reserved"]),
                          committed_bytes=int(details["committed"]))
            if kind == "jdk.NativeMemoryUsageTotal":
                totals.append(sample)
            else:
                categories[details["type"]].append(sample)
        elif kind == "jdk.DirectBufferStatistics":
            direct.append(dict(epoch_ns=int(row["epoch_ns"]), count=int(details["count"]),
                               capacity_bytes=int(details["totalCapacity"]),
                               used_bytes=int(details["memoryUsed"])))

    def summary(samples, field):
        if not samples:
            return dict(samples=0, last=None, maximum_observed_bytes=None)
        return dict(samples=len(samples), last=max(samples, key=lambda row: row["epoch_ns"]),
                    maximum_observed_bytes=max(row[field] for row in samples))

    return dict(jvm_tracked_total=summary(totals, "committed_bytes"),
                jvm_tracked_categories={key: summary(value, "committed_bytes")
                                        for key, value in categories.items()},
                java_direct_buffers=summary(direct, "used_bytes"),
                caveat="NMT includes the Java heap but excludes untracked third-party native allocations. "
                       "Category peaks need not be simultaneous and must not be added. "
                       "Reserved address space, committed bytes and task-manager working set differ. "
                       "Missing samples stay null; they do not prove zero use.")


def motion_validity(context, log, launch_result=None):
    results = re.findall(r'MOTION_RESULT: rt=true, ticks=(\d+), distanceBlocks=(\d+)', log)
    minimum = 64 if context.get("movementMode") in ("fast-flight", "spectator-fixed-route") else None
    reasons = []
    if len(results) != 1:
        reasons.append(f"Expected one RT motion result, found {len(results)}")
    ticks, distance = map(int, results[0]) if len(results) == 1 else (None, None)
    if minimum is not None and distance is not None and distance < minimum:
        reasons.append(f"Only moved {distance} blocks; requires at least {minimum}")
    process_succeeded = (launch_result.get('exitCode') == 0
                         and (not launch_result.get('preparedLaunch')
                              or launch_result.get('prepareExitCode') == 0)) if launch_result is not None else 'BUILD SUCCESSFUL' in log
    if not process_succeeded:
        reasons.append("Client validation did not complete successfully")
    return dict(valid=not reasons, ticks=ticks, distance_blocks=distance,
                minimum_distance_blocks=minimum, reasons=reasons)


def analyze(directory):
    context = json.loads((directory / "run.json").read_text(encoding="utf-8-sig"))
    result_path = directory / "run-result.json"
    launch_result = json.loads(result_path.read_text(encoding="utf-8-sig")) if result_path.exists() else None
    validity = motion_validity(context, (directory / "run.log").read_text(encoding="utf-8-sig"), launch_result)
    recording = Path(context["diagnostics"])

    def rows(name):
        rotated = sorted((p for p in recording.glob(name + ".*") if p.suffix[1:].isdigit()),
                         key=lambda p: int(p.suffix[1:]), reverse=True)
        for path in rotated + [recording / name]:
            if path.exists():
                with path.open(encoding="utf-8-sig", newline="") as stream:
                    for row in csv.DictReader(stream):
                        if None in row or any(value is None for value in row.values()):
                            raise ValueError(f"Incomplete CSV: {path}")
                        yield row

    events = []
    with (directory / "jfr-evidence.csv").open(encoding="utf-8-sig", newline="") as stream:
        for row in csv.DictReader(stream):
            row["details"] = dict(part.split("=", 1) for part in row["details"].split(";") if "=" in part)
            events.append(row)
    windows = [row for row in events if row["type"] == "mcvulkanrt.BenchmarkWindow"
               and row["details"].get("streaming") == "true"
               and row["details"].get("rayTracing") == "true"]
    if len(windows) != 1:
        raise ValueError(f"Expected one RT movement window, found {len(windows)}")
    window = windows[0]
    start = int(window["epoch_ns"])
    end = start + int(window["duration_ns"])
    selected_events = [row for row in events if start <= int(row["epoch_ns"]) < end]
    frame_ids = {row["details"]["frame"] for row in selected_events
                 if row["type"] == "mcvulkanrt.ReuseDecision"}
    if not frame_ids:
        raise ValueError("No frame identity events in movement window; regenerate JFR evidence")
    frames = [row for row in rows("frames.csv") if row["frame"] in frame_ids]
    submissions = {(row["session"], row["submission"]) for row in frames}
    interference = memory_snapshot_interference(directory, start, end)
    captured_ids = {row["frame"] for row in frames}
    host = defaultdict(lambda: array("d"))
    host_self = Counter()
    for row in rows("cpu-stages.csv"):
        if row["frame"] in captured_ids:
            host[row["stage"]].append(int(row["inclusive_ns"]) / 1e6)
            host_self[row["stage"]] += int(row["self_ns"]) / 1e6
    attempts = {}
    for row in rows("rtxpt-submits.csv"):
        if (row["session"], row["sequence"]) in submissions:
            attempts[row["session"], row["sequence"], row["scope_id"]] = row
    owners = {}
    needed_sessions = {session for session, _ in submissions}
    for row in rows("rtxpt-native-cpu.csv"):
        if row["stage"] == "SUBMIT":
            owners[row["session"]] = row["thread"]
            if needed_sessions <= owners.keys():
                break
    native = defaultdict(lambda: dict(times=array("d"), self_ms=0., bytes=0, items=0, reasons=Counter()))
    seen = set()
    # Complete slow trees supersede repeated rolling snapshots of the same scope.
    for filename in ("rtxpt-native-slow-cpu.csv", "rtxpt-native-cpu.csv"):
        for row in rows(filename):
            if ((row["session"], row["sequence"]) not in submissions
                    or row["thread"] != owners.get(row["session"]) or row["source"] == "incomplete"):
                continue
            identity = row["session"], row["scope_id"]
            if identity in seen:
                continue
            seen.add(identity)
            stage = native[row["stage"]]
            stage["times"].append(int(row["wall_inclusive_ns"]) / 1e6)
            stage["self_ms"] += int(row["wall_self_ns"]) / 1e6
            stage["bytes"] += int(row["bytes"])
            stage["items"] += int(row["items"])
            stage["reasons"][row["reason"]] += 1
    gpu = defaultdict(lambda: array("d"))
    gpu_seen = set()
    for row in rows("rtxpt-native-gpu.csv"):
        identity = row["session"], row["queue"], row["event"], row["sequence"], row["begin_tick"]
        if (row["session"], row["sequence"]) in submissions and identity not in gpu_seen:
            gpu_seen.add(identity)
            gpu[row["name"]].append(float(row["inclusive_ms"]))
    good = [row for row in attempts.values() if all(row[key] == "false" for key in ("failed", "cancelled", "truncated"))]
    # Current bridges expose bounded adapter events instead of the retired
    # upstream-private recorder. Match real session/submission identities.
    bridge = {}
    for row in rows("rtxpt-boundary-events.csv"):
        if (row["session"], row["sequence"]) not in submissions:
            continue
        identity = row["session"], row["generation"], row["ordinal"]
        if identity in bridge and bridge[identity] != row:
            raise ValueError(f"Conflicting adapter event identity: {identity}")
        bridge[identity] = row
    bridge_groups = defaultdict(list)
    for row in bridge.values():
        bridge_groups[row["stage"]].append(row)
    bridge_stages = {name: dict(
        scope_count=len(data),
        frames_with_stage=len({(r["session"], r["sequence"]) for r in data}),
        inclusive_ms=stats([int(r["inclusive_wall_ns"]) / 1e6 for r in data]),
        self_ms=stats([int(r["self_wall_ns"]) / 1e6 for r in data]),
        self_total_ms=sum(int(r["self_wall_ns"]) for r in data) / 1e6,
        thread_cpu_ms=stats([int(r["thread_cpu_ns"]) / 1e6 for r in data if int(r["thread_cpu_ns"]) >= 0]),
        thread_cpu_self_ms=stats([int(r["thread_cpu_self_ns"]) / 1e6 for r in data if int(r["thread_cpu_self_ns"]) >= 0]),
        thread_cpu_total_ms=sum(max(0, int(r["thread_cpu_ns"])) for r in data) / 1e6,
        thread_cpu_unavailable_scope_count=sum(int(r["thread_cpu_ns"]) < 0 for r in data),
        items=sum(int(r["items"]) for r in data),
        bytes=sum(int(r["bytes"]) for r in data))
        for name, data in bridge_groups.items()}
    api_groups = defaultdict(list)
    api_seen = set()
    for row in rows("rtxpt-api-events.csv"):
        identity = row["session"], row["ordinal"]
        if (row["session"], row["sequence"]) in submissions and identity not in api_seen:
            api_groups[row["stage"]].append(row)
            api_seen.add(identity)
    boundary_status = list(rows("rtxpt-boundary-status.csv"))
    scene_work = Counter()
    matched_scene_submissions = set()
    for row in rows("scene-updates.csv"):
        identity = row["session"], row["submission"]
        if identity not in submissions:
            continue
        matched_scene_submissions.add(identity)
        for field in ("mesh_upserts", "texture_upserts", "material_upserts", "light_upserts",
                      "instance_upserts", "removals", "mesh_vertices", "mesh_triangles",
                      "normal_meshes", "tangent_meshes"):
            scene_work[field] += int(row.get(field, 0))
    timer_gpu = defaultdict(list)
    timer_status = Counter()
    timer_path = directory / "native-gpu.csv"
    if timer_path.exists() and len(needed_sessions) == 1:
        sequences = {sequence for _, sequence in submissions}
        with timer_path.open(encoding="utf-8-sig", newline="") as stream:
            for row in csv.DictReader(line for line in stream if not line.startswith("#")):
                if row["sequence"] not in sequences:
                    continue
                timer_status[row["status"]] += 1
                if row["status"] == "complete" and row["duration_ms"]:
                    timer_gpu[row["name"]].append(float(row["duration_ms"]))
    stack_samples = defaultdict(Counter)
    allocation_samples = Counter()
    allocation_sites = Counter()
    for row in selected_events:
        if row["type"] in ("jdk.ExecutionSample", "jdk.NativeMethodSample"):
            stack_samples[row["thread"]][row["stack"].split(" <- ")[0]] += 1
        if row["type"] == "jdk.ObjectAllocationSample":
            weight = int(row["details"].get("weight", "0"))
            allocation_samples[row["details"].get("objectClass", "unknown")] += weight
            allocation_sites[row["stack"].split(" <- ")[0]] += weight
    heaps = [row["details"] for row in events if row["type"] == "jdk.GCHeapSummary"]
    queue = list(rows("queue-health.csv"))
    return dict(renderer=context["rendererVersion"], initial_gpu_eligible=context["absoluteFpsEligible"],
                motion_validity=validity,
                absolute_fps_eligible=(context["absoluteFpsEligible"] and validity["valid"]
                                       and not interference["interference_detected"]),
                memory_snapshot_interference=interference,
                mc_source_identity=hashlib.sha256(json.dumps(context["sources"], sort_keys=True).encode()).hexdigest(),
                modules=context["modules"], window=window, frame_identity_events=len(frame_ids),
                captured_frames=len(frames), missing_frame_rows=len(frame_ids - captured_ids),
                reused_events=sum(row["details"].get("reused") == "true" for row in selected_events),
                frame_ms=stats([int(row["wall_ns"]) / 1e6 for row in frames]),
                host_stages_ms={key: dict(inclusive=stats(value), self_total_ms=host_self[key]) for key, value in host.items()},
                owner_ms=stats([(int(row["owner_completed_java_ns"]) - int(row["owner_started_java_ns"])) / 1e6
                                for row in frames if int(row["owner_completed_java_ns"]) > 0]),
                scene_apply_ms=stats([int(row["owner_scene_apply_ns"]) / 1e6 for row in frames]),
                submit_capture=dict(rows=len(attempts), failed=sum(row["failed"] == "true" for row in attempts.values()),
                                    cancelled=sum(row["cancelled"] == "true" for row in attempts.values()),
                                    truncated=sum(row["truncated"] == "true" for row in attempts.values())),
                submit_ms=stats([int(row["inclusive_ns"]) / 1e6 for row in good]),
                update_submit_ms=stats([int(row["inclusive_ns"]) / 1e6 for row in good if row["kind"] == "UPDATE"]),
                native_stages={key: dict(inclusive_ms=stats(value["times"]), self_total_ms=value["self_ms"],
                                         bytes=value["bytes"], items=value["items"], reasons=value["reasons"])
                               for key, value in native.items()},
                bridge_boundary=dict(available=bool(bridge), stages=bridge_stages,
                    lost_events_max=max((int(r["lost_events"]) for r in boundary_status), default=0),
                    upstream_internals_expanded=False,
                    measurement="Adapter boundary wall time includes waits; nested spans overlap, not upstream-internal or GPU-busy time."),
                api_boundary={name: dict(wall_ms=stats([int(r["duration_wall_ns"]) / 1e6 for r in data]),
                    failed=sum(r["failed"] == "true" for r in data),
                    items=sum(int(r["items"]) for r in data), bytes=sum(int(r["bytes"]) for r in data))
                    for name, data in api_groups.items()},
                gpu_ms={key: stats(value) for key, value in gpu.items()},
                scene_work=dict(matched_submissions=len(matched_scene_submissions),
                                expected_submissions=len(submissions), totals=dict(scene_work)),
                public_gpu_timer_ms={key: stats(value) for key, value in timer_gpu.items()},
                public_gpu_timer_status=dict(timer_status),
                public_gpu_timer_identity_eligible=len(needed_sessions) == 1,
                recording_memory=memory_summary(events), movement_memory=memory_summary(selected_events),
                jfr_stack_samples={key: value.most_common(12) for key, value in stack_samples.items()},
                java_heap=dict(gc_summary_samples=len(heaps),
                               max_observed_used_bytes=max((int(row.get("heapUsed", "0")) for row in heaps), default=0),
                               max_observed_committed_bytes=max((int(row.get("heap_committedSize", "0")) for row in heaps), default=0),
                               max_after_gc_used_bytes=max((int(row.get("heapUsed", "0")) for row in heaps
                                                           if row.get("when") == "After GC"), default=0)),
                movement_allocation_sample_weights=dict(by_class=allocation_samples.most_common(12),
                                                       by_site=allocation_sites.most_common(12),
                                                       caveat="Statistical allocation weights, not retained bytes or process memory."),
                cost_states=[row for row in selected_events if row["type"] == "mcvulkanrt.CostState"],
                queue_final=queue[-1] if queue else None,
                caveat="Only movement-window frame identities; sampled native scopes may be incomplete. CPU/GPU nested spans cannot be added. Busy GPU FPS is observational.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("run", type=Path)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    report = analyze(args.run)
    args.output.write_text(json.dumps(report, indent=2, ensure_ascii=False), encoding="utf-8")
    print(json.dumps({"output": str(args.output), "frames": report["captured_frames"],
                      "missing_frames": report["missing_frame_rows"], "submit": report["submit_ms"]}, ensure_ascii=False))
