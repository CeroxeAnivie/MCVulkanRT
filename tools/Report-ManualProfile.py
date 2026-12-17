"""Join the manual JFR export, GL delivery, RT submission, and native diagnostics."""

import argparse
from bisect import bisect_left
from collections import Counter, defaultdict
import csv
from datetime import datetime
import json
import math
import re
from pathlib import Path
from statistics import mean, pstdev

from capture_artifacts import read_json
from privacy import redact
from frame_timing import MAX_LIMIT_NS, P95_LIMIT_NS, interpolated_percentile


def load_jfr(path):
    events = defaultdict(list)
    with path.open(encoding="utf-8-sig") as source:
        for line in source:
            name, start, duration, *fields = line.rstrip("\n").split("\t")
            values = dict(field.split("=", 1) for field in fields if "=" in field)
            events[name].append((int(start), int(duration), values))
    return events


def read_csv(path):
    # Native deep samples and GPU timings are optional for manual frame acceptance.
    if not path.is_file():
        return
    with path.open(encoding="utf-8-sig", newline="") as source:
        yield from csv.DictReader(line for line in source if not line.startswith("#"))


def milliseconds(ns):
    return round(ns / 1e6, 4)


def difference_ms(values, begin, end):
    start = int(values.get(begin, 0))
    stop = int(values.get(end, 0))
    return milliseconds(stop - start) if 0 < start <= stop else None


def metrics(rows):
    spans = sorted(row["interval_ns"] for row in rows)
    if not spans:
        return {"frames": 0, "passes_limits": None, "over_10_ms": 0, "over_16_67_ms": 0}

    p95 = interpolated_percentile(spans, 95)
    return dict(frames=len(spans), average_fps=round(1e9 / mean(spans), 3), mean_ms=milliseconds(mean(spans)),
                stddev_ms=milliseconds(pstdev(spans)), p50_ms=milliseconds(interpolated_percentile(spans, 50)),
                p95_ms=p95 / 1e6, p99_ms=milliseconds(interpolated_percentile(spans, 99)), max_ms=spans[-1] / 1e6,
                over_10_ms=sum(x > P95_LIMIT_NS for x in spans), over_16_67_ms=sum(x > MAX_LIMIT_NS for x in spans),
                passes_limits=p95 <= P95_LIMIT_NS and spans[-1] <= MAX_LIMIT_NS,
                at_least_50_ms=sum(x >= 50_000_000 for x in spans), at_least_100_ms=sum(x >= 100_000_000 for x in spans))


def camera_translation(current, following):
    try:
        world = int(current["cameraWorld"])
        if world <= 0 or world != int(following["cameraWorld"]) or int(current["ordinal"]) + 1 != int(following["ordinal"]):
            return None
        axes = ("cameraX", "cameraY", "cameraZ")
        distance = math.dist([float(current[k]) for k in axes], [float(following[k]) for k in axes])
        return distance if math.isfinite(distance) else None
    except (KeyError, ValueError):
        return None


def event_pump_gap(current, following):
    # The poll happens after current commits. Only its immediate successor can report it.
    ordinal = int(current["ordinal"])
    if int(following.get("gapFromOrdinal", 0)) != ordinal or int(following["ordinal"]) != ordinal + 1:
        return None
    begin, end = int(current["cpuEnd"]), int(following["cpuStart"])
    if not 0 < begin <= end:
        return None

    def value(key):
        return int(following[key])

    boundaries = [("post_render", value("tickReturn")), ("loop_before_glfw", value("pollStart")),
                  ("poll_window", value("pollEnd")), ("loop_after_glfw", value("tickEntry"))]
    if any(value(k) for k in ("packetsStart", "packetsEnd", "tasksEnd")):
        boundaries.extend([("tick_setup", value("packetsStart")), ("packet_processing", value("packetsEnd")),
                           ("through_scheduled_tasks", value("tasksEnd"))])
    boundaries.extend([("through_client_ticks", value("soundStart")), ("sound_to_mouse", value("mouseStart")),
                       ("mouse", value("mouseEnd")), ("before_render", end)])
    previous = begin
    phases = {}
    for name, stamp in boundaries:
        if not previous <= stamp <= end:
            phases = None  # e.g. a loading-screen render without an outer loop iteration
            break
        phases[name] = milliseconds(stamp - previous)
        previous = stamp

    count, wall, cpu = value("pollCalls"), value("pollWallNs"), value("pollCpuNs")
    cb = value("callbackNs")
    polled = count > 0 and begin <= value("pollStart") <= value("pollEnd") <= end
    complete = polled and following["incompleteCallbacks"] == "false" and 0 <= cb <= wall
    gui_samples = value("winGuiSamples")
    flags = value("winGuiFlags")
    # GUITHREADINFO.flags, sampled while the matching poll was still open.
    gui = dict(samples=gui_samples, failed=value("winGuiFailed"), flags_or=flags if gui_samples else None,
               move_size=bool(flags & 0x02) if gui_samples else None,
               menu=bool(flags & (0x04 | 0x08 | 0x10)) if gui_samples else None)
    return dict(gap_ms=milliseconds(end - begin), phases_ms=phases, client_ticks=value("clientTicks"),
                ime_writes=value("imeWrites"), ime_write_ms=milliseconds(value("imeWriteNs")),
                poll_calls=count, poll_wall_ms=milliseconds(wall) if polled else None,
                poll_thread_cpu_ms=milliseconds(cpu) if polled and cpu >= 0 else None,
                callback_count=value("pollCallbacks"), callback_ms=milliseconds(cb) if complete else None,
                callbacks={k: dict(count=value(k + "Callbacks"), outer_ms=milliseconds(value(k + "CallbackNs")) if complete else None)
                           for k in ("window", "mouse", "keyboard")},
                longest_callback=(following.get("longestCallback") or None) if complete else None,
                longest_callback_ms=milliseconds(value("longestCallbackNs")) if complete and value("pollCallbacks") else None,
                outside_measured_callbacks_ms=milliseconds(wall - cb) if complete else None,
                win32_gui=gui if following["winGuiSampler"] == "true" else None)


def gap_native_samples(samples):
    # A JNI trampoline alone hides both glfwPollEvents and glfwSetInputMode.
    sites = Counter()
    poll_times = []
    for time, stack in samples:
        if not stack:
            continue
        calls = stack.split(";")
        glfw = next((s for s in calls if s.startswith("org.lwjgl.glfw.GLFW.")), None)
        sites[glfw or calls[0]] += 1
        if "org.lwjgl.glfw.GLFW.glfwPollEvents" in calls:
            poll_times.append(time)
    return dict(sites=dict(sites.most_common()), poll_samples=len(poll_times),
                poll_sample_span_ms=milliseconds(poll_times[-1] - poll_times[0]) if len(poll_times) >= 2 else None)


def renderer_evidence(log_path, presented_frames):
    """Read the entire run. A presentation failure stays latched after later ready messages."""
    first_line = {}
    failures = []
    missing = []
    try:
        with log_path.open(encoding="utf-8-sig", errors="replace") as lines:
            for number, line in enumerate(lines, 1):
                _, source, message = line.partition("(MCVulkanRT) ")
                if not source:
                    continue
                marker, _, fields = message.partition(":")
                if marker in ("RT_WORLD_PRESENTATION_STOPPED", "RTXPT_STARTUP_FAILED"):
                    if marker not in first_line:
                        failures.append(marker)
                    first_line.setdefault(marker, number)
                elif marker == "Applied client defaults":
                    media = re.search(r"\bliquidMediaEnabled=(true|false)\b", fields)
                    if media:
                        key = "liquidMediaEnabled=" + media[1]
                        if media[1] == "false" and key not in first_line:
                            failures.append(key)
                        first_line.setdefault(key, number)
                elif marker == "RESIDENT_RTXPT_SCENE" and "nativeLifecycle=true" in fields:
                    first_line.setdefault(marker, number)
                elif marker == "LIQUID_MEDIA_READY" and "nativeBoundaries=true" in fields:
                    first_line.setdefault(marker, number)
    except OSError:
        missing.append("client.log")
    missing.extend(marker for marker in ("liquidMediaEnabled=true", "LIQUID_MEDIA_READY", "RESIDENT_RTXPT_SCENE")
                   if marker not in first_line)
    if not presented_frames:
        missing.append("foreground GL sequence with LightingFrameTiming.presented=true")
    return dict(status="fail" if failures else "unknown" if missing else "pass", failures=failures,
                missing=missing, log_first_lines=first_line, foreground_presented_frames=presented_frames)


def report(folder, detail_threshold):
    events = load_jfr(folder / "events.tsv")
    prefix = "mcvulkanrt."
    manual = sorted(events[prefix + "ManualFrame"], key=lambda event: int(event[2]["cpuStart"]))
    gl = sorted((int(row["cpuStart"]), index, row)
                for index, (_, _, row) in enumerate(events[prefix + "GlFrameTimeline"]))
    gl_times = [item[0] for item in gl]
    lighting = {int(row["sequence"]): row for _, _, row in events[prefix + "LightingFrameTiming"]}
    deliveries = sorted((int(row["cpuStart"]), index, duration, row)
                        for index, (_, duration, row) in enumerate(events[prefix + "FrameDeliveryTiming"]))
    delivery_times = [entry[0] for entry in deliveries]
    snapshots = {int(row["sequence"]): row for row in read_csv(folder / "native" / "slow-frames.csv")}
    native = defaultdict(dict)
    for row in read_csv(folder / "native" / "native-events.csv"):
        native[int(row["sequence"])][row["generation"], row["ordinal"]] = row
    gpu = defaultdict(dict)
    for row in read_csv(folder / "gpu-stages.csv"):
        if row["status"] == "complete" and row["duration_ms"]:
            timings = gpu[int(row["sequence"])]
            timings[row["name"]] = max(timings.get(row["name"], 0), float(row["duration_ms"]))
    gc = events["jdk.GCPhasePause"]
    stacks = sorted((t, values.get("stackTrace", "")) for t, _, values in events["jdk.ExecutionSample"]
                    if values.get("sampledThread") in ("main", "Render thread"))
    sample_times = [x[0] for x in stacks]
    native_samples = sorted((t, v.get("stackTrace", "")) for t, _, v in events["jdk.NativeMethodSample"]
                            if v.get("sampledThread") in ("main", "Render thread"))
    native_times = [t for t, _ in native_samples]

    def state(row):
        return tuple(row.get(field) == "true" for field in ("inWorld", "paused", "focused"))

    def native_detail(sequence):
        snapshot = snapshots.get(sequence)
        scope_rows = native[sequence].values()
        owners = [row for row in scope_rows if row["stage"] == "FrameOwnerExecute"]
        if len(owners) != 1:
            return None
        owner = owners[0]
        lo = int(owner["begin_ns"])
        hi = lo + int(owner["inclusive_ns"])
        stage_cost = Counter()
        stages = defaultdict(Counter)
        for row in scope_rows:
            begin = int(row["begin_ns"])
            end = begin + int(row["inclusive_ns"])
            stage = row["stage"]
            if (row["thread_id"] != owner["thread_id"] or begin < lo or end > hi
                    or stage in ("Frame", "FrameOwnerExecute") or stage.startswith("DiagnosticMutex")
                    or int(row["flags"]) & 4096):
                continue
            elapsed = int(row["self_ns"])
            stage_cost[stage] += elapsed
            stages[stage]["count"] += 1
            stages[stage]["bytes"] += int(row["bytes"])
            stages[stage]["max_inclusive_ns"] = max(stages[stage]["max_inclusive_ns"], int(row["inclusive_ns"]))
        return dict(owner_ms=milliseconds(hi - lo), owner_cpu_ms=milliseconds(int(owner["thread_cpu_ns"])),
                    lost_events=int(snapshot["native_lost_events"]) if snapshot else None,
                    stages={name: dict(self_ms=milliseconds(total), count=stages[name]["count"],
                                       bytes=stages[name]["bytes"],
                                       max_ms=milliseconds(stages[name]["max_inclusive_ns"]))
                            for name, total in stage_cost.most_common()})

    rows = []
    world_presented = False
    previous_world = None
    for (begin, duration, current), (end, _, following) in zip(manual, manual[1:]):
        lo, hi = int(current["cpuStart"]), int(following["cpuStart"])
        current_state, following_state = state(current), state(following)
        first_gl, next_gl = bisect_left(gl_times, lo), bisect_left(gl_times, hi)
        gl_rows = [entry for _, _, entry in gl[first_gl:next_gl]]
        delivered = [entry for entry in gl_rows if int(entry["sequence"]) > 0]
        sequence = int(delivered[0]["sequence"]) if len(delivered) == 1 else None
        first_present, next_present = bisect_left(delivery_times, lo), bisect_left(delivery_times, hi)
        frame_deliveries = []
        for _, _, delivery_duration, delivery in deliveries[first_present:next_present]:
            stages = ("drain", "options", "constants", "slot", "inputFence", "glCopy", "d3dSubmit", "present", "state")
            frame_deliveries.append(dict(delivery_frame=int(delivery["deliveryFrame"]),
                                         mode_change=int(delivery["modeChange"]), history_reset=delivery["historyReset"] == "true",
                                         total_ms=milliseconds(delivery_duration),
                                         stages_ms={name: milliseconds(int(delivery[name + "Ns"])) for name in stages}))
        rt = lighting.get(sequence, {})
        if not current_state[0] or current.get("cameraWorld") != previous_world:
            world_presented = False
        previous_world = current.get("cameraWorld")
        if current_state[0] and rt.get("presented") == "true":
            world_presented = True
        gc_overlap = sum(max(0, min(end, t + d) - max(begin, t)) for t, d, _ in gc)
        row = dict(ordinal=int(current["ordinal"]), sequence=sequence, utc_ns=begin, utc_end_ns=end,
                   foreground=bool(current_state == following_state == (True, False, True)),
                   steady_foreground=bool(world_presented and current_state == following_state == (True, False, True)
                                          and current.get("cameraWorld") == following.get("cameraWorld")),
                   state=list(current_state), next_state=list(following_state),
                   interval_ns=hi - lo, interval_ms=milliseconds(hi - lo), render_ms=milliseconds(duration),
                   camera_translation_blocks=camera_translation(current, following),
                   render_gap_ms=milliseconds(hi - lo - duration), gc_pause_ms=milliseconds(gc_overlap),
                   gl_matches=len(gl_rows), gl_rt_matches=len(delivered), rt_presented=rt.get("presented") == "true",
                   gl_ready_ms=difference_ms(delivered[0], "cpuBeforeReady", "cpuAfterReady") if sequence else None,
                   gl_submit_ms=difference_ms(gl_rows[0], "cpuBeforeSubmit", "cpuAfterSubmit") if gl_rows else None,
                   lighting_wait_ms=difference_ms(rt, "waitStart", "waitEnd"),
                   lighting_submit_ms=difference_ms(rt, "submitStart", "submitEnd"),
                   lighting_queue_ms=difference_ms(rt, "enqueued", "workerStart"))
        row["frame_delivery"] = frame_deliveries
        row["event_pump_gap"] = event_pump_gap(current, following)
        if row["interval_ms"] >= detail_threshold:
            leaf_counts = Counter(stack.split(";", 1)[0] for _, stack in
                                  stacks[bisect_left(sample_times, begin):bisect_left(sample_times, end)] if stack)
            row.update(main_thread_leaf_samples=dict(leaf_counts.most_common()),
                       gap_main_native_samples=gap_native_samples(native_samples[
                           bisect_left(native_times, begin + duration):bisect_left(native_times, end)]),
                       gpu_pass_max_ms=gpu.get(sequence, {}), native=native_detail(sequence) if sequence else None)
        rows.append(row)

    foreground = [row for row in rows if row["foreground"]]
    moving = [row for row in foreground if (row["camera_translation_blocks"] or 0) > 0]
    steady_moving = [row for row in moving if row["steady_foreground"]]
    unknown = sum(row["camera_translation_blocks"] is None for row in foreground)
    known = len(foreground) - unknown
    submitted = [row for row in foreground if (row["sequence"] or 0) > 3 and row["lighting_submit_ms"] is not None]
    summary = dict(events={name: len(items) for name, items in events.items() if name.startswith(prefix)},
                   acceptance_scope="foreground", limits_ms={"p95": P95_LIMIT_NS / 1e6, "max": MAX_LIMIT_NS / 1e6},
                   foreground=metrics(foreground), moving_foreground=metrics(moving),
                   steady_moving_foreground=metrics(steady_moving),
                   camera_motion=dict(coverage="unknown" if not known else "partial" if unknown else "complete",
                                      unknown_frames=unknown, stationary_frames=known - len(moving) if known else None,
                                      moving_frames=len(moving) if known else None),
                   matched_steady_rt_subset=metrics(submitted),
                   longest_foreground=sorted(foreground, key=lambda row: row["interval_ms"], reverse=True)[:20],
                   startup_submissions={seq: snapshots[seq] for seq in (2, 3) if seq in snapshots})
    renderer = renderer_evidence(folder / "client.log", sum(row["rt_presented"] for row in foreground))
    timing = summary["foreground"]["passes_limits"]
    if renderer["status"] == "fail" or timing is False:
        status = "fail"
    elif renderer["status"] == "unknown" or timing is None:
        status = "unknown"
    else:
        status = "pass"
    summary["acceptance"] = dict(status=status, foreground_timing_passes=timing, renderer=renderer)
    # Existing readers use passes_limits. Keep the raw comparison available, and
    # prevent any subset or fallback result from advertising an acceptance pass.
    for key in ("foreground", "moving_foreground", "steady_moving_foreground", "matched_steady_rt_subset"):
        group = summary[key]
        raw = group["timing_passes_limits"] = group["passes_limits"]
        if status == "fail":
            group["passes_limits"] = False if group["frames"] else None
        elif status == "unknown" and raw is True:
            group["passes_limits"] = None
    return summary, rows


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("capture", type=Path)
    parser.add_argument("--long-ms", type=float, default=MAX_LIMIT_NS / 1e6)
    args = parser.parse_args()
    summary, rows = report(args.capture, args.long_ms)
    summary, rows = redact(summary), redact(rows)
    window_path = args.capture.parent / "manual-window.json"
    if window_path.is_file():
        window = read_json(window_path)
        start, end = (round(datetime.fromisoformat(window[k]).timestamp() * 1e9) for k in ("takeover", "end"))
        front = [r for r in rows if start <= r["utc_ns"] and r["utc_end_ns"] <= end and r["foreground"]]
        misses = [r for r in front if r["interval_ns"] > MAX_LIMIT_NS]
        excess = sum(r["interval_ns"] - MAX_LIMIT_NS for r in misses)
        summary["manual_deadline"] = dict(foreground_frames=len(front), missed=len(misses),
                                          excess_ns=excess, moving_missed=sum((r["camera_translation_blocks"] or 0) > 0 for r in misses),
                                          unmatched_missed=sum(not r["rt_presented"] for r in misses))
        with (args.capture / "over-budget-frames.jsonl").open("w", encoding="utf-8") as output:
            for row in misses:
                output.write(json.dumps(dict(row, excess_ns=row["interval_ns"] - MAX_LIMIT_NS), separators=(",", ":")) + "\n")
        captured = [r for r in rows if start <= r["utc_ns"] and r["utc_end_ns"] <= end
                    and r["steady_foreground"] and r["rt_presented"]]
        moving = [r for r in captured if (r["camera_translation_blocks"] or 0) > 0]
        same_speed = [r for r in moving if 10 <= r["camera_translation_blocks"] * 1e9 / r["interval_ns"] < 20]
        measured = {}
        for label, subset in (("steady", captured), ("moving", moving), ("moving10to20", same_speed)):
            if not subset:
                measured[label] = {"n": 0}
                continue
            spans = sorted(r["interval_ms"] for r in subset)
            measured[label] = dict(n=len(spans), total_s=round(sum(spans)/1000, 2), fps=round(1000/mean(spans), 2),
                                   p95=spans[math.ceil(.95*len(spans))-1], p99=spans[math.ceil(.99*len(spans))-1],
                                   max=spans[-1], gt10=sum(t > P95_LIMIT_NS / 1e6 for t in spans),
                                   gt16=sum(t > MAX_LIMIT_NS / 1e6 for t in spans),
                                   variance=round(pstdev(spans)**2, 2))
        (args.capture / "one-minute-metrics.json").write_text(json.dumps(measured, indent=2) + "\n", encoding="utf-8")
    (args.capture / "manual-frame-summary.json").write_text(json.dumps(summary, indent=2) + "\n", encoding="utf-8")
    with (args.capture / "manual-frame-timeline.jsonl").open("w", encoding="utf-8") as output:
        for row in rows:
            output.write(json.dumps(row, separators=(",", ":")) + "\n")
    print(json.dumps({key: value for key, value in summary.items() if key != "longest_foreground"}, indent=2))


if __name__ == "__main__":
    main()
